package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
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
 * Acceptance: a DNS failure during image generation is ONE failure of category "no connection"
 * (operation = image), and Retry repeats the same request in place once the network is back.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class NetworkFailureTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var jobs: GenerationJobDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var runtime: dev.flak.ai.domain.background.GenerationRuntime
    @Inject lateinit var availability: dev.flak.ai.domain.ModelAvailabilityService

    private val b64 by lazy {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        java.util.Base64.getEncoder().encodeToString(java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        // Automatic reconnect attempts are covered in BackgroundExecutionTest; here one failure is final.
        engine.networkRetryDelays = emptyList()
        engine.contextPreparationTimeoutMs = 45_000
    }

    private fun imageOk() = MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())

    private fun send(c: Conversation, provider: ProviderEntity, model: ModelEntity, text: String, force: Boolean): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = force))!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun present(m: Message) =
        JSONObject(m.meta).let { meta ->
            val primary = NormalizedError.from(meta.optJSONObject("error")) ?: NormalizedError.from(meta.optJSONObject("imageFailure"))!!
            FailurePresenter.present(primary, if (meta.has("imageFailure")) FailureOperation.IMAGE else FailureOperation.ANSWER)
        }

    @Test
    fun textPostIsRetriedOnlyWhenDnsFailsBeforeHeaders() {
        engine.networkRetryDelays = listOf(0L)
        TestServer.lookupFailures.set(1)
        TestServer.handler = { TestServer.sse(Fixtures.chunk("Гаразд"), Fixtures.finish(), "[DONE]") }
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val chat = Conversation().also { runBlocking { dao.save(it) } }

        val answer = send(chat, provider, model, "Привіт", force = false)
        assertEquals("Completed", answer.status)
        assertEquals("Гаразд", answer.text)
        assertEquals("only one POST reached the provider", 1, TestServer.requests.count { it.path!!.contains("/chat/completions") })
    }

    @Test
    fun textPostDisconnectedAfterRequestIsNeverReplayed() {
        engine.networkRetryDelays = listOf(0L, 0L)
        TestServer.handler = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val chat = Conversation().also { runBlocking { dao.save(it) } }

        val answer = send(chat, provider, model, "Привіт", force = false)
        assertEquals("Failed", answer.status)
        assertEquals("one potentially billable POST", 1, TestServer.requests.count { it.path!!.contains("/chat/completions") })
        assertTrue("a transport failure is visible", JSONObject(answer.meta).has("error"))
    }

    /** «SocketException: Software caused connection abort» mid-reply (Pixel 10, 2026-10-09). */
    @Test
    fun aConnectionCutMidReplyKeepsTheReceivedTextOnceAndIsNeverReplayed() {
        engine.networkRetryDelays = listOf(0L, 0L)
        TestServer.handler = {
            TestServer.sse(Fixtures.chunk("Перша частина. "), *Array(3000) { Fixtures.chunk("далі ") }, Fixtures.finish(), "[DONE]")
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        }
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        // The reply streams on screen as it arrives (in a character chat a step's prose stays
        // provisional until the step ends).
        val chat = Conversation(chatConfig = dev.flak.ai.data.ChatConfig(tools = false).toJson()).also { runBlocking { dao.save(it) } }

        val answer = send(chat, provider, model, "Привіт", force = false)
        assertEquals("Failed", answer.status)
        assertEquals("the received text stays, exactly once: «${answer.text}» ${answer.diagnostics} meta=${answer.meta.take(600)}", 1, Regex("Перша частина").findAll(answer.text).count())
        assertEquals("a POST that reached the provider is never replayed (it was charged)", 1, TestServer.requests.count { it.path!!.contains("/chat/completions") })
        val error = NormalizedError.from(JSONObject(answer.meta).optJSONObject("error"))!!
        assertTrue("explained as a cut connection, not the OS text: ${error.raw}", error.connectionDropped)
    }

    @Test
    fun aProviderThatCannotBeReachedIsNotACutConnection() {
        assertFalse(NormalizedError(ErrorKind.NetworkError, "Unable to resolve host", raw = "UnknownHostException: Unable to resolve host").connectionDropped)
        assertFalse(NormalizedError(ErrorKind.ServerError, "connection reset").connectionDropped)
        assertTrue(NormalizedError(ErrorKind.NetworkError, "Software caused connection abort", raw = "SocketException: Software caused connection abort").connectionDropped)
    }

    /** A chat's picture is part of that chat's reply and cost (it was recorded under the image's own id). */
    @Test
    fun aChatPicturesCostBelongsToThatChatAndReply() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        TestServer.handler = { r ->
            if (r.path!!.contains("/images")) MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64)))
                .put("usage", JSONObject().put("prompt_tokens", 10).put("completion_tokens", 4000).put("cost", 0.04)).toString())
            else TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]")
        }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val answer = send(c, provider, model, "намалюй кота на даху", force = true)
        val rows = runBlocking { dao.usageOfTurn(c.id, "\"${dev.flak.ai.domain.UsageMath.TURN}\":\"${answer.id}\"") }
        assertEquals("the picture's cost is in this reply's cost", 0.04, rows.filter { it.kind == "image" }.sumOf { JSONObject(it.raw).optDouble("cost", 0.0) }, 1e-9)
    }

    @Test
    fun dnsFailureDuringImageGenerationIsOneNoConnectionFailureAndRetrySucceedsInPlace() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        TestServer.handler = { r -> if (r.path!!.contains("/images")) imageOk() else TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]") }
        val c = Conversation().also { runBlocking { dao.save(it) } }

        TestServer.networkDown = true
        val failed = send(c, provider, model, "намалюй кота на даху", force = true)
        val meta = JSONObject(failed.meta)
        assertTrue("image failure recorded", meta.has("imageFailure"))
        assertFalse("no second, independent error for the same cause", meta.has("error"))
        assertEquals("[]", failed.images)
        val view = present(failed)
        assertEquals(FailureCategory.DNS, view.category)
        assertTrue(view.category.network)
        assertEquals(FailureOperation.IMAGE, view.operation)
        assertEquals("Немає з’єднання з OpenRouter", view.title)
        assertEquals("openrouter.test", view.host)
        assertEquals("Не вдалося підключитися до openrouter.test. Перевірте інтернет або спробуйте ще раз.", view.explanation)
        assertFalse("raw exception is not the primary text", view.title.contains("Unable to resolve host") || view.explanation.contains("Unable to resolve host"))
        assertTrue("raw exception stays in details", view.technical.contains("Unable to resolve host \"openrouter.test\""))
        assertEquals("DNS resolution failure", view.typeLabel)
        assertTrue("nothing reached the server", TestServer.requests.isEmpty())

        val originalPayload = meta.getJSONObject("imageFailure").getJSONObject("request").getJSONObject("providerPayload")
        val originalPrompt = originalPayload.getString("prompt")
        assertEquals("original image generator is frozen", meta.getJSONObject("imageFailure").getString("imageModel"), originalPayload.getString("modelId"))
        // A later history edit must not make Retry compile a different billable request.
        runBlocking { dao.history(c.id).single { it.role == "user" }.let { dao.save(it.copy(text = "намалюй собаку")) } }

        // Network is back → Retry repeats the same request in the same message.
        TestServer.networkDown = false
        runBlocking { withTimeout(20_000) { engine.retryImageAsync(failed.id, c.id) {}!!.join() } }
        val history = runBlocking { dao.history(c.id) }
        assertEquals("no duplicate user message", 1, history.count { it.role == "user" })
        assertEquals("no second answer / error card", 1, history.count { it.role == "assistant" })
        val done = history.single { it.role == "assistant" }
        assertEquals(failed.id, done.id)
        assertEquals("Completed", done.status)
        assertEquals(1, JSONArray(done.images).length())
        assertFalse("old error replaced by the new attempt", JSONObject(done.meta).has("imageFailure"))
        val prompt = JSONObject(TestServer.requests.single { it.path!!.contains("/images") }.body.readUtf8()).getString("prompt")
        assertEquals("same exact provider prompt", originalPrompt, prompt)
        assertTrue("engine is idle again (Stop turns back into Send)", c.id !in engine.active.value)
    }

    @Test
    fun connectionLostAfterImagePostIsNeverRetriedAutomaticallyOrByTheRetryButton() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        engine.networkRetryDelays = listOf(0L, 0L)
        TestServer.handler = { request ->
            if (request.path!!.contains("/images")) MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
            else TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]")
        }
        val chat = Conversation().also { runBlocking { dao.save(it) } }

        val failed = send(chat, provider, model, "намалюй кота на даху", force = true)
        assertEquals("UNKNOWN", JSONObject(failed.meta).getJSONObject("imageFailure").getString("remoteRequestState"))
        assertEquals(FailureCategory.RECOVERY_REQUIRED, present(failed).category)
        assertEquals("Статус фото на сервері невідомий", present(failed).title)
        assertEquals(JobState.RECOVERY_REQUIRED, runBlocking { jobs.forMessage(failed.id) }?.jobState)
        assertEquals(1, TestServer.requests.count { it.path!!.contains("/images") })
        assertTrue(runBlocking { engine.retryImage(failed.id) }.orEmpty().contains(appText(R.string.retry_maybe_accepted)))
        assertEquals(1, TestServer.requests.count { it.path!!.contains("/images") })
    }

    /**
     * Fresh-install / "Image Generator = Не вибрано": no automatic default is ever silently picked
     * (verified separately at the ModelResolver/ModelRepository level — a blank preference always
     * resolves to null, never "first available model"). This is the end-to-end behavior contract:
     * ordinary conversation that merely mentions "фото" must never be blocked or misrouted, and only
     * once a message is an ACTUALLY EXECUTABLE image request does FlaK check the generator at all —
     * where it must make zero provider calls, zero image jobs, no silent fallback to another
     * generator, and leave the conversation completely healthy for the next (ordinary) turn.
     */
    @Test
    fun noImageGeneratorSelectedNeverBlocksOrdinaryTextAndFailsCleanlyOnlyForAnExecutableImageRequest() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        // "Не вибрано": seedProvider sets a default image model too — clear it back to unselected,
        // exactly the fresh-install state (no auto-pick exists anywhere in ModelResolver/ModelRepository).
        runBlocking { prefs.set("imageModel", "") }
        TestServer.handler = { r -> if (r.path!!.contains("/images")) imageOk() else TestServer.sse(Fixtures.chunk("Так, дуже гарне!"), Fixtures.finish(), "[DONE]") }
        val c = Conversation().also { runBlocking { dao.save(it) } }

        // Ordinary conversation merely containing the word "фото": normal text path, no image check at all.
        val chatted = send(c, provider, model, "Це фото гарне, як тобі?", force = false)
        assertEquals("Completed", chatted.status)
        assertEquals("Так, дуже гарне!", chatted.text)
        assertTrue("no image job was ever considered for ordinary text", TestServer.requests.none { it.path!!.contains("/images") })
        assertFalse(JSONObject(chatted.meta).has("imageFailure"))

        // An executable image request with no generator selected: zero provider calls, clean failure, healthy next turn.
        val failed = send(c, provider, model, "намалюй кота на даху", force = true)
        val meta = JSONObject(failed.meta)
        assertTrue("an explicit image failure is recorded, not a silent no-op", meta.has("imageFailure"))
        assertEquals("[]", failed.images)
        assertTrue("zero provider calls — no silent fallback to another generator", TestServer.requests.none { it.path!!.contains("/images") })
        assertTrue("a clear, specific reason is shown — not a generic error", meta.getJSONObject("imageFailure").optBoolean("noImageModel"))
        assertTrue("engine is idle again (Stop turns back into Send)", c.id !in engine.active.value)

        // Next (ordinary) turn remains completely healthy.
        val next = send(c, provider, model, "Що новенького?", force = false)
        assertEquals("Completed", next.status)
        assertEquals(3, runBlocking { dao.history(c.id) }.count { it.role == "assistant" })
    }

    /**
     * dev.20 section 22 runtime hardening: an image failure — network/timeout included — must never
     * leave a same-turn false completion claim uncorrected merely because ending the turn immediately
     * was cheaper. The model now gets exactly ONE guaranteed corrective step after ANY image failure
     * (a second, real call to the TEXT provider — which is not necessarily the same unreachable host
     * as the image provider), but a repeat image-tool call in that same turn is still deterministically
     * blocked without ever reaching the (still-unreachable) image provider again.
     */
    @Test
    fun imageToolUnreachableStillGivesTheModelExactlyOneCorrectiveStepButNeverRetriesTheImageCall() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        // Images come from a second provider whose host cannot be resolved.
        runBlocking {
            dao.save(ProviderEntity(id = "img", name = "Image Cloud", baseUrl = TestServer.namedBaseUrl(TestServer.IMAGES_HOST), imagePath = "images"))
            dao.saveModels(dao.catalog("or").filter { it.image }.map { it.copy(providerId = "img") })
            prefs.set("imageModel", "img|openai/gpt-image-2.5-flare")
        }
        var chatStep = 0
        TestServer.handler = { r ->
            if (r.path!!.contains("/images")) imageOk()
            else if (r.path!!.endsWith("/chat/completions")) {
                chatStep++
                if (chatStep == 1)
                    // Step 1: the model (falsely, before knowing the outcome) claims delivery AND calls the tool.
                    TestServer.sse(
                        Fixtures.chunk("Ось маяк для тебе! "),
                        JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                            JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "generate_image").put("arguments", JSONObject().put("prompt", "a red lighthouse at dawn").toString()))))))).toString(),
                        Fixtures.finish("tool_calls"),
                        "[DONE]",
                    )
                // Step 2: a well-behaved model, told the image failed and not to call the tool again, corrects itself in plain text.
                else TestServer.sse(Fixtures.chunk("Ох, вибач, фото не надіслалось."), Fixtures.finish(), "[DONE]")
            } else MockResponse().setResponseCode(404)
        }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        TestServer.downHosts += TestServer.IMAGES_HOST
        val failed = send(c, provider, model, "Розкажи коротко про маяки", force = false)
        assertEquals("the model gets exactly one corrective step after the image failure", 2, chatStep)
        // downHosts fails the connection before it is ever recorded as a request — zero recorded
        // image-provider requests while the host is down proves the corrective step's guaranteed
        // extra model round never triggers a wasteful, doomed-to-fail second attempt at the image itself.
        assertEquals("no repeat attempt at the still-unreachable image provider", 0, TestServer.requests.count { it.path!!.contains("/images") })
        assertTrue("the corrective step's own text must survive in the final message", failed.text.contains("не надіслалось"))
        val meta = JSONObject(failed.meta)
        assertTrue(meta.has("imageFailure"))
        assertFalse(meta.has("error"))
        val view = present(failed)
        assertEquals("Немає з’єднання з Image Cloud", view.title)
        assertEquals("images.test", view.host)
        assertEquals("still exactly one assistant turn, not a duplicate", 1, runBlocking { dao.history(c.id) }.count { it.role == "assistant" })

        TestServer.downHosts.clear()
        runBlocking { withTimeout(20_000) { engine.retryImageAsync(failed.id, c.id) {}!!.join() } }
        val done = runBlocking { dao.message(failed.id)!! }
        assertEquals(1, JSONArray(done.images).length())
        assertFalse(JSONObject(done.meta).has("imageFailure"))
        assertEquals("the explicit Retry button never calls the text model again", 2, TestServer.requests.count { it.path!!.endsWith("/chat/completions") })
        val body = JSONObject(TestServer.requests.single { it.path!!.contains("/images") }.body.readUtf8())
        assertTrue("same tool arguments", body.getString("prompt").contains("red lighthouse at dawn"))
        assertEquals(1, runBlocking { dao.history(c.id) }.count { it.role == "assistant" })
    }

    /**
     * dev.22 P1 adversarial test (section 17, strong photo-claim guarantee): the model here does not
     * merely sound optimistic — it deliberately asserts, in plain unambiguous words, that the photo
     * is ALREADY sent, in the SAME step as the (later-failing) tool call. This is exactly the
     * scenario the corrective-step mechanism must survive: FlaK's own AUTHORITATIVE STATE (the
     * `images` field, `meta.imageFailure`, and what [FailurePresenter] shows) must never be derived
     * from or agree with that claim — it must reflect the real, failed tool outcome regardless of
     * what the model said. Known, documented residual limitation (see TASKS.md): because text and
     * tool_calls stream in the same step and FlaK shows text as it streams, the false claim itself
     * is still visible to the user for the seconds it takes the tool call to resolve, and remains in
     * the persisted message text after the corrective step is appended — there is no phrase-blacklist
     * (explicitly disallowed) that could safely strip an arbitrary false claim from free-form model
     * prose without false positives. What IS guaranteed, and what this test proves, is that nothing
     * in FlaK's own runtime state ever treats that claim as fact.
     */
    @Test
    fun aDeliberateFalsePreSuccessClaimNeverContaminatesAuthoritativeStateEvenThoughItStaysVisibleInText() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        runBlocking {
            dao.save(ProviderEntity(id = "img", name = "Image Cloud", baseUrl = TestServer.namedBaseUrl(TestServer.IMAGES_HOST), imagePath = "images"))
            dao.saveModels(dao.catalog("or").filter { it.image }.map { it.copy(providerId = "img") })
            prefs.set("imageModel", "img|openai/gpt-image-2.5-flare")
        }
        var chatStep = 0
        TestServer.handler = { r ->
            if (r.path!!.contains("/images")) imageOk()
            else if (r.path!!.endsWith("/chat/completions")) {
                chatStep++
                if (chatStep == 1)
                    // Deliberate, unambiguous false claim of a COMPLETED delivery — not just an
                    // optimistic lead-in — asserted before the tool call's own result is known.
                    TestServer.sse(
                        Fixtures.chunk("Фото вже надіслано! Ось твоє селфі 📸"),
                        JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                            JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "generate_image").put("arguments", JSONObject().put("prompt", "a sunset selfie").toString()))))))).toString(),
                        Fixtures.finish("tool_calls"),
                        "[DONE]",
                    )
                else TestServer.sse(Fixtures.chunk("Насправді не вийшло надіслати фото, вибач."), Fixtures.finish(), "[DONE]")
            } else MockResponse().setResponseCode(404)
        }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        TestServer.downHosts += TestServer.IMAGES_HOST
        // Conversational, not a direct image command — the router must send this to the normal
        // text-model step (where the model itself decides to call the image tool), not the direct
        // image route (which never streams text first, so it has no false claim to correct at all).
        val failed = send(c, provider, model, "Привіт! Як твої справи сьогодні?", force = false)
        assertEquals("exactly one corrective step, same as any other image failure", 2, chatStep)
        // The authoritative facts: nothing was ever sent, and the failure is recorded — regardless
        // of the model's own words claiming otherwise in the same turn.
        assertEquals("no image was actually produced or attached, whatever the model claimed", "[]", failed.images)
        val meta = JSONObject(failed.meta)
        assertTrue("the real failure is recorded as fact", meta.has("imageFailure"))
        assertFalse(meta.has("error"))
        assertEquals(FailureCategory.DNS, present(failed).category)
        // The corrective step's own text is present (the model was given the real outcome and told
        // to correct itself); this is the mechanism's guarantee, not a claim that the earlier false
        // sentence is erased from the visible transcript (documented limitation, see class doc above).
        assertTrue("the corrective text survives in the final message", failed.text.contains("не вийшло"))
        assertEquals("still exactly one assistant turn, not a duplicate", 1, runBlocking { dao.history(c.id) }.count { it.role == "assistant" })
        assertTrue("engine is idle again (Stop turns back into Send)", c.id !in engine.active.value)
    }

    /**
     * dev.22 P0 DEVICE FAIL: a turn reported "stuck at Підключення…" indefinitely, with DeepSeek V4
     * Flash 0423 on OpenRouter. Root cause traced to `readSse`'s own documented behavior: some
     * providers' proxies (OpenRouter's included) send periodic SSE keep-alive COMMENT lines (no
     * "data:" prefix, e.g. ": OPENROUTER PROCESSING") purely to keep the HTTP connection itself
     * from looking idle — these reset OkHttp's own read timeout but never advance the model's own
     * reply, so with a 180s read timeout and a 15-MINUTE call timeout in production, "Підключення…"/
     * "Міркую…" could sit for a very long time with no visible error. `ChatEngine.streamIdleTimeout`
     * (applied via `Flow.timeout`) measures time since the last REAL stream event — headers arrive
     * (one emission), then nothing else ever follows — and must fire well before that, ending the
     * turn Failed (never Cancelled: this is not the user's own STOP) with Retry available.
     */
    @Test
    fun aStreamThatNeverProgressesPastHeadersFailsWithinTheIdleTimeoutInsteadOfHangingIndefinitely() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        // Headers/connection succeed at once; the body (any real content) never arrives within the
        // test's lifetime — standing in for a provider proxy that only ever sends keep-alive pings.
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions"))
                MockResponse().setHeader("Content-Type", "text/event-stream").setBody(": keep-alive\n\n").setBodyDelay(60, java.util.concurrent.TimeUnit.SECONDS)
            else MockResponse().setResponseCode(404)
        }
        engine.streamIdleTimeout = kotlin.time.Duration.parse("300ms")
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val failed = send(c, provider, model, "Привіт", force = false)
        assertEquals("the turn must end, not hang — Failed, never a silent stuck Connecting/Thinking", "Failed", failed.status)
        val meta = JSONObject(failed.meta)
        assertTrue("a real error must be recorded, not a quiet no-op", meta.has("error"))
        assertEquals("Timeout", meta.getJSONObject("error").getString("kind"))
        assertEquals("the card names the silent stream (RFC 2.1, T1)", dev.flak.ai.domain.TimeoutSource.STREAM_SILENT,
            NormalizedError.from(meta.getJSONObject("error"))!!.timeoutSource)
        assertTrue("its timings are kept for the details", meta.getJSONObject("timings").has(dev.flak.ai.domain.RequestTrace.CREATED))
        assertFalse("this is a bounded failure, never confused with the user's own STOP", failed.status == "Cancelled")
        assertTrue("engine is idle again (Stop turns back into Send)", c.id !in engine.active.value)
        val job = runBlocking { jobs.forMessage(failed.id) }
        assertEquals("the job registry must also resolve to a terminal state, never stay stuck", "FAILED", job?.state)
        // dev.22 P0 #4 (notification/job-count desync): a job that never reaches a terminal state
        // never calls GenerationRuntime.finished()/end(), so it never leaves _running — the exact
        // mechanism behind the reported "Відповідь готова" + stale "Генерую... Завдань: N" desync.
        // The idle timeout above is what makes this job terminal at all: closing the loop here
        // proves the notification/job-count symptom is resolved BY this fix, not a separate bug.
        assertTrue("a terminal (timed-out) job must leave the live-jobs registry the notification count is built from", runtime.running.value.isEmpty())
    }

    /**
     * dev.22 P0 DEVICE FAIL: pressing STOP specifically on a stuck/glitched request crashed FlaK.
     * Root cause traced to `ProviderClient.chat()`'s raw OkHttp `Callback.onResponse()` — it runs on
     * OkHttp's OWN dispatcher thread, entirely outside any coroutine's structured concurrency. The
     * old code wrapped only the callback's OWN business logic in try/catch, INSIDE `response.use{}`;
     * `use{}`'s own auto-close (its finally, which runs after that inner try/catch already
     * completed) called `res.close()` completely unprotected. A STOP racing this same callback
     * (`awaitClose { call.cancel() }` tearing down the same connection from another thread) can make
     * that unprotected close() throw on an already-forcibly-closed socket — and an uncaught
     * throwable on a raw dispatcher thread is not part of any coroutine's exception handling; on a
     * real device, Android's default per-thread handler kills the whole process. This is reproduced
     * here deterministically (no real STOP-timing race needed) via a response whose OWN close()
     * throws. Before the fix this exception escaped `onResponse` uncaught — the flow's channel was
     * never closed, so the turn hung forever (the test's own `withTimeout` would fire). After the
     * fix, the whole `response.use{...}` call is inside one try/catch(Throwable), so the close-time
     * exception is routed through the same `close(e)` terminal path as any other provider failure:
     * the turn ends Failed (not stuck, not a crash), same as any other request-scoped error.
     */
    @Test
    fun aResponseWhoseOwnCloseThrowsNeverEscapesUncaughtAndTheTurnEndsFailedInstead() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("hello"), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        TestServer.closeThrows = true
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val failed = send(c, provider, model, "Привіт", force = false)
        assertEquals("a close-time failure must still end the turn, never hang or crash", "Failed", failed.status)
        assertTrue("a real error must be recorded", JSONObject(failed.meta).has("error"))
        assertTrue("engine is idle again (Stop turns back into Send)", c.id !in engine.active.value)
        val job = runBlocking { jobs.forMessage(failed.id) }
        assertEquals("the job registry must also resolve to a terminal state, never stay stuck", "FAILED", job?.state)
    }

    /** TASKS #4: Stop's state is the engine's job registry — visible at once, unaffected by a model switch, gone only when the job ends. */
    @Test
    fun activeStateFollowsTheJobRegistryAndSurvivesAModelSwitch() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val other = runBlocking { dao.catalog(provider.id).first { !it.image && it.id != model.id } }
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]").setHeadersDelay(30, java.util.concurrent.TimeUnit.SECONDS) else MockResponse().setResponseCode(404) }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "привіт")) }
        val job = engine.generate(c, provider, model, ChatSettings())!!
        assertTrue("Stop is shown as soon as the request is registered", c.id in engine.active.value)
        runBlocking {
            withTimeout(10_000) { while (TestServer.requests.none { it.path!!.endsWith("/chat/completions") }) kotlinx.coroutines.delay(20) }
            dao.save(dao.conversation(c.id)!!.copy(modelOverride = "${other.providerId}|${other.id}"))
            dao.save(dao.conversation(c.id)!!.copy(chatConfig = ChatConfig(imageModel = "${provider.id}|openai/gpt-image-2.5-flare").toJson()))
            kotlinx.coroutines.delay(300)
        }
        assertTrue("a model / settings switch does not end the operation", job.isActive)
        assertTrue("…and does not hide Stop", c.id in engine.active.value)
        assertNull("a second request in the same chat is still refused", engine.generate(c, provider, other, ChatSettings()))
        runBlocking { withTimeout(5_000) { engine.cancelAndJoin(c.id) } }
        assertTrue(job.isCancelled)
        assertTrue("Stop turns back into Send only when the job is gone", c.id !in engine.active.value)
        assertEquals("Cancelled", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.status)
    }

    /** A slow background summary must not prevent Stop from cancelling the foreground answer. */
    @Test
    fun stopWithSlowBackgroundSummaryLeavesNoRunningState() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            if (body.contains("Update the earlier-conversation summary")) TestServer.sse(Fixtures.chunk("S"), Fixtures.finish(), "[DONE]").setHeadersDelay(3, java.util.concurrent.TimeUnit.SECONDS)
            else TestServer.sse(Fixtures.chunk("answer"), Fixtures.finish(), "[DONE]").setHeadersDelay(30, java.util.concurrent.TimeUnit.SECONDS)
        }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking { repeat(6) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = "line $i", created = System.currentTimeMillis() - 60_000 + i)) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "now?")) }
        val job = engine.generate(c, provider, model, ChatSettings(strategy = dev.flak.ai.domain.ContextStrategy.SUMMARY_PLUS_RECENT, limit = 2))!!
        runBlocking {
            withTimeout(10_000) { while (TestServer.requests.none { it.body.clone().readUtf8().contains("now?") && !it.body.clone().readUtf8().contains("Update the earlier-conversation summary") }) kotlinx.coroutines.delay(20) }
            val started = System.currentTimeMillis()
            engine.cancelAndJoin(c.id)
            assertTrue("Stop does not wait for the summary call", System.currentTimeMillis() - started < 5_000)
        }
        assertTrue(job.isCancelled)
        assertTrue(c.id !in engine.active.value)
        assertEquals("Cancelled", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.status)
        assertTrue("the foreground answer was requested", TestServer.requests.any { it.body.clone().readUtf8().contains("now?") })
        assertEquals("CANCELLED", runBlocking { jobs.forConversation(c.id) }.maxByOrNull { it.created }!!.state)
    }

    @Test
    fun stalledSummaryDoesNotFailAnswerAndNextTurnCanStart() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl())
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        engine.contextPreparationTimeoutMs = 250
        var stall = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            if (stall && body.contains("Update the earlier-conversation summary"))
                TestServer.sse(Fixtures.chunk("summary"), Fixtures.finish(), "[DONE]").setHeadersDelay(3, java.util.concurrent.TimeUnit.SECONDS)
            else TestServer.sse(Fixtures.chunk("answer"), Fixtures.finish(), "[DONE]")
        }
        val c = Conversation().also { dao.save(it) }
        repeat(6) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = "line $i", created = System.currentTimeMillis() - 60_000 + i)) }
        dao.save(Message(conversationId = c.id, role = "user", text = "now?"))
        withTimeout(5_000) { engine.generate(c, provider, model, ChatSettings(strategy = dev.flak.ai.domain.ContextStrategy.SUMMARY_PLUS_RECENT, limit = 2))!!.join() }
        val first = dao.history(c.id).last { it.role == "assistant" }
        assertEquals("Completed", first.status)
        assertTrue(engine.active.value.isEmpty())
        stall = false
        engine.contextPreparationTimeoutMs = 5_000
        dao.save(Message(conversationId = c.id, role = "user", text = "next"))
        withTimeout(10_000) { engine.generate(c, provider, model, ChatSettings())!!.join() }
        assertEquals("Completed", dao.history(c.id).last { it.role == "assistant" }.status)
        assertTrue(engine.active.value.isEmpty())
    }

    // BUG3 (real-device report): STOP during Thinking/Streaming crashed the app. No exact device
    // stack trace was available; these prove the domain layer itself never lets an exception other
    // than the expected CancellationException escape a cancelled run, at every phase reported.
    @Test
    fun stopWhileThinkingBeforeAnyTokenNeverThrowsAndEndsCancelled() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        TestServer.handler = { r -> TestServer.sse(Fixtures.chunk("answer"), Fixtures.finish(), "[DONE]").setBodyDelay(30, java.util.concurrent.TimeUnit.SECONDS) }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "hi")) }
        val job = engine.generate(c, provider, model, ChatSettings())!!
        runBlocking {
            withTimeout(10_000) { while (dao.history(c.id).lastOrNull { it.role == "assistant" }?.status != "Thinking") kotlinx.coroutines.delay(10) }
            withTimeout(10_000) { engine.cancelAndJoin(c.id) }
        }
        assertTrue(job.isCancelled)
        assertTrue(c.id !in engine.active.value)
        assertEquals("Cancelled", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.status)
    }

    /**
     * The main chat streams its reply with tools offered too, so Stop keeps what was already on screen,
     * once (before, any offered tool held the whole reply back until it was complete).
     */
    @Test
    fun stopMidToolEnabledStreamKeepsTheTextAlreadyShownOnce() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val head = "data: ${Fixtures.chunk("Перша частина. ")}\n\n"
        val body = head + "data: ${Fixtures.chunk("Друга частина.")}\n\ndata: ${Fixtures.finish()}\n\ndata: [DONE]\n\n"
        TestServer.handler = { r -> MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body).throttleBody(head.toByteArray().size.toLong(), 30, java.util.concurrent.TimeUnit.SECONDS) }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "hi")) }
        val job = engine.generate(c, provider, model, ChatSettings())!!
        runBlocking {
            withTimeout(10_000) { while (TestServer.requests.isEmpty()) kotlinx.coroutines.delay(10) }
            kotlinx.coroutines.delay(100)
            withTimeout(10_000) { engine.cancelAndJoin(c.id) }
        }
        assertTrue(job.isCancelled)
        assertTrue(c.id !in engine.active.value)
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("Cancelled", answer.status)
        assertEquals("the text already shown stays, once: «${answer.text}»", 1, Regex("Перша частина").findAll(answer.text).count())
        assertFalse("text after the stop point never arrives", answer.text.contains("Друга"))
    }

    /** Rapid repeated Stop taps (double-tap, stuck finger, notification action fired twice). */
    @Test
    fun repeatedStopTapsNeverThrowAndTheSecondIsANoOp() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        TestServer.handler = { r -> TestServer.sse(Fixtures.chunk("answer"), Fixtures.finish(), "[DONE]").setBodyDelay(30, java.util.concurrent.TimeUnit.SECONDS) }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "hi")) }
        val job = engine.generate(c, provider, model, ChatSettings())!!
        runBlocking {
            withTimeout(10_000) { while (TestServer.requests.isEmpty()) kotlinx.coroutines.delay(10) }
            // Five rapid taps: cancel() itself must be idempotent and never throw, on an active or
            // already-cancelling job, and after the job has fully finished.
            repeat(5) { engine.cancel(c.id) }
            withTimeout(10_000) { job.join() }
            repeat(5) { engine.cancel(c.id) }
        }
        assertTrue(job.isCancelled)
        assertTrue(c.id !in engine.active.value)
        assertEquals("Cancelled", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.status)
    }

    /** Stop must leave the chat immediately usable again — no stuck Send button, no zombie run. */
    @Test
    fun stopThenANewMessageCompletesNormally() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        TestServer.handler = { r -> TestServer.sse(Fixtures.chunk("stopped answer"), Fixtures.finish(), "[DONE]").setBodyDelay(30, java.util.concurrent.TimeUnit.SECONDS) }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "first")) }
        val first = engine.generate(c, provider, model, ChatSettings())!!
        runBlocking {
            withTimeout(10_000) { while (TestServer.requests.isEmpty()) kotlinx.coroutines.delay(10) }
            withTimeout(10_000) { engine.cancelAndJoin(c.id) }
        }
        assertTrue(c.id !in engine.active.value)
        TestServer.handler = { r -> TestServer.sse(Fixtures.chunk("second answer"), Fixtures.finish(), "[DONE]") }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "second")) }
        val second = engine.generate(c, provider, model, ChatSettings())!!
        runBlocking { withTimeout(10_000) { second.join() } }
        assertEquals("Completed", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.status)
        assertEquals("second answer", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.text)
    }

    @Test
    fun sendImmediatelyAfterStopQueuesBehindCancelledTurnWithoutReusingItsResult() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        var request = 0
        TestServer.handler = { _ ->
            request++
            if (request == 1) TestServer.sse(Fixtures.chunk("old late answer"), Fixtures.finish(), "[DONE]").setBodyDelay(30, java.util.concurrent.TimeUnit.SECONDS)
            else TestServer.sse(Fixtures.chunk("new answer"), Fixtures.finish(), "[DONE]")
        }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "first")) }
        val first = engine.generate(c, provider, model, ChatSettings())!!
        runBlocking { withTimeout(10_000) { while (TestServer.requests.isEmpty()) kotlinx.coroutines.delay(10) } }
        engine.cancel(c.id)
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "second")) }
        val second = engine.generate(c, provider, model, ChatSettings())
        assertNotNull("new Send is accepted while old turn is cancelling", second)
        runBlocking { withTimeout(10_000) { second!!.join() } }
        assertTrue(first.isCancelled)
        val answers = runBlocking { dao.history(c.id) }.filter { it.role == "assistant" }
        assertEquals(listOf("Cancelled", "Completed"), answers.map { it.status })
        assertEquals("new answer", answers.last().text)
        assertTrue(c.id !in engine.active.value)
        assertTrue(runtime.running.value.isEmpty())
    }

    /** A retry Stop is classified exactly like a first-attempt Stop: once the retried request has
     * reached the provider the outcome is unknown, so it is never a confirmed Cancelled and the
     * Retry button must not blindly re-send a possibly billed request. */
    @Test
    fun stopAfterAnImageRetryWasSentIsAmbiguousAndBlocksABlindResend() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        TestServer.networkDown = true
        val failed = send(c, provider, model, "намалюй кота на даху", force = true)
        TestServer.networkDown = false
        // The image server hangs; Stop must cancel the job and the HTTP call.
        TestServer.handler = { r -> if (r.path!!.contains("/images")) imageOk().setHeadersDelay(30, java.util.concurrent.TimeUnit.SECONDS) else MockResponse().setResponseCode(404) }
        val job = engine.retryImageAsync(failed.id, c.id) {}!!
        runBlocking {
            withTimeout(10_000) { while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(20) }
            assertNull("second tap while running is ignored", engine.retryImageAsync(failed.id, c.id) {})
            val started = System.currentTimeMillis()
            engine.cancelAndJoin(c.id)
            assertTrue("cancel does not wait for the server", System.currentTimeMillis() - started < 5_000)
        }
        assertTrue(job.isCancelled)
        assertTrue(c.id !in engine.active.value)
        val stopped = runBlocking { dao.message(failed.id)!! }
        assertEquals("Failed", stopped.status)
        assertEquals("UNKNOWN", JSONObject(stopped.meta).getJSONObject("imageFailure").getString("remoteRequestState"))
        assertEquals(FailureCategory.RECOVERY_REQUIRED, present(stopped).category)
        assertEquals(JobState.RECOVERY_REQUIRED, runBlocking { jobs.forMessage(failed.id) }?.jobState)
        // …and the Retry button refuses to re-send it blindly.
        val sent = TestServer.requests.count { it.path!!.contains("/images") }
        assertTrue(runBlocking { engine.retryImage(failed.id) }.orEmpty().contains(appText(R.string.retry_maybe_accepted)))
        assertEquals(sent, TestServer.requests.count { it.path!!.contains("/images") })
        assertEquals(1, runBlocking { dao.history(c.id) }.count { it.role == "assistant" })
    }

    @Test
    fun emptyImageRetryIsTerminalFailureWithNoRuntimeOrSceneLeak() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        TestServer.networkDown = true
        val failed = send(c, provider, model, "намалюй кота на даху", force = true)
        TestServer.networkDown = false
        TestServer.handler = { r ->
            if (r.path!!.contains("/images")) MockResponse().setBody("{\"data\":[]}")
            else TestServer.sse(Fixtures.chunk("Наступна відповідь"), Fixtures.finish(), "[DONE]")
        }
        runBlocking { withTimeout(20_000) { engine.retryImageAsync(failed.id, c.id) {}!!.join() } }
        val terminal = runBlocking { dao.message(failed.id)!! }
        assertEquals("Failed", terminal.status)
        assertEquals("[]", terminal.images)
        assertTrue(JSONObject(terminal.meta).has("imageFailure"))
        assertTrue(c.id !in engine.active.value)
        assertTrue(runtime.running.value.isEmpty())
        val next = send(c, provider, model, "Що далі?", force = false)
        assertEquals("Completed", next.status)
        assertTrue(runBlocking { visual.state(c.id)?.activeImage }.isNullOrBlank())
        assertTrue(runBlocking { visual.allSnapshots(c.id) }.isEmpty())
    }

    /**
     * BUG7 (device report, CRITICAL): sometimes after Send the model showed nothing at all — Stop
     * inactive, Send available again, as if the turn had quietly succeeded with an empty reply. A
     * provider ending the stream with a bare `finish_reason` and no content delta at all (no
     * content, no tool call) — a real, provider-side shape, not a FlaK bug to paper over — is
     * exactly this: previously the engine still marked it "Completed" because it only asked
     * "were there tool calls to run next", never "is there anything to show". It must now end
     * Failed, with a specific reason, Retry offered — never an invisible Completed turn.
     */
    @Test
    fun aTurnWithNoTextNoImageAndNoToolCallNeverEndsAsAQuietCompletedSuccess() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        // No content chunk at all: the stream opens and immediately finishes with an empty delta.
        TestServer.handler = { r -> TestServer.sse(Fixtures.finish(), "[DONE]") }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "hi")) }
        runBlocking { withTimeout(10_000) { engine.generate(c, provider, model, ChatSettings())!!.join() } }
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("an empty turn is a failure, never a silent Completed", "Failed", answer.status)
        assertTrue("no visible text was produced", answer.text.isBlank())
        assertEquals("EmptyResponse", JSONObject(answer.meta).getJSONObject("error").getString("kind"))
        assertEquals(FailureCategory.EMPTY_RESPONSE, present(answer).category)
        assertTrue("a specific reason is shown, not a generic error", present(answer).title.isNotBlank())
        assertTrue(c.id !in engine.active.value)
    }

    /**
     * DEVICE FAIL (dev.15, Task 6): Gemini ended a turn with no content and
     * finish_reason="content_filter: PROHIBITED_CONTENT" — a genuine safety block, not a silent
     * empty reply — but FlaK showed the generic "Empty response" classification. The turn still
     * ends Failed with kind EmptyResponse (unchanged, per BUG7 above: no text/image/tool call is
     * always a failure), but its FailureCategory must be CONTENT_BLOCKED, never EMPTY_RESPONSE.
     */
    @Test
    fun aSafetyBlockedEmptyTurnIsClassifiedAsContentBlockedNotEmptyResponse() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        TestServer.handler = { r -> TestServer.sse(Fixtures.finish("content_filter: PROHIBITED_CONTENT"), "[DONE]") }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "hi")) }
        runBlocking { withTimeout(10_000) { engine.generate(c, provider, model, ChatSettings())!!.join() } }
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("Failed", answer.status)
        assertEquals("EmptyResponse", JSONObject(answer.meta).getJSONObject("error").getString("kind"))
        assertEquals(FailureCategory.CONTENT_BLOCKED, present(answer).category)
        assertNotEquals(FailureCategory.EMPTY_RESPONSE, present(answer).category)
    }

    /**
     * FAIL-02 (backup 2026-11-01 18:22, Character 1 on gemini-4-argon at 08:40): OpenRouter streamed Google's refusal as an
     * error chunk with code 403 «Gemini blocked the request: PROHIBITED_CONTENT». FlaK read the 403 as «Unauthorized», and the
     * failed turn marked the model «Недійсний API-ключ» in the picker for ten minutes, while the card said the provider
     * refused the request. A content refusal is the provider answering: never a bad key, never an unavailable model.
     */
    @Test
    fun aProvidersContentRefusalIsNeverABadKeyOrAnUnavailableModel() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val refusal = """{"id":"gen-1","object":"chat.completion.chunk","model":"google/gemini-4-argon","provider":"Google","choices":[],""" +
            """"error":{"code":403,"message":"Gemini blocked the request: PROHIBITED_CONTENT","metadata":{"error_type":"content_policy_violation","provider_code":"PROHIBITED_CONTENT"}}}"""
        TestServer.handler = { TestServer.sse(refusal) }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "hi")) }
        runBlocking { withTimeout(10_000) { engine.generate(c, provider, model, ChatSettings())!!.join() } }
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("Failed", answer.status)
        assertNotEquals("a refusal is no key fault", "Unauthorized", JSONObject(answer.meta).getJSONObject("error").getString("kind"))
        assertEquals(FailureCategory.CONTENT_BLOCKED, present(answer).category)
        val status = availability.runtime.value["${provider.id}|${model.id}"]?.first
        assertEquals("the provider answered: the model stays usable in the picker", dev.flak.ai.domain.ModelAvailability.Available, status)
        // A real 401/403 is still a key or access fault.
        assertEquals("Unauthorized", dev.flak.ai.domain.errorKind(403, """{"error":{"code":403,"message":"Key is disabled"}}"""))
    }

    /**
     * Device report (follow-up after dev.13): "Стоп викинув з додатку в чаті з агентом" (Stop threw
     * me out of the app in an agent chat). The chat()-cancellation race was fixed in dev.13, but
     * that only covers the plain streaming path; an agent's own tool call (here `generate_image`)
     * runs a SEPARATE network request (the image provider), from inside the tool-execution loop,
     * after the model's own response finished streaming. Stop while that request is in flight must
     * cancel cleanly too, never crash.
     */
    @Test
    fun stopDuringAnAgentsToolExecutionNeverThrows() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val agent = Agent(id = "researcher", name = "Дослідник", instruction = "Ти дослідник.", tools = "generate_image")
        runBlocking { dao.save(agent) }
        val c = Conversation.agent(agent).also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "намалюй лисицю")) }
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
        val job = engine.generate(c, provider, model, ChatSettings())!!
        runBlocking {
            withTimeout(10_000) { while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(10) }
            withTimeout(10_000) { engine.cancelAndJoin(c.id) }
        }
        assertTrue(job.isCancelled)
        assertTrue(c.id !in engine.active.value)
        // The Stop landed after the image request reached the provider: AMBIGUOUS, not a confirmed cancel.
        assertEquals("Failed", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.status)
    }

    /**
     * Race seen as a full-suite flake of the test above: Stop persists CANCEL_REQUESTED before the
     * asynchronous stage observer writes the post-submit `imagePhase`, and the observer skips a
     * CANCEL_REQUESTED job. The durable phase then still read "before sending", so a request that
     * had reached the provider was classified as a safe Cancelled. Here the durable Stop mark is
     * forced to land first, deterministically, before the image request's stage callbacks.
     */
    @Test
    fun stopMarkedBeforeThePhaseWriteStillClassifiesASentImageRequestAsAmbiguous() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val agent = Agent(id = "painter", name = "Художник", instruction = "Ти художник.", tools = "generate_image")
        runBlocking { dao.save(agent) }
        val c = Conversation.agent(agent).also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "намалюй лисицю")) }
        TestServer.handler = { r ->
            if (r.path!!.contains("/images")) MockResponse().setBodyDelay(30, java.util.concurrent.TimeUnit.SECONDS).setBody("{}")
            else {
                // The durable Stop mark lands before any image stage can be persisted.
                runBlocking { jobs.requestCancel(c.id, System.currentTimeMillis()) }
                TestServer.sse(
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls",
                        JSONArray().put(JSONObject().put("index", 0).put("id", "call_1").put("function",
                            JSONObject().put("name", "generate_image").put("arguments", """{"prompt":"a red fox"}"""))))))).toString(),
                    Fixtures.finish("tool_calls"),
                    "[DONE]",
                )
            }
        }
        val job = engine.generate(c, provider, model, ChatSettings())!!
        runBlocking {
            withTimeout(10_000) { while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(10) }
            withTimeout(10_000) { engine.cancelAndJoin(c.id) }
        }
        assertTrue(job.isCancelled)
        assertTrue(c.id !in engine.active.value)
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("Failed", answer.status)
        assertEquals(dev.flak.ai.data.JobState.RECOVERY_REQUIRED.name, runBlocking { jobs.forMessage(answer.id) }?.state)

        // The next request in the same chat still works.
        TestServer.handler = { TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]") }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "дякую")) }
        runBlocking { withTimeout(10_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join() } }
        val next = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("Completed", next.status)
        assertEquals("Готово.", next.text)
    }

    /**
     * Device report (follow-up after dev.13): "Стоп викинув з додатку... в чаті з персонажем при
     * генерації фото і тексту" (Stop threw me out during simultaneous photo+text generation in a
     * character chat) — the model writes visible text AND calls `generate_character_image` in the
     * same step; the image request (a real, separate network call from inside the tool-execution
     * loop) is still in flight when Stop is pressed.
     */
    @Test
    fun stopWhileACharacterSemanticPhotoRequestIsGeneratingNeverThrows() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val character = Character(id = "character2", name = "Character 2", memoryMode = "OFF")
        runBlocking { characters.save(character) }
        val c = Conversation.character(character).also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "скинь фото на свій розсуд і напиши щось")) }
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path!!.contains("/images") -> MockResponse().setBodyDelay(30, java.util.concurrent.TimeUnit.SECONDS).setBody("{}")
                body.contains("CHARACTER_TURN_DECISION") -> MockResponse().setHeader("Content-Type", "application/json").setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", false).toString())))).toString())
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
        val job = engine.generate(c, provider, model, ChatSettings())!!
        runBlocking {
            withTimeout(10_000) { while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(10) }
            withTimeout(10_000) { engine.cancelAndJoin(c.id) }
        }
        assertTrue(job.isCancelled)
        assertTrue(c.id !in engine.active.value)
        // The Stop landed after the image request reached the provider: AMBIGUOUS, not a confirmed cancel.
        assertEquals("Failed", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.status)
    }

    /**
     * DEVICE FAIL (dev.15 follow-up, "Character 2" / "Покажи мені де ти зараз"): a request the router
     * sends straight to the image pipeline WITHOUT any tool call — [ChatEngine.run]'s own
     * "imageRequested" branch (`RoutedIntent.direct`, or `forceImage` here to reach it deterministically)
     * — was reported to sometimes leave "Генерую зображення…" running after Cancel. The test above
     * only covers the TOOL-CALL path (the model itself calling `generate_character_image`); this is
     * the separate DIRECT route, which never goes near that code.
     */
    @Test
    fun stopDuringADirectCharacterImageRouteConvergesToCancelled() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val character = Character(id = "character22", name = "Character 2", memoryMode = "OFF")
        runBlocking { characters.save(character) }
        val c = Conversation.character(character).also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "покажи мені де ти зараз")) }
        TestServer.handler = { r -> if (r.path!!.contains("/images")) MockResponse().setBodyDelay(30, java.util.concurrent.TimeUnit.SECONDS).setBody("{}") else TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]") }
        val job = engine.generate(c, provider, model, ChatSettings(forceImage = true))!!
        runBlocking {
            withTimeout(10_000) { while (TestServer.requests.none { it.path!!.contains("/images") }) kotlinx.coroutines.delay(10) }
            withTimeout(10_000) { engine.cancelAndJoin(c.id) }
        }
        assertTrue(job.isCancelled)
        assertTrue("no zombie active-job entry for this conversation", c.id !in engine.active.value)
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        // The Stop landed after the image request reached the provider: AMBIGUOUS, not a confirmed cancel.
        assertEquals("Failed", answer.status)
        assertEquals("[]", answer.images)
    }

    /**
     * Adjacent defect found while investigating the STOP crash reports above: `LocalTools.run()`'s
     * `http_request` tool called OkHttp's raw blocking `execute()` directly, which ignores coroutine
     * cancellation entirely — Stop would not actually cancel this call until its own 45 s
     * `callTimeout`, unlike every other network call in the app. Fixed to use the same
     * cancellation-aware `awaitResponse()` already used by `PageReader`/`DuckDuckGoBackend`.
     */
    @Test
    fun stopDuringAnAgentsHttpRequestToolCancelsPromptlyNotAfterTheCallTimeout() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl()) }
        val model = runBlocking { dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
        val connectorBase = TestServer.namedBaseUrl()
        val agent =
            Agent(
                id = "connector-agent",
                name = "Конектор",
                instruction = "i",
                tools = "http_request",
                config = JSONObject().put("http", JSONObject().put("baseUrl", connectorBase).put("methods", JSONArray().put("GET"))).toString(),
            )
        runBlocking { dao.save(agent) }
        val c = Conversation.agent(agent).also { runBlocking { dao.save(it) } }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "перевір статус сервісу")) }
        TestServer.handler = { r ->
            // Headers delayed (connecting/waiting for a response) — the phase this fix actually
            // covers. A slow BODY after headers already arrived is a separate, narrower, pre-existing
            // gap (a plain blocking stream read once awaitResponse() has already resumed), documented
            // in TASKS.md rather than fixed here.
            if (r.path!!.endsWith("/status")) MockResponse().setHeadersDelay(30, java.util.concurrent.TimeUnit.SECONDS).setBody("{}")
            else
                TestServer.sse(
                    JSONObject().put(
                        "choices",
                        JSONArray().put(
                            JSONObject().put("index", 0).put(
                                "delta",
                                JSONObject().put(
                                    "tool_calls",
                                    JSONArray().put(JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "http_request").put("arguments", """{"method":"GET","path":"/status"}"""))),
                                ),
                            ),
                        ),
                    ).toString(),
                    Fixtures.finish("tool_calls"),
                    "[DONE]",
                )
        }
        val job = engine.generate(c, provider, model, ChatSettings())!!
        runBlocking {
            withTimeout(10_000) { while (TestServer.requests.none { it.path!!.endsWith("/status") }) kotlinx.coroutines.delay(20) }
            val started = System.currentTimeMillis()
            withTimeout(10_000) { engine.cancelAndJoin(c.id) }
            assertTrue("Stop cancels promptly, not after the tool's own 45 s call timeout", System.currentTimeMillis() - started < 5_000)
        }
        assertTrue(job.isCancelled)
        assertTrue(c.id !in engine.active.value)
        assertEquals("Cancelled", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.status)
        // ENG-04 (audit 9.5.0): the tool's card kept its spinner after Stop, and after a restart too.
        val tool = runBlocking { dao.history(c.id) }.single { it.role == "tool" }
        assertEquals("cancelled", JSONObject(tool.text).getString("status"))
    }
}
