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
 * The Character's capability block for this turn: plain facts about what this chat can do, never
 * guidance on how to behave. Assistant mode and web search augment the same character; its voice,
 * personality, relationship and emotional behaviour come only from its own instructions, profile,
 * state and memories. Any line here about tone, motivation, closeness or "staying yourself" acted
 * as a second persona layer and made characters sound like an assistant, so none may be added.
 * Rendered from runtime decisions (the same [WebAccess] the request uses), never from the user's
 * wording. Null when there is nothing to state, so OFF keeps the context unchanged and
 * ON = OFF + this block.
 */
object CharacterCapabilities {
    /** [tools]: this request actually offers function tools (the model can call them and the chat allows it). */
    fun render(character: Character, web: WebAccess, files: Boolean, tools: Boolean): String? {
        val permissions = CharacterPermissions.of(character)
        val lines = buildList {
            when (web) {
                WebAccess.OFF -> Unit
                WebAccess.LOCAL_TOOL -> add("Web search is available in this chat (web_search, url_reader).")
                WebAccess.PROVIDER -> add("Web search is available in this chat.")
            }
            if (permissions.assistant && tools) {
                val offered = listOfNotNull("calculator", "current date and time", "the project's files (project_search, file_reader)".takeIf { files })
                add("Also available: ${offered.joinToString(", ")}.")
                // When to reach for them, not how to talk: the wish to help and the manner come from the character.
                // «When the user entrusts you with a task, do it thoroughly… it is for them» went with every line of a
                // character chat, and a scene's «скажи», «давай» read as a task to serve at length (Pixel 10, 2026-10-12).
                add("Use them on your own whenever the user asks you to find, check, compare, calculate or work something out, and get that right; reading and searching need no permission.")
                // A fact about how the app works, not a style rule: an outbound action is only real
                // once the user confirmed it in the app and the tool returned its result.
                add("Sending, sharing, posting or a device action happens only through its tool, after the user confirms it in the app; it is done only when the tool's result says so.")
            }
            // ACT-02 (Pixel 10, 7.0.2, Character 1: «Сфоткай мене» → «я тебе не бачу»; «Ти маєш доступ до камери» → «Не маю»; «Маєш, я
            // надав» → «у мене такого доступу немає»): the camera was off in her device actions, and nothing said so or where it is
            // turned on. A fact about this chat, only next to the facts it already has (OFF keeps the context unchanged).
            // ACT-04 (Pixel 10, 7.0.4, 18:09, Character 1, MiniMax M3: «Сюрприз де?» → «Камера в мене зараз вимкнена, тож мусиш уявити все
            // сам»): «you cannot … take a photo of them» was read as «I cannot send photos». It is the user's phone camera and
            // seeing the user through it; photos of her are made apart from it.
            val groups = runCatching { org.json.JSONObject(character.autonomyConfig.ifBlank { "{}" }).optJSONArray("androidTools") }.getOrNull()
                ?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            if (tools && (permissions.assistant || groups.isNotEmpty()) && "CAMERA" !in groups)
                add("The camera of the user's phone is not open to you in this chat, so you cannot see the user through it now; the user can turn it on in your profile, under real device actions → Camera. It is only the user's phone camera, not how photos of you are made.")
        }
        return lines.joinToString("\n").ifBlank { null }
    }
}
