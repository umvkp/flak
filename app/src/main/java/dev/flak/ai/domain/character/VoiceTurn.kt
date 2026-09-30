package dev.flak.ai.domain.character

import androidx.room.withTransaction
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatRequest
import dev.flak.ai.domain.StreamEvent
import dev.flak.ai.network.ProviderClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/** Opt-in voice delivery for an already finalized Character transcript. It uses the existing turn. */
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
            val created = media.synthesize(renderer.first, renderer.second.id, option.id, spoken,
                CharacterVoiceSupport.instructions(config, info), CharacterVoiceSupport.speed(config, info))
            asset = created
            // ready metadata is persisted with the parent answer and child terminal state together.
            return answer.copy(audio = media.metadata(created, renderer.first.id, renderer.second.id, child.id))
        } catch (cancelled: CancellationException) {
            asset?.path?.let { java.io.File(it).delete() }
            jobs.save(child.copy(state = JobState.CANCELLED.name, status = "", updated = System.currentTimeMillis()))
            throw cancelled
        } catch (failure: Throwable) {
            asset?.path?.let { java.io.File(it).delete() }
            jobs.save(child.copy(state = JobState.FAILED.name, status = "", error =
                JSONObject().put("kind", failure.javaClass.simpleName).put("message", failure.message.orEmpty().take(300)).toString(),
                updated = System.currentTimeMillis()))
            dev.flak.ai.domain.background.JobLog.event("VOICE_FAILED", child.id, "parent=$parentId kind=${failure.javaClass.simpleName}")
            return answer
        }
    }

    private suspend fun autonomousDecision(character: Character, transcript: String,
        provider: ProviderEntity, model: ModelEntity): String? {
        val instruction = "Decide whether this finalized reply by ${character.name} should be a voice message in this conversation. " +
            "Return only JSON: {\"modality\":\"TEXT\"} or {\"modality\":\"VOICE\",\"spoken\":the exact finalized reply}. " +
            "Do not rewrite, shorten, or paraphrase the reply.\nFinalized reply:\n$transcript"
        val turns = JSONArray().put(JSONObject().put("role", "user").put("content", instruction))
        val raw = StringBuilder()
        try {
            client.chat(provider, ChatRequest(model.id, turns)).collect { event ->
                if (event is StreamEvent.Text) raw.append(event.value)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Throwable) { return null }
        val json = raw.toString().substringAfter('{', "").substringBeforeLast('}', "")
            .takeIf { it.isNotBlank() }?.let { runCatching { JSONObject("{$it}") }.getOrNull() } ?: return null
        if (json.optString("modality") != ResponseModality.VOICE.name) return null
        val spoken = json.optString("spoken")
        return spoken.takeIf { it.trim().replace("\r\n", "\n") == transcript.trim().replace("\r\n", "\n") }
    }
}
