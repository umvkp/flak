package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.ContinuityEngine
import dev.flak.ai.domain.character.describeGap
import dev.flak.ai.domain.context.CharacterWorld
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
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

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class TextTimePlaceContinuityTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine

    private lateinit var character: Character
    private lateinit var chat: Conversation
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val now = System.currentTimeMillis()
    @Volatile private var replyText = "Зараз ще перераховую блістери в аптеці."

    @Before
    fun setUp() = runBlocking {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("You maintain long-term memory") -> MockResponse().setBody(
                    JSONObject().put(
                        "choices",
                        JSONArray().put(
                            JSONObject().put(
                                "message",
                                JSONObject().put("role", "assistant").put("content", "{\"memories\":[]}"),
                            ),
                        ),
                    ).toString(),
                )
                else -> TestServer.sse(Fixtures.chunk(replyText), Fixtures.finish(), "[DONE]")
            }
        }
        provider = Fixtures.seedProvider(dao, prefs)
        model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        character = Character(id = "continuity-char", name = "Ірина", memoryMode = "AUTOMATIC")
        characters.save(character)
        chat = Conversation.character(character).also { dao.save(it) }
    }

    @Test
    fun sharedWorldIsIncludedInActiveChatContextAndNotDuplicatedOnItsOwnSourceTurn() = runBlocking {
        val m1 = Message(conversationId = chat.id, role = "user", text = "Рахую таблетки в аптеці", status = "Completed", created = now - 90_000L).also { dao.save(it) }
        val a1 = Message(conversationId = chat.id, role = "assistant", text = "Помагаю тобі розкласти", status = "Completed", created = now - 75_000L).also { dao.save(it) }
        visual.save(
            VisualState(
                conversationId = chat.id,
                characterId = character.id,
                world = CharacterWorld(
                    characterLocation = "в аптеці",
                    characterActivity = "рахує таблетки",
                    characterClothing = "білий халат",
                    sceneSource = "CHARACTER",
                    sceneMessageId = a1.id,
                    updated = now - 60_000L,
                ).toJson(),
            ),
        )
        val m2 = Message(conversationId = chat.id, role = "user", text = "Що робиш зараз?", status = "Completed", created = now - 5_000L).also { dao.save(it) }
        val assembled = assembler.assemble(chat.id, ContextAssembler.Options(model = "test", now = now))
        assertTrue("SHARED_WORLD must be present during active chat: ${assembled.system}", assembled.system.contains("в аптеці"))
        assertTrue(assembled.system.contains("рахує таблетки"))
        assertTrue(assembled.system.contains("білий халат"))

        // When world came directly from the current message being answered, it should not be duplicated.
        visual.save(
            VisualState(
                conversationId = chat.id,
                characterId = character.id,
                world = CharacterWorld(
                    characterLocation = "в аптеці",
                    characterActivity = "рахує таблетки",
                    sourceMessageId = m2.id,
                    sceneMessageId = m2.id,
                    updated = now - 2_000L,
                ).toJson(),
            ),
        )
        val onSource = assembler.assemble(chat.id, ContextAssembler.Options(model = "test", now = now))
        assertFalse(
            "Do not duplicate SHARED_WORLD for the exact turn that set it: ${onSource.system}",
            onSource.system.contains("Current scene") || onSource.system.contains("в аптеці"),
        )
    }

    @Test
    fun deliveringAPhotoDoesNotWipeCharacterWorldForTextReplies() = runBlocking {
        dao.save(Message(conversationId = chat.id, role = "user", text = "Я на кухні", status = "Completed", created = now - 90_000L))
        val a1 = Message(conversationId = chat.id, role = "assistant", text = "Готую сніданок", status = "Completed", created = now - 75_000L).also { dao.save(it) }
        val snapshot = VisualSnapshot(
            conversationId = chat.id,
            messageId = a1.id,
            intent = "CHARACTER_PHOTO",
            characterId = character.id,
            created = now - 30_000L,
        ).also { visual.save(it) }
        visual.save(
            VisualState(
                conversationId = chat.id,
                characterId = character.id,
                activeSnapshotId = snapshot.id,
                world = CharacterWorld(
                    characterLocation = "на кухні",
                    characterActivity = "готує сніданок",
                    characterClothing = "домашня футболка",
                    sceneMessageId = a1.id,
                    updated = now - 60_000L,
                ).toJson(),
            ),
        )
        dao.save(Message(conversationId = chat.id, role = "user", text = "Що далі?", status = "Completed", created = now - 5_000L))
        val assembled = assembler.assemble(chat.id, ContextAssembler.Options(model = "test", now = now))
        assertTrue("Photo delivery must not wipe location for text chat: ${assembled.system}", assembled.system.contains("на кухні"))
        assertTrue(assembled.system.contains("готує сніданок"))
        assertTrue(assembled.system.contains("домашня футболка"))
    }

    @Test
    fun elapsedTimeLineIncludesSecondsAndMinutesBesideLocalTime() = runBlocking {
        assertNull("Existing describeGap contract <10m unchanged", describeGap(30_000L))
        dao.save(Message(conversationId = chat.id, role = "user", text = "Привіт", status = "Completed", created = now - 30_000L))
        dao.save(Message(conversationId = chat.id, role = "assistant", text = "Привіт", status = "Completed", created = now - 25_000L))
        dao.save(Message(conversationId = chat.id, role = "user", text = "І ще раз", status = "Completed", created = now))
        val secAssembled = assembler.assemble(chat.id, ContextAssembler.Options(model = "test", now = now))
        val secLine = secAssembled.system.lines().firstOrNull { it.contains("Local time:") }.orEmpty()
        assertTrue("Local time line should carry short elapsed seconds: $secLine", secLine.contains("25 seconds"))

        val chatMin = Conversation.character(character).also { dao.save(it) }
        dao.save(Message(conversationId = chatMin.id, role = "user", text = "Починаю", status = "Completed", created = now - 5 * 60_000L))
        dao.save(Message(conversationId = chatMin.id, role = "assistant", text = "Чекаю", status = "Completed", created = now - 4 * 60_000L))
        dao.save(Message(conversationId = chatMin.id, role = "user", text = "Ось я", status = "Completed", created = now))
        val minAssembled = assembler.assemble(chatMin.id, ContextAssembler.Options(model = "test", now = now))
        val minLine = minAssembled.system.lines().firstOrNull { it.contains("Local time:") }.orEmpty()
        assertTrue("Local time line should carry short elapsed minutes: $minLine", minLine.contains("4 minutes"))
    }

    @Test
    fun characterTemplateIncludesPositiveTimeAndPlaceContinuityRule() = runBlocking {
        dao.save(Message(conversationId = chat.id, role = "user", text = "Привіт", status = "Completed", created = now - 5_000L))
        val assembled = assembler.assemble(chat.id, ContextAssembler.Options(model = "test", now = now))
        assertTrue(
            "Positive time & place continuity rule must be present: ${assembled.system}",
            assembled.system.contains("Actions, chores and travel take real time"),
        )
    }

    @Test
    fun transitionTriggersImmediatelyUpdateWorldAndMarkExtractionDue() = runBlocking {
        assertTrue(continuity.extractionDue(userTurnsSinceLast = 1, lastUserText = "Я вже прийшла додому"))
        assertTrue(continuity.extractionDue(userTurnsSinceLast = 1, lastUserText = "Ну як ти?", lastReplyText = "Я пішла в салон"))

        val base = CharacterWorld(characterLocation = "в аптеці", characterActivity = "рахує таблетки", updated = now - 10_000L)
        val ignored = base.applyTransitionFromText("Якщо піду додому, напишу", "m_cond", "CHARACTER", now - 5_000L)
        assertEquals("Conditional transition must not overwrite world", "в аптеці", ignored.characterLocation)
        assertEquals("рахує таблетки", ignored.characterActivity)

        val moved = base.applyTransitionFromText("Я вже прийшла додому, скидаю куртку", "m_home", "CHARACTER", now - 4_000L)
        assertEquals("вдома", moved.characterLocation)
        assertEquals("", moved.characterActivity)

        replyText = "Я вже прийшла додому, скидаю куртку."
        visual.save(dev.flak.ai.data.VisualState(conversationId = chat.id, characterId = character.id, world = base.toJson()))
        dao.save(Message(conversationId = chat.id, role = "user", text = "Ти вже вдома?", created = now - 1_000L))
        withTimeout(20_000L) {
            engine.generate(dao.conversation(chat.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        val world = CharacterWorld.parse(visual.state(chat.id)?.world)
        assertEquals("вдома", world.characterLocation)
        // KON-04 (audit 9.5.0): «Згенерувати знову» takes the reply away, and the place it set goes with it.
        val reply = dao.history(chat.id).last { it.role == "assistant" }
        continuity.forgetReplies(character.id, listOf(reply))
        dao.delete(reply)
        assertEquals("the place before the deleted reply", "в аптеці", CharacterWorld.parse(visual.state(chat.id)?.world).characterLocation)
    }

    @Test
    fun newerDeliveredPhotoLocationOverridesStalePrePhotoWorldGuidance() = runBlocking {
        val m1 = Message(conversationId = chat.id, role = "user", text = "Що робиш?", status = "Completed", created = now - 80_000L).also { dao.save(it) }
        val a1 = Message(conversationId = chat.id, role = "assistant", text = "Ось я", status = "Completed", created = now - 25_000L).also { dao.save(it) }
        val staleWorld = CharacterWorld(
            characterLocation = "на сходах",
            sourceMessageId = m1.id,
            updated = now - 60_000L,
            characterLocationAt = now - 60_000L,
        )
        val photoScene = dev.flak.ai.domain.character.VisualScene(location = "on the bed", clothing = "oversized t-shirt", updated = now - 20_000L)
        val snapshot = VisualSnapshot(
            conversationId = chat.id,
            messageId = a1.id,
            requestMessageId = m1.id,
            intent = "CHARACTER_PHOTO",
            characterId = character.id,
            context = photoScene.toJson().toString(),
            created = now - 20_000L,
        ).also { visual.save(it) }
        visual.save(
            VisualState(
                conversationId = chat.id,
                characterId = character.id,
                world = staleWorld.toJson().toString(),
                scene = photoScene.toJson().toString(),
                activeSnapshotId = snapshot.id,
                updated = now - 20_000L,
            )
        )
        dao.save(Message(conversationId = chat.id, role = "user", text = "Де ти спиш?", status = "Completed", created = now - 5_000L))

        val assembled = assembler.assemble(chat.id, ContextAssembler.Options(model = "test", now = now))
        assertTrue("Expected delivered photo location in SHARED_WORLD: ${assembled.system}", assembled.system.contains("on the bed"))
        assertFalse("Stale 'do not infer' rule must not block newer delivered photo location", assembled.system.contains("Do not infer physical facts from photo metadata."))
    }

    @Test
    fun characterContextIncludesRealDayPartOnLocalTimeLine() = runBlocking {
        val zone = java.time.ZoneId.systemDefault()
        val lunchNow = java.time.ZonedDateTime.of(2026, 12, 5, 13, 15, 0, 0, zone).toInstant().toEpochMilli()
        dao.save(Message(conversationId = chat.id, role = "user", text = "Привіт", status = "Completed", created = lunchNow - 5_000L))

        val assembled = assembler.assemble(chat.id, ContextAssembler.Options(model = "test", now = lunchNow))
        val timeLine = assembled.system.lines().firstOrNull { it.contains("Local time:") }.orEmpty()
        assertTrue("Expected midday / lunchtime cue on Local time line: $timeLine", timeLine.contains("midday / lunchtime"))
        assertTrue("Expected greeting/day-night guidance on Local time line: $timeLine", timeLine.contains("match greetings and day/night cues"))
    }

    @Test
    fun newerDeliveredPhotoLocationOverridesStaleWorldEvenAfterUserLocationUpdate() = runBlocking {
        val m1 = Message(conversationId = chat.id, role = "user", text = "Ти на сходах", status = "Completed", created = now - 90_000L).also { dao.save(it) }
        val a1 = Message(conversationId = chat.id, role = "assistant", text = "Ось фото", status = "Completed", created = now - 30_000L).also { dao.save(it) }
        val photoScene = dev.flak.ai.domain.character.VisualScene(location = "On the bed in a bedroom", clothing = "grey knit sweater", updated = now - 30_000L)
        val snapshot = VisualSnapshot(
            conversationId = chat.id,
            messageId = a1.id,
            requestMessageId = m1.id,
            intent = "CHARACTER_PHOTO",
            characterId = character.id,
            context = photoScene.toJson().toString(),
            created = now - 30_000L,
        ).also { visual.save(it) }
        // User later says "Я вдома" — updates userLocation & world.updated without refreshing stale characterLocationAt.
        val worldAfterUserMove = CharacterWorld(
            userLocation = "home",
            characterLocation = "на сходах",
            sourceMessageId = m1.id,
            updated = now - 10_000L,
            characterLocationAt = now - 60_000L,
        )
        visual.save(
            VisualState(
                conversationId = chat.id,
                characterId = character.id,
                world = worldAfterUserMove.toJson(),
                scene = photoScene.toJson().toString(),
                activeSnapshotId = snapshot.id,
                updated = now - 10_000L,
            )
        )
        dao.save(Message(conversationId = chat.id, role = "user", text = "Я вдома", status = "Completed", created = now - 5_000L))

        val assembled = assembler.assemble(chat.id, ContextAssembler.Options(model = "test", now = now))
        assertTrue("Expected delivered photo location in SHARED_WORLD: ${assembled.system}", assembled.system.contains("On the bed in a bedroom"))
        assertFalse("Stale characterLocation must not contradict newer delivered photo: ${assembled.system}", assembled.system.contains("на сходах"))
    }
}
