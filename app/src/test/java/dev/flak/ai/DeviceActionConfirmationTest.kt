package dev.flak.ai

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.provider.AlarmClock
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.android.*
import dev.flak.ai.domain.background.AppVisibility
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Device-action confirmation pipeline (plan A5): tool call → confirmation request → user decision →
 * execution → the tool result the model reads. Only an explicit Cancel is "cancelled"; no decision
 * stays pending; a sheet that cannot be shown is an internal error; the model never gets raw
 * CANCELLED / "did not confirm" text to build explanations on.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class DeviceActionConfirmationTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var gate: ConfirmationGate
    @Inject lateinit var bridge: ActivityBridge
    @Inject lateinit var visibility: AppVisibility

    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val bodies = mutableListOf<String>()

    @Before
    fun setUp() {
        hilt.inject()
        runBlocking { prefs.set("androidActions", "true") }
        TestServer.reset()
        val pm = shadowOf(app.packageManager)
        pm.addResolveInfoForIntent(Intent(AlarmClock.ACTION_SET_ALARM), ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "clock"; name = "clock.Main" } })
        TestServer.handler = { request ->
            val body = request.body.clone().readUtf8()
            synchronized(bodies) { bodies += body }
            when {
                body.contains("CHARACTER_TURN_DECISION") -> json(JSONObject().put("action", "TEXT_RESPONSE"))
                body.contains("RUNTIME_TRUTH_CHECK") -> json(JSONObject().put("unsupported_runtime_claim", false))
                body.contains("\"role\":\"tool\"") -> TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]")
                else -> TestServer.sse(
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                        JSONObject().put("index", 0).put("id", "call_alarm").put("function", JSONObject().put("name", "set_alarm").put("arguments", """{"hour":6,"minute":0}"""))))))).toString(),
                    Fixtures.finish("tool_calls"), "[DONE]",
                )
            }
        }
    }

    private fun json(content: JSONObject) =
        MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content.toString())))).toString())

    /** A visible Activity, as on the device: the shell can show the sheet. */
    private fun showApp() {
        bridge.attach(Robolectric.buildActivity(ComponentActivity::class.java).setup().get())
        visibility.started()
    }

    private fun followUps() = synchronized(bodies) { bodies.filter { it.contains("\"role\":\"tool\"") } }

    private fun nextStarted(): Intent? = shadowOf(app).nextStartedActivity

    private suspend fun start(conversation: Conversation = Conversation.main(), text: String = "Постав будильник на 6:00"): Pair<Conversation, Job> {
        val provider = Fixtures.seedProvider(dao, prefs)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        if (dao.conversation(conversation.id) == null) dao.save(conversation)
        dao.save(Message(conversationId = conversation.id, role = "user", text = text))
        return conversation to engine.generate(conversation, provider, model, ChatSettings())!!
    }

    private suspend fun awaitRequest(): PendingConfirmation = withTimeout(15_000) { gate.pending.first { it != null }!! }

    private suspend fun toolRecords(c: Conversation) = dao.history(c.id).filter { it.role == "tool" }.map { JSONObject(it.text) }

    private fun assertNoRawConfirmationText(body: String) {
        assertFalse(body, body.contains("CANCELLED"))
        assertFalse(body, body.contains("did not confirm"))
        assertFalse(body, body.contains("\\\"SUCCESS\\\""))
    }

    @Test
    fun confirmExecutesTheActionAndTheModelGetsTheVerifiedResult() = runBlocking {
        showApp()
        val (c, job) = start()
        val request = awaitRequest()
        gate.shown(request.id)
        gate.respond(request.id, true)
        withTimeout(15_000) { job.join() }
        val intent = nextStarted()!!
        assertEquals(AlarmClock.ACTION_SET_ALARM, intent.action)
        assertEquals(6, intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
        val record = toolRecords(c).single()
        assertEquals("done", record.getString("status"))
        assertEquals("OPENED_UI", JSONObject(record.getString("result")).getString("status"))
        val followUp = followUps().single()
        assertTrue(followUp, followUp.contains("OPENED_UI"))
        assertNull(gate.pending.value)
    }

    @Test
    fun explicitCancelIsTheOnlyCancelledAndTheModelGetsANeutralFact() = runBlocking {
        showApp()
        val (c, job) = start()
        val request = awaitRequest()
        gate.shown(request.id)
        gate.respond(request.id, false)
        withTimeout(15_000) { job.join() }
        assertNull(nextStarted())
        val record = toolRecords(c).single()
        assertEquals("failed", record.getString("status"))
        val stored = JSONObject(record.getString("result"))
        assertEquals("CANCELLED", stored.getString("status"))
        assertEquals(ActionResult.REASON_USER_DECLINED, stored.getJSONObject("data").getString("reason"))
        val followUp = followUps().single()
        assertNoRawConfirmationText(followUp)
        assertTrue(followUp, followUp.contains("tapped Cancel"))
    }

    @Test
    fun withoutADecisionTheActionStaysPendingAndNothingRuns() = runBlocking {
        showApp()
        val (c, job) = start()
        val request = awaitRequest()
        gate.shown(request.id)
        delay(1_500)
        assertEquals(request, gate.pending.value)
        val record = toolRecords(c).single()
        assertEquals("pending", record.getString("status"))
        assertEquals("", record.getString("result"))
        assertTrue("the model gets no tool result before the decision", followUps().isEmpty())
        assertNull(nextStarted())
        // A later explicit confirmation still runs the very same request.
        gate.respond(request.id, true)
        withTimeout(15_000) { job.join() }
        assertNotNull(nextStarted())
        assertEquals("done", toolRecords(c).single().getString("status"))
    }

    @Test
    fun noVisibleActivityIsAnInternalErrorNotACancel() = runBlocking {
        // No Activity attached: the sheet cannot be shown at all.
        val (c, job) = start()
        withTimeout(15_000) { job.join() }
        assertNull(nextStarted())
        val stored = JSONObject(toolRecords(c).single().getString("result"))
        assertEquals("FAILED", stored.getString("status"))
        assertEquals(ActionResult.REASON_CONFIRMATION_UNAVAILABLE, stored.getJSONObject("data").getString("reason"))
        val followUp = followUps().single()
        assertNoRawConfirmationText(followUp)
        assertTrue(followUp, followUp.contains("could not show its confirmation dialog"))
        assertTrue(followUp, followUp.contains("not an Android permission problem"))
    }

    @Test
    fun aSheetThatIsNeverDisplayedIsAnInternalErrorNotACancel() = runBlocking {
        showApp()
        gate.displayTimeoutMs = 300
        val (c, job) = start()
        awaitRequest() // requested, but the sheet never reports itself on screen
        withTimeout(15_000) { job.join() }
        assertNull(nextStarted())
        val stored = JSONObject(toolRecords(c).single().getString("result"))
        assertEquals(ActionResult.REASON_CONFIRMATION_UNAVAILABLE, stored.getJSONObject("data").getString("reason"))
        assertNoRawConfirmationText(followUps().single())
        assertNull(gate.pending.value)
    }

    @Test
    fun noDecisionInTimeIsReportedAsNoDecisionNotAsCancel() = runBlocking {
        showApp()
        gate.decisionTimeoutMs = 700
        val (c, job) = start()
        gate.shown(awaitRequest().id)
        withTimeout(15_000) { job.join() }
        assertNull(nextStarted())
        val stored = JSONObject(toolRecords(c).single().getString("result"))
        assertEquals("FAILED", stored.getString("status"))
        assertEquals(ActionResult.REASON_CONFIRMATION_TIMEOUT, stored.getJSONObject("data").getString("reason"))
        val followUp = followUps().single()
        assertNoRawConfirmationText(followUp)
        assertTrue(followUp, followUp.contains("No decision was made"))
    }

    @Test
    fun aRepeatedRequestAfterCancelAsksAgainAndRuns() = runBlocking {
        showApp()
        val (c, first) = start()
        awaitRequest().let { gate.shown(it.id); gate.respond(it.id, false) }
        withTimeout(15_000) { first.join() }
        assertNull(nextStarted())
        val (_, second) = start(c, "Все ж постав будильник на 6:00")
        val again = awaitRequest()
        gate.shown(again.id)
        gate.respond(again.id, true)
        withTimeout(15_000) { second.join() }
        assertEquals(AlarmClock.ACTION_SET_ALARM, nextStarted()!!.action)
        val results = toolRecords(c).map { JSONObject(it.getString("result")).getString("status") }
        assertEquals(listOf("CANCELLED", "OPENED_UI"), results)
        assertTrue(followUps().last().contains("OPENED_UI"))
    }

    @Test
    fun aCharacterWithAlarmsEnabledUsesTheSameConfirmedPipeline() = runBlocking {
        showApp()
        val character = Character(id = "alarm-character", name = "Character 2", autonomyConfig = """{"androidTools":["ALARMS"]}""")
        characters.save(character)
        val (c, job) = start(Conversation.character(character))
        val request = awaitRequest()
        assertEquals("Character 2", request.requester)
        gate.shown(request.id)
        gate.respond(request.id, true)
        withTimeout(15_000) { job.join() }
        assertEquals(AlarmClock.ACTION_SET_ALARM, nextStarted()!!.action)
        assertEquals("OPENED_UI", JSONObject(toolRecords(c).single().getString("result")).getString("status"))
    }

    @Test
    fun anAgentWithAlarmsEnabledUsesTheSameConfirmedPipeline() = runBlocking {
        showApp()
        dao.save(Agent(id = "alarm-agent", name = "Помічник", instruction = "", tools = "", config = """{"androidTools":["ALARMS"]}"""))
        val (c, job) = start(Conversation.agent(dao.agent("alarm-agent")!!))
        val request = awaitRequest()
        gate.shown(request.id)
        gate.respond(request.id, true)
        withTimeout(15_000) { job.join() }
        assertEquals(AlarmClock.ACTION_SET_ALARM, nextStarted()!!.action)
        assertEquals("OPENED_UI", JSONObject(toolRecords(c).single().getString("result")).getString("status"))
    }

    @Test
    fun aSecondRequestWaitsInsteadOfCancellingTheFirst() = runBlocking {
        showApp()
        val first = async { gate.request("A", "", "OK", ActionRisk.LOW, "Чат") }
        val a = awaitRequest()
        val second = async { gate.request("B", "", "OK", ActionRisk.LOW, "Чат") }
        delay(300)
        assertFalse("the first request is not answered by the second one", first.isCompleted)
        assertEquals(a, gate.pending.value)
        gate.shown(a.id)
        gate.respond(a.id, true)
        assertEquals(ConfirmationDecision.CONFIRMED, first.await())
        val b = withTimeout(5_000) { gate.pending.first { it != null && it.id != a.id }!! }
        assertEquals("B", b.title)
        gate.shown(b.id)
        gate.respond(b.id, false)
        assertEquals(ConfirmationDecision.DECLINED, second.await())
    }

    /** BGA-01 (audit 9.5.0): a second FlaK window (opened by «Поділитися») closed, and the first one could show no confirmation any more. */
    @Test fun theFirstWindowServesActionsAgainWhenASecondOneCloses() {
        val first = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val second = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        bridge.attach(first)
        bridge.attach(second)
        assertSame(second.window, bridge.window())
        bridge.detach(second)
        assertTrue(bridge.hasActivity)
        assertSame(first.window, bridge.window())
        bridge.detach(first)
    }
}
