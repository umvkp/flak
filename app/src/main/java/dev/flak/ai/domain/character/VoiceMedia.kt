package dev.flak.ai.domain.character

import android.content.Context
import android.media.MediaMetadataRetriever
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.data.Preferences
import dev.flak.ai.data.MediaModule
import dev.flak.ai.data.MediaModuleDisabled
import dev.flak.ai.network.ProviderClient
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import org.json.JSONObject

data class VoiceAsset(val path: String, val durationMs: Long, val mime: String = "audio/mpeg")

/** Sniffs user-attached music/audio files by container headers, declared MIME, and extension. */
object AudioInput {
    private val KNOWN_EXTS = setOf("mp3", "wav", "m4a", "aac", "ogg", "opus", "flac")

    fun sniff(head: ByteArray, declaredMime: String? = null, name: String? = null): String? {
        if (head.size >= 12 && String(head, 0, 4, Charsets.US_ASCII) == "RIFF" && String(head, 8, 4, Charsets.US_ASCII) == "WAVE") return "audio/wav"
        if (head.size >= 3 && String(head, 0, 3, Charsets.US_ASCII) == "ID3") return "audio/mpeg"
        if (head.size >= 4 && String(head, 0, 4, Charsets.US_ASCII) == "fLaC") return "audio/flac"
        if (head.size >= 4 && String(head, 0, 4, Charsets.US_ASCII) == "OggS") {
            val probe = String(head, 0, minOf(head.size, 64), Charsets.US_ASCII)
            return if (probe.contains("OpusHead")) "audio/opus" else "audio/ogg"
        }
        if (head.size >= 12 && String(head, 4, 4, Charsets.US_ASCII) == "ftyp") {
            val brand = String(head, 8, 4, Charsets.US_ASCII)
            if (brand == "M4A " || brand == "M4B ") return "audio/mp4"
        }
        val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val adtsOrMp3 = head.size >= 2 && head[0] == 0xff.toByte() && (head[1].toInt() and 0xe0) == 0xe0
        if (adtsOrMp3) {
            if (ext == "aac" || declaredMime == "audio/aac") return "audio/aac"
            if (ext == "mp3" || declaredMime in setOf("audio/mpeg", "audio/mp3")) return "audio/mpeg"
        }
        if (declaredMime?.startsWith("audio/") == true) return when (declaredMime) {
            "audio/mp3" -> "audio/mpeg"
            "audio/x-wav" -> "audio/wav"
            "audio/x-m4a", "audio/m4a" -> "audio/mp4"
            "audio/x-flac" -> "audio/flac"
            else -> declaredMime
        }
        if (ext in KNOWN_EXTS) return when (ext) {
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            else -> null
        }
        return null
    }
}

object VoicePayload {
    /** An HTTP 200 with HTML/JSON or arbitrary bytes is never a playable voice message. */
    fun mp3(bytes: ByteArray): Boolean {
        if (bytes.size < 128) return false
        if (bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) return true
        return bytes[0] == 0xff.toByte() && (bytes[1].toInt() and 0xe0) == 0xe0
    }

    /** A RIFF/WAVE file (FlaK wraps raw PCM speech into one). */
    fun wav(bytes: ByteArray): Boolean = bytes.size >= 128 &&
        String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE"

    fun ogg(bytes: ByteArray): Boolean = bytes.size >= 32 &&
        String(bytes, 0, 4, Charsets.US_ASCII) == "OggS"

    fun flac(bytes: ByteArray): Boolean = bytes.size >= 32 &&
        String(bytes, 0, 4, Charsets.US_ASCII) == "fLaC"

    fun m4a(bytes: ByteArray): Boolean = bytes.size >= 12 &&
        String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp" &&
        String(bytes, 8, 4, Charsets.US_ASCII) in setOf("M4A ", "M4B ", "mp41", "isom")

    fun playable(bytes: ByteArray) = mp3(bytes) || wav(bytes) || ogg(bytes) || flac(bytes) || m4a(bytes)

    fun mime(bytes: ByteArray) = when {
        wav(bytes) -> "audio/wav"
        ogg(bytes) -> "audio/ogg"
        flac(bytes) -> "audio/flac"
        m4a(bytes) -> "audio/mp4"
        else -> "audio/mpeg"
    }

    fun extension(mime: String) = when (mime) {
        "audio/wav", "audio/x-wav" -> "wav"
        "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
        "audio/aac" -> "aac"
        "audio/ogg" -> "ogg"
        "audio/opus" -> "opus"
        "audio/flac", "audio/x-flac" -> "flac"
        else -> "mp3"
    }

