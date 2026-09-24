package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ToolCall
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.research.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Agent Deep Research tools stay inside the agent's conversation and project. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ResearchToolsTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var tools: ResearchTools
    @Inject lateinit var resolver: ConversationResolver

    @Before
    fun setUp() {
        hilt.inject()
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext(), Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            dao.save(Project(id = "p", name = "P"))
            dao.save(Project(id = "q", name = "Q"))
            dao.save(Agent(id = "a", name = "A", instruction = "", projectId = "p", tools = "start_research,check_research_status"))
            dao.save(Agent(id = "b", name = "B", instruction = "", projectId = "q", tools = "start_research,check_research_status,read_research_report"))
            dao.save(Agent(id = "c", name = "C", instruction = "", projectId = "p", tools = "read_research_report"))
            dao.save(Conversation.agent(dao.agent("a")!!).copy(id = "ca"))
            dao.save(Conversation.agent(dao.agent("b")!!).copy(id = "cb"))
            dao.save(Conversation.agent(dao.agent("c")!!).copy(id = "cc"))
        }
    }

    private fun call(conversation: String, name: String, args: JSONObject) = runBlocking { tools.run(ToolCall("1", name, args.toString()), resolver.resolve(conversation)) }

    private fun fails(block: () -> Unit) = assertTrue(runCatching(block).isFailure)

    @Test
    fun researchIsScopedToConversationAndProject() {
        val started = JSONObject(call("ca", ResearchTools.START, JSONObject().put("question", "Що нового в стандарті X?").put("depth", "QUICK")))
        val id = started.getString("id")
        val r = runBlocking { dao.research(id)!! }
        assertEquals("p", r.projectId)
        assertEquals("ca", r.conversationId)
        assertTrue("agent asked explicitly: starts without a separate approval", ResearchConfig.parse(r.config).autoStart)

        // Same project, other conversation: visible. Other project: invisible.
        assertEquals(id, JSONObject(call("cc", ResearchTools.STATUS, JSONObject().put("id", id))).getString("id"))
        fails { call("cb", ResearchTools.STATUS, JSONObject().put("id", id)) }

        // Research from the global Research screen is not an agent's to read.
        val global = Research(question = "global", providerId = "or", model = "m", state = ResearchStatus.COMPLETED.name, report = "secret report")
        runBlocking { dao.save(global) }
        fails { call("ca", ResearchTools.REPORT, JSONObject().put("id", global.id)) }

        // Report only when completed.
        fails { call("cc", ResearchTools.REPORT, JSONObject().put("id", id)) }
        runBlocking { dao.save(dao.research(id)!!.copy(state = ResearchStatus.COMPLETED.name, summary = "Коротко", report = "Звіт [1]")) }
        val report = JSONObject(call("cc", ResearchTools.REPORT, JSONObject().put("id", id)))
        assertEquals("Звіт [1]", report.getString("report"))
    }

    @Test
    fun onlyEnabledToolsAreOffered() {
        assertEquals(listOf(ResearchTools.START, ResearchTools.STATUS), tools.specs(listOf("start_research", "check_research_status", "calculator")).map { it.name })
        assertTrue(tools.specs(listOf("web_search")).isEmpty())
    }
}
