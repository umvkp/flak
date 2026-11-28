package dev.flak.ai.data

import kotlinx.coroutines.sync.withLock

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** Short user-visible notices posted by any feature. */
@Singleton
class Notices @Inject constructor(@ApplicationContext private val context: Context) {
    enum class Icon { IMAGE }
    enum class Tone { INFO, SUCCESS, WARNING, ERROR }
    data class Notice(val text: String, val details: String = "", val id: Long = System.nanoTime(), val actionLabel: String? = null,
        val action: (() -> Unit)? = null, val icon: Icon? = null, val tone: Tone = Tone.INFO)

    private val _events = MutableSharedFlow<Notice>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events = _events.asSharedFlow()

    fun post(text: String, details: String = "", tone: Tone = Tone.INFO) {
        _events.tryEmit(Notice(text, details, tone = tone))
    }

    fun error(text: String, details: String = "") = post(text, details, Tone.ERROR)
    fun warning(text: String, details: String = "") = post(text, details, Tone.WARNING)

    fun imageModel(name: String) {
        _events.tryEmit(Notice(name, icon = Icon.IMAGE))
    }

    /** Snackbar with one action (e.g. "Відкрити", "Повторити"). */
    fun post(text: String, actionLabel: String, tone: Tone = Tone.INFO, action: () -> Unit) {
        _events.tryEmit(Notice(text, actionLabel = actionLabel, action = action, tone = tone))
    }
}

