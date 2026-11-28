package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.CallCost
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.LocalTools
import dev.flak.ai.domain.ToolCall
import dev.flak.ai.domain.agent.AgentDatasets
import dev.flak.ai.domain.osint.TelegramNotPublic
import dev.flak.ai.domain.osint.TelegramRateLimited
import dev.flak.ai.domain.osint.TelegramReader
import dev.flak.ai.domain.osint.TelegramWeb
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
 * OSINT-01/02 (the user, 2026-10-21: «Моніторинг публічних Telegram-каналів … Не імітуй моніторинг»). A public channel is
 * read through its web preview, t.me/s/<name>, as anyone sees it without an account; a mock server serves pages in that
 * markup. Saved, a post is one row: new once, edited with its earlier text kept, never a duplicate.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class TelegramOsintTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var reader: TelegramReader
    @Inject lateinit var tools: LocalTools
    @Inject lateinit var datasets: AgentDatasets
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    /** The channel's posts: id → text; ids not here are not in the channel. */
    private val posts = sortedMapOf<Long, String>()
    private val requests = CopyOnWriteArrayList<String>()
    @Volatile private var limited = 0
    @Volatile private var retryAfter = "1"

    private fun message(id: Long, text: String) = """
        <div class="tgme_widget_message_wrap js-widget_message_wrap"><div class="tgme_widget_message text_not_supported_wrap js-widget_message" data-post="news_ua/$id" data-view="x">
          ${if (id % 10 == 3L) """<div class="tgme_widget_message_forwarded_from accent_color">Forwarded from <a class="tgme_widget_message_forwarded_from_name" href="https://t.me/other/9">Інший канал</a></div>""" else ""}
          ${if (id % 10 == 7L) FORWARD_WITHOUT_NAME else ""}
          ${if (id % 10 == 4L) """<a class="tgme_widget_message_photo_wrap" href="https://t.me/news_ua/$id" style="background-image:url('x')"></a>""" else ""}
          <div class="tgme_widget_message_text js-message_text" dir="auto">${text.replace("\n", "<br/>")} <a href="https://example.org/a/$id">джерело</a></div>
          <div class="tgme_widget_message_footer compact js-message_footer"><div class="tgme_widget_message_info short js-message_info">
            <span class="tgme_widget_message_views">${if (id % 10 == 9L) "58.3K" else "${id * 10}"}</span>
            <span class="tgme_widget_message_meta">${if (id % 10 == 5L) "edited " else ""}<a class="tgme_widget_message_date" href="https://t.me/news_ua/$id"><time datetime="2026-10-${(10 + id % 15).toString().padStart(2, '0')}T08:00:00+00:00" class="time">08:00</time></a></span>
          </div></div>
        </div></div>"""

    /** A t.me/s page: twenty posts at most, the newest by default, older before `before`, newer after `after`, `q` finds words. */
    private fun page(before: Long?, after: Long?, q: String?): String {
        val all = posts.entries.filter { (id, text) -> (before == null || id < before) && (after == null || id > after) && (q == null || text.contains(q, true)) }
        val shown = if (after != null) all.take(20) else all.takeLast(20)
        return """<html><body><div class="tgme_channel_info"><div class="tgme_channel_info_header_title"><span dir="auto">Новини UA</span></div>
            <div class="tgme_channel_info_counter"><span class="counter_value">12.4K</span> <span class="counter_type">subscribers</span></div></div>
            <section class="tgme_channel_history js-message_history">${shown.joinToString("") { message(it.key, it.value) }}</section></body></html>"""
    }

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        reader.base = TestServer.baseUrl().removeSuffix("/v1") + "/s/"
        reader.pageGapMs = 0
        (1L..120L).forEach { posts[it] = if (it % 2 == 0L) "Повідомлення $it про подію в Лондоні.\nДругий рядок." else "Post $it about the event in London." }
        TestServer.handler = { r ->
            val url = r.requestUrl!!
            requests += url.toString()
            when {
                url.encodedPath == "/s/private_one" -> MockResponse().setResponseCode(302).setHeader("Location", "/private_one")
                url.encodedPath == "/private_one" -> MockResponse().setBody("<html><body><div class=\"tgme_page\">Private</div></body></html>")
                url.encodedPath == "/s/news_ua" && limited > 0 -> { limited--; MockResponse().setResponseCode(429).setHeader("Retry-After", retryAfter) }
                url.encodedPath == "/s/news_ua" -> MockResponse().setBody(page(url.queryParameter("before")?.toLong(), url.queryParameter("after")?.toLong(), url.queryParameter("q")))
                r.path!!.endsWith("/chat/completions") -> agentReply(r.body.clone().readUtf8())
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    @Test fun aPageIsReadAsTheBrowserShowsIt() {
        val page = TelegramWeb.parse(page(null, null, null), "news_ua")
        assertEquals("Новини UA", page.title)
        assertEquals("12.4K", page.subscribers)
        assertEquals((101L..120L).toList(), page.posts.map { it.id })
        val p = page.posts.first { it.id == 104L }
        assertEquals("Повідомлення 104 про подію в Лондоні.\nДругий рядок. джерело", p.text)
        assertEquals("https://t.me/news_ua/104", p.url)
        assertEquals(listOf("https://example.org/a/104"), p.links)
        assertEquals(listOf("photo"), p.media)
        assertEquals("1040", p.views)
        assertEquals("2026-10-24T08:00:00+00:00", p.publishedAt)
        assertEquals(1040L, p.viewsCount)
        assertFalse(p.forwarded)
        assertEquals("Інший канал", page.posts.first { it.id == 113L }.forwardedFrom)
        assertEquals("https://t.me/other/9", page.posts.first { it.id == 113L }.forwardedLink)
        assertTrue(page.posts.first { it.id == 113L }.forwarded)
        // @suspilnenews, 2026-10-21: the preview marked a forward with an empty name and no link; Mark counted no forwards.
        with(page.posts.first { it.id == 117L }) { assertTrue(forwarded); assertEquals("", forwardedFrom); assertEquals("", forwardedLink) }
        assertEquals("58.3K", page.posts.first { it.id == 119L }.views)
        assertEquals(58_300L, page.posts.first { it.id == 119L }.viewsCount)
        assertTrue(page.posts.first { it.id == 115L }.edited)
        assertEquals(1_200_000L, TelegramWeb.count("1.2M")); assertEquals(12_500L, TelegramWeb.count("12,5K")); assertEquals(865L, TelegramWeb.count("865"))
        assertNull(TelegramWeb.count("")); assertNull(TelegramWeb.count("views"))
        listOf("@news_ua", "news_ua", "t.me/news_ua", "https://t.me/s/news_ua", "https://t.me/news_ua/104", "telegram.me/news_ua").forEach { assertEquals(it, "news_ua", TelegramWeb.channel(it)) }
        listOf("", "ab", "https://example.org/news", "@1abc", "t.me/+invitehash").forEach { assertNull(it, TelegramWeb.channel(it)) }
    }

    @Test fun olderPostsAreReadPageByPageWithoutRepeats() = runBlocking {
        val read = reader.read("news_ua", limit = 75)
        assertEquals((46L..120L).toList(), read.posts.map { it.id })
        assertEquals(46L, read.olderBefore)
        assertEquals("four pages of twenty", 4, requests.count { it.contains("/s/news_ua") })
        val older = reader.read("news_ua", before = read.olderBefore, limit = 200)
        assertEquals((1L..45L).toList(), older.posts.map { it.id })
        assertEquals((61L..70L).toList(), reader.read("news_ua", after = 60, limit = 10).posts.map { it.id })
        val found = reader.read("news_ua", query = "London", limit = 200).posts
        assertTrue(found.isNotEmpty() && found.all { it.id % 2 == 1L })
    }

    @Test fun failuresAreSaidNeverReadAsAQuietChannel() = runBlocking {
        limited = 1; retryAfter = "1"
        assertEquals("a short 429 is waited out", 20, reader.read("news_ua").posts.size)
        limited = 2; retryAfter = "1"
        assertThrows(TelegramRateLimited::class.java) { runBlocking { reader.read("news_ua") } }
        limited = 1; retryAfter = "600"
        assertThrows("a long 429 is not waited", TelegramRateLimited::class.java) { runBlocking { reader.read("news_ua") } }
        limited = 0
        assertThrows(TelegramNotPublic::class.java) { runBlocking { reader.read("private_one") } }
        TestServer.handler = { MockResponse().setResponseCode(503) }
        val e = assertThrows(java.io.IOException::class.java) { runBlocking { reader.read("news_ua") } }
        assertTrue(e.message!!.contains("503"))
    }

    @Test fun monitoringSavesEachPostOnceAndKeepsEdits() = runBlocking {
        val chat = Conversation.main().also { dao.save(it) }
        suspend fun save(): JSONObject = withContext(CallCost(chat.id, "t", CallCost.PURPOSE_TURN)) {
            JSONObject(tools.run(ToolCall("c", "telegram_channel", JSONObject().put("channel", "https://t.me/news_ua").put("save", true).toString()), null))
        }
        val first = save()
        assertEquals(20, first.getJSONObject("saved").getInt("new"))
        assertEquals(20, first.getJSONArray("posts").length())
        val again = save()
        assertEquals("nothing twice", 0, again.getJSONObject("saved").getInt("new"))
        assertEquals(0, again.getJSONArray("posts").length())
        assertEquals("Nothing new or edited since the last save.", again.getString("note"))
        posts[121] = "Новий пост 121: тривога в Харкові."
        posts[118] = "Повідомлення 118 — ВИПРАВЛЕНО."
        val third = save()
        assertEquals(1, third.getJSONObject("saved").getInt("new"))
        assertEquals(1, third.getJSONObject("saved").getInt("edited"))
        val changed = (0 until third.getJSONArray("posts").length()).map { third.getJSONArray("posts").getJSONObject(it) }.associate { it.getLong("id") to it.getString("status") }
        assertEquals(mapOf(118L to "edited", 121L to "new"), changed)
        val rows = datasets.query(chat.id, "SELECT COUNT(*) AS n, COUNT(DISTINCT id) AS ids FROM telegram_posts").getJSONArray("rows").getJSONArray(0)
        assertEquals(21, rows.getInt(0)); assertEquals(21, rows.getInt(1))
        val old = datasets.query(chat.id, "SELECT text FROM telegram_post_versions WHERE id = 118").getJSONArray("rows").getJSONArray(0).getString(0)
        assertTrue(old, old.startsWith("Повідомлення 118 про подію в Лондоні."))
        assertEquals(2, datasets.query(chat.id, "SELECT versions FROM telegram_posts WHERE id = 118").getJSONArray("rows").getJSONArray(0).getInt(0))
    }

    @Test fun aTableSavedBeforeGetsTheNewColumnsAndKeepsItsRows() = runBlocking {
        val chat = Conversation.main().also { dao.save(it) }
        // telegram_posts as 7.0.4 made it (Mark's table on the phone): no forwarded, edited or views_count.
        val dir = java.io.File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, AgentDatasets.DIR).apply { mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(java.io.File(dir, AgentDatasets.fileName(chat.id)), null).use { db ->
            db.execSQL("CREATE TABLE telegram_posts (channel TEXT NOT NULL, id INTEGER NOT NULL, url TEXT, published_at TEXT, collected_at INTEGER, " +
                "updated_at INTEGER, text TEXT, views TEXT, links TEXT, forwarded_from TEXT, media TEXT, versions INTEGER, PRIMARY KEY (channel, id))")
            // 117 as saved then (its text as read now: no change), 5 a post this read does not reach.
            db.execSQL("INSERT INTO telegram_posts VALUES ('news_ua', 117, 'https://t.me/news_ua/117', '', 1, 1, ?, '1170', '', '', '', 1)",
                arrayOf<Any?>(TelegramWeb.parse(page(null, null, null), "news_ua").posts.first { it.id == 117L }.text))
            db.execSQL("INSERT INTO telegram_posts VALUES ('news_ua', 5, 'https://t.me/news_ua/5', '', 1, 1, 'Старий пост', '50', '', '', '', 1)")
        }
        withContext(CallCost(chat.id, "t", CallCost.PURPOSE_TURN)) {
            tools.run(ToolCall("c", "telegram_channel", JSONObject().put("channel", "news_ua").put("save", true).toString()), null)
        }
        val rows = datasets.query(chat.id, "SELECT id, forwarded, edited, views_count FROM telegram_posts WHERE id IN (5, 113, 115, 117, 119) ORDER BY id").getJSONArray("rows")
        val got = (0 until rows.length()).map { rows.getJSONArray(it).let { r -> listOf(r.get(0), r.opt(1), r.opt(2), r.opt(3)).joinToString() } }
        assertEquals(listOf("5, null, null, null", "113, 1, 0, 1130", "115, 0, 1, 1150", "117, 1, 0, 1170", "119, 0, 0, 58300"), got)
        // 103, 107 (no name), 113, 117 (no name) of the 20 read.
        assertEquals(4, datasets.query(chat.id, "SELECT COUNT(*) FROM telegram_posts WHERE forwarded = 1").getJSONArray("rows").getJSONArray(0).getInt(0))
    }

    /** The scripted agent: calls the tool once, then answers with what the tool returned. */
    private fun agentReply(body: String): MockResponse =
        if (body.contains("\"role\":\"tool\"")) TestServer.sse(Fixtures.chunk("Зібрано: " + Regex("\\\\\"new\\\\\":(\\d+)").find(body)?.groupValues?.get(1)), Fixtures.finish(), "[DONE]")
        else TestServer.sse(JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
            JSONObject().put("index", 0).put("id", "call_tg").put("function", JSONObject().put("name", "telegram_channel").put("arguments", "{\"channel\":\"@news_ua\",\"save\":true}"))))))).toString(),
            Fixtures.finish("tool_calls"), "[DONE]")

    @Test fun anAgentCollectsAChannelThroughTheTool() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        val agent = Agent(id = "osint", name = "OSINT", instruction = "Збирай пости.", tools = "telegram_channel")
        dao.save(agent)
        val chat = Conversation.agent(agent).also { dao.save(it) }
        dao.save(Message(conversationId = chat.id, role = "user", text = "Збери нові пости @news_ua"))
        withTimeout(20_000) { engine.generate(chat, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } }
        val answer = dao.history(chat.id).last { it.role == "assistant" }
        assertEquals("Зібрано: 20", answer.text)
        assertTrue(requests.any { it.contains("/s/news_ua") })
        assertEquals(20, datasets.query(chat.id, "SELECT COUNT(*) AS n FROM telegram_posts").getJSONArray("rows").getJSONArray(0).getInt(0))
    }

    private companion object {
        /** The forward mark exactly as t.me/s/suspilnenews served it on 2026-10-21: no name, no link. */
        const val FORWARD_WITHOUT_NAME = """<div class="tgme_widget_message_forwarded_from accent_color">Forwarded from&nbsp;<span class="tgme_widget_message_forwarded_from_name"><span dir="auto"></span></span></div>"""
    }
}
