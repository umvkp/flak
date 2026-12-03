package dev.flak.ai.domain.context

import dev.flak.ai.domain.ToolSpec
import dev.flak.ai.domain.Turn
import dev.flak.ai.domain.estimateTokens
import org.json.JSONObject

/**
 * Where the input tokens of one reply request went: FlaK's own estimate per context category, from
 * the same estimator the budget uses ([estimateTokens], [TokenBudget.turnTokens], [ContextPart.tokens]),
 * so the categories add up to exactly what the assembler fitted. No tokenizer: the provider's own
 * count is the billed `prompt_tokens`; this only tells the shares.
 *
 * Metadata only (numbers per category), never prompt content.
 */
object InputBreakdown {
    const val INSTRUCTIONS = "instructions"
    const val CANON = "canon"
    const val PROFILE = "profile"
    const val RELEVANT = "relevant"
    /** Current state, inferred mood/gap/time and the character's positions (stances). */
    const val STATE = "state"
    const val CAPABILITIES = "capabilities"
    const val MEMORY = "memory"
    const val SUMMARY = "summary"
    const val OPEN_LOOPS = "openLoops"
    const val KNOWLEDGE = "knowledge"
    const val MEDIA = "media"
    const val HISTORY = "history"
    const val CURRENT = "current"
    /** Turn notes added after the context (agent continuation, «@персонаж» data). */
    const val NOTES = "notes"
    /** Tool definitions sent beside the messages. */
    const val TOOLS = "tools"

    /** Display order. */
    val ORDER = listOf(INSTRUCTIONS, CANON, PROFILE, RELEVANT, STATE, CAPABILITIES, MEMORY, SUMMARY, OPEN_LOOPS, KNOWLEDGE, MEDIA, HISTORY, CURRENT, NOTES, TOOLS)

    /** Exhaustive on purpose: a new [PartKind] does not compile until it is given a category. */
    fun category(kind: PartKind): String = when (kind) {
        PartKind.CHARACTER_IDENTITY, PartKind.CHARACTER_INSTRUCTIONS, PartKind.CHARACTER_VOICE,
        PartKind.CHARACTER_PHOTO_POLICY, PartKind.PROJECT_INSTRUCTIONS, PartKind.AGENT_INSTRUCTIONS,
        PartKind.DEFAULT_LANGUAGE, PartKind.CHAT_INSTRUCTIONS, PartKind.CHARACTER_AIM, PartKind.TEXTING_VOICE -> INSTRUCTIONS
        PartKind.CHARACTER_DESCRIPTION, PartKind.ABOUT_USER -> PROFILE
        PartKind.CHARACTER_CANON -> CANON
        PartKind.CHARACTER_PROFILE -> PROFILE
        PartKind.CHARACTER_RELEVANT, PartKind.CHARACTER_RELEVANT_RULES, PartKind.CHARACTER_RELEVANT_PROFILE -> RELEVANT
        PartKind.CHARACTER_STATE, PartKind.SHARED_WORLD, PartKind.LOCAL_TIME, PartKind.CHARACTER_GOAL -> STATE
        PartKind.CHARACTER_CAPABILITIES -> CAPABILITIES
        PartKind.MEMORY, PartKind.PROJECT_MEMORY -> MEMORY
        PartKind.SUMMARY, PartKind.EARLIER_CHATS -> SUMMARY
        PartKind.OPEN_LOOPS -> OPEN_LOOPS
        PartKind.KNOWLEDGE, PartKind.CHARACTER_KNOWLEDGE, PartKind.CHARACTER_SOURCES, PartKind.CHARACTER_REFERENCES -> KNOWLEDGE
        PartKind.VISUAL_STATE, PartKind.VISUAL_HISTORY, PartKind.ACTIVE_EDIT, PartKind.PENDING_PROPOSAL -> MEDIA
    }

    /** Categories of one assembled request, in [ORDER]; zero categories are left out. */
    fun of(parts: List<ContextPart>, history: List<Turn>, current: Turn): Map<String, Int> {
        val sums = HashMap<String, Int>()
        parts.forEach { sums.merge(category(it.kind), it.tokens, Int::plus) }
        sums[HISTORY] = history.sumOf { TokenBudget.turnTokens(it) }
        sums[CURRENT] = TokenBudget.turnTokens(current)
        return ordered(sums)
    }

    fun toolTokens(tools: List<ToolSpec>): Int = tools.sumOf { estimateTokens(it.name + it.description + it.schema.toString()) }

    fun ordered(values: Map<String, Int>): Map<String, Int> =
        LinkedHashMap<String, Int>().apply {
            ORDER.forEach { k -> values[k]?.takeIf { it > 0 }?.let { put(k, it) } }
            values.forEach { (k, v) -> if (k !in ORDER && v > 0) put(k, v) }
        }

    fun toJson(values: Map<String, Int>) = JSONObject().apply { values.forEach { (k, v) -> put(k, v) } }

    fun from(o: JSONObject?): Map<String, Int> =
        o?.let { ordered(it.keys().asSequence().associateWith { k -> it.optInt(k) }) } ?: emptyMap()

    /** Each category's share of the whole estimate, in percent (rounded; 0 when there is nothing). */
    fun shares(values: Map<String, Int>): Map<String, Int> {
        val total = values.values.sum().takeIf { it > 0 } ?: return values.mapValues { 0 }
        return values.mapValues { (_, v) -> Math.round(v * 100.0 / total).toInt() }
    }
}
