package dev.flak.ai.ui.chat

import dev.flak.ai.ui.models.displayName
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.R
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy
import dev.flak.ai.network.dialect
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** Where the camera writes a photo until it is attached (cache; `paths.xml`). */
internal const val CAMERA_DIR = "camera"

/** [text] in parts of at most [max] characters, cut after a sentence (or a line, a space) where it can be (CVM-05). */
internal fun speechChunks(text: String, max: Int): List<String> {
    val limit = max.coerceAtLeast(100)
    val out = mutableListOf<String>()
    var rest = text.trim()
    while (rest.length > limit) {
        val window = rest.substring(0, limit)
        val cut = listOf(Regex("[.!?…]\\s").findAll(window).lastOrNull()?.range?.last, window.lastIndexOf('\n').takeIf { it > 0 }, window.lastIndexOf(' ').takeIf { it > 0 })
            .firstOrNull { it != null && it > limit / 3 } ?: limit
        out += rest.substring(0, cut).trim()
        rest = rest.substring(cut).trim()
    }
    if (rest.isNotBlank()) out += rest
    return out
}

enum class ComposerMode(@StringRes val labelRes: Int) {
    CHAT(R.string.chat_mode_chat),
    IMAGE(R.string.chat_mode_image),
    VIDEO(R.string.chat_mode_video),
    /** «Створити аудіо»: the text itself, spoken by the chat's voice (no language model). */
    AUDIO(R.string.chat_mode_audio),
    RESEARCH(R.string.chat_mode_research),
}

/**
 * A composer attachment. Images keep their real bytes ("mime|path"); documents are stored as their
 * extracted text ("text/plain|path.txt") with the original [sourceMime] and [size] for display, and [originalPath]: the
 * document as the user picked it (its Library file), for opening it in an app on the phone. Only the text goes to a model.
 */
data class Attachment(val name: String, val value: String, val size: Long = 0, val sourceMime: String = "", val originalPath: String = "") {
    val mime
        get() = if (value.startsWith("data:")) value.substringAfter("data:").substringBefore(';') else value.substringBefore('|')

    val isImage
        get() = mime.startsWith("image/")

    /** A video the user attached (VIDEO-01): the file itself, sent to a model that reads video. */
    val isVideo
        get() = mime.startsWith("video/")

    /** Music/audio the user attached: the file itself, sent to a model that reads audio. */
    val isAudio
        get() = mime.startsWith("audio/")

    val path
        get() = value.substringAfter('|')
}

/** The four model slots + routing, captured as a small typed snapshot for the [selections] flow. */
data class ModelsSnapshot(
    val text: CatalogEntry?,
    val image: CatalogEntry?,
    val video: CatalogEntry?,
    val research: CatalogEntry?,
    val settings: Map<String, String>,
    val routing: ImageRoutingMode,
)

data class ChatUiState(
    val conversation: Conversation? = null,
    val messages: List<Message> = emptyList(),
    val running: Boolean = false,
    val model: CatalogEntry? = null,
    val imageModel: CatalogEntry? = null,
    val imageRoutingMode: ImageRoutingMode = ImageRoutingMode.PRIMARY_MODEL,
    val imageAvailability: dev.flak.ai.domain.context.ModelResolver.ImageAvailability = dev.flak.ai.domain.context.ModelResolver.ImageAvailability.NO_MODEL,
    val videoModel: CatalogEntry? = null,
    val videoAvailability: dev.flak.ai.domain.context.ModelResolver.ImageAvailability = dev.flak.ai.domain.context.ModelResolver.ImageAvailability.NO_MODEL,
    val videoModuleEnabled: Boolean = true,
    val audioModuleEnabled: Boolean = true,
    val researchModel: CatalogEntry? = null,
    val attachments: List<Attachment> = emptyList(),
    val mode: ComposerMode = ComposerMode.CHAT,
    val reasoning: String? = null,
    /** The open character's reasoning default (shown as the chat's fallback), or null. */
    val ownerReasoning: String? = null,
    val web: Boolean = false,
    val canWeb: Boolean = false,
    /** Wire dialect of the text model's provider (null without a model): what temperature it takes. */
    val textDialect: Dialect? = null,
    val contextTokens: Int = 0,
    val projectName: String? = null,
    val agentName: String? = null,
    val hasProviders: Boolean = true,
    val attaching: Boolean = false,
    val ownerType: ConversationType = ConversationType.MAIN,
    /** «Пам'ять між чатами» is on: a main chat can remember a message too. */
    val ordinaryMemory: Boolean = false,
    val ownerAvatar: String = "",
    val ownerId: String? = null,
    /** Temporary chat (open or about to be created): shown with an indicator in the header. */
    val incognito: Boolean = false,
    /** This chat's own settings (for a chat not created yet: what was already chosen in it). */
    val config: ChatConfig = ChatConfig(),
    val selectedPresetMode: dev.flak.ai.domain.visual.ImagePresetState = dev.flak.ai.domain.visual.ImagePresetState.AUTO,
    val globalImagePreset: dev.flak.ai.domain.visual.ImagePresetState = dev.flak.ai.domain.visual.ImagePresetState.AUTO,
    /** «Аудіо» of this chat: "Model · Voice", or null for the system voice. */
    val speechLabel: String? = null,
    /** Agents and characters «@ім'я» can name in this chat. */
    val mentionables: List<dev.flak.ai.domain.Mentions.Candidate> = emptyList(),
)

/** Ephemeral viewport for returning from the media viewer to the same conversation. */
data class ChatViewport(val itemKey: String?, val index: Int, val offset: Int, val follow: Boolean, val anchorPosition: Int?)

/** Display and model-override info for the conversation owner. Pure; unit-tested. */
data class OwnerInfo(
    val type: ConversationType = ConversationType.MAIN,
    val id: String? = null,
    val name: String? = null,
    val avatar: String = "",
    val projectName: String? = null,
    val overrides: Map<ModelSlot, String> = emptyMap(),
    /**
     * Whether the owner (character) allows the chat to use the web search tool. Null for
     * non-character owners and for unknown characters — the chat defaults to "allowed" in
     * that case so the global default still applies. Project/agent owners don't gate web
     * search on a per-owner flag (the model and the chat config do).
     */
    val webSearchAllowed: Boolean? = null,
    /** The character's own reasoning default ([Character.textReasoning]), or null to inherit the global one. */
    val reasoning: String? = null,
) {
    companion object {
        fun of(c: Conversation, projects: List<Project>, agents: List<Agent>, characters: List<Character>): OwnerInfo {
            fun project(id: String?) = projects.find { it.id == id }
            val base =
                when (c.kind) {
                    ConversationType.MAIN -> OwnerInfo()
                    ConversationType.PROJECT ->
                        project(c.ownerId)?.let { p ->
                            OwnerInfo(ConversationType.PROJECT, p.id, null, p.icon, p.name, mapOf(ModelSlot.TEXT to p.textModel, ModelSlot.IMAGE to p.imageModel, ModelSlot.RESEARCH to p.researchModel))
                        } ?: OwnerInfo()
                    ConversationType.AGENT ->
                        agents.find { it.id == c.ownerId }?.let { a ->
                            val p = project(a.projectId)
                            OwnerInfo(ConversationType.AGENT, a.id, a.name, a.avatar, p?.name, mapOf(ModelSlot.TEXT to a.model.ifBlank { p?.textModel.orEmpty() }, ModelSlot.IMAGE to p?.imageModel.orEmpty(), ModelSlot.RESEARCH to p?.researchModel.orEmpty()))
                        } ?: OwnerInfo()
                    ConversationType.CHARACTER ->
                        characters.find { it.id == c.ownerId }?.let { ch ->
                            val p = project(ch.projectId)
                            OwnerInfo(ConversationType.CHARACTER, ch.id, ch.name, ch.avatar, p?.name, mapOf(ModelSlot.TEXT to ch.textModel.ifBlank { p?.textModel.orEmpty() }, ModelSlot.IMAGE to ch.imageModel.ifBlank { p?.imageModel.orEmpty() }, ModelSlot.VIDEO to ch.videoModel), webSearchAllowed = ch.webSearch, reasoning = ch.textReasoning.ifBlank { null })
                        } ?: OwnerInfo()
                    // A shared chat has no owner: its name is its title, each member speaks with her own model (ROOM-02).
                    ConversationType.ROOM -> OwnerInfo(ConversationType.ROOM, c.id, c.title)
                }
            val withOverride = if (c.modelOverride.isNotBlank()) base.overrides + (ModelSlot.TEXT to c.modelOverride) else base.overrides
            return base.copy(overrides = withOverride.filterValues { it.isNotBlank() })
        }
    }
}

sealed interface ChatEffect {
    data class Navigate(val route: String) : ChatEffect

    /** Open the text model picker (e.g. to choose a vision model for attached images). */
    data object PickModel : ChatEffect

    /** Ask for POST_NOTIFICATIONS (Android 13+) after the user agreed in context. */
    data object RequestNotifications : ChatEffect

    /** Open the chat's «Аудіо» voice list. */
    data object PickSpeech : ChatEffect
}

