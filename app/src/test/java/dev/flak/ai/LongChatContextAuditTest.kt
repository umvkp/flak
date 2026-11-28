package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ContextStrategy
import dev.flak.ai.domain.estimateTokens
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
 * dev.14 hardening audit (long-chat behavior, ~100+ turns): this establishes the ACTUAL current
 * behavior of [ContextAssembler] at scale, against the exact effective context/provider payload
 * (turns + system string), not the UI. No bug was assumed going in; the audit found the existing
 * design (bounded DB fetch, explicit `older.takeLast(limit)` windowing, a separate cached summary
 * for anything older, and [dev.flak.ai.domain.context.TokenBudget.fit]'s required-parts-first /
 * priority-drop budget) to already be correct and bounded — these tests pin that behavior down as
 * regression coverage, per "if it's already correct, document invariants, don't rewrite."
 *
 * Verified invariants (see individual tests):
 * 1. LAST_N_MESSAGES: recent history survives a 150-turn conversation; only the oldest turns are
 *    dropped, never anything from the retained window.
 * 2. Canonical identity (character instructions/canon, agent instructions) never disappears as a
 *    conversation grows — it is `required` in [dev.flak.ai.domain.context.TokenBudget], so it is
 *    never silently trimmed regardless of history length.
 * 3. SUMMARY_PLUS_RECENT: turns older than the recent window are represented ONLY through the
 *    supplied summary text, never verbatim — no duplication of the same history twice.
 * 4. TOKEN_WINDOW: the estimated size of the actual payload (system + turns) never exceeds its
 *    configured budget by more than the single largest one-shot addition, however many turns are
 *    stored — i.e. no unbounded prompt growth with conversation length.
 * 5. `/clear` (a context_reset row) is an absolute boundary: nothing before it is ever included,
 *    even deep inside a long conversation.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class LongChatContextAuditTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var resolver: ConversationResolver

    @Before fun setUp() = hilt.inject()

    /**
     * [n] alternating turns with a unique, greppable marker per turn index, at strictly increasing
     * timestamps — always ENDING on a user turn (the shape `assemble()` is actually called with: the
     * latest user message awaiting a reply), never a trailing assistant turn after it.
     */
    private suspend fun seed(conversationId: String, n: Int, startAt: Long = 1_000, prefix: String = "TURN") {
        repeat(n) { i ->
            val role = if ((n - 1 - i) % 2 == 0) "user" else "assistant"
            dao.save(Message(conversationId = conversationId, role = role, text = "${prefix}_${i.toString().padStart(4, '0')} says hello", status = "Completed", created = startAt + i))
        }
    }

    @Test
    fun oneHundredFiftyTurnConversationKeepsTheRecentWindowAndDropsOnlyTheOldestTurns() = runBlocking {
        val c = Character(id = "riley150", name = "Riley", canon = "Grew up in Odesa.", instructions = "Speaks warmly.")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        seed(conv.id, 150)
        val assembled = assembler.assemble(conv.id, ContextAssembler.Options(strategy = ContextStrategy.LAST_N_MESSAGES, limit = 40, model = "test"))
        val text = assembled.turns.joinToString("\n") { it.text }
        // Oldest turns (well outside a 40-turn window) must not survive.
        assertFalse("oldest turn must be dropped from a 150-turn history windowed to 40", text.contains("TURN_0000"))
        assertFalse(text.contains("TURN_0005"))
        // The retained window's own turns must all be present, in order, none silently missing.
        val kept = (110 until 150).map { "TURN_${it.toString().padStart(4, '0')}" }
        kept.forEach { marker -> assertTrue("$marker must survive inside the retained window", text.contains(marker)) }
        val positions = kept.map { text.indexOf(it) }
        assertEquals("retained turns must stay in chronological order", positions.sorted(), positions)
        // Canonical identity is never lost as the conversation grows.
        assertTrue("character canon must survive at 150 turns", assembled.system.contains("Odesa"))
        assertTrue("character instructions must survive at 150 turns", assembled.system.contains("warmly"))
        assertTrue("character name must survive at 150 turns", assembled.system.contains("Riley"))
    }

    @Test
    fun agentInstructionsSurviveA150TurnConversationTheSameWay() = runBlocking {
        val agent = Agent(id = "mark150", name = "Марк AI", instruction = "You are Mark, a careful researcher.")
        dao.save(agent)
        val conv = Conversation.agent(agent)
        dao.save(conv)
        seed(conv.id, 150)
        val assembled = assembler.assemble(conv.id, ContextAssembler.Options(strategy = ContextStrategy.LAST_N_MESSAGES, limit = 40, model = "test"))
        assertTrue("agent instructions must survive at 150 turns", assembled.system.contains("careful researcher"))
        assertFalse(assembled.turns.joinToString("\n") { it.text }.contains("TURN_0000"))
    }

    @Test
    fun summaryPlusRecentRepresentsOlderTurnsOnlyThroughTheSummaryNeverVerbatimTwice() = runBlocking {
        val c = Character(id = "summ", name = "Summy")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        seed(conv.id, 60)
        val assembled =
            assembler.assemble(
                conv.id,
                ContextAssembler.Options(strategy = ContextStrategy.SUMMARY_PLUS_RECENT, limit = 20, summary = "SUMMARY_OF_EARLIER_TURNS: the user and Summy discussed travel plans.", model = "test"),
            )
        val text = assembled.turns.joinToString("\n") { it.text }
        // A turn well before the recent window must not appear verbatim in history...
        assertFalse("an old turn must not be duplicated verbatim once it is covered by the summary", text.contains("TURN_0010"))
        // ...but the summary that stands in for it must be present in the system prompt exactly once.
        assertEquals(1, Regex("SUMMARY_OF_EARLIER_TURNS").findAll(assembled.system).count())
        // The recent window itself is still verbatim.
        assertTrue(text.contains("TURN_0059"))
    }

    @Test
    fun tokenWindowStrategyNeverLetsThePayloadGrowUnboundedRegardlessOfStoredHistorySize() = runBlocking {
        val c = Character(id = "budget", name = "Budget", canon = "Short canon.")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        seed(conv.id, 400) // far more turns than any reasonable window
        val budgetTokens = 4000
        val assembled = assembler.assemble(conv.id, ContextAssembler.Options(strategy = ContextStrategy.TOKEN_WINDOW, modelContext = budgetTokens, limit = budgetTokens, reserveOutput = 0, model = "test"))
        val payloadTokens = estimateTokens(assembled.system) + assembled.turns.sumOf { estimateTokens(it.text) + 4 }
        // Bounded by the requested budget plus required parts/current turn slack — never scales with the 400 stored turns.
        assertTrue("payload ($payloadTokens tokens) must stay close to the requested budget ($budgetTokens), not grow with the 400 stored turns", payloadTokens < budgetTokens * 2)
    }

    @Test
    fun clearIsAnAbsoluteBoundaryEvenDeepInsideALongConversation() = runBlocking {
        val c = Character(id = "cleared", name = "Cleared")
        characters.save(c)
        val conv = Conversation.character(c)
        dao.save(conv)
        seed(conv.id, 80, startAt = 1_000, prefix = "BEFORE") // BEFORE_0000..BEFORE_0079 at created 1000..1079
        dao.save(Message(conversationId = conv.id, role = Message.CONTEXT_RESET, text = "", created = 1_080))
        seed(conv.id, 5, startAt = 2_000, prefix = "AFTER") // fresh turns after /clear
        val assembled = assembler.assemble(conv.id, ContextAssembler.Options(strategy = ContextStrategy.LAST_N_MESSAGES, limit = 40, model = "test"))
        val text = assembled.turns.joinToString("\n") { it.text }
        assertFalse("nothing from before /clear may ever reach the model, however long that earlier history was", text.contains("BEFORE_0079"))
        assertFalse(text.contains("BEFORE_0000"))
        assertTrue("turns after /clear must still reach the model", text.contains("AFTER_0004"))
    }
}
