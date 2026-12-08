package dev.flak.ai

import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.AppInfo
import dev.flak.ai.domain.CleanupRepository
import dev.flak.ai.domain.Diagnostics
import dev.flak.ai.domain.UpdateChecker
import dev.flak.ai.domain.android.AndroidToolRegistry
import dev.flak.ai.domain.proactive.ProactiveMessenger
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.ui.settings.SettingsViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Settings → Storage stays open over the file picker: after «Import backup» its figures must be the restored ones. On the emulator
 * (8.2.0 audit) 302 messages came back and the screen still said «messages: 0» until it was left and opened again.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class SettingsRestoreTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var database: LumaDatabase
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var themes: ThemeRepository
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var client: ProviderClient
    @Inject lateinit var backup: Backup
    @Inject lateinit var restore: BackupRestore
    @Inject lateinit var notices: Notices
    @Inject lateinit var deviceTools: AndroidToolRegistry
    @Inject lateinit var cleanup: CleanupRepository
    @Inject lateinit var appInfo: AppInfo
    @Inject lateinit var diagnostics: Diagnostics
    @Inject lateinit var updates: UpdateChecker
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var proactive: ProactiveMessenger

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var vm: SettingsViewModel

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        hilt.inject()
        vm = SettingsViewModel(dao, prefs, themes, credentials, models, client, backup, restore, notices, context, deviceTools, cleanup, appInfo, diagnostics, updates, characters, proactive)
    }

    @After fun tearDown() {
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun theStorageFiguresAreTheRestoredOnesAfterAnImport() = runBlocking {
        val chat = Conversation.main().also { dao.save(it) }
        repeat(3) { dao.save(Message(conversationId = chat.id, role = "user", text = "line $it")) }
        val file = File(context.cacheDir, "settings-restore.zip")
        backup.export(Uri.fromFile(file))

        vm.loadStorage()
        withTimeout(10_000) { vm.storage.first { it?.messages == 3 } }

        vm.restore(Uri.fromFile(file))
        // The restore is additive: the screen must show both copies without being opened again.
        assertEquals(6, withTimeout(10_000) { vm.storage.first { it?.messages == 6 } }!!.messages)
    }

    /** SCR-05 (audit 9.5.0): leaving the screen cancelled the export, and an empty file was left where the user had saved the backup. */
    @Test fun aBackupIsFinishedAfterTheScreenIsLeft() = runBlocking {
        val chat = Conversation.main().also { dao.save(it) }
        dao.save(Message(conversationId = chat.id, role = "user", text = "kept"))
        val file = File(context.cacheDir, "left-screen.zip").apply { delete(); createNewFile() }
        vm.backup(Uri.fromFile(file))
        vm.viewModelScope.cancel()
        withTimeout(10_000) {
            while (runCatching { java.util.zip.ZipFile(file).use { it.getEntry("data.json") } }.getOrNull() == null) kotlinx.coroutines.delay(50)
        }
        assertEquals(1, restore.restore(Uri.fromFile(file)))
    }

    /** A backup that failed is no backup: nothing is left under its name. */
    @Test fun aFailedBackupLeavesNoFile() = runBlocking {
        val file = File(context.cacheDir, "failed.zip").apply { delete(); createNewFile() }
        database.openHelper.writableDatabase.execSQL("DROP TABLE AgentReference")
        org.junit.Assert.assertThrows(Exception::class.java) { runBlocking { backup.export(Uri.fromFile(file)) } }
        org.junit.Assert.assertFalse(file.exists())
    }
}
