package dev.flak.ai.ui.chat

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import dev.flak.ai.R
import dev.flak.ai.data.Message
import dev.flak.ai.domain.character.VoicePayload
import dev.flak.ai.ui.components.LocalNotices
import dev.flak.ai.ui.components.MediaSaver
import dev.flak.ai.ui.components.SavedMedia
import dev.flak.ai.ui.components.shareFile
import java.io.File
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * One playing medium at a time in the chat: a voice message pauses the video and the other way
 * round, as in Telegram. The holder that loses is told through its callback.
 */
internal object MediaFocus {
    private var holder: Any? = null
    private var onLose: (() -> Unit)? = null
    /**
     * UIR-05 (audit 9.5.0): the system's audio focus too, so music of another app pauses for a voice message and FlaK's player stops
     * when another app takes the sound. Set by LumaApplication; null in a plain JVM test.
     */
    @Volatile var audio: android.media.AudioManager? = null
    private var request: android.media.AudioFocusRequest? = null

    fun claim(owner: Any, lose: () -> Unit) {
        val previous = synchronized(this) {
            val lost = onLose.takeIf { holder != null && holder !== owner }
            holder = owner
            onLose = lose
            lost
        }
        previous?.invoke()
        audio?.let { manager ->
            val focus = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener { change ->
                    if (change == android.media.AudioManager.AUDIOFOCUS_LOSS || change == android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        val lost = synchronized(this) { onLose.takeIf { holder === owner }?.also { holder = null; onLose = null } }
                        lost?.invoke()
                    }
                }.build()
            synchronized(this) { request?.let { runCatching { manager.abandonAudioFocusRequest(it) } }; request = focus }
            runCatching { manager.requestAudioFocus(focus) }
        }
    }

    fun release(owner: Any) {
        val toAbandon = synchronized(this) {
            if (holder !== owner) return
            holder = null
            onLose = null
            request.also { request = null }
        }
        toAbandon?.let { r -> audio?.let { runCatching { it.abandonAudioFocusRequest(r) } } }
    }
}

/**
 * The single voice-message player of the chat. A new message replaces the one playing; the end of
 * playback returns the card to its start (Telegram); a failure stays on that card until Play again.
 * The speed is kept between messages.
 */
internal class VoicePlayer(private val newPlayer: () -> MediaPlayer = ::MediaPlayer) {
    enum class State { IDLE, LOADING, PLAYING, PAUSED, ERROR }

    var owner by mutableStateOf<String?>(null)
        private set
    var state by mutableStateOf(State.IDLE)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    /** Changes on every seek, so a paused card re-reads its position. */
    var seeks by mutableIntStateOf(0)
        private set
    private var player: MediaPlayer? = null
    private var startAtMs = 0

    /** Position of [id]'s playback, or 0 when another message (or none) is active. */
    @Synchronized fun positionMs(id: String): Int {
        if (owner != id) return 0
        val active = player ?: return startAtMs
        return if (state == State.PLAYING || state == State.PAUSED) runCatching { active.currentPosition }.getOrDefault(startAtMs) else startAtMs
    }

    @Synchronized fun stop(id: String? = null) {
        if (id != null && owner != id) return
        release()
        owner = null
        state = State.IDLE
        startAtMs = 0
        MediaFocus.release(this)
    }

    private fun release() {
        player?.let { active ->
            runCatching { active.stop() }
            runCatching { active.release() }
        }
        player = null
    }

    @Synchronized private fun fail(id: String) {
        if (owner != id) return
        release()
        state = State.ERROR
        MediaFocus.release(this)
    }

    @Synchronized fun play(id: String, path: String, fromMs: Int = 0) {
        stop()
        val next = try { newPlayer() } catch (e: Exception) { owner = id; state = State.ERROR; return }
        owner = id
        player = next
        state = State.LOADING
        startAtMs = fromMs.coerceAtLeast(0)
        try {
            next.setDataSource(path)
            next.setOnCompletionListener { this@VoicePlayer.stop(id) }
            next.setOnErrorListener { _, _, _ -> this@VoicePlayer.fail(id); true }
            next.setOnPreparedListener { prepared -> this@VoicePlayer.prepared(id, prepared) }
            MediaFocus.claim(this) { this@VoicePlayer.pause() }
            next.prepareAsync()
        } catch (e: Exception) {
            fail(id)
        }
    }

    @Synchronized private fun prepared(id: String, prepared: MediaPlayer) {
        if (owner != id || player !== prepared) return
        if (startAtMs > 0) runCatching { prepared.seekTo(startAtMs) }
        begin(prepared)
        state = State.PLAYING
    }

