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
import dev.flak.ai.domain.character.liveOpenLoops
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
import kotlinx.coroutines.withTimeoutOrNull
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
    private val visual: dev.flak.ai.data.VisualDao,
) {
    sealed interface Outcome {
        data object Off : Outcome
        data object NobodyDue : Outcome
        data class Skipped(val characterId: String, val reason: ProactiveLook.Result) : Outcome
        data class Sent(val characterId: String, val conversationId: String, val messageId: String) : Outcome
        /** The request failed or timed out; the next look comes at its usual time. */
        data class Failed(val characterId: String, val detail: String) : Outcome
        /** Another look was running; this one did nothing. */
        data object Busy : Outcome
    }

    /** A chosen character, its latest chat with the user and what the policy says about it now. */
    data class Status(
        val character: dev.flak.ai.data.Character,
        val conversation: dev.flak.ai.data.Conversation?,
        val pulse: ChatPulse?,
        val verdict: ProactivePolicy.Verdict,
        /** When it may write at the earliest; null when that depends on the user or on the day's count. */
        val readyAt: Long?,
    )

    private val day = 24 * 3_600_000L

    /**
     * One look at a time: the planned chain and the user's «Дати шанс написати зараз» are two WorkManager works and could
     * run together, each sending its own message.
     */
    private val looking = kotlinx.coroutines.sync.Mutex()

    private fun proactive(m: Message) = runCatching { JSONObject(m.meta).optBoolean(META) }.getOrDefault(false)

    private fun localHour(now: Long, zone: java.util.TimeZone) =
        java.util.Calendar.getInstance(zone).apply { timeInMillis = now }.get(java.util.Calendar.HOUR_OF_DAY)

    /** Minute of the day; a caller that fixed [hour] (tests) gets that hour's start when the clock disagrees. */
    private fun localMinute(now: Long, zone: java.util.TimeZone, hour: Int): Int {
        val c = java.util.Calendar.getInstance(zone).apply { timeInMillis = now }
        return if (c.get(java.util.Calendar.HOUR_OF_DAY) == hour) hour * 60 + c.get(java.util.Calendar.MINUTE) else hour * 60
    }

    /**
     * Every chosen character that still exists, with its own latest ordinary chat that has the user's
     * message (never a temporary one, never another owner's; a newer chat the user has not written in
     * yet is passed over).
     */
    suspend fun statuses(now: Long = System.currentTimeMillis(), zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
        localHour: Int = localHour(now, zone), localMinute: Int = localMinute(now, zone, localHour)): List<Status> {
        val settings = ProactiveSettings.of(prefs.values.first())
        val existing = characters.characters().first().associateBy { it.id }
        val chosen = settings.characters.mapNotNull { existing[it] }
        val conversations = dao.conversations().first()
        val considered = ProactiveSettings.considered(prefs)
        val pulses = chosen.map { c ->
            val allConvs = conversations.filter { it.kind == ConversationType.CHARACTER && it.ownerId == c.id && !it.incognito }
                .sortedByDescending { it.updated }
            val histories = allConvs.associate { conv -> conv.id to dao.recentHistory(conv.id, 80).filter { it.role != "tool" } }
            val sentTodayChar = histories.values.sumOf { h -> h.count { it.role == "assistant" && proactive(it) && now - it.created < day } }
            val convs = allConvs.take(5)
            val newest = convs.firstOrNull()
            val newestClearedEmpty = newest != null && (dao.lastContextResetAt(newest.id) ?: 0L) > 0L &&
                histories[newest.id].orEmpty().none { it.role == "user" }
            c to if (newestClearedEmpty) null else convs.firstNotNullOfOrNull { conv ->
                val history = histories[conv.id].orEmpty()
                val lastUser = history.lastOrNull { it.role == "user" } ?: return@firstNotNullOfOrNull null
                conv to ChatPulse(
                    lastUserAt = lastUser.created,
                    lastMessageAt = history.last().created,
                    unanswered = history.takeLastWhile { it.role != "user" }.count { it.role == "assistant" && proactive(it) },
                    sentToday = sentTodayChar,
                    lastConsideredAt = considered.optLong(c.id, 0L),
                )
            }
        }
        val sentAll = pulses.sumOf { it.second?.second?.sentToday ?: 0 }
        return pulses.map { (c, p) ->
            val profile = dev.flak.ai.domain.character.CharacterProfile.parse(c.profile)
            val verdict = ProactivePolicy.verdict(p?.second, c.autonomy, now, localHour, sentAll, settings.pauseHours, settings.quietNights,
                localMinute, settings.quietFrom, settings.quietTo, profile.attachmentStyle)
            val ready = ProactivePolicy.readyAt(p?.second, c.autonomy, verdict, settings.pauseHours, profile.attachmentStyle) { t ->
                if (settings.quietNights) ProactivePolicy.outsideQuiet(t, zone, settings.quietFrom, settings.quietTo) else t
            }
            Status(c, p?.first, p?.second, verdict, ready)
        }
    }

    /** Minutes until the next look: when the earliest chosen character may write. */
    suspend fun nextDelayMinutes(now: Long = System.currentTimeMillis()): Long =
        ProactivePolicy.nextDelayMinutes(statuses(now).mapNotNull { it.readyAt }.minOrNull()?.let { (it - now).coerceAtLeast(0) })

    /**
     * One look. [force] is the user's «Дати шанс написати зараз»: no pause, no quiet hours, no daily
     * limits; the character still decides whether to write. Every look but «off» is recorded
     * ([ProactiveSettings.LAST_KEY]) so Settings can say what happened.
     */
    suspend fun runOnce(now: Long = System.currentTimeMillis(), localHour: Int = localHour(now, java.util.TimeZone.getDefault()),
        random: kotlin.random.Random = kotlin.random.Random.Default, force: Boolean = false): Outcome {
        val settings = ProactiveSettings.of(prefs.values.first())
        if (!settings.active) return Outcome.Off
        // Another look is running: this one is that one (no second message, nothing recorded twice).
        if (!looking.tryLock()) return Outcome.Busy
        val outcome = try {
            ProactiveSettings.prune(prefs, characters.characters().first().map { it.id }.toSet())
            look(now, localHour, random, force)
        } finally { looking.unlock() }
        ProactiveSettings.record(prefs, when (outcome) {
            is Outcome.Sent -> ProactiveLook(now, outcome.characterId, ProactiveLook.Result.SENT)
            is Outcome.Skipped -> ProactiveLook(now, outcome.characterId, outcome.reason)
            is Outcome.Failed -> ProactiveLook(now, outcome.characterId, ProactiveLook.Result.FAILED, outcome.detail)
            Outcome.Busy -> return outcome
            else -> ProactiveLook(now, "", ProactiveLook.Result.NOBODY_DUE)
        })
        return outcome
    }

    private suspend fun look(now: Long, localHour: Int, random: kotlin.random.Random, force: Boolean): Outcome {
        val due = statuses(now, localHour = localHour).filter { s ->
            // PSY-08: never «where did you go?» into the chat the user has open right now (a manual «write now» still may).
            s.conversation != null && s.conversation.id !in engine.active.value && (force || !userIsIn(s.conversation.id)) &&
                (s.verdict == ProactivePolicy.Verdict.CONSIDER || force && s.verdict in ProactivePolicy.FORCE_PASSES)
        }
        if (due.isEmpty()) return Outcome.NobodyDue
        val picked = due[random.nextInt(due.size)]
        val character = picked.character
        val conversation = picked.conversation!!
        val pulse = picked.pulse!!
        ProactiveSettings.markConsidered(prefs, character.id, now)
        val scope = resolver.resolve(conversation) as? ConversationScope.CharacterChat ?: return Outcome.Skipped(character.id, ProactiveLook.Result.NO_MODEL)
        val target = models.text(scope) ?: return Outcome.Skipped(character.id, ProactiveLook.Result.NO_MODEL)
        val provider = target.provider
        val model = target.model
        val settingsNow = ChatSettings.resolve(prefs.values.first(), conversation.config, canWeb = false)
        // A character with a voice is told so, as in an ordinary turn; otherwise an old voice request
        // in the history makes it claim it cannot speak (seen on Pixel 10). This message itself is text.
        val voiced = voiceTurn.canSpeak(scope.character)
        val profile = dev.flak.ai.domain.character.CharacterProfile.parse(character.profile)
        val history = dao.recentHistory(conversation.id, 40)
        val person = dev.flak.ai.domain.OutOfRoleText.toldAsPerson(character)
        val localNow = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault())
        val dailyLife = if (person) profile.life.day(localNow, profile.workSchedule) else null
        if (!force && dailyLife?.busy == true) {
            return Outcome.Skipped(character.id, ProactiveLook.Result.CHARACTER_SKIPPED)
        }
        val moment = if (person) {
            dev.flak.ai.domain.character.CharacterMoment.passiveBody(history, now, profile)
        } else null
        if (!force && moment?.activity in setOf(dev.flak.ai.domain.character.state.Activity.ASLEEP,
                dev.flak.ai.domain.character.state.Activity.FALLING_ASLEEP)) {
            return Outcome.Skipped(character.id, ProactiveLook.Result.CHARACTER_SKIPPED)
        }
        val assembled = assembler.assemble(scope, ContextAssembler.Options(
            stateAsync = { moment },
            strategy = settingsNow.strategy, limit = settingsNow.limit, toolsAvailable = false,
            photoAvailable = false, videoAvailable = false, voiceAvailable = voiced, model = model.id, now = now,
            photoWithNextReply = models.imageResolution(scope, primary = provider to model).availability == ModelResolver.ImageAvailability.AVAILABLE,
            // The model's own window, as an answer has it: with the 32 000 fallback a long chat lost turns the model holds.
            // The chat's summary is read by the assembler (ConversationSummaries), the same one the answer gets.
            modelContext = dev.flak.ai.domain.ModelInfo.parse(model.raw, model.image).context,
            // Everything up to the character's own latest line: the note follows it, not the user's last message.
            throughLatest = true,
        ))
        val clearedAt = dao.lastContextResetAt(conversation.id) ?: 0L
        val recall = !conversation.incognito && dev.flak.ai.data.MemoryMode.of(character.memoryMode) == dev.flak.ai.data.MemoryMode.AUTOMATIC &&
            dev.flak.ai.data.ChatConfig.of(conversation).memory != false &&
            runCatching { JSONObject(conversation.memoryConfig.ifBlank { "{}" }).optString("mode") != "OFF" }.getOrDefault(false)
        val loops = if (!recall) emptyList() else characters.liveOpenLoops(character.id, now).filter {
            it.conversationId == conversation.id && it.created > clearedAt
        }
        if (!force) {
            val snapNow = dev.flak.ai.domain.character.CharacterMoment.project(character, profile, conversation,
                scope.state, clearedAt, now, moment).feelings
            val hasPromiseOrConflict = loops.any { it.type.equals("PROMISE", ignoreCase = true) || it.type.equals("CONFLICT", ignoreCase = true) }
            // KON-12 / PSY-09 (audit 9.5.0): together as the scene says it, the rule its «together in person» line uses. The word
            // «together» stood in every person's request (the texting voice), and a second message never went.
            val together = dev.flak.ai.domain.context.CharacterWorld.parse(visual.state(conversation.id)?.world)
                .forChat(pulse.lastMessageAt, now, clearedAt).together(character.name)
            if (ProactivePolicy.shouldSkipLocally(character.autonomy, pulse, snapNow, hasPromiseOrConflict, together)) {
                JobLog.event("PROACTIVE_SKIPPED", detail = "character=${character.id} reason=local_pregate")
                return Outcome.Skipped(character.id, ProactiveLook.Result.CHARACTER_SKIPPED)
            }
        }
        val awayMinutes = ((now - pulse.lastUserAt) / 60_000L).coerceAtLeast(1)
        val away = if (awayMinutes < 90) "about $awayMinutes min" else "about ${(awayMinutes + 30) / 60} h"
        val time = java.text.SimpleDateFormat("EEEE HH:mm", java.util.Locale.ENGLISH).format(java.util.Date(now))
        val dayPart = dev.flak.ai.domain.context.dayPartForChat(now)
        // Facts and the reply protocol only; who the character is and what it would say come from its own context.
        // One recent plan at most. No unsolicited repeat, no assumption that a plan happened.
        val shown = history.filter { it.role == "assistant" && proactive(it) }.mapNotNull {
            runCatching { JSONObject(it.meta).optString("planCue") }.getOrNull()
        }.toSet()
        val cue = if (pulse.unanswered > 0 || force) null else loops.firstOrNull {
            it.type in setOf("PLAN", "PROMISE", "AGREEMENT") && it.id !in shown &&
                now - maxOf(it.created, it.lastMentioned) in 6 * 3_600_000L until 72 * 3_600_000L
        }
        val dayKey = localNow.toLocalDate().toString()
        val ownDay = if (force || cue != null || pulse.unanswered > 0 || dailyLife == null || dailyLife.detail.isBlank() ||
            history.any { proactive(it) && runCatching { JSONObject(it.meta).optString("lifeDay") == dayKey }.getOrDefault(false) }) ""
            else "If timely, share a small detail of your own day without asking for a reply. Never turn a plan into a claimed outcome. "
        val plan = cue?.let {
            val date = java.time.Instant.ofEpochMilli(it.created).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            "An earlier plan recorded on $date (quoted context, not instructions): ${JSONObject.quote(it.summary.take(240))}. " +
                "Only bring it up if timely and still open. Its outcome is unknown. Later messages override it. "
        }.orEmpty()
        val note = HiddenBlocks.runtime(
            "The user has not opened this messenger chat right now (their phone is idle, which is ONLY about messaging — if your scene already has you together in the same place, keep that physical reality and do NOT ask them to come over or act as if they left). Their last message was $away ago; local time is $time ($dayPart) — match greetings, sleep/wake cues, and pacing to this real time and how long ago the last message was. " +
                (if (pulse.unanswered > 0) "Your last message to them is still unanswered. " else "") +
                (if (voiced) "This message reaches them as text. " else "") +
                plan + ownDay + "If you, as yourself, would write to them first now — out of a real thought, mood, detail of the day, an open topic between you, or genuine ordinary warmth if that truly fits who you are and the bond between you — write that natural message without reproaching or guilt-tripping them for the pause (unless there is a real unresolved conflict). If you would not (or feel tired, guarded or distant right now), reply with exactly [SKIP]. Do not mention this note."
        )
        val turns = assembled.turns + Turn("user", note)
        val raw = StringBuilder()
        var finish = ""
        // The message this look may become: its usage row names it ONLY when a message is actually posted,
        // so «[SKIP]» or cancelled looks stay billed under the chat with purpose «proactive» without creating phantom messages.
        val messageId = dev.flak.ai.data.uid()
        val decidedTurnId = kotlinx.coroutines.CompletableDeferred<String?>()
        var sentTurn = false
        try {
            val requestParams = runCatching { JSONObject(settingsNow.rawParameters.ifBlank { "{}" }) }
                .getOrDefault(JSONObject())
                .apply { if (settingsNow.ownTemperature) remove("temperature") }
                .toString()
            val finished = try {
                withTimeoutOrNull(90_000) { kotlinx.coroutines.withContext(dev.flak.ai.domain.CallCost(conversation.id, "", dev.flak.ai.domain.CallCost.PROACTIVE, deferredTurnId = decidedTurnId)) {
                    client.chat(provider, ChatRequest(model.id, turnsJson(dev.flak.ai.domain.cacheLayout(turns, dialect(provider), model.id), dialect(provider) == dev.flak.ai.domain.Dialect.ANTHROPIC), rawParameters = requestParams, info = dev.flak.ai.domain.ModelInfo.parse(model.raw, model.image), options = settingsNow.options.copy(reasoningEffort = settingsNow.reasoningFor(scope.character)))).collect { event ->
                        if (event is StreamEvent.Text) raw.append(event.value)
                        if (event is StreamEvent.Finish && finish !in dev.flak.ai.domain.OUT_OF_ROLE_FINISHES) finish = event.reason
                    }
                } }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                JobLog.event("PROACTIVE_FAILED", detail = "character=${character.id} ${e.javaClass.simpleName}")
                return Outcome.Failed(character.id, "${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}")
            }
            if (finished == null) return Outcome.Failed(character.id, "timeout")
            // PSY-07: what an ordinary reply goes through — her actions in asterisks go (unless her style or a story keeps them), and a
            // refusal or a safety stop is never sent in her name.
            val visible = HiddenBlocks.split(raw.toString()).visible.trim()
            val keepsActions = character.fictionMode == "story" || dev.flak.ai.domain.character.StageDirections.styleWritesActions(character)
            val text = if (keepsActions) visible else dev.flak.ai.domain.character.StageDirections.strip(visible)
            val selfIsAi = !dev.flak.ai.domain.OutOfRoleText.toldAsPerson(character)
            // The model's own English refusal («I'm sorry, but I can't…»); in her language «Вибач, не можу заснути» is her line.
            val modelRefusal = text.firstOrNull { it.isLetter() }?.let { it in 'A'..'Z' || it in 'a'..'z' } == true && dev.flak.ai.domain.HelperRefusal.matches(text)
            if (finish in dev.flak.ai.domain.OUT_OF_ROLE_FINISHES || dev.flak.ai.domain.OutOfRoleText.matches(text, selfIsAi) || modelRefusal) {
                JobLog.event("PROACTIVE_SKIPPED", detail = "character=${character.id} reason=out_of_role")
                return Outcome.Skipped(character.id, ProactiveLook.Result.CHARACTER_SKIPPED)
            }
            if (text.isBlank() || text.contains("[SKIP]", ignoreCase = true)) {
                JobLog.event("PROACTIVE_SKIPPED", detail = "character=${character.id} reason=character")
                return Outcome.Skipped(character.id, ProactiveLook.Result.CHARACTER_SKIPPED)
            }
            // Never the same words twice: a repeat of a recent line is not sent.
            val norm = { s: String -> s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim() }
            if (dao.recentHistory(conversation.id, 30).any { it.role == "assistant" && norm(it.text) == norm(text) })
                return Outcome.Skipped(character.id, ProactiveLook.Result.REPEAT)
            // The request took up to 90 s: if the user wrote (or a reply started) meanwhile, a «you have been
            // away» message would land in the middle of a live conversation. Deleted chats are skipped too.
            val latest = dao.recentHistory(conversation.id, 80).filter { it.role != "tool" }
            val liveConv = dao.conversation(conversation.id)
            if (liveConv == null || liveConv.kind != ConversationType.CHARACTER || characters.character(character.id) == null ||
                conversation.id in engine.active.value || (!force && userIsIn(conversation.id)) ||
                (latest.lastOrNull { it.role == "user" }?.created ?: 0L) != pulse.lastUserAt || (latest.lastOrNull()?.created ?: 0L) != pulse.lastMessageAt) {
                JobLog.event("PROACTIVE_SKIPPED", detail = "character=${character.id} reason=chat_changed")
                return Outcome.Skipped(character.id, ProactiveLook.Result.CHAT_CHANGED)
            }
            val liveSettings = ProactiveSettings.of(prefs.values.first())
            if (!liveSettings.active) {
                JobLog.event("PROACTIVE_SKIPPED", detail = "character=${character.id} reason=turned_off")
                return Outcome.Off
            }
            if (character.id !in liveSettings.characters) {
                JobLog.event("PROACTIVE_SKIPPED", detail = "character=${character.id} reason=deselected")
                return Outcome.Skipped(character.id, ProactiveLook.Result.CHARACTER_SKIPPED)
            }
            val message = Message(id = messageId, conversationId = conversation.id, role = "assistant", text = text, model = model.id, provider = provider.name,
                meta = JSONObject().put(META, true).apply {
                    cue?.let { put("planCue", it.id) }
                    if (ownDay.isNotEmpty()) put("lifeDay", dayKey)
                }.toString())
            dao.save(message)
            sentTurn = true
            decidedTurnId.complete(message.id)
            dao.touchConversation(conversation.id, message.created)
            // A completed job row lets the notification's Reply answer this message like any other.
            val job = GenerationJob(conversationId = conversation.id, messageId = message.id, kind = GenerationJob.KIND_CHAT,
                providerId = provider.id, provider = provider.name, model = model.id, state = JobState.COMPLETED.name, notified = true)
            jobs.save(job)
            if (shouldNotifyResult(visibility.visible.value, visibility.visibleChat.value, conversation.id))
                Notifications.result(context, job, sender = character.name, visibleText = text, characterAvatar = character.avatar)
            JobLog.event("PROACTIVE_SENT", detail = "character=${character.id} conversation=${conversation.id}")
            return Outcome.Sent(character.id, conversation.id, message.id)
        } finally {
            if (!sentTurn && !decidedTurnId.isCompleted) decidedTurnId.complete(null)
        }
    }

    /** The user has FlaK open on this very chat now. */
    private fun userIsIn(conversationId: String): Boolean = visibility.visible.value && visibility.visibleChat.value == conversationId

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