    /**
     * Raw 16-bit little-endian PCM (OpenRouter `audio/pcm`, Gemini TTS: 24 kHz mono) as a WAV file
     * MediaPlayer can play. [contentType] may carry `rate=` and `channels=`.
     */
    fun wavFromPcm(pcm: ByteArray, contentType: String?): ByteArray {
        fun param(name: String) = contentType?.let { Regex("""(?i)\b$name\s*=\s*(\d+)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val rate = param("rate") ?: 24_000
        val channels = param("channels") ?: 1
        val out = java.nio.ByteBuffer.allocate(44 + pcm.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        out.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate)
            .putInt(rate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
        out.put("data".toByteArray()).putInt(pcm.size).put(pcm)
        return out.array()
    }

    /** Length of a PCM WAV from its `fmt ` and `data` chunks; null for anything else. */
    fun wavDurationMs(bytes: ByteArray): Long? {
        if (!wav(bytes)) return null
        val b = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var at = 12
        var byteRate = 0
        while (at + 8 <= bytes.size) {
            val id = String(bytes, at, 4, Charsets.US_ASCII)
            val size = b.getInt(at + 4)
            if (size < 0) return null
            if (id == "fmt " && at + 16 <= bytes.size) byteRate = b.getInt(at + 16)
            if (id == "data") return if (byteRate > 0) minOf(size.toLong(), (bytes.size - at - 8).toLong()) * 1000 / byteRate else null
            at += 8 + size + (size and 1)
        }
        return null
    }

    /** What the speech endpoint returned, as a playable file's bytes; null when it is not audio. */
    fun normalize(bytes: ByteArray, contentType: String?): ByteArray? = when {
        playable(bytes) -> bytes
        contentType != null && Regex("(?i)audio/(pcm|l16|raw)").containsMatchIn(contentType) && bytes.size >= 128 -> wavFromPcm(bytes, contentType)
        else -> null
    }
}

/** Same synthesis and validation path for persisted messages and explicit Preview. */
@Singleton
class CharacterVoiceMedia @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: ProviderClient,
    private val preferences: Preferences,
) {
    suspend fun synthesize(provider: ProviderEntity, modelId: String, voice: String, spoken: String,
        instructions: String? = null, speed: Double? = null, preview: Boolean = false): VoiceAsset = withContext(Dispatchers.IO) {
        if (!MediaModule.AUDIO.enabled(preferences.values.first())) throw MediaModuleDisabled(MediaModule.AUDIO)
        val speech = client.synthesizeSpeech(provider, modelId, voice, spoken, instructions, speed)
        val bytes = VoicePayload.normalize(speech.bytes, speech.contentType)
            ?: throw IllegalArgumentException("Provider did not return audio (${speech.contentType ?: "no content type"}, ${speech.bytes.size} bytes)")
        val mime = VoicePayload.mime(bytes)
        val folder = File(if (preview) context.cacheDir else context.filesDir, "media").apply { mkdirs() }
        val file = File(folder, "voice-${dev.flak.ai.data.uid()}.${VoicePayload.extension(mime)}")
        val pending = File(folder, ".${file.name}.tmp")
        try {
            pending.writeBytes(bytes)
            // A WAV's length is in its header; an MP3's needs the decoder's metadata.
            val duration = VoicePayload.wavDurationMs(bytes) ?: run {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(pending.absolutePath)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                } finally { retriever.release() }
            }
            require(duration > 0) { "Speech media has no playable duration" }
            check(pending.renameTo(file)) { "Could not commit speech media" }
            VoiceAsset(file.absolutePath, duration, mime)
        } catch (failure: Throwable) {
            pending.delete()
            file.delete()
            throw failure
        }
    }

    fun metadata(asset: VoiceAsset, providerId: String, modelId: String, jobId: String): String =
        JSONObject().put("status", "ready").put("path", asset.path).put("mime", asset.mime)
            .put("durationMs", asset.durationMs).put("providerId", providerId)
            .put("model", modelId).put("jobId", jobId).toString()

    fun playable(raw: String): VoiceAsset? {
        val audio = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (audio.optString("status") != "ready") return null
        val path = audio.optString("path")
        val file = File(path)
        val mediaDir = File(context.filesDir, "media").canonicalFile
        if (path.isBlank() || !file.isFile || runCatching { file.canonicalFile.parentFile != mediaDir }.getOrDefault(true)) return null
        if (audio.optLong("durationMs") <= 0) return null
        if (!runCatching { file.inputStream().use { stream ->
            val header = ByteArray(128)
            val size = stream.read(header)
            size >= 128 && VoicePayload.playable(header)
        } }.getOrDefault(false)) return null
        return VoiceAsset(path, audio.optLong("durationMs"), audio.optString("mime", "audio/mpeg"))
    }

    fun discard(raw: String) {
        val path = runCatching { JSONObject(raw).optString("path") }.getOrDefault("")
        if (path.isBlank()) return
        val file = File(path)
        if (runCatching { file.canonicalFile.parentFile == File(context.filesDir, "media").canonicalFile }.getOrDefault(false)) file.delete()
    }
}
