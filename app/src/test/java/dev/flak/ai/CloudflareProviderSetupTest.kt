package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.network.ConnectionStatus
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A Workers AI provider saved with the full chat URL (as the Cloudflare docs show it) keeps its
 * stored configuration and key through «Зберегти й перевірити»; a catalog the key cannot read
 * leaves the hand-added models in place, and generation is proved with one of them.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CloudflareProviderSetupTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var models: ModelRepository

    private val account = "0123456789abcdef"
    private val accountPath = "/client/v4/accounts/$account"

    @Before fun setUp() { hilt.inject(); TestServer.reset() }
    @After fun tearDown() = TestServer.reset()

    private fun ok(body: JSONObject) = MockResponse().setBody(body.toString())
    private fun verify() = ok(JSONObject().put("success", true).put("result", JSONObject().put("status", "active")))

    @Test
    fun theSavedUrlKeyAndHandAddedModelsSurviveTheCheck() = runBlocking {
        val stored = "https://${TestServer.CLOUDFLARE_HOST}:${TestServer.server.port}$accountPath/ai/v1/chat/completions"
        val provider = ProviderEntity(id = "cf", name = "Workers AI CF", baseUrl = stored)
        dao.save(provider)
        credentials.put(provider.id, "cf-token")
        val manual = ModelEntity(provider.id, "@cf/qwen/qwen3-30b-a3b-fp8", "@cf/qwen/qwen3-30b-a3b-fp8",
            JSONObject().put("_userConfigured", true).put("id", "@cf/qwen/qwen3-30b-a3b-fp8").put("_api", "chat").toString())
        dao.saveModels(listOf(manual))
        TestServer.handler = { r ->
            when {
                r.path!!.endsWith("/tokens/verify") -> verify()
                r.path!!.contains("/ai/models/search") -> MockResponse().setResponseCode(403)
                    .setBody("""{"success":false,"errors":[{"code":10000,"message":"Authentication error"}]}""")
                r.path == "$accountPath/ai/v1/chat/completions" -> ok(JSONObject().put("choices", JSONArray().put(JSONObject()
                    .put("index", 0).put("message", JSONObject().put("role", "assistant").put("content", "p")))))
                else -> MockResponse().setResponseCode(404)
            }
        }

        val result = models.test(dao.providers().first().single { it.id == provider.id })

        assertEquals(result.detail, ConnectionStatus.Connected, result.status)
        assertEquals("the stored URL is not rewritten", stored, dao.providers().first().single { it.id == "cf" }.baseUrl)
        assertEquals("the key is kept", "cf-token", credentials.get(provider.id))
        assertEquals("the hand-added model stays", listOf(manual.id), dao.catalog(provider.id).map { it.id })
        val probe = TestServer.requests.single { it.path!!.endsWith("/chat/completions") }
        assertEquals("generation is proved with the user's own model", manual.id, JSONObject(probe.body.readUtf8()).getString("model"))
    }
}
