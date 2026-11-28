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
    @Inject lateinit var prefs: Preferences

    @Before fun setUp() = hilt.inject()

    private fun seed(conversationId: String, n: Int, startAt: Long = 1_000) {
        repeat(n) { i ->
            val role = if ((n - 1 - i) % 2 == 0) "user" else "assistant"
            runBlocking { dao.save(Message(conversationId = conversationId, role = role, text = "TURN_${i.toString().padStart(4, '0')}", status = "Completed", created = startAt + i)) }
        }
    }

    // Character identity is present without a second built-in personality overlay.
    @Test
    fun theIdentityAndCapabilityGroundingInvariantsAreAlwaysPresent() = runBlocking {
        val c = Character(id = "grounded", name = "Юна")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт"))
        val system = assembler.assemble(conv.id, ContextAssembler.Options(model = "test")).system
        assertTrue(system.contains("You are Юна"))
        assertFalse(system.contains("You are not a separate AI assistant that happens to be playing"))
        listOf("as a language model", "as an AI", "I am an AI").forEach { assertFalse("must never be told to say this itself", system.contains(it, ignoreCase = true)) }
    }

    /** The app's language selection is passed through without imposing a character voice. */
    @Test
    fun theLanguageAnchoringInvariantIsAlwaysPresent() = runBlocking {
        val c = Character(id = "lang", name = "Character 12")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт"))
        val system = assembler.assemble(conv.id, ContextAssembler.Options(model = "test")).system
        assertTrue("system language participates in the assembled prompt", system.contains("Default response language"))
        assertFalse("generic style must not override saved instructions", system.contains("Keep your own casual voice, jokes, irony and short fragments"))
        assertFalse("the malformed example must never become an example to imitate", system.contains("ти там кавою замість їжі живий"))
        // Root cause of the forward reference: the anchor says "configured response language" but the
        // name used to appear only in the very last section. It must now be named right after the
        // identity block, before canon/profile/memories, and the name must be concrete.
        val language = system.indexOf("## Default response language")
        assertTrue("the language section is named", language > 0)
        assertTrue("the language section names the dialogue's language", system.contains("Reply in the language of the user's latest message (Ukrainian)"))
        val canon = system.indexOf("## Character profile").takeIf { it >= 0 } ?: system.length
        assertTrue("language follows the identity block, not the memories/summary tail", language < canon)
    }

    @Test
    fun characterSystemInstructionsPrecedeUnmodifiedUnicodeUserTurn() = runBlocking {
        val c = Character(id = "character2-language", name = "Character 2", description = "Розмовляє живо, з іронією.")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        val userText = "Ти що, знову на самій каві?"
        dao.save(Message(conversationId = conv.id, role = "user", text = userText))
        val turns = assembler.assemble(conv.id, ContextAssembler.Options(model = "test")).turns
        assertEquals("system", turns.first().role)
        assertTrue(turns.first().text.contains("You are Character 2"))
        assertTrue(turns.first().text.contains("Розмовляє живо, з іронією."))
        assertEquals("user", turns.last().role)
        assertEquals(userText, turns.last().text)
    }

    @Test fun savedCharacterLanguageRuleHasPriorityOverAppDefault() = runBlocking {
        val c = Character(id = "custom-language", name = "Mira", instructions = "Always respond in Polish.")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "Hello"))
        val system = assembler.assemble(conv.id, ContextAssembler.Options(model = "test")).system
        assertTrue(system.contains("Always respond in Polish."))
        assertTrue(system.contains("A language the character's saved instructions set, or one the user asks for, comes first."))
    }

    /** Intensity belongs to the saved character definition and current conversation. */
    @Test
    fun theIntensityGroundingInvariantIsAlwaysPresent() = runBlocking {
        val c = Character(id = "intensity", name = "Character 12")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт"))
        val system = assembler.assemble(conv.id, ContextAssembler.Options(model = "test")).system
        assertFalse("generic intensity rule must not override saved instructions", system.contains("follows from what this message and the current scene actually say"))
    }

    // B, C, item 7: a developed relationship and standing positions must survive real compression.
    @Test
    fun aDevelopedRelationshipSurvivesEvenUnderTightTokenCompression() = runBlocking {
        val c = Character(id = "close", name = "Character 1")
        characters.save(c)
        val relationship = Relationship(label = "girlfriend", familiarity = 0.95, trust = 0.9, tension = 0.05, closeness = 0.95)
        val snapshot = StateSnapshot(mood = "affectionate", stances = listOf(Stance(StanceKind.INTENTION, "spending the evening together", "wants to keep talking tonight")))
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
        val snapshot = StateSnapshot(mood = "tender", stances = listOf(Stance(StanceKind.PREFERENCE, "evenings", "loves their evenings together"),
            Stance(StanceKind.DESIRE, "being close tonight", "wants to be close tonight")))
        characters.save(CharacterState(characterId = "romance", state = snapshot.toJson().toString(), relationship = relationship.toJson().toString(), lastInteractionAt = System.currentTimeMillis()))
        val conv = Conversation.character(c)
        dao.save(conv)
        dao.save(Message(conversationId = conv.id, role = "user", text = "до речі, яка сьогодні погода?"))
        val system = assembler.assemble(conv.id, ContextAssembler.Options(model = "test")).system
        assertTrue("an established intimate relationship must not be silently reset by a small-talk turn", system.contains("closeness: very high"))
        assertTrue("a lasting position carries forward unless the conversation itself changes it", system.contains("loves their evenings together"))
        assertTrue("the inferred mood carries forward", system.contains("mood: tender"))
        // A wish is a reaction of its moment: the history shows it while it matters; it is not a standing order (2026-10-11).
        assertFalse(system.contains("wants to be close tonight"))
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
        val a = Character(id = "iso-a", name = "Character 10")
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

    /** Tool rules travel only with the tools they are about: without them they described an app and a user (Character 1, 2026-10-11). */
    @Test
    fun toolRulesTravelOnlyWithTheirTools() = runBlocking {
        val c = Character(id = "plain", name = "Character 1", instructions = "ти Character 1")
        characters.save(c)
        val conv = Conversation.character(c).also { dao.save(it) }
        dao.save(Message(conversationId = conv.id, role = "user", text = "Оближи мої губи"))
        val bare = assembler.assemble(conv.id, ContextAssembler.Options(model = "test", photoAvailable = false, videoAvailable = false, toolsAvailable = false)).system
        assertFalse(bare.contains("A photo only ever reaches the user"))
        assertFalse(bare.contains("Never narrate your own reasoning"))
        assertTrue(bare.contains("Right now you cannot send photos or videos."))
        val withPhoto = assembler.assemble(conv.id, ContextAssembler.Options(model = "test", photoAvailable = true, toolsAvailable = false)).system
        assertTrue(withPhoto.contains("A photo only ever reaches the user"))
        assertTrue(withPhoto.contains("Never narrate your own reasoning"))
    }

    /**
     * PRO-01 (the user, 2026-10-22: «коли кажу персонажу що вона має таку можливість вона каже що не має»). Pixel 10, 7.0.11, 17:01,
     * Character 1: «Ти можеш кожну годину мені сама писати» → «не вмію я перша написати… кнопки нема», though proactive messages were on
     * for her. Writing first is a fact about her own chats, as the media line is: told where a look can write, never in a temporary
     * chat, and never when she is not chosen.
     */
    @Test
    fun aCharacterWhoMayWriteFirstIsToldSoWhereALookCanWrite() = runBlocking {
        val c = Character(id = "first", name = "Character 1")
        characters.save(c)
        val conv = Conversation.character(c).also { dao.save(it) }
        dao.save(Message(conversationId = conv.id, role = "user", text = "Ти можеш кожну годину мені сама писати"))
        val temp = Conversation.character(c).copy(incognito = true).also { dao.save(it) }
        dao.save(Message(conversationId = temp.id, role = "user", text = "Ти можеш писати першою?"))
        fun system(id: String) = runBlocking { assembler.assemble(id, ContextAssembler.Options(model = "test", photoAvailable = false, videoAvailable = false, toolsAvailable = false)).system }
        try {
            assertFalse("not turned on: nothing said", system(conv.id).contains("write to the user first"))
            dev.flak.ai.domain.proactive.ProactiveSettings.setCharacters(prefs, setOf(c.id))
            dev.flak.ai.domain.proactive.ProactiveSettings.setEnabled(prefs, true)
            val on = system(conv.id)
            assertTrue(on, on.contains("You can also write to the user first"))
            assertTrue("a fact, not a rule of how often: $on", on.contains("you decide whether to"))
            assertFalse("no app wording in front of the character", dev.flak.ai.domain.context.WRITES_FIRST_LINE.contains("FlaK"))
            assertFalse("a temporary chat is never written to first", system(temp.id).contains("write to the user first"))
            dev.flak.ai.domain.proactive.ProactiveSettings.setCharacters(prefs, setOf("someone-else"))
            assertFalse("only the characters chosen", system(conv.id).contains("write to the user first"))
        } finally {
            prefs.removeWithPrefix("exp.proactive")
        }
    }

    /**
     * P1-2: when the chat has a working image or video model, the system prompt tells the model
     * the truth about its own media capability. Without it, the model fills the gap with a made-up
     * "I have no camera" answer when the user asks a general question (Pixel 10, 2026-10-12: Character 2,
     * MiniMax M3 — "Ти маєш доступ до камери" → "в мене нема доступу до камери"). The negative
     * line ("Right now you cannot send photos…") stays only when the chat actually cannot send
     * media; the positive line is the new default when it can.
     */
    @Test
    fun mediaCapabilityLineTellsTheTruthWhenTheChatHasAWorkingImageOrVideoModel() = runBlocking {
        val c = Character(id = "cam", name = "Character 2")
        characters.save(c)
        val conv = Conversation.character(c).also { dao.save(it) }
        dao.save(Message(conversationId = conv.id, role = "user", text = "Ти маєш доступ до камери?"))
        val both = assembler.assemble(conv.id, ContextAssembler.Options(model = "test", photoAvailable = true, videoAvailable = true, toolsAvailable = false)).system
        assertTrue("positive line present when both are available", both.contains("You can send photos and videos in this chat"))
        assertTrue("truth about chat infrastructure, not a behavior rule", both.contains("they reach the user only as their own messages, never through your words") && !both.contains("set by FlaK") && !both.contains("device-side"))
        assertFalse("the negative line must not also appear", both.contains("Right now you cannot send photos or videos"))
        val photoOnly = assembler.assemble(conv.id, ContextAssembler.Options(model = "test", photoAvailable = true, videoAvailable = false, toolsAvailable = false)).system
        assertTrue(photoOnly.contains("You can send photos in this chat") && photoOnly.contains("Right now you cannot send videos."))
        assertFalse(photoOnly.contains("photos and videos"))
        val videoOnly = assembler.assemble(conv.id, ContextAssembler.Options(model = "test", photoAvailable = false, videoAvailable = true, toolsAvailable = false)).system
        assertTrue(videoOnly.contains("You can send videos in this chat") && videoOnly.contains("Right now you cannot send photos."))
        assertFalse(videoOnly.contains("send photos and"))
    }

    /**
     * IMG-54 (the user, 2026-10-20: «"Хочеш, покажу, як я лежу? 😏" подібне потрібно зробити коли певний рівень довіри виростає»):
     * she is told she may offer a photo of herself only once the relationship has grown — closeness and trust past a new one's,
     * no quarrel going on — and only in a chat that can make photos.
     */
    @Test
    fun sheMayOfferAPhotoOnlyOnceTheyHaveGrownClose() = runBlocking {
        val c = Character(id = "offers-close", name = "Character 1")
        characters.save(c)
        val conv = Conversation.character(c).also { dao.save(it) }
        dao.save(Message(conversationId = conv.id, role = "user", text = "Що робиш?"))
        suspend fun system(photo: Boolean = true) = assembler.assemble(conv.id, ContextAssembler.Options(model = "test", photoAvailable = photo, toolsAvailable = false)).system
        val offer = dev.flak.ai.domain.character.PhotoOffers.LINE
        assertFalse("a new relationship: nothing about offers", system().contains(offer))
        fun state(tension: Double) = CharacterState(characterId = c.id, lastInteractionAt = System.currentTimeMillis(),
            relationship = Relationship(label = "spouse", trust = 0.5, tension = tension, closeness = 0.65).toJson().toString())
        characters.save(state(tension = 0.05))
        assertTrue("Character 1's relationship of 2026-10-20", system().contains(offer))
        assertFalse("no photo model, no offer", system(photo = false).contains(offer))
        characters.save(state(tension = 0.7))
        assertFalse("not in the middle of a quarrel", system().contains(offer))
        // A couple the user named is close by its label, also right after a reset (Character 1, 2026-10-25: 0.25 / 0.4).
        fun reset(tension: Double) = CharacterState(characterId = c.id, lastInteractionAt = System.currentTimeMillis(),
            relationship = Relationship(label = "beloved", trust = 0.4, tension = tension, closeness = 0.25).toJson().toString())
        characters.save(reset(tension = 0.1))
        assertTrue("«beloved» after a reset", system().contains(offer))
        characters.save(reset(tension = 0.7))
        assertFalse("«beloved» in a quarrel", system().contains(offer))
    }

    /** P1-2 negative path: with no image or video model, only the negative line is present. */
    @Test
    fun mediaCapabilityNegativeLineStillHoldsWhenNoImageOrVideoModel() = runBlocking {
        val c = Character(id = "nocam", name = "Mira")
        characters.save(c)
        val conv = Conversation.character(c).also { dao.save(it) }
        dao.save(Message(conversationId = conv.id, role = "user", text = "привіт"))
        val none = assembler.assemble(conv.id, ContextAssembler.Options(model = "test", photoAvailable = false, videoAvailable = false, toolsAvailable = false)).system
        assertTrue(none.contains("Right now you cannot send photos or videos."))
        assertFalse("the positive line is for when the chat CAN send media", none.contains("You can send"))
    }
}
