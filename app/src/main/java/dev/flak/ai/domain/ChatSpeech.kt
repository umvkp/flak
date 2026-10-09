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
    /** «Прослухати» in every voice picker. */
    val preview: SpeechPreview,
    private val preferences: dev.flak.ai.data.Preferences,
) {
    /** Recently chosen voices ("modelRef|voiceId", newest first), shared by every voice picker. */
    val recent: Flow<List<String>> = preferences.values.map { values ->
        runCatching { org.json.JSONArray(values[RECENT_KEY].orEmpty().ifBlank { "[]" }) }.getOrDefault(org.json.JSONArray())
            .let { a -> (0 until a.length()).map { a.getString(it) } }
    }

    suspend fun remember(entry: CatalogEntry, voice: VoiceOption) {
        val key = entry.ref + "|" + voice.id
        val list = (listOf(key) + recent.first().filter { it != key }).take(RECENT_MAX)
        preferences.set(RECENT_KEY, org.json.JSONArray(list).toString())
    }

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

    /** What «Озвучити» of a chat speaks with, and where that choice came from. */
    sealed interface Resolved {
        /** [fromCharacter]: the chat has no voice of its own, so the character's profile voice is used. */
        data class Ready(val choice: Choice, val fromCharacter: Boolean) : Resolved
        /** A voice was chosen but the catalog no longer has it: never replaced by another voice. */
        data class Unavailable(val model: String, val voice: String) : Resolved
        data object System : Resolved
    }

    /**
     * One source per chat: the chat's own «Аудіо» choice; without one, in a character chat, the
     * voice in the character's profile ([characterVoice] = Character.voiceConfig); otherwise the
     * system voice. A voice that is no longer published is reported, never swapped for the
     * model's first voice: that silent swap showed and spoke «DE DE Klaus» for a character whose
     * profile named another voice, and changed with every catalog refresh.
     */
    suspend fun resolve(config: ChatConfig, characterVoice: String? = null): Resolved {
        val all = candidates.first()
        config.speechModel?.let { ref ->
            val (entry, voices) = all.firstOrNull { it.first.ref == ref } ?: return Resolved.Unavailable(ref, config.speechVoice.orEmpty())
            val voice = voices.firstOrNull { it.id == config.speechVoice } ?: return Resolved.Unavailable(entry.entity.name, config.speechVoice.orEmpty())
            return Resolved.Ready(Choice(entry, voice), fromCharacter = false)
        }
        val profile = characterVoice?.takeIf { it.isNotBlank() }?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return Resolved.System
        val ref = "${profile.optString("providerId")}|${profile.optString("modelId")}"
        if (profile.optString("providerId").isBlank() || profile.optString("modelId").isBlank()) return Resolved.System
        val (entry, voices) = all.firstOrNull { it.first.ref == ref } ?: return Resolved.Unavailable(ref, profile.optString("voice"))
        val voice = voices.firstOrNull { it.id == profile.optString("voice") } ?: return Resolved.Unavailable(entry.entity.name, profile.optString("voice"))
        return Resolved.Ready(Choice(entry, voice), fromCharacter = true)
    }

    /** The voice «Озвучити» uses, or null (system TTS / unavailable): see [resolve]. */
    suspend fun choice(config: ChatConfig, characterVoice: String? = null): Choice? = (resolve(config, characterVoice) as? Resolved.Ready)?.choice

    /** One paid speech call for [text]; the MP3 goes to the cache, never into the chat. */
    suspend fun synthesize(choice: Choice, text: String): VoiceAsset {
        val provider = dao.provider(choice.entry.entity.providerId) ?: error("Provider is gone")
        return media.synthesize(provider, choice.entry.entity.id, choice.voice.id, text.take(MAX_CHARS), preview = true)
    }

    /** A clip kept in the chat («Створити аудіо»): stored with the media, not in the cache. */
    suspend fun create(choice: Choice, text: String): VoiceAsset {
        val provider = dao.provider(choice.entry.entity.providerId) ?: error("Provider is gone")
        return media.synthesize(provider, choice.entry.entity.id, choice.voice.id, text.take(MAX_CHARS))
    }

    fun metadata(asset: VoiceAsset, providerId: String, modelId: String, jobId: String) = media.metadata(asset, providerId, modelId, jobId)

    companion object {
        const val RECENT_KEY = "speechRecent"
        const val RECENT_MAX = 6
        /** Longest text one «Озвучити» sends (speech endpoints cap input; OpenAI-style at 4096). */
        const val MAX_CHARS = 4000
    }
}
