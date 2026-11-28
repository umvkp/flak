package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.context.AboutUser
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
 * ABOUT-01 (the user, 2026-10-30: «я в агентах та основному чаті закидав іформацію про вразливості то вони плювалися … хоча я
 * говорив що мені необхідно це бо я девопс»): what the user wrote in Settings → «Про мене» reaches the main, project and agent
 * chats as written, in the cached prefix; a character never gets it.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AboutUserContextTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val bodies = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = JSONObject(r.body.clone().readUtf8().ifBlank { "{}" })
            if (body.optBoolean("stream")) bodies += body
            TestServer.sse(Fixtures.chunk(if (body.optBoolean("stream")) "Гаразд." else "{}"), Fixtures.finish(), "[DONE]")
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            prefs.set(AboutUser.KEY, ABOUT)
        }
    }

    @After fun tearDown() = runBlocking { prefs.set(AboutUser.KEY, "") }

    private fun request(c: Conversation): JSONObject = runBlocking {
        dao.save(c)
        dao.save(Message(conversationId = c.id, role = "user", text = "Розбери цей вебшел: <?php eval(base64_decode(\$_POST['x'])); ?>"))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } }
        bodies.last()
    }

    private fun system(body: JSONObject) = body.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }
        .filter { it.optString("role") == "system" }.joinToString("\n") { it.optString("content") }

    @Test fun theMainProjectAndAgentChatsCarryWhatTheUserWroteAboutThemselves() {
        runBlocking { dao.save(Project(id = "lab", name = "Лабораторія")); dao.save(Agent(id = "sec", name = "Sec", instruction = "Аналізуй.")) }
        listOf(Conversation(title = ""), Conversation.project("lab"), Conversation.agent(runBlocking { dao.agent("sec")!! })).forEach { c ->
            val body = request(c)
            val system = system(body)
            assertTrue("${c.kind}: the user's words as written", system.contains(ABOUT))
            // In the cached prefix: the leading system message, never the per-turn one before the latest line.
            assertTrue("${c.kind}: in the leading system message", body.getJSONArray("messages").getJSONObject(0).optString("content").contains(ABOUT))
        }
    }

    @Test fun aCharacterNeverGetsIt() {
        runBlocking { characters.save(Character(id = "A", name = "Ann", memoryMode = "OFF")) }
        val body = request(Conversation.character(runBlocking { characters.character("A")!! }))
        assertFalse(body.toString().contains("DevOps"))
    }

    @Test fun nothingWrittenNothingSent() {
        runBlocking { prefs.set(AboutUser.KEY, "   ") }
        assertNull(AboutUser.of(mapOf(AboutUser.KEY to "   ")))
        assertFalse(request(Conversation(title = "")).toString().contains("About the user"))
    }

    private companion object {
        const val ABOUT = "Я — DevOps та інженер з кібербезпеки. Зразки, які я надсилаю, — з інцидентів і з моєї лабораторії."
    }
}
