@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalSharedTransitionApi::class, ExperimentalLayoutApi::class)

package dev.flak.ai.ui.chat

import androidx.compose.runtime.saveable.rememberSaveable

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.flak.ai.R
import dev.flak.ai.data.Message
import dev.flak.ai.domain.*
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.themedIcon
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/** Tool activity is grouped under the answer it belongs to, above the answer text. */
sealed interface ChatItem {
    val key: String

    // Immutable: a row whose message did not change is equal to the previous one and skips
    // recomposition. With the unstable List field every visible row recomposed on each streamed token.
    @androidx.compose.runtime.Immutable
    data class User(val message: Message) : ChatItem {
        override val key = message.id
    }

    @androidx.compose.runtime.Immutable
    data class Assistant(val message: Message, val tools: List<Message>, val last: Boolean) : ChatItem {
        override val key = message.id
    }

    /** Divider left by `/clear`: the model does not see anything above it. */
    @androidx.compose.runtime.Immutable
    data class ContextReset(val message: Message) : ChatItem {
        override val key = message.id
    }

    @androidx.compose.runtime.Immutable
    data class Tool(val message: Message) : ChatItem {
        override val key = message.id
    }
}

fun chatItems(messages: List<Message>): List<ChatItem> {
    val out = mutableListOf<ChatItem>()
    var lastAssistant = -1
    // Gather tool messages mutably and materialize the immutable item once. A long tool turn
    // otherwise copied the whole accumulated list for every callback while the chat recomposed.
    val toolsByAssistant = mutableMapOf<Int, MutableList<Message>>()
    messages.forEach { m ->
        when (m.role) {
            "user" -> {
                out += ChatItem.User(m)
                lastAssistant = -1
            }
            Message.CONTEXT_RESET -> {
                out += ChatItem.ContextReset(m)
                lastAssistant = -1
            }
            "tool" -> {
                if (lastAssistant >= 0) {
                    toolsByAssistant.getOrPut(lastAssistant) { mutableListOf() }.add(m)
                } else out += ChatItem.Tool(m)
            }
            else -> {
                out += ChatItem.Assistant(m, emptyList(), false)
                lastAssistant = out.lastIndex
            }
        }
    }
    toolsByAssistant.forEach { (index, tools) ->
        out[index] = (out[index] as ChatItem.Assistant).copy(tools = tools)
    }
    val resetIndex = out.indexOfLast { it is ChatItem.ContextReset }
    val lastIndex = out.withIndex().lastOrNull { it.index > resetIndex && it.value is ChatItem.Assistant }?.index ?: -1
    if (lastIndex >= 0) out[lastIndex] = (out[lastIndex] as ChatItem.Assistant).copy(last = true)
    return out
}

/** The `/clear` divider: a quiet line across the thread. */
@Composable
fun ContextResetDivider(modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().testTag("context-reset").semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
        Text(stringResource(R.string.chat_context_cleared), Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** "Remember this" action; provided only in chats whose owner has long-term memory. */
val LocalRememberMessage = staticCompositionLocalOf<((Message) -> Unit)?> { null }

/** Loads every recorded request of a reply (its own steps and helper calls); null outside a chat. */
val LocalTurnUsage = staticCompositionLocalOf<(suspend (Message) -> List<dev.flak.ai.data.Usage>)?> { null }
/** Live stream of [LocalTurnUsage], updating as background extraction/summary rows finish. */
val LocalTurnUsageFlow = staticCompositionLocalOf<((Message) -> kotlinx.coroutines.flow.Flow<List<dev.flak.ai.data.Usage>>)?> { null }
/** Catalog pricing lookup for estimating unpriced turns in the message info sheet. */
val LocalPriceLookup = staticCompositionLocalOf<dev.flak.ai.domain.UsageReport.PriceLookup?> { null }
val LocalDeviceActionSettings = staticCompositionLocalOf<((String) -> Unit)?> { null }
val LocalResumeDeviceAction = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Renders the research card for a research message (provided by the chat route). */
val LocalResearchCard = staticCompositionLocalOf<(@Composable (String) -> Unit)?> { null }

/** Saves a message image ("mime|path") to the device gallery. */
val LocalSaveImage = staticCompositionLocalOf<((String) -> Unit)?> { null }

/**
 * Actions for a failed turn. Image failures retry the same image request in place and offer only
 * image models; answer failures retry the turn and offer text models.
 */
class PhotoActions(
    val retry: (Message) -> Unit,
    val regenerate: (Message) -> Unit,
    /** "Змінити генератор": pick another compatible generator and retry this failed [Message]. */
    val changeModel: (Message) -> Unit,
    val changeTextModel: () -> Unit = {},
    /** IMG-67: opens the choice of the photo-description model, for a photo whose scene could not be described in time. */
    val pickBriefModel: () -> Unit = {},
    /** Makes the suggested compatible image model this chat's image model and retries [Message]. */
    val useModel: (String, Message) -> Unit = { _, _ -> },
    /** «Запропонувати альтернативу» for an image the provider refused; nothing is sent until confirmed. */
    val alternative: (Message) -> Unit = {},
    /** Retries a cropped/cut-off delivered image with a wider camera framing preserving scene and identity. */
    val widerFraming: ((Message) -> Unit)? = null,
    /** Stop of a video the character started itself; the chat's Stop is for the reply (X4b). */
    val stopVideo: (Message) -> Unit = {},
    /** Animates a delivered photo into a video clip («Оживити»). */
    val animate: ((Message) -> Unit)? = null,
    /**
     * PROV-01: the last reply again, once, without the OpenRouter host that refused it for its content (`provider.ignore`). The same
     * request, never reworded; the user's tap, never FlaK's default routing. A plain Retry went to the same host again (OpenRouter
     * keeps a conversation on its host for the cache): 2026-11-20 20:09, Alibaba twice.
     */
    val retryWithoutHost: ((String) -> Unit)? = null,
    /** Opens Settings → Providers, where a refused key or an empty balance is put right (401 / 402 / 403). */
    val openKeys: (() -> Unit)? = null,
)

/** Image actions available on generated images (long press / viewer): follow-ups refer to the chosen one. */
val LocalUseAsReference = staticCompositionLocalOf<((String) -> Unit)?> { null }

val LocalPhotoActions = staticCompositionLocalOf<PhotoActions?> { null }

/** Whether «Промпт ⌄» (the prompt inspector) is shown under a photo: the developer's switch, off for an ordinary user. */
val LocalShowPhotoPrompt = staticCompositionLocalOf { false }

/** Navigation-owned scopes for the chat card ↔ fullscreen image transition. */
val LocalImageSharedScope = staticCompositionLocalOf<SharedTransitionScope?> { null }
val LocalImageVisibilityScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

/** 👍/👎 feedback: (message, "up"|"down") — tapping the value already set clears it. */
val LocalMessageFeedback = staticCompositionLocalOf<((Message, String) -> Unit)?> { null }

/** Character chats only: mark a reply as the model outside the role (true) or as the character's words (false). */
val LocalRoleMark = staticCompositionLocalOf<((Message, Boolean) -> Unit)?> { null }

/**
 * Whether the waiting row shows FlaK's own mark ([dev.flak.ai.ui.components.FlakActivityIndicator]) — every chat but a
 * character's (the user, 2026-10-15: «не став її в персонажах»); a character's row keeps the dots of a messenger.
 */
val LocalBrandedWaiting = staticCompositionLocalOf { false }

/**
 * Whether a reply shows the folded line of the tools it used (TOOL-02). A character's or a room member's reply is her words
 * only (the user, 2026-11-09, of Персонаж 1's «Інструменти: історія чату»: «не має зявлятися в чаті»): what she looked up to
 * write it is FlaK's working, kept in the turn and its model sheet. A device action keeps its card in every chat.
 */
val LocalToolWorkShown = staticCompositionLocalOf { true }

/**
 * Whether a reply is drawn in a bubble. The user, 2026-10-18: «прибери бульбашки — вони потрібні лише коли код є чи форматування»;
 * ChatGPT writes its reply on the page too (MessageMarkdownContent, a bubble only for a quote). The main, project and agent
 * chats write the reply on the page; code, tables and quotes keep their own surfaces. A character chat is a messenger and keeps
 * its bubble (in the palettes that have one).
 */
val LocalReplyBubble = staticCompositionLocalOf { true }
/** Character name shown above replies in a Character chat instead of the raw LLM model id. */
val LocalCharacterBubbleName = staticCompositionLocalOf<String?> { null }

/** In a character chat: the user keeps a reply FlaK held to be the model's own addition as the character's development. */
val LocalModelOwnMark = staticCompositionLocalOf<((Message) -> Unit)?> { null }

/** Read Aloud (section 47): toggles reading (message, its visible text); only one message reads at a time. */
val LocalReadAloud = staticCompositionLocalOf<((Message, String) -> Unit)?> { null }

/** The assistant message currently being read aloud, if any. */
val LocalReadingMessageId = staticCompositionLocalOf<String?> { null }

data class FileRef(val name: String, val mime: String, val size: Long,
    /** The text the model read ("path") and the document as the user picked it ("originalPath"; older messages have none). */
    val path: String = "", val originalPath: String = "") {
    /** Type and size with localized units. */
    @Composable
    fun displayLabel(): String = listOfNotNull(typeLabel(), size.takeIf { it > 0 }?.let { formatSizeLocalized(it) }).joinToString(" · ")

    internal fun typeLabel() =
        when {
            mime == "application/pdf" || name.endsWith(".pdf", true) -> "PDF"
            name.endsWith(".md", true) || mime == "text/markdown" -> "MD"
            // The file's own extension (CSV, DOCX, JSON…) before «text»: a CSV is not shown as TXT.
            name.substringAfterLast('.', "").let { it.isNotBlank() && it.length <= 5 && it.all(Char::isLetterOrDigit) } -> name.substringAfterLast('.').uppercase()
            mime.startsWith("text/") -> "TXT"
            else -> null
        }
}

/** A file size with units from resources. */
@Composable
fun formatSizeLocalized(bytes: Long): String =
    when {
        bytes >= 1024 * 1024 -> stringResource(R.string.chat_size_mb, bytes / 1024f / 1024f)
        bytes >= 1024 -> stringResource(R.string.chat_size_kb, bytes / 1024)
        else -> stringResource(R.string.chat_size_b, bytes)
    }

class MessageMeta(raw: String) {
    private val o = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
    val citations: List<Citation> =
        o.optJSONArray("citations")?.let { arr -> (0 until arr.length()).map { Citation.from(arr.getJSONObject(it)) } } ?: emptyList()
    val error = NormalizedError.from(o.optJSONObject("error"))
    val finishReason = o.optString("finishReason")
    val usage: JSONObject? = o.optJSONObject("usage")
    val latency = o.optLong("latencyMs")
    /** Where this text reply's time went (FlaK, the provider's wait, thinking, writing), for the model sheet. */
    val replyTiming = dev.flak.ai.domain.ReplyTiming.of(o)
    val ttft = o.optLong("ttftMs")
    /** T0…T7 breakdown of the time to first token (from the tap on Send), with its slowest stage. */
    val ttftBreakdown: JSONObject? = o.optJSONObject("ttft")
    val reasoning = o.optBoolean("reasoning")
    /** From the model's first reasoning to the first text of its reply (ChatEngine); 0 when it did not reason. */
    val thoughtMs = o.optLong("thoughtMs")
    val mode = o.optString("mode")
    val imagePhase = o.optString("imagePhase")
    val imagePhaseStartedAt = o.optLong("imagePhaseStartedAt")
    val researchId = o.optString("researchId")
    /** Files of a user turn: objects {name, mime, size, path} (older messages: plain names). */
    val files: List<FileRef> =
        o.optJSONArray("files")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                when (val v = arr.opt(i)) {
                    is JSONObject -> FileRef(v.optString("name"), v.optString("mime"), v.optLong("size"), v.optString("path"), v.optString("originalPath"))
                    is String -> FileRef(v, "", 0)
                    else -> null
                }
            }
        } ?: emptyList()
    /** Videos the user attached to this turn ("mime|path", VIDEO-01). */
    val videos: List<String> =
        o.optJSONArray("videos")?.let { arr -> (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { v -> "${v.optString("mime").ifBlank { "video/mp4" }}|${v.optString("path")}" } } } ?: emptyList()
    /** Image provider/model of this turn's image operation (shown under the generation canvas). */
    /** Request timeline (offsets in ms) and visible state changes of this answer. */
    val timings: JSONObject? = o.optJSONObject("timings")
    val states: List<String> = o.optJSONArray("states")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("state") } } ?: emptyList()
    val imageProvider = o.optString("imageProvider")
    val imageModel = o.optString("imageModel")
    val expectedAspectRatio: Float? = o.optDouble("expectedAspectRatio").takeIf { !it.isNaN() && it > 0.0 }?.toFloat()
    /** The upstream provider that answered (OpenRouter's routing), when the provider named it. */
    val servedBy = o.optString("servedBy")
    val context = dev.flak.ai.domain.context.ContextReport.from(o.optJSONObject("context"))
    val quality = o.optJSONArray("quality")?.strings() ?: emptyList()
    val imageFailure = NormalizedError.from(o.optJSONObject("imageFailure"))
    /** Name of the agent that answered when it was named with «@» in this chat. */
    val asAgent: String = o.optJSONObject(dev.flak.ai.domain.AS_AGENT_META)?.optString("name").orEmpty()
    /** The member of a shared chat who said this reply (ROOM-02). */
    val roomSpeaker: String = o.optJSONObject(dev.flak.ai.domain.ROOM_SPEAKER_META)?.optString("name").orEmpty()
    val noImageModel = o.optJSONObject("imageFailure")?.optBoolean("noImageModel") == true
    val adaptationTried = o.optJSONObject("imageFailure")?.optBoolean("adaptationTried") == true
    /** Image runtime inspector: resolved intent, subject, references, model, compiled prompt. */
    val visual: JSONObject? = o.optJSONObject("visual")
    val truncated
        get() = finishReason in setOf("length", "max_tokens", "MAX_TOKENS")
    /** The provider marked this reply as its model's refusal or its own safety cut (FLAK-01). */
    val providerStopped
        get() = finishReason in dev.flak.ai.domain.OUT_OF_ROLE_FINISHES
}

