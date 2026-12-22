package dev.flak.ai.network

import dev.flak.ai.data.*
import dev.flak.ai.data.Credentials
import dev.flak.ai.domain.*
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.*

/** Lists models with normalized capability metadata. */
interface ModelDiscoveryProvider {
    suspend fun models(config: ProviderEntity): List<CatalogModel>
}

/** Streams chat completions as normalized [StreamEvent]s. */
interface ChatProvider {
    fun chat(config: ProviderEntity, request: ChatRequest): Flow<StreamEvent>
}

/** A failed chat POST can be retried only while its headers definitely have not started. */
class ChatTransportFailure(val requestMayHaveStarted: Boolean, cause: IOException) : IOException(cause.message, cause)

/** Tool calling is decided per model; providers without it never receive a tool schema. */
interface ToolCapableProvider {
    fun supportsTools(config: ProviderEntity, model: ModelInfo?): Boolean =
        model?.capabilities?.tools == true
}

data class ImageRequest(
    val model: ModelInfo,
    val prompt: String,
    /** data: URLs or HTTPS URLs. */
    val references: List<String> = emptyList(),
    /** Typed, capability-checked parameters (aspect_ratio, n, seed, …). */
    val parameters: JSONObject = JSONObject(),
    val rawParameters: String = "{}",
    /** Elapsed network phase measurements; no payload, prompt or credentials. */
    val networkStage: ((String, Long) -> Unit)? = null,
    /** Sanitized response metadata for local diagnostics; never contains the prompt or key. */
    val responseMetadata: ((String, String) -> Unit)? = null,
)

data class ImageResult(
    /** data: URLs or HTTPS URLs as returned by the provider. */
    val images: List<Pair<String, String>>,
    val usage: JSONObject?,
    val text: String = "",
)

/** Older OpenRouter configurations inherited the OpenAI path before its image endpoint existed. */
internal fun imageRequestPath(config: ProviderEntity): String =
    if (config.baseUrl.contains("openrouter.ai") && config.imagePath.trim('/') == "images/generations") "images"
    else config.imagePath

private val IMAGE_RESPONSE_KEY = Regex("[A-Za-z0-9_-]{1,40}")

/** A helper request's Usage row: the upstream that answered it (OpenRouter `provider`) and the reasoning effort FlaK asked for. */
const val SERVED_BY = "flak_served_by"
const val REASONING_ASKED = "flak_reasoning_asked"

interface ImageProvider {
    suspend fun generateImages(config: ProviderEntity, request: ImageRequest): ImageResult
}

interface EmbeddingProvider {
    suspend fun embed(config: ProviderEntity, model: String, inputs: List<String>): List<FloatArray>
}

interface AiProvider :
    ModelDiscoveryProvider, ChatProvider, ImageProvider, EmbeddingProvider, ToolCapableProvider {
    /** Convenience for callers that only need text streaming with raw parameters. */
    fun stream(
        config: ProviderEntity,
        model: String,
        messages: JSONArray,
        parameters: String = "{}",
        tools: List<ToolSpec> = emptyList(),
    ): Flow<StreamEvent> =
        chat(config, ChatRequest(model, messages, tools, rawParameters = parameters))
}

/** Network Inspector: the latest requests that do the work (POST…) and, apart from them, the latest catalog reads (GET). */
private const val INSPECTED_WORK = 10
private const val INSPECTED_READS = 6
private const val MAX_ERROR_BYTES = 1024 * 1024
private const val MAX_PROVIDER_BYTES = 64 * 1024 * 1024
private const val MAX_VIDEO_BYTES = 250L * 1024 * 1024

data class Inspection(
    val provider: String,
    val model: String,
    val endpoint: String,
    val method: String,
    val status: Int,
    val duration: Long,
    val requestHeaders: String,
    val request: String,
    val requestTruncated: Boolean,
    val responseHeaders: String,
    val response: String,
    val time: Long = System.currentTimeMillis(),
)

enum class ConnectionStatus(val label: String) {
    Connected("Connected"),
    InvalidKey("Invalid API key"),
    NetworkError("Network error"),
    RateLimited("Rate limited"),
    Unsupported("Unsupported endpoint"),
    Failed("Error"),
}

/**
 * [steps] is the separate result of each check where a provider has them (Cloudflare Workers AI:
 * key, model catalog, generation). [catalogAvailable] false: the catalog could not be read, so the
 * stored models (including ones added by hand) must not be replaced by an empty list.
 */
data class ConnectionResult(val status: ConnectionStatus, val models: Int, val detail: String,
    val steps: List<ConnectionStep> = emptyList(), val catalogAvailable: Boolean = true)

/** One part of a connection check. [ok] null: not run (nothing to check it with). */
data class ConnectionStep(val kind: Kind, val ok: Boolean?, val detail: String = "") {
    enum class Kind { AUTH, MODELS, GENERATION }
}

fun dialect(p: ProviderEntity) = Dialect.of(p.protocol, p.baseUrl)

/** The event after which a streamed reply has nothing more: OpenAI's `[DONE]`, Anthropic's `message_stop`. */
private fun endsReply(event: String) = event.trim() == "[DONE]" || event.length < 200 && MESSAGE_STOP.containsMatchIn(event)
private val MESSAGE_STOP = Regex("\"type\"\\s*:\\s*\"message_stop\"")

/** How long a reply asked for whole (no streaming) may take: nothing arrives before its end (ENG-05). */
internal val WHOLE_REPLY_TIMEOUT = kotlin.time.Duration.parse("10m")

