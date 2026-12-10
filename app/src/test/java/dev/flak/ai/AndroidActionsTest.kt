package dev.flak.ai

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.provider.AlarmClock
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.android.*
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AndroidActionsTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var registry: AndroidToolRegistry
    @Inject lateinit var executor: AndroidActionExecutor
    @Inject lateinit var gate: ConfirmationGate
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var bridge: dev.flak.ai.domain.android.ActivityBridge

    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Before
    fun setUp() {
        hilt.inject()
        bridge.windowlessStarts = true
        runBlocking { prefs.set("androidActions", "true") }
        TestServer.reset()
        // Pretend a clock app and a dialer are installed.
        val pm = shadowOf(app.packageManager)
        fun install(intent: Intent, pkg: String) = pm.addResolveInfoForIntent(intent, ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = pkg; name = "$pkg.Main" } })
        install(Intent(AlarmClock.ACTION_SET_ALARM), "clock")
        install(Intent(AlarmClock.ACTION_SET_TIMER), "clock")
        install(Intent(Intent.ACTION_DIAL, Uri.parse("tel:1")), "dialer")
        pm.setSystemFeature(android.content.pm.PackageManager.FEATURE_TELEPHONY, true)
        pm.setSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY, false)
    }

    @After fun tearDown() { gate.autoAnswer = null; bridge.windowlessStarts = false }

    private fun nextStarted(): Intent? = shadowOf(app).nextStartedActivity

    @Test
    fun validatorChecksRequiredTypesRangesAndUnknownArguments() {
        val schema = ActionCatalog.find("set_alarm")!!.schema
        assertNull(ArgumentValidator.validate(schema, JSONObject("""{"hour":7,"minute":30,"label":"Work"}""")))
        assertEquals("missing required argument 'minute'", ArgumentValidator.validate(schema, JSONObject("""{"hour":7}""")))
        assertNotNull(ArgumentValidator.validate(schema, JSONObject("""{"hour":"seven","minute":0}""")))
        assertNotNull(ArgumentValidator.validate(schema, JSONObject("""{"hour":25,"minute":0}""")))
        assertNotNull(ArgumentValidator.validate(schema, JSONObject("""{"hour":7,"minute":0,"sudo":true}""")))
        assertNotNull(ArgumentValidator.validate(ActionCatalog.find("open_settings")!!.schema, JSONObject("""{"screen":"root"}""")))
    }

    @Test
    fun onlyAllowedAndSupportedToolsAreAdvertised() = runBlocking {
        val main = registry.specs(resolver.resolve(Conversation.main())).map { it.name }
        assertTrue("set_alarm" in main)
        assertTrue("open_dialer" in main)
        assertFalse("device has no camera app here", "take_photo" in main)
        assertFalse("screen capture is off by default", "capture_screen" in main)
        // Agents and characters get nothing unless the user enabled groups for them.
        dao.save(Agent(id = "a", name = "A", instruction = "", tools = ""))
        assertTrue(registry.specs(resolver.resolve(Conversation.agent(dao.agent("a")!!))).isEmpty())
        characters.save(Character(id = "c", name = "C"))
        assertTrue(registry.specs(resolver.resolve(Conversation.character(characters.character("c")!!))).isEmpty())
        assertFalse(registry.specs(resolver.resolve(Conversation.character(characters.character("c")!!))).any { it.name == "set_alarm" })
        characters.save(characters.character("c")!!.copy(autonomyConfig = """{"androidTools":["TIMERS"]}"""))
        assertEquals(listOf("set_timer"), registry.specs(resolver.resolve(Conversation.character(characters.character("c")!!))).map { it.name })
        // Master switch.
        prefs.set("androidActions", "false")
        assertTrue(registry.specs(resolver.resolve(Conversation.main())).isEmpty())
    }

    @Test
    fun declinedConfirmationNeverStartsAnything() = runBlocking {
        gate.autoAnswer = false
        val r = executor.execute("set_alarm", """{"hour":7,"minute":15}""", resolver.resolve(Conversation.main()), "Чат")
        assertEquals(ActionStatus.CANCELLED, r.status)
        assertNull(nextStarted())
    }

    @Test
    fun confirmedAlarmUsesSystemClockIntent() = runBlocking {
        gate.autoAnswer = true
        val r = executor.execute("set_alarm", """{"hour":7,"minute":15,"label":"Робота"}""", resolver.resolve(Conversation.main()), "Чат")
        assertEquals(ActionStatus.OPENED_UI, r.status)
        val intent = nextStarted()!!
        assertEquals(AlarmClock.ACTION_SET_ALARM, intent.action)
        assertEquals(7, intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
        assertEquals(15, intent.getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
        assertEquals("Робота", intent.getStringExtra(AlarmClock.EXTRA_MESSAGE))
        assertFalse(intent.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, true))
    }

    /** Clock saved the alarm on its own (Google Clock on Pixel 10): the system's next alarm proves it. */
    @Test
    fun anAlarmTheSystemReportsIsASuccessNotAnUnverifiedClockScreen() = runBlocking {
        gate.autoAnswer = true
        // Clock saves it a moment after the request (Z5-05: an alarm already there before it proves nothing).
        launch { kotlinx.coroutines.delay(100); systemNextAlarm(10, 0) }
        val r = executor.execute("set_alarm", """{"hour":10,"minute":0}""", resolver.resolve(Conversation.main()), "Чат")
        assertEquals(ActionStatus.SUCCESS, r.status)
        assertTrue(r.data.optBoolean("verified"))
        assertFalse("the model is not told the alarm may be missing", r.forModel().contains("cannot verify"))
    }

    @Test
    fun anEarlierAlarmLeavesTheNewOneUnverified() = runBlocking {
        gate.autoAnswer = true
        systemNextAlarm(6, 0)
        val r = executor.execute("set_alarm", """{"hour":10,"minute":0}""", resolver.resolve(Conversation.main()), "Чат")
        assertEquals(ActionStatus.OPENED_UI, r.status)
    }

    /** Z5-05 (audit 9.5.0): an alarm already set for that time before the request is no proof that the new one was saved. */
    @Test
    fun anAlarmAlreadyThereForThatTimeLeavesTheNewOneUnverified() = runBlocking {
        gate.autoAnswer = true
        systemNextAlarm(10, 0)
        val r = executor.execute("set_alarm", """{"hour":10,"minute":0}""", resolver.resolve(Conversation.main()), "Чат")
        assertEquals(ActionStatus.OPENED_UI, r.status)
    }

    /** BGA-10 (audit 9.5.0): with no FlaK window Android blocks the clock screen; the model is not told «Timer started». */
    @Test
    fun withNoWindowAScreenActionIsNotDone() = runBlocking {
        gate.autoAnswer = true
        bridge.windowlessStarts = false
        val r = executor.execute("set_timer", """{"duration_seconds":60}""", resolver.resolve(Conversation.main()), "Чат")
        assertEquals(ActionStatus.UNAVAILABLE, r.status)
        assertNull("nothing was started", nextStarted())
    }

    private fun systemNextAlarm(hour: Int, minute: Int) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val now = java.time.ZonedDateTime.now()
        val at = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0).let { if (it.isAfter(now)) it else it.plusDays(1) }
        val show = android.app.PendingIntent.getActivity(context, 0, Intent(AlarmClock.ACTION_SHOW_ALARMS), android.app.PendingIntent.FLAG_IMMUTABLE)
        context.getSystemService(android.app.AlarmManager::class.java)
            .setAlarmClock(android.app.AlarmManager.AlarmClockInfo(at.toInstant().toEpochMilli(), show), show)
    }

    @Test
    fun disabledCharacterActionKeepsIntentUntilEnabledThenExecutesOnce() = runBlocking {
        gate.autoAnswer = true
        val character = Character(id = "pending-character", name = "Character 2")
        characters.save(character)
        val conversation = Conversation.character(character)
        dao.save(conversation)
        val record = Message(conversationId = conversation.id, role = "tool", text = "pending")
        dao.save(record)
        val denied = executor.execute("set_alarm", """{"hour":7,"minute":15}""", resolver.resolve(conversation), "Character 2", record.id)
        assertEquals("TOOL_DISABLED", denied.data.getString("reason"))
        assertEquals(character.id, denied.data.getString("characterId"))
        assertEquals("character-actions/${character.id}", denied.data.getString("settingsRoute"))
        assertNull(nextStarted())
        val token = denied.data.getString("token")
        assertEquals(ActionStatus.UNAVAILABLE, executor.resume(token).status)
        assertNull(nextStarted())
        characters.save(character.copy(autonomyConfig = """{"androidTools":["ALARMS"]}"""))
        assertEquals(ActionStatus.OPENED_UI, executor.resume(token).status)
        assertNotNull(nextStarted())
        assertEquals(ActionStatus.UNAVAILABLE, executor.resume(token).status)
        assertNull(nextStarted())
        assertTrue(dao.message(record.id)!!.text.contains("OPENED_UI"))
    }

    @Test
    fun cancelledDeferredActionDoesNotOpenClock() = runBlocking {
        val character = Character(id = "cancel-character", name = "Character 2")
        characters.save(character)
        val conversation = Conversation.character(character)
        dao.save(conversation)
        val record = Message(conversationId = conversation.id, role = "tool", text = "pending")
        dao.save(record)
        val denied = executor.execute("set_alarm", """{"hour":8,"minute":0}""", resolver.resolve(conversation), "Character 2", record.id)
        characters.save(character.copy(autonomyConfig = """{"androidTools":["ALARMS"]}"""))
        gate.autoAnswer = false
        assertEquals(ActionStatus.CANCELLED, executor.resume(denied.data.getString("token")).status)
        assertNull(nextStarted())
    }

    @Test
    fun invalidArgumentsAreRejectedBeforeAnyEffect() = runBlocking {
        gate.autoAnswer = true
        val r = executor.execute("set_timer", """{"duration_seconds":-5}""", resolver.resolve(Conversation.main()), "Чат")
        assertEquals(ActionStatus.INVALID_ARGUMENTS, r.status)
        assertNull(nextStarted())
    }

    @Test
    fun directCallWithoutPermissionFallsBackToDialerAndIsNotReportedAsCall() = runBlocking {
        gate.autoAnswer = true
        val r = executor.execute("place_call", """{"phone_number":"+380 44 123 45 67"}""", resolver.resolve(Conversation.main()), "Чат")
        assertEquals(ActionStatus.OPENED_UI, r.status)
        assertEquals("OPENED_DIALER", r.data.getString("fallback"))
        val intent = nextStarted()!!
        assertEquals(Intent.ACTION_DIAL, intent.action)
        assertEquals("tel", intent.data!!.scheme)
        assertEquals("+380441234567", intent.data!!.schemeSpecificPart)
    }

    @Test
    fun actionsOutsideTheAllowlistAreRefusedEvenIfTheModelCallsThem() = runBlocking {
        gate.autoAnswer = true
        dao.save(Agent(id = "a", name = "A", instruction = "", tools = ""))
        val r = executor.execute("set_alarm", """{"hour":1,"minute":0}""", resolver.resolve(Conversation.agent(dao.agent("a")!!)), "A")
        assertEquals(ActionStatus.UNAVAILABLE, r.status)
        assertNull(nextStarted())
    }

    @Test
    fun disabledCharacterActionIsNotAdvertisedAndNeverExecutesEvenIfModelCallsIt() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        val character = Character(id = "guided-character", name = "Character 2")
        characters.save(character)
        val conversation = Conversation.character(character)
        dao.save(conversation)
        dao.save(Message(conversationId = conversation.id, role = "user", text = "Постав будильник на 7:15"))
        val bodies = mutableListOf<String>()
        TestServer.handler = { request ->
            val body = request.body.clone().readUtf8()
            synchronized(bodies) { bodies += body }
            if (body.contains("CHARACTER_TURN_DECISION")) MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", JSONObject().put("action", "TEXT_RESPONSE").toString())))).toString())
            else if (body.contains("RUNTIME_TRUTH_CHECK")) MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", JSONObject().put("unsupported_runtime_claim", false).toString())))).toString())
            else if (body.contains("\"role\":\"tool\"")) TestServer.sse(Fixtures.chunk("Увімкніть дії персонажа в налаштуваннях."), Fixtures.finish(), "[DONE]")
            else TestServer.sse(
                JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                    JSONObject().put("index", 0).put("id", "call_disabled").put("function", JSONObject().put("name", "set_alarm").put("arguments", """{"hour":7,"minute":15}"""))))))).toString(),
                Fixtures.finish("tool_calls"), "[DONE]",
            )
        }
        withTimeout(15_000) { engine.generate(conversation, provider, model, ChatSettings())!!.join() }
        assertTrue(bodies.joinToString("\n").take(3000), bodies.none { JSONObject(it).optJSONArray("tools")?.toString()?.contains("set_alarm") == true })
        assertTrue(bodies.last().contains("Tool is not enabled"))
        assertNull(nextStarted())
        val tool = JSONObject(dao.history(conversation.id).single { it.role == "tool" }.text)
        assertTrue(tool.getString("result").contains("Tool is not enabled"))
    }

    @Test
    fun modelReceivesTheRealActionResult() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        gate.autoAnswer = false // the user cancels
        val bodies = mutableListOf<String>()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            synchronized(bodies) { bodies += body }
            if (body.contains("\"role\":\"tool\"")) TestServer.sse(Fixtures.chunk("Добре, не ставлю."), Fixtures.finish(), "[DONE]")
            else
                TestServer.sse(
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                        JSONObject().put("index", 0).put("id", "call_a").put("function", JSONObject().put("name", "set_alarm").put("arguments", """{"hour":7,"minute":15}"""))))))).toString(),
                    Fixtures.finish("tool_calls"),
                    "[DONE]",
                )
        }
        val c = Conversation.main()
        dao.save(c)
        dao.save(Message(conversationId = c.id, role = "user", text = "постав будильник на 7:15"))
        withTimeout(15_000) { engine.generate(c, provider, model, ChatSettings())!!.join() }
        val first = JSONObject(bodies.first())
        assertTrue((0 until first.getJSONArray("tools").length()).any { first.getJSONArray("tools").getJSONObject(it).toString().contains("set_alarm") })
        val second = bodies.last()
        // A neutral fact, not the raw status the model used to build explanations on.
        assertTrue(second.contains("tapped Cancel"))
        assertFalse(second.contains("CANCELLED"))
        assertFalse(second.contains("\\\"SUCCESS\\\""))
        val tool = dao.history(c.id).single { it.role == "tool" }
        assertEquals("failed", JSONObject(tool.text).getString("status"))
        assertNull(nextStarted())
    }

    /**
     * U13 (Pixel 10 logcat: `Permission Denial … READ_CONTACTS`, `READ_CALENDAR`): whether a contact picker or a calendar
     * editor is installed was asked with the providers' content addresses, so every request's tool list asked the contacts
     * and calendar providers for their type without the permission. The probe names the type itself and reads no provider.
     */
    @Test
    fun checkingForAContactPickerOrACalendarReadsNoProvider() {
        TypeProbe.calls.set(0)
        org.robolectric.Robolectric.setupContentProvider(TypeProbe::class.java, android.provider.ContactsContract.AUTHORITY)
        org.robolectric.Robolectric.setupContentProvider(TypeProbe::class.java, android.provider.CalendarContract.AUTHORITY)
        val pm = shadowOf(app.packageManager)
        pm.addResolveInfoForIntent(Intent(Intent.ACTION_PICK).setDataAndType(android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI, android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE),
            ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "contacts"; name = "contacts.Pick" } })
        pm.addResolveInfoForIntent(Intent(Intent.ACTION_INSERT).setDataAndType(android.provider.CalendarContract.Events.CONTENT_URI, "vnd.android.cursor.dir/event"),
            ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "calendar"; name = "calendar.Edit" } })
        assertTrue(registry.supported(ActionCatalog.find("pick_contact")!!))
        assertTrue(registry.supported(ActionCatalog.find("create_calendar_event")!!))
        assertEquals("no provider was asked", 0, TypeProbe.calls.get())
        // Robolectric never asks a provider for a type; on a device an intent without one does.
        assertNotNull(AndroidToolRegistry.contactPicker.type)
        assertNotNull(AndroidToolRegistry.calendarEditor.type)
    }

    class TypeProbe : android.content.ContentProvider() {
        companion object { val calls = java.util.concurrent.atomic.AtomicInteger() }
        override fun onCreate() = true
        override fun getType(uri: Uri): String? { calls.incrementAndGet(); throw SecurityException("Permission Denial") }
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
        override fun insert(uri: Uri, values: android.content.ContentValues?) = null
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
        override fun update(uri: Uri, values: android.content.ContentValues?, s: String?, a: Array<out String>?) = 0
    }
}
