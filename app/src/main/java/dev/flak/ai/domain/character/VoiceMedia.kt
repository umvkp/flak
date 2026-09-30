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

object VoicePayload {
    /** An HTTP 200 with HTML/JSON or arbitrary bytes is never a playable voice message. */
    fun mp3(bytes: ByteArray): Boolean {
        if (bytes.size < 128) return false
        if (bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) return true
        return bytes[0] == 0xff.toByte() && (bytes[1].toInt() and 0xe0) == 0xe0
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
        val bytes = client.synthesizeSpeech(provider, modelId, voice, spoken, instructions, speed)
        require(VoicePayload.mp3(bytes)) { "Provider did not return MP3 audio" }
        val folder = File(if (preview) context.cacheDir else context.filesDir, "media").apply { mkdirs() }
        val file = File(folder, "voice-${dev.flak.ai.data.uid()}.mp3")
        val pending = File(folder, ".${file.name}.tmp")
        try {
            pending.writeBytes(bytes)
            val retriever = MediaMetadataRetriever()
            val duration = try {
                retriever.setDataSource(pending.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally { retriever.release() }
            require(duration > 0) { "Speech media has no playable duration" }
            check(pending.renameTo(file)) { "Could not commit speech media" }
            VoiceAsset(file.absolutePath, duration)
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
            size >= 128 && VoicePayload.mp3(header)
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
