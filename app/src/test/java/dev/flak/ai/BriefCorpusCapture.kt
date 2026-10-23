package dev.flak.ai

import android.net.Uri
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
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Not a regression test: a measurement tool, run only with BRIEF_CORPUS set (the user, 2026-10-24: «порівняй none і low на 40
 * запитах», docs/AUDIT_2026-10-23.md § 8). For each request of the corpus (app/build/brief-ab/corpus.json, picked from the
 * device backups) it restores that backup, copies the chat up to the request, sends the request through the real engine against
 * a local mock and saves the exact CHARACTER_SCENE_BRIEF request the frozen pipeline builds. Nothing reaches a provider; the
 * pipeline is not changed.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class BriefCorpusCapture {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var restore: BackupRestore
    @Inject lateinit var database: LumaDatabase

    private val seedream = JSONObject(
        """{"id":"bytedance-seed/seedream-4.5","name":"ByteDance Seed: Seedream 4.5","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
           "supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","9:16"]},"n":{"type":"range","min":1,"max":1},"input_references":{"type":"range","min":0,"max":3}},
           "supports_streaming":false,"_api":"images"}""")

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Test
    fun captureTheBriefRequestsOfTheCorpus() {
        val corpusPath = System.getenv("BRIEF_CORPUS")
        assumeTrue("measurement only", !corpusPath.isNullOrBlank())
        hilt.inject()
        val out = File(File(corpusPath).parentFile, "requests").apply { mkdirs() }
        val corpus = JSONArray(File(corpusPath).readText())
        val briefs = mutableListOf<String>()
        TestServer.reset()
        TestServer.semanticFixture = false
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path!!.contains("/images") -> MockResponse().setResponseCode(500)
                body.contains("CHARACTER_SCENE_BRIEF") -> { synchronized(briefs) { briefs += body }; plain("""{"photo_type":"PORTRAIT","location":"room","composition":"three-quarter view","face_in_frame":true,"others_in_frame":"","taken_by":"USER"}""") }
                body.contains("CHARACTER_TURN_DECISION") -> plain(JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER")
                    .put("user_quote", Fixtures.latestUserTurn(body)).toString())
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("…"), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        dev.flak.ai.domain.visual.PhotoPromptPreview.enabled = true
        val provider = runBlocking {
            Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST)).also {
                credentials.put(it.id, "sk-mock")
                dao.saveModels(listOf(ModelEntity(it.id, seedream.getString("id"), seedream.getString("name"), seedream.toString(), true)))
            }
        }
        val restored = mutableSetOf<String>()
        val report = JSONArray()
        for (i in 0 until corpus.length()) {
            val sample = corpus.getJSONObject(i)
            val zip = sample.getString("zip")
            val created = sample.getLong("created")
            val result = JSONObject().put("n", i).put("outcome", sample.getString("outcome")).put("text", sample.getString("text"))
            runCatching<Unit> {
                runBlocking<Unit> {
                    if (restored.add(zip)) restore.restore(Uri.fromFile(File(zip)))
                    // The restored copy of the request: same time and text (ids are new on restore).
                    val cursor = database.openHelper.readableDatabase.query("SELECT conversationId FROM Message WHERE role='user' AND created=? AND text=?",
                        arrayOf<Any>(created, sample.getString("text")))
                    val conversationId = cursor.use { if (it.moveToLast()) it.getString(0) else error("request not restored") }
                    val source = dao.conversation(conversationId)!!
                    // The chat's own model, as the brief uses it (the restored catalog row), served by the mock.
                    val deepseek = database.openHelper.readableDatabase.query("SELECT raw FROM ModelEntity WHERE id='deepseek/deepseek-v4.1-flash' LIMIT 1").use { if (it.moveToFirst()) it.getString(0) else error("no DeepSeek in the backup") }
                    dao.saveModels(listOf(ModelEntity(provider.id, "deepseek/deepseek-v4.1-flash", "DeepSeek V4.1 Flash", deepseek, false)))
                    val model = dao.catalog(provider.id).first { it.id == "deepseek/deepseek-v4.1-flash" }
                    val copy = source.copy(id = UUID.randomUUID().toString(), title = "brief-ab-$i",
                        chatConfig = ChatConfig.of(source).copy(imageModel = "or|bytedance-seed/seedream-4.5").toJson())
                    dao.save(copy)
                    dao.history(conversationId).filter { it.created < created }.forEach { dao.save(it.copy(id = UUID.randomUUID().toString(), conversationId = copy.id)) }
                    visualDao.state(conversationId)?.let { visualDao.save(it.copy(conversationId = copy.id)) }
                    val before = synchronized(briefs) { briefs.size }
                    dao.save(Message(conversationId = copy.id, role = "user", text = sample.getString("text"), created = created))
                    withTimeout(90_000) {
                        engine.generate(dao.conversation(copy.id)!!, provider, model, ChatSettings())!!.join()
                        engine.background.first { it == 0 }
                    }
                    val brief = synchronized(briefs) { briefs.drop(before).firstOrNull() }
                    if (brief != null) File(out, "%02d.json".format(i)).writeText(brief)
                    result.put("captured", brief != null)
                }
            }.onFailure { result.put("captured", false).put("error", it.toString()); Unit }
            report.put(result)
        }
        File(out, "capture.json").writeText(report.toString(1))
        dev.flak.ai.domain.visual.PhotoPromptPreview.enabled = false
    }
}