@Singleton
class ProviderClient
@Inject
constructor(private val credentials: Credentials, private val http: OkHttpClient, private val meter: dev.flak.ai.domain.UsageMeter? = null) : AiProvider {
    private val noRetryHttp by lazy {
        http.newBuilder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    }
    private val _inspections = MutableStateFlow<List<Inspection>>(emptyList())
    val inspections = _inspections.asStateFlow()

    /** DEV-build "Network Inspector" switch: pauses collection without changing the build. */
    @Volatile var inspecting = true
    /** Bounded polling for async image endpoints returning an explicit checkable status URL. */
    @Volatile var imagePollDelayMs: Long = 1_000L
    @Volatile var imagePollMaxAttempts: Int = 30

    fun clearInspections() {
        _inspections.value = emptyList()
    }

    private fun url(p: ProviderEntity, path: String): String {
        // A Workers AI base is read as its OpenAI-compatible root whatever part of it was pasted
        // (…/accounts/{id}, …/ai, …/ai/v1/chat/completions): the stored value is not rewritten.
        val base = CloudflareWorkersAi.openAiBase(p.baseUrl) ?: p.baseUrl
        val url =
            if (path.startsWith("https://")) path
            else base.trimEnd('/') + "/" + path.trimStart('/')
        require(url.startsWith("https://")) { "HTTPS endpoint required" }
        return url
    }

    private fun headers(p: ProviderEntity, b: Request.Builder) {
        val key = credentials.get(p.id)
        if (p.protocol == "ANTHROPIC") {
            if (key.isNotBlank()) b.header("x-api-key", key)
            b.header("anthropic-version", "2023-06-01")
        } else if (key.isNotBlank()) b.header("Authorization", "Bearer $key")
        if (p.organization.isNotBlank()) b.header("OpenAI-Organization", p.organization)
        if (p.project.isNotBlank()) b.header("OpenAI-Project", p.project)
        if (p.baseUrl.contains("openrouter.ai")) {
            // Optional attribution headers; they identify the app, not the user.
            b.header("X-Title", "FlaK")
        }
        val custom = JSONObject(credentials.get(p.id + ".headers").ifBlank { "{}" })
        custom.keys().forEach { name ->
            require(!name.equals("Host", true) && !name.equals("Content-Length", true)) {
                "Header $name is managed by the HTTP stack"
            }
            b.header(name, custom.getString(name))
        }
    }

    private fun request(p: ProviderEntity, path: String, body: JSONObject? = null): Request {
        val b = Request.Builder().url(url(p, path))
        headers(p, b)
        if (body != null) b.post(body.toString().toRequestBody("application/json".toMediaType()))
        return b.build()
    }

    /** One OpenRouter speech request. Call cancellation follows the owning coroutine; no retries. */
    @OptIn(InternalCoroutinesApi::class)
    suspend fun synthesizeSpeech(provider: ProviderEntity, model: String, voice: String, input: String,
        instructions: String? = null, speed: Double? = null): SpeechAudio = withContext(Dispatchers.IO) {
        require(dialect(provider) != Dialect.ANTHROPIC) { "Character speech transport is unsupported for this provider" }
        val body = JSONObject().put("model", model).put("input", input).put("voice", voice).put("response_format", "mp3")
        // OpenRouter's speech endpoint accepts delivery instructions through the OpenAI
        // provider options. A top-level `instructions` field is not part of its TTS schema.
        instructions?.takeIf { it.isNotBlank() }?.let {
            if (dialect(provider) == Dialect.OPENROUTER) {
                if (model.startsWith("openai/")) body.put("provider", JSONObject().put("options", JSONObject().put("openai",
                    JSONObject().put("instructions", it))))
            } else body.put("instructions", it)
        }
        speed?.let { body.put("speed", it) }
        val req = request(provider, "audio/speech", body)
        val call = noRetryHttp.newCall(req)
        val handle = currentCoroutineContext().job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
            if (it != null) call.cancel()
        }
        val start = System.currentTimeMillis()
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val error = response.body?.byteStream()?.use { String(it.readBounded(MAX_ERROR_BYTES), Charsets.UTF_8) }.orEmpty().take(2000)
                    inspect(provider, req, body.toString(), response.code, response.headers, error, start, model)
                    throw failure(provider, req, response, error)
                }
                val stream = response.body?.byteStream() ?: throw ApiFailure("EmptyResponse", "No speech body", provider = provider.name)
                val out = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = stream.read(chunk)
                    if (read < 0) break
                    if (out.size() + read > 25 * 1024 * 1024) throw ApiFailure("InvalidRequest", "Speech output exceeds 25 MB", provider = provider.name)
                    out.write(chunk, 0, read)
                }
                val type = response.header("Content-Type")
                // The audio itself is not shown; its type and size are what tells a format mismatch.
                inspect(provider, req, body.toString(), response.code, response.headers, "<${out.size()} bytes ${type ?: "no content type"}>", start, model)
                val cost = currentCoroutineContext()[dev.flak.ai.domain.CallCost]
                    ?: dev.flak.ai.domain.CallCost("", purpose = dev.flak.ai.domain.CallCost.TTS)
                meter?.record(
                    cost.forPurpose(dev.flak.ai.domain.CallCost.TTS),
                    provider,
                    model,
                    JSONObject().put("input_chars", input.length).toString(),
                    System.currentTimeMillis() - start,
                )
                SpeechAudio(out.toByteArray(), type)
            }
        } catch (e: IOException) {
            inspect(provider, req, body.toString(), 0, null, "${e.javaClass.simpleName}: ${e.message}", start, model)
            if (!currentCoroutineContext().isActive) throw CancellationException("Speech synthesis cancelled")
            throw e
        } finally {
            handle.dispose()
        }
    }

    private fun secrets(p: ProviderEntity): List<String> {
        val headers = JSONObject(credentials.get(p.id + ".headers").ifBlank { "{}" })
        return listOf(credentials.get(p.id)) +
            headers.keys().asSequence().map { headers.optString(it) }.toList()
    }

    private fun safe(p: ProviderEntity, text: String): String = redact(text, secrets(p))

    private val sensitiveUrlParam = Regex("(?i)([?&](?:key|api_key|apikey|token|access_token|secret|auth)=)[^&#]*")

    private fun redactUrl(raw: String): String = raw.replace(sensitiveUrlParam, "$1••••••••")

    private fun inspect(
        p: ProviderEntity,
        req: Request,
        body: String,
        status: Int,
        responseHeaders: Headers?,
        response: String,
        start: Long,
        model: String = "",
    ) {
        if (!dev.flak.ai.domain.diagnosticsAllowed || !inspecting) return
        fun show(headers: Headers) =
            headers.names().joinToString("\n") { name -> "$name: ${redactHeader(name, headers[name].orEmpty())}" }
        val entry =
            Inspection(
                provider = p.name,
                model = model,
                endpoint = redactUrl(req.url.toString()),
                method = req.method,
                status = status,
                duration = System.currentTimeMillis() - start,
                requestHeaders = show(req.headers),
                // A 40k-character cut hid late history/summary and made character-pipeline
                // debugging misleading. Keep the complete text request in developer memory;
                // large multimodal bodies remain bounded and are explicitly marked incomplete.
                request = safe(p, body.take(1_000_000)),
                requestTruncated = body.length > 1_000_000,
                responseHeaders = responseHeaders?.let(::show).orEmpty(),
                response = safe(p, response.take(40000)),
            )
        // Requests that do the work (chat, images, speech) and catalog reads are kept apart: opening Settings read six
        // catalogs and pushed the chat requests a user came to inspect out of a shared ten (Pixel 10, 2026-10-12).
        _inspections.update { kept ->
            val all = listOf(entry) + kept
            val work = all.filter { it.method != "GET" }.take(INSPECTED_WORK)
            val reads = all.filter { it.method == "GET" }.take(INSPECTED_READS)
            all.filter { e -> work.any { it === e } || reads.any { it === e } }
        }
    }

    private fun failure(p: ProviderEntity, req: Request, res: Response, raw: String) =
        ApiFailure(
            errorKind(res.code, raw),
            safe(p, raw),
            res.code,
            redactUrl(req.url.toString()),
            res.header("x-request-id") ?: res.header("request-id") ?: res.header("cf-ray").orEmpty(),
            p.name,
            retryAfterMs({ res.header(it) }),
        )

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun execute(p: ProviderEntity, req: Request, bodyText: String, model: String = "",
        networkStage: ((String, Long) -> Unit)? = null,
        responseMetadata: ((String, String) -> Unit)? = null): String =
        String(executeBytes(p, req, bodyText, model, networkStage, responseMetadata).bytes, Charsets.UTF_8)

    /** A response body as it came, with its type: an image API that answers with the picture itself (Venice multi-edit). */
    class RawResponse(val bytes: ByteArray, val contentType: String, val headers: Headers) {
        val requestId: String
            get() = headers["x-request-id"] ?: headers["request-id"] ?: headers["cf-ray"] ?: ""
    }

    /** One request; the body is read as bytes, so a binary image survives. Errors and the inspector still get text. */
    @OptIn(InternalCoroutinesApi::class)
    private suspend fun executeBytes(p: ProviderEntity, req: Request, bodyText: String, model: String = "",
        networkStage: ((String, Long) -> Unit)? = null,
        responseMetadata: ((String, String) -> Unit)? = null): RawResponse =
        withContext(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            var uploadStart = 0L
            var bodySent = 0L
            var headersStart = 0L
            val baseClient = if (req.method == "GET") http else noRetryHttp
            val measured = if (networkStage == null) baseClient else baseClient.newBuilder().followRedirects(false).followSslRedirects(false).eventListener(object : EventListener() {
                override fun requestHeadersStart(call: Call) {
                    uploadStart = System.currentTimeMillis()
                    networkStage("requestHeadersStart", 0)
                }
                override fun requestBodyStart(call: Call) { networkStage("requestBodyStart", 0) }
                override fun requestBodyEnd(call: Call, byteCount: Long) {
                    bodySent = System.currentTimeMillis()
                    if (uploadStart > 0) networkStage("requestUploadMs", bodySent - uploadStart)
                    networkStage("providerWaitStart", 0)
                }
                override fun responseHeadersStart(call: Call) {
                    headersStart = System.currentTimeMillis()
                    if (bodySent > 0) networkStage("waitForHeadersMs", headersStart - bodySent)
                    networkStage("responseStart", 0)
                }
                override fun responseBodyEnd(call: Call, byteCount: Long) {
                    if (headersStart > 0) networkStage("responseBodyMs", System.currentTimeMillis() - headersStart)
                }
            }).build()
            val call = measured.newCall(req)
            val handle =
                currentCoroutineContext().job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
                    if (it != null) call.cancel()
                }
            try {
                call.execute().use { res ->
                    networkStage?.invoke("httpStatus", res.code.toLong())
                    responseMetadata?.invoke("contentType", res.header("Content-Type").orEmpty().take(120))
                    responseMetadata?.invoke("requestId", (res.header("x-request-id") ?: res.header("request-id") ?: res.header("cf-ray")).orEmpty().take(120))
                    val bytes = res.body?.byteStream()?.use { it.readBounded(MAX_PROVIDER_BYTES) } ?: ByteArray(0)
                    val type = res.header("Content-Type").orEmpty()
                    val binary = type.startsWith("image/") || type.startsWith("video/") ||
                        (!type.contains("json", true) && !type.contains("text", true) && (VeniceImages.picture(bytes) != null || VeniceVideos.isMp4Bytes(bytes)))
                    val raw = if (binary) "[media ${bytes.size} bytes, $type]" else String(bytes, Charsets.UTF_8)
                    networkStage?.invoke("responseBytes", if (binary) bytes.size.toLong() else raw.length.toLong())
                    // Venice says whether it blurred the picture or found it against its terms; kept for the diagnostics.
                    listOf("x-venice-is-blurred" to "blurred", "x-venice-is-content-violation" to "contentViolation").forEach { (name, key) ->
                        res.header(name)?.let { responseMetadata?.invoke(key, it.take(10)) }
                    }
                    inspect(p, req, bodyText, res.code, res.headers, raw, start, model)
                    if (!res.isSuccessful) throw failure(p, req, res, raw)
                    RawResponse(bytes, type, res.headers)
                }
            } catch (e: IOException) {
                if (!currentCoroutineContext().isActive) throw CancellationException("Cancelled")
                inspect(p, req, bodyText, 0, null, "${e.javaClass.simpleName}: ${e.message}", start, model)
                throw e
            } finally {
                handle.dispose()
            }
        }

    /** A 2xx body that is not JSON is a provider error with the raw body kept for diagnostics. */
    private fun jsonBody(raw: String, p: ProviderEntity, path: String): JSONObject =
        try {
            JSONObject(raw)
        } catch (e: org.json.JSONException) {
            throw ApiFailure("ProviderError", "Provider returned a non-JSON response: ${raw.take(2000)}", status = 200, endpoint = path, provider = p.name)
        }

    private suspend fun get(p: ProviderEntity, path: String): JSONObject {
        val req = request(p, path)
        return jsonBody(execute(p, req, ""), p, path)
    }

    /** Owner-level video defaults; each is used only when the model's catalog entry lists it. */
    data class VideoPreferences(val duration: Int? = null, val resolution: String? = null, val aspectRatio: String? = null)

    private val videoAudioPromptRx = Regex("(?iu)(?<![\\p{L}])(говори\\p{L}*|каж\\p{L}*|скаж\\p{L}*|голос\\p{L}*|звук\\p{L}*|озвуч\\p{L}*|шепоч\\p{L}*|стогн\\p{L}*|крич\\p{L}*|speak\\p{L}*|talk\\p{L}*|say\\p{L}*|voice\\p{L}*|sound\\p{L}*|audio\\p{L}*|dialog\\p{L}*|whisper\\p{L}*|moan\\p{L}*)(?![\\p{L}])")

    private fun videoAudioRequested(prompt: String): Boolean =
        !prompt.contains("Silent video:", ignoreCase = true) && videoAudioPromptRx.containsMatchIn(prompt)

    /** Dedicated OpenRouter / Venice async video API, not an assumed OpenAI-compatible contract. */
    fun prepareVideoBody(p: ProviderEntity, model: String, prompt: String, info: ModelInfo,
        references: List<String> = emptyList(), transport: String = "TEXT", requestedDuration: Int? = null,
        preferences: VideoPreferences = VideoPreferences()): JSONObject {
        val venice = VeniceImages.isVenice(p.baseUrl)
        require(dialect(p) == Dialect.OPENROUTER || venice)
        require(transport != "FIRST_FRAME" || references.size == 1) { "First-frame video requires exactly one reference" }
        val body = JSONObject().put("model", model).put("prompt", prompt)
        if (references.isNotEmpty()) {
            val encoded = references.map { ref ->
                JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", ImageInput.dataUrl(ref)))
            }
            when (transport) {
                "INPUT_REFERENCES" -> body.put("input_references", JSONArray(encoded))
                "FIRST_FRAME" -> body.put("frame_images", JSONArray().put(encoded.first().put("frame_type", "first_frame")))
                else -> error("References require a supported video transport")
            }
        }
        val durations = info.raw.optJSONArray("supported_durations") ?: error("Text-to-video durations are unavailable")
        // The length the user asked for wins over the owner's default length.
        val duration = VideoDuration.pick((0 until durations.length()).map { durations.getInt(it) }, requestedDuration ?: preferences.duration)
            ?: error("Text-to-video durations are unavailable")
        body.put("duration", duration)
        info.raw.optJSONArray("supported_resolutions")?.strings()?.let { resolutions ->
            (preferences.resolution?.takeIf { it in resolutions } ?: resolutions.find { it == "720p" } ?: resolutions.firstOrNull())?.let { body.put("resolution", it) }
        }
        info.raw.optJSONArray("supported_aspect_ratios")?.strings()?.let { ratios ->
            (preferences.aspectRatio?.takeIf { it in ratios } ?: ratios.find { it == "16:9" } ?: ratios.firstOrNull())?.let { body.put("aspect_ratio", it) }
        }
        val audioConfigurable = info.raw.optBoolean("audio_configurable") ||
            info.raw.optJSONObject(VeniceVideos.CONSTRAINTS)?.optBoolean("audio_configurable") == true
        if (venice && audioConfigurable) {
            body.put("audio", videoAudioRequested(prompt))
        }
        return body
    }

    /** Venice `POST /video/quote`: retrieves upfront USD price before queueing a paid job. */
    suspend fun quoteVideo(p: ProviderEntity, model: String, prepared: JSONObject, modelRaw: JSONObject? = null): Double? {
        if (!VeniceImages.isVenice(p.baseUrl)) return null
        val reqBody = VeniceVideos.quoteBody(model, prepared, modelRaw)
        val res = post(p, VeniceVideos.QUOTE, reqBody, model, networkStage = { _, _ -> })
        return res.optDouble("quote").takeIf { !it.isNaN() && it >= 0.0 }
    }

    suspend fun submitPreparedVideo(p: ProviderEntity, model: String, body: JSONObject, modelRaw: JSONObject? = null): JSONObject {
        if (VeniceImages.isVenice(p.baseUrl)) {
            val queuePayload = VeniceVideos.queueBody(model, body, modelRaw)
            val res = post(p, VeniceVideos.QUEUE, queuePayload, model, networkStage = { _, _ -> })
            val queueId = res.optString("queue_id").ifBlank { res.optString("id") }
            if (queueId.isNotBlank() && !res.has("id")) res.put("id", queueId)
            return res
        }
        return post(p, "videos", body, model, networkStage = { _, _ -> })
    }

    suspend fun submitVideo(p: ProviderEntity, model: String, prompt: String, info: ModelInfo,
        references: List<String> = emptyList(), transport: String = "TEXT", requestedDuration: Int? = null): JSONObject =
        submitPreparedVideo(p, model, prepareVideoBody(p, model, prompt, info, references, transport, requestedDuration), info.raw)

    private fun videoPath(id: String): String {
        require(id.matches(Regex("[A-Za-z0-9_.:-]{1,200}")) && ".." !in id) { "Invalid video job ID" }
        return "videos/$id"
    }

    suspend fun videoStatus(p: ProviderEntity, id: String, model: String = ""): JSONObject {
        if (VeniceImages.isVenice(p.baseUrl)) {
            require(id.matches(Regex("[A-Za-z0-9_.:-]{1,200}")) && ".." !in id) { "Invalid video job ID" }
            val body = VeniceVideos.retrieveBody(model, id, deleteOnCompletion = false)
            val req = request(p, VeniceVideos.RETRIEVE, body).newBuilder()
                .header("Accept", "video/mp4, application/json")
                .build()
            val start = System.currentTimeMillis()
            return withContext(Dispatchers.IO) {
                noRetryHttp.newCall(req).awaitResponse().use { res ->
                    val ct = res.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                    if (!res.isSuccessful) {
                        val raw = res.body?.byteStream()?.use { String(it.readBounded(MAX_ERROR_BYTES), Charsets.UTF_8) }.orEmpty()
                        inspect(p, req, body.toString(), res.code, res.headers, raw, start, model)
                        throw failure(p, req, res, raw)
                    }
                    if (ct.startsWith("video/") || ct == "application/octet-stream") {
                        val tmp = java.io.File.createTempFile("venice_video_", ".mp4")
                        try {
                            val input = res.body?.byteStream() ?: error("Empty video")
                            val head = ByteArray(12)
                            var headLen = 0
                            var total = 0L
                            tmp.outputStream().use { out ->
                                val buf = ByteArray(8192)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val count = input.read(buf)
                                    if (count < 0) break
                                    if (headLen < 12) {
                                        val take = minOf(12 - headLen, count)
                                        System.arraycopy(buf, 0, head, headLen, take)
                                        headLen += take
                                    }
                                    total += count
                                    require(total <= MAX_VIDEO_BYTES) { "Video exceeds 250 MB" }
                                    out.write(buf, 0, count)
                                }
                            }
                            require(headLen >= 12 && total >= 12) { "Empty video" }
                            require(VeniceVideos.isMp4Bytes(head)) { "Invalid MP4 body" }
                            inspect(p, req, body.toString(), res.code, res.headers, "[media $total bytes, $ct]", start, model)
                            return@use JSONObject().put("status", "completed").put("staged_file", tmp.absolutePath)
                        } catch (e: Throwable) {
                            tmp.delete()
                            throw e
                        }
                    }
                    val bytes = res.body?.byteStream()?.use { it.readBounded(MAX_PROVIDER_BYTES) } ?: ByteArray(0)
                    if (!ct.contains("json", true) && VeniceVideos.isMp4Bytes(bytes)) {
                        require(bytes.size >= 12) { "Empty video" }
                        val tmp = java.io.File.createTempFile("venice_video_", ".mp4")
                        try {
                            tmp.writeBytes(bytes)
                        } catch (e: Throwable) {
                            tmp.delete()
                            throw e
                        }
                        inspect(p, req, body.toString(), res.code, res.headers, "[media ${bytes.size} bytes, $ct]", start, model)
                        return@use JSONObject().put("status", "completed").put("staged_file", tmp.absolutePath)
                    }
                    val text = String(bytes, Charsets.UTF_8)
                    inspect(p, req, body.toString(), res.code, res.headers, text, start, model)
                    val parsed = jsonBody(text, p, VeniceVideos.RETRIEVE)
                    val status = parsed.optString("status").trim().lowercase()
                    val dlUrl = parsed.optString("video_url").ifBlank { parsed.optString("url") }
                        .ifBlank { parsed.optJSONArray("unsigned_urls")?.optString(0).orEmpty() }
                    if (status == "completed" && dlUrl.isNotBlank()) parsed.put("video_url", dlUrl)
                    parsed
                }
            }
        }
        require(dialect(p) == Dialect.OPENROUTER)
        return get(p, videoPath(id))
    }

    /** Venice `POST /video/complete`: invoked only after the MP4 file is downloaded and verified on disk. */
    suspend fun completeVideo(p: ProviderEntity, model: String, queueId: String): Boolean {
        if (!VeniceImages.isVenice(p.baseUrl)) return false
        post(p, VeniceVideos.COMPLETE, VeniceVideos.completeBody(model, queueId), model, networkStage = { _, _ -> })
        return true
    }

    /** Authenticated same-origin or staged video download; validates MP4 `ftyp` signature before atomic rename. */
    @OptIn(InternalCoroutinesApi::class)
    suspend fun downloadVideo(p: ProviderEntity, id: String, destination: java.io.File, stagedFile: String = "", downloadUrl: String = "") = withContext(Dispatchers.IO) {
        val venice = VeniceImages.isVenice(p.baseUrl)
        require(dialect(p) == Dialect.OPENROUTER || venice)
        val partial = java.io.File(destination.path + ".part")
        if (stagedFile.isNotBlank()) {
            val src = java.io.File(stagedFile)
            try {
                require(src.isFile && src.length() >= 12) { "Empty video" }
                val head = src.inputStream().use { stream -> ByteArray(12).also { stream.read(it) } }
                require(VeniceVideos.isMp4Bytes(head)) { "Invalid MP4 body" }
                src.copyTo(partial, overwrite = true)
                check(partial.renameTo(destination)) { "Cannot store video" }
                src.delete()
            } catch (e: java.io.IOException) {
                partial.delete()
                throw e
            } catch (t: Throwable) {
                src.delete()
                partial.delete()
                throw t
            }
            return@withContext
        }
        val req = if (venice && downloadUrl.startsWith("https://")) {
            Request.Builder().url(downloadUrl).get().build()
        } else {
            require(!venice) { "Missing Venice video payload or URL" }
            request(p, videoPath(id) + "/content?index=0")
        }
        val activeHttp =
            if (venice && downloadUrl.startsWith("https://")) Ssrf.guardedClient(followRedirects = false, callTimeoutSeconds = 900, connectTimeoutSeconds = 30, readTimeoutSeconds = 180)
            else noRetryHttp
        val call = activeHttp.newCall(req)
        val handle = currentCoroutineContext().job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { if (it != null) call.cancel() }
        try {
            call.execute().use { res ->
                if (!res.isSuccessful) throw failure(p, req, res, res.body?.byteStream()?.use { String(it.readBounded(MAX_ERROR_BYTES), Charsets.UTF_8) }.orEmpty().take(2000))
                require(res.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase() in setOf("video/mp4", "application/octet-stream")) { "Invalid video content type" }
                val input = res.body?.byteStream() ?: error("Missing video body")
                partial.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 250L * 1024 * 1024) { "Video exceeds 250 MB" }
                        output.write(buffer, 0, count)
                    }
                    require(total >= 12) { "Empty video" }
                }
                val head = partial.inputStream().use { stream -> ByteArray(12).also { stream.read(it) } }
                require(String(head, 4, 4, Charsets.US_ASCII) == "ftyp") { "Invalid MP4 body" }
                check(partial.renameTo(destination)) { "Cannot store video" }
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            handle.dispose()
            partial.delete()
        }
    }

    private suspend fun post(p: ProviderEntity, path: String, body: JSONObject, model: String = "",
        networkStage: ((String, Long) -> Unit)? = null,
        responseMetadata: ((String, String) -> Unit)? = null): JSONObject =
        postWithHeaders(p, path, body, model, networkStage, responseMetadata).first

    private suspend fun postWithHeaders(p: ProviderEntity, path: String, body: JSONObject, model: String = "",
        networkStage: ((String, Long) -> Unit)? = null,
        responseMetadata: ((String, String) -> Unit)? = null): Pair<JSONObject, String> {
        val req = request(p, path, body)
        val raw = executeBytes(p, req, body.toString(), model, networkStage, responseMetadata)
        val text = String(raw.bytes, Charsets.UTF_8)
        return try { jsonBody(text, p, path) to raw.requestId }
        catch (e: ApiFailure) {
            networkStage?.invoke("responseParseError", 1)
            throw e
        }
    }

    /**
     * A provider's models. [missing]: the kinds (`_api`) whose own list could not be read this time — an empty list would say
     * the provider has none, and the stored ones were deleted for it (NET-01).
     */
    data class Catalog(val models: List<CatalogModel>, val missing: Set<String> = emptySet())

    override suspend fun models(config: ProviderEntity): List<CatalogModel> = catalog(config).models

    suspend fun catalog(config: ProviderEntity): Catalog {
        val missing = mutableSetOf<String>()
        // Cloudflare Workers AI speaks OpenAI only for chat/completions, embeddings and responses:
        // `…/ai/v1/models` does not exist, its 404 read as «Unsupported endpoint», and with no
        // catalog no model could be chosen although chat itself answered 200. Its models are
        // listed by the account's own search API. A path the user set explicitly is respected.
        CloudflareWorkersAi.accountBase(config.baseUrl)?.takeIf { config.modelsPath == "models" }?.let { account ->
            return Catalog(CloudflareWorkersAi.catalog { page -> get(config, CloudflareWorkersAi.searchUrl(account, page)) }.map { normalizeModel(it) })
        }
        // VEN-01: every Venice model with its spec in one listing (`?type=all`), read by VeniceCatalog. Should that listing fail,
        // the per-type listings of before (text, image, inpaint) still give a catalog; a path the user set explicitly is respected.
        if (VeniceImages.isVenice(config.baseUrl) && config.modelsPath == "models") {
            // Venice lists models without a key; its key-status listing proves the key itself (401 for a wrong one), as /key does on
            // OpenRouter. Free, and it answers for an inference key too. Only a refused key stops the catalog: a key-status listing
            // that is down or moved must not leave the user with the catalog of before.
            try {
                get(config, "api_keys/rate_limits")
            } catch (e: ApiFailure) {
                if (e.status == 401 || e.status == 403) throw e
            }
            val all = runCatching { get(config, "models?type=all").optJSONArray("data") }
                .getOrElse { if (it is CancellationException) throw it else null }
            // Keyless and free; a failed traits read only leaves the `most_uncensored` mark out.
            val most = listOf("text", "image", "video").flatMap { type ->
                VeniceCatalog.mostUncensored(runCatching { get(config, "models/traits?type=$type") }.getOrElse { if (it is CancellationException) throw it else null })
            }.toSet()
            val listed = if (all != null && all.length() > 0) VeniceCatalog.entries(all, mostUncensored = most) else {
                // The text listing is required (its failure is the catalog's); image, edit and video models add to it.
                val text = get(config, "models").optJSONArray("data") ?: JSONArray()
                // Not asked for here: what is stored of them stays.
                missing += "embeddings"
                VeniceCatalog.entries(text, mostUncensored = most) + listOf("image", "inpaint", "video").flatMap { type ->
                    runCatching { get(config, "models?type=$type").optJSONArray("data") ?: JSONArray() }
                        .getOrElse { if (it is CancellationException) throw it; missing += if (type == "video") "videos" else "images"; JSONArray() }.let { VeniceCatalog.entries(it, mostUncensored = most) }
                }
            }
            return Catalog(listed.map { normalizeModel(it, it.optString("_api") == "images") }.distinctBy { it.id }, missing)
        }
        val openRouter = config.baseUrl.contains("openrouter.ai")
        // OpenRouter lists models without a key; /key proves the key itself is valid.
        if (openRouter) get(config, "key")
        val result = get(config, config.modelsPath)
        val all = result.optJSONArray("data") ?: result.optJSONArray("models") ?: JSONArray()
        val models =
            (0 until all.length()).map { all.getJSONObject(it) }
                .map { o ->
                    if (openRouter) o.put("_api", "chat")
                    normalizeModel(o)
                }
                .toMutableList()
        if (openRouter) {
            suspend fun extra(path: String, api: String) =
                runCatching { get(config, path).optJSONArray("data") ?: JSONArray() }
                    .getOrElse { if (it is CancellationException) throw it; missing += api; JSONArray() }
                    .let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).put("_api", api) } }
            val images = extra("images/models", "images").map { normalizeModel(it, true) }
            val embeddings = extra("embeddings/models", "embeddings").map { normalizeModel(it) }
            val videos = extra("videos/models", "videos").map { normalizeModel(it) }
            // Speech-only models are published by a separate filtered catalog, not the
            // default chat listing. Keep their voice metadata and endpoint identity.
            val speech = extra("models?output_modalities=speech", "speech").map { normalizeModel(it) }
                .filter { "speech" in ModelInfo.parse(it.raw).outputModalities }
            val ids = (images + embeddings + speech).map { it.id }.toSet()
            models.removeAll { it.id in ids && ModelInfo.parse(it.raw).outputModalities.none { m -> m == "text" } }
            // Prefer the speech listing when an ID appears in both lists: only it carries
            // the supported voice IDs required to make a real synthesis request.
            models.removeAll { chat -> speech.any { it.id == chat.id } }
            models += images
            models += embeddings.filter { e -> models.none { it.id == e.id } }
            models += speech.filter { s -> models.none { it.id == s.id } }
            models.removeAll { existing -> videos.any { it.id == existing.id } }
            models += videos
        }
        return Catalog(models.distinctBy { it.id }, missing)
    }

    suspend fun testConnection(config: ProviderEntity, probeModel: String? = null): ConnectionResult {
        CloudflareWorkersAi.accountBase(config.baseUrl)?.takeIf { config.modelsPath == "models" }?.let { account ->
            return testCloudflare(config, account, probeModel)
        }
        return testCatalog(config)
    }

    private fun connectionStatus(e: Exception, config: ProviderEntity): Pair<ConnectionStatus, String> {
        val n = e.normalized(config.name)
        return when (n.kind) {
            ErrorKind.Unauthorized -> ConnectionStatus.InvalidKey
            ErrorKind.NetworkError,
            ErrorKind.Timeout -> ConnectionStatus.NetworkError
            ErrorKind.RateLimited -> ConnectionStatus.RateLimited
            ErrorKind.UnsupportedFeature -> ConnectionStatus.Unsupported
            else -> ConnectionStatus.Failed
        } to n.message
    }

    /**
     * Workers AI in three separate checks: the key (Cloudflare's token verify, account token
     * first, then user token), the catalog (`ai/models/search`; its failure only means models are
     * added by hand) and generation (one `chat/completions` request, max_tokens 1, never retried).
     */
    private suspend fun testCloudflare(config: ProviderEntity, account: String, probeModel: String?): ConnectionResult {
        val auth = try {
            CloudflareWorkersAi.verifyToken(account) { url -> get(config, url) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val (status, detail) = connectionStatus(e, config)
            return ConnectionResult(if (status == ConnectionStatus.Unsupported) ConnectionStatus.Failed else status, 0, detail,
                listOf(ConnectionStep(ConnectionStep.Kind.AUTH, false, detail)), catalogAvailable = false)
        }
        if (auth != null) return ConnectionResult(ConnectionStatus.InvalidKey, 0, auth,
            listOf(ConnectionStep(ConnectionStep.Kind.AUTH, false, auth)), catalogAvailable = false)
        val steps = mutableListOf(ConnectionStep(ConnectionStep.Kind.AUTH, true))
        val catalog = try {
            models(config).also { steps += ConnectionStep(ConnectionStep.Kind.MODELS, true, "${it.size}") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            steps += ConnectionStep(ConnectionStep.Kind.MODELS, false, connectionStatus(e, config).second)
            null
        }
        val model = probeModel?.takeIf { it.isNotBlank() }
            ?: catalog?.firstOrNull { ModelInfo.parse(it.raw).api == ModelApi.CHAT }?.id
        if (model == null) {
            steps += ConnectionStep(ConnectionStep.Kind.GENERATION, null)
            return ConnectionResult(ConnectionStatus.Connected, catalog?.size ?: 0, steps.joinToString(" · ") { it.kind.name + "=" + it.ok },
                steps, catalogAvailable = catalog != null)
        }
        return try {
            post(config, config.chatPath, CloudflareWorkersAi.probeBody(model), model, networkStage = { _, _ -> })
            steps += ConnectionStep(ConnectionStep.Kind.GENERATION, true, model)
            ConnectionResult(ConnectionStatus.Connected, catalog?.size ?: 0, "$model: OK", steps, catalogAvailable = catalog != null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val (status, detail) = connectionStatus(e, config)
            steps += ConnectionStep(ConnectionStep.Kind.GENERATION, false, "$model: $detail")
            ConnectionResult(status, catalog?.size ?: 0, "$model: $detail", steps, catalogAvailable = catalog != null)
        }
    }

    private suspend fun testCatalog(config: ProviderEntity): ConnectionResult =
        try {
            val count = models(config).size
            ConnectionResult(ConnectionStatus.Connected, count, "$count models")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val n = e.normalized(config.name)
            val status =
                when (n.kind) {
                    ErrorKind.Unauthorized -> ConnectionStatus.InvalidKey
                    ErrorKind.NetworkError,
                    ErrorKind.Timeout -> ConnectionStatus.NetworkError
                    ErrorKind.RateLimited -> ConnectionStatus.RateLimited
                    ErrorKind.UnsupportedFeature -> ConnectionStatus.Unsupported
                    else -> ConnectionStatus.Failed
                }
            ConnectionResult(status, 0, n.message)
        }

    override fun chat(config: ProviderEntity, request: ChatRequest): Flow<StreamEvent> = flow {
        val started = System.currentTimeMillis()
        // A stream can report usage in parts (input at the start, output at the end): merged
        // into one record per request. Recorded even when the caller stops early — it was charged.
        var usage: JSONObject? = null
        var servedBy = ""
        try {
            rawChat(config, request).collect { event ->
                if (event is StreamEvent.Usage) runCatching { JSONObject(event.raw) }.getOrNull()?.let { part ->
                    val merged = usage ?: JSONObject().also { usage = it }
                    dev.flak.ai.domain.UsageMath.mergeStep(merged, part)
                }
                if (event is StreamEvent.Served) servedBy = event.provider
                emit(event)
            }
        } finally {
            // Helper requests of a chat are recorded here, per request (see CallCost); the reply's own steps by the turn.
            // Which upstream answered and the reasoning FlaK asked for go with it: a decision asked for no reasoning came back with
            // 1 592 reasoning tokens and took 9 s, and which provider ignored the setting could not be told (DIAG-02, 2026-10-20).
            usage?.let { u ->
                if (servedBy.isNotBlank()) u.put(SERVED_BY, servedBy)
                request.options.reasoningEffort?.let { u.put(REASONING_ASKED, it) }
                meter?.record(currentCoroutineContext()[dev.flak.ai.domain.CallCost], config, request.model, u.toString(), System.currentTimeMillis() - started)
            }
        }
    }

    private fun rawChat(config: ProviderEntity, request: ChatRequest): Flow<StreamEvent> =
        callbackFlow {
                val dialect = dialect(config)
                val body = buildChatBody(dialect, request)
                if (VeniceImages.isVenice(config.baseUrl)) VeniceCatalog.chatParameters(body, request)
                // No routing key of FlaK's own (rc.13): OpenRouter's default sticky key is a hash of the
                // first system message and the first other message, both fixed in a chat since rc.11
                // (per-turn parts ride at the end). The `session_id` FlaK sent from rc.8 coincided with
                // zero prompt-cache reads on Ember-1 (0 of ~50 turns on 2026-10-10, ~40% of turns had
                // them before; docs/COST_OPTIMIZATION.md); without it, OpenRouter makes a chat sticky
                // after a cache hit.
                val req = request(config, config.chatPath, body)
                // Transport stages go to the engine right when OkHttp reports them (connection set
                // up, request sent, headers, first byte), independently of any model output.
                val requestMayHaveStarted = java.util.concurrent.atomic.AtomicBoolean(false)
                // OkHttp's automatic reconnect can replay a POST without exposing whether the
                // provider received it. The engine owns only the provably pre-send retry case.
                val call = noRetryHttp.newBuilder()
                    .apply { if (!request.stream) readTimeout(WHOLE_REPLY_TIMEOUT.inWholeMilliseconds, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    .eventListener(NetworkStages({ trySend(StreamEvent.Network(it)) }) { requestMayHaveStarted.set(true) })
                    .build().newCall(req)
                val start = System.currentTimeMillis()
                var firstByte = false
                fun activity() {
                    if (!firstByte) {
                        firstByte = true
                        trySend(StreamEvent.Network(NetStage.FIRST_BYTE))
                    }
                }
                call.enqueue(
                    object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            // awaitClose { call.cancel() } makes OkHttp fail the in-flight read with a
                            // plain IOException, not a CancellationException — indistinguishable here from
                            // a real network error unless we check whether we're the ones who cancelled.
                            if (!isActive) {
                                close(CancellationException("Cancelled", e))
                                return
                            }
                            inspect(config, req, body.toString(), 0, null, "${e.javaClass.simpleName}: ${e.message}", start, request.model)
                            close(ChatTransportFailure(requestMayHaveStarted.get(), e))
                        }

                        override fun onResponse(call: Call, response: Response) {
                            // The whole response.use{...} call — not just its body — is inside this
                            // try: `use`'s own auto-close (its finally, after the lambda returns OR
                            // throws) calls res.close(), and a STOP racing this callback (awaitClose's
                            // call.cancel() tearing down the same connection from another thread) can
                            // make that close() itself throw on an already-forcibly-closed socket. This
                            // callback runs on OkHttp's own dispatcher thread, entirely outside any
                            // coroutine's structured concurrency — a throwable escaping here uncaught
                            // would crash the whole process (Android's default per-thread handler),
                            // regardless of ChatEngine's own cancellation/error handling. Catching it
                            // here and forwarding it as close(e) keeps it on the same terminal path as
                            // any other provider-call failure instead of taking the app down.
                            val diagnostic = StringBuilder()
                            try {
                                response.use { res ->
                                    if (!res.isSuccessful) {
                                        val raw = res.body?.byteStream()?.use { String(it.readBounded(MAX_ERROR_BYTES), Charsets.UTF_8) }.orEmpty()
                                        inspect(config, req, body.toString(), res.code, res.headers, raw, start, request.model)
                                        throw failure(config, req, res, raw)
                                    }
                                    val parser = StreamParser(dialect)
                                    val contentType = res.header("Content-Type").orEmpty()
                                    if (!request.stream || contentType.contains("application/json")) {
                                        // Non-streaming response (or a provider ignoring stream=true).
                                        val raw = res.body?.byteStream()?.use { String(it.readBounded(MAX_PROVIDER_BYTES), Charsets.UTF_8) }.orEmpty()
                                        activity()
                                        diagnostic.append(raw.take(20000))
                                        parser.accept(raw).forEach { trySend(it) }
                                    } else {
                                        readSse(res.body!!.charStream().buffered(), onLine = { activity() }, isLast = ::endsReply) { raw ->
                                            if (diagnostic.length < 30000) diagnostic.append(raw).append('\n')
                                            parser.accept(raw).forEach { trySend(it) }
                                        }
                                        if (!parser.finished)
                                            throw ApiFailure(
                                                "NetworkError",
                                                "Stream ended before completion",
                                                res.code,
                                                redactUrl(req.url.toString()),
                                                provider = config.name,
                                            )
                                    }
                                    inspect(config, req, body.toString(), res.code, res.headers, diagnostic.toString(), start, request.model)
                                    parser.finish().forEach { trySend(it) }
                                }
                                close()
                            } catch (e: Throwable) {
                                // Same reasoning as onFailure above: a STOP racing this thread (awaitClose's
                                // call.cancel() tearing down the read, or the response's own auto-close, mid-
                                // read) surfaces here as a plain IOException/ApiFailure, indistinguishable
                                // from a genuine provider/network failure unless we check who cancelled.
                                // Without this, STOP during an in-flight response could end the turn Failed
                                // instead of Cancelled — cancellation must always win.
                                if (!isActive) {
                                    close(CancellationException("Cancelled", e))
                                    return
                                }
                                val endpoint = redactUrl(req.url.toString())
                                when (e) {
                                    is ApiFailure -> {
                                        if (e.status == null && diagnostic.isNotEmpty())
                                            inspect(config, req, body.toString(), response.code, response.headers, diagnostic.toString(), start, request.model)
                                        close(if (e.provider.isBlank()) ApiFailure(e.kind, safe(config, e.raw), e.status ?: response.code, endpoint, e.requestId, config.name) else e)
                                    }
                                    is org.json.JSONException -> {
                                        if (diagnostic.isNotEmpty())
                                            inspect(config, req, body.toString(), response.code, response.headers, diagnostic.toString(), start, request.model)
                                        close(ApiFailure("ProviderError", "Malformed stream event: ${e.message}", response.code, endpoint, provider = config.name))
                                    }
                                    else -> {
                                        if (diagnostic.isNotEmpty())
                                            inspect(config, req, body.toString(), response.code, response.headers, diagnostic.toString(), start, request.model)
                                        close(e)
                                    }
                                }
                            }
                        }
                    }
                )
                awaitClose { call.cancel() }
            }
            .buffer(kotlinx.coroutines.channels.Channel.UNLIMITED)

    /**
     * How reference images travel for [info] on [config] — must mirror [generateImages]: chat image
     * models get `image_url` content parts, OpenRouter's images API `input_references` (data URIs),
     * other image APIs a multipart `/images/edits` upload.
     */
    fun transport(config: ProviderEntity, info: ModelInfo, references: Int): String =
        when {
            references == 0 -> "none"
            info.api == ModelApi.CHAT -> "image_url"
            config.baseUrl.contains("openrouter.ai") -> "input_references"
            VeniceImages.isVenice(config.baseUrl) -> "venice_multi_edit"
            else -> "multipart"
        }

    override suspend fun generateImages(config: ProviderEntity, request: ImageRequest): ImageResult {
        val info = request.model
        val params = JSONObject(request.parameters.toString())
        mergeParameters(params, request.rawParameters, info.capabilities.parameters.takeIf { it.isNotEmpty() }?.plus(setOf("provider", "size", "image_size")))
        val result = when {
            info.api == ModelApi.CHAT -> chatImages(config, request, params)
            config.baseUrl.contains("openrouter.ai") -> {
                val body = JSONObject().put("model", info.id).put("prompt", request.prompt)
                if (request.references.isNotEmpty())
                    body.put(
                        "input_references",
                        JSONArray(
                            request.references.map { if (ImageInput.jpegOnly(info.id)) ImageInput.asJpeg(it) else it }.map {
                                JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", it))
                            }
                        ),
                    )
                params.keys().forEach { body.put(it, params.get(it)) }
                if (ImageInput.losslessFromOpenRouter(info) && !body.has("output_format")) body.put("output_format", "png")
                val path = imageRequestPath(config)
                val (response, headerReqId) = postWithHeaders(config, path, body, info.id, request.networkStage, request.responseMetadata)
                observeImageResponse(response, request)
                pollImageStatusIfSupported(config, request, response, headerReqId)
                    ?: parseImages(response, config.name, headerReqId, path)
            }
            VeniceImages.isVenice(config.baseUrl) -> veniceImages(config, request, params)
            request.references.isNotEmpty() -> editImages(config, request, params)
            else -> {
                val body = JSONObject().put("model", info.id).put("prompt", request.prompt)
                params.keys().forEach { body.put(it, params.get(it)) }
                val path = imageRequestPath(config)
                val (response, headerReqId) = postWithHeaders(config, path, body, info.id, request.networkStage, request.responseMetadata)
                observeImageResponse(response, request)
                pollImageStatusIfSupported(config, request, response, headerReqId)
                    ?: parseImages(response, config.name, headerReqId, path)
            }
        }
        request.networkStage?.invoke("imageCount", result.images.size.toLong())
        return result
    }

    private fun observeImageResponse(result: JSONObject, request: ImageRequest) {
        val report = request.responseMetadata ?: return
        val safeKeys = result.keys().asSequence().filter { it.matches(IMAGE_RESPONSE_KEY) }.take(20).joinToString(",")
        report("schema", safeKeys)
        report("providerStatus", result.optString("status").ifBlank { result.optString("state") }.take(40))
        report("generationId", result.optString("id").ifBlank { result.optString("generation_id") }.take(120))
        when (val error = result.opt("error")) {
            is JSONObject -> {
                report("errorCode", error.optString("code").take(80))
                // The real provider text reaches only the local diagnostics modal (message meta),
                // never logcat; strip image payloads and key-like runs before storing it.
                report("errorMessage", sanitizeProviderMessage(error.optString("message").ifBlank { error.optJSONObject("metadata")?.optString("raw").orEmpty() }))
            }
            is String -> if (error.isNotBlank()) report("errorMessage", sanitizeProviderMessage(error))
        }
        report("hasData", (result.optJSONArray("data")?.length() ?: 0).toString())
        report("hasOutput", (result.optJSONArray("output")?.length() ?: 0).toString())
        report("hasMessage", result.has("message").toString())
    }

    /** Provider error text for local diagnostics: no data URIs, no long base64/key-like runs, one line. */
    internal fun sanitizeProviderMessage(text: String): String =
        text.replace(Regex("data:[\\w/+.-]+;base64,[A-Za-z0-9+/=]+"), "[image data]")
            .replace(Regex("[A-Za-z0-9+/_=-]{48,}"), "[redacted]")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(300)

    private fun dataImages(result: JSONObject): List<Pair<String, String>> {
        val data = result.optJSONArray("data") ?: JSONArray()
        return (0 until data.length()).mapNotNull { data.optJSONObject(it) }.mapNotNull { item ->
            val b64 = item.optString("b64_json").ifBlank { item.optString("base64") }.trim()
            val url = item.optString("original_url").ifBlank { item.optString("full_url") }
                .ifBlank { item.optString("high_res_url") }
                .ifBlank { item.optJSONObject("original")?.optString("url").orEmpty() }
                .ifBlank { item.optJSONObject("image_url")?.optString("url").orEmpty() }
                .ifBlank { item.optString("image_url").takeIf { it.startsWith("https://") || it.startsWith("data:") }.orEmpty() }
                .ifBlank { item.optString("url") }.trim()
            val mime = item.optString("media_type").ifBlank { item.optString("mime_type") }.ifBlank { "image/png" }
            when {
                b64.isNotBlank() -> {
                    val norm = if ('-' in b64 || '_' in b64) b64.replace('-', '+').replace('_', '/') else b64
                    mime to "data:$mime;base64,$norm"
                }
                url.isNotBlank() -> mime to url
                else -> null
            }
        }
    }

    /** Same-origin status URL when an async image response publishes one; never sends credentials to another host. */
    private fun imageStatusUrl(config: ProviderEntity, result: JSONObject): String? {
        val candidate = listOf(
            result.optString("status_url"),
            result.optString("statusUrl"),
            result.optString("polling_url"),
            result.optString("pollingUrl"),
            result.optString("poll_url"),
            result.optString("result_url"),
            result.optString("resultUrl"),
            result.optString("check_url"),
            result.optJSONObject("urls")?.optString("get").orEmpty(),
            result.optJSONObject("urls")?.optString("status").orEmpty(),
        ).firstOrNull { it.isNotBlank() }?.trim() ?: return null
        return validateSameOriginStatusUrl(config, candidate)
    }

    private fun validateSameOriginStatusUrl(config: ProviderEntity, candidate: String): String? {
        val trimmed = candidate.trim()
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            val baseUri = runCatching { java.net.URI(CloudflareWorkersAi.openAiBase(config.baseUrl) ?: config.baseUrl) }.getOrNull() ?: return null
            val targetUri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
            val basePort = if (baseUri.port > 0) baseUri.port else if (baseUri.scheme.equals("https", true)) 443 else 80
            val targetPort = if (targetUri.port > 0) targetUri.port else if (targetUri.scheme.equals("https", true)) 443 else 80
            if (!targetUri.scheme.equals("https", true) ||
                !targetUri.host.orEmpty().equals(baseUri.host.orEmpty(), ignoreCase = true) ||
                targetPort != basePort) return null
            return trimmed
        }
        if ("://" in trimmed || ".." in trimmed) return null
        // «/v1/x» is a path on the provider's origin; appended to a base that already ends in «/v1» it became «/v1/v1/x».
        if (trimmed.startsWith("/")) {
            val baseUri = runCatching { java.net.URI(CloudflareWorkersAi.openAiBase(config.baseUrl) ?: config.baseUrl) }.getOrNull() ?: return null
            if (!baseUri.scheme.equals("https", true) || baseUri.host.isNullOrBlank()) return null
            val port = if (baseUri.port > 0) ":${baseUri.port}" else ""
            return "https://${baseUri.host}$port$trimmed"
        }
        return trimmed
    }

    private val pendingStatuses = setOf("pending", "queued", "processing", "in_progress", "in-progress", "unknown", "accepted", "starting", "running", "waiting")
    private val completedStatuses = setOf("completed", "succeeded", "done", "ready", "finished", "success")

    /**
     * Bounded GET-only polling when the provider returns pending/unknown status WITH a checkable same-origin
     * status endpoint. Never re-sends the generation POST; preserves authentic provider errors if polling fails.
     */
    private suspend fun pollImageStatusIfSupported(
        config: ProviderEntity,
        request: ImageRequest,
        initial: JSONObject,
        headerRequestId: String,
        format: String = "png",
    ): ImageResult? {
        var statusUrl = imageStatusUrl(config, initial) ?: return null
        request.responseMetadata?.invoke("statusUrl", statusUrl)
        val status = initial.optString("status").ifBlank { initial.optString("state") }.lowercase()
        if (status !in pendingStatuses && status.isNotBlank()) return null
        // An answer with no status that already holds its pictures is the result: polling it could only lose what was paid for.
        if (status.isBlank() && (VeniceImages.generated(initial, format).isNotEmpty() || dataImages(initial).isNotEmpty())) return null
        var lastJson = initial
        var lastReqId = headerRequestId
        val attempts = imagePollMaxAttempts.coerceAtLeast(1)
        var transientErrors = 0
        for (attempt in 1..attempts) {
            currentCoroutineContext().ensureActive()
            if (imagePollDelayMs > 0) delay(imagePollDelayMs)
            val raw = try {
                executeBytes(config, this.request(config, statusUrl), "", request.model.id, request.networkStage, request.responseMetadata)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val transient = e is java.io.IOException || (e is ApiFailure && (e.status == 429 || (e.status ?: 0) >= 500))
                if (transient && transientErrors < 2 && attempt < attempts) {
                    transientErrors++
                    continue
                }
                throw e
            }
            transientErrors = 0
            lastReqId = raw.requestId.ifBlank { lastReqId }
            val bytesMime = VeniceImages.picture(raw.bytes)
            if (raw.contentType.startsWith("image/") || (!raw.contentType.contains("json", true) && bytesMime != null)) {
                val mime = bytesMime ?: throw ApiFailure("EmptyResponse", "Image status endpoint returned non-image bytes", 200, endpoint = statusUrl, requestId = lastReqId, provider = config.name)
                return ImageResult(listOf(mime to "data:$mime;base64," + android.util.Base64.encodeToString(raw.bytes, android.util.Base64.NO_WRAP)), null)
            }
            val polled = jsonBody(String(raw.bytes, Charsets.UTF_8), config, statusUrl)
            lastJson = polled
            observeImageResponse(polled, request)
            imageStatusUrl(config, polled)?.let { next -> statusUrl = next; request.responseMetadata?.invoke("statusUrl", next) }
            val images = VeniceImages.generated(polled, format).ifEmpty { dataImages(polled) }
            if (images.isNotEmpty()) return ImageResult(images, polled.optJSONObject("usage"))
            if (!polled.isNull("error")) return parseImages(polled, config.name, lastReqId, statusUrl)
            val polledStatus = polled.optString("status").ifBlank { polled.optString("state") }.lowercase()
            if (polledStatus in setOf("failed", "error", "rejected", "cancelled", "canceled")) {
                val reqId = lastReqId.ifBlank { polled.optString("id").ifBlank { polled.optString("generation_id") } }
                throw ApiFailure(errorKind(200, polled.toString()), polled.toString(), 200, endpoint = statusUrl, requestId = reqId, provider = config.name)
            }
            if (polledStatus in completedStatuses) return parseImages(polled, config.name, lastReqId, statusUrl)
        }
        val genId = lastJson.optString("id").ifBlank { lastJson.optString("generation_id") }
        val finalStatus = lastJson.optString("status").ifBlank { lastJson.optString("state") }.ifBlank { status }
        val reqId = lastReqId.ifBlank { genId }
        throw ApiFailure("RecoveryRequired", "Provider returned $finalStatus image status after $attempts status checks (id=$genId)", 200, endpoint = statusUrl, requestId = reqId, provider = config.name)
    }

    /**
     * Idempotent GET-only check for an already submitted image job (`statusUrl` from `UNKNOWN_STATUS` or
     * expired-URL refresh). Never issues a duplicate generation POST.
     */
    suspend fun recoverImage(
        config: ProviderEntity,
        modelId: String,
        statusUrl: String,
        format: String = "png",
        networkStage: ((String, Long) -> Unit)? = null,
        responseMetadata: ((String, String) -> Unit)? = null,
    ): ImageResult {
        val safeUrl = validateSameOriginStatusUrl(config, statusUrl)
            ?: throw ApiFailure("RecoveryRequired", "Invalid status URL for image recovery", provider = config.name)
        val probeModel = ModelInfo.parse(JSONObject().put("id", modelId).put("name", modelId))
        val probeRequest = ImageRequest(probeModel, "", networkStage = networkStage, responseMetadata = responseMetadata)
        val raw = executeBytes(config, this.request(config, safeUrl), "", modelId, networkStage, responseMetadata)
        val bytesMime = VeniceImages.picture(raw.bytes)
        if (raw.contentType.startsWith("image/") || (!raw.contentType.contains("json", true) && bytesMime != null)) {
            val mime = bytesMime ?: throw ApiFailure("EmptyResponse", "Recovered image endpoint returned non-image bytes", 200, endpoint = safeUrl, requestId = raw.requestId, provider = config.name)
            return ImageResult(listOf(mime to "data:$mime;base64," + android.util.Base64.encodeToString(raw.bytes, android.util.Base64.NO_WRAP)), null)
        }
        val json = jsonBody(String(raw.bytes, Charsets.UTF_8), config, safeUrl)
        observeImageResponse(json, probeRequest)
        val direct = VeniceImages.generated(json, format).ifEmpty { dataImages(json) }
        if (direct.isNotEmpty()) return ImageResult(direct, json.optJSONObject("usage"))
        // A job still running whose reply names no status address of its own is asked again at the address it was read from.
        val pollable = if (imageStatusUrl(config, json) == null) JSONObject(json.toString()).put("status_url", safeUrl) else json
        pollImageStatusIfSupported(config, probeRequest, pollable, raw.requestId, format)?.let { return it }
        return parseImages(json, config.name, raw.requestId, safeUrl)
    }

    private fun parseImages(result: JSONObject, provider: String, headerRequestId: String = "", endpoint: String = ""): ImageResult {
        val data = result.optJSONArray("data") ?: JSONArray()
        val images = dataImages(result)
        if (images.isNotEmpty()) return ImageResult(images, result.optJSONObject("usage"))
        val genId = result.optString("id").ifBlank { result.optString("generation_id") }
        val reqId = headerRequestId.ifBlank { genId }
        val status = result.optString("status").ifBlank { result.optString("state") }.lowercase()
        // HTTP 2xx carrying an error object is a provider error, not an empty success.
        if (!result.isNull("error")) {
            val error = result.opt("error")
            val msg = when (error) {
                is JSONObject -> error.optString("message").ifBlank { error.optJSONObject("metadata")?.optString("raw").orEmpty() }
                is String -> error
                else -> ""
            }
            if ((error is JSONObject && error.length() > 0) || (error is String && error.isNotBlank())) {
                val body = JSONObject().put("error", error).toString()
                throw ApiFailure(errorKind(200, "$body $msg"), body, 200, endpoint = endpoint, requestId = reqId, provider = provider)
            }
        }
        // A job the provider accepted and is still running (any of its running statuses) may finish and be billed: it is an
        // ambiguous delivery that blocks a blind re-send, never «unsupported» or «empty», which let «Повторити» pay twice
        // (the audit of 9.2.4, H5). One set of running statuses for polling and for this answer.
        if (status in pendingStatuses && status != "unknown")
            throw ApiFailure("RecoveryRequired", "Provider returned a $status image job without a result endpoint (id=${genId.ifBlank { "none" }})", 200, endpoint = endpoint, requestId = reqId, provider = provider)
        if (status == "unknown" || (genId.isNotBlank() && status.isBlank()))
            throw ApiFailure("RecoveryRequired", "Provider returned unknown image generation status (id=$genId, status=${status.ifBlank { "empty" }})", 200, endpoint = endpoint, requestId = reqId, provider = provider)
        val safeFields = result.keys().asSequence().filter { !it.equals("content_policy_violation_count", true) || result.optInt(it, 0) > 0 }.joinToString(",")
        throw ApiFailure("EmptyResponse",
            "Successful provider response contained no image payload (dataItems=${data.length()}, fields=$safeFields)",
            200, endpoint = endpoint, requestId = reqId, provider = provider)
    }

    /**
     * Venice's native image endpoints (VeniceImages): an edit model takes the references and answers with the picture itself; a
     * generation model takes text only. A reference sent to a generation model would be dropped by Venice: it is refused here.
     */
    private suspend fun veniceImages(config: ProviderEntity, request: ImageRequest, params: JSONObject): ImageResult {
        val raw = request.model.raw
        if (VeniceImages.isEdit(raw)) {
            if (request.references.isEmpty())
                throw ApiFailure("UnsupportedFeature", "Venice edit model ${request.model.id} needs at least one image; choose a Venice image model for a picture without a reference.", provider = config.name)
            val editParams = JSONObject(params.toString())
            val constraints = raw.optJSONObject(VeniceImages.CONSTRAINTS) ?: JSONObject()
            val listed = constraints.optJSONArray("aspectRatios")
                ?: raw.optJSONObject("supported_parameters")?.optJSONObject("aspect_ratio")?.optJSONArray("values")
            val ratios = listed?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            if (ratios.isNotEmpty()) {
                val asked = editParams.optString("aspect_ratio").ifBlank { null }
                    ?: editParams.optString("size").ifBlank { null }?.let(VeniceImages::ratioOfSize)
                editParams.remove("size")
                if (asked != null) VeniceImages.nearest(asked, ratios)?.let { editParams.put("aspect_ratio", it) }
                else editParams.remove("aspect_ratio")
            }
            val body = VeniceImages.editBody(request.model.id, request.prompt, request.references, editParams, VeniceImages.optimizesPrompt(raw), raw)
            val summary = "json: prompt + ${request.references.size} image(s)"
            val response = executeBytes(config, this.request(config, VeniceImages.MULTI_EDIT, body), summary, request.model.id, request.networkStage, request.responseMetadata)
            val bytesMime = VeniceImages.picture(response.bytes)
            if (!response.contentType.startsWith("image/") && bytesMime == null) {
                val json = jsonBody(String(response.bytes, Charsets.UTF_8), config, VeniceImages.MULTI_EDIT)
                observeImageResponse(json, request)
                imageStatusUrl(config, json)?.let { request.responseMetadata?.invoke("statusUrl", it) }
                val outFmt = body.optString("output_format")
                val immediate = VeniceImages.generated(json, outFmt).ifEmpty { dataImages(json) }
                if (immediate.isNotEmpty()) return ImageResult(immediate, json.optJSONObject("usage"))
                pollImageStatusIfSupported(config, request, json, response.requestId, outFmt)?.let { return it }
                return parseImages(json, config.name, response.requestId, VeniceImages.MULTI_EDIT)
            }
            // The picture's own bytes say what it is (VEN-03): a body that is no picture is no result, whatever its header says.
            val mime = bytesMime ?: throw ApiFailure("EmptyResponse", "Venice multi-edit answered ${response.contentType} with ${response.bytes.size} bytes that are no picture", 200, endpoint = VeniceImages.MULTI_EDIT, requestId = response.requestId, provider = config.name)
            return ImageResult(listOf(mime to "data:$mime;base64," + android.util.Base64.encodeToString(response.bytes, android.util.Base64.NO_WRAP)), null)
        }
        if (request.references.isNotEmpty())
            throw ApiFailure("UnsupportedFeature", "Venice image model ${request.model.id} takes no reference image; choose a Venice edit model (for example qwen-edit-uncensored).", provider = config.name)
        val body = VeniceImages.generateBody(raw, request.model.id, request.prompt, params)
        val genRaw = executeBytes(config, this.request(config, VeniceImages.GENERATE, body), "json: prompt", request.model.id, request.networkStage, request.responseMetadata)
        val genBytesMime = VeniceImages.picture(genRaw.bytes)
        if (genRaw.contentType.startsWith("image/") || (!genRaw.contentType.contains("json", true) && genBytesMime != null)) {
            val mime = genBytesMime ?: throw ApiFailure("EmptyResponse", "Venice generate answered ${genRaw.contentType} with ${genRaw.bytes.size} bytes that are no picture", 200, endpoint = VeniceImages.GENERATE, requestId = genRaw.requestId, provider = config.name)
            return ImageResult(listOf(mime to "data:$mime;base64," + android.util.Base64.encodeToString(genRaw.bytes, android.util.Base64.NO_WRAP)), null)
        }
        val response = jsonBody(String(genRaw.bytes, Charsets.UTF_8), config, VeniceImages.GENERATE)
        val headerReqId = genRaw.requestId
        observeImageResponse(response, request)
        imageStatusUrl(config, response)?.let { request.responseMetadata?.invoke("statusUrl", it) }
        val fmt = body.optString("format")
        val images = VeniceImages.generated(response, fmt).ifEmpty { dataImages(response) }
        if (images.isNotEmpty()) return ImageResult(images, response.optJSONObject("usage"))
        pollImageStatusIfSupported(config, request, response, headerReqId, fmt)?.let { return it }
        if ((response.optJSONArray("data")?.length() ?: 0) > 0 || !response.isNull("error") ||
            response.optString("status").ifBlank { response.optString("state") }.lowercase() in pendingStatuses) {
            return parseImages(response, config.name, headerReqId, VeniceImages.GENERATE)
        }
        val reqId = headerReqId.ifBlank { response.optString("id").ifBlank { response.optString("generation_id") } }
        val violations = response.optInt("content_policy_violation_count", 0)
        if (violations > 0) {
            throw ApiFailure("InvalidRequest", "Venice content policy blocked all generated variants (content_policy_violation_count=$violations)", 200, endpoint = VeniceImages.GENERATE, requestId = reqId, provider = config.name)
        }
        throw ApiFailure("EmptyResponse", "Venice returned no image payload (id=${response.optString("id")})", 200, endpoint = VeniceImages.GENERATE, requestId = reqId, provider = config.name)
    }

    /** OpenAI-style multipart edits for providers whose image API takes files. */
    private suspend fun editImages(config: ProviderEntity, request: ImageRequest, params: JSONObject): ImageResult {
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
        multipart.addFormDataPart("model", request.model.id)
        multipart.addFormDataPart("prompt", request.prompt)
        params.keys().forEach { multipart.addFormDataPart(it, params.get(it).toString()) }
        request.references.forEachIndexed { index, ref ->
            require(ref.startsWith("data:")) { "Reference images must be local for this provider" }
            val mime = ref.substringAfter("data:").substringBefore(';')
            val bytes = android.util.Base64.decode(ref.substringAfter(','), android.util.Base64.DEFAULT)
            multipart.addFormDataPart(
                if (request.references.size > 1) "image[]" else "image",
                "reference-$index.${mime.substringAfter('/')}",
                bytes.toRequestBody(mime.toMediaType()),
            )
        }
        val path = config.imagePath.replace("generations", "edits").let { if (it == config.imagePath) "images/edits" else it }
        val b = Request.Builder().url(url(config, path)).post(multipart.build())
        headers(config, b)
        val raw = executeBytes(config, b.build(), "multipart: prompt + ${request.references.size} image(s)", request.model.id,
            request.networkStage, request.responseMetadata)
        val response = jsonBody(String(raw.bytes, Charsets.UTF_8), config, path)
        observeImageResponse(response, request)
        return pollImageStatusIfSupported(config, request, response, raw.requestId)
            ?: parseImages(response, config.name, raw.requestId, path)
    }

    /** Chat models with image output (OpenRouter `modalities`). */
    private suspend fun chatImages(config: ProviderEntity, request: ImageRequest, params: JSONObject): ImageResult {
        val imageConfig = JSONObject()
        listOf("aspect_ratio", "image_size").forEach { key ->
            if (params.has(key)) imageConfig.put(key, params.remove(key))
        }
        params.optString("resolution").takeIf { it.isNotBlank() }?.let {
            imageConfig.put("image_size", it)
            params.remove("resolution")
        }
        val turns = listOf(Turn("user", request.prompt, request.references.map { if (ImageInput.jpegOnly(request.model.id)) ImageInput.asJpeg(it) else it }))
        val chat =
            ChatRequest(
                request.model.id,
                turnsJson(turns, false),
                rawParameters = params.toString(),
                stream = false,
                imageOutput = true,
                imageConfig = imageConfig,
            )
        val images = mutableListOf<Pair<String, String>>()
        val text = StringBuilder()
        var usage: JSONObject? = null
        var servedBy = ""
        var finishReason = ""
        val started = System.currentTimeMillis()
        chat(config, chat).collect { event ->
            when (event) {
                is StreamEvent.Image ->
                    images += (event.url.substringAfter("data:", "").substringBefore(';').ifBlank { "image/png" }) to event.url
                is StreamEvent.Text -> text.append(event.value)
                is StreamEvent.Served -> if (event.provider.isNotBlank()) servedBy = event.provider
                is StreamEvent.Finish -> if (event.native.isNotBlank() || event.reason.isNotBlank()) finishReason = event.native.ifBlank { event.reason }
                is StreamEvent.Usage -> runCatching { JSONObject(event.raw) }.getOrNull()?.let { part ->
                    val merged = usage ?: JSONObject().also { usage = it }
                    dev.flak.ai.domain.UsageMath.mergeStep(merged, part)
                }
                else -> Unit
            }
        }
        val reqId = usage?.optString("response_id")?.takeIf { it.isNotBlank() }
            ?: usage?.optString("id")?.takeIf { it.isNotBlank() }
            ?: ""
        if (reqId.isNotBlank()) request.responseMetadata?.invoke("requestId", reqId)
        if (images.isEmpty()) {
            request.responseMetadata?.invoke("providerStatus", finishReason.ifBlank { "no_image" })
            usage?.let { u ->
                val parentCost = currentCoroutineContext()[dev.flak.ai.domain.CallCost]
                if (parentCost == null || parentCost.purpose == dev.flak.ai.domain.CallCost.PURPOSE_TURN) {
                    val refused = JSONObject(u.toString()).put(dev.flak.ai.domain.UsageMath.STATUS, "refused")
                    val billedCost = dev.flak.ai.domain.CallCost(
                        parentCost?.conversationId.orEmpty(),
                        parentCost?.turnId.orEmpty(),
                        "image",
                        parentCost?.rootTurnId.orEmpty(),
                    )
                    meter?.record(billedCost, config, request.model.id, refused.toString(), System.currentTimeMillis() - started)
                }
            }
            val msg = buildString {
                if (servedBy.isNotBlank()) append(servedBy).append(" returned no image. ")
                else append("Model returned no image. ")
                if (finishReason.isNotBlank()) append("Finish: ").append(finishReason).append(". ")
                append("Text: ").append(text.take(1500))
            }
            val rawPayload = if (servedBy.isNotBlank()) {
                JSONObject().put("provider", servedBy)
                    .put("error", JSONObject().put("message", msg).put("metadata", JSONObject().put("provider_name", servedBy)))
                    .toString()
            } else msg
            throw ApiFailure("UnsupportedFeature", rawPayload, status = 200, endpoint = config.chatPath, requestId = reqId, provider = config.name)
        }
        return ImageResult(images, usage, text.toString())
    }

    override suspend fun embed(config: ProviderEntity, model: String, inputs: List<String>): List<FloatArray> {
        if (config.protocol == "ANTHROPIC")
            throw ApiFailure("UnsupportedFeature", "Anthropic API has no embeddings endpoint", provider = config.name)
        val body = JSONObject().put("model", model).put("input", JSONArray(inputs))
        val started = System.currentTimeMillis()
        val result = post(config, "embeddings", body, model)
        // A chat's query embedding is recorded like any helper request (purpose set by the caller, see CallCost).
        result.optJSONObject("usage")?.let { meter?.record(currentCoroutineContext()[dev.flak.ai.domain.CallCost], config, model, it.toString(), System.currentTimeMillis() - started) }
        val data = result.optJSONArray("data") ?: JSONArray()
        return (0 until data.length())
            .map { data.getJSONObject(it) }
            .sortedBy { it.optInt("index") }
            .map { item ->
                val v = item.getJSONArray("embedding")
                FloatArray(v.length()) { v.getDouble(it).toFloat() }
            }
            .also { require(it.size == inputs.size) { "Embedding count mismatch" } }
    }
}

fun redactHeader(name: String, value: String): String =
    if (name.equals("Content-Type", true) || name.equals("anthropic-version", true) ||
        name.equals("X-Title", true) || name.equals("Accept", true))
        value
    else if (name.equals("Authorization", true) && value.contains(' '))
        value.substringBefore(' ') + " ••••••••"
    else "••••••••"

/** Kept for compatibility; delegates to [ModelInfo]. */
/**
 * Cloudflare Workers AI through its OpenAI-compatible base
 * (`https://api.cloudflare.com/client/v4/accounts/{account}/ai/v1`).
 */
object CloudflareWorkersAi {
    const val PAGE_SIZE = 100
    private const val MAX_PAGES = 20

    /**
     * `…/accounts/{account}` for a Workers AI URL on api.cloudflare.com; null for anything else.
     * Accepts what people paste: the OpenAI root `…/ai/v1`, a full endpoint from the docs
     * (`…/ai/v1/chat/completions`), `…/ai`, `…/ai/run/…` or just `…/accounts/{account}`.
     */
    fun accountBase(baseUrl: String): String? {
        val uri = runCatching { java.net.URI(baseUrl.trim()) }.getOrNull() ?: return null
        if (!uri.host.orEmpty().equals("api.cloudflare.com", ignoreCase = true)) return null
        val path = uri.path.orEmpty().trimEnd('/')
        val match = Regex("^(/client/v4/accounts/[^/]+)(/ai(/.*)?)?$").find(path) ?: return null
        return "${uri.scheme}://${uri.rawAuthority}" + match.groupValues[1]
    }

    /** The OpenAI-compatible root `…/accounts/{account}/ai/v1` for any Workers AI URL; null otherwise. */
    fun openAiBase(baseUrl: String): String? = accountBase(baseUrl)?.let { "$it/ai/v1" }

    /**
     * Null when the key is an active Cloudflare API token, else the reason. An account-owned token
     * is verified at `accounts/{id}/tokens/verify`, a user token at `user/tokens/verify`; one of
     * them answers for a valid token of either kind.
     */
    suspend fun verifyToken(account: String, fetch: suspend (String) -> JSONObject): String? {
        fun active(o: JSONObject) = o.optBoolean("success") && o.optJSONObject("result")?.optString("status") == "active"
        fun reason(o: JSONObject) = o.optJSONObject("result")?.optString("status")?.takeIf { it.isNotBlank() }?.let { "Token $it" }
            ?: dev.flak.ai.domain.providerMessage(o.toString()).ifBlank { "Invalid API token" }
        var lastReason = "Invalid API token"
        for (url in listOf("$account/tokens/verify", account.substringBefore("/accounts/") + "/user/tokens/verify")) {
            val response = try {
                fetch(url)
            } catch (e: ApiFailure) {
                // The other kind of token (or a wrong account id) fails here; the next route decides.
                if (e.kind !in setOf("Unauthorized", "InvalidRequest", "UnsupportedFeature")) throw e
                lastReason = dev.flak.ai.domain.providerMessage(e.raw).ifBlank { e.raw.take(300) }
                continue
            }
            if (active(response)) return null
            lastReason = reason(response)
        }
        return lastReason
    }

    /** The cheapest generation that proves the chat route and the model: one output token, no stream. */
    fun probeBody(model: String): JSONObject = JSONObject().put("model", model)
        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
        .put("max_tokens", 1).put("stream", false)

    fun searchUrl(account: String, page: Int) = "$account/ai/models/search?per_page=$PAGE_SIZE&page=$page"

    /**
     * Every model the OpenAI-compatible endpoints can run: text generation through
     * chat/completions, embeddings through embeddings. Other tasks (image, speech, translation…)
     * have no endpoint there, so they are not offered for this provider.
     */
    suspend fun catalog(fetch: suspend (Int) -> JSONObject): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        for (page in 1..MAX_PAGES) {
            val response = fetch(page)
            if (response.has("success") && !response.optBoolean("success"))
                throw ApiFailure("ProviderError", response.toString())
            val result = response.optJSONArray("result") ?: JSONArray()
            for (i in 0 until result.length()) model(result.optJSONObject(i) ?: continue)?.let(out::add)
            if (result.length() < PAGE_SIZE) break
        }
        return out.distinctBy { it.optString("id") }
    }

    /** One search result as the catalog shape FlaK reads; null for a task with no OpenAI endpoint. */
    fun model(o: JSONObject): JSONObject? {
        val id = o.optString("name").ifBlank { return null }
        val task = (o.optJSONObject("task")?.optString("name") ?: o.optString("task")).lowercase()
        val api = when {
            task.contains("text generation") -> "chat"
            task.contains("embedding") -> "embeddings"
            else -> return null
        }
        val properties = o.optJSONArray("properties")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
            .associate { it.optString("property_id") to it.opt("value")?.toString().orEmpty() }
        return JSONObject()
            .put("id", id)
            .put("name", id)
            .put("description", o.optString("description"))
            .put("_api", api)
            .put("architecture", JSONObject()
                .put("input_modalities", JSONArray().put("text"))
                .put("output_modalities", JSONArray().put(if (api == "chat") "text" else "embeddings")))
            .apply { properties["context_window"]?.toIntOrNull()?.let { put("context_length", it) } }
    }
}

