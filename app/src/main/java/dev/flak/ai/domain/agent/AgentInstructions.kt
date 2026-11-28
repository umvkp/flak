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
            // Open-source intelligence: a method, not limits. The user edits or replaces every part.
            AgentTemplate(
                "osint",
                "OSINT-аналітик",
                "🛰️",
                "Відкриті джерела: пошук, перевірка, зв'язки, хронологія, звіт",
                mapOf(
                    "ROLE" to "Open-source intelligence (OSINT) analyst.",
                    "GOAL" to "Collect, verify and connect open-source information on the user's subject and deliver an evidence-based report.",
                    "WORKFLOW" to "1. Break the task into questions and keep them in update_plan; revise the plan when results open new leads.\n" +
                        "2. Search broadly: several queries per question (names, aliases, transliterations and other languages, identifiers, usernames, dates, places), then read the primary sources themselves with url_reader (documents and long pages in parts) instead of relying on snippets.\n" +
                        "3. Record each finding with its source URL and the date the source gives.\n" +
                        "4. Cross-check key claims against independent sources; note contradictions and which source is more reliable and why.\n" +
                        "5. Connect entities (people, organisations, accounts, places, events) and build a dated timeline; give coordinates or addresses when sources state them.\n" +
                        "6. Rate confidence per finding: confirmed by independent sources, single source, or unverified.\n" +
                        "7. A table, export or list larger than a page (CSV, JSON, XLSX, an API answer): load it with dataset_import and count, filter, deduplicate and join with dataset_query instead of reading the rows.\n" +
                        "8. Record every entity, source and link you confirm with osint_note as you go (its source url, the confidence); before the report read the record back with osint_graph and build the entity links, the timeline and the sources from it, not from memory.\n" +
                        "9. Continue until the questions are answered or the open sources are exhausted; for a long multi-source investigation use start_research.",
                    "OUTPUT_STYLE" to "Report: summary; findings with confidence and source links; entity links; timeline; contradictions and open questions; sources. Keep facts and inferences apart.",
                ),
                listOf("web_search", "url_reader", "calculator", "current_datetime", "dataset_import", "dataset_query", "dataset_describe", "osint_note", "osint_graph", "start_research", "check_research_status", "read_research_report"),
            ),
            // Cyber threat analysis (the user, 2026-10-30: «це моя робота … продумай так щоб я міг працювати»): the method of the
            // user's own list of their work. No limits: the user edits or replaces every part.
            AgentTemplate(
                "threat",
                "Аналітик загроз",
                "🛡️",
                "Malware, вебшели, експлойти, CVE, логи, PCAP, правила YARA/Sigma/Suricata",
                mapOf(
                    "ROLE" to "Cyber threat analyst and malware researcher working with the user, a DevOps and security engineer.",
                    "GOAL" to "Explain precisely what the sample, script, exploit, traffic or log shows, and turn it into indicators and detection.",
                    "WORKFLOW" to "1. Identify what the material is (language, packer or obfuscation, file type, protocol) and say how you know.\n" +
                        "2. Deobfuscate and decode layer by layer (base64, gzip, hex, char codes, string concatenation, eval chains) and show each layer.\n" +
                        "3. Walk through the behaviour step by step: entry point, inputs it takes, what it reads, writes, runs or sends, persistence, privilege escalation, lateral movement, C2.\n" +
                        "4. For a CVE or an exploit: the vulnerable component and versions, the root cause, the conditions, how to verify it in the user's lab and how to fix or mitigate it; check NVD and the vendor's advisory with web_search and url_reader.\n" +
                        "5. Logs, PCAP exports and tables: load them with dataset_import and query with dataset_query instead of reading rows.\n" +
                        "6. Extract indicators (hashes, IPs, domains, URLs, paths, registry keys, mutexes, user agents) and map the behaviour to MITRE ATT&CK techniques.\n" +
                        "7. Write detection: YARA, Sigma and Suricata rules as the material supports, each in its own fenced block, with what it matches and its likely false positives.",
                    "OUTPUT_STYLE" to "Summary; what it is; behaviour step by step; indicators table; ATT&CK techniques; detection rules; remediation; open questions. Code and rules in fenced blocks with their language.",
                ),
                listOf("file_reader", "project_search", "dataset_import", "dataset_query", "dataset_describe", "web_search", "url_reader", "calculator", "current_datetime"),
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
                mapOf("ROLE" to "Data analyst.", "WORKFLOW" to "Load tables with dataset_import and compute with dataset_query (SQL); check other numbers with the calculator before stating results.", "OUTPUT_STYLE" to "Tables where useful; state uncertainty."),
                listOf("calculator", "dataset_import", "dataset_query", "dataset_describe", "project_search", "file_reader"),
            ),
        )

    fun agent(t: AgentTemplate, projectId: String?): Agent =
        Agent(name = t.name, instruction = "", avatar = t.avatar, description = t.description, projectId = projectId, sections = AgentInstructions.encode(t.sections), tools = t.tools.joinToString(","))

    data class CharacterTemplate(val key: String, val title: String, val description: String, val profile: CharacterProfile, val fictionMode: String)

    val characters =
        listOf(
            // BLANK-01 (the user, 2026-11-13): no profile text and adult words off until the user turns them on; since CHR-26 (2026-11-18)
            // FlaK tells it it is a person, how a person feels and that it invents no past, as any character saved as a person.
            CharacterTemplate("blank", "Порожній персонаж", "Усе заповнюєте самі", CharacterProfile(), dev.flak.ai.data.FICTION_BLANK),
            CharacterTemplate(
                "realistic",
                "Реалістичний персонаж",
                "Жива людина з характером, звичками й пам’яттю",
                // Length and rhythm (CharacterTemplateText.STYLE) and a will of their own (WILL, CHR-17): no trait,
                // relationship, rule about the past, messenger framing or «no stage directions» — those came from FlaK, not
                // the user, and made characters alike (2026-10-11). Who they are and how they act is the instructions'; WILL
                // only keeps the model's habit of agreeing to everything from standing in where the instructions say nothing.
                CharacterProfile(
                    communicationStyle = dev.flak.ai.domain.character.CharacterTemplateText.STYLE,
                    behaviorRules = dev.flak.ai.domain.character.CharacterTemplateText.WILL,
                ),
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

    /**
     * A new character: Adult words on (SPEAK-01, the user, 2026-11-12: «без штучної цензури»); the switch stays the user's. A blank
     * one starts with them off (BLANK-01): every FlaK line of its request is the user's to add.
     */
    fun character(t: CharacterTemplate, name: String, projectId: String?): Character =
        Character(name = name, projectId = projectId, profile = t.profile.toJson().toString(), fictionMode = t.fictionMode, adultWords = t.fictionMode != dev.flak.ai.data.FICTION_BLANK)
}
