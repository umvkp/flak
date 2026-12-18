package dev.flak.ai.domain.visual

import dev.flak.ai.data.CatalogEntry

import dev.flak.ai.domain.ModelApi
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.ParamSpec
import dev.flak.ai.domain.Support
import org.json.JSONArray
import org.json.JSONObject

/**
 * Whether [info] can take reference / input images, from what the provider actually published:
 * OpenRouter `input_references` (range max), `architecture.input_modalities` containing "image"
 * (chat image models get the reference as an `image_url` part; images-API models as
 * `input_references`), or FlaK's central hint for providers that publish nothing. A published
 * list without image input is [Support.UNSUPPORTED]; no data at all is [Support.UNKNOWN] (the
 * reference is then still SENT — a provider that cannot use it fails loudly, it is never dropped).
 */
fun ModelInfo.referenceInput(): Support {
    val refs = param("input_references") as? ParamSpec.Range
    return when {
        refs != null -> if (refs.max > 0) Support.SUPPORTED else Support.UNSUPPORTED
        "image" in inputModalities -> if (modalitySource == "provider" || api == ModelApi.CHAT || capabilities.imageEditing) Support.SUPPORTED else Support.UNKNOWN
        modalitySource == "provider" -> Support.UNSUPPORTED
        capabilities.imageEditing -> Support.SUPPORTED
        else -> Support.UNKNOWN
    }
}

/** Most reference images the model declares it accepts (null = not published). */
fun ModelInfo.maxReferences(): Int? = (param("input_references") as? ParamSpec.Range)?.max?.toInt()?.takeIf { it > 0 }

/**
 * The character HAS a canonical face reference, but the resolved image model cannot take a
 * reference image. Generating anyway would produce a different person, so nothing is sent.
 */
class ReferenceNotSupported(val model: String, val suggested: CatalogEntry? = null, message: String = MESSAGE) : IllegalStateException(message) {
    companion object {
        const val MESSAGE = "Ця модель не підтримує референс-фото персонажа. Оберіть сумісну модель."
        /** "Цю саму…" follow-up: the route cannot take the previous picture as input. */
        const val PREVIOUS = "Ця модель не може взяти попереднє зображення за основу, тож та сама людина не збережеться. Оберіть сумісну модель."
        /** "Цю саму…" follow-up with no previous picture in this chat. */
        const val NO_PREVIOUS = "У цьому чаті немає попереднього зображення, на яке можна спертися. Додайте фото або опишіть, кого показати."
        /** The user attached a photo, but this route publishes no image input: it would be ignored. */
        const val ATTACHED = "Ця модель не приймає вкладені зображення, тож ваше фото не буде враховане. Оберіть сумісну модель."
        val MARKERS = listOf(MESSAGE, PREVIOUS, NO_PREVIOUS, ATTACHED)
    }
}

/** A required local reference could not be put in the actual provider request. */
class ReferenceTransportFailed(message: String) : IllegalStateException(message)

/** Provider bytes were received, but no usable image can be decoded from them. */
class ImageDecodeFailed(message: String) : IllegalStateException(message)

/** A valid provider result could not be persisted as an image artifact. */
class ImageSerializationFailed(message: String, cause: Throwable) : IllegalStateException(message, cause)

/** A successful HTTP response contained no deliverable image result. */
class ImageEmptyResult(message: String) : IllegalStateException(message)

/** A parameter the USER set explicitly is not supported by the resolved model/route. */
class ImageParameterUnsupported(val key: String, val value: String, val model: String, val allowed: List<String>?) :
    IllegalArgumentException(
        "Модель $model не підтримує параметр $key=$value" + (allowed?.takeIf { it.isNotEmpty() }?.let { " (підтримує: ${it.joinToString(", ")})" } ?: "") + ". Змініть параметр або модель."
    ) {
    companion object {
        const val MARKER = "не підтримує параметр"
    }
}

/**
 * An image request failed after FlaK built it: carries the request's own diagnostics/snapshot so
 * the failure card can show exactly what was sent and Retry can replay THIS request (never another).
 */
class ImageRequestFailed(val trace: ImageTrace, cause: Throwable) : Exception(cause.message, cause)

/**
 * A request snapshot replayed later (Retry, «спробуй ще» after a failed photo, consent to a blocked one). Its wire payload —
 * the prompt, references and parameters exactly as they went out — is sent again only when that attempt never left the device
 * ([DELIVERY] = NOT_SENT) and this one goes to the generator it was built for; any other replay is built again from the
 * snapshot's scene and the request's own words ([REQUEST_WORDS]). Pixel 10, 2026-10-14: «Фото не пішло.» replayed the payload
 * of a Seedream 4.5 attempt that may have reached the provider on the chat's Seedream 5.0 Pro and stopped at «Збережений
 * генератор цього запиту відрізняється від поточного маршруту»; only the Retry button applied this rule (IMG-03, IMG-06).
 */
