package dev.flak.ai.domain

import dev.flak.ai.domain.context.ConversationScope
import org.json.JSONObject

/**
 * Decides which tool definitions a request may carry. Scope-driven: agents get exactly the tools
 * the user enabled, characters get their own image action, plain chats only get web tools when
 * the user switched web search on. Models without tool calling never receive a schema.
 */
object ToolRegistry {
    /** Tools without side effects or confirmation: several of them in one step run in parallel. */
    val PARALLEL_SAFE = setOf(dev.flak.ai.domain.files.FileTools.HISTORY, "web_search", "url_reader", "calculator", "current_datetime", dev.flak.ai.domain.USAGE_TOOL, "project_search", "file_reader", "dataset_query", "dataset_describe", "osint_graph")

    data class Selection(val tools: List<ToolSpec>, val agentConfig: JSONObject)

    /** Step type recorded for an agent run, per tool. */
    fun stepType(tool: String) =
        when (tool) {
            "web_search" -> "SEARCH"
            "url_reader" -> "TOOL"
            "file_reader" -> "FILE_READ"
            "project_search", dev.flak.ai.domain.files.FileTools.HISTORY -> "RETRIEVAL"
            dev.flak.ai.domain.files.FileTools.EXPORT, dev.flak.ai.domain.files.FileTools.CREATE -> "FILE"
            "generate_image",
            CHARACTER_IMAGE_TOOL -> "IMAGE_GENERATION"
            "http_request" -> "HTTP"
            "start_research",
            "check_research_status",
            "read_research_report" -> "RESEARCH"
            "calculator",
            "current_datetime",
            USAGE_TOOL -> "TOOL"
            in dev.flak.ai.domain.android.ActionCatalog.names -> "DEVICE_ACTION"
            dev.flak.ai.domain.agent.AgentProgress.PLAN_TOOL -> dev.flak.ai.domain.agent.AgentProgress.PLAN_STEP
            dev.flak.ai.domain.agent.AgentDelegation.TOOL -> dev.flak.ai.domain.agent.AgentDelegation.STEP_TYPE
            else -> "OTHER"
        }

    const val CHARACTER_IMAGE_TOOL = "generate_character_image"
    const val CHARACTER_VIDEO_TOOL = "send_character_video"

    /** Offered only to a character whose own video settings allow it to start a video itself. */
    val characterVideoSpec =
        ToolSpec(
            CHARACTER_VIDEO_TOOL,
            "Start a short real video of THIS character, when a moving clip is clearly more natural than words or a photo right now and fits this conversation. Describe what the character is doing and where, continuing the current scene. The app keeps the character's identity from their reference photos and delivers the video as a separate message a few minutes later. Do not write that you sent or recorded a video: you only start it, and you do not know yet whether it will succeed. Use it rarely, at most once per reply.",
            JSONObject(
                """{"type":"object","properties":{
                  "scene_intent":{"type":"string","description":"what happens in the clip: the character's action and place right now in this conversation"},
                  "purpose":{"type":"string","description":"why a video now"}},
                  "required":["scene_intent"]}"""
            ),
        )

    fun select(
        scope: ConversationScope,
        info: ModelInfo,
        local: LocalTools,
        webLocal: Boolean,
        imageAvailable: Boolean,
        videoAvailable: Boolean = false,
        /** OSINT-04: the main or a project chat works with sources ([ANALYSIS_TOOLS]); never a character's or an agent's own list. */
        analysis: Boolean = false,
    ): Selection {
        if (!info.capabilities.tools) return Selection(emptyList(), JSONObject())
        return when (scope) {
            // Google (Drive, Docs, Sheets) is offered to agents only, and only the tools the agent enabled.
            is ConversationScope.AgentChat -> {
                val config = runCatching { JSONObject(scope.agent.config.ifBlank { "{}" }) }.getOrDefault(JSONObject()).put("id", scope.agent.id)
                val names = scope.agent.tools.split(',').map { it.trim() }.filter { it.isNotBlank() }.toMutableSet()
                if (webLocal && (dev.flak.ai.data.ChatConfig.of(scope.conversation).web == true || "web_search" in names)) {
                    names += setOf("web_search", "url_reader")
                }
                // Every agent can keep a plan of a multi-step task (AgentProgress) and read FlaK's own
                // usage records (USAGE_TOOL): asked what a chat or character costs, an agent without it
                // could only guess (Mark in Character 2's chat, 2026-10-10).
                names += USAGE_TOOL
                // HIST-01/FILE-01: its own chat's whole history and real files, as every chat has.
                names += dev.flak.ai.domain.files.FileTools.NAMES
                Selection(local.specs(scope.project?.id, config).filter { it.name in names && (it.name != "generate_image" || imageAvailable) } +
                    dev.flak.ai.domain.agent.AgentProgress.planSpec, config)
            }
            is ConversationScope.CharacterChat -> {
                val tools = mutableListOf<ToolSpec>()
                // Offered whenever an image model exists; PhotoDecisionEngine enforces autonomy
                // (with OFF only an explicit user request can produce a photo).
                if (imageAvailable) tools += characterImageSpec
                // Images that are not of the character ("a logo for my shop") use the generic tool.
                if (imageAvailable) tools += local.specs(null).filter { it.name == "generate_image" }
                if (videoAvailable) tools += characterVideoSpec
                if (webLocal) tools += local.specs(null).filter { it.name in setOf("web_search", "url_reader") }
                // Assistant mode: read-only helpers the character may use on its own. Decided from
                // the character's saved settings only (never its mood or relationship state);
                // project files only when the character's profile already shares that project.
                val readTools = dev.flak.ai.domain.character.CharacterPermissions.of(scope.character)
                    .readTools(if (webLocal) WebAccess.LOCAL_TOOL else WebAccess.OFF, scope.project != null)
                tools += local.specs(scope.project?.id).filter { it.name in readTools && tools.none { t -> t.name == it.name } }
                // HIST-01/FILE-01: her own chat's whole history (what was said and done there before the request's window) and real
                // files the user asks for — a capability of the chat, no rule of how she talks. A room stays words only (its design).
                if (scope.conversation.kind != dev.flak.ai.data.ConversationType.ROOM) tools += local.specs(null).filter { it.name in dev.flak.ai.domain.files.FileTools.NAMES && tools.none { t -> t.name == it.name } }
                Selection(tools, JSONObject())
            }
            else -> {
                val names = buildSet {
                    if (webLocal) addAll(listOf("web_search", "url_reader"))
                    // Image generation is automatic in every chat once an image model exists.
                    if (imageAvailable) add("generate_image")
                    // Google is offered only for the scopes the user granted (GoogleSheetsTools.specs); writes keep their preview.
                    if (analysis) addAll(ANALYSIS_TOOLS)
                    // HIST-01/FILE-01: the chat's whole history and real files in every main and project chat.
                    addAll(dev.flak.ai.domain.files.FileTools.NAMES)
                }
                Selection(local.specs(scope.project?.id).filter { it.name in names }, JSONObject())
            }
        }
    }

