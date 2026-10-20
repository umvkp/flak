package dev.flak.ai.domain.room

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

    /** Stop the room's queue and the line being written. */
    fun stop(roomId: String) {
        loops.remove(roomId)?.cancel()
        _talking.update { it - roomId }
        engine.cancel(roomId)
    }

    private fun start(roomId: String, settings: ChatSettings, fromUser: Boolean) {
        loops.remove(roomId)?.cancel()
        _talking.update { it + roomId }
        val job = scope.launch {
            try { run(roomId, settings, fromUser) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { JobLog.warn("ROOM_STOPPED", error = e) }
            finally { if (loops[roomId] === coroutineContext[Job]) { loops.remove(roomId); _talking.update { it - roomId } } }
        }
        loops[roomId] = job
    }

    private suspend fun run(roomId: String, settings: ChatSettings, fromUser: Boolean) {
        val firstRoom = resolver.resolve(roomId) as? ConversationScope.Room ?: return
        val queue = ArrayDeque<String>()
        if (fromUser) dao.recentHistory(roomId, 4).lastOrNull { it.role == "user" }?.let { queue += RoomTurns.tagged(it.text, firstRoom.members) }
        var answered = !fromUser
        var since = 0
        // Who said «[SKIP]» since the last line: she does not get the word again until someone else speaks; all silent — the room waits.
        val silent = mutableSetOf<String>()
        while (kotlin.coroutines.coroutineContext.isActive) {
            val room = resolver.resolve(roomId) as? ConversationScope.Room ?: return
            val setup = room.conversation.config.room ?: return
            val rows = dao.recentHistory(roomId, 40)
            // On its own: only when the room talks by itself, within its limits, after a pause.
            if (answered && queue.isEmpty()) {
                if (!setup.autonomous) return
                val sinceUser = rows.takeLastWhile { it.role != "user" }.count { roomSpeaker(it) != null }
                val lastHour = rows.count { roomSpeaker(it) != null && it.created > System.currentTimeMillis() - 3_600_000 }
                if (sinceUser >= RoomTurns.MAX_AUTONOMOUS || lastHour >= RoomTurns.MAX_PER_HOUR || since >= RoomTurns.MAX_AUTONOMOUS) return
                delay(pause(setup.pace, rows.lastOrNull()?.text?.length ?: 0))
            }
            val speaking = room.members.filter { it.id !in silent }
            if (speaking.isEmpty()) return
            val speaker = queue.removeFirstOrNull() ?: RoomTurns.next(speaking, dao.recentHistory(roomId, 40)) ?: return
            val member = resolver.member(room, speaker) ?: continue
            val target = models.text(member) ?: run { JobLog.event("ROOM_NO_MODEL", detail = "member=$speaker"); null }
            // A member with no model says nothing; the next one gets the word.
            if (target == null) { silent += speaker; continue }
            val job = engine.generate(room.conversation, target.provider, target.model, settings.copy(roomSpeaker = speaker)) ?: return
            job.join()
            since++
            val reply = dao.recentHistory(roomId, 4).lastOrNull { it.role == "assistant" && roomSpeaker(it)?.first == speaker } ?: return
            when {
                reply.status == GenerationState.Cancelled.name || reply.status == GenerationState.Failed.name -> return
                // Nothing to add: no line is left, and the user's line still gets an answer from someone else.
                RoomTurns.skipped(HiddenBlocks.visible(reply.text)) && reply.images == "[]" -> { dao.delete(reply); silent += speaker }
                else -> {
                    answered = true
                    silent.clear()
                    if (setup.learning) learning.afterLine(room, target.provider, target.model)
                }
            }
        }
    }
}