fun normalizeModel(o: JSONObject, image: Boolean = false): CatalogModel {
    val info = ModelInfo.parse(o, image)
    return CatalogModel(info.id, info.name, info.description, info.context, info.capabilities, o.toString())
}

/**
 * Image attachment ("mime|path") → provider-ready `data:` URL with the image's REAL format.
 *
 * Never turns bytes into text: the result is always an image data URL for an image content part.
 * The MIME type is taken from the bytes (a ".png" that is really WebP/JPEG is labelled correctly),
 * formats providers do not all accept (HEIC, GIF, BMP…) and oversized images are re-encoded to
 * JPEG/PNG with the long side ≤ [ImageInput.MAX_SIDE]. Results are cached per file version.
 */
fun encodeAttachment(value: String): String = ImageInput.dataUrl(value)

/**
 * A video the user attaches (VIDEO-01): recognised by its bytes, kept as a file, sent whole as a data URL to a model whose
 * catalog lists video input. Providers take inline video only up to about 20 MB, so a larger one is refused at attach.
 */
object VideoInput {
    const val MAX_BYTES = 20L * 1024 * 1024

    /** Real video type from its first bytes; null when the bytes are not a recognised video. Image brands (HEIC, AVIF) are not video. */
    fun sniff(head: ByteArray): String? {
        fun at(i: Int, vararg b: Int) = head.size >= i + b.size && b.indices.all { head[i + it] == b[it].toByte() }
        fun brand() = if (head.size >= 12) String(head, 8, 4, Charsets.ISO_8859_1) else ""
        return when {
            at(0, 0x1A, 0x45, 0xDF, 0xA3) -> "video/webm"
            at(4, 'f'.code, 't'.code, 'y'.code, 'p'.code) -> when {
                ImageInput.sniff(head) != null -> null
                brand() == "qt  " -> "video/quicktime"
                brand().startsWith("3g") -> "video/3gpp"
                brand().startsWith("M4A") || brand() == "M4B " -> null
                else -> "video/mp4"
            }
            else -> null
        }
    }

