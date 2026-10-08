package dev.flak.ai.ui.chat

import android.media.MediaPlayer
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Playback of one stored video. One MediaPlayer for the card and its full-screen view: switching
 * moves only the surface, so position, speed, sound and loop stay as they are. Replay and loop seek
 * the local file; nothing is generated or downloaded again.
 */
internal class VideoController(private val path: String, private val newPlayer: () -> MediaPlayer = ::MediaPlayer) {
    enum class State { IDLE, PREPARING, READY, PLAYING, PAUSED, ENDED, ERROR }

    var state by mutableStateOf(State.IDLE)
        private set
    var durationMs by mutableIntStateOf(0)
        private set
    var videoWidth by mutableIntStateOf(0)
        private set
    var videoHeight by mutableIntStateOf(0)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var muted by mutableStateOf(false)
        private set
    var loop by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
        private set
    /** Changes on every seek, so a paused view re-reads the position. */
    var seeks by mutableIntStateOf(0)
        private set

    /** How many players this controller made: replay and loop must not make another. */
    var created = 0
        private set
    private var player: MediaPlayer? = null
    private var pendingPositionMs = 0
    /**
     * A seek not yet completed: the player still reports the old position until then, so quick
     * double taps (+10, +10) would add up from the stale value.
     */
    private var seekPending = false
    /** Last position read from a working player: after an error the player can no longer say. */
    private var lastPositionMs = 0
    private var playWhenReady = false
    /** Speed held by a long press; restored on release. */
    private var heldFrom: Float? = null
    private val surfaces = LinkedHashMap<Any, Surface>()

    val playing get() = state == State.PLAYING

    @Synchronized fun positionMs(): Int {
        val active = player
        return when {
            state == State.ENDED -> durationMs
            seekPending -> pendingPositionMs
            active != null && state in setOf(State.READY, State.PLAYING, State.PAUSED) ->
                runCatching { active.currentPosition }.getOrDefault(pendingPositionMs).also { lastPositionMs = it }
            else -> pendingPositionMs
        }
    }

    /** Prepare (once) and start; at the end it starts again from the beginning. */
    @Synchronized fun play() {
        when (state) {
            State.IDLE, State.ERROR -> { playWhenReady = true; prepare() }
            State.PREPARING -> playWhenReady = true
            State.ENDED -> replay()
            State.READY, State.PAUSED -> begin()
            State.PLAYING -> Unit
        }
    }

    @Synchronized fun pause() {
        playWhenReady = false
        val active = player ?: return
        if (state != State.PLAYING) return
        runCatching { active.pause() }
        if (!seekPending) pendingPositionMs = runCatching { active.currentPosition }.getOrDefault(pendingPositionMs)
        state = State.PAUSED
        MediaFocus.release(this)
    }

    @Synchronized fun toggle() = if (state == State.PLAYING || (state == State.PREPARING && playWhenReady)) pause() else play()

    /** From the start of the same file, with the same player. */
    @Synchronized fun replay() {
        val active = player
        if (active == null || state == State.ERROR || state == State.IDLE || state == State.PREPARING) {
            pendingPositionMs = 0
            playWhenReady = true
            if (state != State.PREPARING) prepare()
            return
        }
        seekPlayer(active, 0)
        seeks++
        begin()
    }

    private fun seekPlayer(active: MediaPlayer, ms: Int) {
        pendingPositionMs = ms
        seekPending = runCatching { active.seekTo(ms) }.isSuccess
    }

    @Synchronized fun seekTo(ms: Int) {
        val target = if (durationMs > 0) ms.coerceIn(0, durationMs) else ms.coerceAtLeast(0)
        pendingPositionMs = target
        seeks++
        val active = player ?: return
        if (state == State.ENDED) state = State.PAUSED
        if (state in setOf(State.READY, State.PLAYING, State.PAUSED)) seekPlayer(active, target)
    }

    /** Double tap: ±10 s, kept inside the clip. */
    @Synchronized fun seekBy(deltaMs: Int) = seekTo(positionMs() + deltaMs)

    @Synchronized fun changeSpeed(value: Float) {
        heldFrom = null
        speed = value
        applySpeed()
    }

    /** Hold for 2×: the chosen speed returns on release. */
    @Synchronized fun holdFast(on: Boolean) {
        if (on) {
            if (heldFrom == null) heldFrom = speed
            speed = FAST
        } else {
            speed = heldFrom ?: return
            heldFrom = null
        }
        applySpeed()
    }

    val holdingFast get() = heldFrom != null

    @Synchronized fun changeMuted(value: Boolean) {
        muted = value
        player?.let { runCatching { it.setVolume(if (value) 0f else 1f, if (value) 0f else 1f) } }
    }

    @Synchronized fun changeLoop(value: Boolean) {
        loop = value
    }

    /** The surface shown last wins; when it goes, the previous one (the card) shows the video again. */
    @Synchronized fun attach(owner: Any, surface: Surface) {
        surfaces.remove(owner)
        surfaces[owner] = surface
        applySurface()
    }

    @Synchronized fun detach(owner: Any) {
        if (surfaces.remove(owner) != null) applySurface()
    }

    private fun applySurface() {
        val active = player ?: return
        runCatching { active.setSurface(surfaces.values.lastOrNull()) }
        // A paused player draws nothing on a new surface until a frame is decoded again.
        if (state == State.PAUSED || state == State.READY) seekPlayer(active, positionMs())
    }

