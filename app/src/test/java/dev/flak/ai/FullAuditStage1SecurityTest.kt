package dev.flak.ai

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.background.Notifications
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.domain.privacy.ExportGate
import dev.flak.ai.domain.web.PublicUrl
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class FullAuditStage1SecurityTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var notices: Notices
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var images: ImageService
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var modelResolver: ModelResolver
    @Inject lateinit var research: dev.flak.ai.domain.research.ResearchService
    @Inject lateinit var visual: dev.flak.ai.domain.visual.VisualEngine
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var deviceActions: dev.flak.ai.domain.android.AndroidActionExecutor
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var speech: dev.flak.ai.domain.ChatSpeech
    @Inject lateinit var updates: UpdateChecker
    @Inject lateinit var providerClient: ProviderClient

    private val app: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
        AppLockSession.lock()
    }

    @After fun tearDown() {
        TestServer.reset()
        runBlocking {
            prefs.set("appLockEnabled", "false")
            updates.setSource("")
            session.open(null)
        }
        AppLockSession.lock()
        Dispatchers.resetMain()
    }

    private fun pngBytes(): ByteArray = ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
            .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    @Test fun exportGateSanitizesTraversalFilenames() = runBlocking {
        val victim = File(app.filesDir, "victim.png").apply {
            parentFile!!.mkdirs()
            writeText("DO_NOT_OVERWRITE")
        }
        val src = File(app.cacheDir, "source.png").apply {
            parentFile!!.mkdirs()
            writeBytes(pngBytes())
        }
        val out = ExportGate.prepare(app, src, "../../../../files/victim.png", save = false)
        assertNotNull(out)
        assertEquals("DO_NOT_OVERWRITE", victim.readText())
        val cleanRoot = File(app.cacheDir, "exports/clean").canonicalFile
        assertTrue("output must stay inside exports/clean: ${out!!.canonicalPath}", out.canonicalPath.startsWith(cleanRoot.path + File.separator))
    }

    @Test fun chatViewModelRejectsPrivateAppFileUrisAndNonContentSchemes() = runBlocking {
        val dbDir = File(app.filesDir.parentFile, "databases").apply { mkdirs() }
        val secretDb = File(dbDir, "luma.db").apply { writeText("SQLITE_SECRET") }
        val exportLeak = File(app.cacheDir, "exports/backup.txt").apply { parentFile!!.mkdirs(); writeText("BACKUP_SECRET") }
        val c = Conversation(title = "Sec").also { dao.save(it) }
        session.open(c.id)
        val vm = ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory,
            resolver, modelResolver, research, visual, jobDao, deviceActions, continuity, app, speech, ConversationCreator(session, dao))

        withTimeout(10_000) {
            vm.attach(Uri.fromFile(secretDb)).join()
            vm.attach(Uri.fromFile(exportLeak)).join()
            vm.attach(Uri.parse("android.resource://dev.flak.ai/raw/x")).join()
        }
        val updated = dao.conversation(c.id)!!
        assertEquals("[]", updated.draftAttachments.ifBlank { "[]" })
    }

    @Test fun mainActivityDefersIncomingIntentUntilAppLockUnlocks(): Unit = runBlocking {
        val target = Conversation(title = "LockedTarget").also { dao.save(it) }
        prefs.set("appLockEnabled", "true")
        AppLockSession.lock()

        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start()
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Should wait for unlock")
        controller.newIntent(intent)
        assertNull("launch must not queue before unlock", session.launch.value)

        val openIntent = Intent(Notifications.ACTION_OPEN_CHAT).putExtra(Notifications.EXTRA_CONVERSATION, target.id)
        controller.newIntent(openIntent)
        // Benign ACTION_MAIN must not clobber queued intents.
        controller.newIntent(Intent(Intent.ACTION_MAIN))
        assertNotEquals("conversation must not open while locked", target.id, session.current.value)

        // Simulate user disabling lock (or unlocking via AppLockSession)
        prefs.set("appLockEnabled", "false")
        val flushed = withTimeout(5_000) {
            while (session.current.value != target.id) kotlinx.coroutines.delay(20)
            session.current.value
        }
        assertEquals(target.id, flushed)
        val launched = session.launch.value as? dev.flak.ai.domain.launch.Launch.Shared
        assertEquals("Both queued intents must flush FIFO on unlock", "Should wait for unlock", launched?.text)

        // AppLockSession grace-expiry bypass check: once backgrounded past GRACE_MS, onNewIntent before onStart must re-lock and defer!
        session.takeLaunch()
        prefs.set("appLockEnabled", "true")
        AppLockSession.unlock()
        controller.resume()
        controller.pause().stop()
        AppLockSession.leave(android.os.SystemClock.elapsedRealtime() - AppLockSession.GRACE_MS - 1_000L)
        controller.newIntent(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Expired grace share"))
        assertNull("onNewIntent after grace expiry must NOT fire before unlock", session.launch.value)
        controller.stop().destroy()
        Unit
    }

    @Test fun publicUrlAndUpdateCheckerAndDownloadVideoEnforceSsrfAndHttps(): Unit = runBlocking {
        for (bad in listOf(
            "https://sub.localhost/a", "https://localhost./a", "https://sub.localhost./a",
            "https://router.local./a", "https://metadata.internal./a", "https://1.0.0.1.arpa/a",
            "https://1.0.0.1.arpa./a", "https://intranet/a", "https://intranet./a", "https://255.255.255.255/a",
        )) {
            assertTrue("PublicUrl must reject $bad", runCatching { PublicUrl.require(bad) }.isFailure)
        }

        // UpdateChecker custom manifest to loopback IP must block at SocketFactory before TCP accept.
        java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")).use { listener ->
            var accepted = false
            val acceptor = Thread {
                runCatching { listener.apply { soTimeout = 250 }.accept().close(); accepted = true }
            }.apply { start() }
            updates.setSource("https://127.0.0.1:${listener.localPort}/manifest.json")
            val blocked = updates.check()
            acceptor.join(1000)
            assertFalse("loopback manifest must fail cleanly before TCP connect", accepted)
            assertTrue("error recorded: ${blocked.error}", blocked.error.isNotBlank() && blocked.latest == null)
        }

        // UpdateChecker HTTPS -> HTTP downgrade via 302
        val plain = okhttp3.mockwebserver.MockWebServer().apply { start() }
        try {
            updates.githubApi = TestServer.baseUrl()
            TestServer.handler = {
                MockResponse().setResponseCode(302).setHeader("Location", "http://127.0.0.1:${plain.port}/evil.json")
            }
            updates.setSource("owner/repo")
            val state = updates.check()
            assertTrue("downgrade must fail cleanly: ${state.error}", state.error.isNotBlank() && state.latest == null)
            assertEquals("cleartext redirect target must never be hit", 0, plain.requestCount)
        } finally {
            plain.shutdown()
        }

        // Venice downloadVideo external downloadUrl blocked before connecting to loopback
        val venice = ProviderEntity(id = "v", name = "Venice", baseUrl = "https://api.venice.ai/api/v1")
        val server = okhttp3.mockwebserver.MockWebServer().apply { start() }
        try {
            val dest = File(app.cacheDir, "blocked_video.mp4")
            val err = runCatching {
                providerClient.downloadVideo(venice, "vid1", dest, downloadUrl = "https://127.0.0.1:${server.port}/steal.mp4")
            }.exceptionOrNull()
            assertNotNull("loopback downloadUrl must be refused", err)
            assertEquals("SSRF must block before socket connect", 0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }
}
