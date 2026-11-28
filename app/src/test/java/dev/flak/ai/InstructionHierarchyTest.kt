package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The instruction hierarchy of a character request (docs/CHARACTER_ENGINE.md § 4.6): what the user saved leads every request,
 * travels whole however tight the context and whatever the model, and everything FlaK derived from the conversation is said
 * as a reading below it, never as an instruction above it.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class InstructionHierarchyTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var resolver: ConversationResolver

    @Before fun setUp() { hilt.inject(); TestServer.reset() }

    private fun conversation(): Conversation = runBlocking {
        characters.save(Character(id = "h", name = "Character 1", memoryMode = "OFF",
            instructions = "INSTR_MARKER Відповідай коротко, одним-двома реченнями. Ти ніколи не говориш про погоду.",
            canon = "CANON_MARKER Character 1 живе у Львові.",
            profile = JSONObject().put("identity", "PROFILE_MARKER Character 1, 23 роки").put("communicationStyle", "STYLE_MARKER коротко, з емодзі").toString()))
        characters.save(CharacterState(characterId = "h", state = JSONObject().put("mood", "playful").put("focus", "FOCUS_MARKER сцена на кухні")
            .put("focusChat", "elsewhere").toString()))
        val c = Conversation.character(characters.character("h")!!).also { dao.save(it) }
        // A long conversation: the tail travels, the rest is compressed into the summary.
        repeat(60) { i ->
            dao.save(Message(conversationId = c.id, role = "user", text = "Повідомлення $i: " + "довгий текст розмови ".repeat(30), created = 1_000L + i * 2))
            dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", text = "Відповідь $i " + "слова ".repeat(30), created = 1_001L + i * 2))
        }
        dao.save(Message(conversationId = c.id, role = "user", text = "Яка там погода?", created = 5_000))
        c
    }

    private fun assemble(c: Conversation, model: String, window: Int) = runBlocking {
        assembler.assemble(resolver.resolve(c.id), ContextAssembler.Options(model = model, modelContext = window, reserveOutput = 512,
            summary = "SUMMARY_MARKER " + "раніше вони говорили про роботу і плани. ".repeat(60), summaryThroughMessageId = ""))
    }

    @Test fun theSavedCharacterLeadsEveryRequestWholeUnderCompressionAndAcrossModels() {
        val c = conversation()
        val tight = assemble(c, "small-model", 3_000)
        val wide = assemble(c, "large-model", 200_000)
        for ((name, request) in listOf("tight" to tight, "wide" to wide)) {
            listOf("INSTR_MARKER", "Ти ніколи не говориш про погоду", "CANON_MARKER", "PROFILE_MARKER").forEach {
                assertTrue("$name: the user's own text travels whole: $it", request.system.contains(it))
            }
            assertTrue("$name: the saved instructions come first", request.system.indexOf("INSTR_MARKER") < request.system.indexOf("CANON_MARKER"))
        }
        assertEquals("another model gets the same character", tight.system.substringBefore("SUMMARY_MARKER").let { it.contains("INSTR_MARKER") },
            wide.system.substringBefore("SUMMARY_MARKER").contains("INSTR_MARKER"))
        // Compression takes FlaK's derived parts first, never the user's: the wide request carries more of the conversation.
        assertTrue(tight.report.approxTokens < wide.report.approxTokens)
    }

    @Test fun whatFlakDerivedIsAReadingBelowTheUsersWordsNeverAnInstruction() {
        val c = conversation()
        val request = assemble(c, "m", 200_000)
        val everything = request.system + "\n" + request.turns.joinToString("\n") { it.text }
        val state = everything.substringAfter("Earlier inferred character state", "")
        assertTrue("the state says what it is", state.isNotBlank())
        assertTrue("and what outranks it", everything.contains("Saved character instructions come first; newer turns update it."))
        // CHR-21: the other's words never outrank how she feels; what they establish (where she is, what happened) does update it.
        assertFalse("the user's turns never outrank her feelings", everything.contains("newer user turns take precedence") || everything.contains("newer user turns come first"))
        assertTrue("her own saved style is said as hers", everything.contains("(their saved communication style): STYLE_MARKER"))
        assertFalse("FlaK never tells her to keep or defend a reading", Regex("(?i)still current|must keep|defend").containsMatchIn(state))
        // The latest user words close the request: nothing FlaK adds comes after them.
        assertTrue(request.turns.last().text.contains("Яка там погода?"))
    }

    /**
     * CHR-09. The character is told who wrote which line, in the fixed part of every request: the same words in a tight and a
     * wide context, on any model, with the summary that calls the person it talks with «the user».
     */
    @Test fun theCharacterKnowsWhoWroteEachLineInEveryRequest() {
        val c = conversation()
        val roles = dev.flak.ai.domain.visual.Speakers.forCharacter()
        val tight = assemble(c, "small-model", 3_000)
        val wide = assemble(c, "large-model", 200_000)
        for (request in listOf(tight, wide)) {
            assertTrue(request.system.contains(roles))
            assertTrue("it comes with the character, before the summary", request.system.indexOf(roles) < request.system.indexOf("SUMMARY_MARKER").let { if (it < 0) Int.MAX_VALUE else it })
        }
    }
}
