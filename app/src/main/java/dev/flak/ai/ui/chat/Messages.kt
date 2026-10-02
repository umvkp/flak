@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalSharedTransitionApi::class)

package dev.flak.ai.ui.chat

import androidx.compose.runtime.saveable.rememberSaveable
import android.media.MediaPlayer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.flak.ai.data.Message
import dev.flak.ai.domain.*
import dev.flak.ai.domain.character.VoicePayload
import dev.flak.ai.domain.visual.ImageExecutionStage
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.themedIcon
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A single active message player; leaving a chat releases its audio resources. */
private object VoicePlayback {
    enum class State { IDLE, LOADING, PLAYING, PAUSED }
    private var player: MediaPlayer? = null
    var owner by mutableStateOf<String?>(null)
        private set
    var state by mutableStateOf(State.IDLE)
        private set

    @Synchronized fun stop(id: String? = null) {
        if (id != null && owner != id) return
        player?.let { active ->
            runCatching { active.stop() }
            runCatching { active.release() }
        }
        player = null
        owner = null
        state = State.IDLE
    }

    @Synchronized fun play(id: String, path: String) {
        stop()
        val next = MediaPlayer()
        try {
            next.setDataSource(path)
            next.setOnCompletionListener { stop(id) }
            next.setOnErrorListener { _, _, _ -> stop(id); true }
            next.setOnPreparedListener { if (owner == id) { it.start(); state = State.PLAYING } }
            owner = id
            player = next
            state = State.LOADING
            next.prepareAsync()
        } catch (failure: Exception) {
            next.release()
            owner = null
            player = null
            state = State.IDLE
            throw failure
        }
    }

    @Synchronized fun pauseOrResume(id: String) {
        if (owner != id) return
        val active = player ?: return
        when (state) {
            State.PLAYING -> { active.pause(); state = State.PAUSED }
            State.PAUSED -> { active.start(); state = State.PLAYING }
            else -> Unit
        }
    }
}

/** Release the single player when its chat route is closed or replaced. */
internal fun stopVoicePlayback() = VoicePlayback.stop()

@Composable
private fun VoiceMessage(message: Message) {
    val context = LocalContext.current
    val raw = remember(message.audio) { runCatching { JSONObject(message.audio) }.getOrNull() }
    val path = raw?.optString("path").orEmpty()
    val file = remember(path) { File(path) }
    val safe = remember(path, message.audio) {
        raw?.optString("status") == "ready" && raw.optLong("durationMs") > 0 && path.isNotBlank() &&
            runCatching { file.canonicalFile.parentFile == File(context.filesDir, "media").canonicalFile &&
                file.isFile && file.inputStream().use { stream ->
                    val header = ByteArray(128)
                    stream.read(header) == 128 && VoicePayload.mp3(header)
                } }.getOrDefault(false)
    }
    if (!safe) return
    val scope = rememberCoroutineScope()
    val saveAudio = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/mpeg")) { uri ->
        if (uri != null) scope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching {
                context.contentResolver.openOutputStream(uri)?.use { output -> file.inputStream().use { it.copyTo(output) } }
                    ?: error("Не вдалося відкрити файл")
            }.isSuccess }
            Toast.makeText(context, if (saved) "Голосове збережено" else "Не вдалося зберегти голосове", Toast.LENGTH_SHORT).show()
        }
    }
    val active = VoicePlayback.owner == message.id
    val playback = VoicePlayback.state
    Row(Modifier.padding(top = if (message.text.isBlank()) 0.dp else 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = {
            if (active) VoicePlayback.pauseOrResume(message.id)
            else runCatching { VoicePlayback.play(message.id, path) }
        }, enabled = !active || playback != VoicePlayback.State.LOADING) {
            Icon(if (active && playback == VoicePlayback.State.PLAYING) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                if (active && playback == VoicePlayback.State.PLAYING) "Пауза" else "Прослухати голосове")
        }
        Text("Голосове · ${raw!!.optLong("durationMs") / 1000} с",
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium)
        if (active) IconButton({ VoicePlayback.stop(message.id) }) { Icon(Icons.Filled.Stop, "Зупинити голосове") }
        IconButton({ saveAudio.launch("FlaK-${message.id.take(8)}.mp3") }) { Icon(Icons.Outlined.Download, "Зберегти голосове") }
    }
}

/** Tool activity is grouped under the answer it belongs to, above the answer text. */
sealed interface ChatItem {
    val key: String

    data class User(val message: Message) : ChatItem {
        override val key = message.id
    }

    data class Assistant(val message: Message, val tools: List<Message>, val last: Boolean) : ChatItem {
        override val key = message.id
    }

    /** Divider left by `/clear`: the model does not see anything above it. */
    data class ContextReset(val message: Message) : ChatItem {
        override val key = message.id
    }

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
    val lastIndex = out.indexOfLast { it is ChatItem.Assistant }
    if (lastIndex >= 0) out[lastIndex] = (out[lastIndex] as ChatItem.Assistant).copy(last = true)
    return out
}