    fun dataUrl(mime: String, file: java.io.File): String {
        require(file.isFile) { "Video file is missing" }
        require(file.length() <= MAX_BYTES) { "Video is larger than ${MAX_BYTES / 1024 / 1024} MB" }
        val bytes = file.readBytes()
        // «Очищати відео»: a copy without location, device, author and dates; one that cannot be cleaned is not sent (fail closed).
        val sent = if (dev.flak.ai.domain.privacy.MetadataPolicy.forModel(dev.flak.ai.domain.privacy.MediaKind.VIDEO))
            dev.flak.ai.domain.privacy.MetadataSanitizer.cleanBytes(bytes, file.name).bytes else bytes
        return "data:$mime;base64," + android.util.Base64.encodeToString(sent, android.util.Base64.NO_WRAP)
    }
}

/**
 * A video for a model that sees images but not video (VIDEO-02; the user's request of 2026-10-22: «Якщо прямої підтримки немає —
 * передбач обробку ключових кадрів, таймкодів … Якщо аналіз недоступний, чесно повідомляй про обмеження»). Up to [MAX_FRAMES]
 * frames evenly through it, the long side at most [FRAME_SIDE] px (a frame costs a few hundred tokens), and FlaK's note with
 * their times and what the model does not get: the sound and what happens between the frames.
 */
