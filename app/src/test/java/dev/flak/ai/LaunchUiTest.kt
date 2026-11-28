package dev.flak.ai

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.launch.Launch
import dev.flak.ai.domain.launch.Launches
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * LAUNCH-01 on the real screen: another app's «Поділитися» opens a new main chat with its text in the field and its photo attached,
 * nothing sent; the widget's «Запитати FlaK» puts the cursor in a new chat's field; a character's shortcut opens her latest chat.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LaunchUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session

    private var scenario: ActivityScenario<MainActivity>? = null
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    /** Another app's files, as a share hands them over. */
    class OtherAppFiles : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = "image/png"
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(photo!!, ParcelFileDescriptor.MODE_READ_ONLY)
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>("sunset.png", photo!!.length())) }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
        companion object { var photo: File? = null }
    }

    @Before
    fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(context, AppLanguage.UKRAINIAN)
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        TestServer.reset()
        runBlocking {
            session.awaitRestored()
            session.open(null)
            prefs.set("theme", "Light")
            prefs.set("notificationsAsked", "true")
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        runBlocking { listOf("theme", "notificationsAsked", "whatsNewSeen", "currentConversation").forEach { prefs.set(it, "") } }
    }

    private fun launch(intent: Intent) {
        scenario = ActivityScenario.launch(intent.setClass(context, MainActivity::class.java))
        compose.waitForIdle()
        waitFor(15_000) { compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() && compose.onAllNodesWithTag("composer").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun waitFor(timeout: Long = 8000, condition: () -> Boolean) =
        compose.waitUntil(timeout) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            condition()
        }

    private fun field() = compose.onNode(hasSetTextAction())

    @Test fun aShareOpensANewChatWithItsTextAndPhotoAndSendsNothing(): Unit = runBlocking {
        val before = Conversation(title = "Earlier").also { dao.save(it); dao.save(Message(conversationId = it.id, role = "user", text = "Старе")) }
        session.open(before.id)
        OtherAppFiles.photo = File(context.cacheDir, "sunset.png").apply {
            outputStream().use { android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        Robolectric.setupContentProvider(OtherAppFiles::class.java, "com.example.gallery")
        val photo = Uri.parse("content://com.example.gallery/photos/1")
        launch(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_TEXT, "Що на цьому фото?").putExtra(Intent.EXTRA_STREAM, photo))
        waitFor { runCatching { field().assertTextEquals("Що на цьому фото?") }.isSuccess }
        // The photo is the new chat's draft attachment, never the chat left behind; nothing was sent.
        waitFor { runBlocking { dao.conversations().first().any { it.id != before.id && it.draftAttachments.contains("sunset.png") } } }
        val chat = dao.conversations().first().single { it.id != before.id }
        assertEquals(chat.id, session.current.value)
        assertTrue(dao.history(chat.id).isEmpty())
        assertEquals(listOf("Старе"), dao.history(before.id).map { it.text })
        assertFalse(dao.conversation(before.id)!!.draftAttachments.contains("sunset.png"))
        // Copied into FlaK's own media, as any attachment: the other app's grant may end with its share.
        assertTrue(chat.draftAttachments.contains("files\\/media\\/"))
    }

    @Test fun theWidgetsAskPutsTheCursorInANewChat(): Unit = runBlocking {
        val before = Conversation(title = "Earlier").also { dao.save(it); dao.save(Message(conversationId = it.id, role = "user", text = "Старе")) }
        session.open(before.id)
        launch(Launches.intent(context, Launch.Action.ASK))
        waitFor { session.current.value == null }
        waitFor { compose.onAllNodes(hasSetTextAction() and isFocused()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun aCharactersShortcutOpensHerLatestChat(): Unit = runBlocking {
        val her = Character(name = "Меланія").also { characters.save(it) }
        val older = Conversation.character(her).copy(updated = 1_000).also { dao.save(it) }
        val latest = Conversation.character(her).copy(updated = 2_000).also { dao.save(it) }
        assertNotEquals(older.id, latest.id)
        launch(Launches.characterIntent(context, her.id))
        waitFor { session.current.value == latest.id }
    }

    @Test fun aDeletedCharactersShortcutOpensNoChat(): Unit = runBlocking {
        val before = Conversation(title = "Earlier").also { dao.save(it) }
        session.open(before.id)
        launch(Launches.characterIntent(context, "gone"))
        compose.waitForIdle()
        repeat(10) { shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }
        assertEquals(before.id, session.current.value)
        assertEquals(listOf(before.id), dao.conversations().first().map { it.id })
    }
}
