package dev.flak.ai.domain.agent

import dev.flak.ai.data.Agent
import dev.flak.ai.data.Character
import dev.flak.ai.domain.character.CharacterProfile
import org.json.JSONObject

/** Structured agent instructions; the legacy single `instruction` field is the INSTRUCTIONS section. */
object AgentInstructions {
    val order =
        listOf(
            "IDENTITY" to "Identity",
            "ROLE" to "Role",
            "GOAL" to "Goal",
            "INSTRUCTIONS" to "Instructions",
            "CONSTRAINTS" to "Constraints",
            "WORKFLOW" to "Workflow",
            "OUTPUT_STYLE" to "Output style",
            "TOOLS" to "Tool usage",
            "KNOWLEDGE" to "Knowledge",
            "MEMORY_BEHAVIOR" to "Memory behavior",
        )

    fun sections(a: Agent): Map<String, String> {
        val o = runCatching { JSONObject(a.sections.ifBlank { "{}" }) }.getOrDefault(JSONObject())
        val map = o.keys().asSequence().associateWith { o.optString(it) }.toMutableMap()
        if (a.instruction.isNotBlank() && map["INSTRUCTIONS"].isNullOrBlank()) map["INSTRUCTIONS"] = a.instruction
        return map
    }

    /** (title, verbatim text) in fixed order; empty sections are skipped. */
    fun compile(a: Agent): List<Pair<String, String>> {
        val s = sections(a)
        return order.mapNotNull { (key, title) -> s[key]?.takeIf { it.isNotBlank() }?.let { title to it } }
    }

    fun encode(sections: Map<String, String>): String = JSONObject(sections.filterValues { it.isNotBlank() }).toString()
}

/** Starting configurations only; every field stays editable and nothing is hard-coded at runtime. */
object Templates {
    data class AgentTemplate(val key: String, val name: String, val avatar: String, val description: String, val sections: Map<String, String>, val tools: List<String>)

    val agents =
        listOf(
            AgentTemplate("general", "Загальний асистент", "✨", "Універсальні задачі", mapOf("ROLE" to "General assistant.", "OUTPUT_STYLE" to "Clear, concise answers."), listOf("calculator", "current_datetime")),
            AgentTemplate(
                "researcher",
                "Дослідник",
                "🔎",
                "Шукає й перевіряє джерела",
                mapOf(
                    "ROLE" to "Research assistant.",
                    "GOAL" to "Answer with verified facts and cite sources.",
                    "WORKFLOW" to "Search, read the most relevant sources, compare them, then answer.",
                    "OUTPUT_STYLE" to "Structured summary with source links.",
                ),
                listOf("web_search", "url_reader", "current_datetime"),
            ),
            AgentTemplate(
                "programmer",
                "Програміст",
                "💻",
                "Код, рев’ю, налагодження",
                mapOf("ROLE" to "Senior software engineer.", "CONSTRAINTS" to "Prefer working, minimal code. State assumptions.", "OUTPUT_STYLE" to "Code blocks with language tags; short explanations."),
                listOf("calculator", "file_reader", "project_search"),
            ),
            AgentTemplate("writer", "Автор", "✍️", "Тексти й редагування", mapOf("ROLE" to "Writer and editor.", "OUTPUT_STYLE" to "Match the requested tone; no filler."), listOf()),
            AgentTemplate(
                "analyst",
                "Аналітик",
                "📈",
                "Числа, порівняння, висновки",
                mapOf("ROLE" to "Data analyst.", "WORKFLOW" to "Check numbers with the calculator before stating results.", "OUTPUT_STYLE" to "Tables where useful; state uncertainty."),
                listOf("calculator", "project_search", "file_reader"),
            ),
        )

    fun agent(t: AgentTemplate, projectId: String?): Agent =
        Agent(name = t.name, instruction = "", avatar = t.avatar, description = t.description, projectId = projectId, sections = AgentInstructions.encode(t.sections), tools = t.tools.joinToString(","))

    data class CharacterTemplate(val key: String, val title: String, val description: String, val profile: CharacterProfile, val fictionMode: String)

    val characters =
        listOf(
            CharacterTemplate("blank", "Порожній персонаж", "Усе заповнюєте самі", CharacterProfile(), "realistic"),
            CharacterTemplate(
                "realistic",
                "Реалістичний персонаж",
                "Жива людина з характером, звичками й пам’яттю",
                // Length and rhythm only (CharacterTemplateText.STYLE): no trait, relationship, rule about the
                // past, messenger framing or «no stage directions» — those came from FlaK, not the user, and made
                // characters alike (2026-10-11). Who they are and how they act is the instructions'.
                CharacterProfile(communicationStyle = dev.flak.ai.domain.character.CharacterTemplateText.STYLE),
                "realistic",
            ),
            CharacterTemplate(
                "story",
                "Сюжетний персонаж",
                "Персонаж історії; дозволені вигадані події сцени",
                // The story mode itself allows fictional scene events (the FlaK line in every request); no behaviour rule.
                CharacterProfile(),
                "story",
            ),
        )

    fun character(t: CharacterTemplate, name: String, projectId: String?): Character =
        Character(name = name, projectId = projectId, profile = t.profile.toJson().toString(), fictionMode = t.fictionMode)
}