object VideoFrames {
    const val MAX_FRAMES = 6
    const val FRAME_SIDE = 640

    data class Sampled(val frames: List<String>, val note: String)

    private val cache = object : android.util.LruCache<String, Sampled>(4) {}

    fun of(file: java.io.File): Sampled {
        require(file.isFile) { "Video file is missing" }
        val key = file.absolutePath + ":" + file.length() + ":" + file.lastModified()
        cache.get(key)?.let { return it }
        val retriever = android.media.MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val count = if (duration <= 0) 1 else minOf(MAX_FRAMES.toLong(), maxOf(1L, duration / 2_000)).toInt()
            val times = (0 until count).map { k -> if (count == 1) 0L else duration * (2 * k + 1) / (2 * count) }
            val taken = times.mapNotNull { t ->
                retriever.getFrameAtTime(t * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { t to frame(it) }
            }
            require(taken.isNotEmpty()) { "No frame could be read from the video" }
            val note = "[FlaK: this model does not read video, so the user's video (" + clock(duration) + ") is given as " + taken.size +
                " frames taken at " + taken.joinToString(", ") { clock(it.first) } + ", in order. Its sound and what happens between the frames are not given.]"
            return Sampled(taken.map { it.second }, note).also { cache.put(key, it) }
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun frame(bitmap: android.graphics.Bitmap): String {
        val scale = minOf(1f, FRAME_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height))
        val scaled = if (scale < 1f) bitmap.scale((bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1)) else bitmap
        return try {
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
            "data:image/jpeg;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
        }
    }

    private fun clock(ms: Long): String = (ms / 1000).let { "%d:%02d".format(it / 60, it % 60) }
}

object ImageInput {
    const val MAX_SIDE = 2048
    // A detailed opaque 1536 × 2048 PNG can exceed 4 MiB even at the requested dimensions.
    // Bound the direct read, but don't add a lossy encode just because the original is detailed.
    const val MAX_BYTES = 12 * 1024 * 1024
    private val direct = setOf("image/png", "image/jpeg", "image/webp")

