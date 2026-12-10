package dev.flak.ai.domain.character

import androidx.room.withTransaction
import dev.flak.ai.data.*
import dev.flak.ai.domain.StreamEvent
import dev.flak.ai.network.ProviderClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Opt-in voice delivery for an already finalized Character transcript. It uses the existing turn. */
/** How long the «voice or text» decision may take before her reply goes as text (ENG-07). */
const val VOICE_DECISION_MS = 8_000L

/** Message meta: the voice message this reply was to be could not be made (PSY-13). */
const val VOICE_FAILURE = "voiceFailure"

@Singleton
class CharacterVoiceTurn @Inject constructor(
    private val database: LumaDatabase,
    private val dao: LumaDao,
    private val jobs: GenerationJobDao,
    private val preferences: Preferences,
    private val models: ModelRepository,
    private val client: ProviderClient,
    private val media: CharacterVoiceMedia,
) {
    /**
     * True when the user's latest turn asks for a voice message and this character can deliver it
     * now (module on, a configured voice that still exists). The text model is told so as a plain
     * fact (ContextAssembler.Options.voiceReply): without it the model answered «I can't send voice
     * messages» and FlaK then spoke exactly that.
     */
    suspend fun deliversRequestedVoice(character: Character, userText: String): Boolean =
        CharacterVoicePolicy.intent(character, userText) == VoiceIntent.EXPLICIT && canSpeak(character)

    /**
     * The character has a working voice: the Audio module is on, «Голосові для цього персонажа» is on and its profile voice
     * still exists. Then the text model is told, as a plain fact, that it can answer with a voice message; without
     * it Character 2, with a voice set up, told the user she had no voice and could not record one.
     * VOICE-03 (the user, 2026-10-31: «відео для персонажа вимкнено а з аудіо такого не пише» → «Так, як у відео»): the switch off is
     * no voice at all, as video off is no video — a request in words included.
     */
    suspend fun canSpeak(character: Character): Boolean {
        if (!character.voiceEnabled) return false
        if (!MediaModule.AUDIO.enabled(preferences.values.first())) return false
        val config = runCatching { JSONObject(character.voiceConfig) }.getOrNull() ?: return false
        val renderer = models.resolve("${config.optString("providerId")}|${config.optString("modelId")}") ?: return false
        return CharacterVoiceSupport.configured(character, renderer.first, models.info(renderer.second)) != null
    }

    suspend fun render(character: Character, user: Message?, answer: Message, parentId: String,
        textProvider: ProviderEntity, textModel: ModelEntity): Message {
        val intent = CharacterVoicePolicy.intent(character, user?.text.orEmpty())
        val mediaSettings = preferences.values.first()
        if (!MediaModule.AUDIO.enabled(mediaSettings)) return answer
        if (!CharacterVoicePolicy.mayRender(mediaSettings["characterVoiceEnabled"] == "true",
                character, answer.text, runCatching { JSONArray(answer.images).length() }.getOrDefault(0) != 0,
                explicit = intent == VoiceIntent.EXPLICIT)) return answer
        val parent = jobs.job(parentId) ?: return answer
        // A photo action owns its IMAGE child. A separate text bubble accompanying that photo
        // must never trigger an autonomous speech decision or another paid provider request.
        if (parent.childJobId.isNotBlank() || parent.kind == GenerationJob.KIND_IMAGE) return answer
        val config = runCatching { JSONObject(character.voiceConfig) }.getOrNull() ?: return answer
        val renderer = models.resolve("${config.optString("providerId")}|${config.optString("modelId")}") ?: return answer
        val info = models.info(renderer.second)
        val option = CharacterVoiceSupport.configured(character, renderer.first, info) ?: return answer
        val spoken = when {
            intent == VoiceIntent.EXPLICIT -> answer.text
            intent == VoiceIntent.AUTONOMOUS -> autonomousDecision(character, answer.text, textProvider, textModel)
            else -> null
        } ?: return answer
        val child = GenerationJob(conversationId = answer.conversationId, messageId = answer.id,
            requestMessageId = user?.id.orEmpty(), kind = GenerationJob.KIND_VOICE,
            semanticRequestKind = intent.name, parentJobId = parentId, characterId = character.id,
            providerId = renderer.first.id, provider = renderer.first.name, model = renderer.second.id,
            state = JobState.GENERATING.name, status = "Створюю голосове…")
        database.withTransaction {
            // Text is already canonical before the paid speech call. Process death or a bad
            // audio response can interrupt voice delivery without erasing the completed reply.
            dao.save(answer)
            jobs.save(child)
            jobs.save(parent.copy(childJobId = child.id))
        }
        var asset: VoiceAsset? = null
        try {
            val rootTurn = currentCoroutineContext()[dev.flak.ai.domain.CallCost]?.rootTurnId.orEmpty()
            val created = withContext(dev.flak.ai.domain.CallCost(answer.conversationId, answer.id, dev.flak.ai.domain.CallCost.TTS, rootTurn)) {
                media.synthesize(renderer.first, renderer.second.id, option.id, spoken,
                    CharacterVoiceSupport.instructions(config, info), CharacterVoiceSupport.speed(config, info))
            }
            asset = created
            // ready metadata is persisted with the parent answer and child terminal state together.
            return answer.copy(audio = media.metadata(created, renderer.first.id, renderer.second.id, child.id))
        } catch (cancelled: CancellationException) {
            asset?.path?.let { java.io.File(it).delete() }
            withContext(kotlinx.coroutines.NonCancellable) {
                jobs.save(child.copy(state = JobState.CANCELLED.name, status = "", updated = System.currentTimeMillis()))
            }
            throw cancelled
        } catch (failure: Throwable) {
            asset?.path?.let { java.io.File(it).delete() }
            jobs.save(child.copy(state = JobState.FAILED.name, status = "", error =
                JSONObject().put("kind", failure.javaClass.simpleName).put("message", failure.message.orEmpty().take(300)).toString(),
                updated = System.currentTimeMillis()))
            dev.flak.ai.domain.background.JobLog.event("VOICE_FAILED", child.id, "parent=$parentId kind=${failure.javaClass.simpleName} ${failure.message.orEmpty().take(200)}")
            // PSY-13 (audit 9.5.0): the reply shows it, and the next turn knows the voice did not reach the user.
            return answer.copy(meta = runCatching { JSONObject(answer.meta.ifBlank { "{}" }) }.getOrDefault(JSONObject()).put(VOICE_FAILURE, true).toString())
        }
    }

    private suspend fun autonomousDecision(character: Character, transcript: String,
        provider: ProviderEntity, model: ModelEntity): String? {
        // Only the choice comes back: the finalized reply itself is what FlaK speaks. Asking for it to be
        // repeated as "spoken" paid for the whole reply again in output tokens, and any whitespace the
        // model changed lost the voice message.
        val instruction = "Decide whether this finalized reply by ${character.name} should be a voice message in this conversation. " +
            "Return only JSON: {\"modality\":\"TEXT\"} or {\"modality\":\"VOICE\"}.\nFinalized reply:\n$transcript"
        val turns = JSONArray().put(JSONObject().put("role", "user").put("content", instruction))
        val raw = StringBuilder()
        try {
            // ENG-07 (audit 9.5.0): her reply is ready; a hung decision held it behind «typing…» up to the network's minutes. Without
            // an answer in time the reply stays text.
            kotlinx.coroutines.withTimeoutOrNull(VOICE_DECISION_MS) {
                dev.flak.ai.domain.metered(dev.flak.ai.domain.CallCost.VOICE_DECISION) {
                    client.helperChat(provider, model, turns, stream = true).collect { event ->
                        if (event is StreamEvent.Text) raw.append(event.value)
                    }
                }
            } ?: return null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Throwable) { return null }
        val json = raw.toString().substringAfter('{', "").substringBeforeLast('}', "")
            .takeIf { it.isNotBlank() }?.let { runCatching { JSONObject("{$it}") }.getOrNull() } ?: return null
        if (json.optString("modality") != ResponseModality.VOICE.name) return null
        return transcript
    }
}