/** The conversation shown in the chat destination; survives process death via DataStore. */
@Singleton
class Session @Inject constructor(private val preferences: Preferences) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _current = MutableStateFlow<String?>(null)
    val current = _current.asStateFlow()
    private val restored = CompletableDeferredFlag()
    // current, the owner-chat hold and «unavailable» change together under [selectionLock] and are
    // read together through [target]: a sender never sees a half-made transition (no hold and no
    // current chat yet), which would create a global chat instead of the owner's.
    private var creatingOwnerChat: kotlinx.coroutines.CompletableDeferred<Conversation?>? = null
    private var ownerChatUnavailable = false
    private val selectionLock = Any()
    private var selectionChangedSinceStart = false
    private var selectionEpoch = 0L

    /** Changes for every explicit chat selection, including null → null new-chat transitions. */
    fun selectionEpoch(): Long = synchronized(selectionLock) { selectionEpoch }

    init {
        scope.launch {
            val saved = preferences.values.first()["currentConversation"]
            synchronized(selectionLock) {
                if (!selectionChangedSinceStart && _current.value == null && !saved.isNullOrBlank()) _current.value = saved
            }
            restored.complete()
        }
    }

    suspend fun awaitRestored() = restored.await()

    private val rememberLock = kotlinx.coroutines.sync.Mutex()
    private val rememberSeq = java.util.concurrent.atomic.AtomicLong()

    /**
     * Saves the chat to reopen after a restart. Each selection used to write in its own coroutine, so two
     * quick selections could land in either order and a stale (or just deleted) chat came back. Writes
     * are serialized and an older selection never overwrites a newer one.
     */
    private fun remember(id: String) {
        val seq = rememberSeq.incrementAndGet()
        scope.launch { rememberLock.withLock { if (seq == rememberSeq.get()) preferences.set("currentConversation", id) } }
    }

    /**
     * Settings of the chat that is not created yet (a new chat is created on its first message):
     * whether it is temporary, and what the user already chose in it. Reset whenever another
     * conversation (or a fresh new chat) is opened.
     */
    data class PendingChat(val incognito: Boolean = false, val config: ChatConfig = ChatConfig(), val model: String = "")

    private val _pending = MutableStateFlow(PendingChat())
    val pending = _pending.asStateFlow()

    fun updatePending(transform: (PendingChat) -> PendingChat) = _pending.update(transform)

    /** The open temporary chat, if any; leaving it deletes it (after the user confirms). */
    private val _incognito = MutableStateFlow<String?>(null)
    val incognito = _incognito.asStateFlow()

    /** Leaving a temporary chat waits for this confirmation ("Закрити тимчасовий чат?"). */
    data class LeaveRequest(val incognitoId: String?, val proceed: () -> Unit)

    private val _leave = MutableStateFlow<LeaveRequest?>(null)
    val leave = _leave.asStateFlow()

    /** Runs [action] now, or — while a temporary chat is open (or being started) — after the user agrees to close it. */
    fun leaving(action: () -> Unit) {
        if (_incognito.value != null) _leave.value = LeaveRequest(_incognito.value, action) else action()
    }

    fun cancelLeave() {
        _leave.value = null
    }

    /** The temporary chat was deleted from its own menu: show a fresh new chat. */
    fun forgetIncognito(id: String) {
        if (_incognito.value != id) return
        _incognito.value = null
        openNow(null)
    }

    /** Called after the temporary chat was deleted; then the requested navigation happens. */
    fun leaveConfirmed(request: LeaveRequest) {
        if (_leave.value === request) _leave.value = null
        if (_incognito.value == request.incognitoId) _incognito.value = null
        _pending.value = PendingChat()
        request.proceed()
    }

    fun open(id: String?) {
        if (id != null && id == _incognito.value) return
        if (_incognito.value != null) {
            _leave.value = LeaveRequest(_incognito.value) { openNow(id) }
            return
        }
        openNow(id)
    }

    private fun openNow(id: String?) {
        val replaced = synchronized(selectionLock) {
            selectionChangedSinceStart = true
            selectionEpoch++
            val held = creatingOwnerChat
            creatingOwnerChat = null
            ownerChatUnavailable = false
            _current.value = id
            _pending.value = PendingChat()
            held
        }
        replaced?.complete(null)
        remember(id.orEmpty())
    }

    /** A new temporary chat: nothing is created until the first message. */
    fun openIncognito() = leaving {
        openNow(null)
        _pending.value = PendingChat(incognito = true)
    }

    /**
     * Shows a conversation that was just created from the pending chat. A temporary one is never
     * remembered as "the last open chat", so it cannot come back after a restart.
     */
    fun opened(c: Conversation) {
        val replaced = synchronized(selectionLock) {
            selectionChangedSinceStart = true
            val held = creatingOwnerChat
            creatingOwnerChat = null
            ownerChatUnavailable = false
            _current.value = c.id
            _pending.value = PendingChat()
            held
        }
        replaced?.complete(null)
        if (c.incognito) {
            _incognito.value = c.id
            remember("")
        } else remember(c.id)
    }

    /** Holds a new owner chat while its owner is loaded and the row is saved. */
    fun beginOwnerChat(): kotlinx.coroutines.CompletableDeferred<Conversation?> {
        val pending = kotlinx.coroutines.CompletableDeferred<Conversation?>()
        val replaced = synchronized(selectionLock) {
            val held = creatingOwnerChat
            creatingOwnerChat = pending
            ownerChatUnavailable = false
            held
        }
        replaced?.complete(null)
        return pending
    }

    /** Where a message sent now belongs, read in one step (see [selectionLock]). */
    sealed interface Target {
        data class Current(val id: String) : Target
        class Pending(val chat: kotlinx.coroutines.CompletableDeferred<Conversation?>) : Target
        data object Unavailable : Target
        data object None : Target
    }

    fun target(): Target = synchronized(selectionLock) {
        _current.value?.let { Target.Current(it) }
            ?: creatingOwnerChat?.let { Target.Pending(it) }
            ?: if (ownerChatUnavailable) Target.Unavailable else Target.None
    }

    fun completeOwnerChat(pending: kotlinx.coroutines.CompletableDeferred<Conversation?>, conversation: Conversation?) {
        val incognito = synchronized(selectionLock) {
            if (creatingOwnerChat !== pending) return
            creatingOwnerChat = null
            ownerChatUnavailable = conversation == null
            if (conversation != null) {
                selectionChangedSinceStart = true
                _current.value = conversation.id
                _pending.value = PendingChat()
                if (conversation.incognito) _incognito.value = conversation.id
            }
            conversation?.incognito
        }
        if (incognito != null) remember(if (incognito) "" else conversation!!.id)
        pending.complete(conversation)
    }

    /** Message the chat should scroll to once (e.g. the result a notification points to). */
    private val _focus = MutableStateFlow<String?>(null)
    val focus = _focus.asStateFlow()

    /** Incremented when something outside the UI (a notification tap) asks to show the chat. */
    private val _chatRequest = MutableStateFlow(0L)
    val chatRequest = _chatRequest.asStateFlow()

    fun openAt(conversationId: String, messageId: String?) {
        if (conversationId != _incognito.value) open(conversationId)
        _focus.value = messageId?.takeIf { it.isNotBlank() }
        _chatRequest.value = System.nanoTime()
    }

    fun consumeFocus(messageId: String) {
        _focus.compareAndSet(messageId, null)
    }

    fun consumeChatRequest() {
        _chatRequest.value = 0L
    }

    /** LAUNCH-01: a widget, shortcut or share asked FlaK for something; the shell takes it once it is on screen. */
    private val _launch = MutableStateFlow<dev.flak.ai.domain.launch.Launch?>(null)
    val launch = _launch.asStateFlow()

    fun launch(request: dev.flak.ai.domain.launch.Launch) {
        _launch.value = request
    }

    fun takeLaunch(): dev.flak.ai.domain.launch.Launch? = _launch.getAndUpdate { null }

    /** The chat screen is shown (the navigation a notification tap asks for). */
    fun showChat() {
        _chatRequest.value = System.nanoTime()
    }

    /** What the composer of the chat just opened for a launch does, taken once by the chat screen. */
    private val _composerLaunch = MutableStateFlow<dev.flak.ai.domain.launch.ComposerLaunch?>(null)
    val composerLaunch = _composerLaunch.asStateFlow()

    fun composerLaunch(request: dev.flak.ai.domain.launch.ComposerLaunch) {
        _composerLaunch.value = request
        _chatRequest.value = System.nanoTime()
    }

    fun takeComposerLaunch(): dev.flak.ai.domain.launch.ComposerLaunch? = _composerLaunch.getAndUpdate { null }
}