    /** Real image type from magic bytes; null when the bytes are not a recognised image. */
    fun sniff(head: ByteArray): String? {
        fun at(i: Int, vararg b: Int) = head.size >= i + b.size && b.indices.all { head[i + it] == b[it].toByte() }
        return when {
            at(0, 0x89, 'P'.code, 'N'.code, 'G'.code) -> "image/png"
            at(0, 0xFF, 0xD8, 0xFF) -> "image/jpeg"
            at(0, 'R'.code, 'I'.code, 'F'.code, 'F'.code) && at(8, 'W'.code, 'E'.code, 'B'.code, 'P'.code) -> "image/webp"
            at(0, 'G'.code, 'I'.code, 'F'.code, '8'.code) -> "image/gif"
            at(0, 'B'.code, 'M'.code) -> "image/bmp"
            at(4, 'f'.code, 't'.code, 'y'.code, 'p'.code) && (at(8, 'h'.code, 'e'.code, 'i'.code) || at(8, 'h'.code, 'e'.code, 'v'.code) || at(8, 'm'.code, 'i'.code, 'f'.code) || at(8, 'a'.code, 'v'.code, 'i'.code)) -> if (at(8, 'a'.code, 'v'.code, 'i'.code)) "image/avif" else "image/heic"
            else -> null
        }
    }

