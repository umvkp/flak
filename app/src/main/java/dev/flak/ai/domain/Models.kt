package dev.flak.ai.domain

import java.io.BufferedReader
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import org.json.JSONArray
import org.json.JSONObject

enum class Protocol {
    OPENAI,
    ANTHROPIC,
    GEMINI,
}

enum class GenerationState {
    Idle,
    Preparing,
    Connecting,
    Thinking,
    Streaming,
    ToolCall,
    Completed,
    Failed,
    Cancelled,
}

enum class ResearchState {
    Draft,
    Planning,
    PlanReady,
    Running,
    Synthesizing,
    Completed,
    Failed,
    Cancelled,
}

enum class ContextStrategy {
    FULL,
    LAST_N_MESSAGES,
    TOKEN_WINDOW,
    SUMMARY_PLUS_RECENT,
}

/**
 * Normalized capability model. The first five fields keep their historical positions; the rest are
 * derived from provider metadata (or user-declared for providers without a catalog).
 */
data class Capabilities(
    val vision: Boolean = false,
    val images: Boolean = false,
    val video: Boolean = false,
    val tools: Boolean = false,
    val reasoning: Boolean = false,
    val parameters: Set<String> = emptySet(),
    val text: Boolean = true,
    val streaming: Boolean = true,
    val imageEditing: Boolean = false,
    val structuredOutput: Boolean = false,
    val embeddings: Boolean = false,
    val webSearch: Boolean = false,
    val files: Boolean = false,
    val audio: Boolean = false,
    val voice: Boolean = false,
    /** The model reads a video the user attaches (its catalog lists «video» among input modalities). */
    val videoInput: Boolean = false,
) {
    val supportsText get() = text
    val supportsStreaming get() = streaming
    val supportsVision get() = vision
    val supportsImageGeneration get() = images
    val supportsImageEditing get() = imageEditing
    val supportsVideoGeneration get() = video
    val supportsTools get() = tools
    val supportsReasoning get() = reasoning
    val supportsStructuredOutput get() = structuredOutput
    val supportsEmbeddings get() = embeddings
    val supportsFiles get() = files
    /** Audio input only; audio output, realtime voice and video are separate (see [capabilityMatrix]). */
    val supportsAudio get() = audio
    val supportsAudioInput get() = audio
    val supportsWebSearch get() = webSearch
    val supportsVoice get() = voice
}

data class CatalogModel(
    val id: String,
    val name: String,
    val description: String = "",
    val context: Int = 0,
    val capabilities: Capabilities = Capabilities(),
    val raw: String = "{}",
)

/**
 * One provider-independent turn. Content parts are kept apart until the provider adapter:
 * [images] are image inputs (data URLs, never text), [documents] are extracted file texts
 * (name → text), [text] is the user's own words, sent verbatim.
 */
/**
 * [perTurn]: the system turn with this request's changing context (state, time, memories, open topics),
 * placed right before the message it answers so everything above it stays a cacheable prefix
 * ([dev.flak.ai.domain.context.ContextAssembler], [cacheLayout]).
 */
/**
 * One message of a request. [note] is FlaK's own note about a past turn (what a photo or video turn delivered, a reply
 * that was not the character's, another participant's words): it travels outside the assistant's role ([cacheLayout]).
 */
data class Turn(val role: String, val text: String, val images: List<String> = emptyList(), val documents: List<Pair<String, String>> = emptyList(), val perTurn: Boolean = false,
    val note: Boolean = false,
    /** Videos the user attached to this turn, as data URLs (VIDEO-01). */
    val videos: List<String> = emptyList(),
    /** The user's voice message, base64 WAV, for a model that hears audio (VOICE-01). */
    val audios: List<String> = emptyList())

data class ToolSpec(val name: String, val description: String, val schema: JSONObject)

data class ToolCall(val id: String, val name: String, val arguments: String)