object ReplaySnapshot {
    /** How far the attempt the snapshot belongs to got: NOT_SENT, UNKNOWN, PROVIDER_RESPONSE, COMPLETED. */
    const val DELIVERY = "deliveryState"
    /** The user's words the photo was made for; a replay never takes the line that asked for it again. */
    const val REQUEST_WORDS = "userRequest"
    /** How that attempt ended (`ImageFailureKind`): CONTENT_POLICY for the provider's refusal. */
    const val FAILURE = "imageKind"
    /**
     * The attempt's scene was never prepared (its brief could not be made): a replay prepares it again from the request's words
     * and the conversation, never sends the empty scene (Pixel 10, 2026-10-15: no network → a photo of her outdoors, not in bed).
     */
    const val BRIEF_PENDING = "sceneBriefPending"

    fun briefPending(snapshot: JSONObject?): Boolean = snapshot?.optBoolean(BRIEF_PENDING) == true

    /** The payload a provider refused for its content: the same request to the same generator is not sent again (IMG-05). */
    fun refusedPayload(snapshot: JSONObject?): JSONObject? =
        snapshot?.takeIf { it.optString(FAILURE) == "CONTENT_POLICY" }?.optJSONObject("providerPayload")

    /** True when a request would go out exactly as the refused one: the same generator, prompt, references and parameters. */
    fun same(refused: JSONObject, providerId: String, modelId: String, prompt: String, references: List<String>, parameters: JSONObject): Boolean {
        val refs = refused.optJSONArray("references")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty()
        val params = refused.optJSONObject("parameters") ?: JSONObject()
        return refused.optString("providerId") == providerId && refused.optString("modelId") == modelId &&
            refused.optString("prompt").trim() == prompt.trim() && refs == references &&
            params.keys().asSequence().toSet() == parameters.keys().asSequence().toSet() &&
            params.keys().asSequence().all { params.opt(it)?.toString() == parameters.opt(it)?.toString() }
    }

    /** Stamps what a replay needs to know about the attempt; values already there stay. */
    fun stamped(snapshot: JSONObject, delivery: String?, requestWords: String?): JSONObject =
        JSONObject(snapshot.toString()).apply {
            if (optString(DELIVERY).isBlank() && !delivery.isNullOrBlank()) put(DELIVERY, delivery)
            if (optString(REQUEST_WORDS).isBlank() && !requestWords.isNullOrBlank()) put(REQUEST_WORDS, requestWords)
        }

    /** The wire payload this attempt may send exactly as it was, or null when the request is to be built again. */
    fun exactPayload(snapshot: JSONObject?, providerId: String?, modelId: String?): JSONObject? {
        val payload = snapshot?.optJSONObject("providerPayload") ?: return null
        if (snapshot.optString(DELIVERY) != "NOT_SENT") return null
        if (providerId.isNullOrBlank() || payload.optString("providerId") != providerId || payload.optString("modelId") != modelId) return null
        return payload
    }

    fun withoutPayload(snapshot: JSONObject): JSONObject = JSONObject(snapshot.toString()).apply { remove("providerPayload") }

