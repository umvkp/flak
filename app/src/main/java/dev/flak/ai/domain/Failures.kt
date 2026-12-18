package dev.flak.ai.domain

import dev.flak.ai.R

/** Marks an empty turn's raw details: the model's text was all a service block (what it wrote follows). */
const val SERVICE_TEXT_ONLY = "serviceTextOnly"

/**
 * One failure → one user-facing explanation. The operation (answer, image, …) is context; the
 * category comes from the underlying cause, so a DNS failure during image generation is shown as
 * "no connection", not as "image generation failed".
 */
enum class FailureCategory {
    NO_CONNECTION,
    NETWORK,
    DNS,
    TIMEOUT,
    TLS,
    AUTH,
    ACCESS_DENIED,
    RATE_LIMIT,
    /** VEN-04: HTTP 402 — the key's balance or spend limit is used up; only topping it up or another key helps. */
    INSUFFICIENT_BALANCE,
    /** VEN-04: HTTP 503 — the model is at capacity or offline for now; another model or a later try helps. */
    MODEL_BUSY,
    MODEL_UNAVAILABLE,
    UNSUPPORTED,
    NO_IMAGE_MODEL,
    /** The provider's own content rules refused the request (moderation / safety system). */
    CONTENT_BLOCKED,
    /** A parameter the request carried is not supported by the model / provider route. */
    UNSUPPORTED_PARAMETER,
    /** The character's reference photo cannot be sent to this image model. */
    REFERENCE_NOT_SUPPORTED,
    REFERENCE_TRANSPORT_FAILED,
    REFERENT_NOT_FOUND,
    AMBIGUOUS_REFERENT,
    IMAGE_DECODE_FAILED,
    IMAGE_SERIALIZATION_FAILED,
    INTERNAL_ERROR,
    /** No provider route of the gateway can serve this request. */
    NO_COMPATIBLE_PROVIDER,
    CONTEXT_TOO_LONG,
    PROMPT_TOO_LONG,
    INVALID_REQUEST,
    SERVER,
    CANCELLED,
    INTERRUPTED,
    RECOVERY_REQUIRED,
    /** The provider ended the turn with no visible text, image or tool result. */
    EMPTY_RESPONSE,
    /** Text arrived, but the model wrote only a service block (`<runtime>`…) that is never shown as the reply. */
    MODEL_SERVICE_TEXT,
    /** FlaK's own character-photo policy held the request (limit / disabled photo type) — a
     * decision with a specific cause, not a provider or internal failure. */
    PHOTO_POLICY,
    /** Developer «prompt only»: built, not sent (PhotoPromptPreview). */
    PREVIEW_ONLY,
    /** FlaK's own check stopped the request before any provider call (never a provider refusal). */
    LOCAL_SAFETY,
    /** A file's metadata could not be removed, so FlaK did not send it («Метадані файлів», fail closed). */
    METADATA_NOT_REMOVED,
    /** The same request the provider refused for its content, not sent again (IMG-05). */
    REFUSED_UNCHANGED,
    UNKNOWN;

    val network
        get() = this == NO_CONNECTION || this == NETWORK || this == DNS || this == TIMEOUT || this == TLS
}

/** Who the failure came from, so a provider's refusal, FlaK's own check and the network are never confused. */
enum class FailureSource {
    /** FlaK decided before or without a provider call: validation, a missing model, its own checks. */
    LOCAL,
    /** The provider (or the provider behind a gateway) answered and refused or failed the request. */
    PROVIDER,
    /** The request or its answer did not get through: connection, DNS, TLS, timeout, interruption. */
    TRANSPORT,
}

enum class FailureOperation(@androidx.annotation.StringRes val label: Int) {
    ANSWER(R.string.fail_op_answer),
    IMAGE(R.string.fail_op_image),
}

data class FailureView(
    val category: FailureCategory,
    val title: String,
    val explanation: String,
    val operation: FailureOperation,
    val provider: String,
    val host: String,
    val typeLabel: String,
    val technical: String,
    val status: Int?,
    val requestId: String,
    /** Gateway the request went through when a downstream provider made the decision (e.g. OpenRouter). */
    val gateway: String = "",
    /** The downstream provider named by the gateway's error metadata (e.g. xAI, Black Forest Labs). */
    val downstream: String = "",
    /** Short reason ("Content policy", "Sexual/adult content policy", "Unsupported parameter"…). */
    val reason: String = "",
    val source: FailureSource = FailureSource.PROVIDER,
)

