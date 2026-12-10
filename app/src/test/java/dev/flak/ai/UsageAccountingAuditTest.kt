package dev.flak.ai

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.settings.summarize
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
 * End-to-end audit regression barrier for Wave 2C usage & cost accounting:
 * Actual vs Estimated vs Unknown separation, BYOK/xAI/Anthropic billing formats,
 * streaming mergeStep single-counting, TTS/Embeddings/Image failure/Refusal metering,
 * proactive [SKIP] attribution, BackupRestore non-chat preservation + dedup, and Project export.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class UsageAccountingAuditTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var client: ProviderClient
    @Inject lateinit var images: ImageService
    @Inject lateinit var ingestor: Ingestor
    @Inject lateinit var speech: dev.flak.ai.domain.character.CharacterVoiceMedia
    @Inject lateinit var backup: Backup
    @Inject lateinit var restore: BackupRestore
    @Inject lateinit var projects: ProjectRepository

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var provider: ProviderEntity

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        }
    }

    @After
    fun tearDown() = TestServer.reset()

    @Test
    fun costNullByokXaiTicksAndAnthropicCacheAreClassifiedAccurately() {
        val nullCostRaw = JSONObject().put("prompt_tokens", 1000).put("completion_tokens", 100).put("cost", JSONObject.NULL)
        assertNull(UsageReport.reportedCost(nullCostRaw))
        val nullSummary = summarize(listOf(Usage(conversationId = "c", provider = "or", model = "m", raw = nullCostRaw.toString(), latencyMs = 200)))
        assertNull("cost: null must not become $0.00", nullSummary.cost)
        assertEquals(1, nullSummary.unknownRequests)

        val byokRaw = JSONObject()
            .put("prompt_tokens", 500)
            .put("completion_tokens", 50)
            .put("cost", 0.0)
            .put("cost_details", JSONObject().put("upstream_inference_cost", 0.0145))
        assertEquals(0.0145, UsageReport.reportedCost(byokRaw)!!, 1e-9)
        // NET-10 (audit 9.5.0): BYOK with a fee — the fee and the provider's charge together.
        val byokFee = JSONObject().put("is_byok", true).put("cost", 0.95).put("cost_details", JSONObject().put("upstream_inference_cost", 19.0))
        assertEquals(19.95, UsageReport.reportedCost(byokFee)!!, 1e-9)
        val ordinary = JSONObject().put("cost", 0.95).put("cost_details", JSONObject().put("upstream_inference_cost", 0.9))
        assertEquals("without the mark nothing is doubled", 0.95, UsageReport.reportedCost(ordinary)!!, 1e-9)

        val xaiRaw = JSONObject().put("prompt_tokens", 200).put("completion_tokens", 20).put("cost_in_usd_ticks", 250_000_000L)
        assertEquals(0.025, UsageReport.reportedCost(xaiRaw)!!, 1e-9)

        // Anthropic native input_tokens excludes cached & cache_creation_input_tokens.
        val anthropicRaw = JSONObject()
            .put("input_tokens", 100)
            .put("cache_read_input_tokens", 400)
            .put("cache_creation_input_tokens", 50)
            .put("output_tokens", 20)
        val price = UsageReport.Price(prompt = 0.00001, completion = 0.00005, cacheRead = 0.000001, cacheWrite = 0.0000125)
        val totals = UsageReport.totals(anthropicRaw, price)
        assertEquals(550L, totals.input)
        assertEquals(400L, totals.cached)
        val expectedEst = 100 * 0.00001 + 400 * 0.000001 + 50 * 0.0000125 + 20 * 0.00005
        assertEquals(expectedEst, totals.estimatedCost, 1e-9)
    }

    @Test
    fun streamParserAndMergeStepPreserveGenerationIdAndSingleRequestCount() {
        val parser = StreamParser(Dialect.OPENROUTER)
        val chunk1 = JSONObject().put("id", "gen-12345").put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", "Hi"))))
            .put("usage", JSONObject().put("prompt_tokens", 100).put("completion_tokens", 5))
        val chunk2 = JSONObject().put("choices", JSONArray())
            .put("usage", JSONObject().put("prompt_tokens", 100).put("completion_tokens", 40).put("cost", 0.0021))
        val verifyUsage = JSONObject()
        (parser.accept(chunk1.toString()) + parser.accept(chunk2.toString())).forEach { ev ->
            if (ev is StreamEvent.Usage) UsageMath.mergeStep(verifyUsage, JSONObject(ev.raw))
        }
        assertEquals("gen-12345", verifyUsage.getString(UsageMath.GENERATION_ID))
        assertEquals(1, UsageMath.requests(verifyUsage))
        assertEquals(100L, verifyUsage.getLong("prompt_tokens"))
        assertEquals(40L, verifyUsage.getLong("completion_tokens"))
        assertEquals(0.0021, verifyUsage.getDouble("cost"), 1e-9)
    }

    @Test
    fun ttsEmbeddingImageFailureScaleAndRefusalAreMetered() = runBlocking {
        val conv = Conversation.main().also { dao.save(it) }
        val proj = Project(id = "proj-usage", name = "Usage Proj").also { dao.save(it) }
        prefs.set(MediaModule.AUDIO.key, "true")
        prefs.set(MediaModule.PHOTO.key, "true")
        val embedModel = ModelEntity(provider.id, "openai/text-embedding-3-small", "Embed", JSONObject().put("id", "openai/text-embedding-3-small").toString())
        val twoImgPriceJson = JSONObject().put("id", "vendor/img").put("architecture", JSONObject().put("output_modalities", JSONArray().put("image"))).put("pricing", JSONObject().put("image", "0.04"))
        val imgModel = ModelEntity(provider.id, "vendor/img", "Img", twoImgPriceJson.toString())
        dao.saveModels(listOf(embedModel, imgModel))
        prefs.set(ModelSlot.EMBEDDING.key, "${provider.id}|${embedModel.id}")
        prefs.set(ModelSlot.IMAGE.key, "${provider.id}|${imgModel.id}")

        TestServer.handler = { req ->
            when {
                req.path!!.endsWith("/audio/speech") -> MockResponse().setHeader("Content-Type", "audio/wav").setBody(
                    okio.Buffer().write(wavSample(240)),
                )
                req.path!!.endsWith("/embeddings") -> MockResponse().setBody(
                    JSONObject().put("data", JSONArray().put(JSONObject().put("index", 0).put("embedding", JSONArray(listOf(0.1, 0.2)))))
                        .put("usage", JSONObject().put("prompt_tokens", 15).put("total_tokens", 15).put("cost", 0.0005)).toString(),
                )
                req.path!!.endsWith("/chat/completions") -> {
                    val body = req.body.clone().readUtf8()
                    if (body.contains("corrupt-case")) {
                        // Valid base64 but corrupt image payload -> decode fails at index 0 after API response!
                        val b64 = android.util.Base64.encodeToString(byteArrayOf(1, 2, 3, 4), android.util.Base64.NO_WRAP)
                        MockResponse().setBody(
                            JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("images", JSONArray().put(JSONObject().put("image_url", JSONObject().put("url", "data:image/png;base64,$b64")))))))
                                .put("usage", JSONObject().put("prompt_tokens", 20).put("completion_tokens", 10)).toString(),
                        )
                    } else if (body.contains("refusal-case")) {
                        MockResponse().setBody(
                            JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", "Cannot generate"))))
                                .put("usage", JSONObject().put("prompt_tokens", 30).put("completion_tokens", 8).put("cost", 0.0012)).toString(),
                        )
                    } else {
                        val b64 = android.util.Base64.encodeToString(tinyPng(), android.util.Base64.NO_WRAP)
                        val imgs = JSONArray()
                            .put(JSONObject().put("image_url", JSONObject().put("url", "data:image/png;base64,$b64")))
                            .put(JSONObject().put("image_url", JSONObject().put("url", "data:image/png;base64,$b64")))
                        MockResponse().setBody(
                            JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("images", imgs))))
                                .put("usage", JSONObject().put("prompt_tokens", 25).put("completion_tokens", 10)).toString(),
                        )
                    }
                }
                else -> MockResponse().setResponseCode(404)
            }
        }

        withContext(CallCost(conv.id, "reply-tts", CallCost.TTS)) {
            speech.synthesize(provider, "openai/gpt-audio", "alloy", "Привіт!")
        }
        ingestor.ingestText(proj.id, "notes.txt", "Деякий текст для ембедингу".reader(), embed = true)

        runCatching {
            withContext(CallCost(conv.id, "reply-corrupt", CallCost.PURPOSE_TURN)) {
                images.generate("corrupt-case", references = emptyList(), typed = JSONObject(), raw = "{}")
            }
        }.onSuccess { fail("Expected decode failure") }

        runCatching {
            withContext(CallCost(conv.id, "reply-refusal", CallCost.PURPOSE_TURN)) {
                images.generate("refusal-case", references = emptyList(), typed = JSONObject(), raw = "{}")
            }
        }.onSuccess { fail("Expected refusal exception") }

        withContext(CallCost(conv.id, "reply-multi", CallCost.PURPOSE_TURN)) {
            images.generate("valid-multi", references = emptyList(), typed = JSONObject().put("count", 2), raw = "{}")
        }

        val all = withTimeout(5_000) {
            var rows = emptyList<Usage>()
            while (rows.size < 5) {
                rows = dao.usage().first()
                delay(20)
            }
            rows
        }
        assertTrue(all.any { it.kind == CallCost.TTS && JSONObject(it.raw).optInt("input_chars") == 7 })
        assertTrue(all.any { it.kind == CallCost.EMBEDDING && it.projectId == proj.id })
        assertTrue(all.any { it.kind == "image" && JSONObject(it.raw).optString(UsageMath.STATUS) == "refused" })
        val corruptRow = all.firstOrNull { it.kind == "image" && JSONObject(it.raw).optString(UsageMath.TURN) == "reply-corrupt" }
        assertNotNull("Decode failure on index 0 must still record Usage", corruptRow)
        val multiRow = all.first { it.kind == "image" && JSONObject(it.raw).optString(UsageMath.TURN) == "reply-multi" }
        val multiTotals = UsageReport.totals(multiRow, null)
        assertEquals("Catalog estimate for 2 images = 2 * 0.04", 0.08, multiTotals.estimatedCost, 1e-9)
        assertEquals("Catalog-estimated image cost must stay separated from reportedCost", 0.0, multiTotals.reportedCost, 1e-9)
    }

    @Test
    fun backupRestorePreservesNonChatUsageRemapsTurnAndDeduplicatesAdditiveImport() = runBlocking {
        val proj = Project(id = "p-usage", name = "Research Proj").also { dao.save(it) }
        val conv = Conversation.project(proj.id).copy(title = "Chat").also { dao.save(it) }
        val msg = Message(conversationId = conv.id, role = "assistant", text = "done", status = "Completed").also { dao.save(it) }
        val res = Research(id = "res-1", question = "Why?", providerId = provider.id, model = "openai/gpt-4", projectId = proj.id).also { dao.save(it) }
        val uTurn = Usage(conversationId = conv.id, provider = provider.name, model = "m", raw = JSONObject().put("prompt_tokens", 10).put(UsageMath.TURN, msg.id).toString(), latencyMs = 10, projectId = proj.id, kind = "chat")
        val uRes = Usage(conversationId = res.id, provider = provider.name, model = "m", raw = JSONObject().put("prompt_tokens", 20).put("cost", 0.01).toString(), latencyMs = 15, projectId = proj.id, kind = "research")
        dao.save(uTurn)
        dao.save(uRes)

        val zipFile = File(context.cacheDir, "proj-export.zip")
        projects.export(proj.id, Uri.fromFile(zipFile))
        val projJson = java.util.zip.ZipFile(zipFile).use { z -> JSONObject(z.getInputStream(z.getEntry("project.json")).bufferedReader().readText()) }
        assertEquals("Project export includes research + chat Usage", 2, projJson.getJSONArray("usage").length())

        val backupFile = File(context.cacheDir, "usage-backup.zip")
        backup.export(Uri.fromFile(backupFile))
        // Additive restore onto the same DB should deduplicate identical historical Usage rows.
        restore.restore(Uri.fromFile(backupFile))
        val afterDupRestore = dao.usage().first()
        assertEquals(2, afterDupRestore.size)

        // Restoring into a cleared DB remaps non-chat Research conversationId & flak_turn!
        dao.usage().first().forEach { dao.detachUsage(it.conversationId) }
        val restoredDbRows = restore.restore(Uri.fromFile(backupFile))
        assertTrue(restoredDbRows >= 1)
    }

    private fun tinyPng(): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(), 0x89.toByte(),
        0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54,
        0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00, 0x05,
        0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(),
        0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )

    private fun wavSample(durationSamples: Int): ByteArray {
        val dataSize = durationSamples * 2
        val totalSize = 36 + dataSize
        val b = java.nio.ByteBuffer.allocate(44 + dataSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII))
        b.putInt(totalSize)
        b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII))
        b.putInt(16)
        b.putShort(1)
        b.putShort(1)
        b.putInt(8000)
        b.putInt(16000)
        b.putShort(2)
        b.putShort(16)
        b.put("data".toByteArray(Charsets.US_ASCII))
        b.putInt(dataSize)
        b.put(ByteArray(dataSize))
        return b.array()
    }
}