    /** Start, then the speed: setting playback params on a paused player would start it too. */
    private fun begin(active: MediaPlayer) {
        active.start()
        if (speed != 1f) runCatching { active.playbackParams = active.playbackParams.setSpeed(speed) }
    }

    @Synchronized fun pause() {
        val active = player ?: return
        if (state != State.PLAYING) return
        runCatching { active.pause() }
        state = State.PAUSED
    }

    /** Play, pause, resume or try again after a failure — what the round button does. */
    @Synchronized fun toggle(id: String, path: String) {
        if (owner != id) return play(id, path)
        when (state) {
            State.PLAYING -> pause()
            State.PAUSED -> player?.let { active ->
                MediaFocus.claim(this) { this@VoicePlayer.pause() }
                begin(active)
                state = State.PLAYING
            }
            State.ERROR, State.IDLE -> play(id, path)
            State.LOADING -> Unit
        }
    }

    /** A tap or drag on the waveform. On a message that is not playing it starts from there. */
    @Synchronized fun seek(id: String, path: String, fraction: Float, durationMs: Long) {
        val target = (fraction.coerceIn(0f, 1f) * durationMs).toInt()
        if (owner != id || state == State.ERROR || state == State.IDLE) return play(id, path, target)
        startAtMs = target
        seeks++
        if (state == State.PLAYING || state == State.PAUSED) player?.let { runCatching { it.seekTo(target) } }
    }

    /** 1× → 1.5× → 2× → 1×. */
    @Synchronized fun cycleSpeed() {
        speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]
        val active = player ?: return
        if (state == State.PLAYING) runCatching { active.playbackParams = active.playbackParams.setSpeed(speed) }
    }

    companion object {
        val SPEEDS = listOf(1f, 1.5f, 2f)
    }
}

internal val VoicePlayback = VoicePlayer()

/** Release the single player when its chat route is closed or replaced. */
internal fun stopVoicePlayback() = VoicePlayback.stop()

/**
 * Peak-free loudness bars of a clip: the RMS of the samples falling into each of [count] equal time
 * slices, scaled to the loudest slice. Silence stays low; a slice with no samples takes its neighbour's.
 */
internal class WaveformBuckets(private val count: Int, private val durationUs: Long) {
    private val squares = DoubleArray(count)
    private val samples = LongArray(count)

    fun add(timeUs: Long, value: Float) {
        if (durationUs <= 0) return
        val index = ((timeUs.toDouble() / durationUs) * count).toInt().coerceIn(0, count - 1)
        squares[index] += value.toDouble() * value
        samples[index]++
    }

    fun bars(): FloatArray? {
        if (samples.all { it == 0L }) return null
        val rms = FloatArray(count) { if (samples[it] == 0L) -1f else sqrt(squares[it] / samples[it]).toFloat() }
        for (i in rms.indices) if (rms[i] < 0f) rms[i] = (rms.getOrNull(i - 1)?.takeIf { it >= 0f } ?: rms.drop(i).firstOrNull { it >= 0f } ?: 0f)
        val loudest = rms.maxOrNull()?.takeIf { it > 0f } ?: return FloatArray(count) { MIN_BAR }
        return FloatArray(count) { (rms[it] / loudest).coerceIn(MIN_BAR, 1f) }
    }

    companion object {
        const val MIN_BAR = 0.08f
    }
}

/** Real loudness of a stored voice clip, decoded once and kept for the session. */
internal object VoiceWaveform {
    const val BARS = 40
    private val cache = LruCache<String, FloatArray>(32)

    /** Bars for [path], or null when the clip cannot be decoded here (the card then draws a flat line). */
    suspend fun bars(path: String, durationMs: Long): FloatArray? {
        cache.get(path)?.let { return it.takeIf { bars -> bars.isNotEmpty() } }
        val decoded = withContext(Dispatchers.Default) { runCatching { pcmWav(path) ?: decode(path, durationMs) }.getOrNull() }
        cache.put(path, decoded ?: FloatArray(0))
        return decoded
    }

