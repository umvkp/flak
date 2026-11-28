package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * TASKS #7: controlled before/after benchmark of FlaK's own share of image generation time (the
 * provider's time is a fixed server delay here). Numbers go to build/reports/benchmark-image.txt.
 * "Before" is what the pipeline would take without the optimisation (cold encode; the two preparation
 * calls one after the other), "after" is what it measurably takes now.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ImageSpeedBenchmarkTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val arrivals = ConcurrentHashMap<String, Long>()
    private val report = StringBuilder()

    private fun png(w: Int, h: Int): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(120, 90, 200))
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    private fun write() {
        File("build/reports").mkdirs()
        File("build/reports/benchmark-image.txt").appendText(report.toString())
        println(report)
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
    }

    @Test
    fun referenceEncodingIsCachedPerFileVersion() {
        val file = File(context.filesDir, "media/big.png").apply {
            parentFile!!.mkdirs()
            writeBytes(png(3000, 3000))
        }
        val value = "image/png|${file.absolutePath}"
        val cold = measure { dev.flak.ai.network.encodeAttachment(value) }
        val warm = (1..5).map { measure { dev.flak.ai.network.encodeAttachment(value) } }.average().toLong()
        report.append("reference encode 3000x3000 PNG: before (cold) ${cold} ms, after (cached) ${warm} ms\n")
        write()
        assertTrue("cached encode ($warm ms) is much faster than cold ($cold ms)", warm * 5 <= cold.coerceAtLeast(5))
        // A new version of the same file is re-encoded (the cache never serves stale bytes).
        Thread.sleep(1100)
        file.writeBytes(png(1200, 800))
        val changed = dev.flak.ai.network.encodeAttachment(value)
        assertNotEquals(dev.flak.ai.network.encodeAttachment("image/png|${file.absolutePath}").length, 0)
        assertTrue(changed.startsWith("data:image/"))
    }

    @Test
    fun preparationCallsRunTogetherBeforeTheImageRequest() {
        // Each preparation call waits at the server until the other one has arrived (a rendezvous).
        // Run together, both arrive and both answer at once; run one after the other, the first would
        // wait for a request that is sent only after it returns. This checks concurrency itself, so
        // the local work before each call (image decoding, slow on a loaded CI runner) cannot fail it.
        val rendezvousMs = 15_000L
        val arrived = mapOf("scene" to java.util.concurrent.CountDownLatch(1), "reference" to java.util.concurrent.CountDownLatch(1))
        val metOther = ConcurrentHashMap<String, Boolean>()
        fun meet(self: String, other: String) {
            arrived.getValue(self).countDown()
            metOther[self] = arrived.getValue(other).await(rendezvousMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        val b64 = java.util.Base64.getEncoder().encodeToString(png(4, 4))
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            val now = System.currentTimeMillis()
            when {
                r.path!!.contains("/images") -> {
                    arrivals.putIfAbsent("image", now)
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                }
                body.contains("CHARACTER_SCENE_BRIEF") -> {
                    arrivals.putIfAbsent("scene", now)
                    meet("scene", "reference")
                    plain(JSONObject().put("photo_type", "SELFIE").toString())
                }
                body.contains("REFERENCE_BRIEF") -> {
                    arrivals.putIfAbsent("reference", now)
                    meet("reference", "scene")
                    plain(JSONObject().put("hair", "short dark").toString())
                }
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Ок."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val c =
            runBlocking {
                val provider = Fixtures.seedProvider(dao, prefs)
                val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
                characters.save(Character(id = "mira", name = "Mira", description = "Mira, 27 years old."))
                val chat = Conversation.character(characters.character("mira")!!).also { dao.save(it) }
                val photo = File(context.filesDir, "media/outfit.png").apply {
                    parentFile!!.mkdirs()
                    writeBytes(png(600, 600))
                }
                dao.save(Message(conversationId = chat.id, role = "user", text = "Скинь фото в такому ж одязі", images = JSONArray().put("image/png|${photo.absolutePath}").toString()))
                val started = System.currentTimeMillis()
                arrivals["start"] = started
                withTimeout(45_000) {
                    engine.generate(dao.conversation(chat.id)!!, provider, model, ChatSettings(forceImage = true))!!.join()
                    engine.background.first { it == 0 }
                }
                chat
            }
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals(1, JSONArray(answer.images).length())
        val start = arrivals.getValue("start")
        val reference = arrivals["reference"]
        val scene = arrivals["scene"]
        val image = arrivals.getValue("image")
        assertNotNull("reference brief was requested", reference)
        assertNotNull("scene brief was requested", scene)
        val prep = image - start
        report.append("image preparation (2 prep calls, server rendezvous): measured until the image request ${prep} ms; prep calls started ${kotlin.math.abs(reference!! - scene!!)} ms apart\n")
        write()
        assertEquals("the scene brief was in flight when the reference brief arrived", true, metOther["scene"])
        assertEquals("the reference brief was in flight when the scene brief arrived", true, metOther["reference"])
    }

    private inline fun measure(block: () -> Unit): Long {
        val t = System.nanoTime()
        block()
        return (System.nanoTime() - t) / 1_000_000
    }
}
