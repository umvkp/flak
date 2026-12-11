package dev.flak.ai.testing

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import dev.flak.ai.StorageModule
import dev.flak.ai.data.*
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject

/** In-memory secrets for JVM tests (Robolectric has no AndroidKeyStore provider). */
class FakeCredentials(context: Context) : Credentials(context) {
    val values = mutableMapOf<String, String>()

    override fun put(id: String, secret: String) {
        values[id] = secret
    }

    override fun remove(id: String) {
        values.remove(id)
    }

    override fun get(id: String): String = values[id].orEmpty()
}

/** A local HTTPS provider endpoint; the app requires HTTPS so tests use a real TLS handshake. */
object TestServer {
    private val localhost = HeldCertificate.Builder().addSubjectAlternativeName("localhost").addSubjectAlternativeName(NAMED_HOST).addSubjectAlternativeName(VENICE_HOST).addSubjectAlternativeName(IMAGES_HOST).addSubjectAlternativeName(OPENROUTER_HOST).addSubjectAlternativeName(CLOUDFLARE_HOST).build()
    val serverCerts: HandshakeCertificates = HandshakeCertificates.Builder().heldCertificate(localhost).build()
    val clientCerts: HandshakeCertificates = HandshakeCertificates.Builder().addTrustedCertificate(localhost.certificate).build()

