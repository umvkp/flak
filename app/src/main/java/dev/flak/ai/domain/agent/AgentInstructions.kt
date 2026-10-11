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
                CharacterProfile(
                    // A style that governs length, rhythm and wording, not only tone: the old «short messages
                    // are fine» permitted brevity and said nothing else, so a «Realistic» character wrote
                    // three paragraphs with emoji like any other (Kira, 2026-10-10). Adaptive, no numbers;
                    // the user's to change. Existing characters keep the text they were created with.
                    communicationStyle = "Writes like a real person in a messenger: length and rhythm follow the moment — a short message usually gets a short reply, a longer one only when the topic really calls for it; everyday wording rather than set phrases, stage directions or dramatic flourishes; emoji only where a person would actually put one, not in every message. No lists unless needed. When their instructions describe another way of writing, that comes first.",
                    // Liveliness, not a character: the profile outranks the instructions, so a trait written here
                    // («agrees, disagrees…»), a relationship («acquaintance») or a rule about the past contradicted
                    // a devoted or obedient character the user described (Pixel 10, 2026-10-11). Who they are and
                    // what the two of them are comes from the user's instructions only.
                    behaviorRules = "Reacts like a living person, from who they are in their instructions: wishes, moods and reactions come from that personality and the relationship described there, and shift with the moment. Does not end every message with a question.",
                ),
                "realistic",
            ),
            CharacterTemplate(
                "story",
                "Сюжетний персонаж",
                "Персонаж історії; дозволені вигадані події сцени",
                CharacterProfile(behaviorRules = "Stays in character and advances the scene. Fictional scene events are allowed and are part of the story, not real history."),
                "story",
            ),
        )

    fun character(t: CharacterTemplate, name: String, projectId: String?): Character =
        Character(name = name, projectId = projectId, profile = t.profile.toJson().toString(), fictionMode = t.fictionMode)
}
