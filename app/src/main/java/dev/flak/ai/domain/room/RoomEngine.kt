package dev.flak.ai.domain.room

import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.config
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.domain.HiddenBlocks
import dev.flak.ai.domain.background.JobLog
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.domain.roomSpeaker
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * A shared chat's turns (ROOM-02, docs/CHARACTER_ROOM_DESIGN.md § 1, § 3): one queue a room, one member a turn, each turn an
 * ordinary character turn of [ChatEngine] on the room's conversation ([ChatSettings.roomSpeaker]) with that member's own model.
 * After the user writes, the members they tag answer in order, else one; then, when the room talks on its own, a member speaks
 * after a natural pause — at most [RoomTurns.MAX_AUTONOMOUS] lines without the user and [RoomTurns.MAX_PER_HOUR] an hour, and
 * never in the background beyond this process (no WorkManager in the first version).
 */
@Singleton
class RoomEngine
@Inject
constructor(
    private val engine: ChatEngine,
    private val dao: LumaDao,
    private val resolver: ConversationResolver,
    private val models: ModelResolver,
    private val learning: RoomLearning,
    private val visibility: dev.flak.ai.domain.background.AppVisibility,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val loops = ConcurrentHashMap<String, Job>()

    /** How long the room waits before a member speaks on her own ([RoomTurns.pause]); tests make it short. */
    internal var pause: (String, Int) -> Long = { pace, length -> RoomTurns.pause(pace, length) }

    /** Rooms whose queue runs now: the screen shows pause, not play. */
    private val _talking = MutableStateFlow<Set<String>>(emptySet())
    val talking: StateFlow<Set<String>> = _talking

    /** The user wrote in [roomId]: whom they tag answer in turn, else one member; then the room goes on if it talks on its own. */
    fun userSpoke(roomId: String, settings: ChatSettings) = start(roomId, settings, fromUser = true)

    /** The room talks on its own again (the user pressed play), from where it stopped. */
    fun resume(roomId: String, settings: ChatSettings) = start(roomId, settings, fromUser = false)

    /**
     * «Повторити» or «Згенерувати знову» on the room's last line (ROOM-14): that line only is written again, by the member who
     * wrote it; every other line stays. A user's line nobody answered yet is answered as when it was sent. Before, the room
     * deleted every line after the user's last one and answered it again — in a room that talks on its own, everything the
     * members said since the user last wrote (the user, 2026-10-21: «Після натискання «Повторити» весь чат очистився»).
     */
    fun retry(roomId: String, settings: ChatSettings) {
        loops.remove(roomId)?.cancel()
        _talking.update { it + roomId }
        lateinit var job: Job
        job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                engine.active.first { roomId !in it }
                val last = dao.recentHistory(roomId, 1).lastOrNull() ?: return@launch
                val speaker = roomSpeaker(last)?.first
                if (speaker != null) dao.delete(last)
                run(roomId, settings, fromUser = speaker == null, first = speaker)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { JobLog.warn("ROOM_STOPPED", error = e) }
            finally { if (loops.remove(roomId, job)) _talking.update { it - roomId } }
        }
        loops[roomId] = job
        job.start()
    }

    /** Stop the room's queue and the line being written. */
    fun stop(roomId: String) {
        loops.remove(roomId)?.cancel()
        _talking.update { it - roomId }
        engine.cancel(roomId)
        // A line stopped before a word of it came was never sent: no empty bubble with «Міркування зупинено» stays (ROOM-12).
        scope.launch { engine.active.first { roomId !in it }; dropUnsent(roomId) }
    }

    /** Members' lines stopped with nothing written: as in a messenger, an unsent message is not there. */
    private suspend fun dropUnsent(roomId: String) =
        dao.recentHistory(roomId, 40).filter { m -> m.role == "assistant" && roomSpeaker(m) != null && m.status == GenerationState.Cancelled.name &&
            HiddenBlocks.visible(m.text).isBlank() && m.images == "[]" }.forEach { dao.delete(it) }

    private fun start(roomId: String, settings: ChatSettings, fromUser: Boolean) {
        loops.remove(roomId)?.cancel()
        _talking.update { it + roomId }
        lateinit var job: Job
        job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try { run(roomId, settings, fromUser) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { JobLog.warn("ROOM_STOPPED", error = e) }
            finally { if (loops.remove(roomId, job)) _talking.update { it - roomId } }
        }
        loops[roomId] = job
        job.start()
    }

    /** Chance in who joins in and whether the room goes on ([RoomTurns]); tests fix it. */
    internal var random: kotlin.random.Random = kotlin.random.Random.Default

    /** How many lines the room says on its own without the user ([RoomTurns.MAX_AUTONOMOUS]); tests make it short. */
    internal var maxAutonomous: Int = RoomTurns.MAX_AUTONOMOUS

    /** [first]: the member who speaks first, before the room's own choice (a line written again, [retry]). */
    private suspend fun run(roomId: String, settings: ChatSettings, fromUser: Boolean, first: String? = null) {
        // A line being written when the user spoke is finished first: she was typing before them. It is never cut (the user's
        // Send stopped it — «Генерацію зупинено») and never left alone (a second turn could not start, and the user's line went
        // unanswered: Pixel 10 rc.16, ROOM-10).
        engine.active.first { roomId !in it }
        dropUnsent(roomId)
        val queue = ArrayDeque<String>(listOfNotNull(first))
        // The user's line whose answers are planned; members who said [SKIP] (or have no model) since the last line.
        var plannedFor = ""
        var since = 0
        val silent = mutableSetOf<String>()
        while (kotlin.coroutines.coroutineContext.isActive) {
            val room = resolver.resolve(roomId) as? ConversationScope.Room ?: return
            val setup = room.conversation.config.room ?: return
            val rows = RoomTurns.lines(dao.recentHistory(roomId, 40))
            val last = rows.lastOrNull() ?: return
            val lastHour = rows.count { roomSpeaker(it) != null && it.created > System.currentTimeMillis() - 3_600_000 }
            if (lastHour >= RoomTurns.MAX_PER_HOUR) return
            var waited = false
            if (queue.isEmpty()) {
                val speaking = room.members.filter { it.id !in silent }
                when {
                    // The user's line: whom it names, everyone it speaks to, or the one it answers (ROOM-09).
                    last.role == "user" && last.id != plannedFor -> { plannedFor = last.id; queue += RoomTurns.answerUser(last, rows, room.members, random) }
                    // All its answers said [SKIP]: someone else still answers the user; nobody left — the room waits.
                    last.role == "user" -> queue += RoomTurns.next(speaking, rows, random) ?: return
                    else -> {
                        val streak = rows.takeLastWhile { it.role != "user" }.count { roomSpeaker(it) != null }
                        if (streak >= (if (setup.autonomous) maxAutonomous else RoomTurns.MAX_ANSWERS)) return
                        val asked = RoomTurns.asked(last, room.members, rows)?.takeIf { it !in silent }
                        when {
                            // Asked by name, she answers, as anyone in a group chat would.
                            asked != null -> queue += asked
                            // On its own they go on, after a pause (longer after a question to the user); else the room waits.
                            setup.autonomous -> {
                                delay(pause(setup.pace, last.text.length) * RoomTurns.patience(last, room.members, rows)); waited = true
                                queue += RoomTurns.next(speaking, rows, random) ?: return
                            }
                            else -> return
                        }
                    }
                }
            }
            val speaker = queue.removeFirstOrNull() ?: return
            // Never twice in a row, never one who has nothing to add: she is left out until someone speaks, so no pick repeats.
            if (speaker in silent || roomSpeaker(last)?.first == speaker) { silent += speaker; continue }
            // A second answer to the same line comes once the first one can be read (ROOM-15).
            if (!waited && last.role != "user") delay(pause(setup.pace, last.text.length))
            val member = resolver.member(room, speaker)
            if (member == null) { silent += speaker; continue }
            // She speaks with the model she talks to the user with: a character chat holds its own model (chooseModel), and her
            // profile's is often blank — the room fell to the app's default, so nobody answered or every member spoke one model
            // (Pixel 10 rc.16: both DeepSeek, Character 2's chat is another model; ROOM-08).
            val ownChat = dao.ownerConversations(ConversationType.CHARACTER.name, speaker).filter { !it.incognito }.maxByOrNull { it.updated }
            val target = ownChat?.let { models.text(resolver.resolve(it)) } ?: models.text(member)
                ?: run { JobLog.event("ROOM_NO_MODEL", detail = "member=$speaker"); null }
            // A member with no model says nothing; the next one gets the word.
            if (target == null) { silent += speaker; continue }
            // ROOM-16: a line starts while FlaK is on screen. Minimized between two lines, the next one started from the background,
            // where Android lets no foreground service start and cuts the network: «Unable to resolve host», «connection abort», six
            // lines in a row (Pixel 10, 7.0.2, 09:41–09:52), paid for while nobody read them. A line being written finishes (its job
            // keeps the service); the room goes on when the user is back.
            if (!visibility.visible.value) { JobLog.event("ROOM_WAITS_FOR_SCREEN", detail = "room=$roomId"); visibility.visible.first { it } }
            // The tap starts only the first answer to the user; every later line starts now (its time to the first word).
            val answerId = dev.flak.ai.data.uid()
            val turnSettings = settings.copy(roomSpeaker = speaker, answerId = answerId, requestedAt = if (fromUser && since == 0) settings.requestedAt else System.currentTimeMillis())
            val job = engine.generate(room.conversation, target.provider, target.model, turnSettings) ?: return
            job.join()
            since++
            val written = dao.message(answerId) ?: return
            // Her own message only: her name before it, or a line she wrote for another member, is not hers (ROOM-11).
            val reply = RoomTurns.ownLine(written.text, member.character, room.members).let { own ->
                if (own == written.text || written.status != GenerationState.Completed.name) written
                else written.copy(text = own).also { dao.save(it) }
            }
            when {
                // The user stopped the room.
                reply.status == GenerationState.Cancelled.name -> return
                // Her provider failed: the failed line stays with its retry, the others still answer.
                reply.status == GenerationState.Failed.name -> silent += speaker
                // Nothing to add: no line is left, and the user's line still gets an answer from someone else.
                RoomTurns.skipped(HiddenBlocks.visible(reply.text)) && reply.images == "[]" -> { dao.delete(reply); silent += speaker }
                else -> {
                    silent.clear()
                    if (setup.learning) learning.afterLine(room, target.provider, target.model)
                }
            }
        }
    }
}
