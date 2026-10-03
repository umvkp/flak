package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ContextStrategy
import dev.flak.ai.domain.character.Relationship
import dev.flak.ai.domain.character.Stance
import dev.flak.ai.domain.character.StanceKind
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.context.ContextAssembler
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
 * FlaK — CHARACTER IMMERSION / HUMAN-LIKE CONTINUITY. In Character mode the user must interact with
 * THE CHARACTER, never a second, visible AI-assistant personality underneath it. Most of the
 * continuity/autonomy plumbing already existed and is pinned by [CharacterContinuityTest]
 * (established positions reach the next turn, no rule forces agreement or resistance, boundaries
 * are not downgraded). The two gaps this covers:
 *
 * 1. Nothing told the model, independent of any tool being offered, that it is never a visible AI
 *    assistant playing a role, and that FlaK's own interface — not the character's narration — is
 *    what shows real technical limits. Both are now durable lines in CHARACTER_INSTRUCTIONS.
 * 2. CHARACTER_STATE (mood, relationship, standing positions) was a droppable, non-required
 *    context part (priority 2) — under real token pressure on a long chat, a developed relationship
 *    could be compressed away entirely, collapsing the character back to a blank persona. It is now
 *    `required`, the same guarantee canon and profile already had.
 *
 * H/I (a real image event reaches later context; a failed/cancelled one never reads as a sent
 * photo) are covered by [PhotoClaimContextTest] and are not duplicated here.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterImmersionContextTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var assembler: ContextAssembler

    @Before fun setUp() = hilt.inject()

    private fun seed(conversationId: String, n: Int, startAt: Long = 1_000) {
        repeat(n) { i ->
            val role = if ((n - 1 - i) % 2 == 0) "user" else "assistant"
            runBlocking { dao.save(Message(conversationId = conversationId, role = role, text = "TURN_${i.toString().padStart(4, '0')}", status = "Completed", created = startAt + i)) }
        }
    }

    // A, D, G: identity survives, no assistant leak is invited, and platform limits are FlaK's own to show.
    @Test
    fun theIdentityAndCapabilityGroundingInvariantsAreAlwaysPresent() = runBlocking {
        val c = Character(id = "grounded", name = "Юна")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт"))
        val system = assembler.assemble(conv.id, ContextAssembler.Options(model = "test")).system
        assertTrue("the character must never read as a separate visible AI assistant", system.contains("You are not a separate AI assistant that happens to be playing Юна"))
        assertTrue("technical limits are FlaK's own to show, never the character's to invent", system.contains("Actual application limits, errors, or features that are unavailable right now are shown by FlaK itself"))
        listOf("as a language model", "as an AI", "I am an AI").forEach { assertFalse("must never be told to say this itself", system.contains(it, ignoreCase = true)) }
    }

    /**
     * dev.20 DEVICE FAIL (section 21): replies mixed Ukrainian and Russian mid-sentence during an
     * intense/emotional moment. Root cause: nothing ever told the model which language the
     * conversation is actually in, so nothing anchored it against drifting toward whichever language
     * that kind of scene is more strongly represented in during training. Fixed with a standing
     * instruction, not a post-generation language filter.
     */
    @Test
    fun theLanguageAnchoringInvariantIsAlwaysPresent() = runBlocking {
        val c = Character(id = "lang", name = "Оля")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт"))
        val system = assembler.assemble(conv.id, ContextAssembler.Options(model = "test")).system
        assertTrue("the model must use the configured response language", system.contains("Follow the configured response language"))
        assertTrue("must explicitly hold even during an intense/emotional moment", system.contains("even in an intense, emotional, or romantic moment"))
        assertTrue("system language participates in the assembled prompt", system.contains("Default response language"))
        assertTrue("Ukrainian must be idiomatic without making the character formal", system.contains("phrase each line as a native speaker naturally would"))
        assertTrue("casual YULIA-style phrasing remains allowed", system.contains("Keep your own casual voice, jokes, irony and short fragments"))
        assertFalse("the malformed example must never become an example to imitate", system.contains("ти там кавою замість їжі живий"))
        // Root cause of the forward reference: the anchor says "configured response language" but the
        // name used to appear only in the very last section. It must now be named right after the
        // identity block, before canon/profile/memories, and the name must be concrete.
        val language = system.indexOf("## Default response language")
        assertTrue("the language section is named", language > 0)
        assertTrue("the language section names the resolved language", system.contains("The configured response language is "))
        val canon = system.indexOf("## Character profile").takeIf { it >= 0 } ?: system.length
        assertTrue("language follows the identity block, not the memories/summary tail", language < canon)
    }

    @Test
    fun characterSystemInstructionsPrecedeUnmodifiedUnicodeUserTurn() = runBlocking {
        val c = Character(id = "yulia-language", name = "Юлія", description = "Розмовляє живо, з іронією.")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        val userText = "Ти що, знову на самій каві?"
        dao.save(Message(conversationId = conv.id, role = "user", text = userText))
        val turns = assembler.assemble(conv.id, ContextAssembler.Options(model = "test")).turns
        assertEquals("system", turns.first().role)
        assertTrue(turns.first().text.contains("You are Юлія"))
        assertTrue(turns.first().text.contains("Розмовляє живо, з іронією."))
        assertEquals("user", turns.last().role)
        assertEquals(userText, turns.last().text)
    }

    /**
     * dev.20 DEVICE FAIL (sections 19-20): a plain, low-key message ("Юльчик.") produced a
     * malformed, over-amplified romantic reply. Root cause: nothing bounded reply intensity to what
     * the current message/scene actually support, so the model could default to an earlier
     * exchange's peak intensity instead of reacting to what just happened.
     */
    @Test
    fun theIntensityGroundingInvariantIsAlwaysPresent() = runBlocking {
        val c = Character(id = "intensity", name = "Оля")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт"))
        val system = assembler.assemble(conv.id, ContextAssembler.Options(model = "test")).system
        assertTrue("reply intensity must be grounded in the current message/scene, not a past peak", system.contains("follows from what this message and the current scene actually say"))
    }

    // B, C, item 7: a developed relationship and standing positions must survive real compression.
    @Test
    fun aDevelopedRelationshipSurvivesEvenUnderTightTokenCompression() = runBlocking {
        val c = Character(id = "close", name = "Аня")
        characters.save(c)
        val relationship = Relationship(label = "girlfriend", familiarity = 0.95, trust = 0.9, tension = 0.05, closeness = 0.95)
        val snapshot = StateSnapshot(mood = "affectionate", stances = listOf(Stance(StanceKind.DESIRE, "spending the evening together", "wants to keep talking tonight")))
        characters.save(CharacterState(characterId = "close", state = snapshot.toJson().toString(), relationship = relationship.toJson().toString(), lastInteractionAt = System.currentTimeMillis()))
        val conv = Conversation.character(c)
        dao.save(conv)
        seed(conv.id, 200) // a long, otherwise-crowding history

        // A budget tight enough that TokenBudget.fit must drop non-required parts to fit.
        val assembled = assembler.assemble(conv.id, ContextAssembler.Options(strategy = ContextStrategy.TOKEN_WINDOW, modelContext = 900, limit = 900, reserveOutput = 0, model = "test"))
        assertTrue("closeness must survive compression, not be dropped with the other droppable parts", assembled.system.contains("closeness: very high"))
        assertTrue("the relationship label must survive compression", assembled.system.contains("relationship: girlfriend"))
        assertTrue("a standing position must survive compression", assembled.system.contains("wants to keep talking tonight"))
    }

    // F: an intimate/romantic relationship state is not auto-reset by an unrelated later turn.
    @Test
    fun anIntimateRelationshipIsNotResetByAnUnrelatedFollowUpTurn() = runBlocking {
        val c = Character(id = "romance", name = "Ліза")
        characters.save(c)
        val relationship = Relationship(label = "partner", familiarity = 0.9, trust = 0.85, tension = 0.1, closeness = 0.9)
        val snapshot = StateSnapshot(mood = "tender", stances = listOf(Stance(StanceKind.DESIRE, "being close tonight", "wants to be close tonight")))
        characters.save(CharacterState(characterId = "romance", state = snapshot.toJson().toString(), relationship = relationship.toJson().toString(), lastInteractionAt = System.currentTimeMillis()))
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "до речі, яка сьогодні погода?"))
        val system = assembler.assemble(conv.id, ContextAssembler.Options(model = "test")).system
        assertTrue("an established intimate relationship must not be silently reset by a small-talk turn", system.contains("closeness: very high"))
        assertTrue("a wish the character expressed must carry forward unless the conversation itself changes it", system.contains("wants to be close tonight"))
        assertFalse("nothing in FlaK suppresses romantic continuity automatically", system.contains("cannot continue this", ignoreCase = true))
    }

    // J: state is DB-persisted per character, not tied to whichever model served the previous turn.
    @Test
    fun characterStateSurvivesAModelSwitchWithoutBecomingAFreshGenericAssistant() = runBlocking {
        val c = Character(id = "switcher", name = "Ноа")
        characters.save(c)
        characters.save(CharacterState(characterId = "switcher", state = StateSnapshot(mood = "curious").toJson().toString(), relationship = Relationship(label = "friend", closeness = 0.6).toJson().toString(), lastInteractionAt = System.currentTimeMillis()))
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт"))
        val onModelA = assembler.assemble(conv.id, ContextAssembler.Options(model = "provider-a/model-a")).system
        val onModelB = assembler.assemble(conv.id, ContextAssembler.Options(model = "provider-b/model-b")).system
        listOf(onModelA, onModelB).forEach { system ->
            assertTrue(system.contains("You are Ноа."))
            assertTrue(system.contains("mood: curious"))
            assertTrue(system.contains("relationship: friend"))
        }
    }

    // K: two characters' relationship/stance state never crosses over.
    @Test
    fun twoCharactersRelationshipAndStanceStateNeverCrossOver() = runBlocking {
        val a = Character(id = "iso-a", name = "Марта")
        val b = Character(id = "iso-b", name = "Дарʼя")
        characters.save(a)
        characters.save(b)
        characters.save(CharacterState(characterId = "iso-a", relationship = Relationship(label = "MARTA_ONLY_BOND", closeness = 0.9).toJson().toString(), state = StateSnapshot(stances = listOf(Stance(StanceKind.BOUNDARY, "MARTA_TOPIC", "MARTA_ONLY_POSITION"))).toJson().toString(), lastInteractionAt = System.currentTimeMillis()))
        characters.save(CharacterState(characterId = "iso-b", relationship = Relationship(label = "DARIA_ONLY_BOND", closeness = 0.2).toJson().toString(), state = StateSnapshot(stances = listOf(Stance(StanceKind.BOUNDARY, "DARIA_TOPIC", "DARIA_ONLY_POSITION"))).toJson().toString(), lastInteractionAt = System.currentTimeMillis()))
        val convA = Conversation.character(a).also { dao.save(it) }
        val convB = Conversation.character(b).also { dao.save(it) }
        dao.save(Message(conversationId = convA.id, role = "user", text = "hi"))
        dao.save(Message(conversationId = convB.id, role = "user", text = "hi"))

        val systemA = assembler.assemble(convA.id, ContextAssembler.Options(model = "test")).system
        val systemB = assembler.assemble(convB.id, ContextAssembler.Options(model = "test")).system
        assertTrue(systemA.contains("MARTA_ONLY_BOND") && systemA.contains("MARTA_ONLY_POSITION"))
        assertFalse(systemA.contains("DARIA_ONLY_BOND") || systemA.contains("DARIA_ONLY_POSITION"))
        assertTrue(systemB.contains("DARIA_ONLY_BOND") && systemB.contains("DARIA_ONLY_POSITION"))
        assertFalse(systemB.contains("MARTA_ONLY_BOND") || systemB.contains("MARTA_ONLY_POSITION"))
    }
}