    /**
     * A 16-bit PCM WAV (the user's voice message, VOICE-01; a speech provider's PCM wrapped by FlaK) is read as it is, its
     * samples streamed from the file: no codec, so the bars are there wherever the file is.
     */
    internal fun pcmWav(path: String): FloatArray? {
        java.io.RandomAccessFile(path, "r").use { file ->
            val header = ByteArray(44)
            if (file.read(header) != 44) return null
            val h = java.nio.ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            if (String(header, 0, 4) != "RIFF" || String(header, 8, 4) != "WAVE" || String(header, 36, 4) != "data") return null
            if (h.getShort(20).toInt() != 1 || h.getShort(34).toInt() != 16) return null
            val channels = h.getShort(22).toInt().coerceAtLeast(1)
            val rate = h.getInt(24).coerceAtLeast(1)
            val frames = (file.length() - 44) / (2L * channels)
            if (frames <= 0) return null
            val buckets = WaveformBuckets(BARS, frames * 1_000_000L / rate)
            val chunk = ByteArray(64 * 1024)
            var frame = 0L
            while (true) {
                val n = file.read(chunk)
                if (n <= 0) break
                val shorts = java.nio.ByteBuffer.wrap(chunk, 0, n - n % (2 * channels)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                while (shorts.remaining() >= channels) {
                    buckets.add(frame++ * 1_000_000L / rate, shorts.get() / 32768f)
                    repeat(channels - 1) { shorts.get() }
                }
            }
            return buckets.bars()
        }
    }

    private fun decode(path: String, durationMs: Long): FloatArray? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else durationMs * 1000
            val buckets = WaveformBuckets(BARS, durationUs)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                var output = codec.outputFormat
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var guard = 0
                while (guard++ < 200_000) {
                    if (!inputDone) {
                        val index = codec.dequeueInputBuffer(10_000)
                        if (index >= 0) {
                            val buffer = codec.getInputBuffer(index)!!
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val index = codec.dequeueOutputBuffer(info, 10_000)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) output = codec.outputFormat
                    if (index < 0) continue
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                        val channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        val float = output.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            output.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
                        val ordered = buffer.order(ByteOrder.nativeOrder())
                        if (float) {
                            val values = ordered.asFloatBuffer()
                            var i = 0
                            while (values.hasRemaining()) buckets.add(info.presentationTimeUs + (i++ / channels) * 1_000_000L / rate, values.get())
                        } else {
                            val values = ordered.asShortBuffer()
                            var i = 0
                            while (values.hasRemaining()) buckets.add(info.presentationTimeUs + (i++ / channels) * 1_000_000L / rate, values.get() / 32768f)
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
            return buckets.bars()
        } finally {
            extractor.release()
        }
    }
}

internal fun voiceClock(ms: Long): String = "%d:%02d".format(ms.coerceAtLeast(0) / 60_000, (ms.coerceAtLeast(0) / 1_000) % 60)

internal fun speedLabel(speed: Float): String = if (speed == speed.toInt().toFloat()) "${speed.toInt()}×" else "$speed×"

/** Message id → state of its voice delivery, from the open chat's jobs. */
val LocalVoiceJobs = compositionLocalOf<Map<String, String>> { emptyMap() }

/** What the stored audio of a reply is, read without touching the file. */
internal data class VoiceClip(val path: String, val durationMs: Long, val mime: String = "audio/mpeg") {
    companion object {
        fun of(raw: String): VoiceClip? {
            val audio = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            if (audio.optString("status") != "ready") return null
            val path = audio.optString("path").takeIf { it.isNotBlank() } ?: return null
            val duration = audio.optLong("durationMs").takeIf { it > 0 } ?: return null
            return VoiceClip(path, duration, audio.optString("mime", "audio/mpeg"))
        }
    }
}

/**
 * The voice part of a reply. A card while the voice is made, the player when it is ready, a short
 * notice when it could not be made or the file is gone. The transcript is never repeated inside.
 */
@Composable
internal fun VoiceSection(message: Message, outgoing: Color? = null, onAvailable: (Boolean) -> Unit) {
    val clip = remember(message.audio) { VoiceClip.of(message.audio) }
    val job = LocalVoiceJobs.current[message.id]
    when {
        clip != null -> VoiceCard(message.id, clip, onAvailable, outgoing)
        job == null -> Unit
        !dev.flak.ai.data.JobState.of(job).terminal && job != dev.flak.ai.data.JobState.CANCEL_REQUESTED.name -> VoiceGenerating()
        job == dev.flak.ai.data.JobState.FAILED.name || job == dev.flak.ai.data.JobState.INTERRUPTED.name ->
            VoiceNotice(stringResource(R.string.chat_voice_failed), "voice-failed")
    }
}

@Composable
private fun VoiceGenerating() {
    Row(Modifier.padding(top = 6.dp).testTag("voice-generating"), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.chat_voice_generating), style = MaterialTheme.typography.bodyMedium,
            color = LocalContentColor.current.copy(alpha = 0.8f))
    }
}