    /** Settings and position carried over from an earlier controller of the same file (rotation). */
    @Synchronized fun restore(saved: VideoResume) {
        speed = saved.speed
        muted = saved.muted
        loop = saved.loop
        pendingPositionMs = saved.positionMs
        if (saved.durationMs > 0) durationMs = saved.durationMs
        if (saved.playing) play()
    }

    @Synchronized fun snapshot(playing: Boolean = this.playing) =
        VideoResume(positionMs(), speed, muted, loop, playing, durationMs)

    @Synchronized fun release() {
        dropPlayer()
        if (state != State.ERROR) state = State.IDLE
        playWhenReady = false
    }

    private fun dropPlayer() {
        MediaFocus.release(this)
        player?.let { active ->
            runCatching { active.stop() }
            runCatching { active.release() }
        }
        player = null
        buffering = false
        seekPending = false
    }

    /** After an error: a new player from where it stopped. */
    @Synchronized fun retry() {
        release()
        state = State.IDLE
        play()
    }

    private fun prepare() {
        dropPlayer()
        val next = try { newPlayer().also { created++ } } catch (e: Exception) { state = State.ERROR; return }
        player = next
        state = State.PREPARING
        try {
            next.setDataSource(path)
            next.setOnPreparedListener { prepared -> this@VideoController.prepared(prepared) }
            next.setOnCompletionListener { done -> this@VideoController.completed(done) }
            next.setOnErrorListener { failed, _, _ -> this@VideoController.failed(failed); true }
            next.setOnInfoListener { source, what, _ -> this@VideoController.info(source, what); false }
            next.setOnVideoSizeChangedListener { source, w, h -> this@VideoController.sized(source, w, h) }
            next.setOnSeekCompleteListener { source -> this@VideoController.seekDone(source) }
            surfaces.values.lastOrNull()?.let { runCatching { next.setSurface(it) } }
            next.prepareAsync()
        } catch (e: Exception) {
            failed(next)
        }
    }

    @Synchronized private fun prepared(prepared: MediaPlayer) {
        if (player !== prepared) return
        durationMs = prepared.duration.coerceAtLeast(0)
        if (prepared.videoWidth > 0 && prepared.videoHeight > 0) {
            videoWidth = prepared.videoWidth
            videoHeight = prepared.videoHeight
        }
        if (muted) runCatching { prepared.setVolume(0f, 0f) }
        state = State.READY
        if (pendingPositionMs in 1 until durationMs) seekPlayer(prepared, pendingPositionMs) else pendingPositionMs = 0
        if (playWhenReady) begin()
    }

    @Synchronized private fun completed(done: MediaPlayer) {
        if (player !== done) return
        if (loop) {
            seekPlayer(done, 0)
            seeks++
            begin()
            return
        }
        heldFrom?.let { speed = it; heldFrom = null }
        pendingPositionMs = durationMs
        state = State.ENDED
        MediaFocus.release(this)
    }

    @Synchronized private fun failed(source: MediaPlayer) {
        if (player !== source) return
        pendingPositionMs = (if (seekPending) pendingPositionMs else lastPositionMs).coerceAtLeast(0)
        runCatching { source.release() }
        player = null
        buffering = false
        state = State.ERROR
        MediaFocus.release(this)
    }

    @Synchronized private fun seekDone(source: MediaPlayer) {
        if (player === source) seekPending = false
    }

    @Synchronized private fun info(source: MediaPlayer, what: Int) {
        if (player !== source) return
        when (what) {
            MediaPlayer.MEDIA_INFO_BUFFERING_START -> buffering = true
            MediaPlayer.MEDIA_INFO_BUFFERING_END -> buffering = false
        }
    }

    @Synchronized private fun sized(source: MediaPlayer, w: Int, h: Int) {
        if (player !== source || w <= 0 || h <= 0) return
        videoWidth = w
        videoHeight = h
    }

    /** Start, then the speed: setting playback params on a paused player starts it as well. */
    private fun begin() {
        val active = player ?: return
        playWhenReady = false
        MediaFocus.claim(this) { this@VideoController.pause() }
        runCatching { active.start() }
        state = State.PLAYING
        applySpeed()
    }

    private fun applySpeed() {
        val active = player ?: return
        if (state != State.PLAYING) return
        runCatching { active.playbackParams = active.playbackParams.setSpeed(speed) }
    }

    companion object {
        const val SKIP_MS = 10_000
        const val FAST = 2f
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
    }
}

/** What a card keeps across rotation (the activity is recreated, the controller is not). */
internal data class VideoResume(val positionMs: Int, val speed: Float, val muted: Boolean, val loop: Boolean, val playing: Boolean, val durationMs: Int = 0)

/** Path → the last state of its player, for the next card of the same file. */
internal object VideoResumeStore {
    private val saved = object : LinkedHashMap<String, VideoResume>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VideoResume>?) = size > 32
    }

    @Synchronized fun put(path: String, value: VideoResume) { saved[path] = value }

    /** The state, once: a later card of the same file does not start playing on its own again. */
    @Synchronized fun take(path: String): VideoResume? = saved[path]?.also { saved[path] = it.copy(playing = false) }
}