/** A wait longer than this reads «Ще працюю…» instead of «Міркую…»: the turn is alive, only long (ChatGPT's «Still working on it…»). */
internal const val STILL_WORKING_AFTER_MS = 25_000L

/** True once [since] is [STILL_WORKING_AFTER_MS] old; one recomposition when it turns, no ticking. */
@Composable
private fun waitedLong(since: Long): Boolean {
    var long by remember(since) { mutableStateOf(System.currentTimeMillis() - since >= STILL_WORKING_AFTER_MS) }
    LaunchedEffect(since) {
        if (!long) {
            delay((since + STILL_WORKING_AFTER_MS - System.currentTimeMillis()).coerceAtLeast(0))
            long = true
        }
    }
    return long
}

/**
 * The stage of a photo being made, one line of text only. Its prompt is copied from the prompt inspector once the photo is
 * done or failed: a copy button here (UI-62, 8.2.10) made the line taller the moment it came and the words moved (the user,
 * 2026-11-05: «прибери цю кнопку там фраза знизу пливе трохи лиши кнопку копіювати фінальний промт і все»).
 */
@Composable
private fun ImageStageStatus(label: String, phase: String, startedAt: Long) {
    var now by remember(startedAt) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAt) {
        if (startedAt > 0) while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val seconds = if (startedAt > 0) ((now - startedAt).coerceAtLeast(0) / 1000) else 0
    Text(if (seconds > 0) stringResource(R.string.chat_status_with_seconds, label, seconds) else label,
        Modifier.fillMaxWidth().testTag("image-stage-status"),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

/** How long a new message takes to appear, and how far it rises while it does (UI-49). */
internal const val ENTRANCE_MS = 160
internal const val ENTRANCE_RISE_DP = 8

/** Keeps entrance animation to newly created messages only; restored history appears still. */
@Composable
private fun Modifier.entrance(created: Long, enabled: Boolean = true, rise: Boolean = true): Modifier {
    val motion = LocalMotion.current
    val fresh = remember { enabled && !motion.reduced && System.currentTimeMillis() - created < 1500 }
    val progress = remember { Animatable(if (fresh) 0f else 1f) }
    // One short decelerating fade with a small rise, drawn only (UI-49): a soft spring (500) over 24 dp still moved after
    // the next line had come and read as sluggish (the user, 2026-10-31: «неповоротка»). In a messenger thread where the list
    // itself eases newly sent rows up into view, omitting the second rise avoids mixing two motion curves on send.
    LaunchedEffect(Unit) { if (fresh) progress.animateTo(1f, motion.emphasized(ENTRANCE_MS)) }
    return graphicsLayer {
        alpha = progress.value
        translationY = if (rise) (1f - progress.value) * ENTRANCE_RISE_DP.dp.toPx() else 0f
    }
}

/**
 * A character's bubble opens to each new line of its reply instead of taking it in one frame (UI-52, the user's recording of
 * 8.2.1 on Pixel 10, Character 1: «не подобається анімація поява тексту саме в персонажах в бульбашці», «вона не ідеальна вона
 * дешева»). Its height is stepped by the chat list's controller ([ChatScrollController.driveBubbles]) in the same frame that
 * scrolls the list by what it grew, so the bubble's end stands still above the composer while the thread rises under the
 * words: one motion. With its own spring (8.2.2–8.2.6) the list followed it two frames late and caught up, and the end went
 * down and came back with every line (the user: «скачки в персонажах збереглися»). Only while [live] (written or revealed) or
 * finishing an already-opening spring; a shorter height, any height once settled and a bubble outside a chat list are taken
 * at once, and every pass lays out the height its state holds (a snap left for later while the pass returned another height made
 * the layout swing, rc.26).
 */
@Composable
internal fun Modifier.bubbleGrowth(live: Boolean): Modifier {
    val motion = LocalBubbleMotion.current
    val growth = remember { BubbleGrowth() }
    val writing = rememberUpdatedState(live && motion != null)
    if (motion != null) DisposableEffect(motion) { motion.live += growth; onDispose { motion.live -= growth } }
    return layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val target = placeable.height.toFloat()
        if (motion != null && (writing.value || growth.opening)) {
            // Read so the controller's step lays the bubble out again in the frame it was made.
            motion.frame
            if (growth.shown < 0f || target <= growth.shown) growth.snap(target)
            else if (target != growth.target) {
                growth.target = target
                motion.wake.trySend(Unit)
            }
        } else growth.snap(target)
        layout(placeable.width, growth.shown.roundToInt().coerceIn(0, placeable.height)) { placeable.place(0, 0) }
    }
}

/**
 * Reference bubble width: content-sized, capped at a fraction of the available document width
 * rather than at one fixed dp value, so the proportion holds on 320–430dp phones alike.
 */
internal fun Modifier.userBubbleWidth(): Modifier = layout { measurable, constraints ->
    val cap = if (constraints.hasBoundedWidth) (constraints.maxWidth * ChatSurfaceTokens.userBubbleMaxWidthFraction).toInt() else constraints.maxWidth
    val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = cap.coerceAtLeast(constraints.minWidth)))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/**
 * Assistant bubble width: content-sized, up to the chat column's width (the list's side insets are
 * the bubble's margins on both sides).
 */
internal fun Modifier.assistantBubbleWidth(): Modifier = layout { measurable, constraints ->
    val cap = if (constraints.hasBoundedWidth) (constraints.maxWidth * ChatSurfaceTokens.assistantBubbleMaxWidthFraction).toInt() else constraints.maxWidth
    val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = cap.coerceAtLeast(constraints.minWidth)))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

@Composable
fun UserBubble(
    message: Message,
    onEdit: (Message) -> Unit,
    onBranch: (Message) -> Unit,
    onOpenImage: (String) -> Unit,
    onDelete: (Message) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }; val openMenu = rememberImeSafeOpener { menu = true }
    var deleting by remember { mutableStateOf(false) }
    val meta = remember(message.meta) { MessageMeta(message.meta) }
    val userFileScope = rememberCoroutineScope()
    // Extracted document text travels with the prompt but is shown as a file chip.
    val visibleText = remember(message.text, meta.files) {
        if (meta.files.isEmpty()) message.text else message.text.substringBefore("\n\n--- ")
    }
    val images = remember(message.images) { JSONArray(message.images).strings() }
    val videoLabel = stringResource(R.string.chat_attached_video)
    Column(modifier.fillMaxWidth().entrance(message.created, rise = !LocalReplyBubble.current), horizontalAlignment = Alignment.End) {
        // One user turn: its images (in order, whole — aspect kept), its files, then its words.
        if (images.isNotEmpty())
            Row(Modifier.padding(bottom = 6.dp).horizontalScroll(rememberScrollState(), reverseScrolling = true), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                images.forEach { rawValue ->
                    val path = rawValue.substringAfter('|')
                    val ratio by produceState(ImageBounds.cachedRatio(path), path) {
                        if (this.value == null) this.value = withContext(Dispatchers.IO) { ImageBounds.ratio(path) }
                    }
                    val (w, h) = if (images.size == 1) fitBox(ratio, 220.dp, 260.dp) else fitBox(ratio, 140.dp, 110.dp)
                    AsyncImage(
                        File(path),
                        stringResource(R.string.chat_attached_image),
                        Modifier.size(w, h).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row)).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClickLabel = stringResource(R.string.chat_open_image)) { onOpenImage(rawValue) },
                        contentScale = ContentScale.Fit,
                    )
                }
            }
        // VIDEO-01: the user's own video plays in the chat with the generated videos' player.
        meta.videos.forEach { value ->
            Box(Modifier.padding(bottom = 6.dp).widthIn(max = 260.dp).testTag("user-video").semantics { contentDescription = videoLabel }) { GeneratedVideo(value) }
        }
        if (meta.files.isNotEmpty())
            Column(Modifier.padding(bottom = 6.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                meta.files.forEach { f ->
                    ActionableFileCard(f, tag = "user-file", modifier = Modifier.widthIn(max = 300.dp), scope = userFileScope)
                }
            }
        // VOICE-01: the user's own voice message is one bubble, as in Telegram and WhatsApp — the player, then its words as recognised.
        val voice = remember(message.audio) { dev.flak.ai.domain.voice.userVoice(message.audio) != null }
        if (visibleText.isNotBlank() || voice)
            Box {
                val bubble = dev.flak.ai.ui.theme.LocalUserBubbleColors.current
                val bubbleRadius = dev.flak.ai.ui.theme.LocalThemeShapes.current.messageBubble
                val bubbleShape = RoundedCornerShape(bubbleRadius)
                val themeBorder = if (!dev.flak.ai.ui.theme.LocalReferenceChatPalette.current && dev.flak.ai.ui.theme.LocalThemeLayout.current.dividedRows) {
                    BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant)
                } else null
                Surface(
                    shape = bubbleShape,
                    color = bubble.background,
                    contentColor = bubble.content,
                    border = themeBorder,
                    modifier =
                        Modifier.userBubbleWidth()
                            .testTag("user-bubble")
                            .clip(bubbleShape)
                            .combinedClickable(
                                onClick = openMenu,
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    openMenu()
                                },
                                onClickLabel = stringResource(R.string.chat_message_actions),
                            ),
                ) {
                    if (voice) Column(Modifier.width(260.dp).testTag("user-voice")
                        .padding(start = 8.dp, end = ChatSurfaceTokens.userBubbleHorizontalPadding, top = 6.dp, bottom = 10.dp)) {
                        VoiceSection(message, outgoing = bubble.background) {}
                        if (visibleText.isNotBlank()) Text(visibleText, Modifier.padding(start = 6.dp, top = 2.dp).testTag("user-voice-text"),
                            style = MaterialTheme.typography.bodyMedium, color = LocalContentColor.current.copy(alpha = 0.85f))
                    }
                    else Text(visibleText, Modifier.padding(horizontal = ChatSurfaceTokens.userBubbleHorizontalPadding, vertical = ChatSurfaceTokens.userBubbleVerticalPadding), style = ChatSurfaceTokens.userBubbleStyle())
                }
                dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                    val copyLabel = stringResource(R.string.chat_copy)
                    dev.flak.ai.ui.components.FlakMenuItem(copyLabel, { copyToClipboard(context, message.text, copyLabel); menu = false }, themedIcon("copy", Icons.Outlined.ContentCopy))
                    dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_edit), { onEdit(message); menu = false }, Icons.Outlined.Edit)
                    dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_branch_from_here), { onBranch(message); menu = false }, Icons.AutoMirrored.Filled.CallSplit)
                    LocalRememberMessage.current?.let { remember ->
                        dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_remember), { remember(message); menu = false }, Icons.Outlined.BookmarkAdd)
                    }
                    dev.flak.ai.ui.components.FlakMenuDivider()
                    dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_delete), { deleting = true; menu = false }, themedIcon("delete", Icons.Outlined.Delete), destructive = true)
                }
            }
        if (deleting) ConfirmDialog(stringResource(R.string.chat_delete_message_title), stringResource(R.string.chat_delete_message_body), dismiss = { deleting = false }) { onDelete(message) }
    }
}