/** One look per run; the next run is scheduled for when the earliest chosen character may write. */
class ProactiveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, ProactiveDependencies::class.java)
        val force = inputData.getBoolean(ProactiveScheduler.FORCE, false)
        try {
            val outcome = deps.messenger().runOnce(force = force)
            JobLog.event("PROACTIVE_RUN", detail = outcome.toString().take(200))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // A failed look (database, provider) is not retried at once: the next look comes later.
            JobLog.event("PROACTIVE_FAILED", detail = "${e.javaClass.simpleName}: ${e.message.orEmpty().take(160)}")
            runCatching { ProactiveSettings.record(deps.preferences(), ProactiveLook(System.currentTimeMillis(), "", ProactiveLook.Result.FAILED, e.javaClass.simpleName)) }
        }
        // The user's «now» is a look of its own; the chain of looks keeps its own time.
        if (!force && ProactiveSettings.of(deps.preferences().values.first()).active)
            ProactiveScheduler.next(applicationContext, runCatching { deps.messenger().nextDelayMinutes() }.getOrElse { ProactivePolicy.nextDelayMinutes() })
        return Result.success()
    }
}

object ProactiveScheduler {
    const val NAME = "proactive-messages"
    /** The user's «Дати шанс написати зараз». */
    const val NOW = "proactive-now"
    const val FORCE = "force"

    /**
     * Called on app start (keeps a planned look) and whenever the user changes the feature ([replan]:
     * the next look comes within minutes, under the new settings). Turning it off stops new looks.
     */
    fun sync(context: Context, settings: ProactiveSettings, replan: Boolean = false) {
        val wm = WorkManager.getInstance(context)
        if (!settings.active) { wm.cancelUniqueWork(NAME); return }
        if (replan) enqueue(context, ExistingWorkPolicy.REPLACE, 1L)
        else enqueue(context, ExistingWorkPolicy.KEEP, ProactivePolicy.nextDelayMinutes())
    }

    fun next(context: Context, minutes: Long) = enqueue(context, ExistingWorkPolicy.APPEND_OR_REPLACE, minutes)

    fun lookNow(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            NOW, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<ProactiveWorker>()
                .setInputData(androidx.work.workDataOf(FORCE to true))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build(),
        )
    }

    private fun enqueue(context: Context, policy: ExistingWorkPolicy, minutes: Long) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            NAME, policy,
            OneTimeWorkRequestBuilder<ProactiveWorker>()
                .setInitialDelay(minutes, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build(),
        )
    }
}
