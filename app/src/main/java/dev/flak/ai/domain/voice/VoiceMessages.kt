package dev.flak.ai.domain.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * A voice message the user recorded in the composer (VOICE-01; the user, 2026-10-24: «голосові повідомлення: запис у композиторі,
 * надсилання моделі, що чує аудіо, або розпізнавання в текст»). [wav] is what plays in the chat and what a model that hears audio
 * gets; [pcm] the same sound without its header, for the speech recognizer.
 */
data class VoiceRecording(val wav: File, val pcm: File, val durationMs: Long) {
    /** What the user turn keeps in `Message.audio`: played by the chat's voice player, carried by backups. */
    fun audioJson(): String = JSONObject().put("status", "ready").put("path", wav.absolutePath).put("mime", "audio/wav")
        .put("durationMs", durationMs).put("origin", ORIGIN_USER).toString()

    companion object {
        const val ORIGIN_USER = "user"
    }
}

/** 16 kHz mono 16-bit: what speech recognizers and audio-input models take, about 2 MB a minute. */
object VoiceFormat {
    const val RATE = 16_000
    const val BYTES_PER_SECOND = RATE * 2
    /** A voice message stops itself after five minutes. */
    const val MAX_MS = 5 * 60_000L
    /** Less than this is a slip of the finger, not a message. */
    const val MIN_MS = 500L

    /** [pcm] (16-bit little-endian mono at [RATE]) as a WAV file at [wav], streamed: a long recording is never held in memory. */
    fun writeWav(pcm: File, wav: File) {
        val size = pcm.length().coerceAtMost(Int.MAX_VALUE.toLong() - 36).toInt()
        val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + size).put("WAVE".toByteArray())
        header.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(BYTES_PER_SECOND).putShort(2).putShort(16)
        header.put("data".toByteArray()).putInt(size)
        wav.parentFile?.mkdirs()
        wav.outputStream().use { out ->
            out.write(header.array())
            pcm.inputStream().use { it.copyTo(out) }
        }
    }

    fun durationMs(pcm: File): Long = pcm.length() * 1000 / BYTES_PER_SECOND
}

/** The microphone, while the user records one voice message. Needs RECORD_AUDIO, asked for by the screen before [start]. */
class VoiceRecorder(private val context: Context) {
    private val pcm = File(context.cacheDir, "voice-${dev.flak.ai.data.uid()}.pcm")
    @Volatile private var running = false
    /** True when the recording could not be written (no space, no cache folder): it stopped, and nothing can be sent (CVM-07). */
    @Volatile var failed = false
        private set
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    /** False when the microphone could not be opened (no permission, taken by another app). */
    @android.annotation.SuppressLint("MissingPermission")
    fun start(): Boolean {
        val min = AudioRecord.getMinBufferSize(VoiceFormat.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val r = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, VoiceFormat.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 4) }.getOrNull()
        if (r == null || r.state != AudioRecord.STATE_INITIALIZED) { r?.release(); return false }
        runCatching { r.startRecording() }.onFailure { r.release(); return false }
        record = r
        running = true
        thread = Thread({
            val buffer = ByteArray(min)
            val limit = VoiceFormat.MAX_MS * VoiceFormat.BYTES_PER_SECOND / 1000
            // A failed write ended FlaK with an uncaught exception on this thread (CVM-07).
            try {
                pcm.outputStream().use { out ->
                    var written = 0L
                    while (running && written < limit) {
                        val n = r.read(buffer, 0, buffer.size)
                        if (n > 0) { out.write(buffer, 0, n); written += n } else if (n < 0) break
                    }
                }
            } catch (e: java.io.IOException) {
                failed = true
            }
            running = false
        }, "flak-voice").apply { start() }
        return true
    }

    /** Whether it still records (it stops itself at [VoiceFormat.MAX_MS]). */
    val recording: Boolean get() = running

    private fun close() {
        running = false
        thread?.join(2_000)
        record?.let { runCatching { it.stop() }; it.release() }
        record = null
    }

    /** The recording kept in FlaK's media folder; null when it is shorter than [VoiceFormat.MIN_MS]. */
    fun stop(): VoiceRecording? {
        close()
        val duration = VoiceFormat.durationMs(pcm)
        if (duration < VoiceFormat.MIN_MS) { pcm.delete(); return null }
        val wav = File(context.filesDir, "media/voice-${dev.flak.ai.data.uid()}.wav")
        VoiceFormat.writeWav(pcm, wav)
        return VoiceRecording(wav, pcm, duration)
    }

    fun cancel() {
        close()
        pcm.delete()
    }
}

/**
 * The words of a voice message, for a model that does not hear audio (and for the chat's history, summary and memory, which read
 * text). Android's speech recognizer reads the recording itself (API 33: an audio source and a segmented session, so the whole
 * message and not only its first phrase); on an older Android or without a recognizer there are no words.
 */
object VoiceTranscription {
    /** Tests replace it; the app uses the system recognizer. */
    @Volatile var transcriber: suspend (Context, VoiceRecording) -> String? = ::system

    suspend fun transcribe(context: Context, recording: VoiceRecording): String? = runCatching { transcriber(context, recording) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    private suspend fun system(context: Context, recording: VoiceRecording): String? {
        if (android.os.Build.VERSION.SDK_INT < 33 || !recording.pcm.isFile) return null
        return withContext(Dispatchers.Main) {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) return@withContext null
            withTimeoutOrNull(recording.durationMs + 30_000) {
                suspendCancellableCoroutine { done ->
                    val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                    val source = ParcelFileDescriptor.open(recording.pcm, ParcelFileDescriptor.MODE_READ_ONLY)
                    val segments = mutableListOf<String>()
                    fun finish(text: String?) {
                        if (!done.isActive) return
                        runCatching { recognizer.destroy() }
                        runCatching { source.close() }
                        done.resume(text)
                    }
                    fun best(results: Bundle?) = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) = Unit
                        override fun onBeginningOfSpeech() = Unit
                        override fun onRmsChanged(rmsdB: Float) = Unit
                        override fun onBufferReceived(buffer: ByteArray?) = Unit
                        override fun onEndOfSpeech() = Unit
                        override fun onError(error: Int) = finish(segments.joinToString(" ").ifBlank { null })
                        override fun onResults(results: Bundle?) = finish((segments + listOfNotNull(best(results))).joinToString(" "))
                        override fun onPartialResults(partialResults: Bundle?) = Unit
                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                        override fun onSegmentResults(segmentResults: Bundle) { best(segmentResults)?.let { segments += it } }
                        override fun onEndOfSegmentedSession() = finish(segments.joinToString(" "))
                    })
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, java.util.Locale.getDefault().toLanguageTag())
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoiceFormat.RATE)
                        .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                    done.invokeOnCancellation { runCatching { recognizer.destroy() }; runCatching { source.close() } }
                    runCatching { recognizer.startListening(intent) }.onFailure { finish(null) }
                }
            }
        }
    }
}

/** A user turn's own voice message (VOICE-01), from its `Message.audio`; null for a character's voice reply or none. */
fun userVoice(audio: String): Pair<String, Long>? = runCatching { JSONObject(audio.ifBlank { "{}" }) }.getOrNull()
    ?.takeIf { it.optString("origin") == VoiceRecording.ORIGIN_USER && it.optString("path").isNotBlank() }
    ?.let { it.getString("path") to it.optLong("durationMs") }