    /**
     * IMG-70: OpenAI's image models on OpenRouter's images API refused a PNG reference as «unsupported mimetype
     * ('image\\/png')» while the JPEG beside it passed (Pixel 10, 8.0.12, GPT Image 2, Character 1's «5939.png»). FlaK's data
     * URL was a real PNG labelled image/png; the label is lost on the way to OpenAI. Their references go as JPEG, through the
     * images API and the chat image models (`openai/gpt-5-image…`) alike.
     */
    fun jpegOnly(modelId: String): Boolean = modelId.startsWith("openai/")

    /**
     * IMG-142: OpenRouter answers Seedream 5.x with a JPEG of quality 75 unless `output_format: png` is asked (Seedream 4.5 comes at
     * quality 95); the lossy copy smeared skin and hair (measured 2026-11-15: 0.5–1 bit a pixel at 1536×2048).
     */
    fun losslessFromOpenRouter(modelId: String): Boolean = modelId.startsWith("bytedance-seed/seedream-5", ignoreCase = true)

    fun losslessFromOpenRouter(info: ModelInfo): Boolean =
        losslessFromOpenRouter(info.id) ||
            (info.param("output_format") as? dev.flak.ai.domain.ParamSpec.Choice)?.values?.any { it.equals("png", ignoreCase = true) } == true

