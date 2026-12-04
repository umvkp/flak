package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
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
import dev.flak.ai.domain.character.snapshot
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.composeProseTexts
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var notices: Notices
    @Inject lateinit var engine: dev.flak.ai.domain.ChatEngine
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var referenceStore: dev.flak.ai.domain.character.CharacterReferenceStore
    @Inject lateinit var visualEngine: dev.flak.ai.domain.visual.VisualEngine
    @Inject lateinit var visual: VisualDao
    private val posted = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val noticeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            ApplicationProvider.getApplicationContext(),
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        TestServer.reset()
        TestServer.semanticFixture = true
        engine.networkRetryDelays = emptyList()
        engine.rateLimitRetryDelays = listOf(50L)
        noticeScope.launch { notices.events.collect { posted += it.text + " | " + it.details.take(300) } }
        runBlocking {
            session.awaitRestored()
            session.open(null)
            listOf("theme", "currentConversation", "web", "reasoning", "displayName", "imageDraft", dev.flak.ai.domain.visual.ImagePresetState.KEY).forEach { prefs.set(it, "") }
            // Preferences survive Robolectric Activity scenarios within this class. A module
            // gate test must not disable media for the next, unrelated UI test.
            prefs.set("moduleAudio", "true")
            prefs.set("modulePhoto", "true")
            prefs.set("moduleVideo", "true")
            prefs.set("theme", "Light")
            prefs.set("palette", "Default")
            // The contextual notification offer has its own test; elsewhere it would cover content.
            prefs.set("notificationsAsked", "true")
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        noticeScope.cancel()
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForIdle()
        // MainActivity shows nothing until the app-lock setting is read from DataStore (IO); idle
        // Compose does not wait for that read, so a loaded CI runner reached the screen before it.
        waitFor(15_000) { compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() &&
                // …and the app is on screen: a laid-out root with content (an empty 0×0 root also has no app-starting).
                compose.onAllNodes(isRoot()).fetchSemanticsNodes().any { it.children.isNotEmpty() && it.size.height > 0 } }
        compose.waitForIdle()
        // Diagnostics only: CI intermittently found launch-time controls in the unmerged tree but
        // not in the merged (TalkBack) one. Print both trees when that happens; nothing is waited for.
        val merged = compose.onAllNodesWithContentDescription("Повідомлення").fetchSemanticsNodes().size
        val unmerged = compose.onAllNodesWithContentDescription("Повідомлення", useUnmergedTree = true).fetchSemanticsNodes().size
        if (merged == 0) dumpTrees("'Повідомлення' after launch (unmerged: $unmerged)")
    }

    private fun dumpTrees(label: String) {
        println("clickDesc($label) merged tree:\n" + runCatching { compose.onAllNodes(isRoot()).printToString() }.getOrElse { it.toString() })
        println("clickDesc($label) unmerged tree:\n" + runCatching { compose.onAllNodes(isRoot(), useUnmergedTree = true).printToString() }.getOrElse { it.toString() })
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/screens/$name.png")
    }

    private fun waitFor(timeout: Long = 8000, condition: () -> Boolean) =
        try {
            // Robolectric's paused main looper must be pumped (and its clock advanced) so that
            // coroutine continuations and delays posted from background threads run.
            compose.waitUntil(timeout) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
                condition()
            }
        } catch (e: Throwable) {
            runBlocking {
                dao.conversations().first().forEach { c -> dao.history(c.id).forEach { m -> println("DUMP ${m.role} ${m.status} ${m.text.take(80)} ${m.diagnostics.take(300)} ${m.meta.take(300)}") } }
            }
            println("DUMP notices=$posted")
            println("DUMP requests=${TestServer.requests.map { it.path }}")
            throw e
        }

    private fun seen(text: String, substring: Boolean = false) {
        val partial = substring || text == "Міркую…"
        waitFor { compose.onAllNodesWithText(text, substring = partial).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(text, substring = partial).onFirst().assertIsDisplayed()
    }

    /** The activity's display density: bounds are in its pixels (the compose rule's own density can differ). */
    private fun screenDensity() = ApplicationProvider.getApplicationContext<android.content.Context>().resources.displayMetrics.density

    private fun composerTop() = compose.onNodeWithTag("composer", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    /** Where the sent message (the turn's anchor, rc.32) stands on screen. */
    private fun sentTop(text: String) = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes()
        .filter { n -> n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null } == null }.first().boundsInRoot.top

    // Picks by on-screen position (the bubble closest to the composer), not composition order: the
    // list is laid out newest-message-first (reverseLayout, for a stable "scroll to the end" anchor),
    // so the semantics tree's own child order no longer matches chronological order.
    private fun lastAssistantBottom() = compose.onAllNodesWithTag("assistant-message").fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }

    private fun lastAssistant() = runBlocking {
        dao.conversations().first().flatMap { dao.history(it.id) }
            .filter { it.role == "assistant" }.maxByOrNull { it.created }
    }

    @Test
    fun landingWithoutProviderGuidesSetup() {
        launch()
        seen("Під’єднайте провайдера")
        shot("01_landing_empty")
    }

    @Test
    fun drawerShowsSectionsAndRecentChats() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            dao.save(Conversation(id = "c1", title = "Порівняння API для стрімінгу", pinned = true))
            dao.save(Conversation(id = "c2", title = "Ідеї для назви застосунку"))
            dao.save(Project(name = "Дипломна робота", icon = "📚"))
            prefs.set("displayName", "М")
        }
        launch()
        // UI-44: the main chat opens on FlaK's mark, with no greeting words (the user, 2026-10-30).
        waitFor { compose.onAllNodesWithTag("landing-mark").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Привіт, М", substring = true).assertCountEquals(0)
        shot("02_landing")
        clickDesc("Відкрити меню")
        seen("Новий чат")
        seen("Порівняння API для стрімінгу")
        seen("Проєкти")
        compose.onNodeWithText("Проєкти").performClick()
        seen("Дипломна робота")
        shot("03_drawer")
    }

    @Test
    fun drawerKeepsAllDestinationsVisibleWithoutExpansion() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        launch()
        openDrawer()
        seen("Проєкти")
        seen("Агенти")
        seen("Персонажі")
        seen("Deep Research")
        seen("Зображення")
        seen("Бібліотека")
        compose.onNodeWithText("Інше").assertDoesNotExist()
        compose.onNodeWithTag("drawer-more").assertDoesNotExist()
    }

    /** FlaK 3.0 E10: the FlaK mark stands next to the name, and chat rows share the navigation rows' height. */
    @Test
    fun drawerHeaderHasTheLogoAndRowsShareOneProportion() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            dao.save(Conversation(id = "e10", title = "Рядок чату"))
        }
        launch()
        openDrawer()
        val logo = compose.onNodeWithTag("drawer-logo").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithTag("drawer-title").fetchSemanticsNode().boundsInRoot
        assertTrue("the logo is left of the name", logo.right <= title.left)
        assertEquals("logo and name share one centre line", (logo.top + logo.bottom) / 2, (title.top + title.bottom) / 2, 2f * screenDensity())
        val chat = compose.onAllNodesWithTag("drawer-chat").onFirst().fetchSemanticsNode().size
        assertEquals("a chat row is 40dp like a navigation row", 40f, chat.height / screenDensity(), 1f)
    }

    /**
     * The user, 2026-10-23 (Pixel 10, Character 1's chat held in the drawer): «не компактне меню. Зроби так же компактно як … в самому
     * чаті». A chat's menu in the drawer has the rows of the chat's own ⋮ menu (FlakMenuItem), never Material's 48 dp rows.
     */
    @Test
    fun aChatsMenuInTheDrawerIsAsCompactAsTheChatsOwnMenu() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val c = Conversation(id = "compact-menu", title = "Character 1")
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Привіт"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Привіт!"))
            session.open(c.id)
        }
        launch()
        fun rowHeights(vararg labels: String) = labels.map { label ->
            waitFor { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithText(label).onLast().fetchSemanticsNode().size.height / screenDensity()
        }
        openDrawer()
        compose.onAllNodesWithTag("drawer-chat").onFirst().performTouchInput { longClick() }
        waitFor { compose.onAllNodesWithTag("drawer-chat-menu").fetchSemanticsNodes().isNotEmpty() }
        val drawer = rowHeights("Перейменувати", "Дублювати", "Видалити")
        shot("chat_menu_drawer")
        // Pinning closes the menu and opens nothing (test data); then the chat's own ⋮ menu.
        compose.onAllNodesWithText("Закріпити").onLast().performClick()
        waitFor { compose.onAllNodesWithTag("drawer-chat-menu").fetchSemanticsNodes().isEmpty() }
        compose.onAllNodesWithTag("drawer-chat").onFirst().performClick()
        waitFor { compose.onAllNodesWithContentDescription("Дії з чатом").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        val own = rowHeights("Перейменувати", "Видалити")
        shot("chat_menu_own")
        for ((label, height) in listOf("Перейменувати", "Дублювати", "Видалити").zip(drawer))
            assertEquals("$label: the drawer's row is the chat menu's row (${own.first()} dp), not Material's 48 dp", own.first(), height, 1f)
        assertTrue("compact: ${drawer.max()} dp", drawer.max() < 44f)
    }

    @Test
    fun darkDrawerKeepsCompactNeutralNavigationAndRecentChats() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("theme", "Dark")
            dao.save(Conversation(id = "drawer-visual", title = "Планування тесту"))
        }
        launch()
        openDrawer()
        // The name is the FLAK wordmark since the identity of 2026-10-23 (BRAND-01); TalkBack reads it as the app's name.
        waitFor { runCatching { compose.onNodeWithTag("drawer-title").assertContentDescriptionEquals(BuildConfig.DISPLAY_NAME) }.isSuccess }
        seen("Проєкти")
        seen("Планування тесту")
        shot("drawer_dark_reference")
    }

    @Test
    fun libraryTabsFollowHorizontalSwipeAndKeepSelectedTabInSync() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        launch()
        openDrawer()
        compose.onNodeWithText("Бібліотека").performClick()
        seen("Тут ще нічого немає")
        compose.onNodeWithText("Тут ще нічого немає").performTouchInput { swipeLeft() }
        waitFor { compose.onAllNodesWithText("Фото").fetchSemanticsNodes().any { it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Selected) && it.config[androidx.compose.ui.semantics.SemanticsProperties.Selected] } }
    }

    @Test
    fun attachmentSheetRestoresCompactHistoricalActions() {
        runBlocking { Fixtures.seedProvider(dao, prefs); prefs.set("theme", "Dark") }
        launch()
        clickDesc("Додати файл, фото або вміст буфера")
        listOf("Камера", "Галерея", "Файли", "Буфер").forEach(::seen)
        // The user, 2026-10-18: not a row of tiles «as in every Chinese app» — a list, each source with what it is for.
        val positions = listOf("Камера", "Галерея", "Файли", "Буфер").map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertTrue("the sources are a list, top to bottom", positions.zipWithNext().all { (a, b) -> b > a })
        listOf("Зняти фото зараз", "Фото з телефона", "Вставити скопійоване: текст або зображення").forEach(::seen)
        shot("attachment_sheet_dark")
    }

    /**
     * TalkBack reads the merged tree: the menu button is one node with its label, the Button role and
     * a click action (the icon's label is merged into it, not announced as a separate image), and the
     * message field is one labelled node that accepts text and focus.
     */
    @Test
    fun menuButtonAndMessageFieldAreSingleLabelledTalkBackNodes() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        launch()
        val menu = compose.onAllNodesWithContentDescription("Відкрити меню").fetchSemanticsNodes()
        assertEquals("one merged node carries the menu label", 1, menu.size)
        val button = menu.single().config
        assertTrue("the labelled node is the clickable one", androidx.compose.ui.semantics.SemanticsActions.OnClick in button)
        assertEquals(androidx.compose.ui.semantics.Role.Button, button.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Role) { null })
        compose.onNodeWithContentDescription("Відкрити меню").assertIsDisplayed().assertIsEnabled()
        val field = compose.onAllNodesWithContentDescription("Повідомлення").fetchSemanticsNodes()
        assertEquals("one merged node carries the field label", 1, field.size)
        assertTrue("the field accepts text", androidx.compose.ui.semantics.SemanticsActions.SetText in field.single().config)
        assertTrue("the field takes focus", androidx.compose.ui.semantics.SemanticsActions.RequestFocus in field.single().config)
        compose.onNodeWithContentDescription("Повідомлення").assertIsDisplayed()
        clickDesc("Відкрити меню")
        seen("Новий чат")
    }

    /** FlaK 3.0 E9: settings rows are compact — 56dp with a one-line description. */
    @Test
    fun settingsRowsAreCompact() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        launch()
        openDrawer()
        compose.onNodeWithContentDescription("Налаштування").performClick()
        seen("Провайдери")
        val rows = compose.onAllNodesWithTag("settings-row").fetchSemanticsNodes()
        assertTrue("settings rows are shown", rows.isNotEmpty())
        // The node's own size, not boundsInRoot: the list clips rows at its edge (a prefetched row
        // below the viewport has 0dp bounds). 56dp minimum, well under the old 72dp rows.
        rows.forEach { val h = it.size.height / screenDensity(); assertTrue("row height $h dp is 56dp..64dp (the old rows were 72dp)", h >= 55.5f && h < 64f) }
    }

    @Test
    fun darkSettingsUsesHistoricalGroupedRows() {
        runBlocking { Fixtures.seedProvider(dao, prefs); prefs.set("theme", "Dark") }
        launch()
        openDrawer()
        compose.onNodeWithContentDescription("Налаштування").performClick()
        seen("Провайдери")
        shot("settings_dark_reference")
    }

    @Test
    fun importedThemeKeepsDrawerModelPickerComposerAndAppearsInSettings() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val bytes = java.io.ByteArrayOutputStream().also { output ->
                java.util.zip.ZipOutputStream(output).use { zip ->
                    zip.putNextEntry(java.util.zip.ZipEntry("manifest.json"))
                    zip.write("""{"format":"FlaK Theme","schemaVersion":1,"id":"ui.control-theme","name":"Control Theme","version":"1","themeMode":"dark","capabilities":["icons"]}""".toByteArray())
                    zip.closeEntry()
                    zip.putNextEntry(java.util.zip.ZipEntry("icons/slots.json"))
                    zip.write("""{"send":"send","stop":"stopCircle","attach":"attachFile","menu":"menu","model":"smartToy"}""".toByteArray())
                    zip.closeEntry()
                }
            }.toByteArray()
            val themes = dev.flak.ai.data.ThemeRepository(ApplicationProvider.getApplicationContext(), prefs)
            themes.import(bytes.inputStream(), "control.flaktheme", replace = true)
            themes.select("ui.control-theme")
        }
        launch()
        compose.onNodeWithContentDescription("Додати файл, фото або вміст буфера").assertExists()
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        compose.onNodeWithText("Налаштування чату").performClick()
        compose.onNodeWithTag("chat-settings-model-picker").performClick()
        seen("Модель", substring = true)
        // The imported glyph changes presentation only; drawer and route callbacks remain FlaK-owned.
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        openDrawer()
        compose.onNodeWithContentDescription("Налаштування").performClick()
        compose.onNodeWithText("Зовнішній вигляд").performClick()
        seen("Control Theme")
        compose.onNodeWithTag("theme-row-ui.control-theme").assertExists()
        compose.onNodeWithTag("theme-row-Default").assertExists()
        compose.onNodeWithTag("theme-row-Mint").assertExists()
    }

    @Test
    fun sendingPromptStreamsLiteralTextAndStoresHistory() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val prompt = "  Поясни різницю між SSE і WebSocket\t<exact>  "
        TestServer.handler = { request ->
            if (request.path!!.endsWith("/chat/completions"))
                TestServer.sse(
                    Fixtures.chunk("**SSE** — однобічний потік від сервера.\n\n"),
                    Fixtures.chunk("| Протокол | Напрям |\n|---|---|\n| SSE | сервер → клієнт |\n| WebSocket | обидва |\n\n"),
                    Fixtures.chunk("```kotlin\nval flow = callbackFlow { }\n```"),
                    Fixtures.finish(),
                    Fixtures.usage(120, 48, 0.00031),
                    "[DONE]",
                )
            else MockResponse().setResponseCode(404)
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput(prompt)
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { runBlocking { dao.search("однобічний").isNotEmpty() } && runBlocking { dao.search("callbackFlow").any { it.status == "Completed" } } }
        val request = TestServer.requests.first { it.path!!.endsWith("/chat/completions") }
        val body = JSONObject(request.body.readUtf8())
        assertEquals("anthropic/claude-opus-5.5", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        val messages = body.getJSONArray("messages")
        assertEquals(prompt, messages.getJSONObject(messages.length() - 1).getString("content"))
        val usage = runBlocking { dao.usage().first() }
        assertEquals(1, usage.size)
        assertEquals(168, JSONObject(usage.single().raw).getInt("total_tokens"))
        // The streamed reply is on screen, not only in the database (keys are fake here; redaction is covered in ProtocolTest).
        compose.onAllNodesWithText("SSE", substring = true, useUnmergedTree = true).onFirst().assertExists()
        shot("04_chat_streamed")
    }

    @Test
    fun providerErrorIsShownWithDiagnostics() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        TestServer.handler = {
            MockResponse().setResponseCode(429).setHeader("x-request-id", "req_42").setBody("""{"error":{"message":"Rate limit exceeded: free-models-per-min","code":429}}""")
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Привіт")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { runBlocking { dao.conversations().first().firstOrNull()?.let { dao.history(it.id).any { m -> m.status == "Failed" } } == true } }
        seen("Перевищено ліміт запитів")
        // The raw provider text is in the details, not the primary text.
        assertTrue(compose.onAllNodesWithText("Rate limit exceeded: free-models-per-min", substring = true).fetchSemanticsNodes().isEmpty())
        shot("05_chat_error")
        compose.onNodeWithText("Деталі").performClick()
        seen("req_42", substring = true)
        seen("Rate limit exceeded: free-models-per-min", substring = true)
        shot("05b_chat_error_details")
    }

    @Test
    fun richConversationRendersToolsCitationsAndActions() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val c = Conversation(id = "rich", title = "Огляд ринку e-bike")
            dao.save(c)
            val t = System.currentTimeMillis() - 60_000
            dao.save(Message(conversationId = c.id, role = "user", text = "Які тренди на ринку електровелосипедів у 2026?", created = t))
            val citations =
                JSONArray()
                    .put(JSONObject().put("url", "https://example.org/report").put("title", "E-bike market report 2026").put("snippet", "Global sales grew 12%").put("retrieved", t))
                    .put(JSONObject().put("url", "https://news.example.com/batteries").put("title", "Solid-state batteries arrive").put("snippet", "First models ship").put("retrieved", t))
            dao.save(
                Message(
                    conversationId = c.id,
                    role = "assistant",
                    text = "## Головне\n\n- Продажі зросли на **12%** [1]\n- Твердотільні батареї виходять на ринок [2]\n\n> Дані станом на вересень 2026.",
                    model = "anthropic/claude-opus-5.5",
                    provider = "OpenRouter",
                    meta = JSONObject().put("citations", citations).put("usage", JSONObject().put("prompt_tokens", 900).put("completion_tokens", 210).put("cost", 0.0123)).put("ttftMs", 640).put("latencyMs", 4200).toString(),
                    created = t + 1000,
                )
            )
            dao.save(Message(conversationId = c.id, role = "tool", text = dev.flak.ai.domain.toolRecord("web_search", """{"query":"e-bike market 2026"}""", "[...]", "done"), created = t + 1500))
            session.open(c.id)
        }
        launch()
        seen("Джерела")
        // TOOL-02: the reply's tools are one folded line above it; the step opens on a tap.
        seen("Інструменти: пошук в інтернеті")
        compose.onNodeWithText("Інструменти: пошук в інтернеті").performClick()
        seen("Шукаю: e-bike market 2026")
        shot("06_chat_rich")
        compose.onNodeWithText("Джерела").performClick()
        seen("E-bike market report 2026")
        shot("07_sources_sheet")
    }

    @Test
    fun modelPickerGroupsAndSwitchesModel() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        launch()
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        compose.onNodeWithText("Налаштування чату").performClick()
        compose.onNodeWithTag("chat-settings-model-picker").performClick()
        shot("08_model_picker")
        compose.onNodeWithText("Пошук моделей і провайдерів").performTextInput("grok")
        waitFor { compose.onAllNodesWithText("Grok", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Grok", substring = true).onFirst().performClick()
        // Picked inside a chat: that chat's model (the new chat keeps it until its first message);
        // the global default in Settings → Моделі is unchanged.
        waitFor { session.pending.value.model.startsWith("or|x-ai/grok") }
        assertEquals("or|anthropic/claude-opus-5.5", runBlocking { prefs.values.first()["textModel"] })
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        compose.onNodeWithText("Налаштування чату").performClick()
        seen("Grok", substring = true)
    }

    @Test
    fun darkThemeChat() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("theme", "Dark")
            val c = Conversation(id = "d", title = "Код")
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Напиши функцію Фібоначчі", created = System.currentTimeMillis() - 5000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Ось ітеративна версія:\n\n```kotlin\nfun fib(n: Int): Long {\n    var a = 0L; var b = 1L\n    repeat(n) { val t = a + b; a = b; b = t }\n    return a\n}\n```\n\nСкладність — **O(n)**.", model = "google/gemini-3.8-flash", created = System.currentTimeMillis() - 4000))
            session.open(c.id)
        }
        launch()
        waitFor { compose.onAllNodesWithTag("code-body-viewport", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        shot("09_chat_dark")
        val codeViewport = compose.onNodeWithTag("code-body-viewport", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("long code line must scroll within its own body", codeViewport.config[androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange].maxValue() > 0f)
    }

    @Test
    fun wideMarkdownTableHasOneHorizontalViewport() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("theme", "Dark")
            val c = Conversation(id = "wide-table", title = "Таблиця")
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", text =
                "| Модель | Провайдер | Можливості | Контекст | Примітки |\n| --- | --- | --- | --- | --- |\n| Alpha | OpenRouter | Генерація й аналіз зображень | Дуже великий контекст | Підтримка Markdown |\n| Beta | Інший | Потокова відповідь | Стандартний контекст | Деталі |"))
            session.open(c.id)
        }
        launch()
        waitFor { compose.onAllNodesWithTag("markdown-table-viewport", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val viewport = compose.onNodeWithTag("markdown-table-viewport", useUnmergedTree = true)
        viewport.assertExists()
        val range = androidx.compose.ui.semantics.SemanticsProperties.HorizontalScrollAxisRange
        val before = viewport.fetchSemanticsNode().config[range].value()
        assertTrue("wide table must be horizontally scrollable", viewport.fetchSemanticsNode().config[range].maxValue() > 0f)
        viewport.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(180f, 0f) }
        assertTrue("table body must move horizontally", viewport.fetchSemanticsNode().config[range].value() > before)
        shot("60_wide_table_dark")
    }

    @Test
    fun projectCreationOpensProjectScreen() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithText("Проєкти").performClick()
        compose.onNodeWithText("Новий проєкт", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Назва").performTextInput("Ремонт квартири")
        compose.onNodeWithText("Опис").performTextInput("Кошторис, матеріали, підрядники")
        compose.onNodeWithText("Зберегти").performClick()
        waitFor { runBlocking { dao.projects().first().any { it.name == "Ремонт квартири" } } }
        seen("Інструкції проєкту")
        shot("10_project")
    }

    @Test
    fun agentCreationAddsAgent() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithText("Агенти").performClick()
        compose.onNodeWithText("Новий агент", useUnmergedTree = true).performClick()
        waitFor { compose.onAllNodesWithText("Назва").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Назва").performTextInput("Аналітик")
        compose.onNodeWithText("Системна інструкція").performTextInput("Відповідай коротко з цифрами.")
        shot("11_agent_editor")
        compose.onNodeWithText("Зберегти").performClick()
        waitFor { runBlocking { dao.agents().first().any { it.name == "Аналітик" } } }
        seen("Аналітик")
        shot("12_agents")
    }

    @Test
    fun createCharacterIsActiveAndWithoutANameAsksForOne() {
        // The user, 2026-10-19: «зломана кнопка створити персонажа. була неактивна» — greyed out until a name was typed, with no reason.
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithText("Персонажі").performClick()
        seen("Персонажів ще немає")
        // D10: the button TalkBack reads is named «Новий персонаж» (Material3 clears its label's semantics).
        compose.onNode(hasContentDescription("Новий персонаж") and hasClickAction()).assertExists()
        compose.onNodeWithText("Новий персонаж", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("character-create").assertIsEnabled().performClick()
        seen("Вкажіть ім’я персонажа")
        assertTrue("nothing is created without a name", runBlocking { characters() }.isEmpty())
        compose.onNodeWithTag("character-name").performTextInput("Character 12")
        compose.onNodeWithTag("character-create").performClick()
        waitFor { runBlocking { characters() }.any { it.name == "Character 12" } }
    }

    @Test
    fun characterCreatedInUiChatsWithOwnCanonOnly() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            dao.save(Project(id = "other", name = "Інший", instructions = "PROJECT_SECRET_UI"))
        }
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Привіт! Я Character 12."), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404)
        }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithText("Персонажі").performClick()
        seen("Персонажів ще немає")
        compose.onNodeWithText("Новий персонаж", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Ім’я").performTextInput("Character 12")
        shot("17_character_create")
        compose.onNodeWithText("Створити").performClick()
        waitFor { runBlocking { dao.conversations().first().isEmpty() && characters().isNotEmpty() } }
        seen("Хто це")
        shot("18_character_profile")
        compose.onNodeWithText("Канон").performScrollTo().performClick()
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("Character 12 — бариста з London. CANON_UI_OLYA")
        compose.onNodeWithText("Зберегти").performClick()
        waitFor { runBlocking { characters().single().canon.contains("CANON_UI_OLYA") } }
        compose.onNodeWithText("Пам’ять").performScrollTo().performClick()
        seen("Пам’ять порожня")
        shot("19_character_memory")
        compose.onNodeWithText("Стан").performScrollTo().performClick()
        seen("Поточний стан")
        shot("20_character_state")
        compose.onNodeWithContentDescription("Ще").performClick()
        compose.onAllNodesWithText("Новий чат").onLast().performClick()
        waitFor { runBlocking { dao.conversations().first().any { it.kind == ConversationType.CHARACTER } } }
        // A new character chat has no model until the user picks one (what the model picker writes).
        runBlocking { dao.modelOverride(dao.conversations().first().first { it.kind == ConversationType.CHARACTER }.id, "or|anthropic/claude-opus-5.5") }
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Привіт")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { TestServer.requests.any { it.path!!.endsWith("/chat/completions") } }
        waitFor { runBlocking { dao.conversations().first().first { it.kind == ConversationType.CHARACTER }.let { c -> dao.history(c.id).any { it.role == "assistant" && it.status == "Completed" } } } }
        // Her reply's request, not a service call (the turn decision, SPEAK-03's speech moment: a new character has Adult words on).
        val body = TestServer.requests.first { it.path!!.endsWith("/chat/completions") && it.body.clone().readUtf8().let { b -> !b.contains("CHARACTER_TURN_DECISION") && !b.contains("CHARACTER_SPEECH_MOMENT") } }.body.readUtf8()
        assertTrue(body.contains("CANON_UI_OLYA"))
        assertFalse(body.contains("PROJECT_SECRET_UI"))
        compose.onNodeWithTag("active-context-pill").assertIsDisplayed()
        shot("21_character_chat")
    }

    /**
     * 4.1.1 finding (HANDOFF): FlaK's default style showed in the profile as English text with no word of what it is. It
     * goes to the model as written; the field now says in the app's language that it is FlaK's default, a custom style does not.
     */
    @Test
    fun theDefaultStyleIsNamedAsFlaksInTheAppsLanguage() {
        val hint = "Типовий стиль FlaK. Модель отримує його англійською, як написано; замініть своїм, щоб змінити манеру персонажа."
        fun profileOf(id: String, name: String, style: String) {
            runBlocking { characterDao.save(dev.flak.ai.data.Character(id = id, name = name, profile = dev.flak.ai.domain.character.CharacterProfile(communicationStyle = style).toJson().toString())) }
        }
        profileOf("style-default", "Character 3", dev.flak.ai.domain.character.CharacterTemplateText.STYLE)
        profileOf("style-own", "Character 9", "Коротко, з гумором.")
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithText("Персонажі").performClick()
        seen("Character 3")
        compose.onNodeWithText("Character 3").performClick()
        waitFor { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(hint))
        compose.onNodeWithText(hint).assertExists()
        compose.onNodeWithContentDescription("Назад").performClick()
        seen("Character 9")
        compose.onNodeWithText("Character 9").performClick()
        waitFor { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Коротко, з гумором."))
        assertTrue(compose.onAllNodesWithText(hint).fetchSemanticsNodes().isEmpty())
    }

    /**
     * GOAL-01 (G8, L3, L4): the profile's «Мета та цілі» tab holds exactly «Прихована мета» and «Легенда», each with its switch;
     * it shows the notes as stored (progress, plan, what was learned with the user's words, what was told of the cover story),
     * a switch is saved with the profile, and «Скинути прогрес» deletes the notes and keeps both texts.
     */
    @Test
    fun theGoalTabHoldsTheTwoFieldsTheirSwitchesAndTheNotes() {
        val aim = "Дізнатися, де він працює"
        val cover = "Я медсестра з Одеси"
        runBlocking {
            characterDao.save(dev.flak.ai.data.Character(id = "goal-ui", name = "Character 3",
                profile = dev.flak.ai.domain.character.CharacterProfile(hiddenGoal = aim, legend = cover).toJson().toString()))
            characterDao.save(dev.flak.ai.data.CharacterGoal(characterId = "goal-ui", goalKey = dev.flak.ai.domain.character.GoalKeys.of(aim),
                plan = org.json.JSONArray().put(org.json.JSONObject().put("step", "Спитати про роботу").put("status", "DONE")).toString(),
                findings = org.json.JSONArray().put(org.json.JSONObject().put("text", "Працює програмістом").put("quote", "я програміст")).toString(),
                nextStep = "Дізнатися, де саме", conclusion = "Він програміст.", progress = 0.4, pace = "LIGHT",
                legendKey = dev.flak.ai.domain.character.GoalKeys.of(cover),
                told = org.json.JSONArray().put(org.json.JSONObject().put("text", "Вона з Одеси").put("quote", "я з Одеси")).toString()))
        }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithText("Персонажі").performClick()
        seen("Character 3")
        compose.onNodeWithText("Character 3").performClick()
        waitFor { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Мета та цілі").performScrollTo().performClick()
        waitFor { compose.onAllNodesWithTag("goal-field").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("goal-field"))).assertTextContains(aim)
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("legend-field"))).assertTextContains(cover)
        // The tab pager keeps its neighbour pages composed off screen: the goal tab's own list, never the last one in the tree.
        fun goalList() = compose.onNodeWithTag("goal-list")
        // Her sources (her training) are set up in the same tab, between the cover story and the notes.
        goalList().performScrollToNode(hasTestTag("sources-add"))
        compose.onNodeWithTag("sources-switch").assertExists()
        shot("goal_sources")
        goalList().performScrollToNode(hasTestTag("goal-progress"))
        compose.onNodeWithTag("goal-progress", useUnmergedTree = true).assertExists()
        listOf("40%", "Він програміст.", "Дізнатися, де саме", "Спитати про роботу", "Працює програмістом", "«я програміст»", "Вона з Одеси").forEach {
            goalList().performScrollToNode(hasText(it))
            compose.onNodeWithText(it).assertExists()
        }
        shot("goal_tab")
        // «Скинути прогрес» asks first; the notes go, both texts stay. Before «Зберегти»: its «Збережено» notice stands over the list's
        // last row for a few seconds, and a tap there lands on the notice.
        goalList().performScrollToNode(hasTestTag("goal-reset"))
        compose.onNodeWithTag("goal-reset").performClick()
        seen("Скинути прогрес?")
        compose.onNodeWithText("Скинути").performClick()
        waitFor { runBlocking { characterDao.goal("goal-ui") }.let { !dev.flak.ai.domain.character.GoalProgress.of(it, dev.flak.ai.domain.character.CharacterProfile(hiddenGoal = aim, legend = cover)).hasNotes } }
        waitFor { compose.onAllNodesWithTag("goal-reset").fetchSemanticsNodes().isEmpty() }
        // The switch is the profile's and is saved with it; the text stays.
        goalList().performScrollToNode(hasTestTag("goal-switch"))
        compose.onNodeWithTag("goal-switch").performClick()
        compose.onNodeWithText("Зберегти").performClick()
        waitFor { runBlocking { characterDao.character("goal-ui") }!!.let { dev.flak.ai.domain.character.CharacterProfile.parse(it.profile) }.let { !it.hiddenGoalOn && it.hiddenGoal == aim && it.legendOn } }
        runBlocking { characterDao.character("goal-ui") }!!.let { dev.flak.ai.domain.character.CharacterProfile.parse(it.profile) }.let {
            assertEquals(aim, it.hiddenGoal); assertEquals(cover, it.legend)
        }
    }

    @Test
    fun characterSaveResetsDirtyBaselineAndLaterEditsWarnOnBack() {
        runBlocking { characterDao.save(dev.flak.ai.data.Character(id = "dirty-char", name = "Character 7")) }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithText("Персонажі").performClick()
        seen("Character 7")
        compose.onNodeWithText("Character 7").performClick()
        // The profile loads the character from Room (not tracked by idle): as the second edit below.
        waitFor { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Character 7 нова")
        compose.onNodeWithText("Зберегти").performClick()
        waitFor { runBlocking { characterDao.character("dirty-char")?.name == "Character 7 нова" } }
        compose.onNodeWithContentDescription("Назад").performClick()
        assertTrue("saved character can be left without false dirty warning", compose.onAllNodesWithText("Вийти без збереження?").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Character 7 нова").performClick()
        waitFor { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Ще одна зміна")
        compose.onNodeWithContentDescription("Назад").performClick()
        seen("Вийти без збереження?")
    }

    private fun characters() = runBlocking { characterDao.characters().first() }

    @Inject lateinit var characterDao: CharacterDao

    @Test
    fun imageStudioShowsOnlySupportedParameters() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithText("Зображення").performClick()
        seen("Формат")
        shot("13_images")
        compose.onNodeWithContentDescription("Параметри моделі").performClick()
        seen("Фон (transparent — прозорий)")
        compose.onNodeWithText("Seed (порожньо = випадковий)").assertDoesNotExist()
        shot("14_image_params")
    }

    @Test
    fun imageGenerationStoresResult() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val png = java.util.Base64.getEncoder().encodeToString(tinyPng())
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/images")) MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", png).put("media_type", "image/png"))).put("usage", JSONObject().put("cost", 0.04)).toString())
            else MockResponse().setResponseCode(404)
        }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithText("Зображення").performClick()
        compose.onNodeWithContentDescription("Запит зображення").performTextInput("Маяк на світанку, акварель")
        waitFor { runBlocking { prefs.values.first()["imageDraft"].orEmpty().contains("Маяк") } }
        compose.onNodeWithContentDescription("Створити").performClick()
        waitFor { runBlocking { dao.images().first().isNotEmpty() } }
        val body = JSONObject(TestServer.requests.first { it.path!!.endsWith("/images") }.body.readUtf8())
        assertEquals("openai/gpt-image-2.5-flare", body.getString("model"))
        assertEquals("Маяк на світанку, акварель", body.getString("prompt"))
        val image = runBlocking { dao.images().first().single() }
        assertTrue(File(image.path).isFile)
        assertEquals(8, image.width)
    }

    @Test
    fun scrollingNearTheOldestLoadedMessageLoadsEarlierHistoryWithoutLosingPosition() {
        // ChatViewModel.loadEarlier() existed but nothing in the UI ever called it — a conversation
        // past its initial PAGE-message window had no way to reach its own older history at all.
        // Real end-to-end proof (not a pure-function test): seed well past PAGE, confirm the very
        // first message genuinely isn't loaded yet (Compose only composes near-visible LazyColumn
        // items, so an absent node here means "not in the data window", not just "off-screen"),
        // scroll toward the oldest currently-loaded item, and confirm it becomes reachable — with no
        // explicit "load more" action, no forced scroll-to-bottom, and no delay in the fix itself.
        val total = ChatViewModel.PAGE + 70
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val c = Conversation(title = "Довга історія")
            dao.save(c)
            repeat(total) { i ->
                val text = if (i == 0) "НАЙПЕРШЕ ПОВІДОМЛЕННЯ РОЗМОВИ" else "Повідомлення $i"
                dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = text, created = 1000L + i * 2))
            }
            session.open(c.id)
        }
        launch()
        waitFor { compose.onAllNodesWithText("Повідомлення ${total - 2}").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("the first message is genuinely outside the initial window, not merely off-screen", compose.onAllNodesWithText("НАЙПЕРШЕ ПОВІДОМЛЕННЯ РОЗМОВИ").fetchSemanticsNodes().isEmpty())
        // Index counts from the oldest loaded message (top-down, rc.33): within 20 of it is this fix's own trigger.
        compose.onNodeWithTag("chat-list").performScrollToIndex(5)
        waitFor {
            compose.onNodeWithTag("chat-list").performScrollToIndex(0)
            compose.onAllNodesWithText("НАЙПЕРШЕ ПОВІДОМЛЕННЯ РОЗМОВИ").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("scrolling near the loaded edge reached further into history on its own", compose.onAllNodesWithText("НАЙПЕРШЕ ПОВІДОМЛЕННЯ РОЗМОВИ").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun settingsProvidersScreen() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithContentDescription("Налаштування").performClick()
        shot("15_settings")
        compose.onNodeWithText("Провайдери").performClick()
        seen("Перевірити з’єднання")
        shot("16_providers")
    }

    @Test
    fun clearWebLearningAsksFirstAndKeepsEverythingElse() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            characters.save(dev.flak.ai.data.Character(id = "wl", name = "Character 9"))
            characters.save(dev.flak.ai.data.CharacterKnowledge(characterId = "wl", topic = "t", content = "Learned fact", sourceUrl = "https://example.org", confidence = 0.8, retrievedAt = 1))
            memory.save(dev.flak.ai.data.MemoryRecord(ownerType = "CHARACTER", ownerId = "wl", content = "a memory"))
        }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithContentDescription("Налаштування").performClick()
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Очищення"))
        compose.onNodeWithText("Очищення").performClick()
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Очистити Web Learning"))
        seen("Знання, набуті персонажами з пошуку в інтернеті · 1")
        compose.onNodeWithText("Очистити Web Learning").performClick()
        seen("Очистити Web Learning?")
        seen("Цю дію не можна скасувати.")
        shot("59_clear_web_learning")
        // Cancel keeps the knowledge.
        compose.onNodeWithText("Скасувати").performClick()
        assertEquals(1, runBlocking { characters.knowledge("wl") }.size)
        compose.onNodeWithText("Очистити Web Learning").performClick()
        compose.onNodeWithText("Очистити").performClick()
        waitFor { runBlocking { characters.knowledge("wl") }.isEmpty() }
        assertNotNull(runBlocking { characters.character("wl") })
        assertEquals(1, runBlocking { memory.active("CHARACTER", "wl") }.size)
    }

    /**
     * One open chat is one Back step, for plain, character and agent chats, however long the
     * conversation. Device repro (Pixel 10, 2026-10-07): Back walked through the same chat many
     * times. The chat is the NavHost root and opening any chat pops back to it, so the navigation
     * never held two chat entries; the copies were whole MainActivity instances, one per launch
     * that was not the launcher's, stacked in the task with the default launch mode.
     * UI-27 (the user's choice, 2026-10-21): Back in a chat first shows the chat list, Back on it leaves — still never the
     * same chat again, and two steps from any chat.
     */
    @Test
    fun oneOpenChatIsOneBackStepForPlainCharacterAndAgentChats() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val info = app.packageManager.getActivityInfo(android.content.ComponentName(app, MainActivity::class.java), 0)
        assertEquals("a repeated launch reaches the running instance", android.content.pm.ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode)
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions") && !r.body.clone().readUtf8().contains("\"stream\":false")) TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
            else MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":"{}"}}]}""")
        }
        lateinit var agentChat: Conversation
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            characters.save(dev.flak.ai.data.Character(id = "back-c", name = "Character 9"))
            val agent = dev.flak.ai.data.Agent(id = "back-a", name = "Аналітик", instruction = "Коротко.").also { dao.save(it) }
            agentChat = Conversation.agent(agent).copy(title = "Чат агента").also { dao.save(it) }
        }
        fun talk(n: Int) = repeat(n) { i ->
            val before = runBlocking { session.current.value?.let { dao.history(it).size } ?: 0 }
            compose.onNodeWithContentDescription("Повідомлення").performTextInput("Повідомлення $i")
            compose.onNodeWithContentDescription("Надіслати").performClick()
            waitFor { runBlocking { session.current.value?.let { id -> dao.history(id).let { h -> h.size >= before + 2 && h.last().status == "Completed" } } == true } }
        }
        fun backLeavesTheChat(kind: String) {
            val chat = session.current.value
            scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor { runCatching { compose.onNodeWithTag("drawer-title").assertIsDisplayed() }.isSuccess }
            assertEquals("$kind: Back shows the chat list, not the chat again", chat, session.current.value)
            scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            var finishing = false
            scenario!!.onActivity { finishing = it.isFinishing }
            assertTrue("$kind: Back on the list leaves the chat instead of showing it again", finishing || scenario!!.state == androidx.lifecycle.Lifecycle.State.DESTROYED)
            scenario!!.close()
        }

        // A plain chat.
        launch()
        talk(4)
        backLeavesTheChat("plain chat")

        // A character chat started from the Characters screen.
        launch()
        openDrawer()
        compose.onNodeWithText("Персонажі").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Продовжити чат із Character 9").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Продовжити чат із Character 9").performClick()
        waitFor { runBlocking { session.current.value?.let { dao.conversation(it)?.kind } } == ConversationType.CHARACTER }
        // A new character chat has no model until the user picks one (what the model picker writes).
        runBlocking { dao.modelOverride(session.current.value!!, "or|anthropic/claude-opus-5.5") }
        talk(4)
        backLeavesTheChat("character chat")

        // An agent chat opened from the drawer.
        launch()
        openDrawer()
        compose.onNodeWithText("Чат агента").performClick()
        waitFor { session.current.value == agentChat.id }
        talk(4)
        backLeavesTheChat("agent chat")
    }

    /**
     * CHAT-03 (the user, 2026-10-24: «через декілька годин пишу щось то персонаж пише типу це просто початок бесіди»): the chat button of
     * the character list made a new, empty chat on every tap (22.10 15:47–16:40: five empty «Character 1» chats). It goes on with her latest
     * chat; «Новий чат» in her menu still starts one.
     */
    @Test
    fun theCharacterListGoesOnWithHerLatestChat() {
        lateinit var latest: Conversation
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val ch = dev.flak.ai.data.Character(id = "cont", name = "Character 1")
            characters.save(ch)
            val older = Conversation.character(ch).copy(updated = System.currentTimeMillis() - 86_400_000).also { dao.save(it) }
            dao.save(Message(conversationId = older.id, role = "user", text = "Старий чат"))
            latest = Conversation.character(ch).copy(updated = System.currentTimeMillis() - 3 * 3_600_000).also { dao.save(it) }
            dao.save(Message(conversationId = latest.id, role = "user", text = "Учора ми говорили про море"))
        }
        launch()
        openDrawer()
        compose.onNodeWithText("Персонажі").performClick()
        waitFor { compose.onAllNodesWithTag("character-continue-chat").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("character-continue-chat").performClick()
        waitFor { session.current.value == latest.id }
        assertEquals("no new chat", 2, runBlocking { dao.ownerConversations(ConversationType.CHARACTER.name, "cont").size })
        openDrawer()
        compose.onNodeWithText("Персонажі").performClick()
        waitFor { compose.onAllNodesWithContentDescription("Дії з персонажем").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Дії з персонажем").performClick()
        compose.onNodeWithTag("character-new-chat").performClick()
        waitFor { runBlocking { dao.ownerConversations(ConversationType.CHARACTER.name, "cont").size } == 3 }
    }

    @Test
    fun clearingACharactersPositionsKeepsEverythingElse() {
        val now = System.currentTimeMillis()
        val stances = org.json.JSONArray()
            .put(dev.flak.ai.domain.character.Stance(dev.flak.ai.domain.character.StanceKind.DISCOMFORT, "late calls", "STANCE_UI_ONE", updated = now).toJson())
            .put(dev.flak.ai.domain.character.Stance(dev.flak.ai.domain.character.StanceKind.OPINION, "jazz music", "STANCE_UI_TWO", updated = now).toJson())
        lateinit var chat: Conversation
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val ch = dev.flak.ai.data.Character(id = "st", name = "Character 5", canon = "Canon stays", profile = """{"likes":"jazz"}""")
            characters.save(ch)
            characters.save(dev.flak.ai.data.CharacterState("st", state = JSONObject().put("mood", "playful").put("stances", stances).toString(), relationship = """{"label":"friend","closeness":0.7}"""))
            characters.save(dev.flak.ai.data.OpenLoop(characterId = "st", summary = "the trip plan"))
            memory.save(dev.flak.ai.data.MemoryRecord(ownerType = "CHARACTER", ownerId = "st", content = "User likes tea"))
            chat = Conversation.character(ch).also { dao.save(it) }
            dao.save(Message(conversationId = chat.id, role = "user", text = "Привіт"))
            prefs.set("summary.${chat.id}", "summary stays")
        }
        launch()
        openDrawer()
        compose.onNodeWithText("Персонажі").performClick()
        seen("Character 5")
        compose.onAllNodesWithText("Character 5").onFirst().performClick()
        seen("Хто це")
        compose.onNodeWithText("Стан").performScrollTo().performClick()
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Очистити позиції"))
        seen("late calls: STANCE_UI_ONE")
        seen("дискомфорт", substring = true)
        shot("60_character_positions")
        compose.onNodeWithText("Очистити позиції").performClick()
        seen("Очистити позиції?")
        compose.onNodeWithText("Скасувати").performClick()
        assertEquals(2, runBlocking { characters.state("st") }.snapshot().stances.size)
        compose.onNodeWithText("Очистити позиції").performClick()
        compose.onNodeWithText("Очистити").performClick()
        waitFor { runBlocking { characters.state("st") }.snapshot().stances.isEmpty() }
        seen("Немає поточних позицій")
        val state = runBlocking { characters.state("st")!! }
        assertEquals("playful", state.snapshot().mood)
        assertEquals(0.7, JSONObject(state.relationship).getDouble("closeness"), 1e-9)
        runBlocking {
            assertEquals(listOf("User likes tea"), memory.active("CHARACTER", "st").map { it.content })
            assertEquals(1, characters.openLoops("st", 10).size)
            assertEquals("Canon stays", characters.character("st")!!.canon)
            assertEquals(1, dao.history(chat.id).size)
            assertEquals("summary stays", prefs.values.first()["summary.${chat.id}"])
        }
    }

    @Test
    fun composerNeverCoversTheLastMessage() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val c = Conversation(title = "Довга розмова", draft = (1..6).joinToString("\n") { "рядок чернетки $it" })
            dao.save(c)
            repeat(6) { i ->
                dao.save(Message(conversationId = c.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь $i\n\n" + "Довгий абзац відповіді. ".repeat(40), created = 1001L + i * 2))
            }
            dao.save(Message(conversationId = c.id, role = "user", text = "ОСТАННІЙ РЯДОК ПОВІДОМЛЕННЯ", created = 5000L))
            session.open(c.id)
        }
        launch()
        waitFor { compose.onAllNodesWithText("ОСТАННІЙ РЯДОК ПОВІДОМЛЕННЯ").fetchSemanticsNodes().isNotEmpty() }
        waitFor {
            val last = compose.onAllNodesWithText("ОСТАННІЙ РЯДОК ПОВІДОМЛЕННЯ").onFirst().fetchSemanticsNode().boundsInRoot
            val input = compose.onNodeWithContentDescription("Повідомлення").fetchSemanticsNode().boundsInRoot
            last.bottom <= input.top
        }
        shot("22_composer_multiline_no_overlap")
    }

    @Test
    fun transientNoticeStaysAboveMeasuredMultilineComposer() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val c = Conversation(title = "Notice layout", draft = (1..7).joinToString("\n") { "чернетка $it" })
            dao.save(c)
            session.open(c.id)
        }
        launch()
        notices.post("Коротке повідомлення")
        waitFor { compose.onAllNodesWithText("Коротке повідомлення").fetchSemanticsNodes().isNotEmpty() }
        val notice = compose.onNodeWithText("Коротке повідомлення").fetchSemanticsNode().boundsInRoot
        assertTrue("notice must clear the grown composer", notice.bottom <= composerTop())
    }

    @Test
    fun floatingHeaderKeepsItsGeometryForShortAndLongModelNames() {
        val (short, long) =
            runBlocking {
                Fixtures.seedProvider(dao, prefs)
                val chat = dao.catalog("or").filter { !it.image }
                chat.minBy { it.name.length } to chat.maxBy { it.name.length }
            }
        runBlocking { prefs.set("textModel", "or|${short.id}") }
        launch()
        val before = compose.onNodeWithTag("chat-header").fetchSemanticsNode().boundsInRoot
        runBlocking { prefs.set("textModel", "or|${long.id}") }
        compose.waitForIdle()
        val after = compose.onNodeWithTag("chat-header").fetchSemanticsNode().boundsInRoot
        assertEquals("floating controls must not move with the model name", before, after)
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        compose.onNodeWithText("Налаштування чату").assertIsDisplayed()
    }

    @Test
    fun cleanupDeletesOnlyAgentsAfterConfirmation() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            dao.save(Agent(id = "ag", name = "Агент", instruction = "i"))
            characters.save(dev.flak.ai.data.Character(id = "ch", name = "Персонаж"))
        }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithContentDescription("Налаштування").performClick()
        seen("Провайдери")
        shot("23_settings_grouped")
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Очищення"))
        compose.onNodeWithText("Очищення").performClick()
        seen("Видалити всіх агентів")
        shot("24_cleanup")
        compose.onNodeWithText("Видалити всіх агентів").performClick()
        seen("Цю дію не можна скасувати.")
        shot("25_cleanup_confirm")
        compose.onNodeWithText("Видалити").performClick()
        waitFor { runBlocking { dao.agent("ag") == null } }
        assertNotNull("characters are a separate entity and stay", runBlocking { characters.character("ch") })
    }

    private fun zeta(n: Int) =
        ModelEntity("or", "zeta/model-%03d".format(n), "Zeta Model %03d".format(n), JSONObject().put("id", "zeta/model-%03d".format(n)).put("name", "Zeta Model %03d".format(n)).put("_api", "chat").put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("text"))).toString())

    @Test
    fun modelPickerDoesNotJumpAtTheBottomOnAsyncUpdatesAndSelection() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            credentials.put("or", "sk-test")
            dao.saveModels((1..130).map(::zeta))
            dao.save(ProviderEntity(id = "loc", name = "Local Server", baseUrl = "https://192.168.1.20/v1"))
            dao.saveModels(listOf(ModelEntity("loc", "llama-local", "Local Llama", JSONObject().put("id", "llama-local").put("name", "Local Llama").put("_api", "chat").toString())))
        }
        // The provider lists only some models: the rest must show as unavailable, not "working".
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/models"))
                MockResponse().setBody(JSONObject().put("data", JSONArray((120..130).map { JSONObject().put("id", "zeta/model-%03d".format(it)).put("name", "Zeta Model %03d".format(it)) })).toString())
            else MockResponse().setResponseCode(404)
        }
        launch()
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        compose.onNodeWithText("Налаштування чату").performClick()
        compose.onNodeWithTag("chat-settings-model-picker").performClick()
        compose.onNodeWithTag("model-list").performScrollToNode(hasText("Zeta Model 130"))
        compose.waitForIdle()
        // Rows of the picker list only: the start screen's model button can show the chosen name too.
        fun bounds(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("model-list"))).fetchSemanticsNode().boundsInRoot
        val before = bounds("Zeta Model 130")
        // Uniform row geometry.
        assertEquals(before.height, bounds("Zeta Model 129").height, 0.5f)
        shot("26_picker_bottom")

        // Async updates while the user sits at the bottom: statuses, favorite, "recent", a new model.
        waitFor { compose.onAllNodes(hasContentDescription("Доступна", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        runBlocking {
            dao.favorite("or", "zeta/model-005", true)
            dao.touchModel("or", "zeta/model-010", System.currentTimeMillis())
            dao.saveModels(listOf(zeta(0).copy(id = "zeta/model-000", name = "Aaa Zeta New")))
        }
        repeat(10) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }
        compose.waitForIdle()
        val after = bounds("Zeta Model 130")
        assertEquals("row moved after async updates", before.top, after.top, 0.5f)
        assertTrue("new catalog rows do not appear under the finger", compose.onAllNodesWithText("Aaa Zeta New").fetchSemanticsNodes().isEmpty())
        // Status is readable without colour.
        // (Rows now show the full model id on its own line, so fewer rows fit on screen: every visible
        // listed model — 120..130 — must carry the status, whatever their number.)
        // Per row: a listed model's own row (model-row) must carry the status. Counting texts found
        // anywhere also counted rows composed outside the viewport without their status yet.
        fun row(n: Int) = hasTestTag("model-row") and hasAnyDescendant(hasText("Zeta Model %03d".format(n)))
        fun rowsShown() = (120..130).filter { compose.onAllNodes(row(it), useUnmergedTree = true).fetchSemanticsNodes().any { n -> n.boundsInRoot.height > 0 } }
        assertTrue(rowsShown().size >= 5)
        // The check is a real model-list request on Dispatchers.IO with a 12 s timeout: allow it that long.
        waitFor(30_000) {
            rowsShown().all { n -> compose.onAllNodes(row(n) and hasAnyDescendant(hasContentDescription("Доступна")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        }
        // A model the provider no longer lists is not shown as working.
        compose.onNodeWithTag("model-list").performScrollToNode(hasText("Zeta Model 116"))
        assertTrue(compose.onAllNodes(hasContentDescription("Недоступна: Модель недоступна")).fetchSemanticsNodes().isNotEmpty())
        shot("27_picker_statuses")
        compose.onNodeWithTag("model-list").performScrollToNode(hasText("Zeta Model 130"))

        // Selecting the last row does not jump and applies the choice.
        compose.onNodeWithText("Zeta Model 130").performClick()
        waitFor { session.pending.value.model == "or|zeta/model-130" }

        // Reopen: the removed bottom quick filters must not return, and the full list remains
        // reachable after selection.
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        compose.onNodeWithText("Налаштування чату").performClick()
        compose.onNodeWithTag("chat-settings-model-picker").performClick()
        fun listRows() = compose.onNodeWithTag("model-list").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.CollectionInfo].rowCount
        assertTrue("full model list remains available", listRows() > 100)
        assertTrue(compose.onAllNodes(hasText("Зображення") and SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Checkbox)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("model-list").performScrollToNode(hasText("Zeta Model 130"))
        compose.onNode(hasText("Zeta Model 130") and hasAnyAncestor(hasTestTag("model-list"))).assertIsDisplayed()
        shot("28_picker_single_list")
    }

    @Test
    fun imageNetworkFailureShowsOneCompactCardAndRetriesInPlace() {
        runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val png = java.util.Base64.getEncoder().encodeToString(tinyPng())
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/images")) MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", png))).toString())
            else TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]")
        }
        TestServer.networkDown = true
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("намалюй кота на даху")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { lastAssistant()?.let { it.status == "Failed" && it.meta.contains("imageFailure") } == true }
        seen("Немає з’єднання з OpenRouter")
        // One cause → one compact card; no separate "image failed" card, no raw exception as text.
        assertEquals(1, compose.onAllNodesWithTag("failure-card").fetchSemanticsNodes().size)
        assertTrue(compose.onAllNodesWithText("Не вдалося створити зображення").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Unable to resolve host", substring = true).fetchSemanticsNodes().isEmpty())
        val card = compose.onNodeWithTag("failure-card").fetchSemanticsNode().boundsInRoot
        assertTrue("error card is fully above the composer", card.bottom <= composerTop())
        assertTrue("compact card", card.height < 200 * 2.625f)
        compose.onNodeWithText("Змінити генератор").assertIsDisplayed()
        shot("29_image_network_failure")
        compose.onNodeWithText("Деталі").performClick()
        seen("Тип помилки: DNS resolution failure", substring = true)
        seen("Host: openrouter.test", substring = true)
        shot("30_image_network_failure_details")
        compose.onNodeWithText("Закрити").performClick()

        // Connection restored → Retry turns the same card into the loading state, then the image.
        TestServer.networkDown = false
        compose.onNodeWithText("Повторити").performClick()
        waitFor { lastAssistant()?.let { JSONArray(it.images).length() == 1 && it.status == "Completed" } == true }
        waitFor { compose.onAllNodesWithTag("failure-card").fetchSemanticsNodes().isEmpty() }
        val history = runBlocking { dao.history(dao.conversations().first().first().id) }
        assertEquals(1, history.count { it.role == "user" })
        assertEquals(1, history.count { it.role == "assistant" })
        shot("31_image_retry_success")
    }

    @Test
    fun waitingAndStreamingStayAboveTheComposerAndStopReturnsToSend() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            Conversation(chatConfig = ChatConfig(tools = false).toJson()).also { dao.save(it); session.open(it.id) }
        }
        val release = java.util.concurrent.CountDownLatch(1)
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) {
                // Hold the response: the request was sent, the UI waits for the first token until released.
                release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                TestServer.sse(Fixtures.chunk("ПЕРШИЙ ФРАГМЕНТ ВІДПОВІДІ\n\n"), *Array(400) { Fixtures.chunk("слово ") }, Fixtures.finish(), "[DONE]").throttleBody(256, 200, java.util.concurrent.TimeUnit.MILLISECONDS)
            } else MockResponse().setResponseCode(404)
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput((1..4).joinToString("\n") { "Рядок запиту $it" })
        compose.onNodeWithContentDescription("Надіслати").performClick()
        seen("Міркую…")
        compose.onNodeWithContentDescription("Зупинити генерацію").assertIsDisplayed()
        assertTrue("waiting row fully visible above the composer", compose.onNodeWithText("Міркую…", substring = true).fetchSemanticsNode().boundsInRoot.bottom <= composerTop())
        assertTrue("waiting message fully visible above the composer", lastAssistantBottom() <= composerTop())
        shot("32_waiting_above_composer")
        release.countDown()
        waitFor { runBlocking { dao.search("ПЕРШИЙ ФРАГМЕНТ").isNotEmpty() } && lastAssistant()?.status == "Streaming" }
        compose.onNodeWithTag("assistant-content").assertIsDisplayed()
        repeat(6) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        compose.waitForIdle()
        // The whole streaming message (text + its reserved action row) ends above the composer.
        waitFor { lastAssistantBottom() <= composerTop() }
        shot("33_streaming_above_composer")
        compose.onNodeWithContentDescription("Зупинити генерацію").performClick()
        waitFor { lastAssistant()?.status == "Cancelled" }
        waitFor { compose.onAllNodesWithContentDescription("Зупинити генерацію").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("Надіслати").assertExists()
        seen("Генерацію зупинено")
        assertTrue("stop state row is above the composer", compose.onNodeWithText("Генерацію зупинено").fetchSemanticsNode().boundsInRoot.bottom <= composerTop())
        shot("34_stopped")
    }

    /**
     * dev.23 DEVICE FAIL: after Send, already-sent text could remain visibly in the input field.
     * Root cause: Compose's `BasicTextField` is a controlled component, but Android's IME keeps its
     * own text/composition buffer — right after the ViewModel clears `draft` to "", a trailing IME
     * callback (autocorrect finalizing its own composition, predictive text) could still fire
     * `onValueChange` with the IME's own stale pre-clear buffer, visually reviving the just-sent
     * text even though the ViewModel's own state was already correctly empty. Fixed by keying the
     * text field on a `draftGeneration` counter bumped only on a send/clear (never a keystroke), so
     * Compose fully discards and recreates the field (and its IME connection) on send — a stale
     * callback from the OLD instance can never reach the new one.
     */
    @Test
    fun sendClearsTheComposerTextFieldExactlyOnceAndItNeverComesBack() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Привіт!"), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Тестове повідомлення")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        // Wait for the user turn to actually be persisted (consumeDraft() runs right after it, in the
        // same suspend chain) — Compose's own waitForIdle() only settles ITS pending work, not the
        // ViewModel's async send() coroutine.
        waitFor { runBlocking { dao.conversations().first().firstOrNull()?.let { dao.history(it.id).any { m -> m.role == "user" } } == true } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Повідомлення").assertTextEquals("")
        // A later recomposition (streaming arrives, idle settles) must never bring the sent text back.
        waitFor { lastAssistant()?.status == "Completed" }
        repeat(3) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Повідомлення").assertTextEquals("")
    }

    @Test
    fun emptyChatTapKeepsComposerFocusAndDraft() {
        launch()
        val input = compose.onNodeWithContentDescription("Повідомлення")
        input.performClick().performTextInput("Чернетка")
        input.assertIsFocused()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput { click(Offset(12f, root.height / 2f)) }
        input.assertIsFocused().assertTextEquals("Чернетка")
    }

    @Test
    fun modeSwitchKeepsDraftAndRendersNoInInputChip() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("imageModel", "or|openai/gpt-image-2.5-flare")
            Conversation(title = "Mode chips").also { dao.save(it); session.open(it.id) }
        }
        launch()
        val input = compose.onNodeWithContentDescription("Повідомлення")
        input.performClick().performTextInput("Чернетка режиму")
        // Normal → Image through the outside control (Tools sheet → generator picker).
        clickDesc("Інструменти і режими")
        compose.onAllNodesWithText("Створити зображення").onLast().performClick()
        compose.waitForIdle()
        waitFor { compose.onAllNodesWithTag("model-list").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasTestTag("model-row") and hasAnyDescendant(hasText("openai/gpt-image-2.5-flare")), useUnmergedTree = true).onFirst().performScrollTo().performClick()
        // Image mode active (the Tools radio shows it); no in-input chip remains; draft survives.
        clickDesc("Інструменти і режими")
        compose.onNodeWithTag("tool-radio-image").assertIsSelected()
        compose.onNodeWithContentDescription("Вимкнути Зображення").assertDoesNotExist()
        input.assertTextEquals("Чернетка режиму")
        // Image → Normal through the Tools sheet radio of the active mode.
        compose.onNodeWithTag("tool-radio-image").assertHasClickAction()
        compose.onNodeWithTag("tool-radio-image").performClick()
        // The ChatUiState emission is async (waitForIdle settles only Compose's own work).
        // On exit the radio loses its selectable modifier (onClick becomes null), so the
        // Selected property disappears from its semantics — accept absent as "not selected".
        waitFor {
            try {
                val radio = compose.onNodeWithTag("tool-radio-image", useUnmergedTree = true).fetchSemanticsNode()
                !radio.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Selected) ||
                    !radio.config[androidx.compose.ui.semantics.SemanticsProperties.Selected]
            } catch (e: AssertionError) { false }
        }
        input.assertTextEquals("Чернетка режиму")
    }

    @Test
    fun composerModeExitClearsPendingCharacterPhotoOffer() {
        var chatId = ""
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("imageModel", "or|openai/gpt-image-2.5-flare")
            val character = dev.flak.ai.data.Character(id = "offer-char", name = "Character 7", memoryMode = "OFF")
            characters.save(character)
            val c = Conversation.character(character).also { dao.save(it) }
            chatId = c.id
            val trigger = Message(conversationId = c.id, role = "user", text = "Як справи?")
            dao.save(trigger)
            // An offer stored by a build before the rows became its one record (docs/CHARACTER_ENGINE.md § 4.1).
            visual.save(dev.flak.ai.data.VisualState(conversationId = c.id, pendingProposal = JSONObject().put("kind", "PHOTO_OFFER").put("afterUserMessageId", trigger.id)
                .put("photoType", "PORTRAIT").put("scene", "walking by the river").put("outfit", "blue jacket").put("location", "riverside").toString()))
            session.open(c.id)
        }
        launch()
        // Entering IMAGE mode through the Tools sheet is a mode exit: the pending offer is abandoned.
        clickDesc("Інструменти і режими")
        compose.onAllNodesWithText("Створити зображення").onLast().performClick()
        compose.waitForIdle()
        waitFor { compose.onAllNodesWithTag("model-list").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasTestTag("model-row") and hasAnyDescendant(hasText("openai/gpt-image-2.5-flare")), useUnmergedTree = true).onFirst().performScrollTo().performClick()
        waitFor { runBlocking { JSONObject(visual.state(chatId)!!.pendingProposal).length() == 0 } }
    }

    @Test
    fun focusedComposerFirstTapSendsOnceAndRapidSecondTapDoesNotDuplicate() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Відповідь"), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performClick().performTextInput("Перший тап")
        // Two taps in one injection: the second lands on the same button before the screen can change
        // (separate actions wait for idle, by then Send had become Stop and the second tap found nothing).
        compose.onNodeWithContentDescription("Надіслати").performTouchInput { click(); advanceEventTime(40); click() }
        waitFor { runBlocking { dao.conversations().first().firstOrNull()?.let { c -> dao.history(c.id).count { it.role == "user" } == 1 } == true } }
        waitFor { lastAssistant()?.status == "Completed" }
        val c = runBlocking { dao.conversations().first().first() }
        assertEquals(1, runBlocking { dao.history(c.id).count { it.role == "user" } })
    }

    @Test
    fun imageToolShowsSeparateGeneratorWhileChatModelRemainsTextOnly() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("textModel", "or|anthropic/claude-opus-5.5")
            prefs.set("imageModel", "or|openai/gpt-image-2.5-flare")
            prefs.set(ImageRoutingMode.KEY, ImageRoutingMode.PRIMARY_MODEL.name)
        }
        launch()
        clickDesc("Інструменти і режими")
        seen("Генератор ·", substring = true)
        compose.onNodeWithTag("image-tool-config").performClick()
        compose.onNodeWithText("Пресет зображення").assertExists()
        runBlocking { prefs.set(MediaModule.PHOTO.key, "false") }
        seen("Генерацію зображень вимкнено")
    }

    @Test
    fun imagePresetConfigurationStaysCompactAndPersistsWhenPickerCollapses() {
        val chat = runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("theme", "Dark")
            Conversation(title = "Preset UI").also { dao.save(it); session.open(it.id) }
        }
        launch()
        clickDesc("Інструменти і режими")
        compose.onNodeWithTag("image-tool-config-content").assertDoesNotExist()
        assertNull("new chat inherits the automatic preset", runBlocking { dao.conversation(chat.id)!!.config.selectedImagePreset })
        shot("rc18_tools_presets_collapsed")
        compose.onNodeWithTag("image-tool-config").performClick()
        compose.onNodeWithTag("image-tool-config-content").assertExists()
        shot("rc18_tools_presets_expanded")
        compose.onNodeWithTag("image-preset-CUSTOM-RAW_PHONE").performScrollTo().performClick()
        waitFor { runBlocking { dao.conversation(chat.id)?.config?.selectedImagePreset?.contains("RAW_PHONE") == true } }
        // The row reads the chat's config through Room's invalidation: wait for the screen, not only the row in the database.
        waitFor { runCatching { compose.onNodeWithTag("image-preset-CUSTOM-RAW_PHONE").assertIsSelected() }.isSuccess }
        compose.onNodeWithTag("image-preset-CUSTOM-RAW_PHONE").assertIsSelected()
        compose.onNodeWithTag("image-tool-config").performClick()
        waitFor { compose.onAllNodesWithTag("image-tool-config-content").fetchSemanticsNodes().isEmpty() }
        assertTrue(runBlocking { dao.conversation(chat.id)!!.config.selectedImagePreset!!.contains("RAW_PHONE") })
        compose.onNodeWithTag("image-tool-config").performClick()
        compose.onNodeWithTag("image-preset-CUSTOM-RAW_PHONE").assertIsSelected()
    }

    @Test
    fun selectedImagePresetReachesTwoSuccessiveProviderRequests() {
        val chat = runBlocking {
            Fixtures.seedProvider(dao, prefs)
            Conversation(title = "Sticky preset").also { dao.save(it); session.open(it.id) }
        }
        val png = pngOf(8, 8)
        TestServer.handler = { request ->
            if (request.path!!.endsWith("/images"))
                MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", png))).toString())
            else TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]")
        }
        launch()
        clickDesc("Інструменти і режими")
        compose.onNodeWithTag("image-tool-config").performClick()
        compose.onNodeWithTag("image-preset-CUSTOM-RAW_PHONE").performScrollTo().performClick()
        waitFor { runBlocking { dao.conversation(chat.id)?.config?.selectedImagePreset?.contains("RAW_PHONE") == true } }
        compose.onAllNodesWithText("Створити зображення").onLast().performClick()
        waitFor { compose.onAllNodesWithTag("model-list").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasTestTag("model-row") and hasAnyDescendant(hasText("openai/gpt-image-2.5-flare")), useUnmergedTree = true).onFirst().performScrollTo().performClick()

        fun sendImage(text: String, expectedRequests: Int) {
            val previousAssistantId = lastAssistant()?.id
            waitFor { compose.onAllNodesWithContentDescription("Створити зображення").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Повідомлення").performTextInput(text)
            compose.onNodeWithContentDescription("Створити зображення").performClick()
            waitFor { TestServer.requests.count { it.path?.endsWith("/images") == true } == expectedRequests }
            waitFor { lastAssistant()?.let { it.id != previousAssistantId && it.status == "Completed" && JSONArray(it.images).length() == 1 } == true }
        }
        sendImage("Фото синього автомобіля", 1)
        assertTrue(runBlocking { dao.conversation(chat.id)!!.config.selectedImagePreset!!.contains("RAW_PHONE") })
        clickDesc("Інструменти і режими")
        shot("b2_tools_open")
        compose.onAllNodesWithText("Створити зображення").onLast().performClick()
        compose.waitForIdle()
        shot("b2_after_card_click")
        waitFor { compose.onAllNodesWithTag("model-list").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasTestTag("model-row") and hasAnyDescendant(hasText("openai/gpt-image-2.5-flare")), useUnmergedTree = true).onFirst().performScrollTo().performClick()
        sendImage("Фото зеленого автомобіля", 2)

        val requests = TestServer.requests.filter { it.path?.endsWith("/images") == true }
        requests.forEach { request ->
            assertTrue(JSONObject(request.body.clone().readUtf8()).getString("prompt").contains("ordinary"))
        }
        assertTrue(runBlocking { dao.conversation(chat.id)!!.config.selectedImagePreset!!.contains("RAW_PHONE") })
    }

    /** TASKS #4: switching the text / image model or a chat setting mid-generation keeps Stop, and Stop still stops. */
    @Test
    fun switchingModelDuringGenerationKeepsStopAndStopStillCancels() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            Conversation(chatConfig = ChatConfig(tools = false).toJson()).also { dao.save(it); session.open(it.id) }
        }
        val release = java.util.concurrent.CountDownLatch(1)
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) {
                release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                TestServer.sse(Fixtures.chunk("ВІДПОВІДЬ "), *Array(400) { Fixtures.chunk("слово ") }, Fixtures.finish(), "[DONE]").throttleBody(256, 200, java.util.concurrent.TimeUnit.MILLISECONDS)
            } else MockResponse().setResponseCode(404)
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Привіт")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        seen("Міркую…")
        compose.onNodeWithContentDescription("Зупинити генерацію").assertIsDisplayed()
        val other = runBlocking { dao.catalog("or").first { !it.image && it.id != "anthropic/claude-opus-5.5" } }
        // The same writes as ChatViewModel.chooseModel / chooseImageModel / updateConfig.
        runBlocking {
            val c = dao.conversation(session.current.value!!)!!
            dao.touchModel(other.providerId, other.id, System.currentTimeMillis())
            dao.save(c.copy(modelOverride = "${other.providerId}|${other.id}"))
            val fresh = dao.conversation(c.id)!!
            dao.save(fresh.copy(chatConfig = fresh.config.copy(imageModel = "or|openai/gpt-image-2.5-flare", web = true).toJson()))
        }
        repeat(6) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Зупинити генерацію").assertIsDisplayed()
        compose.onNodeWithContentDescription("Надіслати").assertDoesNotExist()
        release.countDown()
        waitFor { lastAssistant()?.status == "Streaming" }
        compose.onNodeWithContentDescription("Зупинити генерацію").assertIsDisplayed()
        compose.onNodeWithContentDescription("Зупинити генерацію").performClick()
        waitFor { lastAssistant()?.status == "Cancelled" }
        waitFor { compose.onAllNodesWithContentDescription("Зупинити генерацію").fetchSemanticsNodes().isEmpty() }
        assertTrue(session.current.value!! !in engine.active.value)
        // The answer that was running keeps the model it started with; the new model is for the next turn.
        assertEquals("anthropic/claude-opus-5.5", lastAssistant()!!.model)
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Наступна відповідь"), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Наступний хід")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { lastAssistant()?.status == "Completed" && lastAssistant()?.text?.contains("Наступна відповідь") == true }
        assertEquals("new model applies only to the next turn", other.id, lastAssistant()!!.model)
        shot("35_stop_after_model_switch")
    }

    /**
     * Device report (follow-up after dev.13): "Стоп викинув з додатку в чаті з агентом" (Stop threw
     * me out of the app in an agent chat) — through the real UI this time (Composer's Stop button,
     * full Compose recomposition), not just the domain layer, in case the crash is in rendering a
     * cancelled tool-call turn rather than in cancellation itself.
     */
    @Test
    fun stoppingAnAgentDuringItsOwnToolCallNeverCrashesTheUi() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val agent = Agent(id = "researcher", name = "Дослідник", instruction = "Ти дослідник.", tools = "generate_image")
        val c = Conversation.agent(agent)
        runBlocking { dao.save(agent); dao.save(c); session.open(c.id) }
        TestServer.handler = { r ->
            if (r.path!!.contains("/images")) MockResponse().setBodyDelay(30, java.util.concurrent.TimeUnit.SECONDS).setBody("{}")
            else
                TestServer.sse(
                    JSONObject().put(
                        "choices",
                        JSONArray().put(
                            JSONObject().put("index", 0).put(
                                "delta",
                                JSONObject().put(
                                    "tool_calls",
                                    JSONArray().put(JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "generate_image").put("arguments", """{"prompt":"a red fox"}"""))),
                                ),
                            ),
                        ),
                    ).toString(),
                    Fixtures.finish("tool_calls"),
                    "[DONE]",
                )
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("намалюй лисицю")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { TestServer.requests.any { it.path!!.contains("/images") } }
        repeat(6) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Зупинити генерацію").performClick()
        // The Stop landed after the image request reached the provider: AMBIGUOUS, not a confirmed cancel.
        waitFor { lastAssistant()?.status == "Failed" }
        compose.waitForIdle()
        waitFor { compose.onAllNodesWithContentDescription("Надіслати", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(c.id !in engine.active.value)
    }

    /**
     * Device report (follow-up after dev.13): "Стоп викинув з додатку... в чаті з персонажем при
     * генерації фото і тексту" — same UI-level reproduction for a character turn that writes text
     * AND calls `generate_character_image` together, stopped while the (real, separate) image
     * request is still in flight.
     */
    @Test
    fun stoppingACharacterWhileItWritesTextAndAPhotoTogetherNeverCrashesTheUi() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val character = dev.flak.ai.data.Character(id = "character2", name = "Character 2", memoryMode = "OFF")
        val c = Conversation.character(character)
        runBlocking { characters.save(character); dao.save(c); session.open(c.id) }
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path!!.contains("/images") -> MockResponse().setBodyDelay(30, java.util.concurrent.TimeUnit.SECONDS).setBody("{}")
                body.contains("\"role\":\"tool\"") -> TestServer.sse(Fixtures.chunk("Ось!"), Fixtures.finish(), "[DONE]")
                else ->
                    TestServer.sse(
                        Fixtures.chunk("Зараз покажу "),
                        JSONObject().put(
                            "choices",
                            JSONArray().put(
                                JSONObject().put("index", 0).put(
                                    "delta",
                                    JSONObject().put(
                                        "tool_calls",
                                        JSONArray().put(
                                            JSONObject().put("index", 0).put("id", "call_1")
                                                .put("function", JSONObject().put("name", "generate_character_image").put("arguments", """{"photo_type":"SELFIE","scene_intent":"at home","purpose":"user asked"}"""))
                                        ),
                                    ),
                                ),
                            ),
                        ).toString(),
                        Fixtures.finish("tool_calls"),
                        "[DONE]",
                    )
            }
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("скинь фото на свій розсуд і напиши щось")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { TestServer.requests.any { it.path!!.contains("/images") } }
        repeat(6) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Зупинити генерацію").performClick()
        // The Stop landed after the image request reached the provider: AMBIGUOUS, not a confirmed cancel.
        waitFor { lastAssistant()?.status == "Failed" }
        // The Failed row is written in the job's body; the job leaves `active` when its clean-up is
        // done (ChatEngine.register). The composer must follow the engine once it has.
        waitFor { c.id !in engine.active.value }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Надіслати").assertExists()
        compose.onNodeWithContentDescription("Зупинити генерацію").assertDoesNotExist()
    }

    /**
     * Device report (dev.14 follow-up): "STOP -> Send стає доступним -> новий turn -> новий turn
     * завершується -> старий cancelled turn досі показує Міркую…" in a TEMPORARY plain-text chat.
     * Checked through the real UI (not just DB status): the old bubble must not still render the
     * "Міркую…" shimmer, anywhere in the list, once a later turn in the SAME conversation finished.
     */
    @Test
    fun stoppedTurnInATemporaryChatNeverStaysAZombieAfterALaterTurnCompletes() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val release = java.util.concurrent.CountDownLatch(1)
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) {
                release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                TestServer.sse(Fixtures.chunk("перше"), Fixtures.finish(), "[DONE]")
            } else MockResponse().setResponseCode(404)
        }
        val c = Conversation(title = "Тимчасовий", incognito = true)
        runBlocking { dao.save(c); session.opened(c) }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("перше питання")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        seen("Міркую…")
        compose.onNodeWithContentDescription("Зупинити генерацію").performClick()
        waitFor { lastAssistant()?.status == "Cancelled" }
        waitFor { compose.onAllNodesWithContentDescription("Зупинити генерацію").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
        val firstAnswerId = lastAssistant()!!.id
        release.countDown() // let the first (now-cancelled) request's body finally arrive; must change nothing
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("друге"), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("друге питання")
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Надіслати").performClick()
        compose.waitForIdle()
        repeat(4) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        waitFor { runBlocking { dao.history(c.id) }.lastOrNull { it.role == "assistant" }?.status == "Completed" }
        compose.waitForIdle()
        repeat(4) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        compose.waitForIdle()
        assertEquals("the stopped turn's own row stays Cancelled, not silently overwritten later", "Cancelled", runBlocking { dao.message(firstAnswerId) }!!.status)
        assertTrue("no stray 'Міркую…' shimmer anywhere once a later turn finished", compose.onAllNodesWithText("Міркую…").fetchSemanticsNodes().isEmpty())
        shot("40_temp_chat_no_zombie_thinking")
    }

    /** Same zombie-Thinking check, in an agent chat (the other device-reported scenario). */
    @Test
    fun stoppedTurnInAnAgentChatNeverStaysAZombieAfterALaterTurnCompletes() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val agent = Agent(id = "mark", name = "Марк AI", instruction = "i")
        val c = Conversation.agent(agent)
        runBlocking { dao.save(agent); dao.save(c); session.open(c.id) }
        val release = java.util.concurrent.CountDownLatch(1)
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) {
                release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                TestServer.sse(Fixtures.chunk("перше"), Fixtures.finish(), "[DONE]")
            } else MockResponse().setResponseCode(404)
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("перше питання")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        seen("Міркую…")
        compose.onNodeWithContentDescription("Зупинити генерацію").performClick()
        waitFor { lastAssistant()?.status == "Cancelled" }
        waitFor { compose.onAllNodesWithContentDescription("Зупинити генерацію").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
        val firstAnswerId = lastAssistant()!!.id
        release.countDown()
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("друге"), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("друге питання")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { runBlocking { dao.history(c.id) }.lastOrNull { it.role == "assistant" }?.status == "Completed" }
        compose.waitForIdle()
        repeat(4) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        compose.waitForIdle()
        assertEquals("Cancelled", runBlocking { dao.message(firstAnswerId) }!!.status)
        assertTrue(compose.onAllNodesWithText("Міркую…").fetchSemanticsNodes().isEmpty())
        shot("41_agent_chat_no_zombie_thinking")
    }

    /**
     * Same zombie check as above, but stopped mid TOOL CALL (not plain text streaming) — the more
     * literal shape of the "Марк AI" device report, which is an agent with tools. STOP while the
     * agent's own `generate_image` call is in flight, confirm Send returns and the old turn is
     * Cancelled, then send a second (plain) turn and confirm nothing from the first turn (its
     * "Працюю з інструментами…"/"Міркую…" shimmer) is still rendered once the second completes.
     */
    @Test
    fun stoppedTurnDuringAnAgentsToolCallNeverStaysAZombieAfterALaterTurnCompletes() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val agent = Agent(id = "mark", name = "Марк AI", instruction = "i", tools = "generate_image")
        val c = Conversation.agent(agent)
        runBlocking { dao.save(agent); dao.save(c); session.open(c.id) }
        TestServer.handler = { r ->
            if (r.path!!.contains("/images")) MockResponse().setBodyDelay(30, java.util.concurrent.TimeUnit.SECONDS).setBody("{}")
            else
                TestServer.sse(
                    JSONObject().put(
                        "choices",
                        JSONArray().put(
                            JSONObject().put("index", 0).put(
                                "delta",
                                JSONObject().put(
                                    "tool_calls",
                                    JSONArray().put(JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "generate_image").put("arguments", """{"prompt":"a red fox"}"""))),
                                ),
                            ),
                        ),
                    ).toString(),
                    Fixtures.finish("tool_calls"),
                    "[DONE]",
                )
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("намалюй лисицю")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { TestServer.requests.any { it.path!!.contains("/images") } }
        repeat(6) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Зупинити генерацію").performClick()
        // The Stop landed after the image request reached the provider: AMBIGUOUS, not a confirmed cancel.
        waitFor { lastAssistant()?.status == "Failed" }
        waitFor { compose.onAllNodesWithContentDescription("Зупинити генерацію").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
        val firstAnswerId = lastAssistant()!!.id
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("друге"), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("друге питання")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { runBlocking { dao.history(c.id) }.lastOrNull { it.role == "assistant" }?.status == "Completed" }
        compose.waitForIdle()
        repeat(4) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        compose.waitForIdle()
        assertEquals("Failed", runBlocking { dao.message(firstAnswerId) }!!.status)
        assertTrue(compose.onAllNodesWithText("Міркую…").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Працюю з інструментами…").fetchSemanticsNodes().isEmpty())
        shot("42_agent_tool_call_no_zombie_thinking")
    }

    /** TASKS #5: a text answer cut by process death shows "Генерацію перервано"; Retry replaces it in place, once, with no duplicate turn. */
    @Test
    fun interruptedTextAnswerRetriesInPlaceWithoutDuplicates() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Нова повна відповідь"), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        val c = Conversation(title = "Перерваний")
        val user = Message(conversationId = c.id, role = "user", text = "Розкажи про Карпати", created = 1_000)
        val cut = Message(conversationId = c.id, role = "assistant", status = "Streaming", text = "Карпати — це", created = 1_001, model = "anthropic/claude-opus-5.5", provider = "OpenRouter")
        runBlocking {
            dao.save(c)
            dao.save(user)
            dao.save(cut)
            session.open(c.id)
            jobDao.save(GenerationJob(id = "dead-text", conversationId = c.id, messageId = cut.id, requestMessageId = user.id, kind = GenerationJob.KIND_CHAT, provider = "OpenRouter", state = "GENERATING", created = 1_000, updated = 1_000))
            engine.reconcileInterrupted()
        }
        launch()
        seen("Генерацію перервано")
        assertEquals("partial text is kept on the interrupted answer", "Карпати — це", runBlocking { dao.message(cut.id)!! }.text)
        assertTrue("nothing was re-sent automatically", TestServer.requests.isEmpty())
        compose.onNodeWithContentDescription("Надіслати").assertExists()
        compose.onAllNodesWithText("Повторити").onFirst().performClick()
        waitFor { lastAssistant()?.status == "Completed" }
        assertEquals("Нова повна відповідь", lastAssistant()!!.text)
        val history = runBlocking { dao.history(c.id) }
        assertEquals("the user turn is reused, not duplicated", 1, history.count { it.role == "user" })
        assertEquals("the interrupted answer is replaced, not stacked", 1, history.count { it.role == "assistant" })
        assertEquals(1, TestServer.requests.count { it.path!!.endsWith("/chat/completions") })
        assertTrue(c.id !in engine.active.value)
        shot("36_interrupted_retry")
    }

    /** TASKS #9: `/clear` never reaches the model; the next request sees nothing from before the divider. */
    @Test
    fun clearCommandResetsTheChatContextWithoutSendingIt() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Відповідь."), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        val c = Conversation(title = "Старий чат")
        runBlocking {
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "СТАРИЙ-СЕКРЕТ-ZQ1", created = System.currentTimeMillis() - 10_000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "СТАРА-ВІДПОВІДЬ-ZQ2", created = System.currentTimeMillis() - 9_000))
            session.open(c.id)
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("/clear")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { compose.onAllNodesWithTag("context-reset").fetchSemanticsNodes().isNotEmpty() }
        seen("Контекст очищено")
        assertTrue("the command was not sent to a model", TestServer.requests.isEmpty())
        assertTrue("the thread stays on screen", runBlocking { dao.history(c.id) }.any { it.text == "СТАРИЙ-СЕКРЕТ-ZQ1" })
        assertTrue("the command is not stored as a user message", runBlocking { dao.history(c.id) }.none { it.role == "user" && it.text.startsWith("/clear") })
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Нове питання")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { lastAssistant()?.status == "Completed" && lastAssistant()?.text == "Відповідь." }
        val body = TestServer.requests.single { it.path!!.endsWith("/chat/completions") }.body.readUtf8()
        assertTrue(body.contains("Нове питання"))
        assertFalse("nothing from before /clear reaches the model", body.contains("ZQ1") || body.contains("ZQ2"))
        shot("37_context_cleared")
    }

    /** Device FAIL (dev.10): Deep Research with a fresh configuration and no search key shows no key error; an explicit keyless API backend does. */
    @Test
    fun deepResearchNeedsNoSearchKeyByDefault() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("searchBackend", "")
        }
        launch()
        clickDesc("Відкрити меню")
        compose.onAllNodesWithText("Deep Research").onLast().performClick()
        seen("Досліджень ще немає")
        assertTrue("no search-key error", compose.onAllNodesWithTag("search-config-error").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Tavily, Brave або Serper", substring = true).fetchSemanticsNodes().isEmpty())
        runBlocking { prefs.set("searchBackend", "Tavily") }
        waitFor { compose.onAllNodesWithTag("search-config-error").fetchSemanticsNodes().isNotEmpty() }
        shot("38_research_keyless_tavily")
    }

    private fun pngOf(w: Int, h: Int): String {
        val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(45, 212, 191))
        return java.util.Base64.getEncoder().encodeToString(java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
    }

    @Test
    fun imageGenerationCanvasContinuesInBackgroundAndTheNotificationOpensTheResult() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val release = java.util.concurrent.CountDownLatch(1)
        val png = pngOf(12, 8)
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/images")) {
                release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", png))).toString())
            } else TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]")
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("намалюй кота на даху")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { compose.onAllNodesWithTag("generation-canvas").fetchSemanticsNodes().isNotEmpty() && TestServer.requests.any { it.path!!.endsWith("/images") } }
        repeat(8) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(60)) }
        compose.waitForIdle()
        val canvas = compose.onNodeWithTag("generation-canvas").fetchSemanticsNode().boundsInRoot
        assertEquals("portrait 3:4 canvas", 0.75f, canvas.width / canvas.height, 0.02f)
        val density = compose.density.density
        // UI-77 (9.3.16): 80 % of the approved 300..370dp panel (240..296dp).
        assertTrue("the chat photo canvas is 80 % of the approved panel (240..296dp): ${canvas.width / density}dp",
            canvas.width >= 240f * density && canvas.width <= 296f * density)
        assertTrue("canvas fully above the composer", canvas.bottom <= composerTop())
        compose.onNodeWithTag("image-stage-status").assertIsDisplayed()
        val stageHeight = compose.onNodeWithTag("image-stage-status").fetchSemanticsNode().size.height
        assertEquals("one measured provider-wait line, not duplicated", 1,
            compose.onAllNodesWithTag("image-stage-status").fetchSemanticsNodes().size)
        // UI-62 removed (the user, 2026-11-05: «прибери цю кнопку там фраза знизу пливе»): the stage line is text alone, the
        // same height from its first frame to the photo, with no copy button that comes later and moves the words.
        waitFor { TestServer.requests.any { it.path!!.endsWith("/images") } }
        repeat(4) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(60)) }
        compose.waitForIdle()
        assertEquals("no copy button while the photo is made", 0, compose.onAllNodesWithTag("image-copy-prompt").fetchSemanticsNodes().size)
        assertEquals("the stage line keeps its height once the prompt is sent", stageHeight,
            compose.onNodeWithTag("image-stage-status").fetchSemanticsNode().size.height)
        // One short model name sits above the canvas; full provider/ID are in its details.
        seen("GPT Image 2.5 Flare")
        shot("35_image_generation_canvas")

        // Home: FlaK goes to the background while the provider is still working.
        val c = runBlocking { dao.conversations().first().single() }
        runBlocking { dao.save(Conversation(id = "other", title = "Інший чат")) }
        scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        release.countDown()
        waitFor { lastAssistant()?.let { JSONArray(it.images).length() == 1 && it.status == "Completed" } == true }
        val manager = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        // The per-conversation result and the group-summary notification share the RESULTS channel;
        // only the former (not a group summary) is the one this test taps.
        fun results() = manager.allNotifications.filter { it.channelId == dev.flak.ai.domain.background.Notifications.RESULTS && it.flags and android.app.Notification.FLAG_GROUP_SUMMARY == 0 }
        waitFor { results().isNotEmpty() }
        val posted = results().single()
        assertEquals(dev.flak.ai.data.AppLanguageSettings.text(app, R.string.notification_image_ready), posted.extras.getString("android.text"))
        assertEquals("the chat's own title, not the result type", c.title, posted.extras.getString("android.title"))
        // Meanwhile another chat became current; the notification must still open the right one.
        runBlocking { session.open("other") }
        scenario!!.close()

        // Tap the notification.
        val tap = org.robolectric.Shadows.shadowOf(posted.contentIntent).savedIntent
        scenario = ActivityScenario.launch(tap)
        compose.waitForIdle()
        waitFor { session.current.value == c.id }
        waitFor { compose.onAllNodesWithContentDescription("Згенероване зображення").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithTag("generation-canvas").fetchSemanticsNodes().isEmpty())
        val image = compose.onNodeWithContentDescription("Згенероване зображення").fetchSemanticsNode().boundsInRoot
        assertEquals("result card matches the image aspect ratio without empty letterbox bars", 1.5f, image.width / image.height, 0.02f)
        assertEquals("the original remains 12:8 and is fitted inside the card", 1.5f, dev.flak.ai.ui.chat.ImageBounds.ratio(lastAssistant()!!.images.let { JSONArray(it).getString(0).substringAfter('|') }) ?: 0f, 0.02f)
        assertTrue("result fully above the composer", image.bottom <= composerTop())
        shot("36_notification_opened_result")
    }

    @Test
    fun stoppingImageGenerationFoldsTheCanvasIntoOneCompactAmbiguousState() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val release = java.util.concurrent.CountDownLatch(1)
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/images")) {
                release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                MockResponse().setResponseCode(500)
            } else MockResponse().setResponseCode(404)
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("намалюй кота на даху")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { compose.onAllNodesWithTag("generation-canvas").fetchSemanticsNodes().isNotEmpty() && TestServer.requests.any { it.path!!.endsWith("/images") } }
        compose.onNodeWithContentDescription("Зупинити генерацію").performClick()
        // The Stop landed after the request reached the provider: AMBIGUOUS, not a confirmed cancel.
        waitFor { lastAssistant()?.status == "Failed" }
        waitFor { compose.onAllNodesWithTag("generation-canvas").fetchSemanticsNodes().isEmpty() }
        seen("Статус фото на сервері невідомий")
        assertEquals(1, compose.onAllNodesWithTag("failure-card").fetchSemanticsNodes().size)
        assertTrue("no second 'stopped' row", compose.onAllNodesWithText("Генерацію зупинено").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithContentDescription("Надіслати").assertExists()
        shot("37_image_stopped_ambiguous")
        release.countDown()
    }

    /**
     * BUG6 (device report): under a pure photo message (no visible text), "Гілка з цієї відповіді"
     * (branch) didn't work and "Копіювати відповідь" (copy) copied nothing meaningful — neither
     * belongs to an image with no text of its own. Both must disappear for an image-only message
     * while every other action (Поділитися, Деталі відповіді…) stays; the counterpart check that a
     * normal text message's action bar is unaffected is its own test below.
     */
    @Test
    fun imageOnlyMessageHidesBranchAndCopyButKeepsOtherActions() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val png = pngOf(4, 4)
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/images")) MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", png))).toString())
            else TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]")
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("намалюй кота на даху")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { lastAssistant()?.let { it.status == "Completed" && JSONArray(it.images).length() == 1 } == true }
        compose.waitForIdle()
        assertTrue("this message is genuinely image-only (no visible text)", lastAssistant()!!.text.isBlank())
        assertTrue("text copy makes no sense on a pure photo message", compose.onAllNodesWithContentDescription("Копіювати відповідь").fetchSemanticsNodes().isEmpty())
        assertFalse("image copy is available", compose.onAllNodesWithContentDescription("Копіювати зображення").fetchSemanticsNodes().isEmpty())
        assertFalse("image share is available", compose.onAllNodesWithContentDescription("Поділитися зображенням").fetchSemanticsNodes().isEmpty())
        // Branch/Info now live in the overflow menu (section 43 rework): open it to check contents.
        compose.onAllNodesWithContentDescription("Більше дій").onLast().performClick()
        assertTrue("branch doesn't work under a pure photo message", compose.onAllNodesWithText("Гілка з цієї відповіді").fetchSemanticsNodes().isEmpty())
        assertFalse("other image actions stay", compose.onAllNodesWithText("Деталі відповіді").fetchSemanticsNodes().isEmpty())
    }

    /**
     * Counterpart to [imageOnlyMessageHidesBranchAndCopyButKeepsOtherActions]: a normal text
     * answer's action bar (quick row plus overflow) keeps copy and branch. A fresh launch, rather
     * than reusing the image-only test's screen, since dismissing an already-open overflow popup
     * from a test is not reliably scriptable (an outside tap can land on unrelated content).
     */
    @Test
    fun textAnswerKeepsCopyAndBranchInTheActionArea() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        TestServer.handler = { TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]") }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Привіт")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { lastAssistant()?.status == "Completed" && lastAssistant()?.text?.isNotBlank() == true }
        waitFor { compose.onAllNodesWithContentDescription("Копіювати відповідь").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        assertFalse("copy stays on a text answer", compose.onAllNodesWithContentDescription("Копіювати відповідь").fetchSemanticsNodes().isEmpty())
        compose.onAllNodesWithContentDescription("Більше дій").onLast().performClick()
        assertFalse("branch stays on a text answer", compose.onAllNodesWithText("Гілка з цієї відповіді").fetchSemanticsNodes().isEmpty())
    }

    /**
     * dev.20 section 44: message feedback (👍/👎) must be real, persisted UI state — selected vs
     * unselected, surviving recomposition — not decorative. Tapping the same value again clears it
     * (no external analytics/upload; this app has no such infra).
     */
    @Test
    fun tappingThumbsUpTogglesPersistedFeedbackAndTappingAgainClearsIt() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        TestServer.handler = { TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]") }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Привіт")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { lastAssistant()?.status == "Completed" && lastAssistant()?.text?.isNotBlank() == true }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Більше дій").onLast().performClick()
        compose.onNodeWithText("Гарна відповідь").performClick()
        waitFor { lastAssistant()?.feedback == "up" }
        assertEquals("up", lastAssistant()!!.feedback)
        compose.onAllNodesWithContentDescription("Більше дій").onLast().performClick()
        compose.onNodeWithText("Погана відповідь").performClick()
        waitFor { lastAssistant()?.feedback == "down" }
        assertEquals("switching to the opposite value replaces it, never both at once", "down", lastAssistant()!!.feedback)
        compose.onAllNodesWithContentDescription("Більше дій").onLast().performClick()
        compose.onNodeWithText("Погана відповідь").performClick()
        waitFor { lastAssistant()?.feedback == "" }
        assertEquals("tapping the already-selected value again clears it", "", lastAssistant()!!.feedback)
    }

    /**
     * dev.20 section 47: Read Aloud — start/stop lifecycle, no duplicate simultaneous playback.
     * Uses Robolectric's TextToSpeech shadow rather than a real device engine.
     */
    @Test
    fun readAloudStartsAndTappingAgainStopsIt() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        TestServer.handler = { TestServer.sse(Fixtures.chunk("Привіт, як справи?"), Fixtures.finish(), "[DONE]") }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Привіт")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { lastAssistant()?.status == "Completed" && lastAssistant()?.text?.isNotBlank() == true }
        // Room can commit before its Flow reaches the Compose list on a busy shared Robolectric run.
        waitFor { compose.onAllNodesWithTag("chat-list").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("chat-list").performScrollToNode(hasTestTag("assistant-message"))
        compose.onNodeWithContentDescription("Читати вголос").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Зупинити читання").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Читати вголос").assertIsDisplayed()
    }

    @Test
    fun notificationPermissionIsOfferedInContextOnlyOnce() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("notificationsAsked", "")
        }
        TestServer.handler = { TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]") }
        launch()
        assertTrue("never at first launch", posted.none { it.startsWith("Сповіщати") })
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Привіт")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { posted.any { it.startsWith("Сповіщати, коли зображення чи відповідь готові") } }
        seen("Дозволити")
        shot("38_notification_offer")
        waitFor { lastAssistant()?.status == "Completed" }
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Ще раз")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { runBlocking { dao.search("Ще раз").isNotEmpty() } }
        assertEquals(1, posted.count { it.startsWith("Сповіщати") })
    }

    @Test
    fun characterReferenceFilesShowPreviewNameTypeSizeAndCanBeRemoved() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            characters.save(dev.flak.ai.data.Character(id = "mira", name = "Character 7"))
            referenceStore.add("mira", "face.png", android.util.Base64.decode(pngOf(12, 12), android.util.Base64.DEFAULT), "image/png")
            referenceStore.add("mira", "biography.md", "# Біографія\nCharacter 7 народилася у Львові, працює реставраторкою.".toByteArray(), "text/markdown")
        }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithText("Персонажі").performClick()
        // The list comes from Room asynchronously: clicking before it arrived failed in full runs.
        waitFor { compose.onAllNodesWithText("Character 7").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Character 7").performClick()
        waitFor { compose.onAllNodesWithText("Зовнішність").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Зовнішність").performScrollTo().performClick()
        seen("biography.md")
        seen("face.png")
        seen("MD", substring = true)
        seen("Character 7 народилася у Львові", substring = true)
        assertEquals(2, compose.onAllNodesWithTag("character-reference").fetchSemanticsNodes().size)
        compose.onNodeWithText("Додати файли").assertIsDisplayed()
        shot("39_character_reference_files")
        compose.onNodeWithContentDescription("Дії з файлом biography.md").performClick()
        compose.onNodeWithText("Замінити").assertIsDisplayed()
        compose.onNodeWithText("Видалити").performClick()
        waitFor { runBlocking { characters.references("mira").size == 1 } }
        waitFor { compose.onAllNodesWithText("biography.md").fetchSemanticsNodes().isEmpty() }
    }

    /**
     * UI-21: switching a photo keeps the user where they are. A warning on top of the «Зовнішність» tab comes and goes with the
     * switch, and the list kept the place, not the block: the user was moved on to «Інше» and the description (Pixel 10, 2026-10-19).
     */
    @Test
    fun switchingAPhotoKeepsTheTabWhereTheUserIs() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            characters.save(dev.flak.ai.data.Character(id = "lina2", name = "Character 5"))
            (1..8).forEach { i ->
                val ref = referenceStore.add("lina2", "p$i.png", android.util.Base64.decode(pngOf(10 + i, 10 + i), android.util.Base64.DEFAULT), "image/png")
                if (i < 8) characters.save(ref.copy(enabled = false))
            }
        }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithText("Персонажі").performClick()
        waitFor { compose.onAllNodesWithText("Character 5").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Character 5").performClick()
        waitFor { compose.onAllNodesWithText("Зовнішність").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Зовнішність").performScrollTo().performClick()
        waitFor { compose.onAllNodesWithContentDescription("Використовувати p8.png").fetchSemanticsNodes().isNotEmpty() }
        val switch = compose.onNodeWithContentDescription("Використовувати p8.png").performScrollTo()
        compose.waitForIdle()
        val before = switch.fetchSemanticsNode().boundsInRoot.top
        assertTrue("no warning yet: one photo is on", compose.onAllNodesWithTag("no-identity-warning").fetchSemanticsNodes().isEmpty())
        switch.performClick()
        waitFor { runBlocking { characters.references("lina2").none { it.enabled } } }
        compose.waitForIdle()
        val after = compose.onNodeWithContentDescription("Використовувати p8.png").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        assertEquals("the switched photo stays where it was", before, after, 4f)
    }

    /** Simulates the on-screen keyboard: IME insets dispatched to the window (Robolectric has no IME). */
    private fun keyboard(heightPx: Int) {
        scenario!!.onActivity { a ->
            val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
            val insets = androidx.core.view.WindowInsetsCompat.Builder().setInsets(ime, androidx.core.graphics.Insets.of(0, 0, 0, heightPx)).setVisible(ime, heightPx > 0).build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(a.window.decorView, insets)
        }
        repeat(4) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }
        compose.waitForIdle()
    }

    @Test
    fun withTheKeyboardOpenWaitingAndStreamingStayAboveTheComposerAndClosingItDoesNotJump() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val c = Conversation(title = "Довга розмова", chatConfig = ChatConfig(tools = false).toJson())
            dao.save(c)
            repeat(4) { i ->
                dao.save(Message(conversationId = c.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь $i\n\n" + "Довгий абзац відповіді. ".repeat(30), created = 1001L + i * 2))
            }
            session.open(c.id)
        }
        val release = java.util.concurrent.CountDownLatch(1)
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) {
                release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                TestServer.sse(Fixtures.chunk("ПЕРШИЙ ФРАГМЕНТ\n\n"), *Array(300) { Fixtures.chunk("слово ") }, Fixtures.finish(), "[DONE]").throttleBody(256, 200, java.util.concurrent.TimeUnit.MILLISECONDS)
            } else MockResponse().setResponseCode(404)
        }
        launch()
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom
        val composerBefore = composerTop()
        compose.onNodeWithContentDescription("Повідомлення").performClick()
        keyboard(900)
        val composerBox = compose.onNodeWithTag("composer", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("composer moved above the keyboard", composerBox.top < composerBefore - 600)
        assertTrue("composer not under the keyboard", composerBox.bottom <= screen - 900 + 1)
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Питання з клавіатурою")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        // The request has reached the server, which holds the answer: waiting for the first token.
        seen("Міркую…")
        waitFor { lastAssistantBottom() <= composerTop() }
        assertTrue(compose.onNodeWithText("Міркую…", substring = true).fetchSemanticsNode().boundsInRoot.bottom <= composerTop())
        shot("40_keyboard_waiting")
        release.countDown()
        waitFor { lastAssistant()?.status == "Streaming" && lastAssistant()?.text.orEmpty().length > 40 }
        repeat(6) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        waitFor { lastAssistantBottom() <= composerTop() }
        shot("41_keyboard_streaming")
        compose.onNodeWithContentDescription("Зупинити генерацію").performClick()
        waitFor { lastAssistant()?.status == "Cancelled" }
        waitFor { compose.onAllNodesWithContentDescription("Надіслати").fetchSemanticsNodes().isNotEmpty() }
        // Close the keyboard: the sent message stays where it stands at the top, the reply under it (rc.32, after ChatGPT:
        // the turn is anchored at its question; before, the thread was pinned to its end above the composer).
        val anchorOpen = sentTop("Питання з клавіатурою")
        keyboard(0)
        waitFor { composerTop() > composerBefore - 5 }
        repeat(3) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        assertTrue("last message still above the composer", composerTop() - lastAssistantBottom() >= 0)
        assertEquals("no jump when the keyboard closes", anchorOpen, sentTop("Питання з клавіатурою"), 3f)
        shot("42_keyboard_closed")
    }

    // Reported bug (3rd re-report): a large code block plus the assistant action bar (copy /
    // retry / share) must both be fully visible above the composer at rest, WITHOUT sending a
    // next message — i.e. lastMessage.bottom <= composer.top AND actionBar.bottom <= composer.top.
    // The message here is seeded directly (not streamed) and the conversation is opened fresh, so
    // this exercises the "load an already-completed long answer" path, not just the streaming
    // auto-follow path covered by the tests above.
    @Test
    fun completedMessageWithLargeCodeBlockLeavesLastLineAndActionBarAboveTheComposer() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val c = Conversation(id = "code", title = "Код")
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Покажи довгий приклад коду", created = System.currentTimeMillis() - 5000))
            val code = (1..120).joinToString("\n") { "    val line$it = $it // some code to make this block tall" }
            val text = "Ось приклад:\n\n```kotlin\nfun example() {\n$code\n}\n```\n\nОсь і кінець відповіді після блоку коду."
            dao.save(Message(conversationId = c.id, role = "assistant", text = text, status = "Completed", created = System.currentTimeMillis() - 4000))
            session.open(c.id)
        }
        launch()
        waitFor { compose.onAllNodesWithTag("assistant-message").fetchSemanticsNodes().isNotEmpty() }
        // Let layout settle fully (no next message is ever sent in this test).
        repeat(5) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        compose.waitForIdle()
        waitFor { lastAssistantBottom() <= composerTop() }
        assertTrue("last line of the long code-block answer is above the composer", lastAssistantBottom() <= composerTop())
        val copyBottom = compose.onAllNodesWithContentDescription("Копіювати відповідь").fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
        val shareBottom = compose.onAllNodesWithContentDescription("Поділитися").fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
        assertTrue("copy action is above the composer", copyBottom <= composerTop())
        assertTrue("share action is above the composer", shareBottom <= composerTop())
        shot("53_code_block_action_bar_above_composer")
    }

    @Test
    fun waitingForTheFirstTokenShowsThinkingNotConnecting() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        val release = java.util.concurrent.CountDownLatch(1)
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) {
                // The request reached the server; the model "thinks" until released.
                release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                TestServer.sse(Fixtures.chunk("Відповідь після роздумів."), Fixtures.finish(), "[DONE]")
            } else MockResponse().setResponseCode(404)
        }
        launch()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Подумай добре")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { lastAssistant()?.status == "Thinking" }
        seen("Міркую…")
        assertTrue("no «Підключення…» while the model thinks", compose.onAllNodesWithText("Підключення…").fetchSemanticsNodes().isEmpty())
        shot("43_thinking_not_connecting")
        release.countDown()
        waitFor { lastAssistant()?.status == "Completed" }
    }

    @Test
    fun imageSettingsOfferAdaptationAndFidelityModes() {
        runBlocking { Fixtures.seedProvider(dao, prefs); prefs.set("theme", "Dark") }
        launch()
        clickDesc("Відкрити меню")
        compose.onNodeWithContentDescription("Налаштування").performClick()
        seen("Провайдери")
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Модель і параметри за замовчуванням"))
        compose.onNodeWithText("Модель і параметри за замовчуванням").performClick()
        seen("Адаптація запиту")
        seen("Точність генерації")
        assertTrue("historical image settings use explicit choices", compose.onAllNodes(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.RadioButton)).fetchSemanticsNodes().isNotEmpty())
        shot("44_image_adaptation_settings")
        compose.onNode(hasText("Вимкнено") and hasAnyAncestor(hasTestTag("choice-Адаптація запиту"))).performClick()
        compose.onNode(hasText("Точно") and hasAnyAncestor(hasTestTag("choice-Точність генерації"))).performClick()
        waitFor { runBlocking { prefs.values.first().let { it["promptAdaptation"] == "OFF" && it["imageFidelity"] == "STRICT" } } }
        shot("45_adaptation_info")
    }

    @Test
    fun ordinaryAndCharacterRepliesUseDocumentAndUserBubble() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val character = Character(id = "bubble-character", name = "Character 2", avatar = "🌿")
            characters.save(character)
            val c = Conversation.character(character)
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Привіт", created = System.currentTimeMillis() - 5000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Привіт!", status = "Completed", created = System.currentTimeMillis() - 4000))
            session.open(c.id)
        }
        launch()
        waitFor { compose.onAllNodesWithTag("assistant-content").fetchSemanticsNodes().isNotEmpty() }
        val incoming = compose.onNodeWithTag("assistant-content").fetchSemanticsNode().boundsInRoot
        val outgoing = compose.onNodeWithTag("user-bubble").fetchSemanticsNode().boundsInRoot
        val screenWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        assertTrue("assistant document starts left of the user bubble", incoming.left < outgoing.left)
        assertTrue("outgoing bubble is on the right", outgoing.right > screenWidth * 0.75f)
        assertTrue("assistant document uses the readable column", incoming.width > screenWidth * 0.8f)
        assertTrue("short user turn wraps content", outgoing.width < screenWidth * 0.6f)
        assertTrue(markdownTexts().any { it.contains("Привіт!") })
        shot("assistant_document_character")
        runBlocking {
            val c = Conversation(id = "ordinary-bubble", title = "Звичайний чат")
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Так", created = System.currentTimeMillis() - 3000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Гаразд", status = "Completed", created = System.currentTimeMillis() - 2000))
            session.open(c.id)
        }
        waitFor { markdownTexts().any { it.contains("Гаразд") } }
        assertTrue(compose.onNodeWithTag("assistant-content").fetchSemanticsNode().boundsInRoot.width > screenWidth * 0.8f)
    }

    @Test
    fun closingImageViewerKeepsScrolledAwayChatAnchor() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val path = File(context.filesDir, "media/viewer-anchor-test.png").apply {
            parentFile!!.mkdirs()
            val bitmap = android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888)
            outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }.absolutePath
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val c = Conversation(id = "viewer-anchor", title = "Фото")
            dao.save(c)
            val start = System.currentTimeMillis() - 60_000
            repeat(22) { i ->
                dao.save(Message(conversationId = c.id, role = "user", text = if (i == 8) "Якір перегляду" else "Повідомлення $i",
                    images = if (i == 8) JSONArray().put("test|$path").toString() else "[]", created = start + i * 1000L))
            }
            session.open(c.id)
        }
        launch()
        waitFor { compose.onAllNodesWithTag("chat-list", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("chat-list", useUnmergedTree = true).performScrollToIndex(8)
        val before = compose.onNodeWithText("Якір перегляду").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithContentDescription("Вкладене зображення").performClick()
        seen("1 / 1")
        compose.onNodeWithContentDescription("Назад").performClick()
        waitFor { compose.onAllNodesWithText("Якір перегляду").fetchSemanticsNodes().isNotEmpty() }
        val after = compose.onNodeWithText("Якір перегляду").fetchSemanticsNode().boundsInRoot.top
        assertEquals("viewer close must preserve the visible chat anchor", before, after, 2f)
    }

    @Test
    fun chatImageViewerSwipesAcrossAllPhotosInConversation() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        fun imgFile(name: String): String = File(context.filesDir, "media/$name").apply {
            parentFile!!.mkdirs()
            val bitmap = android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888)
            outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }.absolutePath
        val p1 = imgFile("chat-swipe-1.png")
        val p2 = imgFile("chat-swipe-2.png")
        val p3 = imgFile("chat-swipe-3.png")
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val c = Conversation(id = "viewer-swipe-chat", title = "Галерея чату")
            dao.save(c)
            val now = System.currentTimeMillis()
            dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", text = "Фото 1",
                images = JSONArray().put("image/png|$p1").toString(), created = now - 3000L))
            dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", text = "Фото 2",
                images = JSONArray().put("image/png|$p2").toString(), created = now - 2000L))
            dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", text = "Фото 3",
                images = JSONArray().put("image/png|$p3").toString(), created = now - 1000L))
            session.open(c.id)
        }
        launch()
        waitFor { compose.onAllNodesWithContentDescription("Згенероване зображення").fetchSemanticsNodes().size >= 2 }
        compose.onAllNodesWithContentDescription("Згенероване зображення").onLast().performClick()
        seen("3 / 3")
        compose.onNodeWithTag("viewer-pager").performTouchInput { swipeRight() }
        seen("2 / 3")
        compose.onNodeWithTag("viewer-pager").performTouchInput { swipeRight() }
        seen("1 / 3")
        compose.onNodeWithTag("viewer-pager").performTouchInput { swipeLeft() }
        seen("2 / 3")
    }

    /** Texts of the reply's Markdown: Android TextViews (outside Compose semantics) and Compose prose (ComposeProse). */
    private fun markdownTexts(): List<String> {
        val out = mutableListOf<String>()
        scenario!!.onActivity { a ->
            fun walk(v: android.view.View) {
                if (v is android.widget.TextView && v.isShown) out += v.text.toString()
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(a.window.decorView)
        }
        return out + compose.composeProseTexts()
    }

    private fun clipboard(): String =
        (ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString().orEmpty()

    private fun openDrawer() {
        clickDesc("Відкрити меню")
        compose.waitForIdle()
    }

    /**
     * Clicks the one node with this content description in the merged (TalkBack) tree. When it is
     * not there, both trees are printed first, so an intermittent CI failure shows the real screen.
     */
    private fun clickDesc(desc: String) {
        compose.waitForIdle()
        if (compose.onAllNodesWithContentDescription(desc).fetchSemanticsNodes().size != 1) dumpTrees("'$desc'")
        compose.onNodeWithContentDescription(desc).performClick()
    }

    private fun top(text: String) = compose.onAllNodesWithText(text).onFirst().fetchSemanticsNode().boundsInRoot.top

    @Test
    fun pinnedChatsHaveTheirOwnSectionAndKeepTheirOrder() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            listOf("Альфа", "Бета", "Гамма").forEachIndexed { i, t ->
                val c = Conversation(title = t, updated = 1000L + i)
                dao.save(c)
                dao.save(Message(conversationId = c.id, role = "user", text = t))
            }
        }
        launch()
        openDrawer()
        fun pin(title: String) {
            compose.onNodeWithText(title).performTouchInput { longClick() }
            compose.onNodeWithText("Закріпити").performClick()
            compose.waitForIdle()
        }
        pin("Бета")
        pin("Альфа")
        waitFor { runBlocking { dao.conversations().first().count { it.pinned } == 2 } }
        seen("Закріплені")
        // Pinned first, in pin order (last pinned on top); then the recent ones.
        assertTrue(top("Закріплені") < top("Альфа"))
        assertTrue(top("Альфа") < top("Бета"))
        assertTrue(top("Бета") < top("Нещодавні"))
        assertTrue(top("Нещодавні") < top("Гамма"))
        compose.onAllNodes(hasContentDescription("Закріплено")).assertCountEquals(2)
        shot("46_pinned_chats")
        // New activity in the other pinned chat does not reorder the section.
        runBlocking { dao.conversations().first().first { it.title == "Бета" }.let { dao.save(it.copy(updated = System.currentTimeMillis())) } }
        compose.waitForIdle()
        assertTrue(top("Альфа") < top("Бета"))
    }

    @Test
    fun temporaryChatIsMarkedHiddenFromHistoryAndDeletedWhenLeft() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Нікому не скажу."), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        launch()
        openDrawer()
        compose.onNodeWithText("Новий чат").performTouchInput { longClick() }
        // The drawer closes and the temporary chat opens over a few frames: waited for, not read in the first one (under the full
        // suite's load it was not there yet, 2026-10-21).
        waitFor { runCatching { compose.onNodeWithText("Тимчасовий чат").assertIsDisplayed() }.isSuccess }
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Секретне питання")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { lastAssistant()?.status == "Completed" }
        val c = runBlocking { dao.conversations().first().single() }
        assertTrue(c.incognito)
        shot("47_temporary_chat")
        openDrawer()
        seen("Новий чат")
        assertTrue("not in history", compose.onAllNodes(hasTestTag("drawer-chat") and hasText("Секретне питання", substring = true)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Новий чат").performClick()
        seen("Закрити тимчасовий чат")
        seen("Його історію буде видалено.")
        shot("48_close_temporary_chat")
        compose.onNodeWithText("Закрити").performClick()
        waitFor { runBlocking { dao.conversation(c.id) == null } }
        assertTrue(runBlocking { dao.history(c.id).isEmpty() })
        waitFor { compose.onAllNodesWithContentDescription("Тимчасовий чат").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun chatSettingsChangeOnlyThisChatAndCanReturnToGlobal() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("promptAdaptation", "SAFE")
            val c = Conversation(id = "own", title = "Свій чат")
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Привіт"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Вітаю!"))
            session.open(c.id)
        }
        launch()
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        compose.onNodeWithText("Налаштування чату").performClick()
        seen("Цей чат використовує глобальні налаштування", substring = true)
        compose.onNode(hasText("Вимкнено") and hasAnyAncestor(hasTestTag("chat-choice-Адаптація запиту на зображення"))).performClick()
        waitFor { runBlocking { dao.conversation("own")!!.config.adaptation == "OFF" } }
        assertEquals("the global default is untouched", "SAFE", runBlocking { prefs.values.first()["promptAdaptation"] })
        compose.onNode(hasText("Вимкнено") and hasAnyAncestor(hasTestTag("chat-choice-Пошук в інтернеті"))).performScrollTo().performClick()
        waitFor { runBlocking { dao.conversation("own")!!.config.web == false } }
        seen("У чату є власні налаштування", substring = true)
        shot("49_chat_settings")
        compose.onNodeWithText("Як у глобальних налаштуваннях").performScrollTo().performClick()
        waitFor { runBlocking { dao.conversation("own")!!.config.inheritsEverything } }
    }

    @Test
    fun internalStateNeverReachesTheChat() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            // Stored before the fix: shown without the block too.
            val c = Conversation(id = "old", title = "Роль")
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Як ти?", created = System.currentTimeMillis() - 5000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "<internal_state>\nmood: сонна\n</internal_state>\n\nТрохи сонна, але рада тебе чути.", created = System.currentTimeMillis() - 4000))
            session.open(c.id)
        }
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions"))
                TestServer.sse(Fixtures.chunk("<inter"), Fixtures.chunk("nal_state>\nmood: втомлена\nenergy: 3\n"), Fixtures.chunk("</internal_state>\n\n"), Fixtures.chunk("Привіт! "), Fixtures.chunk("Я тут."), Fixtures.finish(), "[DONE]")
            else MockResponse().setResponseCode(404)
        }
        launch()
        waitFor { markdownTexts().any { it.contains("Трохи сонна, але рада тебе чути.") } }
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("А зараз?")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor { lastAssistant()?.status == "Completed" }
        waitFor { markdownTexts().any { it.contains("Привіт! Я тут.") } }
        assertTrue("no service block in the UI", markdownTexts().none { it.contains("internal_state") || it.contains("mood:") })
        val answer = lastAssistant()!!
        assertEquals("Привіт! Я тут.", answer.text)
        assertFalse("private state is never persisted", org.json.JSONObject(answer.meta).has("hidden"))
        shot("50_hidden_state")
        // Old stored private blocks must not reach the model either.
        val sent = TestServer.requests.last { it.path!!.endsWith("/chat/completions") }.body.clone().readUtf8()
        assertFalse(sent.contains("mood: сонна"))
    }

    @Test
    fun acceptanceLongChatKeyboardStreamingGrowingComposerAndNoHiddenState() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val c = Conversation(title = "Довга розмова", chatConfig = ChatConfig(tools = false).toJson())
            dao.save(c)
            repeat(6) { i ->
                dao.save(Message(conversationId = c.id, role = "user", text = "Питання $i", created = 1000L + i * 2))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Відповідь $i\n\n" + "Довгий абзац відповіді. ".repeat(40), created = 1001L + i * 2))
            }
            session.open(c.id)
        }
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions"))
                TestServer.sse(Fixtures.chunk("<internal_state>настрій: уважна</internal_state>\n\n"), Fixtures.chunk("ПОЧАТОК\n\n"), *Array(250) { Fixtures.chunk("слово ") }, Fixtures.chunk("\n\nКІНЕЦЬ"), Fixtures.finish(), "[DONE]").throttleBody(512, 150, java.util.concurrent.TimeUnit.MILLISECONDS)
            else MockResponse().setResponseCode(404)
        }
        launch()
        // 1–2: long chat, keyboard open.
        compose.onNodeWithContentDescription("Повідомлення").performClick()
        keyboard(900)
        // 3–4: send, stream.
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("Розкажи докладно")
        compose.onNodeWithContentDescription("Надіслати").performClick()
        waitFor(20_000) { lastAssistant()?.status == "Streaming" && lastAssistant()?.text.orEmpty().length > 200 }
        // 5: the turn is anchored at its question (rc.32, after ChatGPT): the message stays at the top while the answer grows
        // under it, past the composer when it is taller than the screen; «До останнього повідомлення» (shown then) takes the
        // reader to its end, above the composer.
        val asked = sentTop("Розкажи докладно")
        waitFor(20_000) { lastAssistant()?.status == "Completed" }
        repeat(5) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        assertEquals("the question stayed at the top while the answer streamed", asked, sentTop("Розкажи докладно"), 3f)
        if (lastAssistantBottom() > composerTop()) {
            waitFor { compose.onAllNodesWithContentDescription("До останнього повідомлення").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("До останнього повідомлення").performClick()
        }
        waitFor { lastAssistantBottom() <= composerTop() }
        // 6: no service block anywhere.
        assertTrue(markdownTexts().none { it.contains("internal_state") || it.contains("настрій: уважна") })
        assertTrue(lastAssistant()!!.text.startsWith("ПОЧАТОК"))
        shot("51_acceptance_streamed_above_composer")
        // 7: the composer grows by several lines — the thread is not covered.
        val before = composerTop()
        compose.onNodeWithContentDescription("Повідомлення").performTextInput("рядок 1\nрядок 2\nрядок 3\nрядок 4")
        waitFor { composerTop() < before - 20 }
        waitFor { lastAssistantBottom() <= composerTop() }
        shot("52_acceptance_multiline_composer")
        // 8: keyboard closes — nothing on screen jumps: the reply's text stays where the reader has it (rc.32: the turn is
        // anchored at its question; a long reply holds its place instead of following its end).
        // Taken to the end of a long answer, the question is off the screen: then the end of the answer keeps its place above
        // the composer.
        val questionShown = compose.onAllNodesWithText("Розкажи докладно", useUnmergedTree = true).fetchSemanticsNodes()
            .any { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null } == null }
        val anchorOpen = if (questionShown) sentTop("Розкажи докладно") else composerTop() - lastAssistantBottom()
        keyboard(0)
        waitFor { composerTop() > before }
        repeat(3) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }
        assertTrue(composerTop() - lastAssistantBottom() >= 0)
        assertEquals("no jump when the keyboard closes", anchorOpen, if (questionShown) sentTop("Розкажи докладно") else composerTop() - lastAssistantBottom(), 3f)
    }

    @Test
    fun promptInspectorIsAThinCollapsedDisclosure() {
        val image = runBlocking { File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/inspect.png").apply { parentFile!!.mkdirs(); writeBytes(tinyPng()) } }
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            val c = Conversation(id = "img", title = "Кухня")
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "Character 2 в білій майці на кухні", created = System.currentTimeMillis() - 5000))
            val visual =
                org.json.JSONObject()
                    .put("rawRequest", "Character 2 в білій майці на кухні")
                    .put("prompt", "Adult woman wearing a white sleeveless tank top in a bright home kitchen")
                    .put("adaptation", org.json.JSONObject().put("mode", "SAFE").put("original", "Adult woman in a white tank top in a kitchen").put("adapted", "Adult woman wearing a white sleeveless tank top in a bright home kitchen").put("changed", true).put("reasons", org.json.JSONArray(listOf("colloquial wording made precise"))).put("afterBlock", false))
                    .put("referenceTags", org.json.JSONObject().put("FACE", 2).put("OUTFIT", 1))
            dao.save(Message(conversationId = c.id, role = "assistant", images = org.json.JSONArray().put("image/png|${image.absolutePath}").toString(), meta = org.json.JSONObject().put("mode", "image").put("visual", visual).toString(), created = System.currentTimeMillis() - 4000))
            session.open(c.id)
        }
        launch()
        waitFor { compose.onAllNodesWithTag("prompt-disclosure").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("prompt-disclosure").assertIsDisplayed()
        // Collapsed by default: no prompt text, no extra row.
        assertTrue(compose.onAllNodesWithText("Фінальний промпт").fetchSemanticsNodes().isEmpty())
        val actionsCenter = compose.onNodeWithContentDescription("Більше дій").fetchSemanticsNode().boundsInRoot.center.y
        assertEquals("centered in the action row", actionsCenter, compose.onNodeWithTag("prompt-disclosure").fetchSemanticsNode().boundsInRoot.center.y, 2f)
        shot("53_prompt_inspector_collapsed")
        compose.onNodeWithTag("prompt-disclosure").performClick()
        seen("Оригінал")
        seen("Фінальний промпт")
        seen("Adult woman wearing a white sleeveless tank top in a bright home kitchen")
        seen("Безпечно", substring = true)
        seen("Референси: 3", substring = true)
        seen("Обличчя: 2", substring = true)
        shot("54_prompt_inspector_open")
        compose.onNodeWithText("Копіювати фінальний промпт").performClick()
        assertEquals("Adult woman wearing a white sleeveless tank top in a bright home kitchen", clipboard())
        compose.onNodeWithTag("prompt-disclosure").performClick()
        waitFor { compose.onAllNodesWithText("Фінальний промпт").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun aboutShowsTheBuildVersionAndDiagnosticsCopyWithoutSecrets() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        credentials.put("or", "sk-or-very-secret")
        launch()
        openDrawer()
        compose.onNodeWithContentDescription("Налаштування").performClick()
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Про застосунок"))
        compose.onNodeWithText("Про застосунок").performClick()
        seen("Версія ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        seen("Що нового в ${BuildConfig.VERSION_NAME}")
        seen("Оновлення")
        seen("джерело не налаштовано")
        shot("55_about")
        compose.onNodeWithText("Копіювати версію").performClick()
        assertEquals("FlaK ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", clipboard())
        compose.onNodeWithContentDescription("Назад").performClick()
        waitFor { compose.onAllNodesWithText("Копіювати версію").fetchSemanticsNodes().isEmpty() }
        if (compose.onAllNodesWithContentDescription("Dismiss").fetchSemanticsNodes().isNotEmpty())
            compose.onAllNodesWithContentDescription("Dismiss").onFirst().performClick()
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Розробник"))
        compose.onNodeWithText("Розробник").performClick()
        seen("Діагностика")
        waitFor { compose.onAllNodesWithText("Версія FlaK").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Версія FlaK").performScrollTo()
        seen("Версія FlaK")
        seen("Тип збірки")
        seen("Остання мережева помилка")
        shot("56_diagnostics")
        compose.onNodeWithText("Копіювати діагностику").performScrollTo().performClick()
        waitFor { clipboard().startsWith("FlaK diagnostics") }
        assertTrue(clipboard().contains("FlaK version: ${BuildConfig.VERSION_NAME}"))
        assertFalse(clipboard().contains("sk-or"))
    }

    @Test
    fun whatsNewIsShownOnceAfterAnUpdate() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("whatsNewSeen", "0.9.0-dev.1")
        }
        launch()
        seen("Що нового у ${BuildConfig.VERSION_NAME}")
        seen("Твій ШІ. Твої правила. Твоя свобода.")
        assertTrue("release tagline should render cleanly without raw markdown '>'", compose.onAllNodes(hasText("> ", substring = true)).fetchSemanticsNodes().isEmpty())
        assertTrue("sub-bullets should use bullet rows instead of literal '- ' text prefixes", compose.onAllNodes(hasText("- ", substring = true)).fetchSemanticsNodes().none { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.trimStart().startsWith("- ") } == true
        })
        shot("57_whats_new")
        compose.onNodeWithText("Зрозуміло").performClick()
        waitFor { runBlocking { prefs.values.first()["whatsNewSeen"] == BuildConfig.VERSION_NAME } }
        waitFor { compose.onAllNodesWithText("Що нового у ${BuildConfig.VERSION_NAME}").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun whatsNewIgnoresOutsideTapAndBackShowsItAgainOnNextLaunch() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            prefs.set("whatsNewSeen", "0.9.0-dev.1")
        }
        launch()
        seen("Що нового у ${BuildConfig.VERSION_NAME}")
        waitFor { org.robolectric.shadows.ShadowDialog.getLatestDialog() != null }
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()!!

        // Tapping outside the dialog does not dismiss it or mark the version as seen.
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (action in listOf(
                android.view.MotionEvent.ACTION_OUTSIDE,
                android.view.MotionEvent.ACTION_DOWN,
                android.view.MotionEvent.ACTION_UP,
            )) {
                val ev = android.view.MotionEvent.obtain(0L, 0L, action, -20f, -20f, 0)
                try {
                    dialog.onTouchEvent(ev)
                } finally {
                    ev.recycle()
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("whats-new").assertIsDisplayed()
        assertEquals("0.9.0-dev.1", runBlocking { prefs.values.first()["whatsNewSeen"] })

        // System Back closes the dialog for this launch without marking it seen.
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
            when (dialog) {
                is androidx.activity.ComponentDialog -> dialog.onBackPressedDispatcher.onBackPressed()
                else -> @Suppress("DEPRECATION") dialog.onBackPressed()
            }
        }
        waitFor { compose.onAllNodesWithTag("whats-new").fetchSemanticsNodes().isEmpty() }
        assertEquals("0.9.0-dev.1", runBlocking { prefs.values.first()["whatsNewSeen"] })

        // On the next launch, "Що нового" opens again until explicitly acknowledged by button.
        scenario?.close()
        scenario = null
        launch()
        seen("Що нового у ${BuildConfig.VERSION_NAME}")
        compose.onNodeWithText("Зрозуміло").performClick()
        waitFor { runBlocking { prefs.values.first()["whatsNewSeen"] == BuildConfig.VERSION_NAME } }
        waitFor { compose.onAllNodesWithTag("whats-new").fetchSemanticsNodes().isEmpty() }

        // After explicit acknowledgement, launching again does not show it.
        scenario?.close()
        scenario = null
        launch()
        assertTrue(compose.onAllNodesWithTag("whats-new").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun referenceManagerEditsTagsOrderAndEnabled() {
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            characters.save(dev.flak.ai.data.Character(id = "mira", name = "Character 7"))
            referenceStore.add("mira", "face.png", android.util.Base64.decode(pngOf(12, 12), android.util.Base64.DEFAULT), "image/png", tags = listOf(dev.flak.ai.data.ReferenceTag.FACE, dev.flak.ai.data.ReferenceTag.HAIR))
            referenceStore.add("mira", "outfit.png", android.util.Base64.decode(pngOf(14, 10), android.util.Base64.DEFAULT), "image/png", tags = listOf(dev.flak.ai.data.ReferenceTag.OUTFIT))
        }
        launch()
        openDrawer()
        compose.onNodeWithText("Персонажі").performClick()
        seen("Character 7")
        compose.onNodeWithText("Character 7").performClick()
        waitFor { compose.onAllNodesWithText("Зовнішність").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Зовнішність").performScrollTo().performClick()
        seen("Обличчя · Волосся")
        seen("Одяг")
        shot("58_reference_manager")
        compose.onNodeWithContentDescription("Дії з файлом outfit.png").performClick()
        compose.onNodeWithText("Теги й нотатки").performClick()
        compose.onNode(hasTestTag("tag-POSE") and hasAnyAncestor(hasTestTag("reference-editor"))).performClick()
        compose.onNodeWithText("Нотатки (необов’язково)").performTextInput("літній образ")
        compose.onNode(hasText("Зберегти") and hasAnyAncestor(hasTestTag("reference-editor"))).performClick()
        waitFor { runBlocking { characters.references("mira").first { it.name == "outfit.png" }.let { it.tagList == listOf(dev.flak.ai.data.ReferenceTag.OUTFIT, dev.flak.ai.data.ReferenceTag.POSE) && it.notes == "літній образ" } } }
        compose.onNodeWithContentDescription("Дії з файлом outfit.png").performClick()
        compose.onNodeWithText("Вище").performClick()
        waitFor { runBlocking { characters.references("mira").first().name == "outfit.png" } }
        compose.onNodeWithContentDescription("Використовувати outfit.png").performClick()
        waitFor { runBlocking { !characters.references("mira").first { it.name == "outfit.png" }.enabled } }
        seen("вимкнено", substring = true)
    }

    @Test
    fun modelDetailsListCapabilitiesAndUnknownOnes() {
        runBlocking { Fixtures.seedProvider(dao, prefs) }
        launch()
        compose.onNodeWithContentDescription("Дії з чатом").performClick()
        compose.onNodeWithText("Налаштування чату").performClick()
        compose.onNodeWithTag("chat-settings-model-picker").performClick()
        compose.onNodeWithText("Пошук моделей і провайдерів").performTextInput("claude opus 5.5")
        waitFor { compose.onAllNodesWithContentDescription("Дії з моделлю", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithContentDescription("Дії з моделлю", substring = true).onFirst().performClick()
        compose.onNodeWithText("Деталі").performClick()
        seen("Можливості")
        seen("Розуміє зображення (vision)")
        seen("Підтримується", substring = true)
        waitFor { compose.onAllNodesWithTag("capability-unknown").fetchSemanticsNodes().isNotEmpty() || compose.onAllNodesWithText("Не підтримується").fetchSemanticsNodes().isNotEmpty() }
        shot("59_model_capabilities")
    }

    private fun tinyPng(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(45, 212, 191))
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
}
