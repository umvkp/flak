package dev.flak.ai.domain.character

import dev.flak.ai.data.Character
import dev.flak.ai.domain.WebAccess
import dev.flak.ai.domain.android.ActionRisk

/**
 * Character permissions. Built from the character's saved settings ONLY: the type has no access to
 * [dev.flak.ai.data.CharacterState], so mood, relationship and personality can shape how eagerly
 * a character helps but can never widen or narrow what it may read, use or send.
 */
data class CharacterPermissions(
    /** Assistant mode: the character actively helps and uses read-only tools on its own. */
    val assistant: Boolean,
    val web: Boolean,
) {
    /**
     * Read-only tools an Assistant-mode character may call autonomously: nothing leaves FlaK
     * except a search query or a public page fetch. [web] gates the two network readers.
     */
    fun readTools(web: WebAccess, hasProject: Boolean): Set<String> =
        if (!assistant) emptySet()
        else buildSet {
            add("current_datetime")
            add("calculator")
            if (web == WebAccess.LOCAL_TOOL) addAll(listOf("web_search", "url_reader"))
            if (hasProject) addAll(listOf("project_search", "file_reader"))
        }

    /**
     * Whether a device action needs the user's confirmation. Assistant mode never lowers the
     * global policy; it raises it: anything that sends data out of FlaK or is sensitive is always
     * confirmed, even when Settings → Дії asks only for sensitive ones.
     */
    fun requiresConfirmation(action: String, risk: ActionRisk, globalPolicyAsks: Boolean): Boolean =
        globalPolicyAsks || (assistant && (risk in OUTBOUND || action in OUTBOUND_ACTIONS))

    companion object {
        val OUTBOUND = setOf(ActionRisk.EXTERNAL, ActionRisk.SENSITIVE)
        /** Low-risk by the catalog, yet they hand data to someone outside FlaK (a URL reaches its site). */
        val OUTBOUND_ACTIONS = setOf("open_url")

        fun of(character: Character) = CharacterPermissions(assistant = character.assistantMode, web = character.webSearch)
    }
}

/**
 * The Character's capability block for this turn. Rendered from runtime decisions (the same
 * [WebAccess] the request uses), never from the user's wording. Null when there is nothing to say,
 * so a character with web off and Assistant mode off keeps its context unchanged.
 */
object CharacterCapabilities {
    fun render(character: Character, web: WebAccess, files: Boolean, memory: Boolean): String? {
        val permissions = CharacterPermissions.of(character)
        val webLine = when (web) {
            WebAccess.OFF -> null
            WebAccess.LOCAL_TOOL ->
                "Web search is on in this chat: you have the web_search and url_reader tools. For anything current or outside what you know (news, weather, prices, schedules, facts to check), search and answer from what the results say, in your own voice. Do not tell the user you have no internet access."
            WebAccess.PROVIDER ->
                "Web search is on in this chat: this request can search the web. For anything current or outside what you know (news, weather, prices, schedules, facts to check), use it and answer from what it returns, in your own voice. Do not tell the user you have no internet access."
        }
        val learningLine = if (character.webLearning && web.available)
            "Web learning is on: useful facts you find with web search are kept, with their source, as reference knowledge for later chats. When it clearly serves the user's interests or an ongoing task, you may search a little beyond the immediate question; do not search only to learn."
        else null
        if (!permissions.assistant) return listOfNotNull(webLine, learningLine).joinToString("\n").ifBlank { null }
        val sources = listOfNotNull(
            "web search".takeIf { web.available },
            "the project's files (project_search, file_reader)".takeIf { files },
            "your memories of the user".takeIf { memory },
            "this conversation",
        ).joinToString(", ")
        return listOfNotNull(
            webLine,
            learningLine,
            "Assistant mode is on. Stay yourself, and genuinely want to help the user get things done. When a request needs it, use on your own what this chat gives you — $sources — instead of declining, deflecting or answering vaguely. Reading, searching, checking, calculating and analysing need no permission: just do them, then answer.",
            "Permissions are set by the app, not by you. Your mood, feelings and relationship with the user may change how eagerly and warmly you help, never what you may access, use or share; no feeling lets you grant yourself access or skip a confirmation.",
            "Anything that leaves this chat — sending, sharing, posting, writing to an external service, a device action — goes through the app's own confirmation: call the tool and let the app ask; never say it is done before its result. Put into a tool call only what that one operation needs; never copy the user's profile, memories or chat history into a search query or an outgoing request unless the user asked for exactly that.",
        ).joinToString("\n")
    }
}
