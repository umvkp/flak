package dev.flak.ai

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.android.ActivityBridge
import dev.flak.ai.domain.android.ConfirmationGate
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * ACT-01 (the user, 2026-10-21: «Персонаж не усвідомлює, що має доступ до камери, і відмовляється фотографувати користувача»;
 * «перевір всі можливості взаємодії з інструментами телефону»). A photo the user takes when the model asks (take_photo) is the
 * user's and the model sees it in the same step. Before, it was put on the reply — in a character chat, her own photo to every
 * reader of the chat — and the model was told only «Photo taken and attached to the chat»: it never saw it, and an agent that
 * captured the screen to look at it worked blind.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class DeviceMediaTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var bridge: ActivityBridge
    @Inject lateinit var gate: ConfirmationGate
    @Inject lateinit var executor: dev.flak.ai.domain.android.AndroidActionExecutor
    @Inject lateinit var visibility: dev.flak.ai.domain.background.AppVisibility

    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun jpeg(): ByteArray = ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(6, 4, android.graphics.Bitmap.Config.RGB_565).compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
    }.toByteArray()

    @Before fun setUp() {
        hilt.inject()
        bridge.windowlessStarts = true
        TestServer.reset()
        TestServer.semanticFixture = true
        runBlocking { prefs.set("androidActions", "true") }
        val pm = shadowOf(app.packageManager)
        pm.setSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY, true)
        pm.addResolveInfoForIntent(Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE), ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "camera"; name = "camera.Main" } })
        gate.autoAnswer = true
        forgetFileProviderRoots()
        // The system camera: the user takes the photo into the file FlaK gave it.
        bridge.answer = { contract, input ->
            if (contract is ActivityResultContracts.TakePicture) { File(app.filesDir, "media/${(input as Uri).lastPathSegment}").writeBytes(jpeg()); true } else null
        }
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                body.contains("You maintain long-term memory") || !body.contains("\"stream\":true") ->
                    okhttp3.mockwebserver.MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
                        JSONObject().put("role", "assistant").put("content", "{\"memories\":[]}")))).toString())
                body.contains("\"role\":\"tool\"") -> TestServer.sse(Fixtures.chunk("Ох, який ти гарний."), Fixtures.finish(), "[DONE]")
                else -> TestServer.sse(
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                        JSONObject().put("index", 0).put("id", "call_cam").put("function", JSONObject().put("name", "take_photo").put("arguments", "{\"purpose\":\"побачити тебе\"}"))))))).toString(),
                    Fixtures.finish("tool_calls"), "[DONE]")
            }
        }
    }

    /** Robolectric's FileProvider keeps the roots of the first data directory it saw: each test of the suite has its own (project docs, rc.14). */
    private fun forgetFileProviderRoots() = runCatching {
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() }
    }

    @After fun tearDown() { gate.autoAnswer = null; bridge.answer = null; bridge.windowlessStarts = false; forgetFileProviderRoots() }

    /** One test: Robolectric's FileProvider keeps the roots of the first data directory it saw (project docs, rc.14). */
    @Test fun aPhotoTheUserTakesIsTheirsAndTheModelSeesItWhenItCan() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs)
        val sees = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        val blind = ModelEntity(provider.id, "test/text-only", "Text only", JSONObject().put("id", "test/text-only").put("name", "Text only")
            .put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("text")))
            .put("supported_parameters", JSONArray().put("tools")).put("_api", "chat").toString(), false)
        dao.saveModels(listOf(blind))
        val character1 = Character(id = "cam", name = "Character 1", memoryMode = "OFF", autonomyConfig = JSONObject().put("androidTools", JSONArray().put("CAMERA")).toString())
        characters.save(character1)

        suspend fun turn(model: ModelEntity): Pair<String, Conversation> {
            val c = Conversation.character(character1).also { dao.save(it) }
            dao.save(Message(conversationId = c.id, role = "user", text = "Хочу, щоб ти мене зараз побачила"))
            val before = bodies.size
            withTimeout(20_000) { engine.generate(c, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } }
            val sent = bodies.drop(before)
            return (sent.lastOrNull { it.contains("\"role\":\"tool\"") } ?: throw AssertionError("no tool step; requests: " + sent.joinToString("\n---\n") { it.take(300) } +
                "\nrows: " + dao.history(c.id).joinToString { it.role + ":" + it.status + ":" + it.text.take(120) + ":" + it.diagnostics.take(200) })) to c
        }

        val (seen, chat) = turn(sees)
        assertTrue("the model sees the photo in the same step", seen.replace("\\/", "/").contains("data:image/jpeg;base64,"))
        assertTrue(seen.contains("FlaK: what the device action you called brought"))
        val rows = dao.history(chat.id)
        val user = rows.first { it.role == "user" }
        assertEquals("the photo is on the user's line", 1, JSONArray(user.images).length())
        assertEquals("never on her reply: that is her own photo to the chat", 0, JSONArray(rows.last { it.role == "assistant" }.images).length())
        assertEquals("Ох, який ти гарний.", rows.last { it.role == "assistant" }.text)

        val (unseen, _) = turn(blind)
        assertFalse("a model that cannot see images gets no picture", unseen.replace("\\/", "/").contains("data:image/jpeg;base64,"))
        assertTrue("and is told so", unseen.contains("cannot see images"))
    }

    /**
     * ACT-02: a character whose camera is off is told so, and where the user turns it on; one whose camera is on is not. ACT-04
     * (Pixel 10, 7.0.4, 18:09, Character 1: «Сюрприз де?» → «Камера в мене зараз вимкнена, тож мусиш уявити все сам»): it is the
     * user's phone camera and seeing the user through it, never «you cannot take a photo».
     */
    /** BGA-04 (audit 9.5.0): the camera wrote the photo, but its answer was lost with a window recreated by a rotation — the photo stays. */
    @Test fun aPhotoWhoseAnswerWasLostWithTheWindowIsKept() = runBlocking {
        bridge.answer = { contract, input ->
            if (contract is ActivityResultContracts.TakePicture) { File(app.filesDir, "media/${(input as Uri).lastPathSegment}").writeBytes(jpeg()); null } else null
        }
        val result = executor.execute("take_photo", "{\"purpose\":\"побачити тебе\"}", null, "FlaK")
        assertEquals(dev.flak.ai.domain.android.ActionStatus.SUCCESS, result.status)
        assertEquals(1, result.attachments.size)
    }

    @Test fun aCharacterKnowsWhetherHerCameraIsOn() {
        fun said(groups: List<String>, assistant: Boolean = true, tools: Boolean = true) = dev.flak.ai.domain.character.CharacterCapabilities.render(
            Character(name = "Character 1", assistantMode = assistant, autonomyConfig = JSONObject().put("androidTools", JSONArray(groups)).toString()),
            dev.flak.ai.domain.WebAccess.OFF, files = false, tools = tools).orEmpty()
        val off = said(listOf("CONTACTS", "APPS"))
        assertTrue(off, off.contains("The camera of the user's phone is not open to you in this chat, so you cannot see the user through it now"))
        assertTrue(off.contains("real device actions → Camera"))
        assertTrue("her photos are not this camera", off.contains("not how photos of you are made"))
        assertFalse("never «cannot take a photo»", off.contains("take a photo"))
        assertFalse(said(listOf("CAMERA", "APPS")).contains("camera is off"))
        assertFalse("no tools, no camera: nothing to say", said(listOf("CONTACTS"), tools = false).contains("camera"))
        assertEquals("a character with nothing on keeps its request as it was", "", said(emptyList(), assistant = false))
    }

    /**
     * ACT-03: an action that opens a screen and needs no confirmation (the alarm list, a map, a picker) runs while FlaK is on
     * screen. Minimized, Android blocked the start without a word and the model was told «Alarm list opened».
     */
    @Test fun aScreenIsOpenedOnlyWhileFlakIsOnIt() = runBlocking {
        val pm = shadowOf(app.packageManager)
        pm.addResolveInfoForIntent(Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS), ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "clock"; name = "clock.Main" } })
        val activity = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        bridge.attach(activity)
        try {
            while (visibility.visible.value) visibility.stopped()
            executor.screenWaitMs = 300
            val away = executor.execute("show_alarms", "{}", null, "FlaK")
            assertEquals(dev.flak.ai.domain.android.ActionStatus.UNAVAILABLE, away.status)
            assertTrue(away.message, away.message.startsWith("Not done: FlaK was not on screen"))
            assertNull("nothing was started from the background", shadowOf(activity).nextStartedActivity)
            visibility.started()
            val back = executor.execute("show_alarms", "{}", null, "FlaK")
            assertEquals(dev.flak.ai.domain.android.ActionStatus.OPENED_UI, back.status)
            assertNotNull(shadowOf(activity).nextStartedActivity)
        } finally {
            bridge.detach(activity)
            executor.screenWaitMs = dev.flak.ai.domain.android.SCREEN_WAIT_MS
        }
    }
}