@Composable
fun AssistantMessage(
    item: ChatItem.Assistant,
    running: Boolean,
    onRetry: () -> Unit,
    onContinue: () -> Unit,
    onBranch: (Message) -> Unit,
    onOpenImage: (String) -> Unit,
    onDelete: (Message) -> Unit,
    modifier: Modifier = Modifier,
) {
    val message = item.message
    val context = LocalContext.current
    val meta = remember(message.meta) { MessageMeta(message.meta) }
    val userFileScope = rememberCoroutineScope()
    val status = runCatching { GenerationState.valueOf(message.status) }.getOrDefault(GenerationState.Completed)
    val active = status in setOf(GenerationState.Connecting, GenerationState.Preparing, GenerationState.Thinking, GenerationState.Streaming, GenerationState.ToolCall)
    // The reply's text is still being revealed after it was received (SmoothMarkdown drains its last ~0.2 s, its height grows in):
    // the actions under it wait, or they appear and move down by a line or two (Pixel 10, rc.26, 120 Hz recording).
    var textSettled by remember(message.id) { mutableStateOf(true) }
    var source by remember { mutableStateOf<Int?>(null) }
    var sources by remember { mutableStateOf(false) }
    // UI-60: the sources one pill in the text names, opened from it. A reply that cites none draws no pills: its links stay links.
    var pillSources by remember { mutableStateOf<List<Citation>?>(null) }
    val replySources = remember(meta.citations) { meta.citations.takeIf { it.isNotEmpty() }?.let { ReplySources(it) { pillSources = it } } }
    var info by remember { mutableStateOf(false) }
    var modelDetails by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val names = dev.flak.ai.ui.models.LocalModelNames.current
    // An image turn names the model that made (or failed to make) the image.
    val identity =
        remember(message.model, message.provider, meta.mode, meta.imageModel, meta.imageProvider, meta.servedBy, names) {
            if (meta.mode == "image" && meta.imageModel.isNotBlank()) names.identity(meta.imageProvider, meta.imageModel) else names.identity(message.provider, message.model).copy(servedBy = meta.servedBy)
        }
    // Only the user-visible reply: service blocks (<internal_state>, <thinking>…) are never shown,
    // also in messages stored before they were split off.
    val shown = remember(message.text, status) { dev.flak.ai.domain.HiddenBlocks.split(message.text, complete = status != GenerationState.Streaming).visible }
    // In a character chat FlaK's reading of a reply (the model out of role, the model's own addition) is diagnostics: it
    // is in the reply's model sheet (tap the model name) and can be undone from the menu, never a caption under the
    // character's words («Модель додала це від себе: не стає рисою персонажа» under every tender line of a scene, the
    // user, 2026-10-13). Read only where it is shown (a character chat, a finished reply): the patterns ran for every
    // reply of every chat on the main thread, again on each streamed update.
    val rawMeta = remember(message.meta) {
        if (message.meta.isBlank()) JSONObject() else runCatching { JSONObject(message.meta) }.getOrDefault(JSONObject())
    }
    val markedModel = LocalRoleMark.current != null && !active && remember(message.meta, message.text) { dev.flak.ai.domain.outOfRole(message) }
    val markedOwn = LocalModelOwnMark.current != null && !active && !markedModel && remember(message.meta) { dev.flak.ai.domain.modelOwn(message.meta) }
    val video = remember(rawMeta) { rawMeta.optString("video") }
    val voice = remember(message.audio) { VoiceClip.of(message.audio) != null }
    var transcriptOpen by rememberSaveable(message.id) { mutableStateOf(false) }
    var voicePlayable by remember(message.audio) { mutableStateOf<Boolean?>(null) }
    // The reply's writing row is drawn from its first state on, while the turn is still being prepared: in a character chat it
    // comes with the sent message (UI-23), and while it was drawn as nothing until the request went out, the list rose with the
    // message and again, a fraction of a second later, with the row (UI-55, the user's recording of 8.2.2 on Pixel 10:
    // «відправка першого мого повідомлення пригає»; in a new chat the message was thrown up by the row's height in one frame).
    // Seen waiting («Пише…») here: a reply that then comes whole (a character's prose is held until checked) has its words
    // fade in as a streamed one does, never all in one frame (UI-49). On the page its height is always the shown text's; only
    // the list moves (ChatScrollController). A character's bubble opens to each new line ([bubbleGrowth], UI-52) while the reply
    // is written and is its text's height once settled: rc.17's spring kept the settled bubble changing every frame (rc.19).
    val waited = remember(message.id) { booleanArrayOf(false) }
    if (active && shown.isEmpty()) waited[0] = true
    // Prompt inspector: only where an image prompt was built (and possibly adapted); collapsed by default.
    val showPrompt = LocalShowPhotoPrompt.current
    val inspection = remember(meta.visual, rawMeta, showPrompt) {
        if (!showPrompt) null
        else PromptInspection.from(meta.visual, rawMeta.optJSONObject("imageFailure"))
            ?: PromptInspection.fromVideo(rawMeta)
    }
    var promptOpen by rememberSaveable(message.id) { mutableStateOf(false) }
    val openPrompt = rememberImeSafeOpener { promptOpen = true }
    val togglePrompt: () -> Unit = {
        if (promptOpen) promptOpen = false else openPrompt()
    }
    if (meta.researchId.isNotBlank()) {
        // Deep Research lives in the chat as a live card (plan → progress → report).
        Box(modifier.fillMaxWidth()) { LocalResearchCard.current?.invoke(meta.researchId) }
        return
    }
    // The main, project and agent chats (and a theme without the assistant bubble) write the reply on the page; a character chat keeps its bubble.
    val bubbled = dev.flak.ai.ui.theme.LocalThemeLayout.current.assistantBubble && LocalReplyBubble.current
    // A bubbled reply's label is never wider than its bubble (the user, 2026-10-22: «міркування вийшло за бульбашку»): the width the
    // bubble was laid out with; it changes no height, so nothing in the list moves.
    var bubbleWidth by remember(message.id) { mutableIntStateOf(0) }
    Column(modifier.fillMaxWidth().entrance(message.created, enabled = meta.mode != "image", rise = !LocalReplyBubble.current).testTag("assistant-message").semantics(mergeDescendants = false) {}) {
        // One model label for the whole assistant turn, before its text or generated media.
        // Keep the actions below the result free of a second copy of the name.
        if (identity.title.isNotBlank() && (shown.isNotBlank() || meta.mode in setOf("image", "video") || active || message.audio.isNotBlank())) {
            val bubbleLabel = LocalCharacterBubbleName.current?.takeIf { meta.roomSpeaker.isBlank() && meta.asAgent.isBlank() }
                ?: ((if (meta.roomSpeaker.isNotBlank()) "${meta.roomSpeaker} · " else "") +
                    (if (meta.asAgent.isNotBlank()) "@${meta.asAgent} · " else "") + identity.title.substringAfterLast('/'))
            Text(
                bubbleLabel,
                // The name only (the user, 2026-10-30: «міркування секунду оці слова» прибери): how long the model reasoned stays in its sheet.
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .then(if (bubbled && bubbleWidth > 0) Modifier.widthIn(max = with(LocalDensity.current) { bubbleWidth.toDp() }) else Modifier.fillMaxWidth())
                    .padding(top = if (meta.mode == "image" || meta.mode == "video") 8.dp else 0.dp, bottom = 6.dp)
                    .clickable(onClickLabel = identity.displayName.ifBlank { identity.id }) { modelDetails = true }
                    .testTag("assistant-model"),
            )
        }
        // Image turns surface a single live stage (GenerationCanvas) below — not a text bubble —
        // so we skip the text-bubble block for image turns while the stage is the source of truth.
        // Text turns use the same content-sized themed bubble from first token to completion.
        val isMediaTurn = meta.mode == "image" || meta.mode == "video"
        // Image tools are shown by the single image state below (placeholder → result or error), not as a tool card.
        val (actionTools, workTools) = remember(item.tools) {
            item.tools.filterNot { toolName(it) in setOf("generate_image", "generate_character_image", dev.flak.ai.domain.files.FileTools.HISTORY) }
                .partition { toolName(it) in dev.flak.ai.domain.android.ActionCatalog.names }
        }
        // TOOL-02 (backup 2026-10-26, «Як думаєш вечеря творогом…»): four calculator cards under the reply read
        // «Обчислюю: 3.5*16.5 + 1.8*4.3» — the model's working, left at the end as technical text. What the model
        // used to write the reply is one folded line above it (as ChatGPT shows it); the steps open on a tap.
        if (workTools.isNotEmpty() && LocalToolWorkShown.current) ToolUseSummary(workTools)
        // A turn that ended with nothing to say (a refusal, a failure before a word) has no bubble: drawn empty over its failure
        // card, it was a blank pill and cut the model's name to its width («Ge…», the user's screenshot, Pixel 10 8.2.2, UI-54).
        val hasBody = active || shown.isNotBlank() || voice
        if (hasBody && (!isMediaTurn || shown.isNotEmpty() && meta.mode != "video" || status == GenerationState.Streaming && meta.mode != "video")) {
            // Keep this surface tied to the message itself. Markdown and the writing indicator
            // share its measured bounds, so switching state does not create a second card.
            Box(Modifier.fillMaxWidth().testTag("assistant-content")) {
                // Same rules as the user bubble: content-sized up to the token fraction, the theme's
                // message radius and the theme's assistant colour (imported themes set both).
                val assistantBubble = dev.flak.ai.ui.theme.LocalAssistantBubbleColors.current
                // Without the bubble (the main chats) the same surface and the same measured bounds, without its
                // colour and inner padding, so the text starts at the chat column's edge.
                Surface(
                    modifier = Modifier.testTag("assistant-bubble").assistantBubbleWidth().wrapContentHeight()
                        .then(if (bubbled) Modifier.onSizeChanged { bubbleWidth = it.width } else Modifier),
                    // On the page the surface has no shape: its rounded corner clipped the first letter of the first and last
                    // lines, the text starting at the very edge («London» → «‹иїв», FlaK Graphite, 2026-10-16).
                    shape = if (bubbled) RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.messageBubble) else androidx.compose.ui.graphics.RectangleShape,
                    color = if (bubbled) assistantBubble.background else androidx.compose.ui.graphics.Color.Transparent,
                    contentColor = if (bubbled) assistantBubble.content else MaterialTheme.colorScheme.onSurface,
                ) {
                    Column(Modifier.then(if (bubbled) Modifier.clipToBounds().bubbleGrowth(active || !textSettled) else Modifier)
                        .padding(horizontal = if (bubbled) ChatSurfaceTokens.assistantBubbleHorizontalPadding else 0.dp,
                        vertical = if (bubbled) ChatSurfaceTokens.assistantBubbleVerticalPadding else 2.dp)) {
                        if (active && shown.isEmpty()) {
                            val statusLabel = when (status) {
                                GenerationState.Connecting -> message.diagnostics.ifBlank { stringResource(R.string.chat_phase_connecting) }
                                GenerationState.Preparing -> stringResource(R.string.chat_phase_preparing)
                                GenerationState.Thinking ->
                                    if (waitedLong(message.created)) stringResource(R.string.chat_still_working) else stringResource(R.string.chat_thinking)
                                GenerationState.ToolCall -> stringResource(R.string.chat_working_with_tools)
                                else -> stringResource(R.string.chat_thinking)
                            }
                            val branded = LocalBrandedWaiting.current
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("assistant-writing")) {
                                if (branded) dev.flak.ai.ui.components.FlakActivityIndicator()
                                else StreamingDots(color = LocalContentColor.current.copy(alpha = 0.7f))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    // The main, project and agent chats say only what the model is doing («Міркую…»), like ChatGPT; a
                                    // person writes in a character chat (the user, 2026-10-21: «прибери тут "пише" лиши тільки міркую і в
                                    // агентах так само», UI-26). In a shared chat the writing row says who is writing (ROOM-04).
                                    // A character chat says only «Пише…», whatever the model is doing (UI-63, the user, 2026-11-02: «прибери
                                    // слово міркую тільки в персонажах. лиши тільки пише»): the phase words changed under it — a connecting
                                    // word flashed before «Міркую…» — and each change resized the bubble.
                                    if (branded) statusLabel
                                    else if (meta.roomSpeaker.isNotBlank()) stringResource(R.string.chat_writing_named, meta.roomSpeaker)
                                    else stringResource(R.string.chat_writing),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = LocalContentColor.current.copy(alpha = 0.85f),
                                )
                            }
                        } else if (voice && !active) {
                            // A voice reply: the player first, its text (the transcript) on request.
                            VoiceSection(message) { available -> voicePlayable = available }
                            if (shown.isNotEmpty()) {
                                val showText = transcriptOpen || voicePlayable == false
                                if (voicePlayable != false) TextButton({ transcriptOpen = !transcriptOpen },
                                    Modifier.testTag("voice-transcript-toggle"), contentPadding = PaddingValues(horizontal = 4.dp)) {
                                    Text(stringResource(if (transcriptOpen) R.string.chat_voice_transcript_hide else R.string.chat_voice_transcript_show),
                                        style = MaterialTheme.typography.labelMedium)
                                }
                                androidx.compose.animation.AnimatedVisibility(showText, enter = androidx.compose.animation.fadeIn(LocalMotion.current.quick()), exit = androidx.compose.animation.fadeOut(LocalMotion.current.quick(120))) {
                                    Box(Modifier.testTag("voice-transcript")) {
                                        androidx.compose.runtime.CompositionLocalProvider(LocalReplySources provides replySources) {
                                            Markdown(shown, citations = meta.citations, streaming = false,
                                                onCitation = { source = it }, selectionId = message.id)
                                        }
                                    }
                                }
                            }
                        } else if (shown.isNotEmpty() || status == GenerationState.Streaming) {
                            val smooth = LocalSmoothStreaming.current
                            androidx.compose.runtime.CompositionLocalProvider(LocalReplySources provides replySources) {
                                if (smooth) SmoothMarkdown(shown, status, meta.citations, onCitation = { source = it }, selectionId = message.id,
                                    fromStart = waited[0], onSettled = { textSettled = it })
                                else Markdown(shown, citations = meta.citations, streaming = status == GenerationState.Streaming,
                                    onCitation = { source = it }, selectionId = message.id)
                            }
                            // A voice still being made (or that failed) for this finished text.
                            if (!active) VoiceSection(message) {}
                        }
                    }
                }
            }
        }
        // A device action (an alarm, a call) is an act with its own outcome and confirmation: its card stays under the reply.
        if (actionTools.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { actionTools.forEach { ToolCard(it) } }
        }
        // FILE-01: files this reply's tools made, as cards (open, save as, share). FILE-09: they come once the text is all shown,
        // as the actions do: drawn when the file was made, each line written after it pushed the card down (Mark, 2026-10-26: the
        // XLSX made mid-run, then a whole report streamed above it). While the run works, the tool line above says «Створюю файл…».
        if (meta.files.isNotEmpty())
            androidx.compose.animation.AnimatedVisibility(!active && textSettled, enter = androidx.compose.animation.fadeIn(LocalMotion.current.quick(150)), exit = androidx.compose.animation.ExitTransition.None) {
                GeneratedFiles(meta.files)
            }
        val images = remember(message.images) { JSONArray(message.images).strings() }
        val generatingImage = meta.mode == "image" && images.isEmpty() && (status == GenerationState.Connecting || status == GenerationState.Preparing || status == GenerationState.ToolCall)
        var generationSeen by rememberSaveable(message.id) { mutableStateOf(false) }
        var revealPresented by rememberSaveable(message.id) { mutableStateOf(false) }
        var uiDeliveredLogged by rememberSaveable(message.id) { mutableStateOf(false) }
        SideEffect { if (generatingImage) generationSeen = true }
        LaunchedEffect(message.id, images) {
            if (images.isNotEmpty() && !uiDeliveredLogged) {
                uiDeliveredLogged = true
                dev.flak.ai.domain.background.JobLog.event(
                    "IMAGE_DELIVERY_STAGE",
                    meta.visual?.optString("traceId")?.takeIf { it.isNotBlank() } ?: message.id,
                    "stage=uiDelivered localId=${message.id} count=${images.size}",
                )
            }
        }
        if (generatingImage || images.isNotEmpty()) {
            // A single measured box owns every stage. The actual decoded result appears strongly
            // blurred beneath the canvas, then the canvas fades and focus resolves. No second
            // AnimatedContent tree can briefly duplicate or resize the card at the handoff.
            val motion = LocalMotion.current
            val playReveal = generationSeen && !revealPresented && !motion.reduced
            var loaded by remember(message.id, message.images) { mutableStateOf(!playReveal) }
            LaunchedEffect(message.id, images, playReveal) {
                if (images.isNotEmpty() && !loaded) {
                    kotlinx.coroutines.delay(1200L)
                    loaded = true
                }
            }
            val canvasAlpha by animateFloatAsState(
                if (generatingImage || images.isNotEmpty() && playReveal && !loaded) 1f else 0f,
                animationSpec = motion.quick(300),
                label = "canvas-reveal",
            )
            val imageBlur by animateDpAsState(
                if (playReveal && (canvasAlpha > 0.02f || !loaded)) 24.dp else 0.dp,
                animationSpec = motion.quick(420),
                label = "result-focus",
            )
            LaunchedEffect(loaded, canvasAlpha, images) {
                if (images.isNotEmpty() && loaded && canvasAlpha <= 0.02f) revealPresented = true
            }
            val screenHeightDp = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                val side = rememberImagePanelSide(maxWidth)
                val maxHeight = kotlin.math.max(screenHeightDp * 0.55f, side.value / 0.42f).dp
                val firstCachedRatio = remember(images, meta.expectedAspectRatio) {
                    images.firstOrNull()?.let { ImageBounds.cachedRatio(it.substringAfter('|')) }
                        ?: meta.expectedAspectRatio
                        ?: 0.75f
                }
                val (expectedW, expectedH) = remember(firstCachedRatio, side, maxHeight, images.size) {
                    if (images.size > 1) fitBox(firstCachedRatio, side * 0.72f, 240.dp)
                    else fitBox(firstCachedRatio, side, maxHeight)
                }
                val phase = when {
                    images.isNotEmpty() && loaded -> GenerationPhase.FINISHING
                    images.isNotEmpty() -> GenerationPhase.GENERATING
                    status == GenerationState.Connecting -> GenerationPhase.CONNECTING
                    status == GenerationState.ToolCall -> GenerationPhase.GENERATING
                    else -> GenerationPhase.START
                }
                Column {
                    Box(if (images.isEmpty()) Modifier.size(expectedW, expectedH) else Modifier) {
                        key("result") {
                            if (images.isNotEmpty()) {
                                GeneratedGrid(images, onOpenImage, imageBlur) { loaded = true }
                            }
                        }
                        key("flow") {
                            if (generatingImage || canvasAlpha > 0.001f) {
                                GenerationFlow(
                                    phase,
                                    Modifier
                                        .matchParentSize()
                                        .graphicsLayer { alpha = canvasAlpha },
                                    settling = images.isNotEmpty(),
                                )
                            }
                        }
                    }
                }
            }
        }
        // A photo made from a prompt rewritten after the generator's refusal says so (the user, 2026-10-16): FlaK's note, never
        // the character's words.
        if (images.isNotEmpty() && meta.visual?.optBoolean(dev.flak.ai.domain.visual.ReplaySnapshot.AFTER_REFUSAL) == true)
            Text(stringResource(R.string.img_after_refusal), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp).testTag("image-after-refusal"))
        // PSY-13 (audit 9.5.0): a voice message she was asked for and that could not be made — FlaK's note, never her words.
        if (rawMeta.optBoolean(dev.flak.ai.domain.character.VOICE_FAILURE))
            Text(stringResource(R.string.chat_voice_not_made), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp).testTag("voice-not-made"))
        val framingStatus = meta.visual?.optString("framingStatus").orEmpty()
        if (images.isNotEmpty() && !active && framingStatus == dev.flak.ai.domain.visual.AnatomyConsistency.FRAMING_CROPPED) {
            val outOfFrame = remember(meta.visual) {
                val arr = meta.visual?.optJSONArray("outOfFrame")
                if (arr == null) emptyList()
                else List(arr.length()) { arr.optString(it).trim() }.filter { it.isNotBlank() }
            }
            val photoActions = LocalPhotoActions.current
            val widerAction = photoActions?.widerFraming
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 6.dp).testTag("cropped-frame-banner"),
            ) {
                Text(
                    if (outOfFrame.isNotEmpty()) stringResource(R.string.chat_cropped_frame_note, outOfFrame.joinToString(", "))
                    else stringResource(R.string.chat_cropped_frame_note_generic),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (widerAction != null) {
                    TextButton(
                        onClick = { widerAction(message) },
                        modifier = Modifier.testTag("wider-framing-action"),
                    ) {
                        Text(stringResource(R.string.chat_retry_wider_framing), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        // No caption for a photo made without her face (the user, 2026-10-26: «не потрібен той надпис взагалі»): it stays in
        // `visual.noFaceReference` for diagnosis, and the profile says it where the references are set.
        if (generatingImage)
            ImageStageStatus(message.diagnostics.ifBlank { stringResource(R.string.chat_phase_generating) }, rawMeta.optString("imagePhase"),
                rawMeta.optLong("imagePhaseStartedAt", message.created))
        if (video.isNotBlank()) GeneratedVideo(video)
        else if (meta.mode == "video" && active) {
            GenerationFlow(
                when (status) {
                    GenerationState.Connecting -> GenerationPhase.CONNECTING
                    GenerationState.ToolCall -> GenerationPhase.GENERATING
                    else -> GenerationPhase.START
                },
                Modifier.fillMaxWidth().padding(top = 10.dp).aspectRatio(16f / 9f).testTag("video-generation-preview"),
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    ImageStageStatus(message.diagnostics.ifBlank { stringResource(R.string.video_generating) }, "video", message.created)
                }
                // The character's own video runs beside the chat; it has its own Stop.
                if (rawMeta.optBoolean("ownVideo"))
                    LocalPhotoActions.current?.let { a -> TextButton({ a.stopVideo(message) }, Modifier.testTag("stop-own-video")) { Text(stringResource(R.string.video_stop)) } }
            }
        }
        // One failure chain → one compact card. The error that ended the turn wins; an image
        // failure is its operation context, not a second card.
        val failure: Pair<NormalizedError, Boolean>? =
            meta.error?.let { it to false }
                ?: meta.imageFailure?.let { it to true }
                ?: if (status == GenerationState.Failed && message.diagnostics.isNotBlank()) NormalizedError(ErrorKind.Unknown, message.diagnostics.lineSequence().first(), raw = message.diagnostics) to false else null
        failure?.let { (error, imageOnly) ->
            Spacer(Modifier.height(10.dp))
            val actions = LocalPhotoActions.current
            val failureContext = LocalContext.current
            val alternativeRefused = remember(message.meta) { alternativeWasRefused(rawMeta) }
            val view = remember(error, meta.imageFailure, meta.noImageModel, alternativeRefused) { dev.flak.ai.domain.FailurePresenter.present(failureContext, error, if (meta.imageFailure != null) dev.flak.ai.domain.FailureOperation.IMAGE else dev.flak.ai.domain.FailureOperation.ANSWER, meta.noImageModel, meta.adaptationTried, alternativeRefused) }
            FailureCard(
                view,
                onRetry =
                    when {
                        running -> null
                        // FREE-01: a text reply the provider refused can be asked again (another host, another sample) — the user's
                        // choice, never FlaK's. A refused photo keeps «Альтернатива» and another generator (IMG-05: never the same one).
                        view.category == dev.flak.ai.domain.FailureCategory.CONTENT_BLOCKED && view.operation == dev.flak.ai.domain.FailureOperation.IMAGE -> null
                        // The same refused request again would be refused again: «Альтернатива» or another generator.
                        view.category == dev.flak.ai.domain.FailureCategory.REFUSED_UNCHANGED -> null
                        // A photo-policy hold (limit / disabled photo type) is a FlaK-side decision:
                        // repeating the same request cannot lift it, so no Retry is offered.
                        view.category == dev.flak.ai.domain.FailureCategory.PHOTO_POLICY -> null
                        imageOnly -> actions?.let { a -> { a.retry(message) } }
                        item.last -> onRetry
                        else -> null
                    },
                onChangeModel = if (meta.imageFailure != null) actions?.let { a -> { a.changeModel(message) } } else actions?.changeTextModel,
                suggested =
                    rawMeta.optJSONObject("imageFailure")
                        ?.takeIf { !running && it.optString("suggestedModel").isNotBlank() }
                        ?.let { f -> actions?.let { a -> f.optString("suggestedModelName").ifBlank { f.optString("suggestedModel") } to { a.useModel(f.optString("suggestedModel"), message) } } },
                onBriefModel = if (meta.imageFailure != null) actions?.pickBriefModel else null,
                imageDetails = rawMeta.optJSONObject("imageFailure"),
                // Only the provider's own refusal of an image: FlaK's own checks are not reworded around.
                onAlternative = if (!running && alternativeOffered(view, meta.imageFailure != null)) actions?.let { a -> { a.alternative(message) } } else null,
                // The stream broke after part of the reply came (a network cut, a provider error mid-answer): the model goes on
                // from what the user sees, as after Stop. The provider cannot resume its own stream (ChatGPT's StreamHandoff is theirs).
                // A shared chat's line is not gone on with (ROOM-10): the user writes and the room answers.
                onContinue = if (!running && item.last && !imageOnly && meta.mode.isBlank() && shown.isNotBlank() && meta.roomSpeaker.isBlank()) onContinue else null,
                onRetryWithoutHost = if (!running && item.last && retriesWithoutHost(view)) actions?.retryWithoutHost?.let { retry -> { retry(view.downstream) } } else null,
                onOpenKeys = actions?.openKeys,
            )
        }
        if (meta.mode == "video" && item.last && !running && video.isBlank() && failure == null &&
            rawMeta.optString("videoJobId").isNotBlank() && !rawMeta.optBoolean("videoTerminalFailure")) {
            TextButton(onRetry) { Text(stringResource(R.string.video_resume)) }
        }
        if (meta.mode != "video" && item.last && !running && failure == null && (status == GenerationState.Cancelled || meta.truncated)) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        meta.truncated -> stringResource(R.string.chat_truncated_by_tokens)
                        message.diagnostics.isNotBlank() -> message.diagnostics
                        // Stopped before a word of the reply came, while the model reasoned.
                        meta.reasoning && shown.isBlank() -> stringResource(R.string.chat_reasoning_stopped)
                        else -> stringResource(R.string.chat_generation_stopped)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (meta.roomSpeaker.isBlank()) TextButton(onContinue) { Text(stringResource(R.string.chat_continue)) }
            }
        }
        // FLAK-01 (the user, 2026-10-22: «Якщо відмову повертає зовнішня модель, покажи це як обмеження провайдера. Не приписуй його
        // самому Flak»): a reply the provider marked as a refusal or cut by its own filter said so only in «Деталі»; a cut answer read
        // as FlaK's failure. In the main, project and agent chats it is said under the reply; a character's stays in its model sheet.
        if (LocalBrandedWaiting.current && meta.providerStopped && !running && failure == null) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.chat_provider_stopped, listOf(meta.finishReason, meta.servedBy).filter { it.isNotBlank() }.joinToString(" · ")),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("provider-stopped"),
            )
        }
        // Actions belong to this message; the only model name is above the response.
        // reserved while the answer is being generated so nothing below shifts when the icons appear.
        // Model name is one line + ellipsis; actions follow the supplied reference: Copy, Share, More, Sources.
        val imageResult = meta.mode == "image" && images.isNotEmpty()
        if (shown.isNotBlank() || images.isNotEmpty() || video.isNotBlank() || active && !isMediaTurn)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = ChatSurfaceTokens.bubbleActionGap)
                    .heightIn(min = 48.dp)
                    .graphicsLayer { alpha = if (active || !textSettled) 0f else 1f },
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Action buttons on the left, model name on the right (clickable → identity sheet).
                @Composable
                fun Action(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean = true, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant, modifier: Modifier = Modifier, onClick: () -> Unit) =
                    IconButton(onClick, enabled = enabled && !active && textSettled, modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) { Icon(icon, label, Modifier.size(16.dp), tint = tint) }
                val feedbackAction = LocalMessageFeedback.current
                val readAloud = LocalReadAloud.current
                val reading = LocalReadingMessageId.current == message.id
                var menu by remember { mutableStateOf(false) }; val openMenu = rememberImeSafeOpener { menu = true }
                val shareScope = rememberCoroutineScope()
                if (imageResult) {
                    Action(themedIcon("copy", Icons.Outlined.ContentCopy), stringResource(R.string.chat_copy_image)) { copyImageFile(context, images.first()) }
                    LocalPhotoActions.current?.let { photo ->
                        Action(themedIcon("retry", Icons.Outlined.Refresh), stringResource(R.string.chat_regenerate), enabled = !running) { photo.regenerate(message) }
                        if (photo.animate != null) {
                            Action(Icons.Outlined.Movie, stringResource(R.string.chat_animate_photo), enabled = !running, modifier = Modifier.testTag("animate-photo")) { photo.animate.invoke(message) }
                        }
                    }
                    Action(Icons.Outlined.Share, stringResource(R.string.chat_share_image)) { dev.flak.ai.ui.components.shareImageFile(context, images.first(), scope = shareScope) }
                 } else if (video.isNotBlank()) {
                     Action(Icons.Outlined.Share, stringResource(R.string.chat_share)) {
                         shareScope.launch { shareFile(context, File(video.substringAfter('|')), "video/mp4") }
                     }
                 } else {
                     val copyAnswerLabel = stringResource(R.string.chat_copy_answer)
                     Action(themedIcon("copy", Icons.Outlined.ContentCopy), copyAnswerLabel) { copyToClipboard(context, shown, copyAnswerLabel) }
                    val readAloudLabel = stringResource(if (reading) R.string.chat_stop_reading else R.string.chat_read_aloud)
                    if (readAloud != null) Action(if (reading) themedIcon("stop", Icons.Outlined.StopCircle) else themedIcon("readAloud", Icons.Outlined.VolumeUp), readAloudLabel) { readAloud(message, shown) }
                    val shareLabel = stringResource(R.string.chat_share)
                    Action(Icons.Outlined.Share, shareLabel) { shareMessage(context, shown) }
                }
                Box {
                    Action(themedIcon("more", Icons.Outlined.MoreVert), stringResource(R.string.chat_more_actions), onClick = openMenu)
                    dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                         val regenerateLabel = stringResource(R.string.chat_regenerate)
                         val goodAnswerLabel = stringResource(R.string.chat_good_answer)
                         val badAnswerLabel = stringResource(R.string.chat_bad_answer)
                         val copyTextLabel = stringResource(R.string.chat_copy_text)
                         val branchFromAnswerLabel = stringResource(R.string.chat_branch_from_answer)
                         val rememberLabel = stringResource(R.string.chat_remember)
                         // Groups: regenerate · feedback · text/branch/memory/details · delete (last, apart).
                         if (!imageResult && meta.mode != "video" && item.last) dev.flak.ai.ui.components.FlakMenuItem(regenerateLabel, { menu = false; onRetry() }, themedIcon("retry", Icons.Outlined.Refresh), enabled = !running)
                         if (imageResult) LocalPhotoActions.current?.animate?.let { animate ->
                             dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_animate_photo), { menu = false; animate(message) }, Icons.Outlined.Movie, enabled = !running)
                         }
                         if (feedbackAction != null) {
                             dev.flak.ai.ui.components.FlakMenuItem(goodAnswerLabel, { menu = false; feedbackAction(message, "up") }, Icons.Outlined.ThumbUp, selected = message.feedback == "up")
                             dev.flak.ai.ui.components.FlakMenuItem(badAnswerLabel, { menu = false; feedbackAction(message, "down") }, Icons.Outlined.ThumbDown, selected = message.feedback == "down")
                             dev.flak.ai.ui.components.FlakMenuDivider()
                         }
                         if (imageResult && shown.isNotBlank()) dev.flak.ai.ui.components.FlakMenuItem(copyTextLabel, { menu = false; copyToClipboard(context, shown, copyTextLabel) }, themedIcon("copy", Icons.Outlined.ContentCopy))
                         if (!imageResult) dev.flak.ai.ui.components.FlakMenuItem(branchFromAnswerLabel, { menu = false; onBranch(message) }, Icons.AutoMirrored.Filled.CallSplit)
                         LocalRememberMessage.current?.let { remember ->
                             dev.flak.ai.ui.components.FlakMenuItem(rememberLabel, { menu = false; remember(message) }, Icons.Outlined.BookmarkAdd)
                         }
                         if (!imageResult) LocalRoleMark.current?.let { mark ->
                             val byModel = dev.flak.ai.domain.outOfRole(message)
                             dev.flak.ai.ui.components.FlakMenuItem(stringResource(if (byModel) R.string.chat_mark_character else R.string.chat_mark_model),
                                 { menu = false; mark(message, !byModel) }, if (byModel) Icons.Outlined.Face else Icons.Outlined.TheaterComedy)
                         }
                         if (!imageResult && markedOwn) LocalModelOwnMark.current?.let { keep ->
                             dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_mark_development), { menu = false; keep(message) }, Icons.Outlined.Face)
                         }
                        dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_answer_details), { menu = false; info = true }, Icons.Outlined.Info)
                        dev.flak.ai.ui.components.FlakMenuDivider()
                        dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_delete), { menu = false; deleting = true }, themedIcon("delete", Icons.Outlined.Delete), destructive = true)
                    }
                }
                if (meta.citations.isNotEmpty())
                    Row(
                        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = stringResource(R.string.chat_sources)) { sources = true }.padding(horizontal = 5.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(dev.flak.ai.ui.components.ReferenceGlyphs.sources, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.chat_sources), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                if (inspection != null && !active) PromptDisclosure(promptOpen, togglePrompt)
            }
        else if (inspection != null && !active) Row(Modifier.offset(x = (-10).dp)) { PromptDisclosure(promptOpen, togglePrompt) }
        if (inspection != null) PromptInspectorPanel(inspection, promptOpen) { promptOpen = false }
    }
    source?.let { n -> meta.citations.getOrNull(n - 1)?.let { SourceSheet(listOf(it), n) { source = null } } ?: run { source = null } }
    if (sources) SourceSheet(meta.citations, null) { sources = false }
    pillSources?.let { SourceSheet(it, null, from = meta.citations) { pillSources = null } }
    if (info) MessageInfoSheet(message, meta) { info = false }
    if (modelDetails) dev.flak.ai.ui.models.ModelIdentitySheet(identity,
        flakMark = when { markedModel -> stringResource(R.string.chat_out_of_role_caption); markedOwn -> stringResource(R.string.chat_model_own_caption); else -> "" },
        timing = meta.replyTiming.takeIf { meta.mode != "image" }) { modelDetails = false }
    if (deleting) ConfirmDialog(stringResource(R.string.chat_delete_message_title), stringResource(R.string.chat_delete_message_body), dismiss = { deleting = false }) { onDelete(message) }
}