    /**
     * The same attempt with only its generator prompt changed (a confirmed «Альтернатива», a photo the user asked to rework
     * after a refusal): it keeps its generator, references and parameters and goes out as built, never compiled again.
     */
    fun edited(snapshot: JSONObject, prompt: String): JSONObject = JSONObject(snapshot.toString()).apply {
        val payload = getJSONObject("providerPayload")
        val previousPrompt = payload.optString("prompt")
        // IMG-151: the first refused prompt of the chain; the next «Альтернатива» starts from it, never from the previous rewrite.
        if (optString(REFUSED_ORIGIN).isBlank()) put(REFUSED_ORIGIN, previousPrompt)
        if (previousPrompt.isNotBlank()) put(LAST_REFUSED_PROMPT, previousPrompt)
        val sceneLines = prompt.lines()
            .filterNot {
                val t = it.trimStart()
                t.startsWith("Reference images, in order:") || t.startsWith("Subject:") || t.startsWith("Do not show:")
            }
            .joinToString("\n")
        val wantsBody = dev.flak.ai.domain.character.BodyFrame.undressed(sceneLines) ||
            dev.flak.ai.domain.character.BodyFrame.wantsFigure(sceneLines)
        var syncedPrompt = prompt
        val refs = payload.optJSONArray("references")
        val labels = payload.optJSONArray("referenceLabels")
        if (!wantsBody && refs != null && labels != null && refs.length() == labels.length()) {
            val dropIndices = (0 until labels.length()).filterTo(mutableSetOf()) { i ->
                val lbl = labels.optString(i)
                lbl == "IDENTITY_BODY" || lbl.endsWith(":BODY") || lbl.endsWith(":ANATOMY")
            }
            if (dropIndices.isNotEmpty()) {
                val keptRefs = JSONArray()
                val keptLabels = JSONArray()
                for (i in 0 until refs.length()) {
                    if (i !in dropIndices) {
                        keptRefs.put(refs.get(i))
                        keptLabels.put(labels.get(i))
                    }
                }
                payload.put("references", keptRefs)
                payload.put("referenceLabels", keptLabels)
                val dropOneBased = dropIndices.map { it + 1 }.toSet()
                syncedPrompt = renumberReferenceLegend(prompt, dropOneBased)
            }
        }
        payload.put("prompt", syncedPrompt)
        put(DELIVERY, "NOT_SENT")
        remove(FAILURE)
        put(AFTER_REFUSAL, true)
    }

    private fun renumberReferenceLegend(prompt: String, dropOneBased: Set<Int>): String {
        val legendRx = Regex("(?m)^(\\s*)Reference images, in order:\\s*(.+?)(\\.?)$")
        return legendRx.replace(prompt) { match ->
            val indent = match.groupValues[1]
            val body = match.groupValues[2].trimEnd('.', ';', ' ')
            val entrySplit = Regex(";\\s*(?=\\d+(?:[–-]\\d+)?:\\s)")
            val slotRx = Regex("^(\\d+)(?:([–-])(\\d+))?:\\s*(.*)$")
            val renumbered = entrySplit.split(body).mapNotNull { entry ->
                val cleanEntry = entry.trim().trimEnd(';')
                if (cleanEntry.isBlank()) return@mapNotNull null
                val m = slotRx.matchEntire(cleanEntry) ?: return@mapNotNull cleanEntry
                val start = m.groupValues[1].toInt()
                val sep = m.groupValues[2]
                val end = m.groupValues[3].toIntOrNull()
                val desc = m.groupValues[4].trim()
                if (desc.isBlank()) return@mapNotNull null
                if (end == null) {
                    if (start in dropOneBased) null
                    else "${start - dropOneBased.count { it < start }}: $desc"
                } else {
                    val kept = (start..end).filter { it !in dropOneBased }.map { slot -> slot - dropOneBased.count { it < slot } }
                    when {
                        kept.isEmpty() -> null
                        kept.size == 1 -> "${kept.first()}: $desc"
                        else -> "${kept.first()}$sep${kept.last()}: $desc"
                    }
                }
            }
            if (renumbered.isEmpty()) "" else "${indent}Reference images, in order: ${renumbered.joinToString("; ")}."
        }.lines().filterIndexed { idx, line -> line.isNotBlank() || idx == 0 }.joinToString("\n")
    }

    /**
     * The attempt as a new frame of its scene (IMG-127): built again for this turn's generator from its scene and words, with her face
     * references and no earlier photo as the base.
     */
    fun newFrame(snapshot: JSONObject): JSONObject = withoutPayload(snapshot).apply {
        put("shotRelation", ShotRelation.ANOTHER_FRAME.name)
        remove(FAILURE)
    }

    /** The prompt the generator first refused in a chain of rewrites (IMG-151). */
    const val REFUSED_ORIGIN = "refusedOrigin"

    /** The immediately preceding prompt refused before the latest rewrite (prevents repeating an intermediate refused prompt). */
    const val LAST_REFUSED_PROMPT = "lastRefusedPrompt"

    /** Marks a snapshot whose prompt was rewritten after a provider refusal: the photo it delivers is shown as the nearest version. */
    const val AFTER_REFUSAL = "afterRefusal"
}

/**
 * The photo's scene could not be prepared (the scene brief did not answer: no network, a timeout, a provider error). The scene is
 * part of the request, so nothing goes to the image provider; [cause] says why (a network failure stays a network failure).
 */
class ScenePreparationFailed(cause: Throwable?) : IllegalStateException("Не вдалося підготувати сцену фото: " + (cause?.message ?: "немає відповіді"), cause)

