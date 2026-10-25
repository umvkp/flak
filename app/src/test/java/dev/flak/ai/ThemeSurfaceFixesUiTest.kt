package dev.flak.ai

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.github.takahirom.roborazzi.captureRoboImage
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import dev.flak.ai.ui.chat.ChatSurfaceTokens
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The user's theme report of 2026-10-16 on the real screen: a reply written on the page must never lose letters to its
 * surface's corner (on every width and a large font; found in FlaK Graphite, removed on 2026-10-25, checked in Mint since), and
 * the drawer's icons have one colour in Mint (and every theme). Screenshots of
 * both themes: build/theme-fixes/ (record with -Proborazzi.test.record=true).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemeSurfaceFixesUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    private var scenario: ActivityScenario<MainActivity>? = null
    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        runBlocking { session.awaitRestored(); session.open(null); Fixtures.seedProvider(dao, prefs); prefs.set("notificationsAsked", "true"); prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME) }
    }
    @After fun tearDown() {
        scenario?.close()
        runBlocking { listOf("theme", "palette", "notificationsAsked", "whatsNewSeen", "currentConversation").forEach { prefs.set(it, "") } }
        AppLanguageSettings.set(app, AppLanguage.SYSTEM)
    }

    private fun idle() { repeat(6) { shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(60)); compose.waitForIdle() } }

    private fun open(palette: String) {
        runBlocking {
            prefs.set("theme", "Dark"); prefs.set("palette", palette)
            val c = Conversation(title = "Огляд")
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Привіт! Розкажи коротко про Київ і його історію", created = 1000))
            dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", created = 1001, model = "google/gemini-3.8-flash", provider = "openrouter",
                text = "Київ — одне з найдавніших міст Східної Європи.\n\n**Його історія** охоплює понад тисячу років: Русь, козацтво, незалежність.\n\n- Заснування\n- Хрещення Русі\n- Сучасність"))
            dao.save(Message(conversationId = c.id, role = "user", text = "Намалюй кота", created = 1002))
            dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", created = 1003, text = "",
                meta = JSONObject().put("mode", "image").put("imageModel", "bytedance-seed/seedream-4.5").put("imageProvider", "openrouter")
                    .put("imageFailure", JSONObject().put("kind", "ProviderError").put("imageKind", "CONTENT_POLICY").put("message", "Провайдер відхилив запит")).toString()))
            session.open(c.id)
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { idle(); compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithTag("user-bubble", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("chat-list").performScrollToIndex(3)
        idle()
    }

    /** The window's pixels (captureToImage waits for a redraw Robolectric never reports). */
    private fun screen(): android.graphics.Bitmap {
        var bitmap: android.graphics.Bitmap? = null
        scenario!!.onActivity { a ->
            val root = a.window.decorView
            bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888).also { root.draw(android.graphics.Canvas(it)) }
        }
        return bitmap!!
    }

    private fun lum(p: Int) = (0.2126 * android.graphics.Color.red(p) + 0.7152 * android.graphics.Color.green(p) + 0.0722 * android.graphics.Color.blue(p))

    /** The first line of the reply is drawn from its very first letter: text pixels at the reply's left edge, top line. */
    private fun assertFirstLetterWhole(label: String) {
        // The thread's start in view, so the reply's first line is on screen: at 18 sp (2026-10-25) the reply is taller, and at
        // the end of the thread a narrow phone showed its second line at the top.
        compose.onNodeWithTag("chat-list").performScrollToIndex(0)
        idle()
        val reply = compose.onAllNodesWithTag("assistant-bubble", useUnmergedTree = true).fetchSemanticsNodes().minBy { it.boundsInRoot.top }.boundsInWindow
        val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
        val bitmap = screen()
        val x0 = reply.left.toInt(); val y0 = reply.top.toInt()
        // The area a 22dp rounded corner cuts away (2.5dp from the edge), down the first line: «К»'s stem sits in it. The first
        // line is the page's text line (ChatSurfaceTokens.proseStyle, 17 sp × 24/17), scaled by the user's font size.
        val fontScale = compose.onRoot().fetchSemanticsNode().layoutInfo.density.fontScale
        val band = (2.5f * density).toInt(); val rows = (16f * ChatSurfaceTokens.PAGE_TEXT_SCALE * ChatSurfaceTokens.PAGE_LINE_RATIO * fontScale * density).toInt()
        var text = 0
        for (x in x0 until (x0 + band).coerceAtMost(bitmap.width)) for (y in y0 until (y0 + rows).coerceAtMost(bitmap.height))
            if (lum(bitmap.getPixel(x, y)) > 150) text++
        // The reply's first line as drawn, for the eye: build/theme-fixes/first-letter-<label>.png.
        runCatching {
            val w = (120 * density).toInt().coerceAtMost(bitmap.width - x0); val h = (40 * density).toInt().coerceAtMost(bitmap.height - y0)
            java.io.File("build/theme-fixes").mkdirs()
            java.io.FileOutputStream("build/theme-fixes/first-letter-${label.replace(Regex("[^0-9a-z.]"), "_")}.png").use {
                android.graphics.Bitmap.createBitmap(bitmap, (x0 - (8 * density).toInt()).coerceAtLeast(0), y0, w, h).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        // The 22dp corner cut the «К» away from this band (856d156, 2026-10-16). Compose text (the default since 2026-10-19) draws
        // the stem a pixel further in at ×1.3 and leaves 18 bright px of it here, the letter whole (first-letter-411dp__1.3.png).
        assertTrue("$label: the reply's first letter is whole at its left edge ($text bright px in ${band}x$rows)", text >= 15)
    }

    @Test fun aReplyOnThePageKeepsItsFirstLetter() {
        open("Mint")
        assertFirstLetterWhole("411dp")
    }

    @Config(qualifiers = "uk-w320dp-h700dp-xhdpi")
    @Test fun aReplyOnThePageKeepsItsFirstLetterOnANarrowPhone() { open("Mint"); assertFirstLetterWhole("320dp") }

    @Config(qualifiers = "uk-w600dp-h960dp-xhdpi")
    @Test fun aReplyOnThePageKeepsItsFirstLetterOnATablet() { open("Mint"); assertFirstLetterWhole("600dp") }

    @Test fun aReplyOnThePageKeepsItsFirstLetterAtALargeFont() {
        RuntimeEnvironment.setFontScale(1.3f)
        try { open("Mint"); assertFirstLetterWhole("411dp ×1.3") } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    /**
     * The user, 2026-10-25 (Pixel 10, the composer with nothing typed): «зроби кнопку відправки теж в акцентному кольорі». In an
     * accent theme (Sea Green, the user's #20B2AA) the send disc is the accent with nothing to send too (dimmed, never a disabled
     * button's grey), and the user's bubble is the accent's deep shade.
     */
    @Test fun anAccentThemeDrawsTheSendButtonAndTheUsersBubbleInItsAccent() {
        open("SeaGreen")
        val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
        val bitmap = screen()
        compose.onRoot().captureRoboImage("build/theme-fixes/sea-green-chat.png")
        val send = compose.onNodeWithContentDescription("Надіслати", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        // Inside the disc, beside its glyph.
        val disc = bitmap.getPixel((send.center.x - 11 * density).toInt(), send.center.y.toInt())
        val r = android.graphics.Color.red(disc); val g = android.graphics.Color.green(disc); val b = android.graphics.Color.blue(disc)
        assertTrue("the idle send disc is the sea green accent, not grey: ${Integer.toHexString(disc)}", g - r > 40 && b - r > 40)
        val bubble = compose.onAllNodesWithTag("user-bubble", useUnmergedTree = true).fetchSemanticsNodes().first().boundsInWindow
        val shade = bitmap.getPixel((bubble.left + 4 * density).toInt(), bubble.center.y.toInt())
        assertEquals("the user's bubble is the accent's deep shade", 0xFF04403D.toInt(), shade)
    }

    /** The colour an icon is drawn with: the brightest pixel left of its row's label. */
    private fun iconColour(bitmap: android.graphics.Bitmap, label: String): Int {
        val text: Rect = compose.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInWindow
        var best = 0; var bestLum = -1.0
        for (x in (text.left - 60 * 3).toInt().coerceAtLeast(0) until (text.left - 4).toInt()) for (y in text.top.toInt() until text.bottom.toInt()) {
            val p = bitmap.getPixel(x, y)
            if (lum(p) > bestLum) { bestLum = lum(p); best = p }
        }
        return best
    }

    @Test fun mintsDrawerIconsHaveOneColour() {
        open("Mint")
        compose.onRoot().captureRoboImage("build/theme-fixes/mint-chat.png")
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        idle()
        compose.onRoot().captureRoboImage("build/theme-fixes/mint-drawer.png")
        val bitmap = screen()
        val colours = listOf("Зображення", "Персонажі", "Огляд").associateWith { iconColour(bitmap, it) }
        val reference = colours.getValue("Зображення")
        colours.forEach { (label, c) ->
            val d = listOf(android.graphics.Color.red(c) - android.graphics.Color.red(reference), android.graphics.Color.green(c) - android.graphics.Color.green(reference),
                android.graphics.Color.blue(c) - android.graphics.Color.blue(reference)).maxOf { kotlin.math.abs(it) }
            assertTrue("«$label»'s icon has the drawer's one colour: ${Integer.toHexString(c)} vs ${Integer.toHexString(reference)}", d <= 24)
        }
    }
}