private class CompletableDeferredFlag {
    private val d = kotlinx.coroutines.CompletableDeferred<Unit>()

    fun complete() = d.complete(Unit)

    suspend fun await() = d.await()
}

/**
 * The one place a chat is created when a screen needs one and none is open: the composer (draft save,
 * Send, an attach), the Images studio («Надіслати в чат») and the Library («Додати в чат»). One Mutex,
 * one consistent read of the selection ([Session.target]): an owner chat still being made is waited
 * for, an unavailable owner chat is never replaced by a global one, and a new chat keeps what was
 * already chosen in it (temporary, settings, model). The Images and Library screens used to save a
 * plain `Conversation()` of their own, beside this path.
 */
@Singleton
class ConversationCreator @Inject constructor(private val session: Session, private val dao: LumaDao) {
    private val creating = kotlinx.coroutines.sync.Mutex()

    /** The open chat, or a new one; [created] is true when this call made it. */
    data class Result(val conversation: Conversation, val created: Boolean)

    suspend fun ensure(): Result = creating.withLock {
        when (val target = session.target()) {
            is Session.Target.Current -> dao.conversation(target.id)?.let { return@withLock Result(it, false) }
            is Session.Target.Pending -> return@withLock Result(target.chat.await() ?: error("The requested owner chat is unavailable"), false)
            Session.Target.Unavailable -> error("The requested owner chat is unavailable")
            Session.Target.None -> Unit
        }
        val pending = session.pending.value
        val c = Conversation(incognito = pending.incognito, chatConfig = pending.config.toJson(), modelOverride = pending.model)
        dao.save(c)
        session.opened(c)
        Result(c, true)
    }
}
