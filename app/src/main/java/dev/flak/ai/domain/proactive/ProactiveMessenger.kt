package dev.flak.ai.domain.proactive

import dev.flak.ai.domain.reasoningFor
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.flak.ai.data.CharacterDao
import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.GenerationJob
import dev.flak.ai.data.GenerationJobDao
import dev.flak.ai.data.JobState
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.Message
import dev.flak.ai.data.Preferences
import dev.flak.ai.data.config
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatRequest
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.HiddenBlocks
import dev.flak.ai.domain.StreamEvent
import dev.flak.ai.domain.Turn
import dev.flak.ai.domain.background.AppVisibility
import dev.flak.ai.domain.background.JobLog
import dev.flak.ai.domain.background.Notifications
import dev.flak.ai.domain.background.shouldNotifyResult
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.domain.turnsJson
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.dialect
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * «Ініціативні повідомлення» (experimental): a chosen character may write first when the user
 * has been away. Each run gives at most ONE character the chance (ProactivePolicy decides who
 * may), with its full ordinary context: personality, memory, state, relationship, the dialogue
 * and its open topics. The character itself decides whether there is something to say; «[SKIP]»
 * is a valid answer. The message is an ordinary character message in its latest chat, with a
 * notification. One text request per run at most; no tools, no photo, no video, no voice.
 * Memory and state are not written by this turn; the next exchange is extracted as usual.
 */
