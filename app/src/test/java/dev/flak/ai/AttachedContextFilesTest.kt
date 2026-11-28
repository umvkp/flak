package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.agent.AgentReferenceStore
import dev.flak.ai.domain.character.CharacterReferenceStore
import dev.flak.ai.domain.ContextStrategy
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.testing.FakeCredentials
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * dev.14 feature: several attached context files per Character/Agent (core instructions,
 * biography/canon, memory, domain knowledge…), each independently enabled/disabled, structured by
 * role (Instructions / Canon-memory / Knowledge-reference) with the right priority under the token
 * budget — additive on top of the existing single Custom Instructions field, canonical identity and
 * memory/state, reusing the existing document-import parser stack (no parallel one).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AttachedContextFilesTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var characterReferences: CharacterReferenceStore
    @Inject lateinit var agentReferences: AgentReferenceStore
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var resolver: ConversationResolver

    @Before fun setUp() = hilt.inject()

    private fun options(tiny: Boolean = false) =
        if (tiny) ContextAssembler.Options(strategy = ContextStrategy.TOKEN_WINDOW, modelContext = 40, limit = 40, reserveOutput = 0)
        else ContextAssembler.Options(model = "test")

    // ---- Character ----

    @Test
    fun aDisabledCharacterReferenceFileIsNeverSentEvenThoughItWasAlwaysStoredThatWay() = runBlocking {
        val c = Character(id = "character2", name = "Character 2")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт", status = "Completed"))
        val ref = characterReferences.add("character2", "secret.txt", "TOP SECRET BACKSTORY".toByteArray(), "text/plain")
        characterReferences.update(ref.copy(enabled = false))
        val assembled = assembler.assemble(conv.id, options())
        assertFalse("a disabled reference file must not reach the model", assembled.system.contains("TOP SECRET BACKSTORY"))
    }

    @Test
    fun anEnabledCharacterReferenceFileReachesTheModel() = runBlocking {
        val c = Character(id = "character22", name = "Character 2")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт", status = "Completed"))
        characterReferences.add("character22", "bio.txt", "Born in Odesa in 1995.".toByteArray(), "text/plain")
        val assembled = assembler.assemble(conv.id, options())
        assertTrue(assembled.system.contains("Born in Odesa in 1995."))
    }

    /**
     * Structured roles (Instructions / Canon-memory / Knowledge-reference) each get their own
     * priority: under a token budget too tight for everything, a Knowledge-reference file is dropped
     * first while an Instructions-role file (as load-bearing as the character's own instructions)
     * still reaches the model in full.
     */
    @Test
    fun instructionsRoleFileSurvivesATightBudgetThatDropsAKnowledgeReferenceFile() = runBlocking {
        val c = Character(id = "priority", name = "Пріо")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт", status = "Completed"))
        val instructionsFile = characterReferences.add("priority", "core.txt", ("MUST-KEEP-INSTRUCTIONS " + "x".repeat(200)).toByteArray(), "text/plain")
        characterReferences.update(instructionsFile.copy(docRole = ContextFileRole.INSTRUCTIONS.name))
        // The marker sits at the END of a large filler block: a priority<=2 part that does not fully
        // fit is truncated from a prefix (see TokenBudget.fit), so only a tail marker proves the cut.
        val knowledgeFile = characterReferences.add("priority", "trivia.txt", ("y".repeat(20_000) + " DROPPABLE-KNOWLEDGE-TAIL").toByteArray(), "text/plain")
        characterReferences.update(knowledgeFile.copy(docRole = ContextFileRole.KNOWLEDGE_REFERENCE.name))
        val assembled = assembler.assemble(conv.id, options(tiny = true))
        assertTrue("required Instructions-role file content must survive a tight budget", assembled.system.contains("MUST-KEEP-INSTRUCTIONS"))
        assertFalse("droppable Knowledge-reference file must be truncated away before its tail under a tight budget", assembled.system.contains("DROPPABLE-KNOWLEDGE-TAIL"))
    }

    // Regressions this feature must not break: existing custom instructions / canon / memory keep working.
    @Test
    fun attachedFilesAreAdditiveCustomInstructionsAndCanonStillWork() = runBlocking {
        val c = Character(id = "regress", name = "Riley", canon = "Grew up in Odesa.", instructions = "Speaks warmly.")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "hi", status = "Completed"))
        characterReferences.add("regress", "know.txt", "Extra background fact.".toByteArray(), "text/plain")
        val assembled = assembler.assemble(conv.id, options())
        assertTrue(assembled.system.contains("Odesa"))
        assertTrue(assembled.system.contains("warmly"))
        assertTrue(assembled.system.contains("Extra background fact."))
    }

    // ---- Agent ----

    @Test
    fun anAgentsAttachedContextFileReachesItsOwnChatTheSameControlledWay() = runBlocking {
        val agent = Agent(id = "mark", name = "Марк AI", instruction = "You are Mark.")
        dao.save(agent)
        val conv = Conversation.agent(agent)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт", status = "Completed"))
        agentReferences.add("mark", "canon.txt", "Mark's canonical backstory fact.".toByteArray(), "text/plain", docRole = ContextFileRole.MEMORY_CANON.name)
        val assembled = assembler.assemble(conv.id, options())
        assertTrue(assembled.system.contains("Mark's canonical backstory fact."))
    }

    @Test
    fun aDisabledAgentReferenceFileIsNeverSent() = runBlocking {
        val agent = Agent(id = "mark2", name = "Марк AI", instruction = "You are Mark.")
        dao.save(agent)
        val conv = Conversation.agent(agent)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт", status = "Completed"))
        val ref = agentReferences.add("mark2", "off.txt", "SHOULD NEVER APPEAR".toByteArray(), "text/plain")
        agentReferences.update(ref.copy(enabled = false))
        val assembled = assembler.assemble(conv.id, options())
        assertFalse(assembled.system.contains("SHOULD NEVER APPEAR"))
    }

    @Test
    fun agentInstructionsRoleFileSurvivesATightBudgetThatDropsAKnowledgeReferenceFile() = runBlocking {
        val agent = Agent(id = "mark3", name = "Марк AI", instruction = "You are Mark.")
        dao.save(agent)
        val conv = Conversation.agent(agent)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт", status = "Completed"))
        agentReferences.add("mark3", "core.txt", ("MUST-KEEP-AGENT-INSTRUCTIONS " + "x".repeat(200)).toByteArray(), "text/plain", docRole = ContextFileRole.INSTRUCTIONS.name)
        agentReferences.add("mark3", "trivia.txt", ("y".repeat(20_000) + " DROPPABLE-AGENT-KNOWLEDGE-TAIL").toByteArray(), "text/plain", docRole = ContextFileRole.KNOWLEDGE_REFERENCE.name)
        val assembled = assembler.assemble(conv.id, options(tiny = true))
        assertTrue(assembled.system.contains("MUST-KEEP-AGENT-INSTRUCTIONS"))
        assertFalse(assembled.system.contains("DROPPABLE-AGENT-KNOWLEDGE-TAIL"))
    }
}
