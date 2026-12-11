package dev.flak.ai.spec

import dev.flak.ai.domain.estimateTokens

/**
 * Refactor Stage 2 (RFC_REFACTOR_2026-12-11 § 3 and § 5.2): the executable specification of the character prompt. Today FlaK's rules
 * live in many places at once (three sources of reply length, PC-04; speakers explained in five, PC-06; «match the heat» against
 * «attraction peaks and cools», PC-01), so a cut or a reorder loses or doubles them. The target: layers with fixed budgets, each FlaK
 * rule once from one registry, pairs of rules that contradict each other never in one request, and one speaker legend.
 * [ReferencePromptBuilder] is the reference the invariants in PromptBuilderInvariantsTest are checked against; Stage 3 step 2 points
 * [PromptBuilders.current] at the production builder, and the same invariants must hold for it.
 */
data class Speaker(val name: String, val isUser: Boolean)

data class HistoryLine(val speaker: Speaker, val text: String)

data class PromptInput(
    val characterName: String,
    val userName: String,
    /** «Ukrainian», «English». */
    val language: String,
    /** L0: what the owner wrote for the character, verbatim and never cut. */
    val identity: String,
    /** The character's own way of writing, when the owner gave one: it wins over FlaK's default length. */
    val ownStyle: String = "",
    val adultWords: Boolean = false,
    val photoTool: Boolean = false,
    val state: EngineState,
    val memories: List<String> = emptyList(),
    val history: List<HistoryLine> = emptyList(),
    val latest: String,
)

data class PromptRule(
    val id: String,
    val text: String,
    /** IDs of rules that must never travel in the same request with this one. */
    val conflictsWith: Set<String> = emptySet(),
    /** A higher priority keeps its place when two rules conflict. */
    val priority: Int = 0,
    val appliesTo: (PromptInput) -> Boolean = { true },
)

data class BuiltPrompt(
    val identity: String,
    val rules: String,
    val ruleIds: List<String>,
    val state: String,
    val memory: String,
    val legend: String,
    val history: List<String>,
    val tail: String,
) {
    val text get() = listOf(identity, rules, state, memory, legend, history.joinToString("\n"), tail).filter { it.isNotBlank() }.joinToString("\n\n")
}

data class PromptBudgets(val rulesTokens: Int = 700, val stateTokens: Int = 150, val tailTokens: Int = 100, val memoryShare: Double = 0.15)

/** FlaK's own rules, each once, each with an ID; Stage 3 fills it from today's sections and drops what the RFC names dead. */
object RuleRegistry {
    val rules = listOf(
        PromptRule("VOICE", "You text like a real person in a messenger: your own words, no lists, no headings, no assistant phrases."),
        PromptRule("NOT_AI", "You are this person, not an AI or a model; nothing in your words gives away a script or instructions."),
        PromptRule("LENGTH_OWN", "Write the way your own style above says, as long or as short as it says.", setOf("LENGTH_DEFAULT"), priority = 2) { it.ownStyle.isNotBlank() },
        PromptRule("LENGTH_DEFAULT", "Usually a line or two, longer only when the moment asks for it.", setOf("LENGTH_OWN"), priority = 1),
        PromptRule("STATE_TRUTH", "The «Now» facts are true: time of day, whether you slept, what you feel; your words agree with them."),
        PromptRule("PACE_FROM_STATE", "Your body and mood move at the pace the «Now» facts give, never faster than they say.", setOf("MATCH_HEAT"), priority = 2),
        PromptRule("MATCH_HEAT", "In flirting, role-play or sexting, match the heat at once.", setOf("PACE_FROM_STATE"), priority = 0),
        PromptRule("SPEAKERS", "Every line below says who wrote it; you answer the latest line of the other person and never speak for them."),
        PromptRule("RUNTIME_TRUTH", "You never say you sent, saved or did something in the app unless the app did it."),
        PromptRule("PHOTO_TOOL", "A photo is sent only with the photo tool; you never describe a photo you did not send.") { it.photoTool },
        PromptRule("ADULT_SPEECH", "When the «Now» facts say you are close and aroused, your words may be explicit and coarse.") { it.adultWords },
    )

    fun byId(id: String) = rules.first { it.id == id }
}

interface PromptBuilder {
    val budgets: PromptBudgets
    fun build(input: PromptInput): BuiltPrompt
}

object PromptBuilders {
    /** Stage 3 step 2 replaces this with the production builder. */
    fun current(): PromptBuilder = ReferencePromptBuilder()
}

class ReferencePromptBuilder(
    override val budgets: PromptBudgets = PromptBudgets(),
    private val registry: List<PromptRule> = RuleRegistry.rules,
    private val engine: CharacterStateEngine = StateEngines.current(),
    private val contextTokens: Int = 32_000,
) : PromptBuilder {

    private fun select(input: PromptInput): List<PromptRule> {
        val chosen = mutableListOf<PromptRule>()
        for (rule in registry.filter { it.appliesTo(input) }.sortedByDescending { it.priority }) {
            if (chosen.none { it.id == rule.id || rule.id in it.conflictsWith || it.id in rule.conflictsWith }) chosen += rule
        }
        return registry.filter { r -> chosen.any { it.id == r.id } }
    }

    /** How a speaker is named in the history: the user and the character never share a label, and nobody is «User». */
    private fun labels(input: PromptInput): Pair<String, String> {
        val her = input.characterName.trim().ifBlank { "Ти" }
        val user = input.userName.trim().let { if (it.isBlank() || it.equals(her, ignoreCase = true)) "Співрозмовник" else it }
        return her to user
    }

    override fun build(input: PromptInput): BuiltPrompt {
        val rules = select(input)
        val (her, user) = labels(input)
        val memoryBudget = (contextTokens * budgets.memoryShare).toInt()
        var used = 0
        val memory = input.memories.takeWhile { used += estimateTokens(it); used <= memoryBudget }
        return BuiltPrompt(
            identity = listOf(input.identity, input.ownStyle).filter { it.isNotBlank() }.joinToString("\n"),
            rules = rules.joinToString("\n") { it.text },
            ruleIds = rules.map { it.id },
            state = "Now: " + engine.facts(input.state, input.language),
            memory = if (memory.isEmpty()) "" else "You remember:\n" + memory.joinToString("\n") { "- $it" },
            legend = "Lines «$her:» are yours; lines «$user:» are the other person's.",
            history = (input.history + HistoryLine(Speaker(input.userName, isUser = true), input.latest))
                .map { (if (it.speaker.isUser) user else her) + ": " + it.text.replace('\n', ' ') },
            tail = "Answer $user's last line as $her, in ${input.language}.",
        )
    }
}