    /**
     * Authoritative, fail-closed gate: for an agent conversation, image generation may run only
     * when "generate_image" is explicitly present in the agent's own enabled-tools list. Missing,
     * blank or malformed data is never treated as enabled — only an exact, trimmed match counts.
     * Every path that can end in a call to the image provider — the router's own "obvious image
     * request" fast path, an explicit "create image" UI action, the model calling the tool itself,
     * and Retry on a previously failed image — must pass this. It exists precisely because relying
     * only on the tool being left out of the model's own tool list (select(), above) is a
     * best-effort measure, not a guarantee: this is the backstop that holds even if a router
     * heuristic, a parser, or some future call site forgets to ask first.
     */
    /**
     * OSINT-04 (the user, 2026-10-22: «головний чат буде одним з основних інструментів для аналітики та OSINT», «довести до надійного
     * робочого стану інтеграцію головного чату Flak із Google Drive та Google Docs»). Until then the main chat had web search and
     * images only, and Google was an agent's alone (FlaK 3.0, direction 6).
     */
    val ANALYSIS_TOOLS: Set<String> = setOf("calculator", "current_datetime", "telegram_channel", "dataset_import", "dataset_query", "dataset_describe") +
        dev.flak.ai.domain.connectors.GoogleSheetsTools.names + dev.flak.ai.domain.connectors.GoogleSheetsTools.DRIVE_IMPORT

    /** Whether [scope] works with sources: the main or a project chat, unless its settings or the global default turn it off. */
    fun analysis(scope: ConversationScope, settings: Map<String, String>): Boolean =
        (scope is ConversationScope.Main || scope is ConversationScope.ProjectChat) &&
            (dev.flak.ai.data.ChatConfig.of(scope.conversation).analysis ?: (settings[ANALYSIS_KEY] != "false"))

    const val ANALYSIS_KEY = "analysisTools"

    fun imageAllowed(scope: ConversationScope): Boolean =
        when (scope) {
            is ConversationScope.AgentChat -> scope.agent.tools.split(',').map { it.trim() }.any { it == "generate_image" }
            else -> true
        }

    val characterImageSpec =
        ToolSpec(
            CHARACTER_IMAGE_TOOL,
            "Send a real photo of THIS character (selfie, portrait, place, outfit…). Use when the user asks for a photo of the character, or when showing is more natural than describing and the character's photo settings allow it. Describe the scene THIS request actually continues: if you yourself just proposed showing something specific and the user's reply accepts or asks for it (even a bare \"show me\"/\"покажи\"), describe that same thing you just proposed, not a generic default — do not drop it just because it was your own previous line. If the user asks for something else instead, follow their words. Either way, do not drag in an unrelated OLDER scene from earlier in the conversation unless the user asks to continue that one. The app keeps the character's identity from their reference photos. If the image provider refuses a request, do not call this tool again with a rephrased prompt. Never pretend to send a photo in text: do not write that you took, snapped, or sent a photo in the same reply where you call this tool; its result decides what the user gets, and the user sees it in the chat.",
            JSONObject(
                """{"type":"object","properties":{
                  "photo_type":{"type":"string","enum":["SELFIE","PORTRAIT","FULL_BODY","MIRROR","CANDID","ENVIRONMENT","OUTFIT","ACTIVITY","CUSTOM"]},
                  "purpose":{"type":"string","description":"why this photo now, e.g. show current outfit"},
                  "scene_intent":{"type":"string","description":"what the character is doing and where, right now in this conversation — not a generic or unrelated scene"},
                  "outfit":{"type":"string","description":"the character's actual current outfit right now, as established in this conversation (or their ordinary everyday clothing if nothing specific was established) — never an outfit from an older, unrelated part of the conversation"},
                  "location":{"type":"string","description":"the character's actual current location right now, as established in this conversation (or an ordinary everyday place if nothing specific was established) — never a location from an older, unrelated part of the conversation"},
                  "user_requested":{"type":"boolean"}},
                  "required":["photo_type","scene_intent","purpose","outfit","location"]}"""
            ),
        )
}

/** Thrown by [ToolRegistry.imageAllowed]'s callers when an image request reaches the pipeline for
 *  an agent whose own capability is off — never surfaced as a stack trace, just a plain failure
 *  card (the same path as [dev.flak.ai.domain.character.NoImageModel]). */
class ImageGenerationDisabled : IllegalStateException("Генерація зображень вимкнена для цього агента.")
