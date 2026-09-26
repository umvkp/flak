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
    private val localhost = HeldCertificate.Builder().addSubjectAlternativeName("localhost").addSubjectAlternativeName(NAMED_HOST).addSubjectAlternativeName(IMAGES_HOST).addSubjectAlternativeName(OPENROUTER_HOST).build()
    val serverCerts: HandshakeCertificates = HandshakeCertificates.Builder().heldCertificate(localhost).build()
    val clientCerts: HandshakeCertificates = HandshakeCertificates.Builder().addTrustedCertificate(localhost.certificate).build()

    @Volatile var handler: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(404) }
    val requests = java.util.concurrent.CopyOnWriteArrayList<RecordedRequest>()

    val server: MockWebServer by lazy {
        MockWebServer().apply {
            useHttps(serverCerts.sslSocketFactory(), false)
            dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        requests += request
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
                        return if (hostname == NAMED_HOST || hostname == IMAGES_HOST || hostname == OPENROUTER_HOST) listOf(java.net.InetAddress.getByName("localhost")) else okhttp3.Dns.SYSTEM.lookup(hostname)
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
    @Provides @Singleton fun http(): OkHttpClient = TestServer.client()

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
        return p
    }

    fun json(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { put(it.first, it.second ?: JSONObject.NULL) } }

    fun chunk(text: String) = json("choices" to JSONArray().put(json("index" to 0, "delta" to json("content" to text)))).toString()

    fun finish(reason: String = "stop") = json("choices" to JSONArray().put(json("index" to 0, "delta" to JSONObject(), "finish_reason" to reason))).toString()

    fun usage(prompt: Int, completion: Int, cost: Double? = null) =
        json("choices" to JSONArray(), "usage" to json("prompt_tokens" to prompt, "completion_tokens" to completion, "total_tokens" to prompt + completion).apply { cost?.let { put("cost", it) } }).toString()
}