/** The `/clear` divider: a quiet line across the thread. */
@Composable
fun ContextResetDivider(modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().testTag("context-reset").semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
        Text("Контекст очищено", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** "Remember this" action; provided only in chats whose owner has long-term memory. */
val LocalRememberMessage = staticCompositionLocalOf<((Message) -> Unit)?> { null }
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
    val changeModel: () -> Unit,
    val changeTextModel: () -> Unit = {},
    /** Makes the suggested compatible image model this chat's image model and retries [Message]. */
    val useModel: (String, Message) -> Unit = { _, _ -> },
)

/** Image actions available on generated images (long press / viewer): follow-ups refer to the chosen one. */
val LocalUseAsReference = staticCompositionLocalOf<((String) -> Unit)?> { null }

val LocalPhotoActions = staticCompositionLocalOf<PhotoActions?> { null }

/** Navigation-owned scopes for the chat card ↔ fullscreen image transition. */
val LocalImageSharedScope = staticCompositionLocalOf<SharedTransitionScope?> { null }
val LocalImageVisibilityScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

/** 👍/👎 feedback: (message, "up"|"down") — tapping the value already set clears it. */
val LocalMessageFeedback = staticCompositionLocalOf<((Message, String) -> Unit)?> { null }

/** Read Aloud (section 47): toggles reading (message, its visible text); only one message reads at a time. */
val LocalReadAloud = staticCompositionLocalOf<((Message, String) -> Unit)?> { null }

/** The assistant message currently being read aloud, if any. */
val LocalReadingMessageId = staticCompositionLocalOf<String?> { null }

data class FileRef(val name: String, val mime: String, val size: Long) {
    val label: String
        get() = listOfNotNull(typeLabel(), size.takeIf { it > 0 }?.let(::formatSize)).joinToString(" · ")

    private fun typeLabel() =
        when {
            mime == "application/pdf" || name.endsWith(".pdf", true) -> "PDF"
            name.endsWith(".md", true) || mime == "text/markdown" -> "MD"
            mime.startsWith("text/") || name.endsWith(".txt", true) -> "TXT"
            else -> name.substringAfterLast('.', "").uppercase().takeIf { it.isNotBlank() && it.length <= 5 }
        }
}

fun formatSize(bytes: Long): String =
    when {
        bytes >= 1024 * 1024 -> "%.1f МБ".format(bytes / 1024f / 1024f)
        bytes >= 1024 -> "${bytes / 1024} КБ"
        else -> "$bytes Б"
    }

class MessageMeta(raw: String) {
    private val o = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
    val citations: List<Citation> =
        o.optJSONArray("citations")?.let { arr -> (0 until arr.length()).map { Citation.from(arr.getJSONObject(it)) } } ?: emptyList()
    val error = NormalizedError.from(o.optJSONObject("error"))
    val finishReason = o.optString("finishReason")
    val usage: JSONObject? = o.optJSONObject("usage")
    val latency = o.optLong("latencyMs")
    val ttft = o.optLong("ttftMs")
    /** T0…T7 breakdown of the time to first token (from the tap on Send), with its slowest stage. */
    val ttftBreakdown: JSONObject? = o.optJSONObject("ttft")
    val reasoning = o.optBoolean("reasoning")
    val mode = o.optString("mode")
    val imagePhase = o.optString("imagePhase")
    val imagePhaseStartedAt = o.optLong("imagePhaseStartedAt")
    val researchId = o.optString("researchId")
    /** Files of a user turn: objects {name, mime, size, path} (older messages: plain names). */
    val files: List<FileRef> =
        o.optJSONArray("files")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                when (val v = arr.opt(i)) {
                    is JSONObject -> FileRef(v.optString("name"), v.optString("mime"), v.optLong("size"))
                    is String -> FileRef(v, "", 0)
                    else -> null
                }
            }
        } ?: emptyList()
    /** Image provider/model of this turn's image operation (shown under the generation canvas). */
    /** Request timeline (offsets in ms) and visible state changes of this answer. */
    val timings: JSONObject? = o.optJSONObject("timings")
    val states: List<String> = o.optJSONArray("states")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("state") } } ?: emptyList()
    val imageProvider = o.optString("imageProvider")
    val imageModel = o.optString("imageModel")
    val context = dev.flak.ai.domain.context.ContextReport.from(o.optJSONObject("context"))
    val quality = o.optJSONArray("quality")?.strings() ?: emptyList()
    val imageFailure = NormalizedError.from(o.optJSONObject("imageFailure"))
    val noImageModel = o.optJSONObject("imageFailure")?.optBoolean("noImageModel") == true
    val adaptationTried = o.optJSONObject("imageFailure")?.optBoolean("adaptationTried") == true
    /** Image runtime inspector: resolved intent, subject, references, model, compiled prompt. */
    val visual: JSONObject? = o.optJSONObject("visual")
    val truncated
        get() = finishReason in setOf("length", "max_tokens", "MAX_TOKENS")
}

