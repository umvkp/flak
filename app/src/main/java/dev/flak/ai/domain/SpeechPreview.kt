package dev.flak.ai.domain

import android.content.Context
import android.media.MediaPlayer
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.R
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.data.CatalogEntry
import dev.flak.ai.data.LumaDao
import dev.flak.ai.domain.character.CharacterVoiceMedia
import dev.flak.ai.domain.character.VoiceOption
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * «Прослухати» next to a voice in every voice picker (character profile and a chat's «Аудіо»):
 * one short paid sample per model and voice, kept in the cache so listening again costs nothing;
 * one sample plays at a time.
 */
@Singleton
class SpeechPreview
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val dao: LumaDao,
    private val media: CharacterVoiceMedia,
) {
    enum class Phase { PREPARING, PLAYING }

    /** Which voice ("modelRef|voiceId") is being prepared or played, and how far. */
    data class State(val key: String, val phase: Phase)

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()
    private var player: MediaPlayer? = null

    fun key(entry: CatalogEntry, voice: VoiceOption) = entry.ref + "|" + voice.id

    private fun cached(key: String) = File(File(context.cacheDir, "voice-samples").apply { mkdirs() }, "${key.hashCode().toUInt()}.mp3")

    /**
     * Plays the sample of [voice], synthesizing it once; a second tap on the voice that plays stops it.
     * The sample is in the app's language. Failures are returned for the caller to show.
     */
    suspend fun toggle(entry: CatalogEntry, voice: VoiceOption, instructions: String? = null, speed: Double? = null): Result<Unit> {
        val key = key(entry, voice)
        if (_state.value?.key == key) { stop(); return Result.success(Unit) }
        stop()
        _state.value = State(key, Phase.PREPARING)
        return try {
            val file = cached(key + "|" + instructions.orEmpty() + "|" + (speed ?: "") + "|" + AppLanguageSettings.text(context, R.string.voice_sample_text))
            val missing = withContext(kotlinx.coroutines.Dispatchers.IO) { !file.isFile || file.length() == 0L }
            if (missing) {
                val provider = dao.provider(entry.entity.providerId) ?: error("Provider is gone")
                val asset = withContext(CallCost("", "", CallCost.TTS)) {
                    media.synthesize(provider, entry.entity.id, voice.id, AppLanguageSettings.text(context, R.string.voice_sample_text), instructions, speed, preview = true)
                }
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val src = File(asset.path)
                    src.renameTo(file) || src.copyTo(file, overwrite = true).exists()
                    src.delete()
                }
            }
            if (_state.value?.key != key) return Result.success(Unit)
            val p = MediaPlayer()
            player = p
            p.setDataSource(file.absolutePath)
            p.setOnCompletionListener { if (player === it) stop() }
            p.setOnErrorListener { failed, _, _ -> if (player === failed) stop(); true }
            p.setOnPreparedListener { if (player === it) { it.start(); _state.value = State(key, Phase.PLAYING) } }
            p.prepareAsync()
            Result.success(Unit)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (_state.value?.key == key) stop()
            throw cancelled
        } catch (failure: Exception) {
            if (_state.value?.key == key) stop()
            Result.failure(failure)
        }
    }

    fun stop() {
        player?.runCatching { release() }
        player = null
        _state.value = null
    }
}