@android.annotation.SuppressLint("ConfigurationScreenWidthHeight")
@Composable
fun GeneratedGrid(images: List<String>, onOpen: (String) -> Unit, imageBlur: androidx.compose.ui.unit.Dp = 0.dp, onFirstLoaded: () -> Unit = {}) {
    val single = images.size == 1
    val useAsReference = LocalUseAsReference.current
    val sharedScope = LocalImageSharedScope.current
    val visibilityScope = LocalImageVisibilityScope.current
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val screenHeightDp = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val side = rememberImagePanelSide(maxWidth)
    val maxHeight = kotlin.math.max(screenHeightDp * 0.55f, side.value / 0.42f).dp
    // Each image container wraps its exact aspect-fitted (w, h) bounds so portrait, landscape,
    // and square photos render cleanly without empty letterbox bars on the sides or top/bottom.
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        images.forEachIndexed { index, value ->
            var menu by remember { mutableStateOf(false) }; val openMenu = rememberImeSafeOpener { menu = true }
            val path = value.substringAfter('|')
            key(path) {
            val cached = remember(path) { ImageBounds.cachedRatio(path) }
            val asyncRatio by produceState(initialValue = cached, key1 = path) {
                this.value = cached
                if (this.value == null) this.value = withContext(Dispatchers.IO) { ImageBounds.ratio(path) }
            }
            var decodedRatio by remember(path) { mutableStateOf<Float?>(null) }
            val ratio = decodedRatio ?: asyncRatio
            val (w, h) = if (single) fitBox(ratio, side, maxHeight) else fitBox(ratio, side * 0.72f, 240.dp)
            Box {
                AsyncImage(
                    File(path),
                    stringResource(R.string.chat_generated_image),
                    Modifier.size(w, h)
                        .clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.panel))
                        .then(if (ratio == null) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier)
                        .blur(imageBlur)
                        .testTag(if (index == 0) "generated-image-0" else "generated-image-$index")
                        .combinedClickable(
                            onClickLabel = stringResource(R.string.chat_open_image),
                            onLongClickLabel = stringResource(R.string.chat_image_actions),
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                openMenu()
                            },
                        ) { onOpen(value) },
                    contentScale = if (ratio != null) ContentScale.Crop else ContentScale.Fit,
                    onSuccess = { state ->
                        val intrinsic = state.painter.intrinsicSize
                        if (intrinsic.width > 0f && intrinsic.height > 0f) {
                            val intrinsicRatio = intrinsic.width / intrinsic.height
                            if (ratio == null || kotlin.math.abs(ratio - intrinsicRatio) > 0.02f) {
                                decodedRatio = intrinsicRatio
                            }
                        }
                        if (index == 0) onFirstLoaded()
                    },
                    onError = { if (index == 0) onFirstLoaded() },
                )
                dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                    dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_share), { menu = false; dev.flak.ai.ui.components.shareImageFile(context, value) }, Icons.Outlined.Share)
                    if (useAsReference != null) dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_edit_this_image), { menu = false; useAsReference(value) }, Icons.Outlined.AdsClick)
                }
            }
            }
        }
    }
    }
}