data class Citation(
    val url: String,
    val title: String = "",
    val snippet: String = "",
    val date: String = "",
    val retrieved: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject =
        JSONObject()
            .put("url", url)
            .put("title", title)
            .put("snippet", snippet)
            .put("date", date)
            .put("retrieved", retrieved)

    val domain: String
        get() = url.substringAfter("://").substringBefore('/').substringBefore('?').removePrefix("www.")

    /**
     * The site this source is, as a reader names it: its domain, or — behind a search engine's redirect, whose domain is the
     * engine's (Gemini's grounding links on vertexaisearch.cloud.google.com) — the site its title names (UI-60).
     */
    val site: String
        get() = domain.takeUnless { it in REDIRECT_HOSTS } ?: title.trim().removePrefix("www.").takeIf { HOST_NAME.matches(it) } ?: domain

    companion object {
        /** Hosts that only redirect to a source: their domain names no site. */
        private val REDIRECT_HOSTS = setOf("vertexaisearch.cloud.google.com")

        /** A host name as a reader writes it: «we.ua», «microsoft.github.io», «london.укр». */
        val HOST_NAME = Regex("""(?i)(?:[\p{L}\d](?:[\p{L}\d-]{0,61}[\p{L}\d])?\.)+\p{L}{2,24}""")

        fun from(o: JSONObject) =
            Citation(
                o.optString("url"),
                o.optString("title"),
                o.optString("snippet", o.optString("content")),
                o.optString("date"),
                o.optLong("retrieved", System.currentTimeMillis()),
            )
    }
}

sealed interface StreamEvent {
    data class Text(val value: String) : StreamEvent

    /**
     * The model is producing private reasoning. Only the size is exposed; the content is never
     * displayed or stored (see the product rule on chain-of-thought).
     */
    data class Reasoning(val characters: Int) : StreamEvent

    data class Usage(val raw: String) : StreamEvent

    data class Tool(val call: ToolCall) : StreamEvent

    data class Cite(val citation: Citation) : StreamEvent

    /** Image returned inline by a chat model (data URL or HTTPS URL). */
    data class Image(val url: String) : StreamEvent

    /** [native] is the upstream model's own reason when the router names it (OpenRouter's `native_finish_reason`: Gemini's MALFORMED_FUNCTION_CALL, MAX_TOKENS…). */
    data class Finish(val reason: String, val native: String = "") : StreamEvent

    /** Which upstream provider served the answer (OpenRouter names it in every chunk): what a refusal or a misreading came from. */
    data class Served(val provider: String) : StreamEvent

    /** Opaque provider blocks that must be echoed back in a tool loop (e.g. signed thinking). */
    data class Opaque(val block: JSONObject) : StreamEvent

    data object Done : StreamEvent

    /**
     * Transport progress of the request (not model output): lets the UI say "connecting" only while
     * a connection is being set up and "thinking" once the request is with the provider.
     */
    data class Network(val stage: NetStage, val at: Long = System.currentTimeMillis()) : StreamEvent
}

enum class ErrorKind(val title: String) {
    NetworkError("Немає з'єднання з провайдером"),
    Timeout("Час очікування вичерпано"),
    Unauthorized("Недійсний або відхилений API-ключ"),
    RateLimited("Перевищено ліміт запитів"),
    ProviderError("Провайдер повернув помилку"),
    InvalidRequest("Провайдер відхилив запит"),
    ContextLengthExceeded("Контекст завеликий для моделі"),
    PromptTooLong("Промпт завеликий для генератора зображень"),
    UnsupportedFeature("Функція або endpoint не підтримується"),
    ServerError("Помилка сервера провайдера"),
    Cancelled("Скасовано"),
    /** The app process ended before the provider answered; nothing was received. */
    Interrupted("Генерацію перервано"),
    RecoveryRequired("Статус генерації на сервері невідомий"),
    /** The provider ended the turn with no visible text, image or tool result — never a silent success. */
    EmptyResponse("Модель не повернула жодної відповіді"),
    /**
     * A Character-photo policy hold reached the user's own request path (section 4 error taxonomy):
     * FlaK's photo policy decided not to send (photo type disabled in the character's settings,
     * conversation photo limit). A decision with a specific cause — never an empty provider
     * response and never an internal bug; retrying cannot lift it, so the UI must not offer Retry.
     */
    PhotoPolicyHold("Фото обмежено політикою персонажа"),
    ReferenceTransportFailed("Не вдалося передати потрібне зображення"),
    ReferenceUnsupported("Модель не підтримує потрібний референс"),
    ReferentNotFound("Зображення не знайдено в цьому чаті"),
    AmbiguousReferent("Потрібно уточнити зображення"),
    ImageDecodeFailed("Отримане зображення пошкоджене"),
    ImageSerializationFailed("Не вдалося зберегти зображення"),
    InternalError("Внутрішня помилка FlaK"),
    /** FlaK's own check stopped the request before any provider call; never a provider's decision. */
    LocalSafetyRefusal("FlaK не надіслав цей запит"),
    /** «Метадані файлів»: a file's metadata could not be removed, so the file was not sent (fail closed). */
    MetadataNotRemoved("Метадані файлу не видалено"),
    /** The provider already refused exactly this image request for its content; FlaK did not send it again (IMG-05). */
    RefusedRequestUnchanged("Той самий відхилений запит не надіслано вдруге"),
    /** Developer «prompt only»: the photo's prompt was built and not sent (PhotoPromptPreview). */
    PromptPreview("Лише промпт: генератору не надіслано"),
    Unknown("Невідома помилка");