/** A refused photo the user asked to rework could not be rewritten (the text model gave nothing usable or declined). */
class RevisionUnavailable : IllegalStateException(
    "Не вдалося переписати відхилений запит. Змініть його вручну («Альтернатива») або оберіть інший генератор.")

/**
 * The provider refused exactly this request for its content, and nothing changed: the same prompt, references and parameters
 * to the same generator. FlaK does not send it again (docs/CONTENT_POLICY.md: a block is never resent unchanged).
 */
class RefusedRequestUnchanged : IllegalStateException(
    "Цей генератор уже відхилив саме такий запит. Змініть запит («Альтернатива») або генератор — той самий запит FlaK не надсилає вдруге.")

/**
 * Route-level parameter rejections learned from the provider itself ("No provider for X supports
 * the requested parameter(s): resolution \"2K\""). Model metadata can list a parameter that no
 * route actually serves for this request; once a provider said so, FlaK stops sending that
 * parameter as an internal default to that model (process lifetime). An explicit user value is
 * never silently removed — it fails with an actionable error instead.
 */
object RouteRejections {
    private val rejected = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    private val pattern = Regex("(?i)support[s]? the requested parameter\\(?s?\\)?:?(.*)")
    private val name = Regex("(?:^|[\\s,(])([A-Za-z_][A-Za-z0-9_]*)\\s*(?:[:=]\\s*)?\\\\?\"")

    fun of(model: String): Set<String> = rejected[model].orEmpty()

    /** Parameter names a provider error says are unsupported (empty when the text says nothing). */
    fun parse(text: String): Set<String> {
        val tail = pattern.find(text)?.groupValues?.get(1) ?: return emptySet()
        return name.findAll(tail).map { it.groupValues[1] }.filter { it !in setOf("model", "prompt") }.toSet()
    }

    fun record(model: String, text: String): Set<String> {
        val names = parse(text)
        if (names.isNotEmpty()) rejected.getOrPut(model) { java.util.concurrent.ConcurrentHashMap.newKeySet() }.addAll(names)
        return names
    }

    fun clear() = rejected.clear()
}

/**
 * Image parameters → what may actually be sent to [ModelInfo]'s route.
 *
 * - [defaults] are FlaK's own choices (quality profile, framing aspect ratio, identity controls):
 *   sent ONLY when the model's metadata declares the parameter (and, for an enum, the value) and
 *   no provider route has rejected it; otherwise omitted so the provider uses its own default.
 *   Unknown metadata never confirms a default.
 * - [explicit] values the user set: sent as they are when the metadata allows (or publishes
 *   nothing); an unsupported one is an actionable [ImageParameterUnsupported], never a silent change.
 */
object ImageParams {
    data class Normalized(val sent: JSONObject, val dropped: JSONObject)

    private fun allowed(spec: ParamSpec?, value: Any?): Boolean =
        when (spec) {
            null -> false
            is ParamSpec.Choice -> spec.values.isEmpty() || spec.values.any { it == value.toString() }
            is ParamSpec.Range -> (value as? Number)?.toDouble()?.let { it >= spec.min && it <= spec.max } ?: value.toString().toDoubleOrNull()?.let { it >= spec.min && it <= spec.max } ?: false
            is ParamSpec.Toggle -> value is Boolean || value is Number
            is ParamSpec.Free -> true
        }

    /**
     * The explicit parameters of a draft that [info] can take. A draft carried over from another
     * model ("Редагувати запит" on an image made elsewhere, or a model switch) must not keep a
     * value the new model rejects: the studio shows only the new model's controls, so the user
     * could neither see nor remove it, and every generation failed before any request.
     */
    fun supportedBy(info: ModelInfo, explicit: JSONObject, rejected: Set<String> = RouteRejections.of(info.id)): JSONObject {
        if (!info.parametersKnown) return explicit
        val kept = JSONObject()
        explicit.keys().forEach { key ->
            val value = explicit.get(key)
            if (key == "provider" || key !in rejected && allowed(info.param(key), value)) kept.put(key, value)
        }
        return kept
    }

    /** The frame's shape keys: an aspect the user named in the request keeps them. */
    private val SHAPE_KEYS = setOf("aspect_ratio", "size", "width", "height")

