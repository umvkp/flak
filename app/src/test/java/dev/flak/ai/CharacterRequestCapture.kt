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
 * Not a regression test: an audit tool, run only with CHAR_REQUEST_CAPTURE set (the user's character audit of 2026-10-22: «аналізуй
 * увесь шлях від введення повідомлення користувачем до формування відповіді»). For each case (a device backup, the chat's title
 * and a line) it restores the backup, copies the chat with everything it holds, sends the line through the real engine against a
 * local mock and saves the exact request the character's model would get, and every helper request of the turn. Nothing reaches
 * a provider.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterRequestCapture {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var restore: BackupRestore
    @Inject lateinit var database: LumaDatabase

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Test
    fun captureTheCharacterRequests() {
        val casesPath = System.getenv("CHAR_REQUEST_CAPTURE")
        assumeTrue("audit only", !casesPath.isNullOrBlank())
        hilt.inject()
        val out = File(File(casesPath).parentFile, System.getenv("CHAR_REQUEST_OUT") ?: "character-requests").apply { mkdirs() }
        val cases = JSONArray(File(casesPath).readText())
        val bodies = mutableListOf<Pair<String, String>>()
        TestServer.reset()
        TestServer.semanticFixture = false
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            synchronized(bodies) { bodies += r.path!! to body }
            when {
                body.contains("CHARACTER_TURN_DECISION") -> plain(JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE").toString())
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                r.path!!.endsWith("/chat/completions") && body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("…"), Fixtures.finish(), "[DONE]")
                r.path!!.endsWith("/chat/completions") -> plain("{}")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST)).also { credentials.put(it.id, "sk-mock") } }
        val restored = mutableSetOf<String>()
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            runBlocking {
                val zip = case.getString("zip")
                if (restored.add(zip)) restore.restore(Uri.fromFile(File(zip)))
                // «at»: the time of a user line of the backup — the chat is cut back to just before it and the line is sent again
                // at its own time (the REP-06 A/B, 2026-10-24: a moment in the middle of a chat). Without it: the chat's end.
                val at = case.optLong("at", 0L)
                val conversationId = if (at > 0) database.openHelper.readableDatabase.query("SELECT conversationId FROM Message WHERE created=? AND role='user' LIMIT 1",
                    arrayOf<Any>(at)).use { if (it.moveToFirst()) it.getString(0) else error("no line at $at") }
                else database.openHelper.readableDatabase.query("SELECT id FROM Conversation WHERE title=? ORDER BY updated DESC LIMIT 1",
                    arrayOf<Any>(case.getString("title"))).use { if (it.moveToFirst()) it.getString(0) else error("no chat ${case.getString("title")}") }
                if (at > 0) database.openHelper.writableDatabase.execSQL("DELETE FROM Message WHERE conversationId=? AND created>=?", arrayOf<Any>(conversationId, at))
                // «behaviorRules»: the chat's character with this text in the profile field (the realistic-character audit, 2026-10-28:
                // the same moment with FlaK's default will and without it).
                if (case.has("behaviorRules")) database.openHelper.writableDatabase.run {
                    val owner = query("SELECT ownerId FROM Conversation WHERE id=?", arrayOf<Any>(conversationId)).use { it.moveToFirst(); it.getString(0) }
                    val profile = query("SELECT profile FROM Character WHERE id=?", arrayOf<Any>(owner)).use { it.moveToFirst(); JSONObject(it.getString(0).ifBlank { "{}" }) }
                    execSQL("UPDATE Character SET profile=? WHERE id=?", arrayOf<Any>(profile.put("behaviorRules", case.getString("behaviorRules")).toString(), owner))
                }
                val modelId = case.getString("model")
                val raw = database.openHelper.readableDatabase.query("SELECT raw FROM ModelEntity WHERE id=? LIMIT 1", arrayOf<Any>(modelId))
                    .use { if (it.moveToFirst()) it.getString(0) else error("no $modelId in the backup") }
                dao.saveModels(listOf(ModelEntity(provider.id, modelId, modelId, raw, false)))
                val model = dao.catalog(provider.id).first { it.id == modelId }
                val before = synchronized(bodies) { bodies.size }
                dao.save(if (at > 0) Message(conversationId = conversationId, role = "user", text = case.getString("text"), created = at)
                    else Message(conversationId = conversationId, role = "user", text = case.getString("text")))
                withTimeout(120_000) {
                    engine.generate(dao.conversation(conversationId)!!, provider, model, ChatSettings())!!.join()
                    engine.background.first { it == 0 }
                }
                val turn = synchronized(bodies) { bodies.drop(before) }
                val reply = turn.firstOrNull { it.second.contains("\"stream\":true") && it.second.contains("## Character «") }?.second
                File(out, "%02d-reply.json".format(i)).writeText(reply ?: "{}")
                File(out, "%02d-all.json".format(i)).writeText(JSONArray(turn.map { JSONObject().put("path", it.first).put("body", it.second) }).toString(1))
            }
        }
    }
}