    companion object {
        fun of(name: String?): ErrorKind = entries.find { it.name == name } ?: Unknown
    }
}

open class ApiFailure(
    val kind: String,
    val raw: String,
    val status: Int? = null,
    val endpoint: String = "",
    val requestId: String = "",
    val provider: String = "",
    /**
     * VEN-04: how long the provider said to wait before asking again, in ms, read from its answer's headers ([retryAfterMs]); null
     * when it said nothing.
     */
    val retryAfterMs: Long? = null,
) : Exception(kind) {
    val errorKind
        get() = ErrorKind.of(kind)

    val details
        get() =
            "$kind\nProvider: ${provider.ifBlank { "—" }}\nHTTP: ${status ?: "—"}\n$endpoint\nRequest ID: ${requestId.ifBlank { "—" }}\n$raw"
}

/**
 * VEN-04: the wait a rate-limited or busy answer names — Venice's `x-ratelimit-reset-requests` (a Unix time in milliseconds, when
 * its window clears; docs.venice.ai «Rate limiting»), else the standard `Retry-After` (seconds or an HTTP date). Null when neither is
 * there or it is already past.
 */
fun retryAfterMs(header: (String) -> String?, now: Long = System.currentTimeMillis()): Long? {
    header("x-ratelimit-reset-requests")?.trim()?.toLongOrNull()?.let { at ->
        // Milliseconds as documented; a value in seconds (ten digits) is read as seconds, never as 1970.
        val ms = if (at < 100_000_000_000L) at * 1000 else at
        return (ms - now).takeIf { it > 0 }
    }
    val after = header("Retry-After")?.trim() ?: return null
    after.toLongOrNull()?.let { return (it * 1000).takeIf { ms -> ms > 0 } }
    return runCatching { java.time.ZonedDateTime.parse(after, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now }
        .getOrNull()?.takeIf { it > 0 }
}

/** Stored with a failed message so the UI can show a short text plus expandable diagnostics. */
/** Words of an IOException that cut an open connection (see [NormalizedError.connectionDropped]). */
private val DROPPED = listOf("connection abort", "connection reset", "broken pipe", "unexpected end of stream", "stream was reset", "Socket closed")

data class NormalizedError(
    val kind: ErrorKind,
    val message: String,
    val provider: String = "",
    val endpoint: String = "",
    val status: Int? = null,
    val requestId: String = "",
    val raw: String = "",
) {
    /** Fills the endpoint from the provider's base URL when the failure itself had none (DNS, connect). */
    fun orEndpoint(url: String): NormalizedError = if (endpoint.isBlank() && url.isNotBlank()) copy(endpoint = url) else this

    /**
     * An open connection was cut (network change, power saving, the server closing it), as
     * opposed to a provider that could not be reached at all. Its OS text («Software caused
     * connection abort») explains nothing to the user; the text already received stays.
     */
    val connectionDropped: Boolean
        get() = kind == ErrorKind.NetworkError && DROPPED.any { raw.contains(it, ignoreCase = true) || message.contains(it, ignoreCase = true) }

    /** Which of FlaK's own waits ran out (refactor RFC 2.1, T1/T2/T3); null for any other timeout or failure. */
    val timeoutSource: TimeoutSource?
        get() = if (kind != ErrorKind.Timeout) null else TimeoutSource.entries.firstOrNull { raw.contains(it.marker) }

    fun toJson(): JSONObject =
        JSONObject()
            .put("kind", kind.name)
            .put("message", message)
            .put("provider", provider)
            .put("endpoint", endpoint)
            .put("status", status ?: JSONObject.NULL)
            .put("requestId", requestId)
            .put("raw", raw)

    companion object {
        fun from(o: JSONObject?): NormalizedError? =
            o?.let {
                NormalizedError(
                    ErrorKind.of(it.optString("kind")),
                    it.optString("message"),
                    it.optString("provider"),
                    it.optString("endpoint"),
                    if (it.isNull("status")) null else it.optInt("status"),
                    it.optString("requestId"),
                    it.optString("raw"),
                )
            }
    }
}

/**
 * The three waits that all used to end in the same «Час очікування вичерпано» card (refactor RFC 2.1). Each is stamped
 * into [NormalizedError.raw] as [marker], so the card, the details and a backup tell them apart without parsing text.
 */
enum class TimeoutSource {
    /** T1: the stream gave no event for `ChatEngine.streamIdleTimeout` before a word of the answer. */
    STREAM_SILENT,
    /** T1, later: the model stopped in the middle of its answer; what came is kept (RFC 5.4.5). */
    STREAM_STOPPED,
    /** T2: a stage before the model call (scope, photo decision, context) ran past `contextPreparationTimeoutMs`. */
    PREPARATION,
    /** T3: the photo's scene brief did not come (in time, or at all); no generator was called. */
    SCENE_BRIEF;

    val marker: String get() = "timeoutSource=$name"
}

/** Maps any failure to the normalized model without inventing details. */
fun Throwable.normalized(provider: String = ""): NormalizedError =
    when (this) {
        is dev.flak.ai.network.ChatTransportFailure ->
            cause?.normalized(provider) ?: NormalizedError(ErrorKind.NetworkError, message ?: ErrorKind.NetworkError.title, provider)
        is ApiFailure ->
            NormalizedError(
                errorKind,
                providerMessage(raw).ifBlank { errorKind.title },
                this.provider.ifBlank { provider },
                endpoint,
                status,
                requestId,
                raw,
            )
        is dev.flak.ai.domain.visual.ImageReferentMissing ->
            NormalizedError(if (ambiguous) ErrorKind.AmbiguousReferent else ErrorKind.ReferentNotFound, message ?: ErrorKind.ReferentNotFound.title, provider, raw = candidateIds.joinToString(","))
        is dev.flak.ai.domain.privacy.MetadataNotRemoved ->
            NormalizedError(ErrorKind.MetadataNotRemoved, reason.name, provider, raw = message.orEmpty())
        is dev.flak.ai.domain.visual.ReferenceTransportFailed ->
            NormalizedError(ErrorKind.ReferenceTransportFailed, message ?: ErrorKind.ReferenceTransportFailed.title, provider)
        is dev.flak.ai.domain.visual.ReferenceNotSupported ->
            NormalizedError(ErrorKind.ReferenceUnsupported, message ?: ErrorKind.ReferenceUnsupported.title, provider)
        is dev.flak.ai.domain.visual.ImageDecodeFailed ->
            NormalizedError(ErrorKind.ImageDecodeFailed, message ?: ErrorKind.ImageDecodeFailed.title, provider)
        is dev.flak.ai.domain.visual.ImageSerializationFailed ->
            NormalizedError(ErrorKind.ImageSerializationFailed, message ?: ErrorKind.ImageSerializationFailed.title, provider)
        is dev.flak.ai.domain.visual.RefusedRequestUnchanged ->
            NormalizedError(ErrorKind.RefusedRequestUnchanged, message ?: ErrorKind.RefusedRequestUnchanged.title, provider)
        // The scene brief did not answer: what failed is what the user is told (a network failure, a timeout).
        is dev.flak.ai.domain.visual.ScenePreparationFailed ->
            (cause?.normalized(provider) ?: NormalizedError(ErrorKind.Timeout, ErrorKind.Timeout.title, provider))
                // What failed is the scene's description, before any generator: said in the details as such.
                .let { it.copy(message = message ?: it.message,
                    raw = if (it.kind == ErrorKind.Timeout) "${it.raw} ${TimeoutSource.SCENE_BRIEF.marker}".trim() else it.raw) }
        // A refused photo the user asked to rework that could not be rewritten: nothing went out, the refusal stands.
        is dev.flak.ai.domain.visual.RevisionUnavailable ->
            NormalizedError(ErrorKind.RefusedRequestUnchanged, message ?: ErrorKind.RefusedRequestUnchanged.title, provider)
        is dev.flak.ai.domain.visual.PhotoPromptPreviewOnly ->
            NormalizedError(ErrorKind.PromptPreview, message ?: ErrorKind.PromptPreview.title, provider)
        is dev.flak.ai.domain.visual.PromptTooLong ->
            NormalizedError(ErrorKind.PromptTooLong, message ?: ErrorKind.PromptTooLong.title, provider)
        is dev.flak.ai.domain.visual.ImageEmptyResult ->
            NormalizedError(ErrorKind.EmptyResponse, message ?: ErrorKind.EmptyResponse.title, provider)
        is kotlinx.coroutines.CancellationException ->
            NormalizedError(ErrorKind.Cancelled, ErrorKind.Cancelled.title, provider)
        is SocketTimeoutException ->
            NormalizedError(ErrorKind.Timeout, message ?: ErrorKind.Timeout.title, provider)
        is InterruptedIOException ->
            NormalizedError(ErrorKind.Timeout, message ?: ErrorKind.Timeout.title, provider)
        is UnknownHostException,
        is SSLException,
        is IOException ->
            NormalizedError(
                ErrorKind.NetworkError,
                message ?: ErrorKind.NetworkError.title,
                provider,
                raw = "${javaClass.simpleName}: ${message.orEmpty()}",
            )
        is IllegalArgumentException,
        is IllegalStateException ->
            if (message?.let { "Invalid MP4 body" in it || "Empty video" in it || "Invalid video content type" in it || "Missing video body" in it } == true) {
                NormalizedError(ErrorKind.ImageDecodeFailed, message!!, provider, raw = message!!)
            } else {
                NormalizedError(
                    ErrorKind.InternalError,
                    message ?: javaClass.simpleName,
                    provider,
                    raw = "${javaClass.simpleName}: ${message.orEmpty()}",
                )
            }
        else ->
            NormalizedError(
                ErrorKind.InternalError,
                message ?: javaClass.simpleName,
                provider,
                raw = "${javaClass.simpleName}: ${message.orEmpty()}",
            )
    }

/** Extracts the human message a provider put in a JSON error body, if any. */
fun providerMessage(raw: String): String =
    runCatching {
            val o = JSONObject(raw)
            val error = o.opt("error")
            when (error) {
                is JSONObject ->
                    error.optString("message").ifBlank {
                        error.optJSONObject("metadata")?.optString("raw").orEmpty()
                    }
                is String -> error
                // Cloudflare's API envelope: {"success":false,"errors":[{"code":…,"message":…}]}.
                else -> o.optString("message").ifBlank {
                    o.optJSONArray("errors")?.let { e -> (0 until e.length()).mapNotNull { e.optJSONObject(it)?.optString("message")?.takeIf(String::isNotBlank) }.joinToString("; ") }.orEmpty()
                }
            }
        }
        .getOrDefault("")
        .take(600)

fun errorKind(code: Int, body: String): String =
    when {
        // NET-03 (audit 9.5.0): the status and a context overflow first. «…rate limit of 30,000 input tokens per minute» (429), «Prompt
        // tokens limit exceeded» (402) and «maximum context length … tokens» read as «the prompt is too long for the image generator».
        // A 401/403 that refuses the content is the provider's decision on the request, never a bad key
        // (Gemini's in-stream 403 PROHIBITED_CONTENT marked the model «Недійсний API-ключ», FAIL-02).
        (code == 401 || code == 403) && !FailurePresenter.refusesContent(body) -> "Unauthorized"
        code == 429 -> "RateLimited"
        code == 402 -> "InvalidRequest"
        body.contains("context_length", true) ||
            body.contains("maximum context", true) ||
            body.contains("context window", true) ||
            body.contains("too many tokens", true) -> "ContextLengthExceeded"
        dev.flak.ai.domain.visual.ImagePromptBudget.isLengthRejection(body) -> "PromptTooLong"
        code == 408 || code == 504 -> "Timeout"
        code == 404 || code == 405 || code == 501 -> "UnsupportedFeature"
        code >= 500 -> "ServerError"
        code in 400..499 -> "InvalidRequest"
        else -> "ProviderError"
    }

/** SSE frames can span multiple data lines; comments and other fields are ignored. */
/** Stages of one HTTP request as reported by OkHttp (see `NetworkStages`). */
enum class NetStage {
    STARTED,
    DNS_STARTED,
    DNS_FINISHED,
    CONNECTED,
    SENT,
    HEADERS,
    FIRST_BYTE,
}

/**
 * Reads server-sent events line by line and hands each event to [consume] as soon as its blank
 * line arrives (nothing is accumulated across events). [onLine] sees every raw line, including
 * keep-alive comments such as ": OPENROUTER PROCESSING". Nothing is read after the event [isLast] names: a server may hold the
 * connection open after the end of the reply (NET-06).
 */
fun readSse(reader: BufferedReader, onLine: (String) -> Unit = {}, isLast: (String) -> Boolean = { false }, consume: (String) -> Unit) {
    val data = mutableListOf<String>()
    while (true) {
        val line = reader.readLine() ?: break
        onLine(line)
        if (line.isEmpty()) {
            if (data.isNotEmpty()) {
                val event = data.joinToString("\n")
                consume(event)
                if (isLast(event)) return
                data.clear()
            }
        } else if (line.startsWith("data:")) data += line.substring(5).removePrefix(" ")
    }
    if (data.isNotEmpty()) consume(data.joinToString("\n"))
}

/** Rough token estimate (≈3 chars per token for mixed Cyrillic/Latin text); never billed. */
fun estimateTokens(text: String): Int = (text.length + 2) / 3

fun contextTurns(
    turns: List<Turn>,
    strategy: ContextStrategy,
    limit: Int,
    summary: String = "",
): List<Turn> {
    val system = turns.filter { it.role == "system" }
    val messages = turns.filter { it.role != "system" }
    return when (strategy) {
        ContextStrategy.FULL -> turns
        ContextStrategy.LAST_N_MESSAGES -> system + messages.takeLast(limit.coerceAtLeast(1))
        ContextStrategy.SUMMARY_PLUS_RECENT ->
            system +
                (if (summary.isBlank()) emptyList()
                else listOf(Turn("system", "Earlier conversation summary:\n$summary"))) +
                messages.takeLast(limit.coerceAtLeast(1))
        ContextStrategy.TOKEN_WINDOW -> {
            var used = system.sumOf { estimateTokens(it.text) + 1 }
            system +
                messages
                    .asReversed()
                    .takeWhile {
                        used += estimateTokens(it.text) + 1 + it.images.size * 800
                        used <= limit
                    }
                    .asReversed()
        }
    }
}

val reservedParameters =
    setOf(
        "model",
        "messages",
        "contents",
        "stream",
        "system",
        "tools",
        "prompt",
        "input_references",
    )

fun mergeParameters(base: JSONObject, raw: String, allowed: Set<String>? = null): JSONObject {
    val extra = JSONObject(raw.ifBlank { "{}" })
    extra.keys().forEach { key ->
        require(key !in reservedParameters) { "$key is controlled by the application" }
        require(allowed == null || key in allowed || key == "provider") {
            "Unsupported parameter: $key"
        }
        val value = extra.get(key)
        val existing = base.opt(key)
        // Objects merge one level deep so raw JSON can extend (not erase) typed settings.
        if (value is JSONObject && existing is JSONObject)
            value.keys().forEach { existing.put(it, value.get(it)) }
        else base.put(key, value)
    }
    return base
}

fun redact(text: String, secrets: List<String>): String =
    secrets.filter { it.length >= 4 }.fold(text) { value, key -> value.replace(key, "••••••••") }

fun JSONArray.strings(): List<String> = (0 until length()).map { optString(it) }