    /**
     * SCR-13 (audit 9.5.0): the image defaults the user sets in Settings («Параметри зображень за замовчуванням», the studio's
     * draft) apply to a plain image in chat, as their hint promises. Only values [info] takes; a shape the request named
     * ([requestShape]) and a count it asked for ([params] already has `n`) stay the request's. A character's photo keeps its own.
     */
    fun withUserDefaults(info: ModelInfo, params: JSONObject, defaults: String?, requestShape: Boolean): JSONObject {
        val wanted = runCatching { JSONObject(defaults?.ifBlank { "{}" } ?: "{}") }.getOrNull() ?: return params
        val kept = supportedBy(info, wanted)
        val out = JSONObject(params.toString())
        val keepShape = requestShape || kept.keys().asSequence().none { it in SHAPE_KEYS }
        if (!keepShape) SHAPE_KEYS.forEach { out.remove(it) }
        kept.keys().forEach { key ->
            if (key == "n" && out.has("n")) return@forEach
            if (key in SHAPE_KEYS && requestShape) return@forEach
            out.put(key, kept.get(key))
        }
        return out
    }

    fun normalize(info: ModelInfo, defaults: JSONObject, explicit: JSONObject = JSONObject(), rejected: Set<String> = RouteRejections.of(info.id)): Normalized {
        val sent = JSONObject()
        val dropped = JSONObject()
        defaults.keys().forEach { key ->
            val value = defaults.get(key)
            val reason =
                when {
                    !info.parametersKnown -> "model metadata does not list its parameters"
                    key in rejected -> "rejected by the provider route earlier"
                    info.param(key) == null -> "not supported by the model"
                    !allowed(info.param(key), value) -> "value not supported by the model"
                    else -> null
                }
            if (reason == null) sent.put(key, value) else dropped.put(key, "$value ($reason)")
        }
        explicit.keys().forEach { key ->
            val value = explicit.get(key)
            if (key == "provider") {
                sent.put(key, value)
                return@forEach
            }
            val spec = info.param(key)
            val ok = !info.parametersKnown || (key !in rejected && allowed(spec, value))
            if (!ok) throw ImageParameterUnsupported(key, value.toString(), info.id, (spec as? ParamSpec.Choice)?.values)
            sent.put(key, value)
        }
        return Normalized(sent, dropped)
    }
}

/**
 * One image request, as FlaK built it — debug diagnostics and the immutable snapshot a Retry of
 * THIS request replays. Text only: never image bytes, base64 or keys.
 */
/** A stage starts only when the corresponding local or network event actually occurs. */
enum class ImageExecutionStage(val label: String) {
    PREPARING("Готую зображення…"),
    REFERENCES("Готую референси…"),
    REQUEST("Надсилаю запит…"),
    SENDING("Надсилаю запит…"),
    UPLOAD("Завантажую референси…"),
    WAITING_NETWORK("Очікую відновлення мережі…"),
    PROVIDER_WAIT("Очікую відповідь генератора…"),
    RESPONSE("Отримую результат…"),
    DOWNLOAD("Завантажую зображення…"),
    FINALIZING("Завершую зображення…"),
}

/**
 * [onStage] gets each stage, when it started and the prompt the generator gets ([finalPrompt], empty before the budget fits it).
 * The card no longer reads the prompt while the photo is made (UI-62 removed by the user, 2026-11-05): it is copied from the
 * prompt inspector once the photo is done or failed.
 */
