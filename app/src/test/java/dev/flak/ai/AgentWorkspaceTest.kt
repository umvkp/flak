package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.agent.AgentWorkspace
import dev.flak.ai.domain.agent.AgentWorkspace.Part
import dev.flak.ai.domain.toolRecord
import dev.flak.ai.testing.FakeCredentials
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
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
 * Agent workspace (docs/AGENT_SYSTEM_PLAN.md №5): the task, the work done, the finished result, the
 * sources and the state of the work as plain Markdown; everything as a ZIP that another AI can continue
 * from and that FlaK imports back — files included, secrets never.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentWorkspaceTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var runs: RunDao
    @Inject lateinit var workspace: AgentWorkspace

    private val media get() = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() }

    // The exported Markdown follows the app language; these assertions read the Ukrainian files.
    @Before fun setUp() {
        hilt.inject()
        dev.flak.ai.data.AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), dev.flak.ai.data.AppLanguage.UKRAINIAN)
    }

    @org.junit.After fun resetLanguage() = dev.flak.ai.data.AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), dev.flak.ai.data.AppLanguage.SYSTEM)

    @Test fun exportFollowsTheAppLanguage() = runBlocking {
        val chat = seed()
        dev.flak.ai.data.AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), dev.flak.ai.data.AppLanguage.ENGLISH)
        val english = workspace.build(chat.id)
        assertTrue(english.markdown(Part.CONTEXT).contains("# Ціни на квитки — context"))
        assertTrue(english.markdown(Part.AGENT_WORK).contains("Plan progress: 2 of 2"))
        dev.flak.ai.data.AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), dev.flak.ai.data.AppLanguage.RUSSIAN)
        assertTrue(workspace.build(chat.id).markdown(Part.AGENT_WORK).contains("Прогресс плана: 2 из 2"))
    }

    private fun seed(): Conversation = runBlocking {
        val agent = Agent(id = "ws-agent", name = "Mark", instruction = "Research prices carefully.", tools = "web_search,url_reader", description = "Дослідник")
        dao.save(agent)
        val chat = Conversation.agent(agent).copy(title = "Ціни на квитки")
        dao.save(chat)
        val attached = File(media, "brief.txt").apply { writeText("Бюджет: 300 євро") }
        val picture = File(media, "chart.png").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val ask = Message(conversationId = chat.id, role = "user", text = "Знайди найдешевші квитки London–Варшава. Мій ключ sk-ABCDEFGHIJKLMNOPQRSTUV123456", created = 1000,
            meta = JSONObject().put("files", JSONArray().put(JSONObject().put("name", "brief.txt").put("path", attached.absolutePath))).toString())
        dao.save(ask)
        dao.save(Message(conversationId = chat.id, role = "tool", created = 1001,
            text = toolRecord("web_search", """{"query":"London Warsaw train"}""", """[{"title":"UZ tickets","url":"https://uz.example/tickets","snippet":"from 30 EUR"}]""", "done")))
        dao.save(Message(conversationId = chat.id, role = "tool", created = 1002,
            text = toolRecord("url_reader", """{"url":"https://bus.example/london-warsaw"}""", """{"title":"Bus London–Warsaw","text":"25 EUR"}""", "done")))
        val answer = Message(conversationId = chat.id, role = "assistant", status = "Completed", created = 1003, model = "anthropic/claude-opus-5.5",
            text = "<thinking>private</thinking>Найдешевше — автобус за 25 €, потяг від 30 €.",
            images = JSONArray().put("image/png|${picture.absolutePath}").toString(),
            meta = JSONObject().put("citations", JSONArray().put(JSONObject().put("url", "https://uz.example/tickets").put("title", "UZ tickets"))).toString())
        dao.save(answer)
        val run = AgentRun(agentId = agent.id, conversationId = chat.id, messageId = answer.id, status = "COMPLETED", model = "anthropic/claude-opus-5.5", cost = 0.0123, started = 1000, finished = 1004)
        runs.save(run)
        runs.save(AgentRunStep(runId = run.id, type = "PLAN", name = "update_plan", status = "DONE", started = 1,
            input = """{"steps":[{"title":"Search trains","status":"done"},{"title":"Compare buses","status":"done"}]}"""))
        runs.save(AgentRunStep(runId = run.id, type = "SEARCH", name = "web_search", status = "DONE", input = """{"query":"London Warsaw train"}""", output = "1 result", started = 2))
        chat
    }

    @Test fun everyPartIsPlainMarkdownWithoutSecretsOrHiddenBlocks() = runBlocking {
        val snap = workspace.build(seed().id)
        val context = snap.markdown(Part.CONTEXT)
        assertTrue(context.contains("# Ціни на квитки — контекст") && context.contains("Research prices carefully.") && context.contains("Знайди найдешевші квитки"))
        assertTrue("attachments are named", context.contains("attachments/"))
        assertTrue(snap.markdown(Part.WORK_LOG).contains("`web_search` — DONE") && snap.markdown(Part.WORK_LOG).contains("- [x] Compare buses"))
        assertTrue(snap.markdown(Part.WORK_LOG).contains("$0.0123"))
        val result = snap.markdown(Part.RESULT)
        assertTrue(result.contains("Найдешевше — автобус за 25 €") && result.contains("artifacts/"))
        assertTrue(snap.markdown(Part.SOURCES).contains("[UZ tickets](https://uz.example/tickets)") && snap.markdown(Part.SOURCES).contains("bus.example/london-warsaw"))
        assertEquals("one source once", 1, Regex("uz.example/tickets").findAll(snap.markdown(Part.SOURCES)).count())
        assertTrue(snap.markdown(Part.AGENT_WORK).contains("Прогрес плану: 2 з 2") && snap.markdown(Part.AGENT_WORK).contains("Завдання виконано"))
        val everything = snap.parts.values.joinToString("\n") + snap.json.toString()
        assertFalse("no API key anywhere", everything.contains("sk-ABCDEFGHIJKLMNOPQRSTUV123456"))
        assertTrue(everything.contains("[secret removed]"))
        assertFalse("no hidden reasoning", everything.contains("private"))
        assertEquals(setOf("attachments", "artifacts"), snap.files.map { it.path.substringBefore('/') }.toSet())
    }

    @Test fun theZipCarriesEverythingAndComesBackAsANewChat() = runBlocking {
        val original = seed()
        val bytes = ByteArrayOutputStream().also { workspace.writeZip(workspace.build(original.id), it) }.toByteArray()
        val names = ZipInputStream(ByteArrayInputStream(bytes)).use { z -> generateSequence { z.nextEntry?.name }.toList() }
        assertTrue(names.containsAll(listOf("CONTEXT.md", "WORK_LOG.md", "RESULT.md", "SOURCES.md", "AGENT_WORK.md", "workspace.json")))
        assertTrue(names.any { it.startsWith("artifacts/") } && names.any { it.startsWith("attachments/") })

        val imported = workspace.import(ByteArrayInputStream(bytes))
        assertNotEquals(original.id, imported.id)
        assertEquals("the existing agent of that name", "ws-agent", imported.agentId)
        val messages = dao.history(imported.id)
        assertEquals(dao.history(original.id).size, messages.size)
        val answer = messages.last { it.role == "assistant" }
        val image = JSONArray(answer.images).getString(0).substringAfter('|')
        assertTrue("the artifact file is restored", File(image).readBytes().contentEquals(byteArrayOf(1, 2, 3, 4)))
        val file = JSONObject(messages.first { it.role == "user" }.meta).getJSONArray("files").getJSONObject(0).getString("path")
        assertEquals("Бюджет: 300 євро", File(file).readText())
        val run = runs.latest(imported.id)!!
        assertEquals("COMPLETED", run.status)
        assertEquals(answer.id, run.messageId)
        assertEquals(2, runs.steps(run.id).size)
    }

    @Test fun aMissingAgentIsRecreatedFromTheArchive() = runBlocking {
        val original = seed()
        val bytes = ByteArrayOutputStream().also { workspace.writeZip(workspace.build(original.id), it) }.toByteArray()
        dao.delete(dao.agent("ws-agent")!!)
        val imported = workspace.import(ByteArrayInputStream(bytes))
        val agent = dao.agent(imported.agentId!!)!!
        assertEquals("Mark", agent.name)
        assertEquals("Research prices carefully.", agent.instruction)
    }

    @Test fun anArchiveCannotWriteOutsideItsFolders() {
        assertTrue(AgentWorkspace.safeMediaPath("artifacts/1-chart.png"))
        for (bad in listOf("../evil.txt", "artifacts/../../evil", "attachments/a/b.txt", "/etc/x", "other/file", "artifacts\\x")) assertFalse(bad, AgentWorkspace.safeMediaPath(bad))
    }
}
