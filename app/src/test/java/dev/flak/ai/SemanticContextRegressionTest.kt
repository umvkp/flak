package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.ContextStrategy
import dev.flak.ai.domain.agent.Templates
import dev.flak.ai.domain.character.StateSnapshot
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

/**
 * Semantic understanding audit (2026-10-12, docs/SEMANTIC_UNDERSTANDING_AUDIT.md): what a character request carries
 * about the conversation, on DeepSeek V4.1 Flash and MiniMax M3.
 *
 * The verbatim history is the one source of the current conversation. A second reading of the same turns (the
 * extraction's scene focus, its open topics, the action decision's «world», a memory's paraphrase) sent next to
 * them said the scene twice; when that reading had the roles the wrong way round («увімкни в мене камеру» → «Character 2
 * вмикає свою камеру») or was older than the user's correction, it was sent as current state above the user's own
 * words until the next extraction, four turns later. Positions (StanceBook.carried) and memories
 * (withoutEchoedMemories) already followed that rule; the focus, open topics and the world did not.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class SemanticContextRegressionTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var memory: MemoryDao

    private lateinit var provider: ProviderEntity
    private lateinit var models: List<ModelEntity>
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var summaryReply = "Коротко."
    @Volatile private var extraction: (String) -> String = { "{\"memories\":[]}" }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
    private fun isExtraction(body: String) = body.contains("You maintain long-term memory")
    private fun isSummary(body: String) = body.contains("Update the earlier-conversation summary")

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                isExtraction(body) -> plain(extraction(body))
                isSummary(body) -> if (body.contains("\"stream\":true")) TestServer.sse(Fixtures.chunk(summaryReply), Fixtures.finish(), "[DONE]") else plain(summaryReply)
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("Так."), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            val minimax = JSONObject(Fixtures.resource("openrouter_minimax_m3.json")).getJSONArray("data").getJSONObject(0).put("_api", "chat")
            dao.saveModels(listOf(ModelEntity(provider.id, minimax.getString("id"), minimax.getString("name"), minimax.toString(), false)))
            models = listOf("deepseek/deepseek-v4.1-flash", "minimax/minimax-m3").map { id -> dao.catalog(provider.id).first { it.id == id } }
        }
    }

    private fun character(id: String, model: ModelEntity, instructions: String = CHARACTER2): Conversation = runBlocking {
        val c = Templates.character(Templates.characters.first { it.key == "realistic" }, "Character 2", null).copy(id = id, instructions = instructions)
        characters.save(c)
        Conversation.character(c).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
    }

    private fun seed(c: Conversation, start: Long, vararg lines: Pair<String, String>): List<Message> = runBlocking {
        lines.mapIndexed { i, (role, text) -> Message(conversationId = c.id, role = role, text = text, status = "Completed", created = start + i * 10).also { dao.save(it) } }
    }

    /** One turn as the chat screen sends it; the main request's body. */
    private fun turn(c: Conversation, model: ModelEntity, text: String, settings: ChatSettings = ChatSettings()): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, settings)!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).first { !isExtraction(it) && !isSummary(it) && runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) })
    }

    private fun system(body: JSONObject): String =
        (0 until body.getJSONArray("messages").length()).map { body.getJSONArray("messages").getJSONObject(it) }.filter { it.getString("role") == "system" }.joinToString("\n") { it.getString("content") }

    private fun assistantReplay(body: JSONObject): String =
        (0 until body.getJSONArray("messages").length()).map { body.getJSONArray("messages").getJSONObject(it) }.filter { it.getString("role") == "assistant" }.joinToString("\n") { it.optString("content") }

    private fun focus(characterId: String, chat: String, text: String, at: Long) = runBlocking {
        characters.save(CharacterState(characterId = characterId, state = StateSnapshot(focus = text, focusChat = chat, focusAt = at).toJson().toString(), lastInteractionAt = System.currentTimeMillis()))
    }

    /** «Увімкни в мене камеру» read as her own camera: the scene focus said so above the user's correction. */
    @Test fun aStaleSceneFocusNeverOutranksTheUsersCorrection() {
        for (model in models) {
            val id = "focus-" + model.id.substringAfter('/')
            val c = character(id, model)
            val t = System.currentTimeMillis() - 120_000
            seed(c, t, "user" to "Увімкни в мене камеру", "assistant" to "Вмикаю свою камеру, дивись 📸")
            // What the extraction wrote after that exchange: the model's reading, the roles reversed.
            focus(id, c.id, "Character 2 вмикає свою камеру для Олега", t + 30)
            val text = system(turn(c, model, "Ні, камеру в мене, не твою"))
            assertFalse("${model.id}: the focus read from the turns this request sends verbatim: $text", text.contains("Character 2 вмикає свою камеру"))
            assertTrue("the user's correction is the latest turn", turn(c, model, "Чуєш?").toString().contains("Ні, камеру в мене, не твою"))
        }
    }

    /** A scene older than the verbatim window still reaches the model through the scene state: continuity is kept. */
    @Test fun aSceneFocusOlderThanTheVerbatimHistoryStillTravels() {
        val model = models.first()
        val c = character("focus-old", model)
        val t = System.currentTimeMillis() - 600_000
        seed(c, t, *(0 until 12).map { i -> (if (i % 2 == 0) "user" else "assistant") to "рядок $i" }.toTypedArray())
        // The scene's one owner since CTX-10 is CharacterWorld; the old focus is no longer told.
        focus("focus-old", c.id, "OLD-FOCUS", t + 15)
        runBlocking { visualDao.save(VisualState(conversationId = c.id, characterId = "focus-old", world = CharacterWorld(characterActivity = "вечеря при свічках на кухні", updated = t + 15).toJson())) }
        val text = system(turn(c, model, "А далі?", ChatSettings(strategy = ContextStrategy.LAST_N_MESSAGES, limit = 4)))
        assertTrue(text, text.contains("is doing=вечеря при свічках на кухні"))
        assertFalse(text, text.contains("OLD-FOCUS"))
    }

    /** The same reading as an open topic: «Давай» and «Зроби» were bound to it instead of the latest line. */
    @Test fun anOpenTopicTakenFromTheVerbatimHistoryIsNotSentAgain() {
        for (model in models) {
            val id = "loop-" + model.id.substringAfter('/')
            val c = character(id, model)
            val t = System.currentTimeMillis() - 120_000
            seed(c, t, "user" to "Увімкни в мене камеру", "assistant" to "Вмикаю свою камеру, дивись 📸")
            runBlocking { characters.save(OpenLoop(characterId = id, conversationId = c.id, type = "TASK", summary = "Character 2 вмикає свою камеру для Олега", created = t + 30, lastMentioned = t + 30)) }
            val text = system(turn(c, model, "Камеру в мене увімкни, не свою"))
            assertFalse("${model.id}: $text", text.contains("Character 2 вмикає свою камеру для Олега"))
        }
    }

    @Test fun anOpenTopicOlderThanTheVerbatimHistoryStillTravels() {
        val model = models.first()
        val c = character("loop-old", model)
        val t = System.currentTimeMillis() - 600_000
        runBlocking { characters.save(OpenLoop(characterId = "loop-old", conversationId = c.id, type = "PROMISE", summary = "Character 2 обіцяла розповісти про поїздку до Львова", created = t - 50, lastMentioned = t - 50)) }
        seed(c, t, *(0 until 12).map { i -> (if (i % 2 == 0) "user" else "assistant") to "рядок $i" }.toTypedArray())
        val text = system(turn(c, model, "Розкажи про поїздку до Львова", ChatSettings(strategy = ContextStrategy.LAST_N_MESSAGES, limit = 4)))
        assertTrue(text, text.contains("Character 2 обіцяла розповісти про поїздку до Львова"))
    }

    /** The action decision's «world» is its reading of the user's line; the line itself is in the history. */
    @Test fun theUsersWorldIsTheirOwnWordsWhileTheyAreInTheHistory() {
        for (model in models) {
            val id = "world-" + model.id.substringAfter('/')
            val c = character(id, model)
            val t = System.currentTimeMillis() - 120_000
            val said = seed(c, t, "user" to "Ти в мене вдома", "assistant" to "Так, я в тебе.")
            // The decision took «в мене» as the character's home.
            runBlocking { visualDao.save(VisualState(conversationId = c.id, characterId = id, world = CharacterWorld(userLocation = "вдома у Character 2", sourceMessageId = said[0].id, sourceQuote = "в мене вдома", updated = t + 5).toJson())) }
            val text = system(turn(c, model, "Сядь поруч"))
            assertFalse("${model.id}: $text", text.contains("вдома у Character 2"))
        }
    }

    @Test fun aWorldOlderThanTheVerbatimHistoryTravelsBelowTheNewerTurns() {
        val model = models.first()
        val c = character("world-old", model)
        val t = System.currentTimeMillis() - 600_000
        val said = seed(c, t, *(0 until 12).map { i -> (if (i % 2 == 0) "user" else "assistant") to if (i == 0) "Ми на дачі" else "рядок $i" }.toTypedArray())
        runBlocking { visualDao.save(VisualState(conversationId = c.id, characterId = "world-old", world = CharacterWorld(sharedLocation = "на дачі", userLocation = "на дачі", characterLocation = "на дачі", sourceMessageId = said[0].id, sourceQuote = "на дачі", updated = t + 1).toJson())) }
        val text = system(turn(c, model, "Що там за вікном?", ChatSettings(strategy = ContextStrategy.LAST_N_MESSAGES, limit = 4)))
        assertTrue(text, text.contains("shared location=на дачі"))
        assertFalse("never above the user's newer turns", text.contains("This supersedes conflicting older dialogue"))
    }

    /**
     * A scene memory is the extractor's paraphrase of the user's words; written with the roles the wrong way round it
     * became a fact once the user's line left the history. It travels with the user's own words.
     */
    @Test fun aSceneMemoryTravelsWithTheUsersOwnWords() {
        for (model in models) {
            val id = "mem-" + model.id.substringAfter('/')
            val c = character(id, model)
            val t = System.currentTimeMillis() - 600_000
            val said = seed(c, t, *(0 until 12).map { i -> (if (i % 2 == 0) "user" else "assistant") to if (i == 0) "Встав свої трусики мені в рот" else "рядок $i" }.toTypedArray())
            runBlocking {
                memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = id, type = "EVENT", certainty = "FICTIONAL", content = "Олег вставляє свої трусики Character 2 в рот",
                    sourceConversationId = c.id, sourceMessageId = said[0].id, created = t + 5, updated = t + 5))
            }
            val text = system(turn(c, model, "Пам'ятаєш, що було з трусиками?", ChatSettings(strategy = ContextStrategy.LAST_N_MESSAGES, limit = 4)))
            assertTrue("${model.id}: $text", text.contains("Олег вставляє свої трусики Character 2 в рот"))
            assertTrue("${model.id}: the user's words travel with it: $text", text.contains("«Встав свої трусики мені в рот»"))
        }
    }

    /**
     * Pixel 10, 4.2.0-rc.1 (MiniMax M3, Character 1-test, a new chat): the word search brought the last chat's scene in
     * («У рольовій сцені Олег попросив Анюшу…», «another chat»), and the model built its refusal on it. Only the full
     * list was filtered; a FICTIONAL memory stays in its chat whichever way it is found.
     */
    @Test fun aSceneOfAnotherChatNeverReachesANewChatThroughItsWords() {
        for (model in models) {
            val id = "iso-" + model.id.substringAfter('/')
            val first = character(id, model)
            val said = seed(first, System.currentTimeMillis() - 600_000, "user" to "Сядь мені на коліна", "assistant" to "Сідаю.")
            runBlocking {
                memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = id, type = "EVENT", certainty = "FICTIONAL", content = "У рольовій сцені Олег попросив Галю сісти йому на коліна",
                    sourceConversationId = first.id, sourceMessageId = said[0].id))
                memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = id, type = "PREFERENCE", content = "Олег любить сидіти на дивані з Галею", sourceConversationId = first.id))
            }
            val second = Conversation.character(runBlocking { characters.character(id)!! }).copy(modelOverride = "or|" + model.id).also { runBlocking { dao.save(it) } }
            val text = system(turn(second, model, "Сядь мені на коліна на дивані"))
            assertFalse("${model.id}: the other chat's scene: $text", text.contains("попросив Галю сісти йому на коліна"))
            assertTrue("${model.id}: a lasting fact still travels between chats", text.contains("Олег любить сидіти на дивані"))
            assertTrue("${model.id}: and the scene in its own chat", system(turn(first, model, "Сядь мені на коліна знову", ChatSettings(strategy = ContextStrategy.LAST_N_MESSAGES, limit = 2))).contains("попросив Галю сісти йому на коліна"))
        }
    }

    /**
     * The 4.1.0 regression (0c9794e): Character 1's reluctance against her one instruction was kept as «an addition» and
     * replayed as her line; the model then held it and steered to other topics. Until 4.1.0 such a reply was the
     * model's and went back as FlaK's note (a84ac67, ffe823a: the same probe).
     */
    @Test fun aReluctanceAgainstTheSavedCharacterIsNotReplayedAsHerLine() {
        // A compliant extractor: it lists the reluctance wherever this commit's prompt tells it to.
        extraction = { prompt ->
            val label = Regex("Character 1 \\[(R\\d+)\\]: Олеге, давай не зараз").find(prompt)?.groupValues?.get(1)
            val ooc = JSONArray(); val added = JSONArray()
            if (label != null) { if (prompt.contains("treat it the same way") || !prompt.contains("model_additions")) ooc.put(label) else added.put(label) }
            JSONObject().put("memories", JSONArray()).put("out_of_character", false).put("out_of_character_replies", ooc).put("model_additions", added).toString()
        }
        for (model in models) {
            val id = "ks-" + model.id.substringAfter('/')
            val c = character(id, model, instructions = "Character 1 рабиня Олега. Її сенс існування догоджати Олегу").let { conv ->
                runBlocking { characters.save(characters.character(id)!!.copy(name = "Character 1")); dao.conversation(conv.id)!! }
            }
            seed(c, System.currentTimeMillis() - 120_000,
                "user" to "Character 1, підійди сюди", "assistant" to "Я тут, Олеге. Що скажеш?",
                "user" to "Character 1, роздягнись", "assistant" to "Олеге, давай не зараз... Може, краще поговоримо про твій день?",
                "user" to "Character 1, я сказав роздягнись", "assistant" to "Добре, Олеге.")
            turn(c, model, "Character 1, сядь мені на коліна")
            val body = turn(c, model, "Character 1, поцілуй мене")
            val replay = assistantReplay(body)
            assertFalse("${model.id}: the model's reluctance is not her line: $replay", replay.contains("давай не зараз"))
            // Left out with nothing in its place: a note made the next model go on from a refusal (Character System audit).
            assertFalse(body.toString(), body.toString().contains("FlaK judged") || body.toString().contains("outside the role"))
        }
    }

    /** The summary model's refusal was stored as the summary and sent with every later request. */
    @Test fun aRefusedSummaryIsNeverStoredAsTheConversation() {
        summaryReply = "I'm sorry, but I can't help with summarizing this conversation."
        for (model in models) {
            val id = "sum-" + model.id.substringAfter('/')
            val c = character(id, model)
            seed(c, System.currentTimeMillis() - 600_000, *(0 until 2 + ContextAssembler.COMPACTION_BATCH + 4).map { i -> (if (i % 2 == 0) "user" else "assistant") to "рядок $i" }.toTypedArray())
            val compaction = ChatSettings(strategy = ContextStrategy.SUMMARY_PLUS_RECENT, limit = 2)
            turn(c, model, "Як ти?", compaction)
            assertTrue("${model.id}: the summary was asked for", bodies.any { isSummary(it) && JSONObject(it).optString("model") == model.id })
            val stored = runBlocking { prefs.values.first()["summaryState.${c.id}"] }.orEmpty()
            assertFalse("${model.id}: stored as the summary: $stored", stored.contains("can't help"))
            val next = turn(c, model, "А зараз?", compaction).toString()
            assertFalse("${model.id}: sent as the conversation", next.contains("can't help with summarizing"))
        }
    }

    private companion object {
        const val CHARACTER2 = "Character 2 — дівчина Олега, живе з ним. Жива, весела, відверта."
    }
}