@Composable
private fun ImageStageStatus(label: String, phase: String, startedAt: Long) {
    var now by remember(startedAt) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAt) {
        if (startedAt > 0) while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val current = ImageExecutionStage.entries.firstOrNull { it.name == phase }
    val seconds = if (current?.label == label && startedAt > 0) ((now - startedAt).coerceAtLeast(0) / 1000) else 0
    Text(if (seconds > 0) "$label · ${seconds} с" else label,
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

/** Keeps entrance animation to newly created messages only; restored history appears still. */
@Composable
private fun Modifier.entrance(created: Long, enabled: Boolean = true): Modifier {
    val motion = LocalMotion.current
    val fresh = remember { enabled && !motion.reduced && System.currentTimeMillis() - created < 1500 }
    val progress = remember { Animatable(if (fresh) 0f else 1f) }
    LaunchedEffect(Unit) { if (fresh) progress.animateTo(1f, motion.spring(stiffness = 500f)) }
    return graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 24.dp.toPx()
    }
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
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val meta = remember(message.meta) { MessageMeta(message.meta) }
    // Extracted document text travels with the prompt but is shown as a file chip.
    val visibleText = remember(message.text, meta.files) {
        if (meta.files.isEmpty()) message.text else message.text.substringBefore("\n\n--- ")
    }
    val images = remember(message.images) { JSONArray(message.images).strings() }
    Column(modifier.fillMaxWidth().entrance(message.created), horizontalAlignment = Alignment.End) {
        // One user turn: its images (in order, whole — aspect kept), its files, then its words.
        if (images.isNotEmpty())
            Row(Modifier.padding(bottom = 6.dp).horizontalScroll(rememberScrollState(), reverseScrolling = true), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                images.forEach { value ->
                    val path = value.substringAfter('|')
                    val ratio = remember(path) { ImageBounds.ratio(path) }
                    val (w, h) = if (images.size == 1) fitBox(ratio, 220.dp, 260.dp) else fitBox(ratio, 140.dp, 110.dp)
                    AsyncImage(
                        File(path),
                        "Вкладене зображення",
                        Modifier.size(w, h).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row)).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClickLabel = "Відкрити зображення") { onOpenImage(value) },
                        contentScale = ContentScale.Fit,
                    )
                }
            }
        if (meta.files.isNotEmpty())
            Column(Modifier.padding(bottom = 6.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                meta.files.forEach { f ->
                    Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).widthIn(max = 280.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (f.label.startsWith("PDF")) Icons.Outlined.PictureAsPdf else Icons.Outlined.Description, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(f.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (f.label.isNotBlank()) Text(f.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        if (visibleText.isNotBlank())
            Box {
                val bubble = dev.flak.ai.ui.theme.LocalUserBubbleColors.current
                val bubbleRadius = dev.flak.ai.ui.theme.LocalThemeShapes.current.messageBubble
                val bubbleShape = RoundedCornerShape(bubbleRadius)
                Surface(
                    shape = bubbleShape,
                    color = if (dev.flak.ai.ui.theme.LocalReferenceChatPalette.current) ChatSurfaceTokens.darkUserBubble else bubble.background,
                    contentColor = if (dev.flak.ai.ui.theme.LocalReferenceChatPalette.current) Color.White else bubble.content,
                    modifier =
                        Modifier.widthIn(max = 320.dp)
                            .testTag("user-bubble")
                            .clip(bubbleShape)
                            .combinedClickable(
                                onClick = { menu = true },
                                onLongClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    menu = true
                                },
                                onClickLabel = "Дії з повідомленням",
                            ),
                ) {
                    val pad = dev.flak.ai.ui.theme.LocalThemeMetrics.current.messagePadding
                    Text(visibleText, Modifier.padding(horizontal = pad, vertical = pad * (2f / 3f)), style = MaterialTheme.typography.bodyLarge)
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Копіювати") }, {
                        copyToClipboard(context, message.text)
                        menu = false
                    }, leadingIcon = { Icon(themedIcon("copy", Icons.Default.ContentCopy), null) })
                    DropdownMenuItem({ Text("Редагувати") }, {
                        onEdit(message)
                        menu = false
                    }, leadingIcon = { Icon(Icons.Default.Edit, null) })
                    DropdownMenuItem({ Text("Гілка звідси") }, {
                        onBranch(message)
                        menu = false
                    }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.CallSplit, null) })
                    LocalRememberMessage.current?.let { remember ->
                        DropdownMenuItem({ Text("Запам’ятати") }, {
                            remember(message)
                            menu = false
                        }, leadingIcon = { Icon(Icons.Outlined.BookmarkAdd, null) })
                    }
                    DropdownMenuItem({ Text("Видалити", color = MaterialTheme.colorScheme.error) }, {
                        deleting = true
                        menu = false
                    }, leadingIcon = { Icon(themedIcon("delete", Icons.Outlined.Delete), null, tint = MaterialTheme.colorScheme.error) })
                }
            }
        if (deleting) ConfirmDialog("Видалити повідомлення?", "Цю дію неможливо скасувати.", dismiss = { deleting = false }) { onDelete(message) }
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
    val status = runCatching { GenerationState.valueOf(message.status) }.getOrDefault(GenerationState.Completed)
    val active = status in setOf(GenerationState.Connecting, GenerationState.Preparing, GenerationState.Thinking, GenerationState.Streaming, GenerationState.ToolCall)
    var source by remember { mutableStateOf<Int?>(null) }
    var sources by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var modelDetails by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val names = dev.flak.ai.ui.models.LocalModelNames.current
    // An image turn names the model that made (or failed to make) the image.
    val identity =
        remember(message.model, message.provider, meta.mode, meta.imageModel, meta.imageProvider, names) {
            if (meta.mode == "image" && meta.imageModel.isNotBlank()) names.identity(meta.imageProvider, meta.imageModel) else names.identity(message.provider, message.model)
        }
    // Only the user-visible reply: service blocks (<internal_state>, <thinking>…) are never shown,
    // also in messages stored before they were split off.
    val shown = remember(message.text, status) { dev.flak.ai.domain.HiddenBlocks.split(message.text, complete = status != GenerationState.Streaming).visible }
    // Context preparation is internal work. Keep STOP in the composer, but do not render a
    // separate assistant status message before ordinary text or Character output exists.
    if (status == GenerationState.Preparing && meta.mode != "image" && shown.isBlank()) return
    // Prompt inspector: only where an image prompt was built (and possibly adapted); collapsed by default.
    val inspection = remember(message.meta) { PromptInspection.from(meta.visual, runCatching { JSONObject(message.meta).optJSONObject("imageFailure") }.getOrNull()) }
    var promptOpen by rememberSaveable(message.id) { mutableStateOf(false) }
    if (meta.researchId.isNotBlank()) {
        // Deep Research lives in the chat as a live card (plan → progress → report).
        Box(modifier.fillMaxWidth()) { LocalResearchCard.current?.invoke(meta.researchId) }
        return
    }
    Column(modifier.fillMaxWidth().entrance(message.created, enabled = meta.mode != "image").testTag("assistant-message").semantics(mergeDescendants = false) {}) {
        if (active) Row(verticalAlignment = Alignment.CenterVertically) {
            FlakMark(size = 26.dp)
            Spacer(Modifier.width(10.dp))
            when (status) {
                GenerationState.Connecting -> if (meta.mode == "image")
                    ImageStageStatus(message.diagnostics.ifBlank { GenerationPhase.CONNECTING.label }, meta.imagePhase, meta.imagePhaseStartedAt)
                else Text(message.diagnostics.ifBlank { "Підключення…" }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                GenerationState.Preparing -> Unit
                GenerationState.Thinking -> Text("Міркую…", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                GenerationState.ToolCall -> if (meta.mode == "image")
                    ImageStageStatus(message.diagnostics.ifBlank { GenerationPhase.GENERATING.label }, meta.imagePhase, meta.imagePhaseStartedAt)
                else Text("Працюю з інструментами…", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                else -> Unit
            }
        }
        // Image tools are shown by the single image state below (placeholder → result or error),
        // not as a separate collapsible tool card.
        val tools = remember(item.tools) { item.tools.filterNot { runCatching { JSONObject(it.text).optString("tool") }.getOrNull() in setOf("generate_image", "generate_character_image") } }
        if (tools.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { tools.forEach { ToolCard(it) } }
        }
        if (shown.isNotEmpty() || status == GenerationState.Streaming || message.audio.isNotBlank()) {
            Spacer(Modifier.height(ChatSurfaceTokens.documentBlockGap))
            // Assistant replies are readable documents across the chat column. The user turn
            // remains the only text bubble; image cards and voice attachments keep their own UI.
            androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                Column(Modifier.fillMaxWidth().testTag("assistant-content")) {
                    if (shown.isNotEmpty() || status == GenerationState.Streaming)
                        Markdown(shown, citations = meta.citations, streaming = status == GenerationState.Streaming,
                            onCitation = { source = it }, selectionId = message.id)
                    if (message.audio.isNotBlank()) VoiceMessage(message)
                }
            }
        }
        val images = remember(message.images) { JSONArray(message.images).strings() }
        val generatingImage = meta.mode == "image" && images.isEmpty() && (status == GenerationState.Connecting || status == GenerationState.Preparing || status == GenerationState.ToolCall)
        var generationSeen by rememberSaveable(message.id) { mutableStateOf(false) }
        var revealPresented by rememberSaveable(message.id) { mutableStateOf(false) }
        SideEffect { if (generatingImage) generationSeen = true }
        if (generatingImage || images.isNotEmpty()) {
            // A single measured box owns every stage. The actual decoded result appears strongly
            // blurred beneath the canvas, then the canvas fades and focus resolves. No second
            // AnimatedContent tree can briefly duplicate or resize the card at the handoff.
            val motion = LocalMotion.current
            val playReveal = generationSeen && !revealPresented && !motion.reduced
            var loaded by remember(message.id, message.images) { mutableStateOf(!playReveal) }
            val canvasAlpha by animateFloatAsState(
                if (generatingImage || images.isNotEmpty() && playReveal && !loaded) 1f else 0f,
                animationSpec = motion.quick(480),
                label = "canvas-reveal",
            )
            val imageBlur by animateDpAsState(
                if (playReveal && (canvasAlpha > 0.02f || !loaded)) 24.dp else 0.dp,
                animationSpec = motion.quick(760),
                label = "result-focus",
            )
            LaunchedEffect(loaded, canvasAlpha, images) {
                if (images.isNotEmpty() && loaded && canvasAlpha <= 0.02f) revealPresented = true
            }
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                val side = rememberImagePanelSide(maxWidth)
                Column {
                    Box(Modifier.size(side)) {
                        if (images.isNotEmpty()) GeneratedGrid(images, onOpenImage, imageBlur) { loaded = true }
                        if (generatingImage || canvasAlpha > 0.001f)
                            GenerationCanvas(
                                when {
                                    images.isNotEmpty() && loaded -> GenerationPhase.FINISHING
                                    images.isNotEmpty() -> GenerationPhase.GENERATING
                                    status == GenerationState.Connecting -> GenerationPhase.CONNECTING
                                    status == GenerationState.ToolCall -> GenerationPhase.GENERATING
                                    else -> GenerationPhase.START
                                },
                                side,
                                Modifier.graphicsLayer { alpha = canvasAlpha },
                                settling = images.isNotEmpty(),
                            )
                    }
                    val caption = listOf(meta.imageProvider, identity.title.takeIf { meta.imageModel.isNotBlank() }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
                    if (caption.isNotBlank()) Text(caption, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelSmall.copy(hyphens = androidx.compose.ui.text.style.Hyphens.None), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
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
            val view = remember(error, meta.imageFailure, meta.noImageModel) { dev.flak.ai.domain.FailurePresenter.present(error, if (meta.imageFailure != null) dev.flak.ai.domain.FailureOperation.IMAGE else dev.flak.ai.domain.FailureOperation.ANSWER, meta.noImageModel, meta.adaptationTried) }
            FailureCard(
                view,
                onRetry =
                    when {
                        running -> null
                        view.category == dev.flak.ai.domain.FailureCategory.CONTENT_BLOCKED -> null
                        imageOnly -> actions?.let { a -> { a.retry(message) } }
                        item.last -> onRetry
                        else -> null
                    },
                onChangeModel = if (meta.imageFailure != null) actions?.changeModel else actions?.changeTextModel,
                suggested =
                    runCatching { JSONObject(message.meta).optJSONObject("imageFailure") }.getOrNull()
                        ?.takeIf { !running && it.optString("suggestedModel").isNotBlank() }
                        ?.let { f -> actions?.let { a -> f.optString("suggestedModelName").ifBlank { f.optString("suggestedModel") } to { a.useModel(f.optString("suggestedModel"), message) } } },
                imageDetails = runCatching { JSONObject(message.meta).optJSONObject("imageFailure") }.getOrNull(),
            )
        }
        if (item.last && !running && failure == null && (status == GenerationState.Cancelled || meta.truncated)) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (meta.truncated) "Відповідь обрізано лімітом токенів" else message.diagnostics.ifBlank { "Генерацію зупинено" },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false),
                )
                TextButton(onContinue) { Text("Продовжити") }
            }
        }
        // Actions belong to this message: a fixed compact row under the content (reserved while the
        // answer is being generated, so nothing below shifts when the icons appear). Quick row
        // follows the supplied reference: Copy, Share, More, Sources. Feedback and
        // secondary actions stay reachable in the overflow menu.
        if (shown.isNotBlank() || images.isNotEmpty() || active)
            Row(Modifier.height(36.dp).graphicsLayer { alpha = if (active) 0f else 1f }, horizontalArrangement = Arrangement.spacedBy(1.dp), verticalAlignment = Alignment.CenterVertically) {
                @Composable
                fun Action(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean = true, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant, onClick: () -> Unit) =
                    IconButton(onClick, enabled = enabled && !active, modifier = Modifier.size(36.dp)) { Icon(icon, label, Modifier.size(17.dp), tint = tint) }
                val imageResult = meta.mode == "image" && images.isNotEmpty()
                val feedbackAction = LocalMessageFeedback.current
                val readAloud = LocalReadAloud.current
                val reading = LocalReadingMessageId.current == message.id
                var menu by remember { mutableStateOf(false) }
                if (imageResult) {
                    Action(themedIcon("copy", Icons.Outlined.ContentCopy), "Копіювати зображення") { copyImageFile(context, images.first()) }
                    LocalPhotoActions.current?.let { photo ->
                        Action(themedIcon("retry", Icons.Outlined.Refresh), "Згенерувати ще раз", enabled = !running) { photo.regenerate(message) }
                    }
                    Action(Icons.Outlined.Share, "Поділитися зображенням") { shareImageFile(context, images.first()) }
                } else {
                    Action(themedIcon("copy", Icons.Outlined.ContentCopy), "Копіювати відповідь") { copyToClipboard(context, shown) }
                    if (readAloud != null) Action(if (reading) themedIcon("stop", Icons.Outlined.StopCircle) else themedIcon("readAloud", Icons.Outlined.VolumeUp), if (reading) "Зупинити читання" else "Читати вголос") { readAloud(message, shown) }
                    Action(Icons.Outlined.Share, "Поділитися") { shareMessage(context, shown) }
                }
                Box {
                    Action(themedIcon("more", Icons.Outlined.MoreVert), "Більше дій") { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        if (!imageResult && item.last) DropdownMenuItem({ Text("Згенерувати ще раз") }, { menu = false; onRetry() }, enabled = !running, leadingIcon = { Icon(themedIcon("retry", Icons.Outlined.Refresh), null) })
                        if (feedbackAction != null) {
                            DropdownMenuItem({ Text("Гарна відповідь") }, { menu = false; feedbackAction(message, "up") }, leadingIcon = { Icon(Icons.Outlined.ThumbUp, null) })
                            DropdownMenuItem({ Text("Погана відповідь") }, { menu = false; feedbackAction(message, "down") }, leadingIcon = { Icon(Icons.Outlined.ThumbDown, null) })
                        }
                        if (imageResult && shown.isNotBlank()) DropdownMenuItem({ Text("Копіювати текст") }, { menu = false; copyToClipboard(context, shown) }, leadingIcon = { Icon(themedIcon("copy", Icons.Outlined.ContentCopy), null) })
                        if (!imageResult) DropdownMenuItem({ Text("Гілка з цієї відповіді") }, { menu = false; onBranch(message) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.CallSplit, null) })
                        LocalRememberMessage.current?.let { remember ->
                            DropdownMenuItem({ Text("Запам’ятати") }, { menu = false; remember(message) }, leadingIcon = { Icon(Icons.Outlined.BookmarkAdd, null) })
                        }
                        DropdownMenuItem({ Text("Деталі відповіді") }, { menu = false; info = true }, leadingIcon = { Icon(Icons.Outlined.Info, null) })
                        DropdownMenuItem({ Text("Видалити", color = MaterialTheme.colorScheme.error) }, { menu = false; deleting = true }, leadingIcon = { Icon(themedIcon("delete", Icons.Outlined.Delete), null, tint = MaterialTheme.colorScheme.error) })
                    }
                }
                if (meta.citations.isNotEmpty())
                    Row(
                        Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Джерела") { sources = true }.padding(horizontal = 5.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(dev.flak.ai.ui.components.ReferenceGlyphs.sources, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(5.dp))
                        Text("Джерела", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                if (identity.id.isNotBlank() && !active)
                    dev.flak.ai.ui.models.ModelTitleText(
                        identity,
                        Modifier.widthIn(max = 132.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClickLabel = "Деталі моделі") { modelDetails = true }
                            .padding(horizontal = 4.dp)
                            .testTag("message-model"),
                        style = MaterialTheme.typography.labelSmall.copy(hyphens = androidx.compose.ui.text.style.Hyphens.None),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                if (inspection != null && !active) PromptDisclosure(promptOpen) { promptOpen = !promptOpen }
            }
        else if (inspection != null && !active) Row(Modifier.offset(x = (-10).dp)) { PromptDisclosure(promptOpen) { promptOpen = !promptOpen } }
        if (inspection != null) PromptInspectorPanel(inspection, promptOpen)
    }
    source?.let { n -> meta.citations.getOrNull(n - 1)?.let { SourceSheet(listOf(it), n) { source = null } } ?: run { source = null } }
    if (sources) SourceSheet(meta.citations, null) { sources = false }
    if (info) MessageInfoSheet(message, meta) { info = false }
    if (modelDetails) dev.flak.ai.ui.models.ModelIdentitySheet(identity) { modelDetails = false }
    if (deleting) ConfirmDialog("Видалити повідомлення?", "Цю дію неможливо скасувати.", dismiss = { deleting = false }) { onDelete(message) }
}

@Composable
fun GeneratedGrid(images: List<String>, onOpen: (String) -> Unit, imageBlur: androidx.compose.ui.unit.Dp = 0.dp, onFirstLoaded: () -> Unit = {}) {
    val single = images.size == 1
    val useAsReference = LocalUseAsReference.current
    val sharedScope = LocalImageSharedScope.current
    val visibilityScope = LocalImageVisibilityScope.current
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val side = rememberImagePanelSide(maxWidth)
    // The picture is fitted inside the exact canvas bounds; its aspect ratio never changes the
    // message height at reveal time. Opening it still shows the full original resolution.
    Row(Modifier.size(side).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        images.forEachIndexed { index, value ->
            var menu by remember { mutableStateOf(false) }
            val path = value.substringAfter('|')
            val w = if (single) side else side * 0.72f
            Box {
                AsyncImage(
                    File(path),
                    "Згенероване зображення",
                    Modifier.size(w, side)
                        .clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.panel))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .blur(imageBlur)
                        .combinedClickable(
                            onClickLabel = "Відкрити зображення",
                            onLongClickLabel = "Дії із зображенням",
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                menu = true
                            },
                        ) { onOpen(value) },
                    contentScale = ContentScale.Fit,
                    onSuccess = { if (index == 0) onFirstLoaded() },
                )
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Поділитися") }, { menu = false; dev.flak.ai.ui.components.shareImageFile(context, value) }, leadingIcon = { Icon(Icons.Outlined.Share, null) })
                    if (useAsReference != null) DropdownMenuItem({ Text("Змінювати саме це зображення") }, { menu = false; useAsReference(value) }, leadingIcon = { Icon(Icons.Outlined.AdsClick, null) })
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
        else -> Icons.Outlined.Build
    }

private fun toolTitle(name: String, arguments: String): String {
    val a = runCatching { JSONObject(arguments) }.getOrNull()
    return when (name) {
        "web_search" -> "Шукаю: " + (a?.optString("query") ?: "")
        "url_reader" -> "Читаю джерело: " + (a?.optString("url")?.substringAfter("://")?.substringBefore('/') ?: "")
        "calculator" -> "Обчислюю: " + (a?.optString("expression")?.ifBlank { null } ?: arguments.take(60))
        "project_search" -> "Шукаю у файлах проєкту: " + (a?.optString("query") ?: "")
        "file_reader" -> "Аналізую файл: " + (a?.optString("name")?.ifBlank { "список файлів" } ?: "")
        "generate_image" -> "Генерую зображення"
        "http_request" -> "Виклик API: ${a?.optString("method") ?: ""} ${a?.optString("path") ?: ""}"
        "current_datetime" -> "Дата і час"
        "start_research" -> "Запускаю дослідження: " + (a?.optString("question") ?: "")
        "check_research_status" -> "Перевіряю статус дослідження"
        "read_research_report" -> "Читаю звіт дослідження"
        "generate_character_image" -> "Створюю фото"
        "fallback" -> "Резервна модель: $arguments"
        else -> name
    }
}

private val actionStatusLabels =
    mapOf(
        "SUCCESS" to "виконано",
        "OPENED_UI" to "відкрито",
        "CANCELLED" to "скасовано",
        "PERMISSION_DENIED" to "немає дозволу",
        "UNAVAILABLE" to "недоступно",
        "INVALID_ARGUMENTS" to "некоректні параметри",
        "FAILED" to "помилка",
    )

/** Compact card for a real device action: what was requested and what actually happened. */
@Composable
private fun DeviceActionCard(name: String, arguments: String, running: Boolean, result: String) {
    val action = remember(name) { dev.flak.ai.domain.android.ActionCatalog.find(name) }
    val args = remember(arguments) { runCatching { JSONObject(arguments) }.getOrDefault(JSONObject()) }
    val outcome = remember(result) { runCatching { JSONObject(result) }.getOrNull() }
    val status = outcome?.optString("status").orEmpty()
    val data = outcome?.optJSONObject("data")
    val disabledToken = data?.takeIf { it.optString("reason") == "TOOL_DISABLED" }?.optString("token").orEmpty()
    val settingsRoute = data?.optString("settingsRoute").orEmpty()
    val openSettings = LocalDeviceActionSettings.current
    val resume = LocalResumeDeviceAction.current
    val (title, detail, _) = remember(name, arguments) { action?.confirmation?.invoke(dev.flak.ai.domain.android.ActionArgs(args)) ?: Triple(name, "", "") }
    var expanded by remember { mutableStateOf(false) }
    val ok = status == "SUCCESS" || status == "OPENED_UI"
    Surface(
        shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact),
        color = if (!running && !ok && status.isNotBlank()) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().animateContentSize(LocalMotion.current.spring()),
        onClick = { expanded = !expanded },
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.PhoneAndroid, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(
                    listOf(title, detail.lineSequence().firstOrNull().orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else Text(actionStatusLabels[status] ?: status.lowercase(), style = MaterialTheme.typography.labelMedium, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
            if (expanded && outcome != null) {
                Spacer(Modifier.height(6.dp))
                Text(outcome.optString("message"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                outcome.optJSONObject("data")?.takeIf { it.length() > 0 && disabledToken.isBlank() }?.let { Text(it.toString(2).take(2000), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            }
            if (disabledToken.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(outcome?.optString("message").orEmpty(), style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { openSettings?.invoke(settingsRoute) }) { Text("Увімкнути") }
                    TextButton(onClick = { resume?.invoke(disabledToken) }) { Text("Продовжити після увімкнення") }
                }
            }
        }
    }
}

@Composable
fun ToolCard(message: Message) {
    val record = remember(message.text) { runCatching { JSONObject(message.text) }.getOrNull() }
    val name = record?.optString("tool") ?: message.text.substringBefore('\n')
    if (name in dev.flak.ai.domain.android.ActionCatalog.names) {
        DeviceActionCard(name, record?.optString("arguments").orEmpty(), record?.optString("status") == "running", record?.optString("result").orEmpty())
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
                    toolTitle(name, record?.optString("arguments") ?: ""),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                when (status) {
                    "running" -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    "failed" -> Icon(Icons.Outlined.ErrorOutline, "Помилка інструмента", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                    else -> Icon(Icons.Default.Check, "Готово", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (expanded) "Згорнути" else "Розгорнути", Modifier.size(20.dp))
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

/** Compact failure: icon, short title, 1–2 lines, actions; technical details only on request. */
@Composable
fun FailureCard(view: dev.flak.ai.domain.FailureView, onRetry: (() -> Unit)?, onChangeModel: (() -> Unit)?, suggested: Pair<String, () -> Unit>? = null, imageDetails: JSONObject? = null) {
    var details by remember { mutableStateOf(false) }
    val cancelled = view.category == dev.flak.ai.domain.FailureCategory.CANCELLED
    Surface(
        shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact),
        color = if (cancelled) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth().testTag("failure-card"),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 2.dp)) {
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
                    tint = if (cancelled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(view.title, style = MaterialTheme.typography.titleSmall)
                    if (view.explanation.isNotBlank()) Text(view.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 22.dp)) {
                if (suggested != null && !cancelled) TextButton(suggested.second, Modifier.testTag("use-suggested-model")) { Text("Використати ${suggested.first}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (onRetry != null) TextButton(onRetry) { Text("Повторити") }
                if (onChangeModel != null && !cancelled) TextButton(onChangeModel) { Text(if (view.operation == dev.flak.ai.domain.FailureOperation.IMAGE) "Змінити генератор" else "Змінити модель") }
                if (!cancelled) TextButton({ details = true }) { Text("Деталі") }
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
                                "Операція: ${view.operation.label}",
                                // The gateway only carried the request; the provider behind it decided.
                                view.gateway.takeIf { it.isNotBlank() && view.downstream.isNotBlank() }?.let { "Gateway: $it" },
                                if (view.downstream.isNotBlank()) "Provider: ${view.downstream}" else view.provider.takeIf { it.isNotBlank() }?.let { "Провайдер: $it" },
                                view.reason.takeIf { it.isNotBlank() }?.let { "Reason: $it" },
                                view.host.takeIf { it.isNotBlank() }?.let { "Host: $it" },
                                "Тип помилки: ${view.typeLabel}",
                                view.status?.let { "HTTP: $it" },
                                view.requestId.takeIf { it.isNotBlank() }?.let { "Request ID: $it" },
                                imageDetails?.optString("imageModel")?.takeIf { it.isNotBlank() }?.let { "Модель зображень: $it" },
                                imageDetails?.optString("imageResponseOutcome")?.takeIf { it.isNotBlank() }?.let { "Статус FlaK: $it" },
                                imageDetails?.optString("providerStatus")?.takeIf { it.isNotBlank() }?.let { "Статус провайдера: $it" },
                                imageDetails?.optInt("providerHttpStatus")?.takeIf { it > 0 }?.let { "HTTP провайдера: $it" },
                                imageDetails?.optString("providerContentType")?.takeIf { it.isNotBlank() }?.let { "Content-Type: $it" },
                                imageDetails?.optString("providerRequestId")?.takeIf { it.isNotBlank() }?.let { "Provider request ID: $it" },
                                imageDetails?.optString("providerGenerationId")?.takeIf { it.isNotBlank() }?.let { "Generation ID: $it" },
                                imageDetails?.optString("providerSchema")?.takeIf { it.isNotBlank() }?.let { "Поля відповіді: $it" },
                                imageDetails?.optString("providerErrorCode")?.takeIf { it.isNotBlank() }?.let { "Код помилки провайдера: $it" },
                                imageDetails?.optString("providerErrorMessage")?.takeIf { it.isNotBlank() }?.let { "Помилка провайдера: $it" },
                                imageDetails?.optString("adaptationMode")?.takeIf { it.isNotBlank() }?.let { "Режим адаптації: $it" },
                                imageDetails?.optString("originalIntent")?.takeIf { it.isNotBlank() }?.let { "Оригінальний запит: $it" },
                                imageDetails?.optString("compiledPrompt")?.takeIf { it.isNotBlank() }?.let { "Перший промпт: $it" },
                                imageDetails?.optString("providerRejectionReason")?.takeIf { it.isNotBlank() }?.let { "Перша відмова провайдера: $it" },
                                imageDetails?.optString("adaptationChanged")?.takeIf { it.isNotBlank() }?.let { "Коригування FlaK: $it" },
                                imageDetails?.optJSONArray("referenceRoles")?.takeIf { it.length() > 0 }?.let { "Ролі референсів: $it" },
                                imageDetails?.optBoolean("adaptationTried")?.let { "Коригувальна спроба: ${if (it) "так" else "ні"}" },
                                imageDetails?.optString("finalPrompt")?.takeIf { it.isNotBlank() && it != imageDetails.optString("compiledPrompt") }?.let { "Коригувальний промпт: $it" },
                                imageDetails?.optInt("providerAttempts")?.takeIf { it > 0 }?.let { "Спроб до провайдера: $it" },
                                imageDetails?.optString("imageRequestId")?.takeIf { it.isNotBlank() }?.let { "Лінія запиту: $it" },
                                view.technical.takeIf { it.isNotBlank() }?.let { "Технічне повідомлення:\n${it.take(3000)}" },
                            ).joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = { TextButton({ details = false }) { Text("Закрити") } },
        )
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
                Text(error.kind.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            }
            if (error.message.isNotBlank() && error.message != error.kind.title) {
                Spacer(Modifier.height(6.dp))
                Text(error.message, style = MaterialTheme.typography.bodyMedium)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ details = !details }) { Text(if (details) "Сховати деталі" else "Деталі") }
                Spacer(Modifier.weight(1f))
                if (onRetry != null) FilledTonalButton(onRetry) { Text("Повторити") }
            }
            if (details) {
                val rows =
                    listOfNotNull(
                        "Провайдер" to error.provider.ifBlank { "—" },
                        "Endpoint" to error.endpoint.ifBlank { "—" },
                        "HTTP" to (error.status?.toString() ?: "—"),
                        "Request ID" to error.requestId.ifBlank { "—" },
                        "Тип" to error.kind.name,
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
                citations.take(3).forEachIndexed { i, c ->
                    Box(
                        Modifier.padding(start = (i * 14).dp).size(22.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(c.domain.take(1).uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Text("Джерела · ${citations.size}", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
fun SourceSheet(citations: List<Citation>, number: Int?, dismiss: () -> Unit) {
    val uri = LocalUriHandler.current
    FlakBottomSheet(dismiss) {
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text(if (number != null) "Джерело [$number]" else "Джерела", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 6.dp)) }
            itemsIndexed(citations, key = { _, c -> c.url }) { index, c ->
                OutlinedCard(onClick = { runCatching { uri.openUri(c.url) } }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Badge("${number ?: (index + 1)}")
                            Spacer(Modifier.width(8.dp))
                            Text(c.domain, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, "Відкрити", Modifier.size(16.dp))
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(c.title.ifBlank { c.url }, style = MaterialTheme.typography.titleSmall)
                        if (c.snippet.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(c.snippet, style = MaterialTheme.typography.bodySmall, maxLines = 6, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            listOfNotNull(c.date.takeIf { it.isNotBlank() }?.let { "Опубліковано: $it" }, "Отримано: ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(c.retrieved))}").joinToString(" · "),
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
            Text("Деталі відповіді", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(6.dp))
            val u = meta.usage
            fun num(vararg keys: String) = keys.firstNotNullOfOrNull { k -> u?.opt(k)?.takeIf { it != JSONObject.NULL } }?.toString()
            val reasoningTokens = u?.optJSONObject("completion_tokens_details")?.opt("reasoning_tokens")?.toString()
            listOf(
                    "Провайдер" to message.provider,
                    "Модель" to message.model,
                    "Статус" to message.status,
                    "Вхідні токени" to num("prompt_tokens", "input_tokens"),
                    "Вихідні токени" to num("completion_tokens", "output_tokens"),
                    "Усього" to num("total_tokens"),
                    "Reasoning токени" to reasoningTokens,
                    "Вартість" to num("cost")?.let { "$$it" },
                    "Час до першого токена" to (meta.ttftBreakdown?.optLong("totalMs")?.takeIf { it > 0 }?.let { "$it мс від натискання" } ?: meta.ttft.takeIf { it > 0 }?.let { "$it мс" }),
                    "Найповільніший етап" to meta.ttftBreakdown?.takeIf { it.optString("bottleneck").isNotBlank() }?.let { "${it.optString("bottleneck")} · ${it.optLong("bottleneckMs")} мс" },
                    "Загальна тривалість" to meta.latency.takeIf { it > 0 }?.let { "$it мс" },
                    "Причина завершення" to meta.finishReason.ifBlank { null },
                    "Етапи запиту" to dev.flak.ai.domain.RequestTrace.describe(meta.timings).ifBlank { null },
                    "Стани" to meta.states.takeIf { it.size > 1 }?.joinToString(" → "),
                )
                .filter { !it.second.isNullOrBlank() }
                .forEach { (k, v) -> InfoRow(k, v!!) }
            if (u == null) Text("Провайдер не повернув дані про використання.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (meta.reasoning) Text("Модель використовувала приховані міркування; їхній зміст не показується.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            meta.visual?.let { ImageRuntimeInspector(it) }
            meta.context?.let { ContextInspector(it, meta) }
        }
    }
}

/** Why this picture looks the way it does: intent, subject, references, model and the compiled request. */
@Composable
private fun ImageRuntimeInspector(v: JSONObject) {
    Spacer(Modifier.height(12.dp))
    Text("Зображення: runtime", style = MaterialTheme.typography.titleMedium)
    fun s(k: String) = v.optString(k).takeIf { it.isNotBlank() && it != "null" }
    listOf(
            "Намір" to s("intent")?.let { i -> mapOf("GENERATE_IMAGE" to "нове зображення", "EDIT_IMAGE" to "зміна зображення", "CONTINUE_IMAGE" to "продовження", "CHARACTER_PHOTO" to "фото персонажа", "CHARACTER_IMAGE_EDIT" to "зміна фото персонажа")[i] ?: i },
            "Чому" to s("reason"),
            "Впевненість" to v.optDouble("confidence").takeIf { !it.isNaN() }?.let { "%.2f".format(it) },
            "Тип чату" to s("conversationType"),
            "Суб’єкт" to (s("resolvedSubject") ?: s("subject")),
            "Character ID" to s("characterId"),
            "Visual identity" to s("visualIdentity"),
            "Референси" to v.optJSONArray("references")?.let { a -> (0 until a.length()).joinToString { a.getString(it) } }?.ifBlank { "немає" },
            "Одяг" to s("outfit"),
            "Місце" to s("location"),
            "Дія" to s("activity"),
            "Тип фото" to s("photoType"),
            "Стиль" to (s("photoStyle") ?: s("style")),
            "Безперервність сцени" to s("continuity"),
            "Джерело брифу" to s("briefSource"),
            "На що посилається" to s("referent"),
            "Джерело референта" to s("referentResolutionSource")?.let { r -> mapOf("NONE" to "немає", "ACTIVE_IMAGE" to "поточне зображення чату", "MULTI_IMAGE_ORDINAL" to "вибрано з кількох (перше/друге…)")[r] ?: r },
            "Статус попереднього фото" to s("previousActionStatus"),
            "Модель зображень" to s("imageModel"),
            "Провайдер" to s("provider"),
            "Версія промпта" to s("promptVersion"),
            "Референсні фото" to v.optInt("referenceImages").takeIf { it > 0 }?.let { n -> "$n · надіслано моделі: ${v.optInt("referenceImagesSent", n)}" },
            "Режим референсу" to v.optJSONArray("referenceMode")?.let { a -> (0 until a.length()).joinToString(" + ") { a.getString(it) } }?.ifBlank { null },
            "Точність" to s("fidelity"),
            "Зафіксовано" to v.optJSONObject("lock")?.let { l -> listOf("outfit", "scene", "lighting", "framing", "props", "pose").mapNotNull { k -> l.optString(k).takeIf { it.isNotBlank() }?.let { "$k: $it (${l.optJSONObject("sources")?.optString(k).orEmpty()})" } }.joinToString("\n") }?.ifBlank { null },
            "Уникати" to v.optJSONObject("lock")?.optJSONArray("avoid")?.let { a -> (0 until a.length()).joinToString(", ") { a.getString(it) } }?.ifBlank { null },
            "Адаптація запиту" to v.optJSONObject("adaptation")?.let { a -> a.optString("mode") + (if (a.optBoolean("afterBlock")) " · після відмови провайдера" else "") + (a.optJSONArray("reasons")?.let { r -> (0 until r.length()).joinToString("; ") { r.getString(it) } }?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: " · без змін") },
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
        TextButton({ shown = !shown }) { Text(if (shown) "Сховати початковий запит" else "Показати початковий запит (до адаптації)") }
        if (shown) androidx.compose.foundation.text.selection.SelectionContainer { Text(a.optString("original"), style = MaterialTheme.typography.bodySmall) }
    }
    s("prompt")?.let { prompt ->
        var open by remember { mutableStateOf(false) }
        TextButton({ open = !open }) { Text(if (open) "Сховати запит до моделі" else "Показати запит до моделі") }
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
    Text("Контекст запиту", style = MaterialTheme.typography.titleMedium)
    val type =
        when (r.type) {
            "Character" -> "Персонаж"
            "Agent" -> "Агент"
            "Project" -> "Проєкт"
            "Orphaned" -> "Власника видалено · без контексту"
            else -> "Звичайний чат · без системних інструкцій"
        }
    fun yes(b: Boolean) = if (b) "так" else "ні"
    listOf(
            "Тип" to type,
            "Власник" to r.ownerName,
            "Проєкт" to r.projectName,
            "Версія інструкцій" to r.ownerVersion.takeIf { it > 0 }?.toString(),
            "Модель (джерело)" to "${r.model} · " +
                (mapOf("conversation" to "цей чат", "agent" to "агент", "character" to "персонаж", "project" to "проєкт", "global" to "глобально", "explicit" to "вибрано вручну")[r.modelSource] ?: r.modelSource.ifBlank { "—" }),
            "Контекст проєкту" to yes(r.projectContext),
            "Інструкції агента" to yes(r.agentInstructions).takeIf { r.type == "Agent" },
            "Канон персонажа" to yes(r.characterCanon).takeIf { r.type == "Character" },
            "Інструкції персонажа" to yes(r.characterInstructions).takeIf { r.type == "Character" },
            "Записів пам’яті" to r.memories.toString(),
            "Простір пам’яті" to r.memoryNamespace.takeIf { it.isNotBlank() },
            "Фрагментів знань" to r.knowledgeChunks.toString(),
            "Відкритих тем" to r.openLoops.toString().takeIf { r.type == "Character" },
            "Повідомлень історії" to "${r.messages}" + if (r.droppedMessages > 0) " (${r.droppedMessages} старіших не вмістилось)" else "",
            "≈ Токенів / бюджет" to "${r.approxTokens} / ${r.budget}",
            "ID репліки (turnId)" to r.turnId.takeIf { it.isNotBlank() },
        )
        .filter { !it.second.isNullOrBlank() }
        .forEach { (k, v) -> InfoRow(k, v!!) }
    if (r.parts.isNotEmpty()) {
        Text("Блоки: " + r.parts.joinToString(" · ") { "${it.first} ≈${it.second}" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (r.droppedParts.isNotEmpty()) Text("Не вмістилось: " + r.droppedParts.joinToString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    if (r.memoryIds.isNotEmpty()) Text("ID записів пам’яті: " + r.memoryIds.joinToString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (meta.quality.isNotEmpty()) Text("Перевірка якості (лише позначка): " + meta.quality.joinToString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
}