class ImageTrace(@Volatile var requestId: String = dev.flak.ai.data.uid(),
    private val onStage: ((ImageExecutionStage, Long, String) -> Unit)? = null) {
    val started = System.currentTimeMillis()
    @Volatile var currentStage = ImageExecutionStage.PREPARING
        private set
    @Volatile var stageStartedAt = started
        private set
    /** UNKNOWN means the provider may already have accepted a billable synchronous POST. */
    @Volatile var remoteRequestState = "NOT_SENT"
    @Volatile var transportFailure = ""
    @Volatile var responseOutcome = "UNKNOWN"
    @Volatile var providerHttpStatus = 0
    @Volatile var responseBytes = -1L
    @Volatile var imageCount = 0
    @Volatile var providerContentType = ""
    @Volatile var providerRequestId = ""
    @Volatile var providerStatus = ""
    @Volatile var providerStatusUrl = ""
    @Volatile var imageFormat = "png"
    @Volatile var providerSchema = ""
    @Volatile var providerGenerationId = ""
    @Volatile var providerErrorCode = ""
    @Volatile var providerErrorMessage = ""
    @Volatile var providerHasData = ""
    @Volatile var providerHasOutput = ""
    @Volatile var providerHasMessage = ""
    @Volatile var veniceBlurred = ""
    @Volatile var veniceContentViolation = ""

    fun stage(next: ImageExecutionStage) {
        if (currentStage == next) return
        currentStage = next
        stageStartedAt = System.currentTimeMillis()
        onStage?.invoke(next, stageStartedAt, finalPrompt)
    }

    fun start() { onStage?.invoke(currentStage, stageStartedAt, finalPrompt) }
    /** Owning assistant turn. Used to remove staged artifacts if that turn is cancelled. */
    var turnId = ""
    var userRequest = ""
    /** Where the scene came from: "request" (new scene from this message), "stored+request", "tool", "retry_snapshot". */
    var sceneSource = ""
    var sceneContinuation = false
    var historyItemsUsed = 0
    var memoryItemsUsed = 0
    var identityRequired = false
    var referenceIds: List<String> = emptyList()
    var primaryReferenceId = ""
    var faceReferenceIds: List<String> = emptyList()
    var modelSupportsReference = ""
    var transport = "none"
    var provider = ""
    var providerId = ""
    var model = ""
    var parameters = JSONObject()
    var droppedParameters = JSONObject()
    var identityContext = ""
    var sceneContext = ""
    var conversationContext = "none"
    var memoryContext = "none"
    var finalPrompt = ""
    var promptLimit = 0
    var compiledPromptLength = 0
    var sentPromptLength = 0
    var promptSectionsRetained: List<String> = emptyList()
    var promptSectionsDropped: List<String> = emptyList()
    var negativePrompt = ""
    var referenceLabels: List<String> = emptyList()
    var materializedReferenceCount = 0
    var sentReferenceCount = 0
    var prepMs = -1L
    var referenceEncodeMs = -1L
    var providerMs = -1L
    var storageMs = -1L
    /** Network phases are -1 when the provider uses a streaming image-output API. */
    var requestUploadMs = -1L
    var waitForHeadersMs = -1L
    var responseBodyMs = -1L
    var mediaFetchMs = 0L
    var policyErrorSource = ""
    /** Actual paid image calls in this one turn; Enhanced is capped at two. */
    var providerAttempts = 0
    var adaptationMode = ""
    var presetMode = "SYSTEM"
    var presetIds: List<String> = emptyList()
    var presetAdapter = ""
    var presetCapabilities: List<String> = emptyList()
    var initialPrompt = ""
    var providerRejectionReason = ""
    var adaptationChanged = ""
    /** Explicit flag indicating this trace originated from a character-photo flow (even without IDENTITY refs). */
    var characterContext = false
    /** Replay data for Retry: photo type, scene, change and scene mode of THIS request. */
    var snapshot: JSONObject? = null
    /** Exact provider payload of an earlier attempt that may go out unchanged ([ReplaySnapshot.exactPayload]). */
    var replayPayload: JSONObject? = null
    /** The payload a provider refused for its content, when this request replays it ([ReplaySnapshot.refusedPayload]). */
    var refusedPayload: JSONObject? = null
    /** Lineage (section 23): set when this request is a consent-based retry of a pending proposal —
     *  the failed action's own imageRequestId and the message it failed on. Empty for an ordinary request. */
    var retryOf = ""
    var derivedFromMessageId = ""
    /** The prompt was rewritten after the generator refused it (Alternative or a reworked retry): the delivered photo says so. */
    var afterRefusal = false
    /** The prompt the provider refused before this rewrite ([ReplaySnapshot.LAST_REFUSED_PROMPT]), kept when the rewrite fails too (PHO-12). */
    var lastRefusedPrompt = ""
    /** IMG-151: the prompt first refused in this chain of rewrites, carried into the attempt's stored snapshot when it fails too. */
    var refusedOrigin: String? = null
    /**
     * Section 49 (structured referent resolution): how "this"/"that photo" (or nothing, a fresh
     * request) resolved — "ACTIVE_IMAGE" (this conversation's own current image), "MULTI_IMAGE_ORDINAL"
     * (picked out of several by "the second one"/etc.), or "NONE". [referentOwnerConversationId] is
     * always this request's own conversation — [VisualState] is never shared across conversations, so
     * this is provable from the trace alone rather than re-auditing the whole pipeline each time.
     */
    var referentResolutionSource = "NONE"
    var referentOwnerConversationId = ""

    fun forkForAttempt(clearReplay: Boolean = false): ImageTrace = ImageTrace(requestId = requestId, onStage = onStage).also { copy ->
        copy.turnId = turnId
        copy.userRequest = userRequest
        copy.sceneSource = sceneSource
        copy.sceneContinuation = sceneContinuation
        copy.historyItemsUsed = historyItemsUsed
        copy.memoryItemsUsed = memoryItemsUsed
        copy.identityRequired = identityRequired
        copy.referenceIds = referenceIds
        copy.primaryReferenceId = primaryReferenceId
        copy.faceReferenceIds = faceReferenceIds
        copy.modelSupportsReference = modelSupportsReference
        copy.identityContext = identityContext
        copy.sceneContext = sceneContext
        copy.conversationContext = conversationContext
        copy.memoryContext = memoryContext
        copy.retryOf = retryOf
        copy.derivedFromMessageId = derivedFromMessageId
        copy.afterRefusal = afterRefusal
        copy.refusedOrigin = refusedOrigin
        copy.referentResolutionSource = referentResolutionSource
        copy.referentOwnerConversationId = referentOwnerConversationId
        copy.characterContext = characterContext
        copy.snapshot = snapshot?.let { JSONObject(it.toString()) }
        copy.replayPayload = if (clearReplay) null else replayPayload
    }

    fun applyRetryAttempt(attempt: ImageTrace, keepRetry: Boolean) {
        providerAttempts += maxOf(1, attempt.providerAttempts)
        if (!keepRetry) return
        initialPrompt = attempt.initialPrompt
        finalPrompt = attempt.finalPrompt
        promptLimit = attempt.promptLimit
        compiledPromptLength = attempt.compiledPromptLength
        sentPromptLength = attempt.sentPromptLength
        promptSectionsRetained = attempt.promptSectionsRetained
        promptSectionsDropped = attempt.promptSectionsDropped
        negativePrompt = attempt.negativePrompt
        provider = attempt.provider
        providerId = attempt.providerId
        model = attempt.model
        parameters = attempt.parameters
        droppedParameters = attempt.droppedParameters
        transport = attempt.transport
        referenceLabels = attempt.referenceLabels
        materializedReferenceCount = attempt.materializedReferenceCount
        sentReferenceCount = attempt.sentReferenceCount
        adaptationMode = attempt.adaptationMode
        presetMode = attempt.presetMode
        presetIds = attempt.presetIds
        presetAdapter = attempt.presetAdapter
        presetCapabilities = attempt.presetCapabilities
        snapshot = attempt.snapshot
        providerHttpStatus = attempt.providerHttpStatus
        responseOutcome = attempt.responseOutcome
        providerRequestId = attempt.providerRequestId
        providerStatus = attempt.providerStatus
        providerGenerationId = attempt.providerGenerationId
        providerErrorCode = attempt.providerErrorCode
        providerErrorMessage = attempt.providerErrorMessage
        veniceBlurred = attempt.veniceBlurred
        veniceContentViolation = attempt.veniceContentViolation
        providerRejectionReason = attempt.providerRejectionReason
        requestUploadMs = attempt.requestUploadMs
        waitForHeadersMs = attempt.waitForHeadersMs
        responseBodyMs = attempt.responseBodyMs
        prepMs = attempt.prepMs
        referenceEncodeMs = attempt.referenceEncodeMs
        providerMs = attempt.providerMs
        storageMs = attempt.storageMs
    }

    fun compiledPromptHash(): String =
        if (finalPrompt.isBlank()) ""
        else java.security.MessageDigest.getInstance("SHA-256").digest(finalPrompt.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    fun sections(): JSONObject {
        val sceneSection = (if (sceneContinuation) "[continues previous scene] " else "[new scene] ") + sceneContext.ifBlank { "none" }
        val referenceSection = if (referenceLabels.isEmpty()) "none" else referenceLabels.mapIndexed { i, l -> "${i + 1}: $l (${referenceIds.getOrNull(i).orEmpty()})" }.joinToString("\n")
        return JSONObject()
            .put("USER IMAGE REQUEST", userRequest)
            .put("CHARACTER IDENTITY CONTEXT", identityContext.ifBlank { "none" })
            .put("SCENE CONTEXT", sceneSection)
            .put("CONVERSATION CONTEXT", conversationContext)
            .put("MEMORY CONTEXT", memoryContext)
            .put("FINAL COMPILED PROMPT", finalPrompt)
            .put("NEGATIVE PROMPT", negativePrompt.ifBlank { "none" })
            .put("REFERENCE IMAGES", referenceSection)
            // Section 49: the same two inputs, under the exact channel names the debug inspector
            // asks for — kept alongside (not instead of) the labels above, which existing tests and
            // tooling already read.
            .put("SEMANTIC/SCENE INPUT channel", sceneSection)
            .put("VISUAL REFERENCE INPUT channel", referenceSection)
            .put("MODEL", model)
            .put("PROVIDER", provider)
            .put("PARAMETERS", parameters.toString() + if (droppedParameters.length() > 0) "\nomitted: $droppedParameters" else "")
    }

    fun toJson(): JSONObject =
        JSONObject()
            .put("imageRequestId", requestId)
            .put("sceneSource", sceneSource)
            .put("sceneContinuation", sceneContinuation)
            .put("historyItemsUsed", historyItemsUsed)
            .put("memoryItemsUsed", memoryItemsUsed)
            .put("identity.required", identityRequired)
            .put("referenceCount", referenceIds.size)
            .put("referenceIds", JSONArray(referenceIds))
            .put("selectedReferenceLabels", JSONArray(referenceLabels))
            .put("materializedReferenceCount", materializedReferenceCount)
            .put("sentReferenceCount", sentReferenceCount)
            .put("providerReferenceCount", sentReferenceCount)
            .put("primaryReferenceId", primaryReferenceId)
            .put("faceReferenceIds", JSONArray(faceReferenceIds))
            .put("modelSupportsReference", modelSupportsReference)
            .put("transport", transport)
            .put("provider", provider)
            .put("providerId", providerId)
            .put("model", model)
            .put("parameters", parameters)
            .put("parametersOmitted", droppedParameters)
            .put("compiledPromptHash", compiledPromptHash())
            .put("promptLimit", promptLimit)
            .put("compiledPromptLength", compiledPromptLength)
            .put("sentPromptLength", sentPromptLength)
            .put("promptSectionsRetained", JSONArray(promptSectionsRetained))
            .put("promptSectionsDropped", JSONArray(promptSectionsDropped))
            .put("policyErrorSource", policyErrorSource)
            .put("providerAttempts", providerAttempts)
            .put("remoteRequestState", remoteRequestState)
            .put("transportFailure", transportFailure)
            .put("responseOutcome", responseOutcome)
            .put("providerHttpStatus", providerHttpStatus)
            .put("responseBytes", responseBytes)
            .put("imageCount", imageCount)
            .put("providerContentType", providerContentType)
            .put("providerRequestId", providerRequestId)
            .put("providerStatus", providerStatus)
            .put("providerSchema", providerSchema)
            .put("providerGenerationId", providerGenerationId)
            .put("providerErrorCode", providerErrorCode)
            .put("providerErrorMessage", providerErrorMessage)
            .put("providerHasData", providerHasData)
            .put("providerHasOutput", providerHasOutput)
            .put("providerHasMessage", providerHasMessage)
            .apply {
                if (veniceBlurred.isNotBlank()) put("veniceBlurred", veniceBlurred)
                if (veniceContentViolation.isNotBlank()) put("veniceContentViolation", veniceContentViolation)
            }
            .put("adaptationMode", adaptationMode)
            .put("presetMode", presetMode)
            .put("presetIds", JSONArray(presetIds))
            .put("presetAdapter", presetAdapter)
            .put("presetCapabilities", JSONArray(presetCapabilities))
            .put("initialPrompt", initialPrompt)
            .put("providerRejectionReason", providerRejectionReason)
            .put("adaptationChanged", adaptationChanged)
            .apply { if (retryOf.isNotBlank()) put("retryOf", retryOf).put("derivedFromMessageId", derivedFromMessageId) }
            .put("referentResolutionSource", referentResolutionSource)
            .apply { if (referentOwnerConversationId.isNotBlank()) put("referentOwnerConversationId", referentOwnerConversationId) }
            .put("prepMs", prepMs)
            .put("referenceEncodeMs", referenceEncodeMs)
            .put("providerMs", providerMs)
            .put("storageMs", storageMs)
            .put("requestUploadMs", requestUploadMs)
            .put("waitForHeadersMs", waitForHeadersMs)
            .put("responseBodyMs", responseBodyMs)
            .put("mediaFetchMs", mediaFetchMs)
            .put("totalMs", System.currentTimeMillis() - started)
            .put("sections", sections())

    fun log() {
        val o = toJson()
        o.keys().forEach { k -> if (k != "sections") ImageDebug.line("TRACE $k", o.get(k).toString()) }
    }
}

/**
 * «Фото: лише промпт» (developer setting, process lifetime): the scene is prepared and the generator's prompt is built as for
 * a real photo, and nothing is sent to the image provider. For testing the scene brief on many requests without paying for
 * images (the user, 2026-10-15: «протестуй нову настанову»).
 */
object PhotoPromptPreview {
    @Volatile var enabled: Boolean = false
}

class PhotoPromptPreviewOnly : IllegalStateException("Лише промпт: генератору не надіслано (режим розробника)")