@Composable
private fun VoiceNotice(text: String, tag: String) {
    Row(Modifier.padding(top = 6.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = 0.8f))
    }
}

/**
 * [outgoing]: the user's own voice message (VOICE-01), drawn inside the user's bubble the way Telegram and WhatsApp draw one —
 * the round button in the bubble's text colour with its icon in [outgoing] (the bubble's colour), the bars and the time in the
 * bubble's text colour, no card and no menu of its own (the bubble's long press has the message's menu). Drawn on the chat's
 * background outside a bubble, it took the default black text colour: only the button was seen (Pixel 10, 8.0.8, 08:11).
 */
@Composable
private fun VoiceCard(id: String, clip: VoiceClip, onAvailable: (Boolean) -> Unit, outgoing: Color? = null) {
    val context = LocalContext.current
    val file = remember(clip.path) { File(clip.path) }
    // Checked off the main thread: a stored path outside FlaK's media folder or anything but MP3/WAV is never played.
    val valid by produceState<Boolean?>(null, clip.path) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                file.canonicalFile.parentFile == File(context.filesDir, "media").canonicalFile && file.isFile &&
                    file.inputStream().use { stream -> ByteArray(128).let { header -> stream.read(header) == 128 && VoicePayload.playable(header) } }
            }.getOrDefault(false)
        }
    }
    LaunchedEffect(valid) { valid?.let(onAvailable) }
    if (valid == false) return VoiceNotice(stringResource(R.string.chat_voice_unavailable), "voice-unavailable")
    val bars by produceState<FloatArray?>(null, clip.path, valid) {
        if (valid == true) value = VoiceWaveform.bars(clip.path, clip.durationMs)
    }
    val player = VoicePlayback
    val active = player.owner == id
    val state = if (active) player.state else VoicePlayer.State.IDLE
    var position by remember(id) { mutableLongStateOf(0L) }
    LaunchedEffect(active, state, player.seeks) {
        position = player.positionMs(id).toLong()
        while (isActive && active && state == VoicePlayer.State.PLAYING) {
            position = player.positionMs(id).toLong()
            delay(50)
        }
        if (!active) position = 0
    }
    var dragging by remember { mutableStateOf<Float?>(null) }
    val fraction = dragging ?: if (active) (position.toFloat() / clip.durationMs).coerceIn(0f, 1f) else 0f
    val motion = dev.flak.ai.ui.theme.LocalMotion.current
    val animatedProgress by animateFloatAsState(
        fraction,
        animationSpec = if (motion.reduced || dragging != null) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(60),
        label = "voice-progress",
    )
    val shownProgress = dragging ?: animatedProgress
    val scope = rememberCoroutineScope()
    val notices = LocalNotices.current
    val savedText = stringResource(R.string.chat_voice_saved)
    val saveFailedText = stringResource(R.string.chat_voice_save_failed)
    val saving = MediaSaver.progress[file.absolutePath]
    var menu by remember { mutableStateOf(false) }; val openMenu = rememberImeSafeOpener { menu = true }
    val playLabel = stringResource(if (state == VoicePlayer.State.PLAYING) R.string.chat_pause else R.string.chat_play_voice)
    val positionLabel = stringResource(R.string.chat_voice_position)
    val speedDescription = stringResource(R.string.chat_voice_speed, speedLabel(player.speed))
    val primary = if (outgoing != null) LocalContentColor.current else MaterialTheme.colorScheme.primary
    val onButton = outgoing ?: MaterialTheme.colorScheme.onPrimary
    val buttonColor by animateColorAsState(if (state == VoicePlayer.State.ERROR) MaterialTheme.colorScheme.error else primary, animationSpec = motion.quick(), label = "voice-button")
    Surface(
        Modifier.padding(top = if (outgoing != null) 0.dp else 6.dp).widthIn(max = 360.dp).fillMaxWidth().testTag("voice-card"),
        shape = RoundedCornerShape(22.dp),
        color = if (outgoing != null) Color.Transparent else LocalContentColor.current.copy(alpha = 0.06f),
        contentColor = LocalContentColor.current,
    ) {
        Row(Modifier.padding(start = if (outgoing != null) 0.dp else 6.dp, top = 6.dp, bottom = 6.dp, end = if (outgoing != null) 4.dp else 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).background(buttonColor)
                    .clickable(enabled = valid == true && state != VoicePlayer.State.LOADING, onClickLabel = playLabel) { player.toggle(id, clip.path) }
                    .semantics { contentDescription = playLabel; role = Role.Button }
                    .testTag("voice-play"),
                contentAlignment = Alignment.Center,
            ) {
                if (state == VoicePlayer.State.LOADING || valid == null)
                    CircularProgressIndicator(Modifier.size(20.dp), color = onButton, strokeWidth = 2.dp)
                else Icon(if (state == VoicePlayer.State.PLAYING) Icons.Filled.Pause else Icons.Filled.PlayArrow, null,
                    tint = onButton)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                VoiceBars(bars, shownProgress, primary, LocalContentColor.current.copy(alpha = if (outgoing != null) 0.45f else 0.3f),
                    Modifier.fillMaxWidth().height(28.dp).testTag("voice-waveform")
                        .semantics {
                            contentDescription = positionLabel
                            progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                            setProgress { target -> player.seek(id, clip.path, target, clip.durationMs); true }
                        }
                        .pointerInput(id, clip.path) {
                            detectTapGestures { offset -> player.seek(id, clip.path, offset.x / size.width, clip.durationMs) }
                        }
                        .pointerInput(id, clip.path) {
                            detectHorizontalDragGestures(
                                onDragStart = { offset -> dragging = (offset.x / size.width).coerceIn(0f, 1f) },
                                onDragEnd = { dragging?.let { player.seek(id, clip.path, it, clip.durationMs) }; dragging = null },
                                onDragCancel = { dragging = null },
                            ) { change, _ -> dragging = (change.position.x / size.width).coerceIn(0f, 1f) }
                        })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            state == VoicePlayer.State.ERROR -> stringResource(R.string.chat_voice_playback_failed)
                            active || dragging != null -> "${voiceClock((fraction * clip.durationMs).toLong())} / ${voiceClock(clip.durationMs)}"
                            else -> voiceClock(clip.durationMs)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state == VoicePlayer.State.ERROR) MaterialTheme.colorScheme.error else LocalContentColor.current.copy(alpha = 0.7f),
                        modifier = Modifier.testTag("voice-time"),
                    )
                    Spacer(Modifier.weight(1f))
                    if (outgoing == null || active) Surface(
                        onClick = { player.cycleSpeed() },
                        shape = RoundedCornerShape(10.dp),
                        color = LocalContentColor.current.copy(alpha = 0.1f),
                        modifier = Modifier.testTag("voice-speed").semantics { contentDescription = speedDescription },
                    ) {
                        Text(speedLabel(player.speed), Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            if (outgoing == null) Box {
                IconButton(openMenu, Modifier.testTag("voice-menu")) {
                    if (saving != null) CircularProgressIndicator({ saving ?: 0f }, Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Outlined.MoreVert, stringResource(R.string.chat_voice_more))
                }
                dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                    dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.chat_save_voice), {
                            menu = false
                            scope.launch {
                                when (MediaSaver.save(context, file, clip.mime, SavedMedia.AUDIO, "FlaK-${id.take(8)}.${VoicePayload.extension(clip.mime)}")) {
                                    is MediaSaver.Result.Saved -> notices?.post(savedText)
                                    is MediaSaver.Result.Failed -> notices?.post(saveFailedText)
                                    MediaSaver.Result.AlreadyRunning, MediaSaver.Result.Declined -> Unit
                                }
                            }
                        }, Icons.Outlined.Download, modifier = Modifier.testTag("voice-save"), enabled = saving == null && valid == true)
                    dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.common_share), { menu = false; scope.launch { runCatching { shareFile(context, file, clip.mime) } } }, Icons.Outlined.Share, modifier = Modifier.testTag("voice-share"), enabled = valid == true)
                }
            }
        }
    }
}

/** Bars of [bars] (or a flat line without them), the played part in [played]. */
@Composable
private fun VoiceBars(bars: FloatArray?, progress: Float, played: androidx.compose.ui.graphics.Color, rest: androidx.compose.ui.graphics.Color, modifier: Modifier) {
    Canvas(modifier) {
        val count = bars?.size ?: VoiceWaveform.BARS
        val gap = 2.dp.toPx()
        val width = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1f)
        for (i in 0 until count) {
            val level = bars?.get(i) ?: WaveformBuckets.MIN_BAR
            val h = (size.height * level).coerceAtLeast(width)
            val x = i * (width + gap)
            val color = if ((i + 0.5f) / count <= progress) played else rest
            drawRoundRect(color, Offset(x, (size.height - h) / 2), Size(width, h), CornerRadius(width / 2, width / 2))
        }
    }
}