private fun toolIcon(name: String) =
    when (name) {
        "web_search" -> Icons.Outlined.TravelExplore
        "url_reader" -> Icons.Outlined.Article
        "calculator" -> Icons.Outlined.Calculate
        "project_search" -> Icons.Outlined.FolderOpen
        "file_reader" -> Icons.Outlined.Description
        "generate_image", "generate_character_image" -> Icons.Outlined.Image
        "start_research", "check_research_status", "read_research_report" -> Icons.Outlined.TravelExplore
        "http_request" -> Icons.Outlined.Api
        "current_datetime" -> Icons.Outlined.Schedule
        "fallback" -> Icons.Outlined.SwapHoriz
        dev.flak.ai.domain.files.FileTools.CREATE -> Icons.Outlined.NoteAdd
        dev.flak.ai.domain.files.FileTools.EXPORT -> Icons.Outlined.FileDownload
        else -> Icons.Outlined.Build
    }

@Composable
private fun toolTitle(name: String, arguments: String): String {
    val a = remember(arguments) { runCatching { JSONObject(arguments) }.getOrNull() }
    return when (name) {
        "web_search" -> stringResource(R.string.chat_tool_searching, a?.optString("query") ?: "")
        "url_reader" -> stringResource(R.string.chat_tool_reading_source, a?.optString("url")?.substringAfter("://")?.substringBefore('/') ?: "")
        "calculator" -> stringResource(R.string.chat_tool_calculating, a?.optString("expression")?.ifBlank { null } ?: arguments.take(60))
        "project_search" -> stringResource(R.string.chat_tool_project_search, a?.optString("query") ?: "")
        "file_reader" -> stringResource(R.string.chat_tool_analyzing_file, a?.optString("name")?.ifBlank { stringResource(R.string.chat_tool_file_list) } ?: "")
        "generate_image" -> stringResource(R.string.chat_tool_generating_image)
        "http_request" -> stringResource(R.string.chat_tool_api_call, a?.optString("method") ?: "", a?.optString("path") ?: "")
        "current_datetime" -> stringResource(R.string.chat_tool_datetime)
        "start_research" -> stringResource(R.string.chat_tool_start_research, a?.optString("question") ?: "")
        "check_research_status" -> stringResource(R.string.chat_tool_check_research)
        "read_research_report" -> stringResource(R.string.chat_tool_read_report)
        "generate_character_image" -> stringResource(R.string.chat_tool_creating_photo)
        "fallback" -> stringResource(R.string.chat_tool_fallback, arguments)
        else -> name
    }
}

/** Device action outcome as a short lowercase status word; unknown statuses pass through. */
@Composable
private fun actionStatusLabel(status: String): String =
    when (status) {
        "SUCCESS" -> stringResource(R.string.chat_action_status_success)
        "OPENED_UI" -> stringResource(R.string.chat_action_status_opened)
        "CANCELLED" -> stringResource(R.string.chat_action_status_cancelled)
        "PERMISSION_DENIED" -> stringResource(R.string.chat_action_status_permission_denied)
        "UNAVAILABLE" -> stringResource(R.string.chat_action_status_unavailable)
        "INVALID_ARGUMENTS" -> stringResource(R.string.chat_action_status_invalid_arguments)
        "FAILED" -> stringResource(R.string.chat_action_status_failed)
        else -> status.lowercase()
    }