    @Volatile var handler: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(404) }
    /** Older integration fixtures model the Character's visible reply; opt in to a separate,
     * deterministic reply for the structured pre-action decision and runtime-truth check. */
    @Volatile var semanticFixture = false
    /** The model's verdict on WEB_LOOKUP_DECISION for the latest user turn (test-side stand-in). */
    @Volatile var webLookup: (String) -> Boolean = { dev.flak.ai.domain.WebAccess.asksForWeb(it) }
    @Volatile var unsupportedRuntimeProse: (String) -> Boolean = { false }
    /**
     * IMG-105: the scripted translator of the user's words for an image generator (CHARACTER_REQUEST_IN_ENGLISH). A scripted
     * dependency, not a model: [Fixtures.english] writes the words in Latin letters by a table of its own. Null: the test's handler answers.
     */
    @Volatile var translateRequest: ((String) -> String?)? = { Fixtures.english(it) }
    @Volatile var unsupportedRuntimeSpans: (String) -> List<String> = { emptyList() }
    val requests = java.util.concurrent.CopyOnWriteArrayList<RecordedRequest>()

    val server: MockWebServer by lazy {
        MockWebServer().apply {
            useHttps(serverCerts.sslSocketFactory(), false)
            dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        requests += request
                        translateRequest?.let { translate ->
                            val body = request.body.clone().readUtf8()
                            if (body.contains("CHARACTER_REQUEST_IN_ENGLISH")) translate(Fixtures.requestToTranslate(body))?.let { english ->
                                return MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject()
                                    .put("role", "assistant").put("content", english)))).toString())
                            }
                        }
                        if (semanticFixture) {
                            val body = request.body.clone().readUtf8()
                            if (body.contains("CHARACTER_TURN_DECISION")) return MockResponse().setBody(
                                JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject()
                                    .put("role", "assistant").put("content", Fixtures.characterDecision(body).toString())))).toString()
                            )
                            if (body.contains("WEB_LOOKUP_DECISION")) return MockResponse().setBody(
                                JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject()
                                    .put("role", "assistant").put("content", JSONObject().put("web_lookup", webLookup(Fixtures.latestUserTurn(body))).toString())))).toString()
                            )
                            if (body.contains("RUNTIME_TRUTH_CHECK")) return MockResponse().setBody(
                                JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject()
                                    .put("role", "assistant").put("content", JSONObject().put("unsupported_runtime_claim", unsupportedRuntimeProse(body))
                                        .put("unsupported_spans", JSONArray(unsupportedRuntimeSpans(body).map { JSONObject().put("text", it).put("rule", "unsupported runtime claim") })).toString())))).toString()
                            )
                        }
                        return handler(request)
                    }
                }
            start()
        }
    }

    fun baseUrl(): String = server.url("/v1").toString().replace("http://", "https://").trimEnd('/')

    /** A provider-like host name ("openrouter.test") served by the same local server. */
    const val NAMED_HOST = "openrouter.test"
    const val IMAGES_HOST = "images.test"
    /** Contains "openrouter.ai", so the provider client takes its OpenRouter paths (images API with input_references). */
    const val OPENROUTER_HOST = "openrouter.ai.test"
    /** Cloudflare's API host, resolved to this local server only by the test client. */
    const val CLOUDFLARE_HOST = "api.cloudflare.com"
    /** Venice's API host, resolved to this local server only by the test client. */
    const val VENICE_HOST = "api.venice.ai"

    fun namedBaseUrl(host: String = NAMED_HOST): String = "https://$host:${server.port}/v1"

    /** Hosts whose lookup fails (DNS failure for one provider while others still work). */
    val downHosts: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Simulated network loss: every lookup fails exactly like Android's resolver does
     * ("Unable to resolve host … No address associated with hostname").
     */
    @Volatile var networkDown = false

    /** The next N lookups fail (a short network blip), then the network is back. */
    val lookupFailures = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Simulates a response whose OWN close() throws — standing in for a STOP racing the read
     * (call.cancel() tearing down the same connection from another thread while `onResponse` is
     * still using it): closing an already-forcibly-closed socket can itself throw. This exception
     * surfaces from `response.use{}`'s own auto-close, on OkHttp's dispatcher thread, entirely
     * outside coroutine structured concurrency — see [dev.flak.ai.network.ProviderClient.chat].
     */
    @Volatile var closeThrows = false

    private class ThrowingBody(private val delegate: okhttp3.ResponseBody) : okhttp3.ResponseBody() {
        override fun contentType() = delegate.contentType()
        override fun contentLength() = delegate.contentLength()
        override fun source() = delegate.source()
        override fun close() {
            delegate.close()
            throw java.io.IOException("Simulated close-time failure (socket already torn down)")
        }
    }

    fun client(): OkHttpClient =
        OkHttpClient.Builder()
            // Local server only: never through a system/JVM proxy (the resolver below decides).
            .proxy(java.net.Proxy.NO_PROXY)
            .dns(
                object : okhttp3.Dns {
                    override fun lookup(hostname: String): List<java.net.InetAddress> {
                        if (networkDown || hostname in downHosts || lookupFailures.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) throw java.net.UnknownHostException("Unable to resolve host \"$hostname\": No address associated with hostname")
                        return if (hostname == NAMED_HOST || hostname == IMAGES_HOST || hostname == OPENROUTER_HOST || hostname == CLOUDFLARE_HOST || hostname == VENICE_HOST) listOf(java.net.InetAddress.getByName("localhost")) else okhttp3.Dns.SYSTEM.lookup(hostname)
                    }
                }
            )
            .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (closeThrows) response.body?.let { response.newBuilder().body(ThrowingBody(it)).build() } ?: response else response
            }
            .build()

    fun reset() {
        semanticFixture = false
        unsupportedRuntimeProse = { false }
        translateRequest = { Fixtures.english(it) }
        dev.flak.ai.domain.visual.GeneratorEnglish.forget()
        // Her look in English is kept for the process (IMG-117): a test's translation must never be another test's look.
        dev.flak.ai.domain.visual.EnglishLook.forget()
        webLookup = { dev.flak.ai.domain.WebAccess.asksForWeb(it) }
        unsupportedRuntimeSpans = { emptyList() }
        networkDown = false
        lookupFailures.set(0)
        downHosts.clear()
        requests.clear()
        closeThrows = false
        handler = { MockResponse().setResponseCode(404) }
    }

    fun sse(vararg events: String): MockResponse =
        MockResponse()
            .setHeader("Content-Type", "text/event-stream")
            .setBody(events.joinToString("") { "data: $it\n\n" })
}

@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [StorageModule::class])
object TestStorageModule {
    /** The manual behaviour eval (LiveEvalNetwork.active) talks to Venice for real; every other test to the local server. */
    @Provides @Singleton fun http(): OkHttpClient = if (LiveEvalNetwork.active || LiveEvalNetwork.photoActive) LiveEvalNetwork.client() else TestServer.client()

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): LumaDatabase =
        Room.inMemoryDatabaseBuilder(context, LumaDatabase::class.java).allowMainThreadQueries().build()

    @Provides fun dao(db: LumaDatabase): LumaDao = db.dao()

    @Provides fun characters(db: LumaDatabase): CharacterDao = db.characters()

    @Provides fun memory(db: LumaDatabase): MemoryDao = db.memory()

    @Provides fun runs(db: LumaDatabase): RunDao = db.runs()

    @Provides fun research(db: LumaDatabase): dev.flak.ai.domain.research.ResearchDao = db.research()

    @Provides fun visual(db: LumaDatabase): dev.flak.ai.data.VisualDao = db.visual()

    @Provides fun jobs(db: LumaDatabase): dev.flak.ai.data.GenerationJobDao = db.jobs()

    @Provides fun agentReferences(db: LumaDatabase): dev.flak.ai.data.AgentReferenceDao = db.agentReferences()
}

