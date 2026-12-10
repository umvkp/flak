package dev.flak.ai

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.provider.AlarmClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.domain.agent.*
import dev.flak.ai.domain.android.ConfirmationGate
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.theme.FlakTheme
import java.util.Calendar
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Е4: an agent's scheduled task is an ordinary agent run in its own chat, durable across restarts,
 * never confirming an action for the user; its runs are listed with their state and can be stopped
 * and continued. Mock provider only.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentTasksTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var runs: RunDao
    @Inject lateinit var runner: AgentTaskRunner
    @Inject lateinit var gate: ConfirmationGate

    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val chat = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    private val script = java.util.concurrent.ConcurrentLinkedQueue<String>()
    @Volatile private var slow = false

    private fun toolCall(name: String, arguments: String) = TestServer.sse(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
            JSONObject().put("index", 0).put("id", "call_${chat.size}").put("function", JSONObject().put("name", name).put("arguments", arguments))))))).toString(),
        Fixtures.finish("tool_calls"), "[DONE]")

    @Before fun setUp(): Unit = runBlocking {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            chat += JSONObject(r.body.clone().readUtf8())
            when (val next = script.poll()) {
                "plan" -> toolCall(AgentProgress.PLAN_TOOL, """{"steps":[{"title":"Collect","status":"in_progress"},{"title":"Report","status":"pending"}]}""")
                "calc" -> toolCall("calculator", """{"expression":"21*2"}""")
                "alarm" -> toolCall("set_alarm", """{"hour":10,"minute":0}""")
                else -> TestServer.sse(Fixtures.chunk(next ?: "Звіт готовий."), Fixtures.usage(120, 30, 0.002), Fixtures.finish(), "[DONE]")
                    .apply { if (slow) setBodyDelay(20, java.util.concurrent.TimeUnit.SECONDS) }
            }
        }
        prefs.removeWithPrefix(AgentSchedules.KEY, AgentDelegation.CHAT_KEY)
        Fixtures.seedProvider(dao, prefs)
        Shadows.shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    @After fun tearDown(): Unit = runBlocking {
        TestServer.reset()
        gate.autoAnswer = null
        // Global preferences outlive the test class.
        prefs.removeWithPrefix(AgentSchedules.KEY, AgentDelegation.CHAT_KEY, "androidActions")
    }

    private suspend fun agent(id: String, tools: String = "calculator", maxSteps: Int = 50, config: String = "{}") =
        Agent(id = id, name = id.replaceFirstChar { it.uppercase() }, instruction = "You are $id.", tools = tools, maxSteps = maxSteps, config = config).also { dao.save(it) }

    private suspend fun schedule(agentId: String, text: String = "Зроби ранковий звіт", repeat: TaskRepeat = TaskRepeat.NONE, at: Long = System.currentTimeMillis() - 1000): AgentSchedule =
        AgentSchedule(agentId = agentId, instruction = text, at = at, repeat = repeat).also { AgentSchedules.save(prefs, it) }

    @Test fun occurrencesFollowTheWallClockAndMissedOnesAreCaughtUpOnce() {
        val nine = Calendar.getInstance().apply { set(2026, Calendar.MARCH, 1, 9, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        val once = AgentSchedule(agentId = "a", instruction = "x", at = nine)
        assertEquals(nine, once.next())
        assertNull("a one-time task runs once", once.copy(lastFiredAt = nine).next())
        val daily = once.copy(repeat = TaskRepeat.DAILY, lastFiredAt = nine)
        val next = Calendar.getInstance().apply { timeInMillis = daily.next()!! }
        assertEquals(2, next.get(Calendar.DAY_OF_MONTH)); assertEquals(9, next.get(Calendar.HOUR_OF_DAY))
        // Fired late (caught up after 40 days away): the next one is after that, not 40 in a row.
        val late = nine + 40L * 86_400_000L + 3_600_000L
        assertTrue(daily.copy(lastFiredAt = late).next()!! > late)
        val weekly = once.copy(repeat = TaskRepeat.WEEKLY, lastFiredAt = nine)
        assertEquals(8, Calendar.getInstance().apply { timeInMillis = weekly.next()!! }.get(Calendar.DAY_OF_MONTH))
        // A time already past today: a repeating task starts next day; a one-time one is refused.
        val now = nine + 3_600_000L
        assertNull(AgentSchedule.firstAt(nine, TaskRepeat.NONE, now))
        assertEquals(nine + 86_400_000L, AgentSchedule.firstAt(nine, TaskRepeat.DAILY, now))
    }

    @Test fun aScheduleIsStoredAndQueuedAgainAfterARestart(): Unit = runBlocking {
        agent("reporter")
        val s = schedule("reporter", repeat = TaskRepeat.DAILY, at = System.currentTimeMillis() + 3_600_000L)
        // What survives a restart: the stored list, read fresh, and the sync LumaApplication runs.
        val stored = AgentSchedules.prune(prefs, setOf("reporter"))
        assertEquals(listOf(s), stored)
        AgentTaskScheduler.sync(context, stored)
        val wm = WorkManager.getInstance(context)
        assertEquals(WorkInfo.State.ENQUEUED, wm.getWorkInfosForUniqueWork(AgentTaskScheduler.name(s.id)).get().single().state)
        // A deleted agent's schedules are dropped on the next start; a removed schedule is cancelled.
        assertTrue(AgentSchedules.prune(prefs, emptySet()).isEmpty())
        AgentTaskScheduler.cancel(context, s.id)
        assertTrue(wm.getWorkInfosForUniqueWork(AgentTaskScheduler.name(s.id)).get().all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test fun theWorkerRunsTheTaskAsAnAgentRunInItsOwnChatOnceAndNotifies(): Unit = runBlocking {
        agent("reporter")
        val s = schedule("reporter")
        val worker = TestListenableWorkerBuilder<AgentTaskWorker>(context)
            .setInputData(workDataOf(AgentTaskScheduler.KEY_ID to s.id, AgentTaskScheduler.KEY_AT to s.at)).build()
        assertTrue(withTimeout(30_000) { worker.doWork() } is ListenableWorker.Result.Success)
        val saved = AgentSchedules.find(prefs, s.id)!!
        assertTrue(saved.lastFiredAt >= s.at)
        val conversation = dao.conversation(saved.conversationId)!!
        assertEquals("reporter", conversation.agentId)
        val history = dao.history(conversation.id)
        assertEquals("Зроби ранковий звіт", history.first { it.role == "user" }.text)
        assertTrue(JSONObject(history.first { it.role == "user" }.meta).has(AgentTaskRunner.META))
        assertEquals("Звіт готовий.", history.last { it.role == "assistant" }.text)
        assertEquals("COMPLETED", runs.latest(conversation.id)!!.status)
        val body = chat.single()
        assertTrue("the agent's own instruction", body.toString().contains("You are reporter."))
        // The result notification opens that chat.
        val shown = Shadows.shadowOf(context.getSystemService(android.app.NotificationManager::class.java)).allNotifications
        assertTrue(shown.any { it.extras.getString(androidx.core.app.NotificationCompat.EXTRA_TITLE) == "Reporter" })
        // The same occurrence again (a worker restarted after process death) sends nothing.
        assertEquals(AgentTaskRunner.Outcome.AlreadyRan, runner.run(s.id, s.at))
        assertEquals(1, chat.size)
    }

    /** BGA-02 (audit 9.5.0): a one-time task that could not run says why on the task — never «done». */
    @Test fun aTaskThatCouldNotRunSaysWhy(): Unit = runBlocking {
        agent("reporter")
        prefs.set(ModelSlot.TEXT.key, "")
        val s = schedule("reporter")
        val outcome = runner.run(s.id, s.at)
        assertTrue("$outcome", outcome is AgentTaskRunner.Outcome.NotRun)
        assertTrue(AgentSchedules.find(prefs, s.id)!!.lastSkipped.isNotBlank())
    }

    @Test fun anUnattendedRunDefersAnActionThatNeedsConfirmation(): Unit = runBlocking {
        prefs.set("androidActions", "true")
        val pm = Shadows.shadowOf(context.packageManager)
        pm.addResolveInfoForIntent(Intent(AlarmClock.ACTION_SET_ALARM), ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "clock"; name = "clock.Main" } })
        // Even a gate that would say yes is never asked: nobody is there.
        gate.autoAnswer = true
        agent("alarmist", tools = "", config = """{"androidTools":["ALARMS"]}""")
        val s = schedule("alarmist", text = "Постав будильник на 10:00")
        script.addAll(listOf("alarm", "Будильник чекає на ваше підтвердження."))
        val outcome = runner.run(s.id, s.at) as AgentTaskRunner.Outcome.Ran
        assertNull("no alarm was set", Shadows.shadowOf(context).nextStartedActivity)
        val record = JSONObject(dao.history(outcome.conversationId).single { it.role == "tool" }.text)
        assertEquals("failed", record.getString("status"))
        assertTrue(record.getString("result"), record.getString("result").contains("needs the user's confirmation"))
        val answer = dao.message(outcome.messageId)!!
        assertEquals("set_alarm", JSONObject(answer.meta).getJSONArray("deferredActions").getJSONObject(0).getString("tool"))
        assertTrue("the model was told", chat.last().toString().contains("needs the user's confirmation"))
        // The same action in an ordinary (attended) run still goes to the gate.
        assertNull(gate.pending.value)
    }

    @Test fun aScheduledRunAtItsStepLimitIsContinuedInItsChatAndAnInterruptedRunToo(): Unit = runBlocking {
        agent("counter", maxSteps = 2)
        val s = schedule("counter", text = "Порахуй 21*2")
        script.addAll(listOf("plan", "calc"))
        val outcome = runner.run(s.id, s.at) as AgentTaskRunner.Outcome.Ran
        assertEquals("STEP_LIMIT", outcome.runStatus)
        // «Продовж» in that chat continues from the plan and the steps, as in any agent chat.
        val conversation = dao.conversation(outcome.conversationId)!!
        val provider = dao.providers().first().first()
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        dao.save(Message(conversationId = conversation.id, role = "user", text = "Продовж"))
        script.add("42.")
        withTimeout(30_000) { engine.generate(conversation, provider, model, ChatSettings())!!.join() }
        assertTrue(chat.last().toString().contains("stopped at its step limit"))
        assertEquals("COMPLETED", runs.latest(conversation.id)!!.status)

        // A run left RUNNING by a dead process becomes INTERRUPTED and is continued the same way.
        val dead = AgentRun(agentId = "counter", conversationId = conversation.id, messageId = dao.history(conversation.id).last().id, started = 1)
        runs.save(dead)
        runs.save(AgentRunStep(runId = dead.id, type = "TOOL", name = "calculator", input = """{"expression":"6*7"}""", status = "RUNNING", started = 2))
        engine.reconcileInterrupted()
        assertEquals("INTERRUPTED", runs.run(dead.id)!!.status)
        assertTrue(AgentProgress.continuation(runs.run(dead.id), runs.steps(dead.id))!!.contains("was interrupted"))
    }

    @Test fun analyticsListsTheAgentsRunsAndARunningOneCanBeStopped(): Unit = runBlocking {
        agent("reporter")
        val s = schedule("reporter")
        runner.run(s.id, s.at)
        val listed = runs.agentRuns("reporter", 50).first()
        assertEquals(1, listed.size)
        val stats = AgentRunStats.of(listed.single(), runs.steps(listed.single().id))
        assertEquals(1, stats.modelSteps)
        assertEquals(150L, stats.tokens)
        assertEquals(0.002, stats.cost!!, 1e-9)
        assertNotNull(stats.durationMs)

        // A second occurrence that hangs at the provider: Stop ends it as CANCELLED.
        slow = true
        val again = schedule("reporter", text = "Ще раз")
        val running = async(kotlinx.coroutines.Dispatchers.IO) { runner.run(again.id, again.at) }
        val conversationId = withTimeout(15_000) { var id = ""; while (id.isBlank()) { id = AgentSchedules.find(prefs, again.id)?.conversationId.orEmpty(); kotlinx.coroutines.delay(20) }; id }
        withTimeout(15_000) { engine.active.first { conversationId in it } }
        // Stop once the run is recorded: on a slower machine the chat is active a moment before its run row exists.
        withTimeout(15_000) { while (runs.latest(conversationId) == null) kotlinx.coroutines.delay(20) }
        engine.cancel(conversationId)
        withTimeout(15_000) { running.await() }
        assertEquals("CANCELLED", runs.latest(conversationId)!!.status)
        assertEquals(2, runs.agentRuns("reporter", 50).first().size)
    }

    @Test fun theRunCardShowsStateAndPlanAndStops() {
        val run = AgentRun(agentId = "a", conversationId = "c", messageId = "m", status = "RUNNING")
        val steps = listOf(
            AgentRunStep(runId = run.id, type = AgentProgress.PLAN_STEP, name = AgentProgress.PLAN_TOOL, status = "DONE",
                input = """{"steps":[{"title":"Collect","status":"done"},{"title":"Report","status":"in_progress"}]}"""),
            AgentRunStep(runId = run.id, type = "MODEL", name = "m", status = "DONE"),
        )
        var stopped = false
        compose.setContent { FlakTheme { dev.flak.ai.ui.agents.RunCard(AgentRunStats.of(run, steps), steps, dev.flak.ai.ui.agents.RunOrigin.SCHEDULED, running = true, detail = { "" }, stop = { stopped = true }, open = {}) } }
        compose.onNodeWithText("Scheduled").assertIsDisplayed()
        compose.onNodeWithTag("agent-run-${run.id}").performClick()
        compose.onNodeWithText("- [x] Collect\n- [~] Report").assertIsDisplayed()
        compose.onNodeWithTag("agent-run-stop-${run.id}").performClick()
        assertTrue(stopped)
    }

    /** AGT-15, AGT-13, AGT-14: an opened run tells how long each step took, what the answer check said, and a run stopped on its budget. */
    @Test fun theRunCardTellsEachStepsTimeTheCheckAndTheBudgetStop() {
        val run = AgentRun(agentId = "a", conversationId = "c", messageId = "m", status = dev.flak.ai.domain.agent.AgentBudget.STATUS, finished = 1)
        val steps = listOf(
            AgentRunStep(runId = run.id, type = "SEARCH", name = "web_search", status = "DONE", started = 1_000, finished = 3_300),
            AgentRunStep(runId = run.id, type = dev.flak.ai.domain.agent.AgentVerification.STEP_TYPE, name = dev.flak.ai.domain.agent.AgentVerification.STEP_NAME,
                status = "DONE", output = "The total misses March.", started = 3_300, finished = 4_000),
        )
        compose.setContent { FlakTheme { dev.flak.ai.ui.agents.RunCard(AgentRunStats.of(run, steps), steps, null, running = false, detail = { "" }, stop = {}, open = {}) } }
        compose.onNodeWithText("Budget spent").assertIsDisplayed()
        compose.onNodeWithTag("agent-run-${run.id}").performClick()
        compose.onNodeWithText("• Web search — done · 2.3 s").assertIsDisplayed()
        compose.onNodeWithText("Answer check").assertIsDisplayed()
        compose.onNodeWithText("The total misses March.").assertIsDisplayed()
        // The check is no tool of the agent's: not a step line of its own.
        assertTrue(compose.onAllNodesWithText("verify_answer", substring = true).fetchSemanticsNodes().isEmpty())
    }
}