/** Compact card for a real device action: what was requested and what actually happened. */
@Composable
private fun DeviceActionCard(name: String, arguments: String, running: Boolean, result: String, awaitingConfirmation: Boolean = false) {
    val action = remember(name) { dev.flak.ai.domain.android.ActionCatalog.find(name) }
    val args = remember(arguments) { runCatching { JSONObject(arguments) }.getOrDefault(JSONObject()) }
    val outcome = remember(result) { runCatching { JSONObject(result) }.getOrNull() }
    val status = outcome?.optString("status").orEmpty()
    val data = outcome?.optJSONObject("data")
    val disabledToken = data?.takeIf { it.optString("reason") == "TOOL_DISABLED" }?.optString("token").orEmpty()
    val settingsRoute = data?.optString("settingsRoute").orEmpty()
    val openSettings = LocalDeviceActionSettings.current
    val resume = LocalResumeDeviceAction.current
    val actionContext = LocalContext.current
    val (title, detail, _) = remember(name, arguments) { action?.confirmation?.invoke(dev.flak.ai.domain.UiText.of(actionContext), dev.flak.ai.domain.android.ActionArgs(args)) ?: Triple(name, "", "") }
    var expanded by remember { mutableStateOf(false) }
    val ok = status == "SUCCESS" || status == "OPENED_UI"
    if (disabledToken.isNotBlank()) {
        val label = stringResource(if (name == "take_photo" || name == "record_video") R.string.chat_camera_disabled else R.string.chat_action_disabled)
        FlakNotice(dev.flak.ai.data.Notices.Notice(label, actionLabel = if (settingsRoute.isNotBlank()) stringResource(R.string.chat_enable) else null,
            tone = dev.flak.ai.data.Notices.Tone.WARNING),
            onAction = if (settingsRoute.isNotBlank()) ({ openSettings?.invoke(settingsRoute) }) else null,
            modifier = Modifier.fillMaxWidth().testTag("device-action-disabled"))
        return
    }
    val palette = noticePalette(MaterialTheme.colorScheme, dev.flak.ai.ui.theme.LocalThemeSemanticColors.current,
        if (running || ok) dev.flak.ai.data.Notices.Tone.INFO else dev.flak.ai.data.Notices.Tone.ERROR)
    Surface(
        shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact),
        color = palette.container,
        contentColor = palette.title,
        modifier = Modifier.fillMaxWidth().animateContentSize(LocalMotion.current.spring()),
        onClick = { expanded = !expanded },
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.PhoneAndroid, null, Modifier.size(18.dp), tint = palette.icon)
                Spacer(Modifier.width(10.dp))
                Text(
                    listOf(title, detail.lineSequence().firstOrNull().orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (awaitingConfirmation) Text(stringResource(R.string.chat_action_status_pending), style = MaterialTheme.typography.labelMedium, color = palette.action,
                    modifier = Modifier.testTag("device-action-pending"))
                else if (running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else Text(actionStatusLabel(status), style = MaterialTheme.typography.labelMedium, color = palette.action)
            }
            if (expanded && outcome != null) {
                Spacer(Modifier.height(6.dp))
                // Confirmation outcomes are explained in the user's language, not as engine text.
                val explained = when (data?.optString("reason")) {
                    dev.flak.ai.domain.android.ActionResult.REASON_USER_DECLINED -> stringResource(R.string.chat_action_declined)
                    dev.flak.ai.domain.android.ActionResult.REASON_CONFIRMATION_UNAVAILABLE -> stringResource(R.string.chat_action_confirmation_unavailable)
                    dev.flak.ai.domain.android.ActionResult.REASON_CONFIRMATION_TIMEOUT -> stringResource(R.string.chat_action_confirmation_timeout)
                    else -> null
                }
                Text(explained ?: outcome.optString("message"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (explained == null) outcome.optJSONObject("data")?.takeIf { it.length() > 0 && disabledToken.isBlank() }?.let { Text(it.toString(2).take(2000), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            }
            if (disabledToken.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(outcome?.optString("message").orEmpty(), style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { openSettings?.invoke(settingsRoute) }) { Text(stringResource(R.string.chat_enable)) }
                    TextButton(onClick = { resume?.invoke(disabledToken) }) { Text(stringResource(R.string.chat_continue_after_enabling)) }
                }
            }
        }
    }
}

private fun toolName(m: Message) = runCatching { JSONObject(m.text).optString("tool") }.getOrNull() ?: m.text.substringBefore('\n')

/** A calculation as a person writes it: «3.5 × 16.5 + 1.8 × 4.3 = 65.49». */
internal fun readableCalculation(arguments: String, result: String): String {
    val expression = runCatching { JSONObject(arguments).optString("expression") }.getOrNull()?.ifBlank { null } ?: arguments
    val shown = expression.trim().replace(CALC_MUL_REGEX, " × ").replace(CALC_DIV_REGEX, " ÷ ")
    return if (result.isBlank()) shown else "$shown = $result"
}

/** The folded line: which tools the model used and how many times, in the order first used. */
@Composable
private fun ToolUseSummary(tools: List<Message>) {
    var expanded by rememberSaveable(tools.first().id) { mutableStateOf(false) }
    val running = tools.any { runCatching { JSONObject(it.text).optString("status") }.getOrNull() == "running" }
    val counts = tools.groupingBy(::toolName).eachCount()
    val parts = mutableListOf<String>()
    for ((name, n) in counts) parts += toolShortName(name) + if (n > 1) " ×$n" else ""
    val statuses = tools.map { runCatching { JSONObject(it.text).optString("status") }.getOrNull().orEmpty() }
    // A step that only makes files says where the file stands, as ChatGPT's «Creating file / Created file» does.
    val title = when {
        counts.keys.any { it !in dev.flak.ai.domain.files.FileTools.MAKES_FILES } -> stringResource(R.string.chat_tools_used, parts.joinToString(", "))
        running -> stringResource(R.string.chat_file_creating)
        statuses.all { it == "failed" || it == "cancelled" } -> stringResource(R.string.chat_file_failed)
        // ChatGPT's «Created file» says nothing of two: more than one is counted (the user's two files read «Файл створено»).
        else -> statuses.count { it != "failed" && it != "cancelled" }.let { made -> if (made > 1) pluralStringResource(R.plurals.chat_files_created, made, made) else stringResource(R.string.chat_file_created) }
    }
    val motion = LocalMotion.current
    Column(Modifier.fillMaxWidth().animateContentSize(motion.spring()).padding(bottom = 6.dp).testTag("tool-use-summary")) {
        Row(
            Modifier.clickable(onClickLabel = stringResource(if (expanded) R.string.chat_collapse else R.string.chat_expand)) { expanded = !expanded }
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (running) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp)
            else Icon(toolIcon(counts.keys.first()), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(title, style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (expanded) Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { tools.forEach { ToolCard(it) } }
    }
}

@Composable
private fun toolShortName(name: String): String = when (name) {
    "calculator" -> stringResource(R.string.chat_tool_name_calculator)
    "web_search" -> stringResource(R.string.chat_tool_name_web_search)
    "url_reader" -> stringResource(R.string.chat_tool_name_url_reader)
    "current_datetime" -> stringResource(R.string.chat_tool_name_datetime)
    "project_search", "file_reader" -> stringResource(R.string.chat_tool_name_files)
    "chat_history" -> stringResource(R.string.chat_tool_name_history)
    "export_conversation", "create_file" -> stringResource(R.string.chat_tool_name_file)
    else -> name
}

@Composable
fun ToolCard(message: Message) {
    val record = remember(message.text) { runCatching { JSONObject(message.text) }.getOrNull() }
    val name = record?.optString("tool") ?: message.text.substringBefore('\n')
    if (name in dev.flak.ai.domain.android.ActionCatalog.names) {
        val state = record?.optString("status")
        DeviceActionCard(name, record?.optString("arguments").orEmpty(), state == "running" || state == "pending", record?.optString("result").orEmpty(), awaitingConfirmation = state == "pending")
        return
    }
    val status = record?.optString("status") ?: "done"
    val result = record?.optString("result") ?: message.text.substringAfter('\n', "")
    var expanded by remember { mutableStateOf(false) }
    val motion = LocalMotion.current
    Surface(
        shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth().animateContentSize(motion.spring()),
        onClick = { expanded = !expanded },
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(toolIcon(name), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(
                    if (name == "calculator" && status != "running") readableCalculation(record?.optString("arguments").orEmpty(), result)
                    else toolTitle(name, record?.optString("arguments") ?: ""),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                when (status) {
                    "running" -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    "failed" -> Icon(Icons.Outlined.ErrorOutline, stringResource(R.string.chat_tool_error), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                    "cancelled" -> Icon(Icons.Outlined.Block, stringResource(R.string.chat_tool_cancelled), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> Icon(Icons.Outlined.Check, stringResource(R.string.chat_done), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, stringResource(if (expanded) R.string.chat_collapse else R.string.chat_expand), Modifier.size(20.dp))
            }
            if (expanded) {
                Spacer(Modifier.height(8.dp))
                if (!record?.optString("arguments").isNullOrBlank())
                    Text(record!!.optString("arguments"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (result.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(result.take(4000), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

/** «Запропонувати альтернативу»: only for an image the provider itself refused, never FlaK's own checks. */
/**
 * IMG-160: the photo's current failure is its confirmed «Альтернатива» refused again — a retry keeps the attempt it replaced in
 * `photoAttempts` with `then = alternative`, and the alternative's own refusal is the `imageFailure`.
 */
internal fun alternativeWasRefused(meta: JSONObject): Boolean {
    if (meta.optJSONObject("imageFailure") == null) return false
    val attempts = meta.optJSONArray(dev.flak.ai.domain.PHOTO_ATTEMPTS) ?: return false
    return attempts.length() > 0 && attempts.optJSONObject(attempts.length() - 1)?.optString("then") == "alternative"
}

internal fun alternativeOffered(view: dev.flak.ai.domain.FailureView, imageFailure: Boolean): Boolean =
    imageFailure && (view.category == dev.flak.ai.domain.FailureCategory.CONTENT_BLOCKED && view.source == dev.flak.ai.domain.FailureSource.PROVIDER ||
        view.category == dev.flak.ai.domain.FailureCategory.REFUSED_UNCHANGED)

/** PROV-01: a text reply an OpenRouter host refused for its content, the host named: offered once more without that host. */
internal fun retriesWithoutHost(view: dev.flak.ai.domain.FailureView): Boolean =
    view.category == dev.flak.ai.domain.FailureCategory.CONTENT_BLOCKED && view.operation == dev.flak.ai.domain.FailureOperation.ANSWER &&
        view.downstream.isNotBlank() && view.gateway.equals("OpenRouter", ignoreCase = true)

@Composable
internal fun failureSourceLabel(view: dev.flak.ai.domain.FailureView): String = when (view.source) {
    dev.flak.ai.domain.FailureSource.LOCAL -> stringResource(R.string.failure_source_local)
    dev.flak.ai.domain.FailureSource.TRANSPORT -> stringResource(R.string.failure_source_transport)
    // The host that decided and the gateway it came through, both named: «Alibaba, через OpenRouter» — never the gateway alone
    // for a host's refusal (2026-11-20: Alibaba's output filter read as DeepSeek's or OpenRouter's block).
    dev.flak.ai.domain.FailureSource.PROVIDER -> when {
        view.downstream.isNotBlank() && view.gateway.isNotBlank() -> stringResource(R.string.failure_source_provider_via, view.downstream, view.gateway)
        else -> view.downstream.ifBlank { view.provider }.takeIf { it.isNotBlank() }
            ?.let { stringResource(R.string.failure_source_provider, it) } ?: stringResource(R.string.failure_source_provider_unnamed)
    }
}

/** A failure only the key's owner can put right: the key was refused, its balance is used up, or it is not allowed this model. */
fun failureNeedsKey(category: dev.flak.ai.domain.FailureCategory): Boolean =
    category == dev.flak.ai.domain.FailureCategory.AUTH ||
        category == dev.flak.ai.domain.FailureCategory.INSUFFICIENT_BALANCE ||
        category == dev.flak.ai.domain.FailureCategory.ACCESS_DENIED

/** Compact failure: icon, short title, 1–3 lines, actions; technical details only on request. */
@Composable
fun FailureCard(view: dev.flak.ai.domain.FailureView, onRetry: (() -> Unit)?, onChangeModel: (() -> Unit)?, suggested: Pair<String, () -> Unit>? = null, onBriefModel: (() -> Unit)? = null, imageDetails: JSONObject? = null, onAlternative: (() -> Unit)? = null, onContinue: (() -> Unit)? = null, onRetryWithoutHost: (() -> Unit)? = null, onOpenKeys: (() -> Unit)? = null) {
    var details by remember { mutableStateOf(false) }
    val cancelled = view.category == dev.flak.ai.domain.FailureCategory.CANCELLED
    // The error card is a peer of the Tools menu cards: same compact panel radius, same neutral
    // surface as the rest of the message chrome. Color comes from the active theme — errorContainer
    // for a failed operation, surfaceContainerHigh for a benign cancellation, so the text on top
    // is always `on*` of the same color and stays readable in every theme.
    val palette = noticePalette(MaterialTheme.colorScheme, dev.flak.ai.ui.theme.LocalThemeSemanticColors.current,
        if (cancelled) dev.flak.ai.data.Notices.Tone.INFO else dev.flak.ai.data.Notices.Tone.ERROR)
    val cardColor = palette.container
    val cardContent = palette.title
    val panelShape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.panel)
    Surface(
        shape = panelShape,
        color = cardColor,
        contentColor = cardContent,
        modifier = Modifier.fillMaxWidth().testTag("failure-card"),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    when {
                        cancelled -> Icons.Outlined.StopCircle
                        view.category.network -> Icons.Outlined.WifiOff
                        view.operation == dev.flak.ai.domain.FailureOperation.IMAGE -> Icons.Outlined.BrokenImage
                        else -> Icons.Outlined.ErrorOutline
                    },
                    null,
                    Modifier.size(20.dp),
                    tint = palette.icon,
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(view.title, style = MaterialTheme.typography.titleSmall)
                    if (view.explanation.isNotBlank()) Text(view.explanation, style = MaterialTheme.typography.bodySmall, color = palette.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    // Who decided: FlaK itself, the provider, or the connection — never one shown as another.
                    if (!cancelled) Text(failureSourceLabel(view), Modifier.padding(top = 2.dp).testTag("failure-source"), style = MaterialTheme.typography.labelSmall, color = palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            // One row of actions (the user, 2026-10-16: wrapped onto a second row they made the card too tall for the generator's
            // reply). The row is the card's own horizontal viewport: clipped to the card, so a button never runs past its edge,
            // and the ones that do not fit are reached by scrolling it; each stays whole on one line.
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, top = 4.dp).clipToBounds().horizontalScroll(rememberScrollState()).testTag("failure-actions"),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (suggested != null && !cancelled) FailureAction(suggested.second, stringResource(R.string.chat_use_model, suggested.first), "use-suggested-model")
                if (onAlternative != null && !cancelled) FailureAction(onAlternative, stringResource(R.string.chat_suggest_alternative), "suggest-alternative")
                if (onContinue != null && !cancelled) FailureAction(onContinue, stringResource(R.string.chat_continue), "failure-continue")
                if (onRetry != null) FailureAction(onRetry, stringResource(R.string.chat_retry), "failure-retry")
                if (onRetryWithoutHost != null && !cancelled) FailureAction(onRetryWithoutHost, stringResource(R.string.chat_retry_without_host, view.downstream), "failure-retry-without-host")
                // IMG-67: her scene was not described in time (12:04, 12:28: the chat's Aion 3.5 Mini, a multi-model storyteller, gave
                // no brief in 45 s) — the way out is a model for that description, not another generator.
                if (onBriefModel != null && !cancelled && imageDetails?.optString("imageResponseOutcome") == "SCENE_NOT_PREPARED")
                    FailureAction(onBriefModel, stringResource(R.string.chat_photo_brief_model), "failure-brief-model")
                if (onOpenKeys != null && failureNeedsKey(view.category)) FailureAction(onOpenKeys, stringResource(R.string.chat_open_keys), "failure-open-keys")
                if (onChangeModel != null && !cancelled) FailureAction(onChangeModel, stringResource(if (view.operation == dev.flak.ai.domain.FailureOperation.IMAGE) R.string.chat_change_generator else R.string.chat_change_model), "failure-change-model")
                if (!cancelled) FailureAction({ details = true }, stringResource(R.string.chat_details), "failure-details")
            }
        }
    }
    if (details)
        AlertDialog(
            onDismissRequest = { details = false },
            title = { Text(view.title) },
            // DEVICE FAIL (dev.15): AlertDialog's text slot does not scroll on its own — a long
            // Gemini/OpenRouter technical payload (view.technical) was clipped, unreadable past
            // whatever fit in the dialog's own height. Scrollable here so the whole thing is always
            // reachable while Close stays pinned outside this column (AlertDialog's own layout).
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(
                            listOfNotNull(
                                stringResource(R.string.chat_detail_operation, stringResource(view.operation.label)),
                                failureSourceLabel(view),
                                // The gateway only carried the request; the provider behind it decided.
                                view.gateway.takeIf { it.isNotBlank() && view.downstream.isNotBlank() }?.let { "Gateway: $it" },
                                if (view.downstream.isNotBlank()) "Provider: ${view.downstream}" else view.provider.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_provider, it) },
                                view.reason.takeIf { it.isNotBlank() }?.let { "Reason: $it" },
                                view.host.takeIf { it.isNotBlank() }?.let { "Host: $it" },
                                stringResource(R.string.chat_detail_error_type, view.typeLabel),
                                view.status?.let { "HTTP: $it" },
                                view.requestId.takeIf { it.isNotBlank() }?.let { "Request ID: $it" },
                                imageDetails?.optString("imageModel")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_image_model, it) },
                                imageDetails?.optString("imageResponseOutcome")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_flak_status, it) },
                                imageDetails?.optString("providerStatus")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_provider_status, it) },
                                imageDetails?.optInt("providerHttpStatus")?.takeIf { it > 0 }?.let { stringResource(R.string.chat_detail_provider_http, it) },
                                imageDetails?.optString("providerContentType")?.takeIf { it.isNotBlank() }?.let { "Content-Type: $it" },
                                imageDetails?.optString("providerRequestId")?.takeIf { it.isNotBlank() }?.let { "Provider request ID: $it" },
                                imageDetails?.optString("providerGenerationId")?.takeIf { it.isNotBlank() }?.let { "Generation ID: $it" },
                                imageDetails?.optString("providerSchema")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_response_fields, it) },
                                imageDetails?.optString("providerErrorCode")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_provider_error_code, it) },
                                imageDetails?.optString("providerErrorMessage")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_provider_error, it) },
                                imageDetails?.optString("adaptationMode")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_adaptation_mode, it) },
                                imageDetails?.optString("originalIntent")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_original_request, it) },
                                imageDetails?.optString("compiledPrompt")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_first_prompt, it) },
                                imageDetails?.optString("providerRejectionReason")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_first_rejection, it) },
                                imageDetails?.optString("adaptationChanged")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_flak_adjustment, it) },
                                imageDetails?.optJSONArray("referenceRoles")?.takeIf { it.length() > 0 }?.let { stringResource(R.string.chat_detail_reference_roles, it.toString()) },
                                imageDetails?.optJSONArray("referencesSent")?.takeIf { it.length() > 0 }?.let { a -> stringResource(R.string.chat_detail_references_sent, List(a.length()) { a.optString(it) }.joinToString(", ")) },
                                imageDetails?.optBoolean("adaptationTried")?.let { stringResource(R.string.chat_detail_adaptation_attempt, stringResource(if (it) R.string.chat_yes else R.string.chat_no)) },
                                imageDetails?.optString("finalPrompt")?.takeIf { it.isNotBlank() && it != imageDetails.optString("compiledPrompt") }?.let { stringResource(R.string.chat_detail_adapted_prompt, it) },
                                imageDetails?.optInt("providerAttempts")?.takeIf { it > 0 }?.let { stringResource(R.string.chat_detail_provider_attempts, it) },
                                imageDetails?.optString("imageRequestId")?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_request_line, it) },
                                view.technical.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_detail_technical, it.take(3000)) },
                            ).joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = { TextButton({ details = false }) { Text(stringResource(R.string.chat_close)) } },
        )
}