object Fixtures {
    /** Mock semantic model response for older production-path tests. The app's Character route
     * consumes only this structured decision; the mock decides common legacy fixture turns. */
    /** The text after "Latest user turn: " in a semantic service prompt. */
    /** The words a CHARACTER_REQUEST_IN_ENGLISH call asks to translate: what its prompt gives after its rules. */
    fun requestToTranslate(requestBody: String): String {
        val turns = JSONObject(requestBody).optJSONArray("messages") ?: JSONArray()
        val prompt = (0 until turns.length()).map { turns.getJSONObject(it).opt("content") }.joinToString("\n") { content ->
            when (content) { is String -> content; is JSONArray -> (0 until content.length()).mapNotNull { content.optJSONObject(it)?.optString("text") }.joinToString("\n"); else -> "" } }
        return prompt.substringAfter("CHARACTER_REQUEST_IN_ENGLISH").substringAfter("\n\n").trim()
    }

    private val TEST_LATIN = mapOf('а' to "a", 'б' to "b", 'в' to "v", 'г' to "h", 'ґ' to "g", 'д' to "d", 'е' to "e", 'є' to "ye", 'ж' to "zh",
        'з' to "z", 'и' to "y", 'і' to "i", 'ї' to "yi", 'й' to "j", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p",
        'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "c", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch", 'ь' to "",
        'ю' to "yu", 'я' to "ya", 'ё' to "yo", 'ы' to "y", 'э' to "e", 'ъ' to "", '\'' to "", '’' to "", 'ʼ' to "")

    /** The scripted English of [words]: «EN » and the words in Latin letters, so a test can find exactly these words in a prompt. */
    fun english(words: String): String = "EN " + words.trim().map { ch -> TEST_LATIN[ch.lowercaseChar()]?.let { if (ch.isUpperCase()) it.uppercase() else it } ?: ch.toString() }.joinToString("")

    fun latestUserTurn(requestBody: String): String {
        val turns = JSONObject(requestBody).optJSONArray("messages") ?: JSONArray()
        val content = turns.optJSONObject(turns.length() - 1)?.opt("content")
        val prompt = when (content) {
            is String -> content
            is JSONArray -> (0 until content.length()).mapNotNull { content.optJSONObject(it)?.optString("text") }.joinToString("\n")
            else -> ""
        }
        return prompt.substringAfterLast("Latest user turn: ").trim()
    }

    fun characterDecision(requestBody: String): JSONObject {
        val request = JSONObject(requestBody)
        val turns = request.optJSONArray("messages") ?: JSONArray()
        val last = turns.optJSONObject(turns.length() - 1)
        val content = last?.opt("content")
        val prompt = when (content) {
            is String -> content
            is JSONArray -> (0 until content.length()).mapNotNull { content.optJSONObject(it)?.optString("text") }.joinToString("\n")
            else -> ""
        }
        val userText = prompt.substringAfterLast("Latest user turn: ").trim()
        val active = prompt.contains("Successful active Character photo: true")
        val attachments = Regex("Attached images in latest turn: (\\d+)").find(prompt)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val route = dev.flak.ai.domain.visual.MultimodalIntentRouter.route(userText, dev.flak.ai.domain.visual.RouterContext(ConversationType.CHARACTER, hasActiveImage = active, activeImageIsCharacter = active, lastTurnWasImage = active, visualTopic = active, attachedImages = attachments))
        val action = when (route.intent) {
            dev.flak.ai.domain.visual.ImageIntent.CHARACTER_PHOTO -> "GENERATE_NEW"
            dev.flak.ai.domain.visual.ImageIntent.CHARACTER_IMAGE_EDIT -> "EDIT_EXISTING"
            dev.flak.ai.domain.visual.ImageIntent.GENERATE_IMAGE, dev.flak.ai.domain.visual.ImageIntent.CONTINUE_IMAGE -> "GENERATE_GENERIC"
            dev.flak.ai.domain.visual.ImageIntent.EDIT_IMAGE -> "EDIT_GENERIC"
            dev.flak.ai.domain.visual.ImageIntent.IMAGE_LOOKUP -> "IMAGE_LOOKUP"
            else -> "TEXT_RESPONSE"
        }
        // The undelivered photo the decision is told about (MediaLedger); «спробуй ще раз» takes it up again.
        val pending = prompt.contains("Open media item: the latest photo attempt")
        val acceptedPending = pending && userText.contains("спробуй ще раз", ignoreCase = true) && !dev.flak.ai.domain.visual.MultimodalIntentRouter.cancelsImageAction(userText, true)
        val offerResponse: String? = null
        val lastProse = prompt.substringBefore("Return JSON only").lineSequence().lastOrNull { it.startsWith("Character prose: ") && it.removePrefix("Character prose: ").isNotBlank() }?.removePrefix("Character prose: ").orEmpty()
        // The decision says who the image would show (depicts): the stand-in reads it off the route it took.
        val depicts = when {
            offerResponse != null || acceptedPending || route.intent.isCharacter -> "CHARACTER"
            route.intent.isImage -> "OTHER"
            else -> "NONE"
        }
        val chosen = offerResponse ?: if (acceptedPending) "RETRY_FAILED" else action
        return JSONObject()
            .put("action", chosen)
            .put("depicts", depicts)
            // A live model quotes the words that ask for the media (MediaAuthorization); this stand-in quotes the whole turn.
            .put("user_quote", if (chosen == "TEXT_RESPONSE") "" else userText)
            .put("scene_continuation", dev.flak.ai.domain.visual.SceneMode.continues(userText, route.intent))
            .put("current_state_quote", if (lastProse.isNotBlank() && prompt.contains("Що ти зараз робиш?")) lastProse else "")
    }