    private const val JPEG_CACHE_MAX = 32
    private val jpegCache = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > JPEG_CACHE_MAX
    }
    internal val jpegEncodeCount = java.util.concurrent.atomic.AtomicInteger(0)

    internal fun clearJpegCache() {
        synchronized(jpegCache) { jpegCache.clear() }
        jpegEncodeCount.set(0)
    }

    /** A PNG data URL as JPEG (quality 96); cached by SHA-256 of decoded PNG bytes so identical references are not re-encoded. */
    fun asJpeg(dataUrl: String): String {
        if (!dataUrl.startsWith("data:image/png;")) return dataUrl
        val bytes = runCatching { android.util.Base64.decode(dataUrl.substringAfter(','), android.util.Base64.DEFAULT) }.getOrNull() ?: return dataUrl
        val shaKey = runCatching {
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }.getOrNull()
        if (shaKey != null) {
            synchronized(jpegCache) { jpegCache[shaKey]?.let { return it } }
        }
        val png = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return dataUrl
        val flat = createBitmap(png.width, png.height)
        android.graphics.Canvas(flat).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(png, 0f, 0f, null) }
        val out = java.io.ByteArrayOutputStream()
        flat.compress(android.graphics.Bitmap.CompressFormat.JPEG, 96, out)
        png.recycle(); flat.recycle()
        jpegEncodeCount.incrementAndGet()
        val encoded = "data:image/jpeg;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        if (shaKey != null) {
            synchronized(jpegCache) { jpegCache[shaKey] = encoded }
        }
        return encoded
    }

    data class Prepared(val mime: String, val bytes: ByteArray, val width: Int, val height: Int, val reencoded: Boolean)

    fun prepare(file: java.io.File): Prepared {
        require(file.isFile) { "Файл зображення відсутній" }
        val head = file.inputStream().use { input -> ByteArray(16).also { input.read(it) } }
        val real = sniff(head) ?: throw IllegalArgumentException("Файл «${file.name}» не є зображенням підтримуваного формату")
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        // Standard formats within limits go as they are (pixels untouched, real MIME); with «Очищати фотографії» without their
        // metadata. One the sanitizer cannot clean is re-encoded below, which writes none at all.
        if (real in direct && file.length() <= MAX_BYTES && w in 1..MAX_SIDE && h in 1..MAX_SIDE) {
            val bytes = file.readBytes()
            if (!dev.flak.ai.domain.privacy.MetadataPolicy.forModel(dev.flak.ai.domain.privacy.MediaKind.PHOTO)) return Prepared(real, bytes, w, h, false)
            runCatching { dev.flak.ai.domain.privacy.MetadataSanitizer.cleanBytes(bytes, file.name).bytes }.getOrNull()?.let { return Prepared(real, it, w, h, false) }
        }
        // Re-encode: unsupported format for some providers, too large, dimensions unknown, or metadata that could not be removed.
        var sample = 1
        while (maxOf(w, h) / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded =
            android.graphics.BitmapFactory.decodeFile(file.absolutePath, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw IllegalArgumentException("Не вдалося прочитати зображення «${file.name}» ($real)")
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(decoded.width, decoded.height))
        val scaled = if (scale < 1f) decoded.scale((decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1)) else decoded
        // A decoded bitmap ignores the EXIF orientation and the re-encoded file carries none: the turn is applied to the pixels.
        val bitmap = upright(file, scaled)
        val png = real == "image/png"
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(if (png) android.graphics.Bitmap.CompressFormat.PNG else android.graphics.Bitmap.CompressFormat.JPEG, 96, out)
        return Prepared(if (png) "image/png" else "image/jpeg", out.toByteArray(), bitmap.width, bitmap.height, true)
    }

    /** [bitmap] decoded from [file] turned as the file's EXIF orientation says (a decoded bitmap ignores it); the one owner of that turn. */
    internal fun upright(file: java.io.File, bitmap: android.graphics.Bitmap): android.graphics.Bitmap {
        val exif = runCatching { androidx.exifinterface.media.ExifInterface(file.absolutePath) }.getOrNull() ?: return bitmap
        val degrees = exif.rotationDegrees
        if (degrees == 0 && !exif.isFlipped) return bitmap
        val m = android.graphics.Matrix().apply { if (exif.isFlipped) postScale(-1f, 1f); postRotate(degrees.toFloat()) }
        return android.graphics.Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    }

    /**
     * The disk-cache name of one file version. It was a 32-bit String.hashCode: two different
     * images colliding would have sent the other one, unasked, as this reference. Copies cached
     * under the old short names are simply never read again.
     */
    internal fun cacheKey(file: java.io.File): String {
        val clean = dev.flak.ai.domain.privacy.MetadataPolicy.forModel(dev.flak.ai.domain.privacy.MediaKind.PHOTO)
        return java.security.MessageDigest.getInstance("SHA-256").digest("${file.absolutePath}:${file.length()}:${file.lastModified()}:clean=$clean:v3".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    /** Re-encoded copies live on disk (keyed by file version), never as big strings in memory. */
    private fun cached(file: java.io.File): Prepared {
        val dir = java.io.File(System.getProperty("java.io.tmpdir") ?: ".", "flak-prepared").apply { mkdirs() }
        val key = cacheKey(file)
        dir.listFiles { f -> f.name.startsWith("$key.") }?.firstOrNull()?.let { hit ->
            return Prepared(if (hit.extension == "png") "image/png" else "image/jpeg", hit.readBytes(), 0, 0, true)
        }
        val p = prepare(file)
        if (p.reencoded) runCatching { java.io.File(dir, "$key.${if (p.mime == "image/png") "png" else "jpg"}").writeBytes(p.bytes) }
        return p
    }

    /**
     * Encoded data URLs of recently used files (character references are sent with every photo):
     * a file version is read and base64-encoded once, not on every request. Bounded by size.
     */
    private const val URL_CACHE_CHARS = 8_000_000
    private val urls = LinkedHashMap<String, String>(16, 0.75f, true)
    private var urlChars = 0L

    /** Removes both prepared bytes on disk and encoded data URLs when a temporary chat ends. */
    fun evict(file: java.io.File) {
        val hash = cacheKey(file)
        val dir = java.io.File(System.getProperty("java.io.tmpdir") ?: ".", "flak-prepared")
        dir.listFiles { f -> f.name.startsWith("$hash.") }?.forEach { runCatching { it.delete() } }
        synchronized(urls) {
            val iterator = urls.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.startsWith("${file.absolutePath}:")) {
                    urlChars -= entry.value.length
                    iterator.remove()
                }
            }
        }
    }

    fun dataUrl(value: String): String {
        if (value.startsWith("data:") || value.startsWith("https://")) return value
        val file = java.io.File(value.substringAfter('|'))
        require(file.isFile) { "Файл вкладення відсутній" }
        val key = "${file.absolutePath}:${file.length()}:${file.lastModified()}:${dev.flak.ai.domain.privacy.MetadataPolicy.forModel(dev.flak.ai.domain.privacy.MediaKind.PHOTO)}"
        synchronized(urls) { urls[key]?.let { return it } }
        val p = cached(file)
        val url = "data:${p.mime};base64," + android.util.Base64.encodeToString(p.bytes, android.util.Base64.NO_WRAP)
        if (url.length <= URL_CACHE_CHARS / 2)
            synchronized(urls) {
                if (urls.put(key, url) == null) urlChars += url.length
                val it = urls.entries.iterator()
                while (urlChars > URL_CACHE_CHARS && it.hasNext()) {
                    val e = it.next()
                    if (e.key == key) continue
                    urlChars -= e.value.length
                    it.remove()
                }
            }
        return url
    }
}

/** OkHttp call events → [NetStage]s (first occurrence of each stage per call). */
class NetworkStages(private val emit: (NetStage) -> Unit, private val requestStarting: () -> Unit = {}) : okhttp3.EventListener() {
    private val seen = java.util.EnumSet.noneOf(NetStage::class.java)

    private fun once(stage: NetStage) {
        synchronized(seen) { if (!seen.add(stage)) return }
        emit(stage)
    }

    override fun callStart(call: Call) = once(NetStage.STARTED)

    override fun dnsStart(call: Call, domainName: String) = once(NetStage.DNS_STARTED)

    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<java.net.InetAddress>) = once(NetStage.DNS_FINISHED)

    override fun connectionAcquired(call: Call, connection: okhttp3.Connection) = once(NetStage.CONNECTED)

    override fun requestHeadersStart(call: Call) { requestStarting() }

    override fun requestBodyEnd(call: Call, byteCount: Long) = once(NetStage.SENT)

    override fun responseHeadersEnd(call: Call, response: Response) = once(NetStage.HEADERS)
}

/** What a speech endpoint returned: the bytes and their declared type (`audio/mpeg`, `audio/pcm`…). */
class SpeechAudio(val bytes: ByteArray, val contentType: String?)