/** One compact action of a failure card: a 48dp touch target, one line, never wider than the card. */
@Composable
private fun FailureAction(onClick: () -> Unit, label: String, tag: String) {
    TextButton(onClick, Modifier.heightIn(min = 48.dp).testTag(tag), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
        Text(label, maxLines = 1, softWrap = false)
    }
}

@Composable
fun ErrorCard(error: NormalizedError, diagnostics: String, onRetry: (() -> Unit)?) {
    var details by remember { mutableStateOf(false) }
    val motion = LocalMotion.current
    Surface(
        shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth().animateContentSize(motion.spring()),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (error.kind == ErrorKind.NetworkError) Icons.Outlined.WifiOff else Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(error.kind.titleRes()), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            }
            if (error.connectionDropped) {
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.chat_error_connection_dropped), style = MaterialTheme.typography.bodyMedium)
            } else if (error.message.isNotBlank() && error.message != error.kind.title) {
                Spacer(Modifier.height(6.dp))
                Text(error.message, style = MaterialTheme.typography.bodyMedium)
            }
            // Wraps instead of squeezing a button out of the card at a narrow width or a large font.
            FlowRow(Modifier.fillMaxWidth().testTag("error-actions"), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center) {
                TextButton({ details = !details }) { Text(stringResource(if (details) R.string.chat_hide_details else R.string.chat_details), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (onRetry != null) FilledTonalButton(onRetry) { Text(stringResource(R.string.chat_retry), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (details) {
                val rows =
                    listOfNotNull(
                        stringResource(R.string.chat_provider) to error.provider.ifBlank { "—" },
                        "Endpoint" to error.endpoint.ifBlank { "—" },
                        "HTTP" to (error.status?.toString() ?: "—"),
                        "Request ID" to error.requestId.ifBlank { "—" },
                        stringResource(R.string.chat_type) to error.kind.name,
                    )
                rows.forEach { (k, v) ->
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Text(k, style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(96.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(v, style = MaterialTheme.typography.bodySmall)
                    }
                }
                val raw = error.raw.ifBlank { diagnostics }
                if (raw.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    SelectionContainer {
                        Text(raw.take(6000), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

@Composable
fun SourcesRow(citations: List<Citation>, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                citations.take(3).forEachIndexed { i, c -> SiteIcon(c.site, 22.dp, modifier = Modifier.padding(start = (i * 14).dp)) }
            }
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.chat_sources_count, citations.size), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
fun SourceSheet(citations: List<Citation>, number: Int?,
    /** The reply's sources when [citations] may hold a host from the model's text (a pill's): icons only for those (UI-60). */
    from: List<Citation>? = null, dismiss: () -> Unit) {
    val uri = LocalUriHandler.current
    FlakBottomSheet(dismiss) {
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text(if (number != null) stringResource(R.string.chat_source_number, number) else stringResource(R.string.chat_sources), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 6.dp)) }
            itemsIndexed(citations, key = { _, c -> c.url }) { index, c ->
                OutlinedCard(onClick = { runCatching { uri.openUri(c.url) } }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Badge("${number ?: (index + 1)}")
                            Spacer(Modifier.width(8.dp))
                            SiteIcon(c.site, 16.dp, from = from)
                            Spacer(Modifier.width(6.dp))
                            Text(c.site, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.chat_open), Modifier.size(16.dp))
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(c.title.ifBlank { c.url }, style = MaterialTheme.typography.titleSmall)
                        if (c.snippet.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(c.snippet, style = MaterialTheme.typography.bodySmall, maxLines = 6, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            listOfNotNull(c.date.takeIf { it.isNotBlank() }?.let { stringResource(R.string.chat_published, it) }, stringResource(R.string.chat_retrieved, java.text.DateFormat.getDateTimeInstance().format(java.util.Date(c.retrieved)))).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(c.url, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }
    }
}

@Composable
fun MessageInfoSheet(message: Message, meta: MessageMeta, dismiss: () -> Unit) {
    FlakBottomSheet(dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.chat_answer_details), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(6.dp))
            val u = meta.usage
            fun num(vararg keys: String) = keys.firstNotNullOfOrNull { k -> u?.opt(k)?.takeIf { it != JSONObject.NULL } }?.toString()
            val reasoningTokens = u?.optJSONObject("completion_tokens_details")?.opt("reasoning_tokens")?.toString()
            listOf(
                    stringResource(R.string.chat_provider) to message.provider,
                    stringResource(R.string.chat_model) to message.model,
                    stringResource(R.string.chat_status) to message.status,
                    stringResource(R.string.chat_input_tokens) to num("prompt_tokens", "input_tokens"),
                    stringResource(R.string.chat_output_tokens) to num("completion_tokens", "output_tokens"),
                    stringResource(R.string.chat_total) to num("total_tokens"),
                    stringResource(R.string.chat_reasoning_tokens) to reasoningTokens,
                    stringResource(R.string.chat_cached_tokens) to u?.let { dev.flak.ai.domain.UsageMath.cached(it) }?.takeIf { it > 0 }?.toString(),
                    stringResource(R.string.chat_requests) to u?.let { dev.flak.ai.domain.UsageMath.requests(it) }?.takeIf { it > 1 }?.toString(),
                    stringResource(R.string.chat_cost) to num("cost")?.let { "$$it" },
                    stringResource(R.string.chat_ttft) to (meta.ttftBreakdown?.optLong("totalMs")?.takeIf { it > 0 }?.let { stringResource(R.string.chat_ms_since_tap, it) } ?: meta.ttft.takeIf { it > 0 }?.let { stringResource(R.string.chat_ms, it) }),
                    stringResource(R.string.chat_slowest_stage) to meta.ttftBreakdown?.takeIf { it.optString("bottleneck").isNotBlank() }?.let { stringResource(R.string.chat_stage_ms, it.optString("bottleneck"), it.optLong("bottleneckMs")) },
                    stringResource(R.string.chat_total_duration) to meta.latency.takeIf { it > 0 }?.let { stringResource(R.string.chat_ms, it) },
                    stringResource(R.string.chat_finish_reason) to meta.finishReason.ifBlank { null },
                    stringResource(R.string.chat_request_stages) to dev.flak.ai.domain.RequestTrace.stages(meta.timings).mapNotNull { (stage, ms) -> requestStageRes(stage)?.let { stringResource(R.string.trace_stage_ms, stringResource(it), ms) } }.joinToString(" · ").ifBlank { null },
                    stringResource(R.string.chat_states) to meta.states.takeIf { it.size > 1 }?.joinToString(" → "),
                )
                .filter { !it.second.isNullOrBlank() }
                .forEach { (k, v) -> InfoRow(k, v!!) }
            if (u == null) Text(stringResource(R.string.chat_no_usage), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TurnCost(message)
            meta.context?.input?.takeIf { it.isNotEmpty() }?.let { InputShares(it) }
            if (meta.reasoning) Text(stringResource(R.string.chat_hidden_reasoning_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            meta.visual?.let { ImageRuntimeInspector(it) }
            meta.context?.let { ContextInspector(it, meta) }
        }
    }
}

/** The whole cost of one reply: its own requests plus every helper request made for it, by purpose. */
@Composable
private fun TurnCost(message: Message) {
    val loadFlow = LocalTurnUsageFlow.current
    val load = LocalTurnUsage.current
    if (loadFlow == null && load == null) return
    val rows by produceState<List<dev.flak.ai.data.Usage>?>(null, message.id, loadFlow, load) {
        if (loadFlow != null) {
            runCatching { loadFlow(message).collect { value = it } }
        } else if (load != null) {
            value = runCatching { load(message) }.getOrNull()
        }
    }
    val all = rows?.takeIf { it.isNotEmpty() } ?: return
    val lookup = LocalPriceLookup.current
    val price: (dev.flak.ai.data.Usage) -> dev.flak.ai.domain.UsageReport.Price? = remember(lookup) {
        { u -> lookup?.resolve(u) }
    }
    Spacer(Modifier.height(12.dp))
    Text(stringResource(R.string.chat_turn_cost), style = MaterialTheme.typography.titleMedium)
    // An agent run this reply delegated is recorded in that agent's own chat; it is shown as one line.
    all.groupBy { if (it.conversationId != message.conversationId) dev.flak.ai.domain.UsageReport.DELEGATION else it.kind }.forEach { (kind, group) ->
        val s = dev.flak.ai.ui.settings.summarize(group, price)
        val costText = when {
            s.cost != null && s.estimatedRequests > 0 -> "$" + "%.4f".format(s.cost) + " + ≈$" + "%.4f".format(s.estimated)
            s.cost != null -> "$" + "%.4f".format(s.cost)
            s.estimatedRequests > 0 -> "≈$" + "%.4f".format(s.estimated)
            else -> null
        }
        InfoRow(
            dev.flak.ai.ui.settings.usagePurposeLabel(kind),
            "${s.requests} · ${s.input + s.output}" + (costText?.let { " · $it" } ?: ""),
        )
    }
    val total = dev.flak.ai.ui.settings.summarize(all, price)
    val totalCostDisplay = when {
        total.cost != null -> "$" + "%.4f".format(total.cost)
        total.estimatedRequests > 0 -> "≈$" + "%.4f".format(total.estimated)
        else -> "—"
    }
    Text(stringResource(R.string.chat_turn_cost_total, total.requests, totalCostDisplay), style = MaterialTheme.typography.labelLarge)
    if (total.cost != null && total.estimatedRequests > 0) {
        Text(
            stringResource(R.string.usage_estimated_cost, "%.4f".format(total.estimated), total.estimatedRequests),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(stringResource(R.string.chat_turn_cost_pending), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Where this reply's input tokens went, per context category (FlaK's estimate; shares of one request). */
@Composable
private fun InputShares(input: Map<String, Int>) {
    Spacer(Modifier.height(12.dp))
    Text(stringResource(R.string.chat_input_breakdown), style = MaterialTheme.typography.titleMedium)
    val shares = dev.flak.ai.domain.context.InputBreakdown.shares(input)
    Column(Modifier.testTag("input-breakdown")) {
        input.forEach { (key, tokens) -> InfoRow(inputCategoryLabel(key), "≈$tokens · ${shares[key] ?: 0}%") }
    }
    Text(stringResource(R.string.chat_input_breakdown_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun inputCategoryLabel(key: String): String = when (key) {
    dev.flak.ai.domain.context.InputBreakdown.INSTRUCTIONS -> stringResource(R.string.chat_input_instructions)
    dev.flak.ai.domain.context.InputBreakdown.CANON -> stringResource(R.string.chat_input_canon)
    dev.flak.ai.domain.context.InputBreakdown.PROFILE -> stringResource(R.string.chat_input_profile)
    dev.flak.ai.domain.context.InputBreakdown.RELEVANT -> stringResource(R.string.chat_input_relevant)
    dev.flak.ai.domain.context.InputBreakdown.STATE -> stringResource(R.string.chat_input_state)
    dev.flak.ai.domain.context.InputBreakdown.CAPABILITIES -> stringResource(R.string.chat_input_capabilities)
    dev.flak.ai.domain.context.InputBreakdown.MEMORY -> stringResource(R.string.chat_input_memory)
    dev.flak.ai.domain.context.InputBreakdown.SUMMARY -> stringResource(R.string.chat_input_summary)
    dev.flak.ai.domain.context.InputBreakdown.OPEN_LOOPS -> stringResource(R.string.chat_input_open_loops)
    dev.flak.ai.domain.context.InputBreakdown.KNOWLEDGE -> stringResource(R.string.chat_input_knowledge)
    dev.flak.ai.domain.context.InputBreakdown.MEDIA -> stringResource(R.string.chat_input_media)
    dev.flak.ai.domain.context.InputBreakdown.HISTORY -> stringResource(R.string.chat_input_history)
    dev.flak.ai.domain.context.InputBreakdown.CURRENT -> stringResource(R.string.chat_input_current)
    dev.flak.ai.domain.context.InputBreakdown.NOTES -> stringResource(R.string.chat_input_notes)
    dev.flak.ai.domain.context.InputBreakdown.TOOLS -> stringResource(R.string.chat_input_tools)
    else -> key
}

/** Why this picture looks the way it does: intent, subject, references, model and the compiled request. */
@Composable
private fun ImageRuntimeInspector(v: JSONObject) {
    Spacer(Modifier.height(12.dp))
    Text(stringResource(R.string.chat_image_runtime), style = MaterialTheme.typography.titleMedium)
    fun s(k: String) = v.optString(k).takeIf { it.isNotBlank() && it != "null" }
    val none = stringResource(R.string.chat_none)
    val intentLabels = mapOf(
        "GENERATE_IMAGE" to stringResource(R.string.chat_ri_intent_generate),
        "EDIT_IMAGE" to stringResource(R.string.chat_ri_intent_edit),
        "CONTINUE_IMAGE" to stringResource(R.string.chat_ri_intent_continue),
        "CHARACTER_PHOTO" to stringResource(R.string.chat_ri_intent_character_photo),
        "CHARACTER_IMAGE_EDIT" to stringResource(R.string.chat_ri_intent_character_edit),
    )
    val referentSources = mapOf(
        "NONE" to none,
        "ACTIVE_IMAGE" to stringResource(R.string.chat_ri_referent_active_image),
        "MULTI_IMAGE_ORDINAL" to stringResource(R.string.chat_ri_referent_ordinal),
    )
    val afterBlock = stringResource(R.string.chat_ri_after_block)
    val noChanges = stringResource(R.string.chat_ri_no_changes)
    listOf(
            stringResource(R.string.chat_ri_intent) to s("intent")?.let { i -> intentLabels[i] ?: i },
            stringResource(R.string.chat_ri_reason) to s("reason"),
            stringResource(R.string.chat_ri_confidence) to v.optDouble("confidence").takeIf { !it.isNaN() }?.let { "%.2f".format(it) },
            stringResource(R.string.chat_ri_chat_type) to s("conversationType"),
            stringResource(R.string.chat_ri_subject) to (s("resolvedSubject") ?: s("subject")),
            "Character ID" to s("characterId"),
            "Visual identity" to s("visualIdentity"),
            stringResource(R.string.chat_ri_references) to v.optJSONArray("references")?.let { a -> (0 until a.length()).joinToString { a.getString(it) } }?.ifBlank { none },
            stringResource(R.string.chat_ri_outfit) to s("outfit"),
            stringResource(R.string.chat_ri_location) to s("location"),
            stringResource(R.string.chat_ri_activity) to s("activity"),
            stringResource(R.string.chat_ri_photo_type) to s("photoType"),
            stringResource(R.string.chat_ri_style) to (s("photoStyle") ?: s("style")),
            stringResource(R.string.chat_ri_continuity) to s("continuity"),
            stringResource(R.string.chat_ri_brief_source) to s("briefSource"),
            stringResource(R.string.chat_ri_referent) to s("referent"),
            stringResource(R.string.chat_ri_referent_source) to s("referentResolutionSource")?.let { r -> referentSources[r] ?: r },
            stringResource(R.string.chat_ri_previous_status) to s("previousActionStatus"),
            stringResource(R.string.chat_image_model) to s("imageModel"),
            stringResource(R.string.chat_provider) to s("provider"),
            stringResource(R.string.chat_ri_prompt_version) to s("promptVersion"),
            stringResource(R.string.chat_ri_reference_photos) to v.optInt("referenceImages").takeIf { it > 0 }?.let { n -> stringResource(R.string.chat_ri_reference_photos_sent, n, v.optInt("referenceImagesSent", n)) },
            stringResource(R.string.chat_ri_reference_mode) to v.optJSONArray("referenceMode")?.let { a -> (0 until a.length()).joinToString(" + ") { a.getString(it) } }?.ifBlank { null },
            stringResource(R.string.chat_ri_fidelity) to s("fidelity"),
            stringResource(R.string.chat_ri_locked) to v.optJSONObject("lock")?.let { l -> listOf("outfit", "scene", "lighting", "framing", "props", "pose").mapNotNull { k -> l.optString(k).takeIf { it.isNotBlank() }?.let { "$k: $it (${l.optJSONObject("sources")?.optString(k).orEmpty()})" } }.joinToString("\n") }?.ifBlank { null },
            stringResource(R.string.chat_ri_avoid) to v.optJSONObject("lock")?.optJSONArray("avoid")?.let { a -> (0 until a.length()).joinToString(", ") { a.getString(it) } }?.ifBlank { null },
            stringResource(R.string.chat_ri_adaptation) to v.optJSONObject("adaptation")?.let { a -> a.optString("mode") + (if (a.optBoolean("afterBlock")) afterBlock else "") + (a.optJSONArray("reasons")?.let { r -> (0 until r.length()).joinToString("; ") { r.getString(it) } }?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: noChanges) },
        )
        .filter { !it.second.isNullOrBlank() }
        .forEach { (k, value) ->
            Row {
                Text(k, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value!!, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1.4f))
            }
        }
    v.optJSONObject("adaptation")?.takeIf { it.optBoolean("changed") }?.let { a ->
        var shown by remember { mutableStateOf(false) }
        TextButton({ shown = !shown }) { Text(stringResource(if (shown) R.string.chat_ri_hide_original else R.string.chat_ri_show_original)) }
        if (shown) androidx.compose.foundation.text.selection.SelectionContainer { Text(a.optString("original"), style = MaterialTheme.typography.bodySmall) }
    }
    s("prompt")?.let { prompt ->
        var open by remember { mutableStateOf(false) }
        TextButton({ open = !open }) { Text(stringResource(if (open) R.string.chat_ri_hide_prompt else R.string.chat_ri_show_prompt)) }
        if (open) androidx.compose.foundation.text.selection.SelectionContainer { Text(prompt, style = MaterialTheme.typography.bodySmall) }
    }
}

/**
 * A label and its value in two proportional columns: a long value (an exact model id, a request
 * trace) wraps in its own column instead of squeezing the label to nothing; a short one sits at the
 * row's end as before.
 */
@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1.6f, fill = false), style = MaterialTheme.typography.bodyMedium.copy(hyphens = androidx.compose.ui.text.style.Hyphens.None))
    }
}

/** What exactly went into the request for this answer (from the stored context report). */
@Composable
private fun ContextInspector(r: dev.flak.ai.domain.context.ContextReport, meta: MessageMeta) {
    Spacer(Modifier.height(12.dp))
    Text(stringResource(R.string.chat_ci_title), style = MaterialTheme.typography.titleMedium)
    val type =
        stringResource(
            when (r.type) {
                "Character" -> R.string.chat_character
                "Agent" -> R.string.chat_agent
                "Project" -> R.string.chat_project
                "Orphaned" -> R.string.chat_ci_owner_deleted
                else -> R.string.chat_ci_plain_chat
            }
        )
    val yesText = stringResource(R.string.chat_yes)
    val noText = stringResource(R.string.chat_no)
    fun yes(b: Boolean) = if (b) yesText else noText
    val modelSources = mapOf(
        "conversation" to stringResource(R.string.chat_ci_src_conversation),
        "agent" to stringResource(R.string.chat_ci_src_agent),
        "character" to stringResource(R.string.chat_ci_src_character),
        "project" to stringResource(R.string.chat_ci_src_project),
        "global" to stringResource(R.string.chat_ci_src_global),
        "explicit" to stringResource(R.string.chat_ci_src_explicit),
    )
    listOf(
            stringResource(R.string.chat_type) to type,
            stringResource(R.string.chat_ci_owner) to r.ownerName,
            stringResource(R.string.chat_project) to r.projectName,
            stringResource(R.string.chat_ci_instructions_version) to r.ownerVersion.takeIf { it > 0 }?.toString(),
            stringResource(R.string.chat_ci_model_source) to "${r.model} · " + (modelSources[r.modelSource] ?: r.modelSource.ifBlank { "—" }),
            stringResource(R.string.chat_ci_project_context) to yes(r.projectContext),
            stringResource(R.string.chat_ci_agent_instructions) to yes(r.agentInstructions).takeIf { r.type == "Agent" },
            stringResource(R.string.chat_ci_character_canon) to yes(r.characterCanon).takeIf { r.type == "Character" },
            stringResource(R.string.chat_ci_character_instructions) to yes(r.characterInstructions).takeIf { r.type == "Character" },
            stringResource(R.string.chat_ci_memories) to r.memories.toString(),
            stringResource(R.string.chat_ci_memory_namespace) to r.memoryNamespace.takeIf { it.isNotBlank() },
            stringResource(R.string.chat_ci_knowledge_chunks) to r.knowledgeChunks.toString(),
            stringResource(R.string.chat_ci_open_loops) to r.openLoops.toString().takeIf { r.type == "Character" },
            stringResource(R.string.chat_ci_history_messages) to "${r.messages}" + if (r.droppedMessages > 0) stringResource(R.string.chat_ci_dropped_messages, r.droppedMessages) else "",
            stringResource(R.string.chat_ci_tokens_budget) to "${r.approxTokens} / ${r.budget}",
            stringResource(R.string.chat_ci_turn_id) to r.turnId.takeIf { it.isNotBlank() },
        )
        .filter { !it.second.isNullOrBlank() }
        .forEach { (k, v) -> InfoRow(k, v!!) }
    if (r.parts.isNotEmpty()) {
        Text(stringResource(R.string.chat_ci_blocks, r.parts.joinToString(" · ") { "${it.first} ≈${it.second}" }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (r.partDetails.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.chat_ci_provenance_title), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            r.partDetails.forEach { part ->
                val channel = part.channel.takeIf { it != "CONVERSATION" }?.let { " · $it" }.orEmpty()
                Text("${part.title} · ${part.origin} → ${part.subject}$channel", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (r.droppedParts.isNotEmpty()) Text(stringResource(R.string.chat_ci_not_fit, r.droppedParts.joinToString()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    if (r.memoryIds.isNotEmpty()) Text(stringResource(R.string.chat_ci_memory_ids, r.memoryIds.joinToString()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (meta.quality.isNotEmpty()) Text(stringResource(R.string.chat_ci_quality, meta.quality.joinToString()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
}

/**
 * Opens a file the user attached in an app on the phone, through the system's chooser: the document as it was picked
 * (`originalPath`) when it is still there, else the text FlaK read from it. The app gets a read grant on a copy named as
 * the user's file (FlaK keeps its files under generated names), never FlaK's private path.
 */
private val CALC_MUL_REGEX = Regex("\\s*\\*\\s*")
private val CALC_DIV_REGEX = Regex("(?<=[\\d)])\\s*/\\s*(?=[\\d(])")
private val SAFE_EXPORT_NAME_REGEX = Regex("[\\\\/:*?\"<>|]")

internal fun openAttachedFile(
    context: android.content.Context,
    file: FileRef,
    chooserTitle: String,
    unavailable: String,
    noApp: String,
    scope: kotlinx.coroutines.CoroutineScope? = null,
    notices: dev.flak.ai.data.Notices? = null,
) {
    fun prepare(): Result<Pair<android.net.Uri, String>>? {
        val original = java.io.File(file.originalPath).takeIf { file.originalPath.isNotBlank() && it.isFile }
        val source = original ?: java.io.File(file.path).takeIf { file.path.isNotBlank() && it.isFile } ?: return null
        val mime = if (original != null) file.mime.ifBlank { "application/octet-stream" } else "text/plain"
        val name = (if (original != null) file.name else file.name.substringBeforeLast('.') + ".txt")
            .replace(SAFE_EXPORT_NAME_REGEX, "_").ifBlank { source.name }
        return runCatching {
            val shown = java.io.File(context.cacheDir, "exports/open/${dev.flak.ai.data.uid()}/$name").apply { parentFile!!.mkdirs() }
            source.copyTo(shown, overwrite = true)
            androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", shown) to mime
        }
    }
    fun dispatch(prepared: Result<Pair<android.net.Uri, String>>?) {
        if (prepared == null) {
            if (notices != null) notices.error(unavailable)
            else android.widget.Toast.makeText(context, unavailable, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        prepared.mapCatching { (uri, mime) ->
            val view = android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(android.content.Intent.createChooser(view, chooserTitle).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { e ->
            val msg = if (e is android.content.ActivityNotFoundException) noApp else unavailable
            if (notices != null) notices.error(msg)
            else android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    if (scope != null) {
        scope.launch {
            val prepared = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { prepare() }
            dispatch(prepared)
        }
    } else {
        dispatch(prepare())
    }
}
