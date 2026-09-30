package dev.flak.ai

import android.content.ClipboardManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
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
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.compactChatActions
import dev.flak.ai.ui.models.ModelIdentity
import dev.flak.ai.ui.models.ModelNames
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Long model names/ids: every place that names a model shows the whole id (wrapping), keeps
 * near-identical ids distinguishable by their suffixes, never overflows the window and offers the
 * full identity (provider, display name, exact id + copy) where a name cannot fit. Checked on
 * narrow (320 dp) and wide (430 dp) phone windows and at large font scales (Robolectric layout
 * with native text measurement; not a real device).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w320dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModelNameUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session

    private var scenario: ActivityScenario<MainActivity>? = null

    private companion object {
        /** Real OpenRouter fixture entry ("DeepSeek: DeepSeek V4 Flash Vision Exp"). */
        const val EXP = "deepseek/deepseek-v4-flash-vision-exp"
        const val PREVIEW = "deepseek/deepseek-v4-flash-vision-preview"
        const val LONG = "provider/very-long-model-name-with-version-2026-experimental-vision-thinking"
        const val LONG_SIBLING = "provider/very-long-model-name-with-version-2026-experimental-vision-preview"
        const val LONG_PROVIDER = "Self-hosted inference gateway (Kyiv office, LAN)"
    }

    @Before
    fun setUp() {
        // Robolectric keeps a changed font scale for the following tests of the class.
        RuntimeEnvironment.setFontScale(1f)
        hilt.inject()
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext(), Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        runBlocking {
            listOf("theme", "currentConversation", "web", "reasoning", "displayName", "imageDraft").forEach { prefs.set(it, "") }
            prefs.set("theme", "Light")
            prefs.set("notificationsAsked", "true")
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
    }

    private fun chatModel(id: String, name: String?) =
        JSONObject().put("id", id).apply { if (name != null) put("name", name) }.put("_api", "chat")
            .put("architecture", JSONObject().put("input_modalities", JSONArray().put("text").put("image")).put("output_modalities", JSONArray().put("text")))

    /** OpenRouter fixture catalog + a near-identical DeepSeek sibling + a provider with long, unnamed ids. */
    private fun seed(textModel: String = "or|$EXP") =
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            dao.saveModels(listOf(chatModel(PREVIEW, "DeepSeek: DeepSeek V4 Flash Vision Preview").let { ModelEntity("or", PREVIEW, it.getString("name"), it.toString()) }))
            // A non-local host, so the provider line is exactly the provider's name.
            dao.save(ProviderEntity(id = "gw", name = LONG_PROVIDER, baseUrl = TestServer.namedBaseUrl()))
            dao.saveModels(listOf(LONG, LONG_SIBLING).map { ModelEntity("gw", it, it, chatModel(it, null).toString()) })
            prefs.set("textModel", textModel)
        }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForIdle()
    }

    /** The whole screen, sheets and menus included (they are separate windows). */
    @OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
    private fun shot(name: String) {
        compose.waitForIdle()
        com.github.takahirom.roborazzi.captureScreenRoboImage("build/screens/$name.png")
    }

    private fun waitFor(timeout: Long = 8000, condition: () -> Boolean) =
        compose.waitUntil(timeout) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            condition()
        }

    private val metrics
        get() = ApplicationProvider.getApplicationContext<android.content.Context>().resources.displayMetrics

    private fun dp(px: Float) = px / metrics.density

    private fun layoutOf(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    private fun within(scope: String) = hasTestTag(scope) or hasAnyAncestor(hasTestTag(scope))

    /** [text] is shown whole in [scope] (no ellipsis, nothing clipped) and inside the window. */
    private fun assertFullyShown(text: String, scope: String) {
        val matcher = hasText(text) and within(scope)
        // A lazy list composes only the rows in view (few of them at large font sizes).
        if (scope == "model-list") compose.onNodeWithTag(scope).performScrollToNode(hasText(text))
        waitFor { compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val nodes = compose.onAllNodes(matcher, useUnmergedTree = true)
        repeat(nodes.fetchSemanticsNodes().size) { i ->
            val node = nodes[i]
            node.assertIsDisplayed()
            val layout = layoutOf(node)
            println("SHOWN «$text» in $scope: lines=${layout.lineCount} width=${dp(layout.size.width.toFloat())}dp ${(0 until layout.lineCount).map { layout.layoutInput.text.text.substring(layout.getLineStart(it), layout.getLineEnd(it)).replace("​", "") }}")
            // (TextLayoutResult.hasVisualOverflow is not used: through the semantics action it also
            // reports a single line narrower than its constraints as "overflowing" the width.)
            assertFalse("«$text» needs more lines than it may use", layout.multiParagraph.didExceedMaxLines)
            assertFalse("«$text» is cut vertically", layout.didOverflowHeight)
            val drawn = layout.layoutInput.text.text
            assertEquals("«$text» is laid out to its last character", drawn.length, layout.getLineEnd(layout.lineCount - 1))
            // Ids are drawn with invisible break opportunities between their parts, nothing else.
            assertEquals("«$text» is not shortened", text, drawn.replace("​", ""))
            (0 until layout.lineCount).forEach { assertFalse("«$text» line $it ellipsized", layout.isLineEllipsized(it)) }
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue("«$text» overflows the window: $bounds", bounds.left >= -0.5f && bounds.right <= metrics.widthPixels + 0.5f)
        }
    }

    /** Every node of [root] (unmerged) lies within the window horizontally. */
    private fun assertNoHorizontalOverflow(tag: String) {
        val nodes = compose.onAllNodes(hasAnyAncestor(hasTestTag(tag)) or hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(nodes.isNotEmpty())
        nodes.forEach { n: SemanticsNode ->
            val b = n.boundsInRoot
            assertTrue("node ${n.config} overflows: $b (window ${metrics.widthPixels})", b.left >= -0.5f && b.right <= metrics.widthPixels + 0.5f)
        }
    }

    private fun openPicker() {
        compose.onNodeWithContentDescription("Змінити модель").performClick()
        waitFor { compose.onAllNodesWithTag("model-list").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun search(query: String) {
        compose.onNodeWithTag("model-search").performTextClearance()
        compose.onNodeWithTag("model-search").performTextInput(query)
        compose.waitForIdle()
    }

    private fun checkPicker(prefix: String) {
        openPicker()
        search("v4-flash-vision")
        // Near-identical ids differ only at the end: both are shown whole, under their own names.
        assertFullyShown(EXP, "model-list")
        assertFullyShown(PREVIEW, "model-list")
        assertFullyShown("DeepSeek: DeepSeek V4 Flash Vision Exp", "model-list")
        assertFullyShown("DeepSeek: DeepSeek V4 Flash Vision Preview", "model-list")
        assertNoHorizontalOverflow("model-list")
        shot("${prefix}_picker_similar")
        // Models without a display name: the exact id is the title, whole; long provider name wraps.
        search("very-long-model")
        assertFullyShown(LONG, "model-list")
        assertFullyShown(LONG_SIBLING, "model-list")
        assertFullyShown(LONG_PROVIDER, "model-list")
        assertNoHorizontalOverflow("model-list")
        shot("${prefix}_picker_long_ids")
    }

    private fun checkHeader(expected: String, maxHeightDp: Float) {
        waitFor { compose.onAllNodes(hasTestTag("chat-header-model") and hasText(expected), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val header = compose.onNodeWithTag("chat-header").fetchSemanticsNode().boundsInRoot
        val selector = compose.onNodeWithTag("chat-header-selector").fetchSemanticsNode().boundsInRoot
        println("HEADER ${dp(header.width)}x${dp(header.height)} selector ${dp(selector.width)}x${dp(selector.height)} fontScale=${metrics.scaledDensity / metrics.density}")
        assertTrue("header height ${dp(header.height)} dp", dp(header.height) <= maxHeightDp)
        assertTrue("selector is not clipped by the bar", selector.top >= header.top - 0.5f && selector.bottom <= header.bottom + 0.5f)
        assertNoHorizontalOverflow("chat-header")
        val subtitleNode = compose.onNodeWithTag("chat-header-model", useUnmergedTree = true)
        val subtitle = layoutOf(subtitleNode)
        assertTrue("subtitle ≤ 2 lines", subtitle.lineCount <= 2)
        // Both subtitle lines fit inside the selector, which fits inside the bar (nothing clipped).
        // (An extreme id may end in an ellipsis after two lines; the lines themselves are never clipped.)
        assertTrue("subtitle lines are clipped", subtitle.size.height >= subtitle.multiParagraph.height - 0.5f)
        val sub = subtitleNode.fetchSemanticsNode().boundsInRoot
        println("HEADER subtitle ${dp(sub.width)}x${dp(sub.height)} lines=${subtitle.lineCount} top=${dp(sub.top - selector.top)} bottom=${dp(selector.bottom - sub.bottom)}")
        assertTrue("subtitle inside the selector: $sub vs $selector", sub.top >= selector.top - 0.5f && sub.bottom <= selector.bottom + 0.5f)
    }

    private fun checkIdentitySheet(id: String) {
        waitFor { compose.onAllNodesWithTag("model-identity-sheet").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("model-identity-id", useUnmergedTree = true).assertTextEquals(id)
        assertFullyShown(id, "model-identity-sheet")
        compose.onNodeWithText("Копіювати ID моделі").performClick()
        compose.onNodeWithText("ID скопійовано").assertIsDisplayed()
        val clipboard = ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(ClipboardManager::class.java)
        assertEquals(id, clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun narrowPickerShowsWholeIdsOfSimilarModels() {
        seed()
        launch()
        checkPicker("m320")
    }

    /**
     * "Не вибрано" is its own selectable row with its own checkmark, not just the header's reset
     * button — so exactly one row is ever checked, including when nothing is chosen (clean install).
     */
    private fun openModelsSettingsPicker(slotLabel: String) {
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        compose.onNodeWithContentDescription("Налаштування").performClick()
        compose.onNodeWithText("Моделі").performClick()
        reopenModelPicker(slotLabel)
    }

    /** Picking a model dismisses only the sheet: the "Моделі" settings screen underneath stays open. */
    private fun reopenModelPicker(slotLabel: String) {
        compose.onAllNodesWithText(slotLabel).onFirst().performClick()
        waitFor { compose.onAllNodesWithTag("model-list").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun noneRowCarriesTheCheckmarkUntilAModelIsPickedThenMovesItThere() {
        seed(textModel = "")
        launch()
        openModelsSettingsPicker("Текст")
        waitFor { compose.onAllNodesWithTag("model-row-none").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("exactly one active selection: None, on a clean install", 1, compose.onAllNodesWithContentDescription("Вибрано", useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNode(hasTestTag("model-row-none") and hasAnyDescendant(hasContentDescription("Вибрано")), useUnmergedTree = true).assertExists()
        search("v4-flash-vision")
        compose.onAllNodesWithTag("model-row").onFirst().performClick()
        waitFor { runBlocking { prefs.values.first()["textModel"] }?.isNotBlank() == true }
        reopenModelPicker("Текст")
        // What must never happen once a real model is picked is None still showing the checkmark.
        compose.onNode(hasTestTag("model-row-none") and hasAnyDescendant(hasContentDescription("Вибрано")), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w430dp-h932dp-xxhdpi")
    fun widePickerShowsWholeIdsOfSimilarModels() {
        seed()
        launch()
        checkPicker("m430")
    }

    @Test
    fun narrowPickerAtDoubleFontScaleStillShowsWholeIds() {
        RuntimeEnvironment.setFontScale(2.0f)
        seed()
        launch()
        checkPicker("m320_font200")
    }

    @Test
    fun narrowHeaderGivesTheModelTheWidthAndOpensItsIdentity() {
        seed()
        launch()
        // 320 dp: "Новий чат" moves into the menu so the model name gets the bar's width.
        assertTrue(compose.onAllNodesWithContentDescription("Новий чат").fetchSemanticsNodes().isEmpty())
        // The provider's display name (38 characters) fits whole in the two-line subtitle.
        assertFullyShown("DeepSeek: DeepSeek V4 Flash Vision Exp", "chat-header")
        checkHeader("DeepSeek: DeepSeek V4 Flash Vision Exp", maxHeightDp = 64.5f)
        shot("m320_header_display_name")
        // "Новий чат" is one tap away in the menu, next to "Деталі моделі".
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        compose.onNode(hasText("Новий чат") and hasAnyAncestor(isPopup())).assertIsDisplayed()
        compose.onNode(hasText("Деталі моделі") and hasAnyAncestor(isPopup())).performClick()
        // Provider, display name, exact id and a copy action.
        seenText("OpenRouter")
        assertFullyShown("DeepSeek: DeepSeek V4 Flash Vision Exp", "model-identity-sheet")
        checkIdentitySheet(EXP)
        shot("m320_header_identity_sheet")
    }

    @Test
    fun narrowHeaderWithAnUnnamedVeryLongIdStaysBounded() {
        seed(textModel = "gw|$LONG")
        launch()
        checkHeader(LONG, maxHeightDp = 64.5f)
        shot("m320_header_long_id")
        // Long press on the selector (a labelled accessibility action) → the full identity.
        val longClick = compose.onNodeWithTag("chat-header-selector").fetchSemanticsNode().config[SemanticsActions.OnLongClick]
        assertEquals("Деталі моделі", longClick.label)
        compose.onNodeWithTag("chat-header-selector").performTouchInput { longClick() }
        seenText(LONG_PROVIDER)
        seenText("Провайдер не публікує назву")
        checkIdentitySheet(LONG)
    }

    @Test
    fun narrowHeaderAtDoubleFontScaleStaysBounded() {
        RuntimeEnvironment.setFontScale(2.0f)
        seed(textModel = "gw|$LONG")
        launch()
        // Grows with the font (two subtitle lines), never with the name; nothing leaves the window.
        checkHeader(LONG, maxHeightDp = 120f)
        shot("m320_font200_header_long_id")
    }

    @Test
    @Config(qualifiers = "w430dp-h932dp-xxhdpi")
    fun wideHeaderKeepsNewChatAndShowsTheWholeName() {
        seed()
        launch()
        compose.onNodeWithContentDescription("Новий чат").assertIsDisplayed()
        assertFullyShown("DeepSeek: DeepSeek V4 Flash Vision Exp", "chat-header")
        checkHeader("DeepSeek: DeepSeek V4 Flash Vision Exp", maxHeightDp = 64.5f)
        shot("m430_header_display_name")
    }

    @Test
    @Config(qualifiers = "w430dp-h932dp-xxhdpi")
    fun wideHeaderAt130FontScaleStaysBounded() {
        RuntimeEnvironment.setFontScale(1.3f)
        seed(textModel = "gw|$LONG")
        launch()
        checkHeader(LONG, maxHeightDp = 84f)
        shot("m430_font130_header_long_id")
    }

    private fun seenText(text: String) {
        waitFor { compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun messageHeaderNamesTheModelAndATapShowsTheExactId() {
        seed()
        runBlocking {
            val c = Conversation(id = "m", title = "Моделі")
            dao.save(c)
            val t = System.currentTimeMillis() - 60_000
            dao.save(Message(conversationId = c.id, role = "user", text = "Привіт", created = t))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь з каталожної моделі.", model = EXP, provider = "OpenRouter", created = t + 1000))
            dao.save(Message(conversationId = c.id, role = "user", text = "Ще раз", created = t + 2000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь моделі без назви.", model = LONG, provider = LONG_PROVIDER, created = t + 3000))
            session.open(c.id)
        }
        launch()
        waitFor { compose.onAllNodesWithTag("message-model", useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
        // Catalog display name (not a chopped id), whole.
        compose.onNodeWithTag("chat-list").performScrollToNode(hasText("DeepSeek: DeepSeek V4 Flash Vision Exp"))
        assertFullyShown("DeepSeek: DeepSeek V4 Flash Vision Exp", "message-model")
        // An unnamed model: the exact id (not its last segment), on at most two lines, inside the window.
        compose.onNodeWithTag("chat-list").performScrollToNode(hasText(LONG))
        val longLabel = compose.onNode(hasText(LONG) and hasTestTag("message-model"), useUnmergedTree = true)
        val layout = layoutOf(longLabel)
        println("MESSAGE long id lines=${layout.lineCount} overflow=${layout.hasVisualOverflow}")
        assertTrue("message header stays short", layout.lineCount <= 2)
        assertTrue(longLabel.fetchSemanticsNode().boundsInRoot.right <= metrics.widthPixels + 0.5f)
        assertTrue(compose.onAllNodesWithText(LONG.substringAfterLast('/'), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        shot("m320_message_headers")
        longLabel.performClick()
        seenText(LONG_PROVIDER)
        checkIdentitySheet(LONG)
        shot("m320_message_identity_sheet")
    }

    @Test
    fun identityKeepsNameProviderAndExactIdApart() {
        seed()
        val catalog = runBlocking { dao.catalog("or") + dao.catalog("gw") }.map { CatalogEntry(it, ModelInfo.parse(it.raw, it.image), if (it.providerId == "gw") LONG_PROVIDER else "OpenRouter") }
        val names = ModelNames.of(catalog)
        assertEquals(ModelIdentity("OpenRouter", EXP, "DeepSeek: DeepSeek V4 Flash Vision Exp"), names.identity("OpenRouter", EXP))
        // Unknown to the catalog, or published without a name: the exact id, never a shortened one.
        assertEquals(LONG, names.identity(LONG_PROVIDER, LONG).title)
        assertEquals("vendor/unknown-model-x", names.identity("X", "vendor/unknown-model-x").title)
        assertFalse(names.identity(LONG_PROVIDER, LONG).hasDisplayName)
        // Drawn ids only gain invisible break opportunities after separators.
        assertEquals(LONG, dev.flak.ai.ui.models.breakableId(LONG).replace("\u200B", ""))
        assertEquals("provider/\u200Bvery-\u200Blong", dev.flak.ai.ui.models.breakableId("provider/very-long"))
        // Narrow or large-font windows move "Новий чат" into the menu; ordinary phones keep it.
        assertTrue(compactChatActions(320f, 1f))
        assertTrue(compactChatActions(411f, 1.3f))
        assertFalse(compactChatActions(360f, 1f))
        assertFalse(compactChatActions(430f, 1.2f))
    }
}