@Singleton
class ProactiveMessenger
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val dao: LumaDao,
    private val characters: CharacterDao,
    private val prefs: Preferences,
    private val resolver: ConversationResolver,
    private val models: ModelResolver,
    private val assembler: ContextAssembler,
    private val client: ProviderClient,
    private val engine: ChatEngine,
    private val jobs: GenerationJobDao,
    private val visibility: AppVisibility,
    private val voiceTurn: dev.flak.ai.domain.character.CharacterVoiceTurn,
) {
    sealed interface Outcome {
        data object Off : Outcome
        data object NobodyDue : Outcome
        data class Skipped(val characterId: String, val reason: String) : Outcome
        data class Sent(val characterId: String, val conversationId: String, val messageId: String) : Outcome
    }

    private val day = 24 * 3_600_000L

    private fun proactive(m: Message) = runCatching { JSONObject(m.meta).optBoolean(META) }.getOrDefault(false)

    suspend fun runOnce(now: Long = System.currentTimeMillis(), localHour: Int = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY),
        random: kotlin.random.Random = kotlin.random.Random.Default): Outcome {
        val settings = ProactiveSettings.of(prefs.values.first())
        if (!settings.active) return Outcome.Off
        val existing = characters.characters().first().associateBy { it.id }
        ProactiveSettings.prune(prefs, existing.keys)
        val chosen = settings.characters.mapNotNull { existing[it] }
        val conversations = dao.conversations().first()
        val considered = ProactiveSettings.considered(prefs)
        // Each chosen character's own latest ordinary chat: never a temporary one, never another owner's.
        val pulses = chosen.associateWith { c ->
            conversations.filter { it.kind == ConversationType.CHARACTER && it.ownerId == c.id && !it.incognito }.maxByOrNull { it.updated }?.let { conv ->
                val history = dao.recentHistory(conv.id, 80).filter { it.role != "tool" }
                val lastUser = history.lastOrNull { it.role == "user" }
                conv to ChatPulse(
                    lastUserAt = lastUser?.created ?: 0L,
                    lastMessageAt = history.lastOrNull()?.created ?: 0L,
                    unanswered = history.takeLastWhile { it.role != "user" }.count { it.role == "assistant" && proactive(it) },
                    sentToday = history.count { it.role == "assistant" && proactive(it) && now - it.created < day },
                    lastConsideredAt = considered.optLong(c.id, 0L),
                )
            }
        }
        val sentAll = pulses.values.sumOf { it?.second?.sentToday ?: 0 }
        val due = pulses.filter { (c, p) ->
            ProactivePolicy.verdict(p?.second, c.autonomy, now, localHour, sentAll) == ProactivePolicy.Verdict.CONSIDER &&
                p!!.first.id !in engine.active.value
        }
        if (due.isEmpty()) return Outcome.NobodyDue
        val (character, pair) = due.entries.toList()[random.nextInt(due.size)].let { it.key to it.value!! }
        val (conversation, pulse) = pair
        ProactiveSettings.markConsidered(prefs, character.id, now)
        val scope = resolver.resolve(conversation) as? ConversationScope.CharacterChat ?: return Outcome.Skipped(character.id, "not a character chat")
        val target = models.text(scope) ?: return Outcome.Skipped(character.id, "no text model")
        val provider = target.provider
        val model = target.model
        val settingsNow = ChatSettings.resolve(prefs.values.first(), conversation.config, canWeb = false)
        // A character with a voice is told so, as in an ordinary turn; otherwise an old voice request
        // in the history makes it claim it cannot speak (seen on Pixel 10). This message itself is text.
        val voiced = voiceTurn.canSpeak(scope.character)
        val assembled = assembler.assemble(scope, ContextAssembler.Options(
            strategy = settingsNow.strategy, limit = settingsNow.limit, toolsAvailable = false,
            photoAvailable = false, videoAvailable = false, voiceAvailable = voiced, model = model.id, now = now,
        ))
        val away = ((now - pulse.lastUserAt) / 3_600_000L).coerceAtLeast(1)
        val time = java.text.SimpleDateFormat("EEEE HH:mm", java.util.Locale.ENGLISH).format(java.util.Date(now))
        // Facts and the reply protocol only; who the character is and what it would say come from its own context.
        val note = HiddenBlocks.runtime(
            "The user is not in this chat right now. Their last message was about $away h ago; local time is $time. " +
                (if (pulse.unanswered > 0) "Your last message to them is still unanswered. " else "") +
                (if (voiced) "This message reaches them as text. " else "") +
                "If you, as yourself, would write to them first now, write exactly that message. If you would not, reply with exactly [SKIP]. Do not mention this note."
        )
        val turns = assembled.turns + Turn("user", note)
        val raw = StringBuilder()
        // The message this look may become: its usage row names it, so «Деталі відповіді» of a message
        // the character wrote first shows what it cost. A look that ends in [SKIP] keeps its row
        // (it was billed) under the chat with purpose «proactive»; the id then names no message.
        val messageId = dev.flak.ai.data.uid()
        // Recorded per request by the UsageMeter (purpose PROACTIVE), like every other helper request.
        withTimeout(90_000) { kotlinx.coroutines.withContext(dev.flak.ai.domain.CallCost(conversation.id, messageId, dev.flak.ai.domain.CallCost.PROACTIVE)) {
            client.chat(provider, ChatRequest(model.id, turnsJson(dev.flak.ai.domain.cacheLayout(turns, dialect(provider), model.id), dialect(provider) == dev.flak.ai.domain.Dialect.ANTHROPIC), options = settingsNow.options.copy(reasoningEffort = settingsNow.reasoningFor(scope.character)))).collect { event ->
                if (event is StreamEvent.Text) raw.append(event.value)
            }
        } }
        val text = HiddenBlocks.split(raw.toString()).visible.trim()
        if (text.isBlank() || text.contains("[SKIP]", ignoreCase = true)) {
            JobLog.event("PROACTIVE_SKIPPED", detail = "character=${character.id} reason=character")
            return Outcome.Skipped(character.id, "the character chose not to write")
        }
        // Never the same words twice: a repeat of a recent line is not sent.
        val norm = { s: String -> s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim() }
        if (dao.recentHistory(conversation.id, 30).any { it.role == "assistant" && norm(it.text) == norm(text) })
            return Outcome.Skipped(character.id, "repeats a recent message")
        // The request took up to 90 s: if the user wrote (or a reply started) meanwhile, a «you have been
        // away» message would land in the middle of a live conversation. Deleted chats are skipped too.
        val latest = dao.recentHistory(conversation.id, 80).filter { it.role != "tool" }
        if (dao.conversation(conversation.id) == null || conversation.id in engine.active.value ||
            (latest.lastOrNull { it.role == "user" }?.created ?: 0L) != pulse.lastUserAt || (latest.lastOrNull()?.created ?: 0L) != pulse.lastMessageAt) {
            JobLog.event("PROACTIVE_SKIPPED", detail = "character=${character.id} reason=chat_changed")
            return Outcome.Skipped(character.id, "the chat changed while the message was written")
        }
        val message = Message(id = messageId, conversationId = conversation.id, role = "assistant", text = text, model = model.id, provider = provider.name,
            meta = JSONObject().put(META, true).toString())
        dao.save(message)
        dao.touchConversation(conversation.id, message.created)
        // A completed job row lets the notification's Reply answer this message like any other.
        val job = GenerationJob(conversationId = conversation.id, messageId = message.id, kind = GenerationJob.KIND_CHAT,
            providerId = provider.id, provider = provider.name, model = model.id, state = JobState.COMPLETED.name, notified = true)
        jobs.save(job)
        if (shouldNotifyResult(visibility.visible.value, visibility.visibleChat.value, conversation.id))
            Notifications.result(context, job, sender = character.name, visibleText = text, characterAvatar = character.avatar)
        JobLog.event("PROACTIVE_SENT", detail = "character=${character.id} conversation=${conversation.id}")
        return Outcome.Sent(character.id, conversation.id, message.id)
    }

    companion object {
        /** Message meta flag of a message the character wrote first. */
        const val META = "proactive"
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ProactiveDependencies {
    fun messenger(): ProactiveMessenger
    fun preferences(): Preferences
}

/** One look per run; the next run is scheduled at an irregular delay while the feature is on. */
class ProactiveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, ProactiveDependencies::class.java)
        try {
            val outcome = deps.messenger().runOnce()
            JobLog.event("PROACTIVE_RUN", detail = outcome.toString().take(200))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // A failed look (network, provider) is not retried at once: the next look comes later.
            JobLog.event("PROACTIVE_FAILED", detail = "${e.javaClass.simpleName}: ${e.message.orEmpty().take(160)}")
        }
        if (ProactiveSettings.of(deps.preferences().values.first()).active) ProactiveScheduler.next(applicationContext)
        return Result.success()
    }
}

object ProactiveScheduler {
    const val NAME = "proactive-messages"

    /** Called on app start and whenever the setting or the list changes. Turning it off stops new looks. */
    fun sync(context: Context, settings: ProactiveSettings) {
        val wm = WorkManager.getInstance(context)
        if (!settings.active) { wm.cancelUniqueWork(NAME); return }
        enqueue(context, ExistingWorkPolicy.KEEP)
    }

    fun next(context: Context) = enqueue(context, ExistingWorkPolicy.APPEND_OR_REPLACE)

    private fun enqueue(context: Context, policy: ExistingWorkPolicy) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            NAME, policy,
            OneTimeWorkRequestBuilder<ProactiveWorker>()
                .setInitialDelay(ProactivePolicy.nextDelayMinutes(), TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build(),
        )
    }
}
