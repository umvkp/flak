package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.estimateTokens
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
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
 * Reproducible cost scenario on the mock server: a character the size of Character 2 (Pixel 10,
 * 2026-10-09: ~27k characters of the user's own instructions, a long profile, 40 earlier messages,
 * memories) answers six ordinary messages. For every request it measures the input, the part a
 * provider's automatic prefix cache could reuse from the previous request of the chat (the longest
 * common prefix of the serialized prompt: tools first, then the messages, as chat templates render
 * them), the helper requests and their input, and the estimated price at Ember-1's published rates.
 *
 * The cache figures are what the request ALLOWS a prefix cache to reuse, not measured provider hits;
 * real savings need the provider's `cached_tokens` (see docs/COST_OPTIMIZATION.md).
 * The report is written to build/outputs/cost-benchmark.json.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CostBenchmarkTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content))))
        .put("usage", JSONObject().put("prompt_tokens", 1000).put("completion_tokens", 50).put("total_tokens", 1050)).toString())

    private fun kind(body: String) = when {
        body.contains("CHARACTER_TURN_DECISION") -> "decision"
        body.contains("RUNTIME_TRUTH_CHECK") -> "truth"
        body.contains("You maintain long-term memory") -> "extraction"
        body.contains("Update the earlier-conversation summary") -> "summary"
        body.contains("WEB_LEARNING") -> "web_learning"
        body.contains("CHARACTER_SPEECH_MOMENT") -> "moment"
        else -> "main"
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when (kind(body)) {
                "decision" -> plain(Fixtures.characterDecision(body).toString())
                "truth" -> plain("{\"unsupported_runtime_claim\":false,\"unsupported_spans\":[]}")
                "extraction" -> plain("{\"memories\":[]}")
                "summary" -> plain("Коротко: Character 2 й користувач говорили про ранок, каву й плани.")
                "moment" -> plain("NONE\nINTIMATE_SINCE: none\nSIGNALS: initiative=0 tenderness=1 conflict=0 repair=no sleep=yes topic_shift=no climax=no")
                else -> TestServer.sse(Fixtures.chunk(REPLY), Fixtures.finish(), Fixtures.usage(16_000, 150), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun paragraph(i: Int) = "Розділ $i. Character 2 говорить живо й тепло, помічає дрібниці, пам'ятає, що їй розповідали, " +
        "і відповідає так, як відповіла б жива людина у своєму настрої. Вона не повторює одних і тих самих фраз, " +
        "реагує на тон співрозмовника, може пожартувати, посперечатися або засумувати, коли на це є причина. ($i)\n"

    private fun character2(): Conversation = runBlocking {
        val profile = JSONObject()
            .put("identity", "Character 2, 27 років, ілюстраторка з London. " + "Любить ранкове світло, книжки й довгі прогулянки. ".repeat(6))
            .put("personality", "Тепла, уважна, іронічна. " + "Іноді вперта, але швидко відтає. ".repeat(10))
            .put("communicationStyle", "Короткі живі репліки, без канцеляриту. ".repeat(10))
            .put("likes", "кава з корицею, дощ, старі фільми, малювання олівцем. ".repeat(6))
            .put("dislikes", "поспіх, фальш, гучні вечірки. ".repeat(6))
            .put("values", "чесність, турбота, свобода. ".repeat(6))
        val ch = Character(id = "bench-character2", name = "Character 2", instructions = (1..60).joinToString("") { paragraph(it) },
            profile = profile.toString(), canon = "Character 2 живе сама з котом Бубликом. Працює вдома.", photoAutonomy = "NATURAL")
        characters.save(ch)
        val c = Conversation.character(ch)
        dao.save(c)
        var at = System.currentTimeMillis() - 3_600_000L
        repeat(20) { i ->
            dao.save(Message(conversationId = c.id, role = "user", text = "Повідомлення $i: як минув твій день, що малювала?", created = at++))
            dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", created = at++,
                text = "Відповідь $i. Сьогодні я довго сиділа біля вікна з кавою, малювала Бублика й думала про тебе. А в тебе як? Розкажи, що цікавого було."))
        }
        listOf("Користувач любить каву з молоком", "Користувач працює програмістом", "Користувач боїться висоти",
            "Користувач хоче поїхати в Карпати", "У користувача є сестра Character 12", "Користувач не їсть м'яса",
            "Користувач грає на гітарі", "Користувач читає фантастику", "Користувач живе у Львові", "Користувач рано встає")
            .forEachIndexed { i, fact -> memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, content = fact, importance = 3, updated = at - 100_000L + i)) }
        c
    }

    private data class Sent(val kind: String, val body: String)

    private fun send(c: Conversation, text: String): List<Sent> = runBlocking {
        val before = TestServer.requests.size
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(30_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        TestServer.requests.drop(before).filter { it.path!!.endsWith("/chat/completions") }.map { it.body.clone().readUtf8() }.map { Sent(kind(it), it) }
    }

    /** What a chat template renders, in order: the tools, then every message's role and text. */
    private fun rendered(body: String): String {
        val o = JSONObject(body)
        return buildString {
            o.optJSONArray("tools")?.let { append(it.toString()).append('\n') }
            val messages = o.getJSONArray("messages")
            for (i in 0 until messages.length()) {
                val m = messages.getJSONObject(i)
                append('<').append(m.optString("role")).append(">\n")
                when (val content = m.opt("content")) {
                    is JSONArray -> for (j in 0 until content.length()) append(content.optJSONObject(j)?.optString("text").orEmpty())
                    else -> append(content?.toString().orEmpty())
                }
                append('\n')
            }
        }
    }

    private fun commonPrefix(a: String, b: String): Int { var i = 0; val n = minOf(a.length, b.length); while (i < n && a[i] == b[i]) i++; return i }

    private val texts = listOf("Привіт, як ти сьогодні?", "А я знову пив каву з молоком", "Думаю про Карпати на вихідних",
        "Сестра Character 12 приїде в суботу", "Що ти зараз малюєш?", "Добраніч, Галю")

    @Test
    fun character2SizedTurnsReport() {
        val c = character2()
        val report = JSONArray()
        var previous = ""
        var totalNoCache = 0.0
        var totalCached = 0.0
        val turns = texts.map { send(c, it) }
        turns.forEachIndexed { i, sent ->
            val main = sent.first { it.kind == "main" }
            val prompt = rendered(main.body)
            val tokens = estimateTokens(prompt)
            val reusable = if (previous.isEmpty()) 0 else estimateTokens(prompt.substring(0, commonPrefix(previous, prompt)))
            previous = prompt
            val helpers = sent.filter { it.kind != "main" }
            val helperTokens = helpers.sumOf { estimateTokens(rendered(it.body)) }
            val noCache = (tokens + helperTokens) * INPUT + OUTPUT_TOKENS * OUTPUT * (1 + helpers.size)
            val cached = reusable * CACHE_READ + (tokens - reusable + helperTokens) * INPUT + OUTPUT_TOKENS * OUTPUT * (1 + helpers.size)
            if (i > 0) { totalNoCache += noCache; totalCached += cached }
            report.put(JSONObject().put("turn", i + 1).put("requests", sent.size).put("helpers", JSONArray(helpers.map { it.kind }))
                .put("mainChars", prompt.length).put("mainTokens", tokens).put("reusablePrefixTokens", reusable)
                .put("reusableShare", if (tokens == 0) 0.0 else reusable.toDouble() / tokens).put("helperTokens", helperTokens)
                .put("costNoCache", noCache).put("costWithPrefixCache", cached))
        }
        val summary = JSONObject().put("turns", report)
            .put("avgCostNoCache", totalNoCache / (texts.size - 1)).put("avgCostWithPrefixCache", totalCached / (texts.size - 1))
            .put("requests", turns.sumOf { it.size }).put("extractionRequests", turns.sumOf { t -> t.count { it.kind == "extraction" } })
            .put("extractionTokens", turns.sumOf { t -> t.filter { it.kind == "extraction" }.sumOf { estimateTokens(rendered(it.body)) } })
        java.io.File("build/outputs").mkdirs()
        java.io.File("build/outputs/cost-benchmark.json").writeText(summary.toString(2))
        java.io.File("build/outputs/cost-benchmark-request.json").writeText(JSONObject(turns.last().first { it.kind == "main" }.body).toString(2))
        println("COST_BENCHMARK " + summary.toString())
        assertEquals("one reply request per message", texts.size, turns.sumOf { t -> t.count { it.kind == "main" } })
        // Regression guards (before: 85% reusable, a paid action decision on «Добраніч, Галю»).
        for (i in 1 until report.length()) assertTrue("turn ${i + 1}: the stable prefix covers the instructions and the whole earlier history (${report.getJSONObject(i)})",
            // 0.945 since CTX-06 (2026-10-16): the role reminder stands right before the answered message by design, outside the
            // provider's prefix cache (~12 tokens a request); before it, 0.95. 0.94 since REP-01 (the user, 2026-10-20): when her
            // replies repeat themselves, a note of her repeated words travels per turn (~50 tokens of these ~10 000). 0.935 since CHR-14
            // (the user, 2026-10-21: «персонаж осознав що він ші.. це не припустимо»): the reminder before the answered message says
            // she is «the person you are» (~6 tokens) — where «Скажи прямо. Ти ші?» broke her. 0.92 since CHR-19 (the user, 2026-11-03:
            // «зроби … персонажам природню притаманну людям поведінку»): how a person feels travels next to how she writes, per turn
            // (~170 tokens of these ~11 700). 0.905 since T1 (the user, 2026-12-03: «пише занадто багато тексту», «ШІ-конструкції»): the
            // texting voice is the last text before the reply, per turn (~140 tokens; FlaK's default style line it replaces is gone).
            report.getJSONObject(i).getDouble("reusableShare") >= 0.895)
        assertFalse("a short goodnight in a chat without photos buys no action decision", turns.last().any { it.kind == "decision" })
        // Refactor stage 3.4: the State Engine reads only a line that may move her state — the goodnight, never the everyday turns.
        assertEquals("one state read, for the goodnight", listOf(0, 0, 0, 0, 0, 1), turns.map { t -> t.count { it.kind == "moment" } })
    }

    /**
     * The layout itself: the fixed instructions lead, this turn's state (time, mood, positions, memories)
     * rides right before the latest message, nothing of it is lost, and every earlier message of the
     * previous request is repeated byte for byte at the start of the next one.
     */
    @Test
    fun theFixedPrefixIsRepeatedExactlyAndTheChangingStateComesLast() {
        val c = character2()
        val bodies = texts.take(3).map { t -> JSONObject(send(c, t).first { it.kind == "main" }.body) }
        fun messages(o: JSONObject) = o.getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        for (body in bodies) {
            val m = messages(body)
            val fixed = m.first().getString("content")
            val state = m[m.size - 2]
            assertEquals("system", m.first().getString("role"))
            assertEquals("this turn's state is right before the latest message", "system", state.getString("role"))
            assertEquals("user", m.last().getString("role"))
            assertEquals("no other system text", 2, m.count { it.getString("role") == "system" })
            for (volatile in listOf("Local time:", "Earlier inferred character state", "Earlier recorded memories")) assertFalse("$volatile stays out of the fixed prefix", fixed.contains(volatile))
            assertTrue("the user's own instructions are whole", fixed.contains(paragraph(1).trim()) && fixed.contains(paragraph(60).trim()))
            assertTrue(state.getString("content").contains("Local time:"))
            assertFalse("no routing key of FlaK's own (rc.13)", body.has("session_id") || body.has("user"))
        }
        for (i in 1 until bodies.size) {
            val before = messages(bodies[i - 1]).dropLast(2).map { it.toString() }
            assertEquals("request ${i + 1} starts with every earlier message of request $i, unchanged", before, messages(bodies[i]).take(before.size).map { it.toString() })
        }
        val memories = messages(bodies[1]).let { it[it.size - 2].getString("content") }
        assertTrue("a relevant memory still reaches the reply", memories.contains("Користувач любить каву з молоком"))
    }

    /**
     * A memory drawn from a message that the request sends verbatim said the same thing twice. It is
     * left out while its source travels; a pinned memory and one without a sent source stay.
     */
    @Test
    fun aMemoryWhoseSourceTravelsVerbatimIsNotRepeated() = runBlocking {
        val c = character2()
        val source = dao.history(c.id).first { it.role == "user" }
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "bench-character2", content = "ECHO кава вранці з кардамоном", importance = 4, sourceMessageId = source.id))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "bench-character2", content = "PINNED кава тільки без цукру", importance = 4, sourceMessageId = source.id, pinned = true))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "bench-character2", content = "OLD кава вранці колись у Львові", importance = 4, sourceMessageId = "gone-message"))
        val body = JSONObject(send(c, "Розкажи про каву вранці").first { it.kind == "main" }.body)
        val m = body.getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val perTurn = m[m.size - 2].getString("content")
        assertTrue("the source message itself is in the request", m.any { it.optString("content") == source.text })
        assertFalse("its memory is not sent a second time", perTurn.contains("ECHO"))
        assertTrue("a pinned memory always stays", perTurn.contains("PINNED"))
        assertTrue("a memory whose source is not sent stays", perTurn.contains("OLD кава"))
    }

    /** A cue phrase every turn makes the memory extraction due every turn: its input is measured. */
    @Test
    fun cueEveryTurnExtractionReport() {
        val c = character2()
        val cues = listOf("Я люблю каву з корицею", "Я люблю дощ", "Я люблю старі фільми", "Я люблю гори", "Я люблю малювати")
        val runs = cues.map { t -> send(c, t).filter { it.kind == "extraction" }.map { estimateTokens(rendered(it.body)) } }
        val report = JSONObject().put("extractionTokensPerTurn", JSONArray(runs.map { JSONArray(it) }))
            .put("extractionTokensTotal", runs.sumOf { it.sum() }).put("extractionRequests", runs.sumOf { it.size })
        java.io.File("build/outputs").mkdirs()
        java.io.File("build/outputs/cost-benchmark-extraction.json").writeText(report.toString(2))
        println("COST_BENCHMARK_EXTRACTION $report")
        assertEquals("a cue makes every turn's extraction due", cues.size, runs.sumOf { it.size })
    }

    companion object {
        const val REPLY = "Привіт! Я щойно заварила каву й сіла біля вікна. Розкажи, як ти?"
        /** Ember-1 on OpenRouter (fireworks/ember-1), USD per token: prompt, cache read, completion. */
        const val INPUT = 3e-6
        const val CACHE_READ = 0.3e-6
        const val OUTPUT = 15e-6
        const val OUTPUT_TOKENS = 150
    }
}