/** Image failure classes shown in details (and used to decide what must not be retried automatically). */
enum class ImageFailureKind {
    PROMPT_TOO_LONG,
    UNSUPPORTED_PARAMETER,
    NO_COMPATIBLE_PROVIDER,
    REFERENCE_NOT_SUPPORTED,
    CONTENT_POLICY,
    UNKNOWN_STATUS,
    PROVIDER_REJECTED,
}

/** Who decided: the gateway FlaK talked to and the provider behind it, when the error names one. */
data class Attribution(val gateway: String?, val provider: String?, val reason: String)

object FailurePresenter {
    private val blocked =
        // ByteDance Seedream (via OpenRouter) refuses with «InputTextSensitiveContentDetected» /
        // «OutputImageSensitiveContentDetected» and «…may contain sensitive information»; LLM chat-image
        // routes refuse in prose («I cannot generate...», «unable to generate...», «safety guidelines»).
        Regex("(?i)(new_sensitive|moderation|content[ _-]?polic|safety[ _-]?(?:system|filter|check|block|guidelines?|policy)|blocked by|was blocked|flagged|prohibited[ _-]?content|image[ _-]?safety|finish_reason\"?\\s*:\\s*\"?(safety|content_filter)|content_filter|violat(es|ion|ing) (our|the) (policy|policies|usage)|responsible ai|not allowed by|sensitive ?content ?detected|may contain sensitive (information|content)|i can(?:not|'t) (?:generate|create|produce|fulfill)|cannot fulfill (?:this|the) request|unable to (?:generate|create|fulfill)|explicit sexual content|nsfw content|inappropriate content)")

    private val nonViolationMarkers =
        Regex("(?i)(content_policy_violation_count\\s*[\"']?\\s*[:=]\\s*0\\b|(?:is_flagged|flagged|was_blocked|moderation|safe_mode|is_content_violation|x-venice-is-content-violation)\\s*[\"']?\\s*[:=]\\s*[\"']?(?:false|none|0|clean|approved|allowed|passed|ok)[\"']?\\b|moderation_status\\s*[\"']?\\s*[:=]\\s*[\"']?(?:clean|approved|allowed|passed|ok|none)[\"']?\\b|\\bunflagged\\b)")

    /** The provider refused the request for its content rules (not a technical failure). */
    fun isContentBlock(e: NormalizedError): Boolean =
        e.kind != ErrorKind.Cancelled &&
            e.kind != ErrorKind.Interrupted &&
            e.kind != ErrorKind.NetworkError &&
            e.kind != ErrorKind.Timeout &&
            e.kind != ErrorKind.RecoveryRequired &&
            e.kind != ErrorKind.PromptTooLong &&
            e.kind != ErrorKind.RateLimited &&
            e.kind != ErrorKind.LocalSafetyRefusal &&
            refusesContent(reported(e) + " " + e.message)

    /** Whether a provider's error text is a refusal for its content rules; the one reading of it, for [isContentBlock] and [errorKind]. */
    fun refusesContent(text: String): Boolean = blocked.containsMatchIn(nonViolationMarkers.replace(text, " "))

    /** The failure's raw details without the model's own service text ([SERVICE_TEXT_ONLY]), which may name anything. */
    private fun reported(e: NormalizedError) = e.raw.substringBefore(" $SERVICE_TEXT_ONLY=")