@HiltViewModel
class ChatViewModel
@Inject
constructor(
    private val dao: LumaDao,
    private val prefs: Preferences,
    private val models: ModelRepository,
    private val engine: ChatEngine,
    private val session: Session,
    private val notices: Notices,
    private val images: ImageService,
    private val credentials: Credentials,
    private val characters: CharacterDao,
    private val memory: MemoryDao,
    private val resolver: dev.flak.ai.domain.context.ConversationResolver,
    private val modelResolver: dev.flak.ai.domain.context.ModelResolver,
    private val research: dev.flak.ai.domain.research.ResearchService,
    private val visual: dev.flak.ai.domain.visual.VisualEngine,
    private val jobDao: GenerationJobDao,
    private val deviceActions: dev.flak.ai.domain.android.AndroidActionExecutor,
    private val continuity: dev.flak.ai.domain.character.ContinuityEngine,
    @ApplicationContext private val context: Context,
    private val speech: dev.flak.ai.domain.ChatSpeech,
    private val creator: ConversationCreator,
    /** Shared chats' turns; always given by Hilt (tests that make the screen by hand have no rooms). */
    private val rooms: dev.flak.ai.domain.room.RoomEngine? = null,
) : ViewModel() {
    private val chatViewports = mutableMapOf<String, ChatViewport>()

    /** A user-visible string in the in-app language (the ViewModel only has the application context). */
    private fun str(@StringRes id: Int, vararg args: Any): String = AppLanguageSettings.text(context, id, *args)

    fun viewport(conversationId: String?): ChatViewport? = conversationId?.let(chatViewports::get)

    fun saveViewport(conversationId: String?, viewport: ChatViewport) {
        if (conversationId != null) chatViewports[conversationId] = viewport
    }

    fun resumeDeviceAction(token: String) = launch {
        val result = deviceActions.resume(token)
        notices.post(when (result.confirmationReason) {
            dev.flak.ai.domain.android.ActionResult.REASON_USER_DECLINED -> str(R.string.chat_action_declined)
            dev.flak.ai.domain.android.ActionResult.REASON_CONFIRMATION_UNAVAILABLE -> str(R.string.chat_action_confirmation_unavailable)
            dev.flak.ai.domain.android.ActionResult.REASON_CONFIRMATION_TIMEOUT -> str(R.string.chat_action_confirmation_timeout)
            else -> result.message
        })
    }
    /** Draft text is its own flow so typing never recomposes the message list. */
    val draft = MutableStateFlow("")

    /**
     * DEVICE FAIL: after Send, already-sent text could remain visibly in the input field. Root
     * cause: Compose's `BasicTextField` is a controlled component, but Android's IME keeps its own
     * text/composition buffer — right after `draft.value` is cleared to "" here, a trailing IME
     * callback (autocorrect finalizing a composition, predictive text, spell-check) can still fire
     * `onValueChange` with the IME's own STALE (pre-clear) buffer contents, visually reviving the
     * just-sent text even though the ViewModel's own state was already correctly cleared. Bumped
     * every time a send/clear (never a normal keystroke) empties the draft; the Composer wraps its
     * text field in `key(draftGeneration)`, forcing Compose to fully discard and recreate the field
     * (and its IME connection) so a stale IME callback from the OLD instance can never land on it.
     */
    val draftGeneration = MutableStateFlow(0)
    private val attachments = MutableStateFlow<List<Attachment>>(emptyList())
    /** Serializes every change of a draft's attachments: read the saved list, change it, save it. */
    private val attachmentWrites = Mutex()

    /** Values this composer saved recently; their late Room echoes are not "another writer". */
    private val writtenAttachments = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    private val mode = MutableStateFlow(ComposerMode.CHAT)
    /** Immediate UI mirror while a per-chat selection is being committed to Room. */
    private val presetSelectionPending = MutableStateFlow<Map<String, dev.flak.ai.domain.visual.ImagePresetState>>(emptyMap())
    private val presetSelectionMutex = Mutex()
    private val attaching = MutableStateFlow(false)
    private val _effects = MutableSharedFlow<ChatEffect>(extraBufferCapacity = 4)
    val effects = _effects.asSharedFlow()
    private var draftJob: Job? = null
    /** FlaK's own web search can run: DuckDuckGo (default, no key) or an explicitly chosen API backend with its key. */
    private var searchConfigured = MutableStateFlow(true)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val conversation =
        session.current.flatMapLatest { id -> if (id == null) flowOf(null) else dao.conversationFlow(id) }
            .distinctUntilChanged()

    /** Catalog display names for the model labels on messages (exact ids when a model has none). */
    val modelNames: StateFlow<dev.flak.ai.ui.models.ModelNames> =
        models.catalog.map { dev.flak.ai.ui.models.ModelNames.of(it) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), dev.flak.ai.ui.models.ModelNames.EMPTY)

    /** Messages are windowed: very long conversations load only the newest [window] rows. */
    private val window = MutableStateFlow(PAGE)

    /**
     * The user's message from the tap on Send until Room emits it: [Echo.chat] is the chat open at the
     * tap (null: a chat that is still being created). Before, the message appeared only after the whole
     * send preparation (5–7 serial reads, model resolution, the write) and Room's invalidation, so on a
     * loaded device it showed late and the composer kept the text meanwhile (SendScrollUiTest, CI red
     * since rc.15). The saved row has the same id, so the list keeps its item and nothing jumps.
     */
    /**
     * Atomic turn state combining the echoed user message and a character chat's «Пише…» row from the tap until the
     * engine writes the reply under the same id (UI-23). Merging `echo` + `pendingReply` avoids non-atomic frames and
     * works even on cold-start before `state` finishes loading `owner` and `model`.
     */
    private data class PendingTurn(
        val chat: String?,
        val message: Message,
        val replyId: String? = null,
        val reply: Message? = null,
        val pendingCharacterReply: Boolean = false,
    )
    private val pendingTurn = MutableStateFlow<PendingTurn?>(null)
    @Volatile private var prewarmedChatId: String? = null
    private val prewarmedImageJson = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val prewarmedImages = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun resetPrewarmIfChatChanged(chatId: String?) {
        if (prewarmedChatId != chatId) {
            prewarmedChatId = chatId
            prewarmedImageJson.clear()
            prewarmedImages.clear()
        }
    }

    private fun prewarmImageBounds(rows: List<Message>) {
        if (prewarmedImageJson.size > 512) prewarmedImageJson.clear()
        if (prewarmedImages.size > 1024) prewarmedImages.clear()
        val paths = ArrayList<String>()
        for (msg in rows) {
            val raw = msg.images
            if (raw.isBlank() || raw == "[]" || !prewarmedImageJson.add(raw)) continue
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: continue
            for (i in 0 until arr.length()) {
                val path = arr.optString(i).substringAfter('|')
                if (path.isNotEmpty() && prewarmedImages.add(path)) paths.add(path)
            }
        }
        if (paths.isNotEmpty()) {
            viewModelScope.launch(Dispatchers.IO) {
                for (path in paths) dev.flak.ai.domain.visual.MediaBoundsCache.measureAndCache(path)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val rawMessages =
        combine(
            combine(session.current, window, ::Pair).flatMapLatest { (id, limit) ->
                resetPrewarmIfChatChanged(id)
                if (id == null) flowOf(emptyList())
                else dao.recentMessages(id, limit).onEach { loadedRows = it.size; prewarmImageBounds(it) }
            },
            session.current,
            pendingTurn,
        ) { rows, current, turn ->
            val turnActive = turn != null && (turn.chat == null || turn.chat == current)
            val hasEchoInRows = turn != null && rows.any { it.id == turn.message.id }
            val hasReplyInRows = turn?.replyId != null && rows.any { it.id == turn.replyId }
            if (turn != null && hasEchoInRows && (turn.replyId == null || hasReplyInRows)) {
                pendingTurn.compareAndSet(turn, null)
            }
            val shown = when {
                !turnActive -> rows
                hasEchoInRows -> rows
                else -> rows + turn.message
            }
            val activeTurn = turn?.takeIf { turnActive && !hasReplyInRows && shown.lastOrNull()?.id == it.message.id }
            Triple(shown, current, activeTurn)
        }

    /** Message id → state of its latest voice delivery (GENERATING, FAILED, …) in the open chat. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val voiceJobs: StateFlow<Map<String, String>> =
        session.current.flatMapLatest { id -> if (id == null) flowOf(emptyList()) else jobDao.voiceJobs(id) }
            .map { jobs -> jobs.associate { it.messageId to it.state } }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** How many rows the window holds now: fewer than it asks for means the whole chat is loaded (CVM-09). */
    @Volatile private var loadedRows = 0

    /**
     * CVM-09 (audit 9.5.0): the window grows only while there is more to load, and starts again for each chat. It grew by 150 at every
     * new message near the top of a short chat and was never reset, so a long chat opened later read thousands of rows each write.
     */
    fun loadEarlier() {
        if (loadedRows < window.value) return
        window.update { it + PAGE }
    }

    init {
        viewModelScope.launch { session.current.drop(1).distinctUntilChanged().collect { loadedRows = 0; window.value = PAGE } }
    }

    /** Owner of the open conversation, derived only from its type and ownerId. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val owner: Flow<OwnerInfo> =
        conversation.flatMapLatest { c ->
            if (c == null) flowOf(OwnerInfo())
            else combine(dao.projects(), dao.agents(), characters.characters()) { projects, agents, chars -> OwnerInfo.of(c, projects, agents, chars) }
        }


    /** The open character's profile voice (Character.voiceConfig): the chat's default «Аудіо». */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val characterVoice: Flow<String?> =
        conversation.flatMapLatest { c -> c?.characterId?.let { id -> characters.characters().map { list -> list.firstOrNull { it.id == id }?.voiceConfig } } ?: flowOf(null) }
            .distinctUntilChanged()

    /** What the Tools row names is what «Озвучити» will speak with (ChatSpeech.resolve), never a guessed voice. */
    private val speechLabel: Flow<String?> =
        combine(conversation, session.pending, speech.candidates, characterVoice) { c, pending, _, voice -> (c?.config ?: pending.config) to voice }
            .map { (config, voice) ->
                when (val r = speech.resolve(config, voice)) {
                    is ChatSpeech.Resolved.Ready -> "${r.choice.entry.displayName} · ${r.choice.voice.label}" +
                        if (r.fromCharacter) " · " + str(R.string.tools_audio_from_profile) else ""
                    is ChatSpeech.Resolved.Unavailable -> str(R.string.tools_audio_unavailable, r.voice.ifBlank { r.model })
                    ChatSpeech.Resolved.System -> null
                }
            }
            .distinctUntilChanged()

    /** Speech models and voices for the «Аудіо» picker. */
    val speechCandidates = speech.candidates.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** «Аудіо»: a speech model and voice for this chat, or null (the character's profile voice, else the system voice). */
    fun chooseSpeech(entry: CatalogEntry?, voice: String?) = launch {
        speech.preview.stop()
        if (entry != null && voice != null) speechCandidates.value.firstOrNull { it.first.ref == entry.ref }?.second?.firstOrNull { it.id == voice }?.let { speech.remember(entry, it) }
        updateConfig { it.copy(speechModel = entry?.ref, speechVoice = voice?.takeIf { entry != null }) }.join()
    }

    val speechRecent = speech.recent.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val speechPreviewState = speech.preview.state

    /** «Прослухати» a voice in the picker (one short cached sample per voice). */
    fun previewSpeech(entry: CatalogEntry, voice: dev.flak.ai.domain.character.VoiceOption) = launch {
        speech.preview.toggle(entry, voice).onFailure { notices.post(str(R.string.voice_picker_sample_failed, it.message ?: it.javaClass.simpleName)) }
    }

    fun stopSpeechPreview() = speech.preview.stop()

    /** Agents and characters «@» can name here: never the open chat's own owner (by type and id). */
    private val mentionCandidates: Flow<List<dev.flak.ai.domain.Mentions.Candidate>> =
        combine(dao.agents(), characters.characters(), conversation) { agents, chars, c ->
            dev.flak.ai.domain.Mentions.excludingOwner(
                agents.filter { dev.flak.ai.domain.Mentions.agentAllowedIn(it, c?.projectId) }
                    .map { dev.flak.ai.domain.Mentions.Candidate(dev.flak.ai.domain.Mention.AGENT, it.id, it.name) } +
                    chars.map { dev.flak.ai.domain.Mentions.Candidate(dev.flak.ai.domain.Mention.CHARACTER, it.id, it.name) },
                c?.type,
                c?.ownerId,
            )
        }.distinctUntilChanged()

    /** Chat-level choices: the open chat's own, or those made in a chat that is not created yet. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val chatChoices: Flow<Pair<ChatConfig, String>> =
        combine(conversation, session.pending) { c, pending -> if (c != null) c.config to c.modelOverride else pending.config to pending.model }

    /**
     * MODEL-01 (the user, 2026-10-22: «MiniMax M3 встановлений як модель за замовчуванням. Після вибору іншої моделі галочка у
     * списку моделей продовжує відображатися біля MiniMax M3», «Виключи ситуації, коли інтерфейс показує одну модель, а запит
     * надсилається іншій»). What the chat shows is what its requests use: both decide through ModelResolver's rules (`textOf`,
     * `imageResolutionOf`, …) on a scope made by ConversationResolver.scopeOf. Before, the screen had a chain of its own: a chosen
     * model missing from the catalog fell through to the owner's or the app's (the request failed instead), and the chat's own
     * research model was shown but never used. The screen reads only what it already holds (the catalog, the settings, the
     * owners' rows): resolving through database reads on every preference write froze the test JVM in half of the 7.0.10 runs.
     */
    private val scopeNow: Flow<dev.flak.ai.domain.context.ConversationScope> =
        combine(conversation, session.pending, dao.projects(), dao.agents(), characters.characters()) { c, pending, projects, agents, chars ->
            dev.flak.ai.domain.context.ConversationResolver.scopeOf(c ?: pendingConversation(pending),
                { id -> projects.find { it.id == id } }, { id -> agents.find { it.id == id } }, { id -> chars.find { it.id == id } }, { null })
        }

    private val selections =
        combine(models.catalog, prefs.values, dao.providers(), scopeNow) { catalog, settings, providers, scope ->
            val byRef = catalog.associateBy { it.ref }
            val providerOf = providers.associateBy { it.id }
            fun find(ref: String) = byRef[ref]?.let { e -> providerOf[e.entity.providerId]?.let { it to e.entity } }
            fun entry(r: dev.flak.ai.domain.context.ModelResolver.Resolved?) = r?.let { byRef[it.provider.id + "|" + it.model.id] }
            val info = { m: ModelEntity -> byRef[m.providerId + "|" + m.id]?.info ?: models.info(m) }
            val text = dev.flak.ai.domain.context.ModelResolver.textOf(scope, settings, ::find, info)
            val image = dev.flak.ai.domain.context.ModelResolver.imageResolutionOf(scope, settings, false, text?.let { it.provider to it.model }, ::find, info).target
            ModelsSnapshot(entry(text), entry(image), entry(dev.flak.ai.domain.context.ModelResolver.videoOf(scope, settings, ::find, info)),
                entry(dev.flak.ai.domain.context.ModelResolver.researchOf(scope, settings, ::find, info)), settings,
                dev.flak.ai.domain.context.ModelResolver.imageModeOf(scope, settings))
        }

    /** A chat not created yet is the main chat it will be, with what was chosen in it. */
    private fun pendingConversation(pending: Session.PendingChat) = Conversation(chatConfig = pending.config.toJson(), modelOverride = pending.model, incognito = pending.incognito)

    /** The open chat's scope, read from the database (the requests'). */
    private suspend fun scopeFor(c: Conversation?): dev.flak.ai.domain.context.ConversationScope = resolver.resolve(c ?: pendingConversation(session.pending.value))

    val state: StateFlow<ChatUiState> =
        combine(
                conversation,
                rawMessages,
                // Stop follows the engine's job registry for the OPEN chat id, not the conversation
                // row: re-saving the row (model / settings change) can never flip it back to Send.
                combine(session.current, engine.active) { id, active -> id != null && id in active }.distinctUntilChanged(),
                selections,
                combine(
                    combine(attachments, mode, attaching, ::Triple),
                    searchConfigured,
                    dao.providers(),
                    session.pending,
                    owner,
                ) { (a, m, at), search, providers, pending, ownerInfo -> ComposerExtras(a, m, at, search, providers, pending) to ownerInfo },
            ) { c, (shown, _, activeTurn), running, snapshot, composed ->
                val (extras, owner) = composed
                val (text, image, video, research, settings, imageRouting) = snapshot
                val pendingReplyMsg = activeTurn?.let { turn ->
                    turn.reply ?: turn.replyId?.takeIf {
                        turn.pendingCharacterReply && (c?.kind ?: owner.type) == ConversationType.CHARACTER
                    }?.let { replyId ->
                        text?.let { model ->
                            Message(
                                id = replyId,
                                conversationId = c?.id ?: turn.chat.orEmpty(),
                                role = "assistant",
                                status = GenerationState.Preparing.name,
                                model = model.entity.id,
                                provider = model.providerName,
                                created = turn.message.created + 1,
                            )
                        }
                    }
                }
                val msgs = if (pendingReplyMsg != null) shown + pendingReplyMsg else shown
                val info = text?.info
                val config = c?.config ?: extras.pending.config
                // In a character chat the character's own web access is the switch unless the chat sets one (ChatSettings.resolve).
                // Web on by default outside character chats (ChatEngine.resolve): the Tools indicator matches the request.
                val web = config.web ?: owner.webSearchAllowed?.takeIf { owner.type == ConversationType.CHARACTER } ?: (settings["web"] != "false")
                // Per-character web-search toggle: characters own web access. Project/agent
                // owners don't gate it (the model + chat config + global default do).
                val characterAllowsWeb = owner.webSearchAllowed ?: true
                val canWeb =
                    characterAllowsWeb &&
                        info != null &&
                        (dialect(providerOf(text, extras.providers)) != Dialect.OPENAI_COMPATIBLE ||
                            info.capabilities.webSearch || (info.capabilities.tools && extras.search))
                ChatUiState(
                    conversation = c,
                    messages = msgs,
                    running = running,
                    model = text,
                    imageModel = image,
                    imageRoutingMode = imageRouting,
                    imageAvailability = when {
                        !MediaModule.PHOTO.enabled(settings) -> dev.flak.ai.domain.context.ModelResolver.ImageAvailability.DISABLED
                        imageRouting == ImageRoutingMode.NONE -> dev.flak.ai.domain.context.ModelResolver.ImageAvailability.DISABLED
                        image == null -> dev.flak.ai.domain.context.ModelResolver.ImageAvailability.NO_MODEL
                        else -> dev.flak.ai.domain.context.ModelResolver.imageCapability(
                            image.info,
                            if (imageRouting == ImageRoutingMode.PRIMARY_MODEL && image != text)
                                ImageRoutingMode.SEPARATE_GENERATOR else imageRouting,
                        )
                    },
                    videoModel = video,
                    videoAvailability = when {
                        !MediaModule.VIDEO.enabled(settings) -> dev.flak.ai.domain.context.ModelResolver.ImageAvailability.DISABLED
                        video == null -> dev.flak.ai.domain.context.ModelResolver.ImageAvailability.NO_MODEL
                        !video.info.executableVideo -> dev.flak.ai.domain.context.ModelResolver.ImageAvailability.UNSUPPORTED_GENERATION
                        else -> dev.flak.ai.domain.context.ModelResolver.ImageAvailability.AVAILABLE
                    },
                    videoModuleEnabled = MediaModule.VIDEO.enabled(settings),
                    ordinaryMemory = settings["ordinaryChatMemory"] == "true",
                    audioModuleEnabled = MediaModule.AUDIO.enabled(settings),
                    researchModel = research,
                    attachments = extras.attachments,
                    mode = extras.mode,
                    // The chat's own choice, else the character's default, else the global one (ChatSettings.reasoningFor).
                    reasoning = (config.reasoning ?: owner.reasoning?.let { if (it == dev.flak.ai.domain.REASONING_AS_MODEL) "" else it } ?: settings["reasoning"])
                        ?.takeIf { it.isNotBlank() && info?.reasoning?.supported == true },
                    ownerReasoning = owner.reasoning,
                    web = web && canWeb,
                    canWeb = canWeb,
                    textDialect = text?.let { dialect(providerOf(it, extras.providers)) },
                    contextTokens = msgs.drop(msgs.indexOfLast { it.role == Message.CONTEXT_RESET } + 1).filter { it.role == "user" || it.role == "assistant" }.sumOf { estimateTokens(it.text) },
                    projectName = null,
                    agentName = null,
                    hasProviders = extras.providers.isNotEmpty(),
                    attaching = extras.attaching,
                    incognito = c?.incognito ?: extras.pending.incognito,
                    config = config,
                    selectedPresetMode = dev.flak.ai.domain.visual.ImagePresetState.selected(
                        config.selectedImagePreset, config.imagePreset, settings[dev.flak.ai.domain.visual.ImagePresetState.KEY],
                    ),
                    globalImagePreset = dev.flak.ai.domain.visual.ImagePresetState.parse(
                        settings[dev.flak.ai.domain.visual.ImagePresetState.KEY],
                        dev.flak.ai.domain.visual.ImagePresetState.AUTO,
                    ),
                )
            }
            .combine(owner) { s, o -> s.copy(projectName = o.projectName, agentName = o.name, ownerType = o.type, ownerAvatar = o.avatar, ownerId = o.id) }
            .combine(presetSelectionPending) { s, pending -> s.copy(selectedPresetMode = pending[s.conversation?.id] ?: s.selectedPresetMode) }
            .combine(mentionCandidates) { s, m -> s.copy(mentionables = m) }
            .combine(speechLabel) { s, label -> s.copy(speechLabel = label) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ChatUiState())

    private data class ComposerExtras(
        val attachments: List<Attachment>,
        val mode: ComposerMode,
        val attaching: Boolean,
        val search: Boolean,
        val providers: List<ProviderEntity>,
        val pending: Session.PendingChat,
    )

    private fun providerOf(entry: CatalogEntry, providers: List<ProviderEntity>) =
        providers.find { it.id == entry.entity.providerId } ?: ProviderEntity(name = "", baseUrl = "")


    init {
        viewModelScope.launch {
            session.awaitRestored()
            var selection = session.selectionEpoch()
            session.current.collect { id ->
                // The composer mode belongs to the chat it was chosen in: opening another chat (a
                // character's, say) never carries a manual Image/Video/Research mode into it. A chat
                // created from the pending one (Session.opened, no new selection) keeps the mode the
                // user just chose for its first message.
                val epoch = session.selectionEpoch()
                if (epoch != selection) {
                    mode.value = ComposerMode.CHAT
                    generatorRetry = null
                }
                selection = epoch
                loadDraft(id)
                // Opening a chat is "read": clear its result notification and refresh the group
                // summary so it never lingers as an orphan once nothing is left in the group.
                if (id != null) dev.flak.ai.domain.background.Notifications.cancelResult(context, id)
            }
        }
        viewModelScope.launch {
            prefs.values.distinctUntilChanged().collect { s ->
                searchConfigured.value = withContext(Dispatchers.IO) { dev.flak.ai.domain.research.keylessApiBackend(s, credentials) == null }
            }
        }
        // Room is the source of truth for draft attachments, so other screens (gallery → chat)
        // can add to the draft and the composer reflects it.
        // Only another writer's value is adopted: an echo of this composer's own earlier write
        // arriving late put an older list back while a later attach was suspended, and that attach
        // then saved the older list (several files picked at once lost some of them).
        viewModelScope.launch {
            conversation.collect { c ->
                if (c != null && c.id == loadedDraftFor && !attachmentWrites.isLocked && c.draftAttachments !in writtenAttachments &&
                    c.draftAttachments != encodeAttachments(attachments.value))
                    attachments.value = decodeAttachments(c.draftAttachments)
            }
        }
    }

    private fun encodeAttachments(list: List<Attachment>) =
        JSONArray(list.map { JSONObject().put("name", it.name).put("value", it.value).put("size", it.size).put("mime", it.sourceMime)
            .apply { if (it.originalPath.isNotBlank()) put("originalPath", it.originalPath) } }).toString()

    private fun decodeAttachments(raw: String): List<Attachment> =
        runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).map { arr.getJSONObject(it).let { a -> Attachment(a.getString("name"), a.getString("value"), a.optLong("size"), a.optString("mime"), a.optString("originalPath")) } }
            }
            .getOrDefault(emptyList())

    private var loadedDraftFor: String? = "unset"
    /**
     * CHAT-01: the chat and the text typed in it that updateDraft has not written yet. A switch to another chat within the
     * 300 ms wait dropped that write, and the chat kept an older draft or none (the user, 2026-10-22: «чи не губиться текст у полі
     * введення під час … перемикання чатів»). Emptied when the text is written, sent or cleared.
     */
    private var unwrittenDraft: Pair<String, String>? = null
    private var draftEditRevision = 0L
    private var attachmentEditRevision = 0L
    // The chat selection (Session.selectionEpoch) the user last edited the draft / attachments in.
    // A character's or agent's new chat appears without a new selection (completeOwnerChat): what
    // was typed since «Новий чат» belongs to it and must not be replaced by its empty saved draft.
    // The same holds when this loader first runs late, after the user already typed.
    private var draftEditEpoch = -1L
    private var attachmentEditEpoch = -1L

    private suspend fun loadDraft(id: String?) {
        // What was typed in the chat the user leaves and not yet written (the 300 ms wait of updateDraft) is that chat's draft now.
        unwrittenDraft?.takeIf { it.first != id }?.let { (chat, text) -> unwrittenDraft = null; dao.draft(chat, text) }
        if (id == loadedDraftFor) return
        loadedDraftFor = id
        val epoch = session.selectionEpoch()
        val draftRevision = if (draftEditEpoch == epoch) -1L else draftEditRevision
        val attachmentRevision = if (attachmentEditEpoch == epoch) -1L else attachmentEditRevision
        val c = id?.let { dao.conversation(it) }
        // A slow Room lookup must not overwrite text entered after this chat was selected, or
        // apply an old chat's draft after the user has already switched to another chat.
        if (session.current.value != id) return
        if (draftEditRevision == draftRevision) {
            draft.value = c?.draft.orEmpty()
            // Another chat's draft, not an echo of what was typed: the field takes it whatever it held before (CVM-01).
            draftGeneration.update { it + 1 }
        }
        if (attachmentEditRevision == attachmentRevision)
            attachments.value = c?.draftAttachments?.let(::decodeAttachments) ?: emptyList()
    }

    private fun fail(e: Throwable) {
        if (e is CancellationException) throw e
        if (e is NoTextModelChosen) return
        // CVM-14 (audit 9.5.0): why a document cannot be read, in the app's language.
        if (e is dev.flak.ai.domain.DocumentUnreadable) {
            notices.post(str(when (e.kind) {
                dev.flak.ai.domain.DocumentUnreadable.Kind.BINARY -> R.string.chat_doc_binary
                dev.flak.ai.domain.DocumentUnreadable.Kind.NO_TEXT -> R.string.chat_doc_no_text
                dev.flak.ai.domain.DocumentUnreadable.Kind.PDF_NEEDS_ANDROID_15 -> R.string.chat_doc_pdf_android
                dev.flak.ai.domain.DocumentUnreadable.Kind.PDF_NO_TEXT_LAYER -> R.string.chat_doc_pdf_scanned
            }), e.message.orEmpty())
            return
        }
        val n = e.normalized()
        notices.post(n.message, n.raw)
    }

    private fun launch(block: suspend CoroutineScope.() -> Unit) =
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Errors (not only exceptions) become a notice; the app never closes on a send.
                fail(e)
            }
        }

    /**
     * The open chat, or a new one carrying what was already chosen in it (temporary, settings, model).
     * Only [ConversationCreator] creates it, for every screen: the draft saver and Send each found none
     * and once made two.
     */
    internal suspend fun ensureConversation(): Conversation {
        val (c, created) = creator.ensure()
        if (created) loadedDraftFor = c.id
        return c
    }

    /** Changes this chat's own settings; other chats and the global defaults stay as they are. */
    fun updateConfig(transform: (ChatConfig) -> ChatConfig) = launch {
        val id = session.current.value
        if (id == null || !dao.editChatConfig(id, transform)) session.updatePending { it.copy(config = transform(it.config)) }
    }

    /** "Як у глобальних налаштуваннях": the chat follows the global defaults again. */
    fun useGlobalDefaults() = launch {
        val c = session.current.value?.let { dao.conversation(it) }
        if (c == null) session.updatePending { it.copy(config = ChatConfig(), model = "") }
        else {
            // A character chat keeps its reference selection separate from "global" settings; a room keeps its members/schedule.
            dao.chatConfigAndModel(c.id, ChatConfig(references = c.config.references, chooseModel = c.config.chooseModel, room = c.config.room).toJson(), "")
        }
        notices.post(str(R.string.chat_vm_uses_global))
    }

    /** Character references of this chat (for the per-generation selection). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val characterReferences: StateFlow<List<CharacterReference>> =
        conversation.flatMapLatest { c -> c?.characterId?.let { characters.referencesFlow(it) } ?: flowOf(emptyList()) }
            .map { list -> list.filter { !it.isDocument && it.enabled } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** null = the character's default set. */
    fun selectReferences(ids: List<String>?) = updateConfig { it.copy(references = ids) }

    /** The global values a chat follows while its own setting is "Глобально". */
    data class GlobalDefaults(val adaptation: String? = null, val fidelity: String? = null, val web: Boolean = false, val reasoning: String? = null, val temperature: Double? = null, val imageRoutingMode: String? = null, val legacyImageModel: String? = null, val imagePreset: String? = null)

    /** ExperimentalFeature.SMOOTH_KEYBOARD: the composer rides the keyboard, the list moves once (Settings → «Додаткові можливості»). */
    val smoothKeyboard: StateFlow<Boolean> = prefs.values.map { dev.flak.ai.domain.proactive.ExperimentalFeature.SMOOTH_KEYBOARD.enabled(it) }
        .distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** ExperimentalFeature.COMPOSE_TEXT: the reply's prose drawn by Compose. */
    val composeText: StateFlow<Boolean> = prefs.values.map { dev.flak.ai.domain.proactive.ExperimentalFeature.COMPOSE_TEXT.enabled(it) }
        .distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, dev.flak.ai.domain.proactive.ExperimentalFeature.COMPOSE_TEXT.defaultOn)

    /** ExperimentalFeature.PHOTO_PROMPT: «Промпт ⌄» under a photo (Settings → «Розробник»), off by default. */
    val showPhotoPrompt: StateFlow<Boolean> = prefs.values.map { dev.flak.ai.domain.proactive.ExperimentalFeature.PHOTO_PROMPT.enabled(it) }
        .distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val globalDefaults: StateFlow<GlobalDefaults> =
        prefs.values
            .map { s ->
                GlobalDefaults(
                    adaptation = s[dev.flak.ai.domain.visual.AdaptationMode.KEY],
                    fidelity = s[dev.flak.ai.domain.visual.FidelityMode.KEY],
                    web = s["web"] != "false",
                    reasoning = s["reasoning"],
                    temperature = GenerationOptions.fromJson(s["generation"]).temperature,
                    imageRoutingMode = s[ImageRoutingMode.KEY],
                    legacyImageModel = s[ModelSlot.IMAGE.key],
                    imagePreset = s[dev.flak.ai.domain.visual.ImagePresetState.KEY],
                )
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), GlobalDefaults())

    /** LAUNCH-01: what the composer of the chat just opened by a widget, shortcut or share does (taken once). */
    val composerLaunch = session.composerLaunch

    fun takeComposerLaunch() = session.takeComposerLaunch()

    fun updateDraft(value: String) {
        draftEditRevision++
        draftEditEpoch = session.selectionEpoch()
        draft.value = value
        draftJob?.cancel()
        unwrittenDraft = session.current.value?.let { it to value }
        val selection = session.selectionEpoch()
        draftJob =
            viewModelScope.launch {
                delay(300)
                if (session.selectionEpoch() != selection) return@launch
                if (value.isBlank() && session.current.value == null) return@launch
                val c = ensureConversation()
                if (session.selectionEpoch() != selection) return@launch
                dao.draft(c.id, value)
                if (unwrittenDraft == c.id to value) unwrittenDraft = null
            }
    }

    fun setMode(value: ComposerMode) {
        if (mode.value == value) return
        mode.value = value
        clearPendingOfferOnModeExit()
    }

    /** Leaving the normal chat flow abandons a pending photo offer: mode exit clears the flag. */
    private fun clearPendingOfferOnModeExit() {
        if (mode.value == ComposerMode.CHAT) return
        session.current.value?.let { launch { visual.dismissPendingImage(it) } }
    }

    /** Web search for this chat only. */

    /** Reasoning for this chat only. */
    fun setReasoning(effort: String?) = updateConfig { it.copy(reasoning = effort.orEmpty()) }

    /**
     * Applies [change] to [target]'s saved draft attachments (the open chat when null) and saves the
     * result; the composer shows it only while that chat is open. Starts from the saved list, so a
     * gallery → chat addition made meanwhile is kept. [change] returning null leaves the draft as is.
     */
    private suspend fun editAttachments(target: Conversation? = null, change: (List<Attachment>) -> List<Attachment>?): List<Attachment>? =
        attachmentWrites.withLock {
            val c = target ?: ensureConversation()
            var next: List<Attachment>? = null
            // One transaction with the read: an addition from the Images studio or the Library made
            // meanwhile (another screen, another ViewModel) is never written over.
            dao.editDraftAttachments(c.id) { raw ->
                change(decodeAttachments(raw))?.also { next = it }?.let(::encodeAttachments)?.also { written ->
                    synchronized(writtenAttachments) {
                        writtenAttachments += written
                        if (writtenAttachments.size > 16) writtenAttachments.remove(writtenAttachments.first())
                    }
                }
            } ?: return@withLock null
            val result = next ?: return@withLock null
            if (session.current.value == c.id) {
                attachmentEditRevision++
                attachmentEditEpoch = session.selectionEpoch()
                attachments.value = result
            }
            result
        }

    fun removeAttachment(item: Attachment) = launch {
        editAttachments { it - item }
    }

    /**
     * Images keep their bytes and REAL format (sniffed, not trusted from the file name or the
     * provider's MIME); documents are extracted to text. Bytes are never turned into prompt text.
     */
    fun attach(uri: Uri) = launch {
        attaching.value = attachesRunning.incrementAndGet() > 0
        try { attachCopy(uri) } finally {
            // The camera wrote its photo for this attachment alone; FlaK keeps its own copy (CVM-18).
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                uri.takeIf { it.scheme == "file" }?.path?.let(::File)?.takeIf { it.canonicalFile.parentFile == File(context.cacheDir, CAMERA_DIR).canonicalFile }?.delete()
            }
        }
    }

    private suspend fun attachCopy(uri: Uri) {
        try {
            val conversation = ensureConversation()
            var library: LibraryItem? = null
            val item =
                withContext(Dispatchers.IO) {
                    if (uri.scheme == "file") {
                        val target = uri.path?.takeIf { it.isNotBlank() }?.let { File(it).canonicalFile }
                            ?: throw IllegalArgumentException(str(R.string.common_file_read_failed))
                        val dataRoot = context.filesDir.parentFile?.canonicalFile
                        val cacheRoot = context.cacheDir.canonicalFile
                        val exportsRoot = File(cacheRoot, "exports").canonicalFile
                        val inCacheExports = target == exportsRoot || target.path.startsWith(exportsRoot.path + File.separator)
                        val inCache = target == cacheRoot || target.path.startsWith(cacheRoot.path + File.separator)
                        val inPrivateData = dataRoot != null && (target == dataRoot || target.path.startsWith(dataRoot.path + File.separator)) && !inCache
                        if (inPrivateData || inCacheExports) throw IllegalArgumentException(str(R.string.common_file_read_failed))
                    } else if (uri.scheme != "content") {
                        throw IllegalArgumentException(str(R.string.common_file_read_failed))
                    }
                    var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
                    runCatching {
                        context.contentResolver.query(uri, null, null, null, null)?.use {
                            if (it.moveToFirst()) {
                                val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (idx >= 0) name = it.getString(idx)
                            }
                        }
                    }
                    val declaredType = (if (uri.scheme == "file") null else context.contentResolver.getType(uri)) ?: mimeFor(name)
                    fun open() = (if (uri.scheme == "file") File(uri.path!!).inputStream() else context.contentResolver.openInputStream(uri))!!
                    // VIDEO-01: a video is copied as a stream into its own file (never read whole into memory) and kept as video.
                    val head = runCatching { open().use { input -> ByteArray(16).also { b -> var n = 0; while (n < 16) { val k = input.read(b, n, 16 - n); if (k < 0) break; n += k } } } }.getOrDefault(ByteArray(0))
                    // The bytes say it is a video, as they say what an image is; a name or a declared type alone does not.
                    val videoType = dev.flak.ai.network.VideoInput.sniff(head)
                    if (videoType != null) {
                        val ext = when (videoType) { "video/webm" -> "webm"; "video/quicktime" -> "mov"; "video/3gpp" -> "3gp"; else -> "mp4" }
                        val file = File(context.filesDir, "media/${uid()}.$ext").apply { parentFile!!.mkdirs() }
                        var copied = 0L
                        try {
                            open().use { input -> file.outputStream().use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val k = input.read(buf)
                                    if (k < 0) break
                                    copied += k
                                    if (copied > dev.flak.ai.network.VideoInput.MAX_BYTES) throw IllegalArgumentException(str(R.string.chat_vm_video_too_large, name, dev.flak.ai.network.VideoInput.MAX_BYTES / 1024 / 1024))
                                    out.write(buf, 0, k)
                                }
                            } }
                        } catch (e: Exception) {
                            file.delete()
                            throw e
                        }
                        library = LibraryItem(path = file.absolutePath, mime = videoType, kind = LibraryKind.VIDEO, source = LibrarySource.IMPORTED, displayName = name, size = copied, conversationId = conversation.id).also { dao.save(it) }
                        return@withContext Attachment(name, "$videoType|${file.absolutePath}", copied, videoType)
                    }
                    val bytes =
                        try {
                            val stream = if (uri.scheme == "file") uri.path?.let { File(it).inputStream() } else context.contentResolver.openInputStream(uri)
                            (stream ?: error(str(R.string.common_file_read_failed))).use { it.readBounded(MAX_ATTACHMENT_BYTES) }
                        } catch (e: IllegalArgumentException) {
                            throw IllegalArgumentException(str(R.string.chat_vm_file_too_large, name, MAX_ATTACHMENT_BYTES / 1024 / 1024))
                        }
                    val declared = declaredType
                    val sniffed = dev.flak.ai.network.ImageInput.sniff(bytes.copyOf(minOf(16, bytes.size)))
                    val audioSniff = if (sniffed == null) dev.flak.ai.domain.character.AudioInput.sniff(bytes.copyOf(minOf(64, bytes.size)), declared, name) else null
                    when {
                        sniffed != null -> {
                            val file = File(context.filesDir, "media/${uid()}.${dev.flak.ai.ui.components.extensionFor(sniffed).let { if (sniffed == "image/heic") "heic" else if (sniffed == "image/bmp") "bmp" else if (sniffed == "image/avif") "avif" else it }}").apply {
                                parentFile!!.mkdirs()
                                writeBytes(bytes)
                            }
                            // The file is real and durable the moment it's written here, independent of
                            // whether this draft is ever sent — so it belongs in the Library now, not
                            // only once (if ever) the message is persisted.
                            library = LibraryItem(path = file.absolutePath, mime = sniffed, kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED, displayName = name, size = bytes.size.toLong(), conversationId = conversation.id).also { dao.save(it) }
                            Attachment(name, "$sniffed|${file.absolutePath}", bytes.size.toLong(), sniffed)
                        }
                        declared.startsWith("image/") -> throw IllegalArgumentException(str(R.string.chat_vm_not_an_image, name))
                        audioSniff != null -> {
                            val ext = dev.flak.ai.domain.character.VoicePayload.extension(audioSniff)
                            val file = File(context.filesDir, "media/${uid()}.$ext").apply {
                                parentFile!!.mkdirs()
                                writeBytes(bytes)
                            }
                            library = LibraryItem(path = file.absolutePath, mime = audioSniff, kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, displayName = name, size = bytes.size.toLong(), conversationId = conversation.id).also { dao.save(it) }
                            Attachment(name, "$audioSniff|${file.absolutePath}", bytes.size.toLong(), audioSniff, file.absolutePath)
                        }
                        else -> {
                            val text = OfficeDocumentParser(context).parse(name, bytes)
                            val file = File(context.filesDir, "media/${uid()}.txt").apply {
                                parentFile!!.mkdirs()
                                writeText(text)
                            }
                            // The model only ever sees [text] (never raw document bytes as a prompt) — but
                            // the ORIGINAL file is also kept here, purely so it can appear and be reopened
                            // from the Library; nothing about the existing attach-to-chat contract changes.
                            val original = File(context.filesDir, "media/${uid()}.${name.substringAfterLast('.', "").filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.take(10).ifEmpty { "bin" }}").apply {
                                parentFile!!.mkdirs()
                                writeBytes(bytes)
                            }
                            dao.save(LibraryItem(path = original.absolutePath, mime = declared, kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, displayName = name, size = bytes.size.toLong(), conversationId = conversation.id))
                            Attachment(name, "text/plain|${file.absolutePath}", bytes.size.toLong(), declared, original.absolutePath)
                        }
                    }
                }
            // Added to the chat it was attached in (its Library item points there), even when the
            // user opened another chat while the file was read; the limit counts that chat's draft.
            var overLimit = false
            val added = editAttachments(conversation) { saved -> if (item.isImage && saved.count { it.isImage } >= MAX_IMAGES) { overLimit = true; null } else saved + item }
            if (added == null) {
                // Z6-09: the limit only when it was the limit; a chat deleted meanwhile says so.
                notices.post(if (overLimit) str(R.string.chat_vm_too_many_images, MAX_IMAGES, item.name) else str(R.string.chat_vm_chat_gone_for_attachment))
                withContext(Dispatchers.IO) { File(item.value.substringAfter('|')).delete() }
                library?.let { dao.delete(it) }
                return
            }
            if (item.isImage && mode.value == ComposerMode.CHAT && state.value.model?.info?.capabilities?.vision == false)
                notices.post(str(R.string.chat_vm_model_no_vision), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            state.value.model?.info?.capabilities?.takeIf { item.isVideo && mode.value == ComposerMode.CHAT && !it.videoInput }?.let { caps ->
                // VIDEO-02: a model that sees images gets the video's frames; one that sees neither cannot take it.
                if (caps.vision) notices.post(str(R.string.chat_vm_video_as_frames), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
                else notices.post(str(R.string.chat_vm_model_no_video), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            }
            if (item.isAudio && mode.value == ComposerMode.CHAT && state.value.model?.info?.capabilities?.audio == false)
                notices.post(str(R.string.chat_vm_model_no_audio), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
        } finally {
            attaching.value = attachesRunning.decrementAndGet() > 0
        }
    }

    /** Several picked files attach together; the indicator stays until the last one is done. */
    private val attachesRunning = java.util.concurrent.atomic.AtomicInteger()

    fun pasteText(text: String) = updateDraft(draft.value + text)

    fun stop() {
        session.current.value?.let { conversationId ->
            dev.flak.ai.domain.background.JobLog.event("CANCEL_CLICKED", detail = "conversation=$conversationId")
            // A shared chat's queue stops with the line being written (ROOM-02).
            rooms?.stop(conversationId)
            engine.cancel(conversationId)
        }
        pendingTurn.value?.let {
            pendingTurn.compareAndSet(it, it.copy(replyId = null, reply = null, pendingCharacterReply = false))
        }
    }

    /** Rooms whose members are talking now (the play/pause action). */
    val roomsTalking: StateFlow<Set<String>> = rooms?.talking ?: MutableStateFlow(emptySet())

    /** A shared chat talks on its own again, or pauses (ROOM-02): kept in the room's own settings. */
    fun setRoomTalking(on: Boolean) = launch {
        val c = session.current.value?.let { dao.conversation(it) }?.takeIf { it.kind == ConversationType.ROOM } ?: return@launch
        dao.editChatConfig(c.id) { cfg -> cfg.room?.let { cfg.copy(room = it.copy(autonomous = on)) } ?: cfg }
        if (on) rooms?.resume(c.id, chatSettings()) else rooms?.stop(c.id)
    }

    /** «Зупинити чат»: the members stop now, the line being written too; the room's setting stays (ROOM-12). */
    fun stopRoom() = launch {
        val c = session.current.value?.let { dao.conversation(it) }?.takeIf { it.kind == ConversationType.ROOM } ?: return@launch
        rooms?.stop(c.id)
    }

    /** «Продовжити розмову»: the members go on from the last line, as the room talks on its own (ROOM-12). */
    fun resumeRoom() = launch {
        val c = session.current.value?.let { dao.conversation(it) }?.takeIf { it.kind == ConversationType.ROOM } ?: return@launch
        rooms?.resume(c.id, chatSettings())
    }

    /** The characters a shared chat can have (ROOM-17). */
    val roomCandidates: StateFlow<List<dev.flak.ai.data.Character>> = characters.characters().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * Who is in a shared chat, changed in place (ROOM-17, the user, 2026-10-21: «неможливість додати нового персонажа до вже
     * існуючого спільного чату без втрати історії, контексту й налаштувань»): the same chat, its lines, summary and settings;
     * the room reads its members on its next line. The title follows the members while it was their names.
     */
    fun setRoomMembers(ids: List<String>) = launch {
        val c = session.current.value?.let { dao.conversation(it) }?.takeIf { it.kind == ConversationType.ROOM } ?: return@launch
        val setup = c.config.room ?: return@launch
        val members = ids.distinct().mapNotNull { characters.character(it) }
        // CVM-15 (audit 9.5.0): never a silent no — and only the members and the title are written, not the whole row read before.
        if (members.size !in dev.flak.ai.ui.room.ROOM_MIN_MEMBERS..dev.flak.ai.ui.room.ROOM_MAX_MEMBERS) {
            notices.post(str(R.string.room_members_count, dev.flak.ai.ui.room.ROOM_MIN_MEMBERS, dev.flak.ai.ui.room.ROOM_MAX_MEMBERS)); return@launch
        }
        val named = setup.members.mapNotNull { characters.character(it)?.name }.joinToString(", ")
        dao.editChatConfig(c.id) { cfg -> cfg.room?.let { cfg.copy(room = it.copy(members = members.map { m -> m.id })) } ?: cfg }
        if (c.title == named) dao.renameConversation(c.id, members.joinToString(", ") { it.name })
    }

    /** Whether the members of a shared chat learn from each other (ROOM-05): read by the room on its next line. */
    fun setRoomLearning(on: Boolean) = launch {
        val c = session.current.value?.let { dao.conversation(it) }?.takeIf { it.kind == ConversationType.ROOM } ?: return@launch
        dao.editChatConfig(c.id) { cfg -> cfg.room?.let { cfg.copy(room = it.copy(learning = on)) } ?: cfg }
    }

    /** When the user last tapped Send (T0 of the time-to-first-token trace). */
    private var tappedAt = 0L

    /** Global defaults with this chat's own settings on top (the chat wins). */
    /** The settings of [c] itself when the user has opened another chat since. */
    private suspend fun chatSettings(c: Conversation): ChatSettings =
        if (c.id == session.current.value) chatSettings()
        else ChatSettings.resolve(prefs.values.first(), c.config, canWeb = true, characterWeb = c.characterId?.let { characters.character(it)?.webSearch })

    private suspend fun chatSettings(): ChatSettings {
        val chat = session.current.value?.let { dao.conversation(it) }?.config ?: session.pending.value.config
        val requestedAt = tappedAt.takeIf { it > 0 && System.currentTimeMillis() - it < 60_000 } ?: System.currentTimeMillis()
        tappedAt = 0
        return ChatSettings.resolve(prefs.values.first(), chat, state.value.canWeb, characterWeb = owner.first().takeIf { it.type == ConversationType.CHARACTER }?.webSearchAllowed).copy(requestedAt = requestedAt)
    }

    private suspend fun textModel(chat: Conversation? = null): Pair<ProviderEntity, ModelEntity> {
        model(ModelSlot.TEXT, chat)?.let { return it }
        // A provider is there, only no model is chosen (a new main chat with no default model, Pixel 10 rc.30): Send said «add a
        // provider», opened nothing and left the text in the field, and the main chat seemed not to work. The picker opens.
        if (dao.providers().first().isNotEmpty()) {
            notices.post(str(R.string.chat_vm_choose_model_first), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            _effects.tryEmit(ChatEffect.PickModel)
            throw NoTextModelChosen(str(R.string.chat_vm_choose_model_first))
        }
        error(str(R.string.chat_vm_no_text_model))
    }

    /** Send stopped because no text model is chosen; the picker is open and the draft stays. Not an error to show. */
    private class NoTextModelChosen(message: String) : IllegalStateException(message)

    /** An agent named with «@» answers with its own model; without one, with this chat's model. */
    private suspend fun agentModel(agentId: String): Pair<ProviderEntity, ModelEntity>? {
        val agent = dao.agent(agentId)?.takeIf { it.model.isNotBlank() } ?: return null
        val scope = dev.flak.ai.domain.context.ConversationScope.AgentChat(Conversation.agent(agent), agent, agent.projectId?.let { dao.project(it) })
        return modelResolver.text(scope)?.let { it.provider to it.model }
    }

    /** Effective model via [dev.flak.ai.domain.context.ModelResolver]: conversation → owner → app default (MODEL-01: what the chat shows). */
    private suspend fun model(slot: ModelSlot, chat: Conversation? = null): Pair<ProviderEntity, ModelEntity>? {
        // A chat not created yet: the model picked in it ([chooseModel] keeps it pending until the first message creates the chat).
        // Read only the global default, Send reopened the picker after every pick when no default was set (Pixel 10 6.0.0-rc.1,
        // 07:20: «вибираю модель і пишу текст але при відправці відкриває знову список моделей»).
        val scope = scopeFor(chat ?: session.current.value?.let { dao.conversation(it) })
        // A scoped choice that is missing or unsupported fails at the call site: falling through sent a different model while
        // the UI showed the scoped one.
        val resolved =
            when (slot) {
                ModelSlot.TEXT -> modelResolver.text(scope)
                ModelSlot.IMAGE -> modelResolver.image(scope)
                ModelSlot.VIDEO -> modelResolver.video(scope)
                ModelSlot.RESEARCH -> modelResolver.research(scope)
                ModelSlot.PHOTO_BRIEF -> modelResolver.photoBrief((scope as? dev.flak.ai.domain.context.ConversationScope.CharacterChat)?.character)
                ModelSlot.PHOTO_CHECK -> modelResolver.photoCheck((scope as? dev.flak.ai.domain.context.ConversationScope.CharacterChat)?.character)
                ModelSlot.EMBEDDING -> null
            }
        return resolved?.let { it.provider to it.model }
    }

    /**
     * A model picked inside a chat belongs to that chat only (other chats and the global default in
     * Settings → Моделі stay as they are). In a chat that is not created yet it is kept until the
     * first message creates it.
     */
    fun chooseModel(entry: CatalogEntry) = launch {
        val c = session.current.value?.let { dao.conversation(it) }
        dao.touchModel(entry.entity.providerId, entry.entity.id, System.currentTimeMillis())
        if (c != null) dao.modelOverride(c.id, entry.ref) else session.updatePending { it.copy(model = entry.ref) }
        // A chat's pick never becomes the global default (the user, 2026-10-18: «діпсік стоїть по замовчуванню прибери це» —
        // cleared in Settings, it came back with the next chat's pick, rc.30's «the first choice becomes the default»). The
        // default is set only in Settings → Моделі; without one, Send opens the picker (UI-13).
    }

    /** What one reply cost: its own requests, every helper request made for it and the agent runs it delegated. */
    suspend fun turnUsage(message: Message): List<dev.flak.ai.data.Usage> =
        dao.usageOfTurnTree(message.conversationId, dev.flak.ai.domain.UsageMath.turnMarker(message.id), dev.flak.ai.domain.UsageMath.rootMarker(message.id))

    /** Live stream of [turnUsage] so async post-turn memory/summary rows appear in the inspector sheet. */
    fun turnUsageFlow(message: Message): Flow<List<dev.flak.ai.data.Usage>> =
        dao.usageOfTurnTreeFlow(message.conversationId, dev.flak.ai.domain.UsageMath.turnMarker(message.id), dev.flak.ai.domain.UsageMath.rootMarker(message.id))

    val usagePriceLookup: StateFlow<UsageReport.PriceLookup> =
        combine(dao.providers(), dao.models()) { providers, catalogModels ->
            val names = providers.associate { it.id to it.name }
            val byPair = catalogModels.mapNotNull { m ->
                names[m.providerId]?.let { pName -> UsageReport.Price.of(m.raw)?.let { (pName to m.id) to it } }
            }.toMap()
            UsageReport.PriceLookup(byPair)
        }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UsageReport.PriceLookup(emptyMap()))

    /**
     * Image model for this chat only. [enterImageMode] is true only when the user picked the
     * generator to make an image now (Tools → «Створити зображення», the start screen): then the
     * composer enters Image Mode. Choosing the chat's generator anywhere else (chat settings, a
     * failed photo's «Змінити генератор», a character's own photo) is configuration: the composer
     * keeps its mode, so a character's photo pipeline never turns the chat into manual Image Mode.
     */
    fun chooseImageModel(entry: CatalogEntry, enterImageMode: Boolean = false): Job {
        // Taken now: the picker dismisses (and clears the pending retry) right after this call.
        val retry = generatorRetry.also { generatorRetry = null }
        return launch { chooseImageModel(entry, retry, enterImageMode) }
    }

    private suspend fun chooseImageModel(entry: CatalogEntry, retry: Message?, enterImageMode: Boolean) {
        val provider = dao.provider(entry.entity.providerId) ?: return notices.post(str(R.string.chat_vm_model_unavailable))
        val availability = dev.flak.ai.domain.context.ModelResolver.imageCapability(entry.info, ImageRoutingMode.SEPARATE_GENERATOR)
        if (availability != dev.flak.ai.domain.context.ModelResolver.ImageAvailability.AVAILABLE) {
            return notices.post(str(R.string.chat_vm_model_unavailable))
        }
        dao.touchModel(entry.entity.providerId, entry.entity.id, System.currentTimeMillis())
        updateConfig { it.copy(imageModel = entry.ref, imageRoutingMode = ImageRoutingMode.SEPARATE_GENERATOR.name) }.join()
        if (retry != null) {
            // The explicitly chosen generator repeats the failed request in place; the composer
            // stays in its current mode. Post error reliably without clobbering notices via collectLatest.
            var failed = false
            val job = engine.retryImageAsync(retry.id, retry.conversationId, provider to entry.entity, onNotice = { notices.post(it) }) { err ->
                failed = true
                notices.post(err)
            }
            if (job == null) notices.post(str(R.string.chat_vm_previous_stopped))
            else {
                job.invokeOnCompletion { if (!failed && it == null) notices.imageModel(entry.displayName) }
            }
            return
        }
        if (enterImageMode) {
            mode.value = ComposerMode.IMAGE
            clearPendingOfferOnModeExit()
        }
        notices.imageModel(entry.displayName)
    }

    /** Clear the per-chat image generator. Composer falls back to CHAT mode. */
    fun clearImageModel() = launch {
        updateConfig { it.copy(imageModel = null, imageRoutingMode = ImageRoutingMode.NONE.name) }.join()
        mode.value = ComposerMode.CHAT
    }

    /** Video model for this chat only. Toggling the video tool from the tools sheet stores
     * the user's pick and routes the next request through it. */
    fun chooseVideoModel(entry: CatalogEntry) = launch {
        dao.touchModel(entry.entity.providerId, entry.entity.id, System.currentTimeMillis())
        updateConfig { it.copy(videoModel = entry.ref) }.join()
        mode.value = ComposerMode.VIDEO
        clearPendingOfferOnModeExit()
    }

    /**
     * The character's own photo-brief model, the one [dev.flak.ai.domain.context.ModelResolver.photoBrief] reads first: "" when she
     * has none (the user's default writes her brief), null outside a character chat.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val characterBriefModel: StateFlow<String?> =
        conversation.flatMapLatest { c -> c?.characterId?.let { id -> characters.characters().map { list -> list.firstOrNull { it.id == id }?.photoBriefModel.orEmpty() } } ?: flowOf(null) }
            .distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /**
     * A failed photo's «Модель опису фото» in a character chat whose character has her own brief model: the pick is hers, the slot
     * that is read first (the review of 2026-11-15: written to the default, it changed nothing for her and every other chat's).
     */
    fun chooseCharacterBriefModel(entry: CatalogEntry) = launch {
        dao.touchModel(entry.entity.providerId, entry.entity.id, System.currentTimeMillis())
        val id = conversation.first()?.characterId ?: return@launch
        characters.character(id)?.let { characters.save(it.withPhotoBriefModel(entry.ref)) }
    }

    /** Research model for this chat only. */
    fun chooseResearchModel(entry: CatalogEntry) = launch {
        dao.touchModel(entry.entity.providerId, entry.entity.id, System.currentTimeMillis())
        updateConfig { it.copy(researchModel = entry.ref) }.join()
        mode.value = ComposerMode.RESEARCH
        clearPendingOfferOnModeExit()
    }

    fun chooseImageRoutingMode(value: ImageRoutingMode?) = updateConfig { it.copy(imageRoutingMode = value?.name) }

    fun chooseRequestPreset(value: dev.flak.ai.domain.visual.ImagePresetState) {
        val id = session.current.value
        if (id == null) {
            session.updatePending { it.copy(config = it.config.copy(selectedImagePreset = value.encode())) }
            return
        }
        presetSelectionPending.update { it + (id to value) }
        launch {
            presetSelectionMutex.withLock {
                val latest = presetSelectionPending.value[id] ?: return@withLock
                try {
                    dao.editChatConfig(id) { it.copy(selectedImagePreset = latest.encode()) }
                } finally {
                    // The optimistic UI may only outlive this write when a newer tap superseded it.
                    presetSelectionPending.update { entries -> if (entries[id] == latest) entries - id else entries }
                }
            }
        }
    }

    private suspend fun selectedPresetFor(c: Conversation): dev.flak.ai.domain.visual.ImagePresetState =
        presetSelectionPending.value[c.id] ?: dev.flak.ai.domain.visual.ImagePresetState.selected(
            c.config.selectedImagePreset, c.config.imagePreset,
            prefs.values.first()[dev.flak.ai.domain.visual.ImagePresetState.KEY],
        )

    /** Saves the original bytes via MediaStore; success is reported only after the item is finalized. */
    fun saveImage(value: String): Unit {
        launch {
            val file = File(value.substringAfter('|'))
            runCatching { dev.flak.ai.ui.components.saveImageToGallery(context, file, value.substringBefore('|')) }
                .onFailure { e -> if (e is CancellationException) throw e else if (e !is dev.flak.ai.domain.privacy.ExportDeclined) notices.post(str(R.string.chat_vm_image_save_failed, e.message ?: e.javaClass.simpleName), str(R.string.chat_retry)) { saveImage(value) } }
        }
    }

    /**
     * Retries the failed image in place: the same card becomes the loading state and then the result
     * or the updated failure. A retry refused before any request (for example a possibly accepted
     * request that must not be re-sent blindly) leaves the card unchanged, so its reason is posted.
     * Runs as the conversation's job, so Stop cancels it and a double tap is ignored.
     */
    fun retryPhoto(message: Message) {
        engine.retryImageAsync(message.id, message.conversationId, onNotice = { notices.post(it) }) { error ->
            // A refusal writes nothing; an attempt that ran rewrote the failure the card shows.
            launch { if (dao.message(message.id)?.meta == message.meta) notices.post(error) }
        }
    }

    /** The failed image whose "Змінити генератор" opened the picker; the next pick retries it. */
    private var generatorRetry: Message? = null

    fun beginGeneratorChange(message: Message) { generatorRetry = message }

    fun cancelGeneratorChange() { generatorRetry = null }

    /** Starts one new image turn from the selected successful result, including older images. */
    fun regeneratePhoto(message: Message) = launch { sendMutex.withLock {
        val conversation = dao.conversation(message.conversationId) ?: return@withLock
        if (session.current.value != conversation.id) return@withLock
        val image = JSONArray(message.images).strings().firstOrNull() ?: return@withLock
        visual.selectReferent(conversation.id, image)
        sendImage(str(R.string.chat_vm_regenerate_prompt), emptyList())
    } }

    /** Retries a cropped image with a wider camera framing keeping face, references, outfit, pose and scene. */
    fun retryWiderFraming(message: Message) = launch { sendMutex.withLock {
        val conversation = dao.conversation(message.conversationId) ?: return@withLock
        if (session.current.value != conversation.id) return@withLock
        val image = JSONArray(message.images).strings().firstOrNull() ?: return@withLock
        val visualMeta = runCatching { JSONObject(message.meta.ifBlank { "{}" }).optJSONObject("visual") }.getOrNull()
        val outOfFrame = visualMeta?.optJSONArray("outOfFrame")?.let { arr ->
            List(arr.length()) { arr.optString(it).trim() }.filter { it.isNotBlank() }
        }.orEmpty()
        visual.selectReferent(conversation.id, image)
        sendImage(widerFramingUserPrompt(visualMeta, outOfFrame), emptyList())
    } }

    internal fun widerFramingUserPrompt(visualMeta: JSONObject?, outOfFrame: List<String>): String {
        val base = if (outOfFrame.isNotEmpty()) str(R.string.chat_vm_wider_framing_prompt_parts, outOfFrame.joinToString(", "))
        else str(R.string.chat_vm_wider_framing_prompt)
        val raw = visualMeta?.optString("rawRequest")?.trim().orEmpty()
        return if (raw.isNotBlank()) "$base ($raw)" else base
    }

    /**
     * "Використати <модель>" on a "model cannot take the character's reference" card: that model
     * becomes this chat's image model (explicitly, by this tap) and the same request is retried.
     */
    fun useSuggestedImageModel(ref: String, message: Message) = launch {
        val entry = models.catalog.first().find { it.ref == ref } ?: return@launch notices.post(str(R.string.chat_vm_model_unavailable))
        val provider = dao.provider(entry.entity.providerId) ?: return@launch notices.post(str(R.string.chat_vm_model_unavailable))
        val availability = dev.flak.ai.domain.context.ModelResolver.imageCapability(entry.info, ImageRoutingMode.SEPARATE_GENERATOR)
        if (availability != dev.flak.ai.domain.context.ModelResolver.ImageAvailability.AVAILABLE) {
            return@launch notices.post(str(R.string.chat_vm_model_unavailable))
        }
        dao.touchModel(entry.entity.providerId, entry.entity.id, System.currentTimeMillis())
        updateConfig { it.copy(imageModel = entry.ref, imageRoutingMode = ImageRoutingMode.SEPARATE_GENERATOR.name) }.join()
        notices.imageModel(entry.displayName)
        engine.retryImageAsync(message.id, message.conversationId, provider to entry.entity, onNotice = { notices.post(it) }) { error ->
            launch { if (dao.message(message.id)?.meta == message.meta) notices.post(error) }
        }
    }

    /** "Use as reference": follow-ups in this chat ("зроби ще таке", "зміни фон") now refer to this image. */
    fun useAsReference(value: String) = launch {
        val c = session.current.value ?: return@launch
        visual.selectReferent(c, value)
        notices.post(str(R.string.chat_vm_reference_selected))
    }

    fun clearModelOverride() = launch { session.current.value?.let { dao.modelOverride(it, "") } }

    /** Explicit "remember this" from the message menu (works in MANUAL and AUTOMATIC modes). */
    fun remember(message: Message) = launch {
        val c = dao.conversation(message.conversationId) ?: return@launch
        val (type, owner) =
            when (c.kind) {
                ConversationType.CHARACTER -> "CHARACTER" to c.ownerId
                ConversationType.AGENT -> "AGENT" to c.ownerId
                // The memory every main chat reads when «Пам'ять між чатами» is on (MemoryContextProvider).
                ConversationType.MAIN -> if (dev.flak.ai.data.OrdinaryMemorySetting.enabled(prefs)) "ORDINARY" to dev.flak.ai.domain.context.MemoryContextProvider.ORDINARY_OWNER else null to null
                else -> null to null
            }
        if (type == null || owner == null) {
            notices.post(str(R.string.chat_vm_memory_only_owners))
            return@launch
        }
        if (c.incognito) {
            notices.post(str(R.string.chat_vm_memory_incognito))
            return@launch
        }
        memory.save(MemoryRecord(ownerType = type, ownerId = owner, type = "USER_DEFINED", certainty = "USER_DEFINED", content = message.text.take(1000), importance = 4, sourceConversationId = c.id, sourceMessageId = message.id))
        notices.post(str(R.string.chat_vm_memory_saved))
    }

    /** Message feedback (👍/👎): real, persisted per-message UI state — tapping the same value again clears it. */
    fun feedback(message: Message, value: String) = launch {
        dao.setFeedback(message.id, if (message.feedback == value) "" else value)
    }

    /**
     * The user's call on a reply in a character chat: [model] — the model stepped out of the role, so the
     * reply reads as a FlaK note from now on and what it changed in the character is taken back (as a Retry
     * does); otherwise — the character's own words. Either way a summary that read it is rebuilt.
     */
    fun markRole(message: Message, model: Boolean) = launch {
        val fresh = dao.message(message.id) ?: return@launch
        val meta = runCatching { JSONObject(fresh.meta.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            .put(dev.flak.ai.domain.ROLE_MARK, if (model) dev.flak.ai.domain.ROLE_MARK_MODEL else dev.flak.ai.domain.ROLE_MARK_CHARACTER)
            .put(dev.flak.ai.domain.OUT_OF_ROLE_AT, System.currentTimeMillis())
        dao.messageMeta(fresh.id, meta.toString())
        if (model) dao.conversation(fresh.conversationId)?.characterId?.let { continuity.forgetReplies(it, listOf(fresh)) }
    }

    /**
     * The user's call on a reply FlaK held to be the model's own addition: it is the character's development. The
     * mark goes, and a summary that told it as an addition is rebuilt (the same moment key as a role mark).
     */
    fun keepAsDevelopment(message: Message) = launch {
        val fresh = dao.message(message.id) ?: return@launch
        val meta = runCatching { JSONObject(fresh.meta.ifBlank { "{}" }) }.getOrDefault(JSONObject())
        meta.remove(dev.flak.ai.domain.MODEL_OWN_META)
        dao.messageMeta(fresh.id, meta.put(dev.flak.ai.domain.OUT_OF_ROLE_AT, System.currentTimeMillis()).toString())
    }

    private var tts: android.speech.tts.TextToSpeech? = null
    private val _readingMessageId = MutableStateFlow<String?>(null)

    /** The assistant message currently being read aloud, if any — drives the Stop-vs-Play icon. */
    val readingMessageId = _readingMessageId.asStateFlow()

    /**
     * Read Aloud (section 47): plain Android TTS, no custom speech backend. Only one message plays
     * at a time — tapping the message already reading stops it; tapping another switches to it
     * without ever overlapping two utterances. Cleaned up in [onCleared].
     */
    fun readAloud(message: Message, text: String) {
        if (_readingMessageId.value == message.id) {
            stopReadingAloud()
            return
        }
        val id = message.id
        _readingMessageId.value = id
        stopPlayer()
        // «Аудіо» of this chat: the provider's speech model; without one, the system voice below.
        val config = session.current.value?.let { cid -> state.value.conversation?.takeIf { it.id == cid }?.config } ?: session.pending.value.config
        speaking = launch {
                // One source: the chat's «Аудіо», else the character's profile voice, else the system voice.
                val voiceConfig = characterVoice.first()
                val choice = when (val r = speech.resolve(config, voiceConfig)) {
                    is ChatSpeech.Resolved.Ready -> r.choice
                    is ChatSpeech.Resolved.Unavailable -> {
                        // Said, never replaced by another provider voice.
                        notices.post(str(R.string.chat_vm_speech_model_missing))
                        systemSpeak(id, text)
                        return@launch
                    }
                    ChatSpeech.Resolved.System -> { systemSpeak(id, text); return@launch }
                }
                val asset = runCatching {
                    withContext(CallCost(message.conversationId, message.id, CallCost.TTS)) {
                        speech.synthesize(choice, text)
                    }
                }.getOrElse { failure ->
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    notices.post(str(R.string.chat_vm_speech_failed, choice.entry.displayName, failure.message.orEmpty().take(160)))
                    if (_readingMessageId.value == id) _readingMessageId.value = null
                    return@launch
                }
                if (_readingMessageId.value != id) { java.io.File(asset.path).delete(); return@launch }
                play(id, asset.path)
        }
    }

    private var speaking: kotlinx.coroutines.Job? = null
    private val clip = ClipPlayer()

    init {
        // CVM-06 (audit 9.5.0): another chat opened — the reply read aloud in the last one stops with it (here, after the fields it uses).
        viewModelScope.launch { session.current.drop(1).distinctUntilChanged().collect { if (_readingMessageId.value != null) stopReadingAloud() } }
    }

    private fun play(messageId: String, path: String) {
        val started = clip.play(path) { if (_readingMessageId.value == messageId) _readingMessageId.value = null }
        if (!started && _readingMessageId.value == messageId) _readingMessageId.value = null
    }

    private fun stopPlayer() {
        speaking?.cancel()
        speaking = null
        clip.stop()
    }

    private fun systemSpeak(id: String, text: String) {
        val engine = tts
        if (engine == null) {
            tts =
                android.speech.tts.TextToSpeech(context) { status ->
                    if (status == android.speech.tts.TextToSpeech.SUCCESS) { if (_readingMessageId.value == id) speak(id, text) }
                    else {
                        // CVM-05: a failed start is not kept: every later «Озвучити» returned an error with no callback, the Stop icon hung.
                        tts?.shutdown(); tts = null
                        _readingMessageId.value = null
                        notices.post(str(R.string.chat_vm_system_voice_unavailable))
                    }
                }
        } else speak(id, text)
    }

    private fun speak(messageId: String, text: String) {
        val engine = tts ?: return
        engine.stop()
        // UIR-05: the phone's voice takes the sound like any player; a voice message playing stops.
        MediaFocus.claim(ttsFocus) { tts?.stop(); if (_readingMessageId.value == messageId) _readingMessageId.value = null }
        // CVM-05 (audit 9.5.0): the system voice takes at most getMaxSpeechInputLength() (4000) characters at once; a longer reply
        // was refused whole, silently. It goes sentence by sentence, and only the last part ends the reading.
        val parts = speechChunks(text, runCatching { android.speech.tts.TextToSpeech.getMaxSpeechInputLength() }.getOrDefault(4000) - 100)
        val last = "$messageId#${parts.lastIndex}"
        engine.setOnUtteranceProgressListener(
            object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { if (utteranceId == last && _readingMessageId.value == messageId) _readingMessageId.value = null }
                @Deprecated("required override") override fun onError(utteranceId: String?) { if (_readingMessageId.value == messageId) _readingMessageId.value = null }
            }
        )
        parts.forEachIndexed { i, part ->
            val queued = engine.speak(part, if (i == 0) android.speech.tts.TextToSpeech.QUEUE_FLUSH else android.speech.tts.TextToSpeech.QUEUE_ADD, null, "$messageId#$i")
            if (queued != android.speech.tts.TextToSpeech.SUCCESS) {
                if (_readingMessageId.value == messageId) _readingMessageId.value = null
                notices.post(str(R.string.chat_vm_system_voice_unavailable))
                return
            }
        }
    }

    private val ttsFocus = Any()

    fun stopReadingAloud() {
        stopPlayer()
        tts?.stop()
        MediaFocus.release(ttsFocus)
        _readingMessageId.value = null
    }

    override fun onCleared() {
        // A recording outlived the chat: the microphone stayed on and nobody released it (CVM-07). Closing waits for its thread.
        recorder?.let { r ->
            recorder = null
            recordingTicker?.cancel()
            Thread({ r.cancel() }, "flak-voice-cancel").start()
        }
        stopPlayer()
        tts?.shutdown()
        tts = null
    }

    /** The result a notification points to; the chat scrolls there once. */
    val focus = session.focus

    fun focused(messageId: String) = session.consumeFocus(messageId)

    /**
     * Notification permission is asked in context, once: when the user first starts a generation
     * (which may finish while FlaK is in the background), never at first launch. Declining changes
     * nothing about generation itself; only the completion notification stays invisible.
     */
    private suspend fun offerNotifications() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        if (prefs.values.first()["notificationsAsked"] == "true") return
        prefs.set("notificationsAsked", "true")
        notices.post(str(R.string.chat_vm_notifications_offer), str(R.string.chat_vm_allow)) { _effects.tryEmit(ChatEffect.RequestNotifications) }
    }

    fun notificationPermission(granted: Boolean) {
        if (!granted) notices.post(str(R.string.chat_vm_notifications_denied))
    }

    private val sendMutex = Mutex()

    /**
     * The chat the user acted in, fixed when they acted. The open chat was read again after each wait, and a voice message or a line
     * went to whichever chat was open by then (CVM-02, CVM-03).
     */
    private class Origin(val target: Session.Target, val epoch: Long, val pending: Session.PendingChat)

    private fun origin() = Origin(session.target(), session.selectionEpoch(), session.pending.value)

    private fun stillOpen(from: Origin) = session.selectionEpoch() == from.epoch

    /** The chat of [from] as it is stored; null while a new chat has no row yet. */
    private suspend fun storedChat(from: Origin): Conversation? = when (val t = from.target) {
        is Session.Target.Current -> dao.conversation(t.id)
        is Session.Target.Pending -> t.chat.await()
        else -> if (stillOpen(from)) session.current.value?.let { dao.conversation(it) } else null
    }

    /** The chat of [from], made now when it was a new one; null when it is gone: deleted, or a temporary chat that was left. */
    private suspend fun chatFor(from: Origin): Conversation? = storedChat(from) ?: when {
        // Also when the open chat has no row any more (deleted elsewhere): the message starts a new one.
        stillOpen(from) -> ensureConversation()
        from.target is Session.Target.None && !from.pending.incognito -> pendingConversation(from.pending).also { dao.save(it) }
        else -> null
    }

    fun send() = origin().let { from -> launch { sendMutex.withLock {
        // Another chat was opened while this tap waited its turn: its draft is not what was sent.
        if (!stillOpen(from)) return@withLock
        tappedAt = System.currentTimeMillis()
        val text = draft.value
        val files = attachments.value
        if (text.isBlank() && files.isEmpty()) return@withLock
        // An ordinary chat message is shown and the composer emptied in the frame of the tap; the slower
        // preparation below runs after. Commands, media modes and a cancel of a pending image keep their
        // own paths (they write different rows).
        // In a character chat a video asked for in words is an ordinary turn: the character's turn decides it (docs/CHARACTER_ENGINE.md § 4.4).
        // Read from the state already on screen: nothing may stand between the tap and the shown message (SendEchoTest).
        val snap = state.value
        val characterChat = (snap.conversation?.kind ?: snap.ownerType) == ConversationType.CHARACTER
        val stateLoadedForChat = snap.conversation != null || snap.ownerType != ConversationType.MAIN || snap.model != null
        val canBeCharacter = characterChat || !stateLoadedForChat
        val sent = if (mode.value == ComposerMode.CHAT && !(files.isEmpty() && isClearCommand(text)) &&
            (characterChat || !CharacterIntentDecisionPolicy.requestsVideoGeneration(text)) && !MultimodalIntentRouter.cancelsImageAction(text, hasPendingAction = true))
            Message(conversationId = session.current.value.orEmpty(), role = "user", text = text,
                images = JSONArray(files.filter { it.isImage }.map { it.value }).toString()).also { m ->
                clearComposer()
                // A character answers every line: her «Пише…» comes with the message (UI-23), with the model it will be written by.
                // Not for «@агент» (another participant answers) — the engine says who.
                // If `state` hasn't finished cold-starting yet, pre-allocate `replyId` so `state` attaches «Пише…» atomically
                // as soon as `owner`/`model` arrive instead of letting the user row jump when the reply arrives later.
                val wantsReply = canBeCharacter && !text.contains('@')
                val replyId = if (wantsReply) uid() else null
                val reply = if (characterChat && replyId != null) snap.model?.let { model ->
                    Message(id = replyId, conversationId = m.conversationId, role = "assistant",
                        status = GenerationState.Preparing.name, model = model.entity.id, provider = model.providerName, created = m.created + 1)
                } else null
                pendingTurn.value = PendingTurn(
                    chat = session.current.value,
                    message = m,
                    replyId = replyId,
                    reply = reply,
                    pendingCharacterReply = wantsReply,
                )
            }
        else null
        var saved = false
        try {
            saved = sendNow(text, files, sent, from)
        } finally {
            // Not sent (no model chosen, a model without vision, an error): the text comes back to the
            // composer unless something was typed meanwhile, and the shown message goes.
            if (sent != null && !saved) {
                pendingTurn.value?.takeIf { it.message.id == sent.id }?.let { pendingTurn.compareAndSet(it, null) }
                val home = storedChat(from)
                if (!stillOpen(from)) {
                    // The user is in another chat by now: the text waits where it was written.
                    if (home != null && home.draft.let { it.isBlank() || it == text }) {
                        dao.draft(home.id, text)
                        if (files.isNotEmpty()) dao.draftAttachments(home.id, encodeAttachments(files))
                    }
                } else if (draft.value.isEmpty() && attachments.value.isEmpty()) {
                    draftEditRevision++
                    draft.value = text
                    draftGeneration.update { it + 1 }
                    attachmentEditRevision++
                    attachments.value = files
                    // Kept like typed text, so closing FlaK does not lose it.
                    home?.let { dao.draft(it.id, text) }
                }
            }
        }
    } } }

    /** VOICE-01: how long the voice message being recorded has run, or null when none is. */
    val recordingMs = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)
    private var recorder: dev.flak.ai.domain.voice.VoiceRecorder? = null
    private var recordedIn: Origin? = null
    private var recordingTicker: kotlinx.coroutines.Job? = null

    /** Starts a voice message (RECORD_AUDIO is the screen's to ask for first). */
    fun startVoice() {
        if (recorder != null) return
        // CVM-06: a reply read aloud stops when the user starts to speak; the microphone heard it.
        stopReadingAloud()
        // Asked before anything is said: after the recording it cost the user the recording (CVM-08).
        if (state.value.conversation?.let { it.config.chooseModel == true && it.modelOverride.isBlank() } == true) {
            notices.post(str(R.string.chat_vm_choose_model_first), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            _effects.tryEmit(ChatEffect.PickModel)
            return
        }
        val r = dev.flak.ai.domain.voice.VoiceRecorder(context)
        if (!r.start()) { notices.post(str(R.string.chat_vm_voice_mic_unavailable)); return }
        recorder = r
        recordedIn = origin()
        val started = android.os.SystemClock.elapsedRealtime()
        recordingMs.value = 0
        recordingTicker = viewModelScope.launch {
            while (recorder === r) {
                recordingMs.value = android.os.SystemClock.elapsedRealtime() - started
                // It could not be written: nothing is sent, and the user is told (CVM-07).
                if (!r.recording && r.failed) { cancelVoice(); notices.post(str(R.string.chat_voice_save_failed)); break }
                // It stopped itself at five minutes: what was said goes.
                if (!r.recording) { finishVoice(); break }
                kotlinx.coroutines.delay(200)
            }
        }
    }

    /** The voice message is thrown away; nothing is kept or sent. */
    fun cancelVoice() {
        val r = recorder ?: return
        recorder = null
        recordingTicker?.cancel()
        recordingMs.value = null
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { r.cancel() }
    }

    /** The recording ends and goes as a voice message. */
    fun finishVoice() = launch {
        val r = recorder ?: return@launch
        val from = recordedIn ?: origin()
        recorder = null
        recordingTicker?.cancel()
        recordingMs.value = null
        val recording = withContext(kotlinx.coroutines.Dispatchers.IO) { r.stop() }
        if (recording == null) { notices.post(str(R.string.chat_vm_voice_too_short)); return@launch }
        sendVoice(recording, from).join()
    }

    /**
     * VOICE-01: a voice message is the user's turn with its recording (played in the chat, kept in backups) and its words as the
     * speech recognizer heard them. A model that hears audio gets the recording; any other gets the words (Context). With no words
     * and no model to hear it, nothing is sent and the user is told which model it is.
     */
    fun sendVoice(recording: dev.flak.ai.domain.voice.VoiceRecording) = sendVoice(recording, origin())

    private fun sendVoice(recording: dev.flak.ai.domain.voice.VoiceRecording, from: Origin) = launch {
        var saved = false
        try {
            val chat = storedChat(from)
            if (chat?.config?.chooseModel == true && chat.modelOverride.isBlank()) {
                notices.post(str(R.string.chat_vm_choose_model_first), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
                _effects.tryEmit(ChatEffect.PickModel)
                return@launch
            }
            val target = textModel(chat)
            val hears = models.info(target.second).capabilities.audio
            val words = dev.flak.ai.domain.voice.VoiceTranscription.transcribe(context, recording)
            if (!hears && words == null) {
                notices.post(str(R.string.chat_vm_voice_not_understood_named, target.second.name), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
                return@launch
            }
            // Only the sending waits its turn: while the words were being recognized, no other message could go.
            saved = sendMutex.withLock { sendChat(words.orEmpty(), emptyList(), voice = recording, from = from) }
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
                recording.pcm.delete()
                if (!saved) recording.wav.delete()
            }
        }
    }

    /** True when [sent] (the message already shown) was saved. */
    private suspend fun sendNow(text: String, files: List<Attachment>, sent: Message?, from: Origin): Boolean {
        // No model chosen in a chat that needs one: nothing is sent and nothing is saved; the draft stays.
        // The chat a message goes to, as ensureConversation finds it (a character's chat still opening
        // included): read before that, the global model stood in for the one the user had not chosen.
        val target = storedChat(from)
        if (target?.config?.chooseModel == true && target.modelOverride.isBlank()) {
            notices.post(str(R.string.chat_vm_choose_model_first), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            _effects.tryEmit(ChatEffect.PickModel)
            return false
        }
        val activeConversation = session.current.value?.takeIf { it in engine.active.value }
        if (activeConversation != null && files.isEmpty() && MultimodalIntentRouter.cancelsImageAction(text, hasPendingAction = true)) {
            engine.cancelAndJoin(activeConversation)
            val conversation = dao.conversation(activeConversation) ?: return false
            dao.save(Message(conversationId = activeConversation, role = "user", text = text))
            visual.dismissPendingImage(activeConversation)
            consumeDraft(conversation, text)
            return false
        }
        if (mode.value != ComposerMode.RESEARCH) offerNotifications()
        val videoAsked = mode.value == ComposerMode.CHAT && files.isEmpty() && CharacterIntentDecisionPolicy.requestsVideoGeneration(text)
        val characterChat = owner.first().type == ConversationType.CHARACTER
        // In a Character chat the words never start a video by themselves: the turn goes to the character, whose semantic
        // decision says whether it asks for one («покажи відео, яке ти бачила» does not; docs/CHARACTER_ENGINE.md § 4.4).
        // Only a missing or unusable video model is FlaK's notice here, as before; video turned off is answered in role.
        if (videoAsked && characterChat && !characterVideoOff() && MediaModule.VIDEO.enabled(prefs.values.first()) && !videoModelUsable()) return false
        val requestedMode = if (videoAsked && !characterChat) ComposerMode.VIDEO else mode.value
        // CVM-04 (audit 9.5.0): a mode that cannot take what is attached says so and keeps the draft; the files went silently, and a
        // paid research ran without the document it was asked about.
        val unsent = when (requestedMode) {
            ComposerMode.AUDIO, ComposerMode.RESEARCH -> files.isNotEmpty()
            ComposerMode.IMAGE -> files.any { !it.isImage }
            else -> false
        }
        if (unsent) { notices.post(str(R.string.chat_mode_attachments_not_sent)); return false }
        when (requestedMode) {
            ComposerMode.CHAT -> return sendChat(text, files, sent, from = from)
            ComposerMode.IMAGE -> sendImage(text, files)
            ComposerMode.VIDEO -> sendVideo(text, files)
            ComposerMode.AUDIO -> sendAudio(text)
            ComposerMode.RESEARCH -> sendResearch(text)
        }
        return false
    }

    /**
     * «Створити аудіо»: the user's text becomes an audio clip in the chat's voice (its «Аудіо», else
     * the character's profile voice). Separate from «Озвучити» (reads a reply aloud, not saved) and
     * from a character's voice message (the character's reply, spoken). One speech request, no
     * language model; the clip is saved in the chat like a voice message.
     */
    private suspend fun sendAudio(text: String) {
        if (text.isBlank()) return
        if (!MediaModule.AUDIO.enabled(prefs.values.first())) { notices.post(str(R.string.chat_vm_audio_module_off)); return }
        // VOICE-03: «Голосові для цього персонажа» off in her chat is said, as video off is (sendVideo).
        if (characterVoiceOff()) { notices.post(str(R.string.char_voice_disabled_for_character)); return }
        val config = state.value.conversation?.config ?: session.pending.value.config
        val choice = when (val r = speech.resolve(config, characterVoice.first())) {
            is ChatSpeech.Resolved.Ready -> r.choice
            else -> {
                notices.post(str(R.string.chat_vm_audio_needs_voice), str(R.string.chat_vm_audio_choose_voice)) { _effects.tryEmit(ChatEffect.PickSpeech) }
                return
            }
        }
        val c = ensureConversation()
        val provider = dao.provider(choice.entry.entity.providerId) ?: return
        val meta = JSONObject().put("mode", "audio").put("voice", choice.voice.id).toString()
        dao.save(Message(conversationId = c.id, role = "user", text = text, meta = meta))
        consumeDraft(c, text)
        mode.value = ComposerMode.CHAT
        val answer = Message(conversationId = c.id, role = "assistant", text = text.take(ChatSpeech.MAX_CHARS),
            model = choice.entry.entity.id, provider = provider.name, meta = meta)
        val job = GenerationJob(conversationId = c.id, messageId = answer.id, kind = GenerationJob.KIND_VOICE,
            semanticRequestKind = "AUDIO", providerId = provider.id, provider = provider.name, model = choice.entry.entity.id,
            state = JobState.GENERATING.name, status = str(R.string.chat_voice_generating))
        dao.save(answer)
        jobDao.save(job)
        viewModelScope.launch {
            // The chat or the reply may be deleted while the voice is made: an upsert then brought a deleted reply back, and a write
            // to a deleted chat broke its foreign key and crashed the app from this launch (the audit of 9.2.4, F-02). Writes after
            // the network go only to rows that still exist, and the bookkeeping of a failure never throws.
            suspend fun jobEnded(state: JobState, error: String = "") = runCatching {
                withContext(kotlinx.coroutines.NonCancellable) {
                    if (jobDao.job(job.id) != null) jobDao.save(job.copy(state = state.name, status = "", updated = System.currentTimeMillis(), error = error))
                }
            }
            try {
                val asset = withContext(CallCost(c.id, answer.id, CallCost.TTS)) {
                    speech.create(choice, answer.text)
                }
                val stillThere = dao.conversation(c.id) != null && dao.message(answer.id) != null
                if (!stillThere) { runCatching { java.io.File(asset.path).delete() }; jobEnded(JobState.CANCELLED); return@launch }
                dao.save(answer.copy(audio = speech.metadata(asset, provider.id, choice.entry.entity.id, job.id)))
                jobEnded(JobState.COMPLETED)
                speech.remember(choice.entry, choice.voice)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                jobEnded(JobState.CANCELLED)
                throw cancelled
            } catch (failure: Exception) {
                jobEnded(JobState.FAILED, JSONObject().put("kind", failure.javaClass.simpleName).put("message", failure.message.orEmpty().take(300)).toString())
                dev.flak.ai.domain.background.JobLog.event("AUDIO_FAILED", job.id, "${failure.javaClass.simpleName} ${failure.message.orEmpty().take(200)}")
                notices.post(str(R.string.chat_vm_speech_failed, choice.entry.displayName, failure.message.orEmpty().take(160)))
            }
        }
    }

    /** True when this chat belongs to a character whose «Голосові для цього персонажа» is off. */
    private suspend fun characterVoiceOff(): Boolean {
        val info = owner.first()
        if (info.type != ConversationType.CHARACTER) return false
        return info.id?.let { characters.character(it) }?.voiceEnabled == false
    }

    /** True when this chat belongs to a character whose own video settings turn video off. */
    private suspend fun characterVideoOff(): Boolean {
        val info = owner.first()
        if (info.type != ConversationType.CHARACTER) return false
        val character = info.id?.let { characters.character(it) } ?: return false
        return !dev.flak.ai.domain.character.CharacterVideoSettings.of(character).enabled
    }

    private fun isSupportedVideoProvider(provider: ProviderEntity): Boolean =
        dialect(provider) == Dialect.OPENROUTER || dev.flak.ai.network.VeniceImages.isVenice(provider.baseUrl)

    /** A usable video model for this chat; otherwise the notice that asks for one has been posted. */
    private suspend fun videoModelUsable(): Boolean {
        val video = state.value.videoModel
        if (video == null) {
            notices.post(str(R.string.chat_vm_no_video_model), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            return false
        }
        val provider = dao.provider(video.entity.providerId) ?: return false
        if (!isSupportedVideoProvider(provider) || !video.info.executableVideo) { notices.post(str(R.string.video_provider_unsupported)); return false }
        return true
    }

    /** Explicit text-to-video; never silently drop attachments or use a text fallback. */
    private suspend fun sendVideo(text: String, files: List<Attachment>) {
        if (!MediaModule.VIDEO.enabled(prefs.values.first())) {
            notices.post(str(R.string.tools_video_unavailable)); return
        }
        if (characterVideoOff()) { notices.post(str(R.string.char_video_disabled_for_character)); return }
        val video = state.value.videoModel
        if (video == null) {
            notices.post(str(R.string.chat_vm_no_video_model), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            return
        }
        val provider = dao.provider(video.entity.providerId) ?: return
        if (!isSupportedVideoProvider(provider) || !video.info.executableVideo) {
            notices.post(str(R.string.video_provider_unsupported)); return
        }
        if (files.isNotEmpty()) { notices.post(str(R.string.video_text_only)); return }
        require(text.isNotBlank()) { str(R.string.chat_placeholder_video) }
        val c = ensureConversation()
        if (c.id in engine.active.value) engine.cancelAndJoin(c.id)
        val user = Message(conversationId = c.id, role = "user", text = text, meta = "{\"mode\":\"video\"}")
        dao.save(user)
        consumeDraft(c, text)
        mode.value = ComposerMode.CHAT
        videoDurationNotice(context, video.info, text)?.let { notices.post(it) }
        engine.generateVideo(c, provider, video.entity, user)
    }

    /**
     * Animate an existing photo into a video clip («Оживити»):
     * - Reads the exact original stored file (never a thumbnail, no re-compression);
     * - Preserves photo aspect ratio, character identity, scene, and source photo link;
     * - Sends a dedicated motion prompt separate from the photo generation prompt;
     * - Verifies image-to-video / reference capability upfront (never falsely promising identity on text-to-video models).
     */
    fun animatePhoto(photoMessage: Message, motionHint: String = "") = launch {
        if (!MediaModule.VIDEO.enabled(prefs.values.first())) {
            notices.post(str(R.string.tools_video_unavailable)); return@launch
        }
        val conv = dao.conversation(photoMessage.conversationId) ?: return@launch
        val character = conv.characterId?.let { characters.character(it) }
        if (character != null && !dev.flak.ai.domain.character.CharacterVideoSettings.of(character).enabled) {
            notices.post(str(R.string.char_video_disabled_for_character)); return@launch
        }
        val video = state.value.videoModel ?: run {
            notices.post(str(R.string.chat_vm_no_video_model), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            return@launch
        }
        val provider = dao.provider(video.entity.providerId) ?: return@launch
        if (!isSupportedVideoProvider(provider) || !video.info.executableVideo) {
            notices.post(str(R.string.video_provider_unsupported)); return@launch
        }
        if (!video.info.supportsImageToVideo) {
            notices.post(str(R.string.video_model_no_image_input, video.info.name), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            return@launch
        }
        val sourceValue = runCatching { JSONArray(photoMessage.images).optString(0) }.getOrDefault("")
        if (sourceValue.isBlank()) {
            notices.post(str(R.string.video_source_missing)); return@launch
        }
        val sourceFile = File(sourceValue.substringAfter('|'))
        val bounds = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (!sourceFile.isFile) null
            else android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }.also {
                android.graphics.BitmapFactory.decodeFile(sourceFile.absolutePath, it)
            }
        }
        if (bounds == null) {
            notices.post(str(R.string.video_source_missing)); return@launch
        }
        val sourceAspect = dev.flak.ai.domain.character.CharacterPhotoAnimator.closestAspectRatio(
            bounds.outWidth, bounds.outHeight, video.info.supportedVideoAspectRatios
        )
        val msgMeta = runCatching { JSONObject(photoMessage.meta.ifBlank { "{}" }) }.getOrDefault(JSONObject())
        val visualMeta = msgMeta.optJSONObject("visual")
        val scene = dev.flak.ai.domain.character.VisualScene(
            location = visualMeta?.optString("location").orEmpty(),
            clothing = visualMeta?.optString("outfit").orEmpty(),
            action = visualMeta?.optString("activity").orEmpty(),
            posture = visualMeta?.optString("posture").orEmpty(),
        )
        val motionPrompt = dev.flak.ai.domain.character.CharacterPhotoAnimator.buildMotionPrompt(character, scene, motionHint)
        val userReq = Message(
            conversationId = conv.id,
            role = "user",
            text = motionPrompt,
            images = JSONArray().put(sourceValue).toString(),
            meta = JSONObject().put("mode", "video").put("sourceImageMessageId", photoMessage.id).toString(),
        )
        val extras = JSONObject()
            .put("sourceImageMessageId", photoMessage.id)
            .put("sourceImagePath", sourceValue)
            .put("motionPrompt", motionPrompt)
            .apply {
                character?.id?.let { put("characterId", it) }
                visualMeta?.optString("snapshotId")?.takeIf { it.isNotBlank() }?.let { put("sceneSnapshotId", it) }
                sourceAspect?.let { put("sourceAspectRatio", it) }
            }
        val started = engine.generateVideo(
            conv, provider, video.entity, userReq,
            own = character != null,
            explicitReferences = listOf(sourceValue),
            metaExtras = extras,
        )
        // CVM-17 (audit 9.5.0): one video of hers is made at a time; a second «Оживити» said nothing.
        if (started == null) notices.post(str(R.string.chat_video_already_making))
    }

    /** Empties the composer (text and attachments); the field keeps focus (keyed replacement, as before). */
    private fun clearComposer() {
        draftJob?.cancel()
        unwrittenDraft = null
        draftEditRevision++
        draft.value = ""
        draftGeneration.update { it + 1 }
        attachmentEditRevision++
        attachments.value = emptyList()
    }

    /**
     * The stored draft is consumed and the chat titled. [clearField] false: the composer was emptied at the
     * tap already, and text typed since then stays.
     */
    private suspend fun consumeDraft(c: Conversation, title: String, clearField: Boolean = true) {
        if (clearField) clearComposer()
        dao.consumeDraft(c.id, title.take(60).ifBlank { str(R.string.chat_vm_attachment_title) }, System.currentTimeMillis())
    }

    /** True when the message was saved. [sent]: the message shown at the tap (its id and time are kept). */
    private suspend fun sendChat(text: String, files: List<Attachment>, sent: Message? = null, voice: dev.flak.ai.domain.voice.VoiceRecording? = null, from: Origin): Boolean {
        if (files.isEmpty() && isClearCommand(text)) { clearContext(); return false }
        // «@агент» / «@персонаж»: kept on the user turn, so the engine and Retry see the same one.
        // The chat's own agent or character needs no mention (mentionCandidates leaves it out).
        val mention = dev.flak.ai.domain.Mentions.find(text, mentionCandidates.first())
        // In a shared chat each member speaks with her own model (RoomEngine); an agent named with «@» answers as anywhere.
        val currentConv = storedChat(from)
        val roomChat = currentConv?.kind == ConversationType.ROOM
        val agentTarget = mention?.takeIf { it.type == dev.flak.ai.domain.Mention.AGENT }
            ?.let { m -> dao.agent(m.id)?.takeIf { dev.flak.ai.domain.Mentions.agentAllowedIn(it, currentConv?.projectId) }?.let { agentModel(it.id) } }
        val target = agentTarget ?: if (roomChat) null else textModel(currentConv)
        val c = chatFor(from) ?: return false
        // The shown message belongs to this chat from now on (it was shown before the chat existed).
        if (sent != null) pendingTurn.value?.takeIf { it.message.id == sent.id && it.chat != c.id }?.let { pendingTurn.compareAndSet(it, it.copy(chat = c.id)) }
        // In a shared chat the member typing finishes her line and the room answers the user after it (RoomEngine, ROOM-10).
        if (c.id in engine.active.value && !(roomChat && agentTarget == null)) {
            engine.cancelAndJoin(c.id)
            notices.post(str(R.string.chat_vm_previous_stopped))
        }
        val imagesOut = files.filter { it.isImage }
        if (target != null && imagesOut.isNotEmpty() && !models.info(target.second).capabilities.vision) {
            // Never send an image as text: say why and offer a vision model instead.
            notices.post(str(R.string.chat_vm_model_no_vision_named, target.second.name), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            return false
        }
        val videosOut = files.filter { it.isVideo }
        if (target != null && videosOut.isNotEmpty() && models.info(target.second).capabilities.let { !it.videoInput && !it.vision }) {
            // VIDEO-01: never send a video as nothing — say which model cannot read it and offer another.
            notices.post(str(R.string.chat_vm_model_no_video_named, target.second.name), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            return false
        }
        val audiosOut = files.filter { it.isAudio }
        if (target != null && audiosOut.isNotEmpty() && !models.info(target.second).capabilities.audio) {
            notices.post(str(R.string.chat_vm_model_no_audio_named, target.second.name), str(R.string.chat_vm_pick_model_action)) { _effects.tryEmit(ChatEffect.PickModel) }
            return false
        }
        val documents = files.filterNot { it.isImage || it.isVideo }
        val preset = selectedPresetFor(c)
        // One user turn: images, files and the user's own words, stored as separate parts.
        dao.save(
            Message(
                id = sent?.id ?: uid(),
                created = sent?.created ?: System.currentTimeMillis(),
                conversationId = c.id,
                role = "user",
                text = text,
                images = JSONArray(imagesOut.map { it.value }).toString(),
                audio = voice?.audioJson() ?: "{}",
                meta = JSONObject().apply {
                    if (videosOut.isNotEmpty()) put("videos", JSONArray(videosOut.map { JSONObject().put("name", it.name).put("path", it.path).put("mime", it.mime).put("size", it.size) }))
                    if (documents.isNotEmpty()) put("files", JSONArray(documents.map { JSONObject().put("name", it.name).put("path", it.path).put("mime", it.sourceMime).put("size", it.size)
                        .apply { if (it.originalPath.isNotBlank()) put("originalPath", it.originalPath) } }))
                    put(dev.flak.ai.domain.visual.ImagePresetState.KEY, preset.encode())
                    mention?.let { put(dev.flak.ai.domain.Mention.KEY, it.toJson()) }
                }.toString(),
            )
        )
        consumeDraft(c, text.ifBlank { files.firstOrNull()?.name ?: if (voice != null) str(R.string.chat_vm_voice_title) else "" }, clearField = sent == null && voice == null)
        if (target == null) {
            pendingTurn.value?.takeIf { it.message.id == sent?.id }?.let {
                pendingTurn.compareAndSet(it, it.copy(replyId = null, reply = null, pendingCharacterReply = false))
            }
            rooms?.userSpoke(c.id, chatSettings(c))
        } else {
            // The reply is written under the «Пише…» row already shown (UI-23); the row goes when the turn ends without it.
            val turn = pendingTurn.value?.takeIf { sent != null && it.message.id == sent.id && agentTarget == null }
            val replyId = if (turn != null && (turn.reply != null || (turn.pendingCharacterReply && c.kind == ConversationType.CHARACTER))) {
                turn.replyId.orEmpty()
            } else ""
            if (turn != null && replyId.isEmpty() && (turn.replyId != null || turn.pendingCharacterReply)) {
                pendingTurn.compareAndSet(turn, turn.copy(replyId = null, reply = null, pendingCharacterReply = false))
            } else if (turn != null && turn.chat == null) {
                pendingTurn.compareAndSet(turn, turn.copy(chat = c.id))
            }
            val job = engine.generate(dao.conversation(c.id) ?: c, target.first, target.second,
                chatSettings(c).copy(answerId = replyId))
            val clearReply = {
                pendingTurn.value?.takeIf { it.message.id == sent?.id }?.let {
                    pendingTurn.compareAndSet(it, it.copy(replyId = null, reply = null, pendingCharacterReply = false))
                }
            }
            if (job == null) clearReply() else job.invokeOnCompletion { clearReply() }
        }
        return true
    }

    /**
     * `/clear`: the model starts from a clean context in this chat. The thread stays on screen (with
     * a "Контекст очищено" divider) but nothing before the divider is sent again — not as history,
     * not in the summary, not to the image pipeline. Long-term memory of an agent/character is not
     * chat context and stays as it is. The command itself never reaches the model.
     */
    private suspend fun clearContext() {
        val c = session.current.value?.let { dao.conversation(it) }
        if (c == null) {
            draft.value = ""
            draftGeneration.update { it + 1 }
            notices.post(str(R.string.chat_vm_context_already_empty))
            return
        }
        if (c.id in engine.active.value) {
            notices.post(str(R.string.chat_vm_stop_before_clear))
            return
        }
        // The command leaves the field first: text typed once the divider is shown is never wiped by
        // the slower clean-up below.
        draftJob?.cancel()
        unwrittenDraft = null
        draftEditRevision++
        draft.value = ""
        draftGeneration.update { it + 1 }
        dao.draft(c.id, "")
        dao.save(Message(conversationId = c.id, role = Message.CONTEXT_RESET, text = str(R.string.chat_context_cleared)))
        visual.resetConversation(c.id)
        prefs.set("summary.${c.id}", "")
        prefs.set("summaryHash.${c.id}", "")
        prefs.set("summaryFormat.${c.id}", "")
        prefs.set("summaryState.${c.id}", "")
        notices.post(str(R.string.chat_vm_context_cleared_notice))
    }

    /**
     * Image mode is only a hint: the same multimodal pipeline as a normal message runs, forced to
     * produce an image. In a character chat that means a photo of the character (identity lock).
     */
    /**
     * «Запропонувати альтернативу» after a provider refused an image: the text to edit and confirm.
     * [Manual]: no suggestion could be made (the text model failed, refused or repeated the refused
     * prompt); the user's request is shown with the provider's reason to edit by hand.
     */
    sealed interface Alternative {
        val messageId: String
        /** [partial]: the text as the model writes it (ALT-01). */
        data class Loading(override val messageId: String, val partial: String = "") : Alternative
        /** [error]: why the last «Створити» could not start (IMG-160), shown in the dialog. */
        data class Ready(override val messageId: String, val text: String, val rejected: String = "", val inPlace: Boolean = false, val error: String = "") : Alternative
        /** [again]: «Створити» unedited prepared it once more and no suggestion came again (IMG-160). */
        data class Manual(override val messageId: String, val text: String, val reason: String, val rejected: String = "", val inPlace: Boolean = false,
            val again: Boolean = false, val error: String = "") : Alternative
        /** «Створити» is handing [text] over; [previous] comes back with an error if the chat cannot take it (IMG-160). */
        data class Sending(override val messageId: String, val text: String, val previous: Alternative) : Alternative
    }

    val alternative = MutableStateFlow<Alternative?>(null)
    private var alternativeJob: kotlinx.coroutines.Job? = null
    private var confirmJob: kotlinx.coroutines.Job? = null

    /**
     * One text-model request, only on the user's tap; nothing is sent to the image provider. A second tap
     * while one is loading or shown does nothing (no second paid request). The text shows as the model writes it (ALT-01).
     */
    fun suggestAlternative(message: Message) = launch {
        if (!alternative.compareAndSet(null, Alternative.Loading(message.id))) return@launch
        alternativeJob = coroutineContext[kotlinx.coroutines.Job]
        prepareAlternative(message)
    }

    /** The suggestion for [message], while [alternative] is its Loading; the result replaces it unless [publishResult] is false. */
    private suspend fun prepareAlternative(message: Message, publishResult: Boolean = true): Alternative? {
        fun loading() = (alternative.value as? Alternative.Loading)?.takeIf { it.messageId == message.id }
        val basis = visual.alternativeBasis(message)
        if (basis == null) {
            if (loading() != null) alternative.value = null
            notices.post(str(R.string.chat_alternative_failed))
            return null
        }
        val text = try {
            withContext(CallCost(message.conversationId, message.id, CallCost.ALTERNATIVE)) {
                visual.suggestAlternative(textModel(), basis, character = state.value.conversation?.kind == ConversationType.CHARACTER) { partial ->
                    alternative.update { now -> if (now is Alternative.Loading && now.messageId == message.id) now.copy(partial = dev.flak.ai.domain.HiddenBlocks.visible(partial).trim()) else now }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { if (loading() != null) alternative.value = null; throw e }
            catch (_: Exception) { null }
        if (loading() == null) return null
        val result = if (text != null) Alternative.Ready(message.id, text, basis.rejectedPrompt, basis.inPlace)
            else Alternative.Manual(message.id, basis.rejectedPrompt.ifBlank { basis.request }, basis.reason, basis.rejectedPrompt, basis.inPlace)
        if (publishResult) alternative.value = result
        return result
    }

    /**
     * The user's confirmed wording becomes one new image request, through the ordinary pipeline. Once
     * per dialog (a double tap sends once). The refused prompt is never sent again to the generator that refused it (IMG-05):
     * «Створити» on it unchanged, when no suggestion came, prepares the alternative once more and creates that (ALT-01, the user,
     * 2026-10-27: «Створити» без правок, без кнопок «Спробувати ще раз» і «Інший генератор»).
     */
    fun confirmAlternative(text: String) = launch {
        val current = alternative.value ?: return@launch
        if (current is Alternative.Loading || current is Alternative.Sending || text.isBlank()) return@launch
        // IMG-160 (the user, 2026-11-24: «кнопка переходить у стан завантаження і повертається після завершення»): «Створити» shows
        // progress until the engine has the request; a tap meanwhile does nothing (one request per dialog).
        val sendingState = Alternative.Sending(current.messageId, text.trim(), current)
        if (!alternative.compareAndSet(current, sendingState)) return@launch
        confirmJob = coroutineContext[kotlinx.coroutines.Job]
        try {
            val (unchanged, inPlace) = when (current) {
                is Alternative.Ready -> dev.flak.ai.domain.visual.AlternativeText.same(text, current.rejected) to current.inPlace
                is Alternative.Manual -> (dev.flak.ai.domain.visual.AlternativeText.same(text, current.text) || dev.flak.ai.domain.visual.AlternativeText.same(text, current.rejected)) to current.inPlace
                else -> false to false
            }
            val wording = if (!unchanged) text.trim() else {
                val failed = dao.message(current.messageId) ?: run { alternative.value = null; return@launch }
                if (alternative.value !is Alternative.Sending) return@launch
                alternative.value = Alternative.Loading(failed.id)
                when (val again = prepareAlternative(failed, publishResult = false)) {
                    is Alternative.Ready -> {
                        val loading = alternative.value as? Alternative.Loading
                        if (loading == null || loading.messageId != failed.id) return@launch
                        alternative.value = Alternative.Sending(failed.id, again.text, again)
                        again.text
                    }
                    // No suggestion again: the dialog says so (it came back unchanged before, and the tap read as «nothing happened»).
                    is Alternative.Manual -> {
                        val loading = alternative.value as? Alternative.Loading
                        if (loading != null && loading.messageId == failed.id) {
                            alternative.value = again.copy(again = true)
                        }
                        return@launch
                    }
                    else -> return@launch
                }
            }
            if (inPlace) {
                val failed = dao.message(current.messageId) ?: run { alternative.value = null; return@launch }
                val hasFrozenPayload = runCatching {
                    JSONObject(failed.meta).optJSONObject("imageFailure")?.optJSONObject("request")?.optJSONObject("providerPayload")?.optString("prompt")?.isNotBlank() == true
                }.getOrDefault(false)
                if (!hasFrozenPayload) {
                    if (alternative.value is Alternative.Sending) alternative.value = restored(alternative.value, str(R.string.retry_no_failed_image))
                    return@launch
                }
                if (alternative.value !is Alternative.Sending) return@launch
                val started = engine.retryImageAsync(failed.id, failed.conversationId, editedPrompt = wording) { notices.post(it) }
                // The chat is busy with another photo: the request is not taken, and the dialog says why instead of closing silently.
                if (alternative.value is Alternative.Sending) {
                    alternative.value = if (started != null) null else restored(alternative.value, str(R.string.chat_alternative_busy))
                }
                return@launch
            }
            sendMutex.withLock {
                sendImage(
                    wording,
                    emptyList(),
                    canCommit = { alternative.value is Alternative.Sending },
                    onAccepted = { alternative.value = null },
                    consumeComposerDraft = false,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Not taken (no model, no chat, failure): said in the dialog it came from, never a dialog stuck on its progress.
            val active = alternative.value
            if (active is Alternative.Sending || active is Alternative.Loading) {
                alternative.value = restored(active as? Alternative.Sending ?: sendingState, e.normalized().message)
            } else {
                throw e
            }
        }
    }

    /** The state «Створити» left, with [error]; anything else closes the dialog. */
    private fun restored(state: Alternative?, error: String): Alternative? = when (val previous = (state as? Alternative.Sending)?.previous) {
        is Alternative.Ready -> previous.copy(error = error)
        is Alternative.Manual -> previous.copy(error = error)
        else -> null
    }

    fun dismissAlternative() {
        alternative.value = null
        alternativeJob?.cancel()
        alternativeJob = null
        confirmJob?.cancel()
        confirmJob = null
    }

    /** Stops a video the character started itself, leaving the chat's own turn alone (X4b). */
    fun stopOwnVideo(message: Message) = engine.cancel(dev.flak.ai.domain.ChatEngine.ownVideoKey(message.conversationId))

    private suspend fun sendImage(
        prompt: String,
        files: List<Attachment>,
        canCommit: () -> Boolean = { true },
        onAccepted: () -> Unit = {},
        consumeComposerDraft: Boolean = true,
    ) {
        require(prompt.isNotBlank()) { str(R.string.chat_placeholder_image) }
        val (provider, model) = textModel()
        val c = ensureConversation()
        if (c.id in engine.active.value) {
            engine.cancelAndJoin(c.id)
            notices.post(str(R.string.chat_vm_previous_stopped))
        }
        if (!canCommit()) return
        val refs = files.filter { it.isImage }
        val preset = selectedPresetFor(c)
        dao.save(Message(conversationId = c.id, role = "user", text = prompt, images = JSONArray(refs.map { it.value }).toString(), meta = JSONObject().put("mode", "image")
            .put(dev.flak.ai.domain.visual.ImagePresetState.KEY, preset.encode()).toString()))
        if (consumeComposerDraft) consumeDraft(c, prompt)
        mode.value = ComposerMode.CHAT
        onAccepted()
        engine.generate(dao.conversation(c.id) ?: c, provider, model, chatSettings().copy(forceImage = true))
    }

    /**
     * Deep Research inside the chat (as in Gemini): the question and a live research card are
     * posted to this conversation; the plan is reviewed and started from the card.
     */
    private suspend fun sendResearch(question: String) {
        require(question.isNotBlank()) { str(R.string.chat_vm_research_question_required) }
        // MODEL-01: ModelResolver.research already falls to the text model when no research model is named; a named one that is
        // gone or unusable stops here, never runs under the text model while the chat shows none.
        val (provider, model) = model(ModelSlot.RESEARCH) ?: error(str(R.string.chat_vm_no_research_model))
        val s = prefs.values.first()
        val c = ensureConversation()
        val depth = runCatching { dev.flak.ai.domain.research.ResearchDepth.valueOf(s["researchDepth"] ?: "STANDARD") }.getOrDefault(dev.flak.ai.domain.research.ResearchDepth.STANDARD)
        val scope = resolver.resolve(c)
        val config =
            dev.flak.ai.domain.research.ResearchConfig.preset(depth).copy(
                autoStart = s["researchAutoStart"] == "true",
                useProjectFiles = scope.project != null && s["researchProjectFiles"] != "false",
            ).limitedBy(s)
        dao.save(Message(conversationId = c.id, role = "user", text = question, meta = JSONObject().put("mode", "research").toString()))
        consumeDraft(c, question)
        // Deep Research started from an Agent's own chat is driven by that Agent (its instructions,
        // specialization and memory genuinely shape planning/queries/synthesis); any other chat stays
        // Standard Deep Research.
        val agentId = (scope as? dev.flak.ai.domain.context.ConversationScope.AgentChat)?.agent?.id
        val r = research.create(question, provider, model, config, scope.project?.id, conversationId = c.id, agentId = agentId)
        dao.save(Message(conversationId = c.id, role = "assistant", text = "", model = model.id, provider = provider.name, meta = JSONObject().put("mode", "research").put("researchId", r.id).toString()))
        mode.value = ComposerMode.CHAT
    }

    /**
     * Under [sendMutex] like Send: two quick taps both passed the «already running» check before the first had
     * registered its turn, and the second deleted the reply the first had just started.
     */
    fun retry() = launch { sendMutex.withLock { retryNow() } }

    /** PROV-01: the last reply again, once, without the OpenRouter host that refused it for its content. */
    fun retryWithoutHost(host: String) = launch { sendMutex.withLock { retryNow(avoidHost = host) } }

    private suspend fun retryNow(avoidHost: String? = null) {
        val current = session.current.value?.let { dao.history(it).lastOrNull() }
        if (current != null && runCatching { JSONObject(current.meta).optString("mode") }.getOrNull() == "video") {
            val currentMeta = runCatching { JSONObject(current.meta.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            val job = jobDao.forMessage(current.id)
            if (job != null && job.remoteJobId.isNotBlank() && !currentMeta.optBoolean("videoTerminalFailure")) {
                val provider = dao.provider(job.providerId) ?: return
                val model = models.resolve("${job.providerId}|${job.model}")?.second ?: return
                engine.generateVideo(dao.conversation(current.conversationId) ?: return, provider, model, null, job)
            } else if (currentMeta.optBoolean("videoTerminalFailure")) {
                val conv = dao.conversation(current.conversationId) ?: return
                val provider = job?.let { dao.provider(it.providerId) } ?: model(ModelSlot.VIDEO)?.first ?: return
                val model = job?.let { models.resolve("${it.providerId}|${it.model}")?.second } ?: model(ModelSlot.VIDEO)?.second ?: return
                val requestUser = job?.requestMessageId?.takeIf { it.isNotBlank() }?.let { dao.message(it) }
                    ?: currentMeta.optString("videoRequest").takeIf { it.isNotBlank() }?.let { Message(conversationId = conv.id, role = "user", text = it, meta = "{\"mode\":\"video\"}") }
                    ?: return
                val animRefs = currentMeta.optString("sourceImagePath").takeIf { it.isNotBlank() }?.let { listOf(it) }.orEmpty()
                val extras = if (currentMeta.has("sourceImageMessageId")) currentMeta else null
                engine.generateVideo(conv, provider, model, requestUser, explicitReferences = animRefs, metaExtras = extras)
            } else notices.post(str(R.string.video_acceptance_unknown))
            return
        }
        val c = ensureConversation()
        // A second tap while the previous attempt runs is ignored (no race, no duplicate answer).
        if (c.id in engine.active.value) return
        // The failed/previous answer is replaced by the new attempt; the user turn is reused as is.
        val history = dao.history(c.id)
        val resetIndex = history.indexOfLast { it.role == Message.CONTEXT_RESET }
        val lastUser = history.indexOfLast { it.role == "user" }
        if (lastUser <= resetIndex) return
        // A shared chat writes its last line again, by the member who wrote it; the room's other lines stay (ROOM-14).
        if (c.kind == ConversationType.ROOM && dev.flak.ai.domain.Mention.of(history.getOrNull(lastUser)?.meta)?.type != dev.flak.ai.domain.Mention.AGENT) {
            rooms?.retry(c.id, chatSettings())
            return
        }
        // A turn addressed to «@агент» is regenerated with that agent's model, as it was sent
        // (Pixel 10: in a character chat without its own text model Regenerate silently failed).
        val (provider, model) = dev.flak.ai.domain.Mention.of(history.getOrNull(lastUser)?.meta)
            ?.takeIf { it.type == dev.flak.ai.domain.Mention.AGENT }?.let { agentModel(it.id) } ?: textModel()
        if (lastUser >= 0) {
            val replaced = history.drop(lastUser + 1)
            // The replaced reply's state, positions and topics go with it.
            c.characterId?.let { continuity.forgetReplies(it, replaced) }
            replaced.forEach { dao.delete(it) }
            replaced.forEach { m ->
                jobDao.deleteForMessage(m.id)
                val imgs = runCatching { JSONArray(m.images) }.getOrNull()?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                visual.forgetDeletedMessage(c.id, m.id, imgs)
            }
        }
        val imageTurn = history.getOrNull(lastUser)?.meta?.let { runCatching { JSONObject(it).optString("mode") }.getOrNull() } == "image"
        val settings = chatSettings().let { s -> avoidHost?.let { s.copy(rawParameters = dev.flak.ai.domain.ProviderRouting.ignoring(s.rawParameters, it)) } ?: s }
        engine.generate(c, provider, model, settings.copy(forceImage = imageTurn), regenerate = true)
    }

    fun continueAnswer() = launch { sendMutex.withLock {
        // A shared chat has no one reply to go on with: the user writes, and the room answers (ROOM-10).
        if (session.current.value?.let { dao.conversation(it) }?.kind == ConversationType.ROOM) return@withLock
        val (provider, model) = textModel()
        val c = ensureConversation()
        if (c.id in engine.active.value) return@withLock
        // The reply being continued: a stopped or broken one stays out of later requests (ContextAssembler) unless this
        // turn names it, or the model was asked to go on with a text it never saw.
        val history = dao.history(c.id)
        val sinceReset = history.indexOfLast { it.role == Message.CONTEXT_RESET }.let { if (it >= 0) history.drop(it + 1) else history }
        val unfinished = sinceReset.lastOrNull { it.role == "assistant" }
            ?.takeIf { it.status in setOf(GenerationState.Cancelled.name, GenerationState.Failed.name) && it.text.isNotBlank() }
        val msg = Message(conversationId = c.id, role = "user", text = str(R.string.chat_vm_continue_prompt),
            meta = unfinished?.let { JSONObject().put(dev.flak.ai.domain.context.CONTINUES_META, it.id).toString() } ?: "{}")
        dao.save(msg)
        if (engine.generate(c, provider, model, chatSettings()) == null) {
            dao.delete(msg)
        }
    } }

    /** Edits a user message in place and regenerates from there. */
    fun edit(message: Message, text: String) = launch { sendMutex.withLock {
        val c = dao.conversation(message.conversationId) ?: return@withLock
        // A shared chat has no model of its own: the edited line is answered by its members (ROOM-10).
        val room = c.kind == ConversationType.ROOM && dev.flak.ai.domain.Mention.of(message.meta)?.type != dev.flak.ai.domain.Mention.AGENT
        val target = if (room) null else textModel()
        if (room) rooms?.stop(c.id)
        engine.cancelAndJoin(c.id)
        // What the edit removes is forgotten as a deleted message is: the replies take back their
        // state, positions and topics, and an active image or proposal they owned is cleared.
        // Without it a character kept positions, and «інший ракурс» found a photo, that were gone.
        val history = dao.history(c.id)
        val idx = history.indexOfFirst { it.id == message.id }
        val removed = if (idx >= 0) history.drop(idx) else history.filter { it.created >= message.created }
        // Her video renders beside the chat: removed with the rest, it went on, was paid for and came back (ENG-01).
        if (removed.any { runCatching { JSONObject(it.meta).optBoolean("ownVideo") }.getOrDefault(false) }) engine.cancelAndJoin(dev.flak.ai.domain.ChatEngine.ownVideoKey(c.id))
        c.characterId?.let { id -> continuity.forgetReplies(id, removed) }
        // The old tail and the new line change together, and are not left half done by a closing screen (CVM-11).
        withContext(NonCancellable) {
            dao.replaceTail(if (idx >= 0) removed else null, message.created, message.copy(id = uid(), text = text, created = System.currentTimeMillis()))
            removed.forEach { m ->
                jobDao.deleteForMessage(m.id)
                visual.forgetDeletedMessage(c.id, m.id, runCatching { JSONArray(m.images) }.getOrNull()?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty())
            }
        }
        if (target == null) rooms?.userSpoke(c.id, chatSettings())
        else engine.generate(c, target.first, target.second, chatSettings())
    } }

    fun branch(message: Message) = launch {
        val old = dao.conversation(message.conversationId) ?: return@launch
        if (old.incognito) {
            notices.post(str(R.string.chat_vm_branch_incognito))
            return@launch
        }
        val baseTitle = if (old.title == dev.flak.ai.data.ConversationTitle.UNTITLED) "" else old.title
        val branchTitle = if (baseTitle.isBlank()) str(R.string.chat_vm_branch_title, "").trim() else str(R.string.chat_vm_branch_title, baseTitle)
        val fresh = old.copy(id = uid(), title = branchTitle, draft = "", draftAttachments = "[]", pinned = false, updated = System.currentTimeMillis())
        val history = dao.history(old.id)
        val upTo = history.indexOfFirst { it.id == message.id }.let { if (it < 0) history.lastIndex else it }
        dao.copyChat(fresh, history.take(upTo + 1).map { m ->
            // KON-09 (audit 9.5.0): what a reply changed belongs to the original chat; a Retry in the branch took back its topics and state.
            val meta = runCatching { JSONObject(m.meta.ifBlank { "{}" }) }.getOrNull()?.apply {
                remove(dev.flak.ai.domain.character.CONTINUITY_UNDO); remove(dev.flak.ai.domain.character.TRANSITION_UNDO)
            }?.toString() ?: m.meta
            m.copy(id = uid(), conversationId = fresh.id, meta = meta, status = if (m.status in activeStates) GenerationState.Cancelled.name else m.status)
        })
        visual.copyStateForBranch(old.id, fresh.id)
        session.open(fresh.id)
        notices.post(str(R.string.chat_vm_branch_created))
    }

    /**
     * Permanently deletes one message (real DB row, not a Compose-only removal). If it owns the
     * conversation's active generation, that job is cancelled first — through [ChatEngine.cancelAndJoin],
     * the same authoritative mechanism STOP and the notification's "Скасувати" use, never a second one
     * — so there is no orphan coroutine/provider callback still writing to a row that no longer exists.
     *
     * Attached/generated image files are deliberately NOT deleted here: [branch] copies a message row
     * (same `images`/`meta` paths, new id) into an independent conversation, so the same physical file
     * can legitimately be referenced by more than one message. Deleting it would silently break that
     * other conversation's copy. The message row itself is never shared, so removing it is always safe.
     */
    fun delete(message: Message) = launch {
        if (message.status in activeStates) {
            rooms?.stop(message.conversationId)
            engine.cancelAndJoin(message.conversationId)
        }
        jobDao.deleteForMessage(message.id)
        val imageIds = runCatching { JSONArray(message.images) }.getOrNull()?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        engine.forgetSummaryCovering(message)
        dao.conversation(message.conversationId)?.characterId?.let { continuity.forgetReplies(it, listOf(message)) }
        dao.delete(message)
        visual.forgetDeletedMessage(message.conversationId, message.id, imageIds)
    }

    companion object {
        const val PAGE = 150

        /** `/clear` (also `/очистити`), alone in the message, any case. */
        fun isClearCommand(text: String) = text.trim().lowercase() in setOf("/clear", "/очистити")
        val activeStates = setOf("Connecting", "Preparing", "Streaming", "ToolCall", "Thinking")

        const val MAX_ATTACHMENT_BYTES = MAX_ATTACHMENT_FILE_BYTES

        /** Images per user turn (they are sent in order as separate image parts). */
        const val MAX_IMAGES = 10

        fun mimeFor(name: String) =
            when (name.substringAfterLast('.').lowercase()) {
                "png" -> "image/png"
                "jpg",
                "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "heic" -> "image/heic"
                "mp4", "m4v" -> "video/mp4"
                "mov" -> "video/quicktime"
                "webm" -> "video/webm"
                "3gp" -> "video/3gpp"
                "mp3" -> "audio/mpeg"
                "wav" -> "audio/wav"
                "m4a" -> "audio/mp4"
                "aac" -> "audio/aac"
                "ogg" -> "audio/ogg"
                "opus" -> "audio/opus"
                "flac" -> "audio/flac"
                "pdf" -> "application/pdf"
                "md" -> "text/markdown"
                "csv" -> "text/csv"
                "json" -> "application/json"
                // Office documents by their own type, so the app the user opens them in is offered for them (not «any file»).
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                "doc" -> "application/msword"
                "xls" -> "application/vnd.ms-excel"
                "ppt" -> "application/vnd.ms-powerpoint"
                "odt" -> "application/vnd.oasis.opendocument.text"
                "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
                "odp" -> "application/vnd.oasis.opendocument.presentation"
                "rtf" -> "application/rtf"
                "txt" -> "text/plain"
                else -> "application/octet-stream"
            }
    }
}

/**
 * The short notice shown when the asked video length is not one the model supports and the
 * closest supported one is sent instead; null when the request is sent as asked.
 */
internal fun videoDurationNotice(context: Context, info: dev.flak.ai.domain.ModelInfo, request: String): String? {
    val durations = info.raw.optJSONArray("supported_durations") ?: return null
    val supported = (0 until durations.length()).map { durations.optInt(it) }
    val change = dev.flak.ai.domain.VideoDuration.adjustment(supported, dev.flak.ai.domain.VideoDuration.requested(request)) ?: return null
    return when (change.limit) {
        dev.flak.ai.domain.VideoDuration.Limit.MAX -> AppLanguageSettings.text(context, R.string.video_duration_max, change.sent, change.sent)
        dev.flak.ai.domain.VideoDuration.Limit.MIN -> AppLanguageSettings.text(context, R.string.video_duration_min, change.sent, change.sent)
        dev.flak.ai.domain.VideoDuration.Limit.NEAREST -> AppLanguageSettings.text(context, R.string.video_duration_nearest, change.requested, change.sent)
    }
}
