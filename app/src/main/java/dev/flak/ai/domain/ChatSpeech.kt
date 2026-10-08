package dev.flak.ai.domain

import dev.flak.ai.data.CatalogEntry
import dev.flak.ai.data.ChatConfig
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.ModelRepository
import dev.flak.ai.domain.character.CharacterVoiceMedia
import dev.flak.ai.domain.character.CharacterVoiceSupport
import dev.flak.ai.domain.character.VoiceAsset
import dev.flak.ai.domain.character.VoiceOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * «Аудіо» of a chat (FlaK 3.0, user decision): a provider speech (TTS) model and voice chosen for
 * this chat. «Озвучити» uses it; without one, the system TTS as before. Same synthesis and MP3
 * validation as a character's voice.
 */
@Singleton
class ChatSpeech
@Inject
constructor(
    private val dao: LumaDao,
    private val models: ModelRepository,
    private val media: CharacterVoiceMedia,
) {
    data class Choice(val entry: CatalogEntry, val voice: VoiceOption)

    /** Speech models FlaK can call, each with the voices it publishes. */
    val candidates: Flow<List<Pair<CatalogEntry, List<VoiceOption>>>> =
        models.catalog.map { catalog ->
            val providers = dao.providers().first().associateBy { it.id }
            catalog.mapNotNull { entry ->
                val provider = providers[entry.entity.providerId] ?: return@mapNotNull null
                CharacterVoiceSupport.voices(provider, entry.info).takeIf { it.isNotEmpty() }?.let { entry to it }
            }
        }

    /** The chat's speech model and voice, or null (system TTS) when none is set or it is gone. */
    suspend fun choice(config: ChatConfig): Choice? {
        val ref = config.speechModel ?: return null
        val (entry, voices) = candidates.first().firstOrNull { it.first.ref == ref } ?: return null
        val voice = voices.firstOrNull { it.id == config.speechVoice } ?: voices.first()
        return Choice(entry, voice)
    }

    /** One paid speech call for [text]; the MP3 goes to the cache, never into the chat. */
    suspend fun synthesize(choice: Choice, text: String): VoiceAsset {
        val provider = dao.provider(choice.entry.entity.providerId) ?: error("Provider is gone")
        return media.synthesize(provider, choice.entry.entity.id, choice.voice.id, text.take(MAX_CHARS), preview = true)
    }

    companion object {
        /** Longest text one «Озвучити» sends (speech endpoints cap input; OpenAI-style at 4096). */
        const val MAX_CHARS = 4000
    }
}
