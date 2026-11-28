package dev.flak.ai

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.Diagnostics
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.domain.IncognitoChats
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.UpdateChecker
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipFile
import javax.inject.Inject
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Temporary chats, per-chat settings, the reference manager in the real photo pipeline, pinned
 * order, the update checker and diagnostics — through the real engine, Room and a local HTTPS server.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ChatLifecycleTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var jobs: GenerationJobDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var session: Session
    @Inject lateinit var incognito: IncognitoChats
    @Inject lateinit var backup: Backup
    @Inject lateinit var updates: UpdateChecker
    @Inject lateinit var diagnostics: Diagnostics

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = CopyOnWriteArrayList<Pair<String, String>>()
    private lateinit var media: File
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun png(size: Int = 4): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("CHARACTER_TURN_DECISION") -> plain(Fixtures.characterDecision(body).toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> plain(JSONObject().put("unsupported_runtime_claim", false).toString())
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(JSONObject().put("photo_type", "SELFIE").put("emotional", "calm").toString())
                body.contains("You maintain long-term memory") -> plain("""{"memories":[{"type":"PREFERENCE","certainty":"STATED","content":"Любить каву","importance":4}]}""")
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            credentials.put(provider.id, "sk-secret-key-123")
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            media = File(context.filesDir, "media").apply { mkdirs() }
            characters.save(Character(id = "mira", name = "Mira", memoryMode = "AUTOMATIC", description = "Mira, 27 years old."))
        }
    }

    private fun send(c: Conversation, text: String, settings: ChatSettings = ChatSettings(), images: String = "[]"): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text, images = images))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, settings)!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun chatBodies() = bodies.filter { it.first.endsWith("/chat/completions") && !it.second.contains("You maintain long-term memory") && !it.second.contains("CHARACTER_SCENE_BRIEF") }.map { JSONObject(it.second) }

    @Test
    fun failedCharacterTurnThenRetryLeavesNextImageDiscussionReusable() = runBlocking {
        engine.networkRetryDelays = emptyList()
        val c = Conversation.character(characters.character("mira")!!)
        dao.save(c)
        val photo = send(c, "Зроби фото в ліжку", ChatSettings(forceImage = true))
        assertTrue(JSONArray(photo.images).length() > 0)
        var failOnce = true
        var normalCalls = 0
        var truthChecks = 0
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("CHARACTER_TURN_DECISION") -> plain(JSONObject().put("action", "TEXT_RESPONSE").put("scene_continuation", true).toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> { truthChecks++; plain("{\"unsupported_spans\":[]}") }
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(JSONObject().put("photo_type", "SELFIE").toString())
                r.path!!.endsWith("/chat/completions") -> {
                    normalCalls++
                    if (failOnce) { failOnce = false; MockResponse().setResponseCode(500).setBody("{\"error\":{\"message\":\"temporary server error\"}}") }
                    else TestServer.sse(Fixtures.chunk("Так, це фото виглядає як RAW."), Fixtures.finish(), "[DONE]")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        val failed = send(c, "Це ж фото raw")
        assertEquals(bodies.takeLast(8).map { it.second.take(220) }.toString(), GenerationState.Failed.name, failed.status)
        dao.delete(failed)
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), regenerate = true)!!.join() }
        val retried = dao.history(c.id).last { it.role == "assistant" }
        assertEquals(GenerationState.Completed.name, retried.status)
        assertTrue(retried.text.contains("RAW"))
        val callsBeforeNext = normalCalls
        val next = send(c, "Цей що в ліжку)")
        assertEquals(GenerationState.Completed.name, next.status)
        assertTrue(normalCalls > callsBeforeNext)
        assertEquals(0, truthChecks)
        assertTrue(engine.active.value.isEmpty())
    }

    @Test
    fun unsupportedPhotoActionClaimDoesNotDestroyRestOfCharacterAnswer() = runBlocking {
        val c = Conversation.character(characters.character("mira")!!)
        dao.save(c)
        val claim = "Я щойно відредагувала це фото."
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                body.contains("CHARACTER_TURN_DECISION") -> plain(JSONObject().put("action", "TEXT_RESPONSE").toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> plain(JSONObject().put("unsupported_spans", JSONArray().put(JSONObject().put("text", claim).put("rule", "unsupported completed action"))).toString())
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Фото виглядає як RAW. $claim Освітлення м’яке."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val answer = send(c, "Що скажеш про фото?")
        assertEquals(GenerationState.Completed.name, answer.status)
        assertTrue(answer.text.contains("Фото виглядає як RAW"))
        assertTrue(answer.text.contains("Освітлення м’яке"))
        assertFalse(answer.text.contains(claim))
        assertTrue(JSONObject(answer.meta).optBoolean("suppressedUnsupportedProse"))
    }

    @Test
    fun referencingActuallyDeliveredPriorPhotoIsAllowed() = runBlocking {
        val c = Conversation.character(characters.character("mira")!!)
        dao.save(c)
        assertTrue(JSONArray(send(c, "Зроби фото", ChatSettings(forceImage = true)).images).length() > 0)
        var sawAuthoritativeEvidence = false
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                body.contains("CHARACTER_TURN_DECISION") -> plain(JSONObject().put("action", "TEXT_RESPONSE").toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> {
                    sawAuthoritativeEvidence = body.contains("Prior successful photo visible in this conversation: true")
                    plain("{\"unsupported_spans\":[]}")
                }
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Я згенерувала це фото раніше. Воно виглядає природно."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val answer = send(c, "Що думаєш про вже наявне фото?")
        assertEquals(GenerationState.Completed.name, answer.status)
        assertTrue(sawAuthoritativeEvidence)
        assertTrue(answer.text.contains("Я згенерувала це фото раніше"))
    }

    // ---- Temporary chats ----

    @Test
    fun aTemporaryChatWritesNoMemoryAndIsGoneWithItsFilesWhenClosed() = runBlocking {
        val c = Conversation.character(characters.character("mira")!!).copy(incognito = true)
        dao.save(c)
        session.opened(c)
        assertEquals(c.id, session.incognito.value)
        val attachment = File(media, "secret-photo.png").apply { writeBytes(png()) }
        // A memorable statement (would trigger memory extraction in a normal chat), then a photo.
        send(c, "Запам'ятай: я люблю каву")
        send(c, "Скинь селфі", images = JSONArray().put("image/png|${attachment.absolutePath}").toString())
        val answer = dao.history(c.id).last { it.role == "assistant" }
        val generated = JSONArray(answer.images).let { a -> (0 until a.length()).map { a.getString(it).substringAfter('|') } }
        assertTrue("the photo was made", generated.isNotEmpty())
        // No long-term trace: no memory extraction, no character state, not in the gallery or search.
        assertTrue(bodies.none { it.second.contains("You maintain long-term memory") })
        assertEquals(0, memory.memories("CHARACTER", "mira").first().size)
        assertNull(characters.state("mira"))
        assertTrue("not in the gallery", dao.images().first().isEmpty())
        assertTrue("not in search", dao.searchMessages("каву*").isEmpty())
        // Not backed up.
        val zip = File(context.cacheDir, "backup-${System.nanoTime()}.zip")
        backup.export(Uri.fromFile(zip))
        ZipFile(zip).use { z ->
            val data = JSONObject(z.getInputStream(z.getEntry("data.json")).bufferedReader().readText())
            assertEquals(0, data.getJSONArray("Conversation").length())
            assertEquals(0, data.getJSONArray("Message").length())
            assertTrue(z.entries().toList().none { it.name.endsWith(attachment.name) || generated.any { g -> it.name.endsWith(File(g).name) } })
            assertFalse("no keys in backups", z.getInputStream(z.getEntry("data.json")).bufferedReader().readText().contains("sk-secret"))
        }
        // Leaving asks first; confirming deletes the chat, its messages, files and jobs.
        var proceeded = false
        session.open(null)
        val request = session.leave.value!!
        assertEquals(c.id, request.incognitoId)
        incognito.purge(c.id)
        session.leaveConfirmed(request.copy(proceed = { proceeded = true }))
        assertTrue(proceeded)
        assertNull(session.incognito.value)
        assertNull(dao.conversation(c.id))
        assertTrue(dao.history(c.id).isEmpty())
        assertTrue(jobs.forConversation(c.id).isEmpty())
        assertFalse(attachment.exists())
        generated.forEach { assertFalse("generated file removed", File(it).exists()) }
        assertEquals(0, characters.photoCount("mira", c.id))
    }

    @Test
    fun temporaryIdentityAttachmentNeverBecomesADurableCharacterReference() = runBlocking {
        val c = Conversation.character(characters.character("mira")!!).copy(incognito = true)
        dao.save(c)
        val attached = File(media, "temporary-identity.png").apply { writeBytes(png()) }
        val before = characters.references("mira").map { it.id }.toSet()
        send(c, "Це ти на фото", images = JSONArray().put("image/png|${attached.absolutePath}").toString())
        assertEquals(before, characters.references("mira").map { it.id }.toSet())
        incognito.purge(c.id)
        assertFalse(attached.exists())
    }

    @Test
    fun closingATemporaryChatKeepsWhatItsRequestsCostDetachedFromTheChat() = runBlocking {
        // Pixel 10, 8.2.11: Usage for the day showed 1 of 2 paid requests — the temporary chat's row went with the chat.
        val temporary = Conversation(title = "Тимчасовий", incognito = true)
        val normal = Conversation(title = "Звичайний")
        dao.save(temporary)
        dao.save(normal)
        dao.save(Message(conversationId = temporary.id, role = "user", text = "таємне"))
        val spent = Usage(conversationId = temporary.id, provider = "OpenRouter", model = "deepseek/deepseek-v4.1-flash",
            raw = JSONObject().put("prompt_tokens", 2000).put("completion_tokens", 221).put("cost", 0.0002).toString(), latencyMs = 2194)
        val other = Usage(conversationId = normal.id, provider = "OpenRouter", model = "deepseek/deepseek-v4.1-flash", raw = "{\"cost\":0.0001}", latencyMs = 900)
        dao.save(spent)
        dao.save(other)
        incognito.purge(temporary.id)
        assertNull(dao.conversation(temporary.id))
        assertTrue(dao.history(temporary.id).isEmpty())
        val rows = dao.usageSince(0).associateBy { it.id }
        val kept = rows[spent.id]
        assertNotNull("the paid request stays in Usage", kept)
        assertEquals("nothing names the deleted chat", "", kept!!.conversationId)
        assertEquals(0.0002, JSONObject(kept.raw).getDouble("cost"), 1e-9)
        assertEquals("another chat's row is untouched", normal.id, rows[other.id]?.conversationId)
    }

    @Test
    fun noQueryDeletesWhatWasSpent() {
        // Spending outlives chats, pictures and cancelled turns: a Usage row is never deleted.
        val queries = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> Regex("""(?i)DELETE\s+FROM\s+Usage\b""").findAll(f.readText()).map { f.name } }.toList()
        assertTrue("Usage rows are deleted in $queries", queries.isEmpty())
    }

    @Test
    fun temporaryChatsOfAnEndedSessionAreDeletedAtStartButNormalChatsStay() = runBlocking {
        val old = Conversation(title = "Тимчасовий", incognito = true)
        val normal = Conversation(title = "Звичайний")
        dao.save(old)
        dao.save(normal)
        dao.save(Message(conversationId = old.id, role = "user", text = "таємне"))
        dao.save(Message(conversationId = normal.id, role = "user", text = "звичайне"))
        incognito.purgeEnded()
        assertNull(dao.conversation(old.id))
        assertNotNull(dao.conversation(normal.id))
        // The open temporary chat of the current session is kept.
        val open = Conversation(incognito = true)
        dao.save(open)
        session.opened(open)
        incognito.purgeEnded()
        assertNotNull(dao.conversation(open.id))
        // purge() never deletes a normal chat.
        incognito.purge(normal.id)
        assertNotNull(dao.conversation(normal.id))
    }

    /**
     * dev.14: a notification tap for a temporary chat (`Session.openAt` -> the generic `Session.open`,
     * not `Session.opened`) can reach `purgeEnded()` with `session.incognito.value` still null — e.g.
     * a fresh process after the app was killed, where `_incognito` is never restored by design (an
     * incognito chat's id is never persisted as "the last open chat"). Before this fix, that made
     * `purgeEnded()` treat the just-reopened temporary chat as "not open" and delete it out from under
     * the user. `session.current` must protect it too, whichever of the two ended up set.
     */
    @Test
    fun aTemporaryChatReopenedByNotificationTapSurvivesPurgeEndedEvenWithoutTheIncognitoMarkerSet() = runBlocking {
        val reopened = Conversation(incognito = true)
        dao.save(reopened)
        session.open(reopened.id) // the generic open(), as Session.openAt() calls for a notification tap
        assertNull(session.incognito.value)
        incognito.purgeEnded()
        assertNotNull("still open per session.current even though session.incognito was never set", dao.conversation(reopened.id))
    }

    // ---- Per-chat settings ----

    @Test
    fun eachChatSendsItsOwnSettingsAndOthersFollowTheGlobalDefaults() = runBlocking {
        prefs.set("generation", """{"temperature":0.9}""")
        val own = Conversation(title = "Своє", chatConfig = ChatConfig(temperature = 0.2, system = "Відповідай лише англійською.", tools = false).toJson())
        val inherited = Conversation(title = "Глобальне")
        dao.save(own)
        dao.save(inherited)
        val global = prefs.values.first()
        send(own, "привіт", ChatSettings.resolve(global, own.config, canWeb = false))
        send(inherited, "привіт", ChatSettings.resolve(global, inherited.config, canWeb = false))
        val (a, b) = chatBodies()
        assertEquals(0.2, a.getDouble("temperature"), 0.0)
        assertEquals(0.9, b.getDouble("temperature"), 0.0)
        val systemA = a.getJSONArray("messages").getJSONObject(0)
        assertEquals("system", systemA.getString("role"))
        assertTrue(systemA.getString("content").contains("Відповідай лише англійською."))
        assertFalse("tools off only in that chat", a.has("tools"))
        assertTrue("the other chat keeps its tools", b.has("tools"))
        assertFalse(b.toString().contains("Відповідай лише англійською"))
        // The global defaults were not touched by the chat.
        assertEquals("""{"temperature":0.9}""", prefs.values.first()["generation"])
    }

    @Test
    fun theChatsImageModelAndAdaptationWinOverTheGlobalOnes() = runBlocking {
        prefs.set("promptAdaptation", "STRONG")
        val c = Conversation(chatConfig = ChatConfig(adaptation = "OFF", imageModel = "or|openai/gpt-image-2.5-flare").toJson())
        dao.save(c)
        val answer = send(c, "намалюй кота, красиво")
        val v = JSONObject(answer.meta).getJSONObject("visual")
        assertEquals("OFF", v.getJSONObject("adaptation").getString("mode"))
        assertFalse("Off sends the words as written", v.getJSONObject("adaptation").getBoolean("changed"))
    }

    // ---- Reference manager in the real pipeline ----

    private fun reference(id: String, tags: List<ReferenceTag>, order: Int, enabled: Boolean = true, inDefault: Boolean = true) =
        runBlocking { characters.save(CharacterReference(id = id, characterId = "mira", path = File(media, "$id.png").apply { writeBytes(png(3 + order)) }.absolutePath, role = "OTHER", tags = ReferenceTag.json(tags), sortOrder = order, enabled = enabled, inDefaultSet = inDefault, created = order.toLong())) }

    @Test
    fun photosUseTheChatsSelectionIdentityFirstAndNeverTurnIntoReferences() = runBlocking {
        reference("style", listOf(ReferenceTag.STYLE), 0)
        reference("face", listOf(ReferenceTag.FACE, ReferenceTag.HAIR), 1)
        reference("outfit", listOf(ReferenceTag.OUTFIT), 2)
        reference("off", listOf(ReferenceTag.FACE), 3, enabled = false)
        val c = Conversation.character(characters.character("mira")!!).copy(chatConfig = ChatConfig(references = listOf("outfit", "style", "face", "off")).toJson())
        dao.save(c)
        val answer = send(c, "скинь фото")
        val snapshot = visual.snapshotFor(answer.id)!!
        // Exactly the chat's selection (the disabled one is never sent), identity first.
        assertEquals("[\"face\",\"outfit\",\"style\"]", snapshot.references)
        val v = JSONObject(answer.meta).getJSONObject("visual")
        assertEquals(1, v.getJSONObject("referenceTags").getInt("FACE"))
        assertEquals(1, v.getJSONObject("referenceTags").getInt("OUTFIT"))
        // A generated photo never becomes a reference by itself.
        assertEquals(setOf("style", "face", "outfit", "off"), characters.references("mira").map { it.id }.toSet())
        // A second photo: the previous shot is at most a scene hint, after the identity references.
        send(c, "ще одне фото")
        val labels = JSONArray(dao.images().first().first().references).let { a -> (0 until a.length()).map { a.getString(it) } }
        // The chat's face reference leads as the primary identity (dev.9 label scheme: PRIMARY FACE → FACE → BODY).
        assertEquals("IDENTITY_PRIMARY_FACE", labels.first())
        assertFalse(labels.any { it.startsWith("PREVIOUS_SHOT") && labels.indexOf(it) == 0 })
        assertEquals(4, characters.references("mira").size)
    }

    // ---- Updates ----

    @Test
    fun updatesAreCheckedFromTheSourceCachedForADayAndNeverInstalled() = runBlocking {
        // The mocked "latest" release is a 0.9.1 pre-release, not 0.9.0-dev.N: VersionName's own
        // ordering ranks dev < beta < rc < stable of the SAME x.y.z, so a same-x.y.z fixture would
        // stop being "newer" the moment the running build's own RELEASE_STATUS reaches rc/stable
        // (exactly what happened bumping to 0.9.0-rc.1) — a patch bump is newer under any stage.
        updates.githubApi = TestServer.baseUrl().removeSuffix("/v1")
        var calls = 0
        val nextVersion = "${(dev.flak.ai.domain.VersionName.parse(BuildConfig.VERSION_NAME)?.major ?: 9) + 1}.0.0-dev.1"
        TestServer.handler = { r ->
            if (r.path!!.startsWith("/repos/flak-dev/flak/releases")) {
                calls++
                MockResponse().setBody(
                    JSONArray()
                        .put(JSONObject().put("tag_name", "v$nextVersion").put("draft", false).put("body", "- Нове").put("html_url", "https://github.com/flak-dev/flak/releases/tag/v$nextVersion").put("assets", JSONArray().put(JSONObject().put("name", "FlaK-$nextVersion-release.apk").put("browser_download_url", "https://github.com/flak-dev/flak/releases/download/v$nextVersion/FlaK-$nextVersion-release.apk"))))
                        .put(JSONObject().put("tag_name", "v1.0.0").put("draft", true))
                        .put(JSONObject().put("tag_name", "v0.9.0-dev.3").put("draft", false))
                        .toString()
                )
            } else MockResponse().setResponseCode(404)
        }
        assertFalse("nothing is checked without a source", updates.checkIfDue().configured)
        assertEquals(0, calls)
        updates.setSource("https://github.com/flak-dev/flak")
        var clock = 1_000_000_000L
        updates.now = { clock }
        val first = updates.checkIfDue()
        assertEquals(1, calls)
        assertTrue(first.available)
        assertEquals(nextVersion, first.latest!!.versionName)
        assertTrue("the release APK is offered as a link", first.latest!!.downloadUrl.endsWith("FlaK-$nextVersion-release.apk"))
        assertEquals("- Нове", first.latest!!.notes)
        // Cached: no second request within a day; announced once.
        clock += 60 * 60 * 1000L
        updates.checkIfDue()
        assertEquals(1, calls)
        assertTrue(updates.shouldAnnounce(first))
        assertFalse(updates.shouldAnnounce(first))
        clock += 24 * 60 * 60 * 1000L
        updates.checkIfDue()
        assertEquals(2, calls)
        // A JSON manifest works too; a failing source is reported, not guessed.
        TestServer.handler = { r -> if (r.path == "/flak.json") MockResponse().setBody("""{"versionName":"0.9.0-dev.5","versionCode":5,"url":"https://example.com/old.apk"}""") else MockResponse().setResponseCode(500) }
        updates.setSource(TestServer.baseUrl().removeSuffix("/v1") + "/flak.json")
        val manifest = updates.check()
        assertFalse("older than installed", manifest.available)
        assertEquals("0.9.0-dev.5", manifest.latest!!.versionName)
        updates.setSource(TestServer.baseUrl().removeSuffix("/v1") + "/broken.json")
        val broken = updates.check()
        assertTrue(broken.error.contains("HTTP 500"))
        assertNull(broken.latest)
    }

    // ---- Diagnostics ----

    @Test
    fun diagnosticsNameTheLastErrorsButNeverKeysPromptsOrFiles() = runBlocking {
        val c = Conversation()
        dao.save(c)
        jobs.save(GenerationJob(conversationId = c.id, kind = GenerationJob.KIND_IMAGE, provider = "OpenRouter", prompt = "дуже приватний запит про Галю", state = JobState.FAILED.name, error = NormalizedError(ErrorKind.NetworkError, "Unable to resolve host \"openrouter.ai\"", provider = "OpenRouter", raw = "дуже приватний запит про Галю").toJson().toString(), updated = 2000))
        val text = diagnostics.text()
        assertTrue(text.contains("FlaK version: ${BuildConfig.VERSION_NAME}"))
        assertTrue(text.contains("Build: ${BuildConfig.VERSION_CODE}"))
        assertTrue(text.contains("Build type: "))
        assertTrue(text.contains("Android: "))
        assertTrue(text.contains("Device: "))
        assertTrue(text.contains("Active provider: OpenRouter"))
        assertTrue(text.contains("Active model: anthropic/claude-opus-5.5"))
        assertTrue(Regex("Last network error: .*OpenRouter").containsMatchIn(text))
        assertTrue(text.contains("Notifications: "))
        assertTrue(text.contains("Background tasks: " + dev.flak.ai.data.AppLanguageSettings.text(androidx.test.core.app.ApplicationProvider.getApplicationContext(), R.string.diag_none)))
        assertFalse("no API key", text.contains("sk-secret"))
        assertFalse("no prompt", text.contains("приватний"))
    }

    // ---- Pinned chats ----

    @Test
    fun pinnedChatsKeepThePinOrderWhateverHappensInThem() = runBlocking {
        val a = Conversation(title = "A", updated = 1)
        val b = Conversation(title = "B", updated = 2)
        val c = Conversation(title = "C", updated = 3)
        listOf(a, b, c).forEach { dao.save(it) }
        dao.save(b.copy(pinned = true, pinnedAt = 10))
        dao.save(a.copy(pinned = true, pinnedAt = 20))
        assertEquals(listOf("A", "B", "C"), dao.conversations().first().map { it.title })
        // New activity in B (it becomes the most recently updated) does not reorder the pinned ones.
        dao.save(dao.conversation(b.id)!!.copy(updated = 99))
        assertEquals(listOf("A", "B", "C"), dao.conversations().first().map { it.title })
    }
}