    private val hostPattern = Regex("(?:host|hostname)\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)

    private val unsupportedParameter = Regex("(?i)(support[s]? the requested parameter|unsupported parameter|does not support (the )?parameter|not supported parameter|unknown parameter|invalid parameter|${dev.flak.ai.domain.visual.ImageParameterUnsupported.MARKER})")
    private val modelNotFound = Regex("(?i)model[^.]{0,40}(not found|does not exist)")
    private val modelMissing = Regex("(?i)(model[^.]{0,40}(not found|does not exist|unavailable|not available)|no endpoints found)")
    private val noProvider = Regex("(?i)(no (allowed )?(endpoints?|providers?)( found)?( for [^ ]+)? (that )?(support|can|match|available))")
    private val blockedBy = Regex("(?i)^\\s*([A-Z][\\w .&-]{1,40}?) (blocked|rejected|refused|flagged) (this|the|your) (request|prompt|content|image)")

    /** Class of an image failure, or null for transport/cancel/other failures. */
    fun imageKind(e: NormalizedError): ImageFailureKind? {
        val raw = e.raw + " " + e.message
        return when {
            e.kind == ErrorKind.Cancelled || e.kind == ErrorKind.Interrupted || e.kind == ErrorKind.NetworkError || e.kind == ErrorKind.Timeout -> null
            // FlaK's own check is not a provider's verdict: no correction attempt, no provider reason.
            e.kind == ErrorKind.LocalSafetyRefusal || e.kind == ErrorKind.PromptPreview -> null
            e.kind == ErrorKind.RecoveryRequired -> ImageFailureKind.UNKNOWN_STATUS
            e.kind == ErrorKind.UnsupportedFeature && (raw.contains("pending image job", true) || raw.contains("unknown image generation status", true)) -> ImageFailureKind.UNKNOWN_STATUS
            (e.kind == ErrorKind.ProviderError || e.kind == ErrorKind.EmptyResponse || e.kind == ErrorKind.Unknown) &&
                (raw.contains("unknown image generation status", true) || raw.contains("unknown_status", true)) -> ImageFailureKind.UNKNOWN_STATUS
            e.kind == ErrorKind.RefusedRequestUnchanged -> ImageFailureKind.CONTENT_POLICY
            e.kind == ErrorKind.PromptTooLong || dev.flak.ai.domain.visual.ImagePromptBudget.isLengthRejection(raw) -> ImageFailureKind.PROMPT_TOO_LONG
            dev.flak.ai.domain.visual.ReferenceNotSupported.MARKERS.any { raw.contains(it) } || raw.contains("ReferenceNotSupported") -> ImageFailureKind.REFERENCE_NOT_SUPPORTED
            isContentBlock(e) -> ImageFailureKind.CONTENT_POLICY
            unsupportedParameter.containsMatchIn(raw) -> ImageFailureKind.UNSUPPORTED_PARAMETER
            noProvider.containsMatchIn(raw) -> ImageFailureKind.NO_COMPATIBLE_PROVIDER
            e.kind == ErrorKind.InvalidRequest || e.kind == ErrorKind.ProviderError || (e.status ?: 0) in 400..499 -> ImageFailureKind.PROVIDER_REJECTED
            else -> null
        }
    }

    /**
     * Gateway → downstream provider → reason. OpenRouter names the provider that decided in
     * `error.metadata.provider_name` and/or in the message ("xAI blocked this request…"); then the
     * gateway is not blamed for the provider's decision.
     */
    /** A failure that came through OpenRouter: by the provider's name or its endpoint. */
    fun isOpenRouter(e: NormalizedError): Boolean = e.provider.equals("OpenRouter", true) || e.endpoint.contains("openrouter.ai")

    fun attribution(e: NormalizedError): Attribution {
        val body = runCatching { org.json.JSONObject(e.raw) }.getOrNull()
        val meta = body?.optJSONObject("error")?.optJSONObject("metadata")
        val named = meta?.optString("provider_name")?.takeIf { it.isNotBlank() && it != "null" }
        // OpenRouter's in-stream error chunk names the host that served the model at its top level («"provider":"Alibaba"»): a
        // content refusal there is that host's output filter, not the model's and not OpenRouter's (2026-11-20 20:08, DeepSeek V4.1
        // Flash on Alibaba: «Output data may contain inappropriate content», shown as «OpenRouter: …» and read as DeepSeek's block).
        val servedBy = body?.optString("provider")?.takeIf { it.isNotBlank() && it != "null" && isOpenRouter(e) }
        val text = listOf(e.message, providerMessage(e.raw), meta?.optString("raw").orEmpty()).filter { it.isNotBlank() }
        val fromText = text.firstNotNullOfOrNull { t -> blockedBy.find(t)?.groupValues?.get(1)?.trim() }
        val downstream = named ?: servedBy ?: fromText
        val gateway = e.provider.takeIf { it.isNotBlank() && downstream != null && !it.equals(downstream, true) }
        val all = e.raw + " " + e.message
        val reason =
            when (imageKind(e)) {
                ImageFailureKind.PROMPT_TOO_LONG -> "Prompt too long"
                ImageFailureKind.CONTENT_POLICY -> if (Regex("(?i)(sexual|adult|nsfw|nudity|explicit)").containsMatchIn(all)) "Sexual/adult content policy" else "Content policy"
                ImageFailureKind.UNSUPPORTED_PARAMETER -> "Unsupported parameter"
                ImageFailureKind.NO_COMPATIBLE_PROVIDER -> "No compatible provider"
                ImageFailureKind.REFERENCE_NOT_SUPPORTED -> "Reference image not supported"
                ImageFailureKind.UNKNOWN_STATUS -> "Unknown server status"
                ImageFailureKind.PROVIDER_REJECTED -> "Provider rejected the request"
                null -> ""
            }
        return Attribution(gateway, downstream, reason)
    }

    fun category(e: NormalizedError, noImageModel: Boolean = false): FailureCategory {
        val raw = (reported(e) + " " + e.message)
        return when {
            noImageModel || raw.contains("Модель генерації зображень недоступна") -> FailureCategory.NO_IMAGE_MODEL
            raw.contains("Генерацію зображень вимкнено") || raw.contains("не має підтвердженої можливості генерації") || raw.contains("не підтримує редагування зображень") -> FailureCategory.UNSUPPORTED
            e.kind == ErrorKind.LocalSafetyRefusal -> FailureCategory.LOCAL_SAFETY
            e.kind == ErrorKind.MetadataNotRemoved -> FailureCategory.METADATA_NOT_REMOVED
            e.kind == ErrorKind.PromptPreview -> FailureCategory.PREVIEW_ONLY
            e.kind == ErrorKind.RefusedRequestUnchanged -> FailureCategory.REFUSED_UNCHANGED
            e.kind == ErrorKind.Cancelled -> FailureCategory.CANCELLED
            e.kind == ErrorKind.Interrupted -> FailureCategory.INTERRUPTED
            e.kind == ErrorKind.RecoveryRequired -> FailureCategory.RECOVERY_REQUIRED
            e.kind == ErrorKind.PromptTooLong || (e.status !in setOf(402, 429) && e.kind !in setOf(ErrorKind.RateLimited, ErrorKind.ContextLengthExceeded, ErrorKind.Unauthorized) &&
                dev.flak.ai.domain.visual.ImagePromptBudget.isLengthRejection(raw)) -> FailureCategory.PROMPT_TOO_LONG
            e.kind == ErrorKind.ReferenceTransportFailed -> FailureCategory.REFERENCE_TRANSPORT_FAILED
            e.kind == ErrorKind.ReferenceUnsupported -> FailureCategory.REFERENCE_NOT_SUPPORTED
            e.kind == ErrorKind.ReferentNotFound -> FailureCategory.REFERENT_NOT_FOUND
            e.kind == ErrorKind.AmbiguousReferent -> FailureCategory.AMBIGUOUS_REFERENT
            e.kind == ErrorKind.ImageDecodeFailed -> FailureCategory.IMAGE_DECODE_FAILED
            e.kind == ErrorKind.ImageSerializationFailed -> FailureCategory.IMAGE_SERIALIZATION_FAILED
            e.kind == ErrorKind.InternalError -> FailureCategory.INTERNAL_ERROR
            dev.flak.ai.domain.visual.ReferenceNotSupported.MARKERS.any { raw.contains(it) } -> FailureCategory.REFERENCE_NOT_SUPPORTED
            // Checked before the EmptyResponse kind below: a turn that ended with no text/image/tool
            // call (device evidence: Gemini finishReason=content_filter: PROHIBITED_CONTENT) is always
            // stamped ErrorKind.EmptyResponse regardless of why — but when the reason is actually a
            // safety/content-policy stop, that is what must be shown, never a generic "empty response".
            isContentBlock(e) -> FailureCategory.CONTENT_BLOCKED
            e.kind == ErrorKind.EmptyResponse && e.raw.contains(" $SERVICE_TEXT_ONLY=") -> FailureCategory.MODEL_SERVICE_TEXT
            e.kind == ErrorKind.EmptyResponse -> FailureCategory.EMPTY_RESPONSE
            e.kind == ErrorKind.PhotoPolicyHold -> FailureCategory.PHOTO_POLICY
            unsupportedParameter.containsMatchIn(raw) -> FailureCategory.UNSUPPORTED_PARAMETER
            noProvider.containsMatchIn(raw) -> FailureCategory.NO_COMPATIBLE_PROVIDER
            raw.contains("UnknownHostException") || raw.contains("Unable to resolve host", true) || raw.contains("No address associated", true) -> FailureCategory.DNS
            raw.contains("SSLException") || raw.contains("SSLHandshake") || raw.contains("CertPath") -> FailureCategory.TLS
            e.kind == ErrorKind.Timeout -> FailureCategory.TIMEOUT
            raw.contains("ConnectException") || raw.contains("NoRouteToHostException") -> FailureCategory.NO_CONNECTION
            e.kind == ErrorKind.NetworkError -> FailureCategory.NETWORK
            e.status == 402 -> FailureCategory.INSUFFICIENT_BALANCE
            e.status == 403 -> FailureCategory.ACCESS_DENIED
            e.kind == ErrorKind.Unauthorized -> FailureCategory.AUTH
            e.kind == ErrorKind.RateLimited -> FailureCategory.RATE_LIMIT
            e.kind == ErrorKind.ContextLengthExceeded -> FailureCategory.CONTEXT_TOO_LONG
            // A 404 that names the model missing is the model's (Venice «Model not found», VEN-04), before a bare 404 reads as an
            // endpoint FlaK has no use of.
            modelNotFound.containsMatchIn(raw) -> FailureCategory.MODEL_UNAVAILABLE
            raw.contains("не приймає зображення") || e.kind == ErrorKind.UnsupportedFeature -> FailureCategory.UNSUPPORTED
            e.status == 404 || modelMissing.containsMatchIn(raw) -> FailureCategory.MODEL_UNAVAILABLE
            e.status == 503 -> FailureCategory.MODEL_BUSY
            e.kind == ErrorKind.ServerError || (e.status ?: 0) >= 500 -> FailureCategory.SERVER
            e.kind == ErrorKind.InvalidRequest || e.kind == ErrorKind.ProviderError -> FailureCategory.INVALID_REQUEST
            else -> FailureCategory.UNKNOWN
        }
    }

    fun host(e: NormalizedError): String =
        hostPattern.find(e.raw + " " + e.message)?.groupValues?.get(1)
            ?: runCatching { java.net.URI(e.endpoint).host }.getOrNull().orEmpty()

    /**
     * The user-facing explanation for a photo-policy hold, from FlaK's own internal decision
     * reason (PhotoDecisionEngine). These are FlaK strings, not provider text, so a fixed mapping
     * is honest. Each explanation says only what can actually change the outcome — never a bare
     * "спробуйте ще раз" for a cause retrying cannot lift (section 4).
     */
    fun photoPolicyReason(context: android.content.Context, message: String): String {
        fun t(id: Int) = dev.flak.ai.data.AppLanguageSettings.text(context, id)
        return when {
            message.contains("photo limit", ignoreCase = true) -> t(R.string.fail_policy_limit)
            message.contains("disabled in character settings", ignoreCase = true) -> t(R.string.fail_policy_disabled)
            message.contains("a photo was sent recently", ignoreCase = true) -> t(R.string.fail_policy_recent)
            message.contains("no new visual information", ignoreCase = true) -> t(R.string.fail_policy_same)
            message.contains("only on explicit user request", ignoreCase = true) -> t(R.string.fail_policy_explicit)
            message.contains("no clear reason", ignoreCase = true) -> t(R.string.fail_policy_no_reason)
            else -> message.lineSequence().firstOrNull().orEmpty().take(200)
        }
    }

    /** The failure card's title and explanation in the app's language ([context]); technical fields stay as reported. */
    fun present(context: android.content.Context, e: NormalizedError, operation: FailureOperation, noImageModel: Boolean = false, adaptationTried: Boolean = false,
        /** IMG-160: the refused request was the user's confirmed «Альтернатива» (the first refusal is in `photoAttempts`). */
        alternativeRefused: Boolean = false): FailureView {
        fun t(id: Int, vararg a: Any) = dev.flak.ai.data.AppLanguageSettings.text(context, id, *a)
        val c = category(e, noImageModel)
        val raw = e.raw + " " + e.message
        val provider = e.provider.ifBlank { t(R.string.fail_provider_with) }
        val who = e.provider.ifBlank { t(R.string.fail_provider_who) }
        val host = host(e)
        val (title, explanation) =
            when (c) {
                FailureCategory.NO_CONNECTION, FailureCategory.DNS ->
                    t(R.string.fail_no_connection, provider) to t(R.string.fail_no_connection_body, host.ifBlank { t(R.string.fail_server_to) })
                FailureCategory.NETWORK -> (if (e.provider.isBlank()) t(R.string.connection_network_error) else t(R.string.fail_network, e.provider)) to t(R.string.fail_network_body)
                // Each of FlaK's own waits says what did not come in time (refactor RFC 2.1); a provider's own timeout keeps the old card.
                FailureCategory.TIMEOUT -> when (e.timeoutSource) {
                    TimeoutSource.STREAM_SILENT -> t(R.string.fail_timeout, who) to t(R.string.fail_timeout_stream_body)
                    TimeoutSource.STREAM_STOPPED -> t(R.string.fail_timeout_stopped) to t(R.string.fail_timeout_stopped_body)
                    TimeoutSource.PREPARATION -> t(R.string.fail_timeout_preparation) to t(R.string.fail_timeout_preparation_body)
                    TimeoutSource.SCENE_BRIEF -> t(R.string.fail_timeout_scene) to t(R.string.fail_timeout_scene_body)
                    null -> t(R.string.fail_timeout, who) to t(R.string.fail_timeout_body)
                }
                FailureCategory.TLS -> t(R.string.fail_tls) to t(R.string.fail_tls_body)
                FailureCategory.AUTH -> t(R.string.connection_invalid_key) to t(R.string.fail_auth_body, who)
                FailureCategory.ACCESS_DENIED -> t(R.string.availability_reason_denied) to t(R.string.fail_denied_body, who)
                FailureCategory.RATE_LIMIT -> t(R.string.connection_rate_limited) to t(R.string.fail_rate_body, who)
                FailureCategory.INSUFFICIENT_BALANCE -> t(R.string.fail_balance) to t(R.string.fail_balance_body, who)
                FailureCategory.MODEL_BUSY -> t(R.string.fail_busy) to t(R.string.fail_busy_body, who)
                FailureCategory.MODEL_UNAVAILABLE -> t(R.string.availability_reason_model) to t(R.string.fail_model_body, who)
                FailureCategory.UNSUPPORTED -> t(R.string.fail_unsupported) to e.message.take(200)
                FailureCategory.NO_IMAGE_MODEL -> t(R.string.fail_no_image_model) to t(R.string.fail_no_image_model_body)
                FailureCategory.CONTENT_BLOCKED -> {
                    val attribution = attribution(e)
                    // A text reply is refused by the model's provider, never «the generator» (the user's screenshot, Pixel 10 8.2.2:
                    // Gemini's PROHIBITED_CONTENT on Character 1's reply read «Генератор відхилив запит», FAIL-01).
                    val answer = operation == FailureOperation.ANSWER
                    val rejectedBy = attribution.provider ?: e.provider.ifBlank { t(if (answer) R.string.fail_provider_who else R.string.fail_generator) }
                    val reported = providerMessage(e.raw).takeIf { it.isNotBlank() && it != e.kind.title }?.take(150)
                    // IMG-160 (backup 2026-11-24 06:39): the alternative refused in seconds came back under the first refusal's title,
                    // and «Створити» read as «nothing happened».
                    t(when { answer -> R.string.fail_blocked_answer; alternativeRefused -> R.string.fail_blocked_alternative; else -> R.string.fail_blocked }) to
                        buildString {
                            append(rejectedBy)
                            append(": ")
                            append(reported ?: attribution.reason.ifBlank { t(R.string.fail_content_rules) })
                            if (adaptationTried) append(". ").append(t(R.string.fail_adaptation_refused))
                            // A refused text reply says what helps, as the other cards do (Етап 4: a new user is not left at an
                            // English provider message): another wording, or another model.
                            else if (answer) append(if (endsWith('.')) " " else ". ").append(t(R.string.fail_blocked_answer_hint))
                        }
                }
                FailureCategory.UNSUPPORTED_PARAMETER ->
                    t(R.string.fail_parameters) to
                        (if (e.message.contains(dev.flak.ai.domain.visual.ImageParameterUnsupported.MARKER)) e.message.take(200) else (t(R.string.fail_parameters_body) + " " + e.message.lineSequence().firstOrNull().orEmpty().take(160)).trim())
                FailureCategory.REFERENCE_NOT_SUPPORTED ->
                    when {
                        raw.contains(dev.flak.ai.domain.visual.ReferenceNotSupported.NO_PREVIOUS) -> t(R.string.fail_no_base_image) to t(R.string.fail_no_base_image_body)
                        raw.contains(dev.flak.ai.domain.visual.ReferenceNotSupported.PREVIOUS) -> t(R.string.fail_no_previous) to t(R.string.fail_no_previous_body)
                        raw.contains(dev.flak.ai.domain.visual.ReferenceNotSupported.ATTACHED) -> t(R.string.err_kind_reference_unsupported) to e.message.lineSequence().firstOrNull().orEmpty().take(200)
                        raw.contains(dev.flak.ai.domain.visual.ReferenceNotSupported.MESSAGE) -> t(R.string.fail_no_reference) to t(R.string.fail_choose_compatible)
                        else -> t(R.string.err_kind_reference_unsupported) to e.message.lineSequence().firstOrNull().orEmpty().take(200).ifBlank { t(R.string.fail_choose_compatible) }
                    }
                FailureCategory.NO_COMPATIBLE_PROVIDER -> t(R.string.fail_no_provider) to e.message.lineSequence().firstOrNull().orEmpty().take(200)
                FailureCategory.REFERENCE_TRANSPORT_FAILED -> t(R.string.fail_reference_transport) to e.message.take(200)
                FailureCategory.REFERENT_NOT_FOUND -> t(R.string.fail_referent_missing) to e.message.take(200)
                FailureCategory.AMBIGUOUS_REFERENT -> t(R.string.fail_referent_ambiguous) to e.message.take(200)
                FailureCategory.IMAGE_DECODE_FAILED -> t(R.string.fail_decode) to e.message.take(200)
                FailureCategory.IMAGE_SERIALIZATION_FAILED -> t(R.string.fail_save) to e.message.take(200)
                FailureCategory.INTERNAL_ERROR -> t(R.string.fail_internal) to e.message.lineSequence().firstOrNull().orEmpty().take(200)
                FailureCategory.CONTEXT_TOO_LONG -> t(R.string.fail_context) to t(R.string.fail_context_body)
                FailureCategory.PROMPT_TOO_LONG -> t(R.string.fail_prompt) to t(R.string.fail_prompt_body, e.message.take(170))
                FailureCategory.SERVER -> t(R.string.fail_server, who) to t(R.string.fail_server_body, e.status?.let { " $it" } ?: "")
                FailureCategory.INVALID_REQUEST -> t(R.string.fail_invalid, who) to e.message.lineSequence().firstOrNull().orEmpty().take(200)
                FailureCategory.CANCELLED -> t(if (operation == FailureOperation.IMAGE) R.string.fail_image_stopped else R.string.fail_stopped) to ""
                FailureCategory.INTERRUPTED -> t(R.string.fail_interrupted) to t(R.string.fail_interrupted_body)
                FailureCategory.RECOVERY_REQUIRED -> t(R.string.fail_recovery) to t(R.string.fail_recovery_body)
                FailureCategory.EMPTY_RESPONSE -> t(R.string.fail_empty, who) to t(R.string.fail_empty_body)
                FailureCategory.MODEL_SERVICE_TEXT -> t(R.string.fail_service_text) to t(R.string.fail_service_text_body)
                FailureCategory.PHOTO_POLICY -> t(R.string.fail_photo_policy) to photoPolicyReason(context, e.message)
                FailureCategory.LOCAL_SAFETY -> t(R.string.fail_local_safety) to t(R.string.fail_local_safety_body)
                FailureCategory.METADATA_NOT_REMOVED -> t(R.string.fail_metadata) to t(R.string.fail_metadata_body,
                    t(dev.flak.ai.ui.components.MetadataLabels.metadataReason(e.message)))
                FailureCategory.PREVIEW_ONLY -> t(R.string.fail_prompt_preview) to t(R.string.fail_prompt_preview_body)
                FailureCategory.REFUSED_UNCHANGED -> t(R.string.fail_refused_unchanged) to t(R.string.fail_refused_unchanged_body)
                FailureCategory.UNKNOWN -> t(R.string.fail_unknown) to e.message.lineSequence().firstOrNull().orEmpty().take(200)
            }
        val typeLabel =
            when (c) {
                FailureCategory.DNS -> "DNS resolution failure"
                FailureCategory.NO_CONNECTION -> "Connection failed"
                FailureCategory.NETWORK -> "Network I/O failure"
                FailureCategory.TIMEOUT -> "Timeout"
                FailureCategory.TLS -> "TLS/SSL failure"
                FailureCategory.INTERRUPTED -> "Interrupted (app process ended)"
                FailureCategory.RECOVERY_REQUIRED -> "Remote request status unknown"
                FailureCategory.CONTENT_BLOCKED -> "Provider content policy"
                FailureCategory.UNSUPPORTED_PARAMETER -> "Unsupported parameter"
                FailureCategory.REFERENCE_NOT_SUPPORTED -> "Reference image not supported"
                FailureCategory.REFERENCE_TRANSPORT_FAILED -> "Reference transport failed"
                FailureCategory.REFERENT_NOT_FOUND -> "Image referent not found"
                FailureCategory.AMBIGUOUS_REFERENT -> "Ambiguous image referent"
                FailureCategory.IMAGE_DECODE_FAILED -> "Image decode failed"
                FailureCategory.IMAGE_SERIALIZATION_FAILED -> "Image serialization failed"
                FailureCategory.NO_COMPATIBLE_PROVIDER -> "No compatible provider"
                FailureCategory.EMPTY_RESPONSE -> "Empty response"
                FailureCategory.MODEL_SERVICE_TEXT -> "Model wrote only service text"
                FailureCategory.LOCAL_SAFETY -> "FlaK local check (not sent to a provider)"
                FailureCategory.METADATA_NOT_REMOVED -> "Metadata not removed (not sent)"
                FailureCategory.REFUSED_UNCHANGED -> "Same refused request (not sent again)"
                FailureCategory.INSUFFICIENT_BALANCE -> "Insufficient balance (402)"
                FailureCategory.MODEL_BUSY -> "Model at capacity or offline (503)"
                else -> e.kind.name
            }
        val who2 = if (operation == FailureOperation.IMAGE || c == FailureCategory.CONTENT_BLOCKED) attribution(e) else Attribution(null, null, "")
        return FailureView(c, title, explanation, operation, e.provider, host, typeLabel, e.raw.ifBlank { e.message }, e.status, e.requestId, gateway = who2.gateway.orEmpty(), downstream = who2.provider.orEmpty(), reason = who2.reason,
            source = source(e, c))
    }

    /**
     * Who a failure came from. A provider decision needs evidence of a provider answer (an HTTP
     * status, a provider stream that ended in a refusal, a provider-side condition); everything
     * FlaK decided itself is LOCAL, and a request or answer that did not get through is TRANSPORT.
     */
    fun source(e: NormalizedError, c: FailureCategory = category(e)): FailureSource = when {
        c.network || c == FailureCategory.INTERRUPTED || c == FailureCategory.RECOVERY_REQUIRED -> FailureSource.TRANSPORT
        c == FailureCategory.LOCAL_SAFETY || c == FailureCategory.METADATA_NOT_REMOVED || c == FailureCategory.PREVIEW_ONLY || c == FailureCategory.REFUSED_UNCHANGED || c == FailureCategory.CANCELLED || c == FailureCategory.PHOTO_POLICY || c == FailureCategory.NO_IMAGE_MODEL ||
            c == FailureCategory.REFERENT_NOT_FOUND || c == FailureCategory.AMBIGUOUS_REFERENT || c == FailureCategory.REFERENCE_TRANSPORT_FAILED ||
            c == FailureCategory.IMAGE_SERIALIZATION_FAILED || c == FailureCategory.INTERNAL_ERROR -> FailureSource.LOCAL
        e.status != null -> FailureSource.PROVIDER
        e.kind == ErrorKind.ProviderError || (e.provider.isNotBlank() && e.kind == ErrorKind.InvalidRequest) -> FailureSource.PROVIDER
        c == FailureCategory.CONTENT_BLOCKED || c == FailureCategory.EMPTY_RESPONSE || c == FailureCategory.MODEL_SERVICE_TEXT || c == FailureCategory.AUTH || c == FailureCategory.RATE_LIMIT ||
            c == FailureCategory.SERVER || c == FailureCategory.MODEL_UNAVAILABLE || c == FailureCategory.NO_COMPATIBLE_PROVIDER ||
            c == FailureCategory.UNSUPPORTED_PARAMETER || c == FailureCategory.CONTEXT_TOO_LONG || c == FailureCategory.IMAGE_DECODE_FAILED ||
            c in setOf(FailureCategory.INSUFFICIENT_BALANCE, FailureCategory.MODEL_BUSY, FailureCategory.ACCESS_DENIED) ||
            (c == FailureCategory.INVALID_REQUEST && (e.provider.isNotBlank() || e.endpoint.isNotBlank())) -> FailureSource.PROVIDER
        else -> FailureSource.LOCAL
    }
}