    /**
     * A scripted action decision in the current schema: an image action also says who it shows (`depicts`). Scripts
     * written before the field existed answered with the action alone; a model reading the schema names the subject.
     */
    /**
     * A scripted decision as a live model writes it: it names who the image shows and quotes the user's words that ask for
     * it. Scripts written before those fields existed get them here; a script that sets them is kept as written.
     */
    fun withSubject(decision: JSONObject, requestBody: String? = null): JSONObject = decision.apply {
        if (!has("depicts")) when (optString("action")) {
            "GENERATE_NEW", "EDIT_EXISTING" -> put("depicts", "CHARACTER")
            "GENERATE_GENERIC", "EDIT_GENERIC" -> put("depicts", "OTHER")
        }
        if (!has("user_quote") && requestBody != null && optString("action") !in setOf("", "TEXT_RESPONSE", "CLARIFY"))
            put("user_quote", latestUserTurn(requestBody))
    }

    fun resource(name: String): String =
        Fixtures::class.java.classLoader!!.getResourceAsStream("fixtures/$name")!!.bufferedReader().readText()

    /** Real catalog entries (captured from OpenRouter) so capability parsing is exercised. */
    fun openRouterModels(): List<JSONObject> =
        JSONObject(resource("openrouter_models.json")).getJSONArray("data").let { a -> (0 until a.length()).map { a.getJSONObject(it).put("_api", "chat") } }

    fun openRouterImageModels(): List<JSONObject> =
        JSONObject(resource("openrouter_image_models.json")).getJSONArray("data").let { a -> (0 until a.length()).map { a.getJSONObject(it).put("_api", "images") } }

    suspend fun seedProvider(dao: LumaDao, prefs: Preferences, baseUrl: String = TestServer.baseUrl()): ProviderEntity {
        val p = ProviderEntity(id = "or", name = "OpenRouter", baseUrl = baseUrl, imagePath = "images")
        dao.save(p)
        val models =
            openRouterModels().map { ModelEntity(p.id, it.getString("id"), it.getString("name"), it.toString(), false) } +
                openRouterImageModels().map { ModelEntity(p.id, it.getString("id"), it.getString("name"), it.toString(), true) }
        dao.saveModels(models)
        prefs.set("textModel", "or|anthropic/claude-opus-5.5")
        prefs.set("imageModel", "or|openai/gpt-image-2.5-flare")
        prefs.set(ImageRoutingMode.KEY, ImageRoutingMode.SEPARATE_GENERATOR.name)
        return p
    }

    fun json(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { put(it.first, it.second ?: JSONObject.NULL) } }

    fun chunk(text: String) = json("choices" to JSONArray().put(json("index" to 0, "delta" to json("content" to text)))).toString()

    fun finish(reason: String = "stop") = json("choices" to JSONArray().put(json("index" to 0, "delta" to JSONObject(), "finish_reason" to reason))).toString()

    fun usage(prompt: Int, completion: Int, cost: Double? = null) =
        json("choices" to JSONArray(), "usage" to json("prompt_tokens" to prompt, "completion_tokens" to completion, "total_tokens" to prompt + completion).apply { cost?.let { put("cost", it) } }).toString()
}
