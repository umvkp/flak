package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.*
import dev.flak.ai.data.*
import dev.flak.ai.domain.WebAccess
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The character is the same whatever model answers: switching the LLM (any provider, any size of
 * context window) gives the same identity, instructions, profile, state, relationship and memory,
 * and FlaK adds no behaviour rule, moral note or assistant style of its own for any model.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterModelIndependenceTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var assembler: ContextAssembler

    @Test fun switchingTheModelKeepsTheWholeCharacterAndAddsNoRulesOfFlaK() = runBlocking {
        hilt.inject()
        Fixtures.seedProvider(dao, prefs)
        val ch = Character(id = "character2", name = "Character 2", instructions = "Ти Character 2, 24 роки, грайлива, ніжна, з гумором. Ти моя дівчина.",
            profile = JSONObject().put("personality", "playful, tender").put("relationshipLabel", "girlfriend").toString(),
            assistantMode = true, webSearch = true, memoryMode = "AUTOMATIC")
        characters.save(ch)
        characters.save(CharacterState(ch.id, state = """{"mood":"cheerful"}""", relationship = """{"label":"girlfriend","closeness":0.9,"trust":0.8,"tension":0.0,"familiarity":0.9}"""))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, content = "Користувач любить міцну каву", type = "PREFERENCE"))
        val c = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Я люблю міцну каву, кохана. Як твій день?"))
        fun system(model: String, window: Int) = runBlocking {
            assembler.assemble(ConversationScope.CharacterChat(c, ch, characters.state(ch.id), null),
                ContextAssembler.Options(web = WebAccess.LOCAL_TOOL, toolsAvailable = true, model = model, modelContext = window, now = 1_790_000_000_000)).system
        }
        val prompts = listOf("fireworks/ember-1" to 32_000, "anthropic/claude-opus-5.5" to 200_000, "google/gemini-3-pro" to 1_000_000, "deepseek/deepseek-v4" to 64_000)
            .map { (m, w) -> m to system(m, w) }
        prompts.drop(1).forEach { (m, s) -> assertEquals("the character under $m", prompts.first().second, s) }
        val s = prompts.first().second
        listOf("Ти Character 2, 24 роки", "Personality: playful, tender", "relationship: girlfriend", "міцну каву").forEach { assertTrue(it, s.contains(it)) }
        // No assistant persona, moral note or content rule of FlaK's own.
        listOf("helpful assistant", "as an AI", "you are an AI", "language model", "content policy", "appropriate", "respectful",
            "boundaries", "safe for work", "I'm here to help", "Як ШІ", "мораль").forEach { assertFalse("FlaK adds «$it»", s.contains(it, ignoreCase = true)) }
    }
}
