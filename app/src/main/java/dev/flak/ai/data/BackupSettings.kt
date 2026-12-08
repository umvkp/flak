package dev.flak.ai.data

import dev.flak.ai.domain.agent.AgentSchedules
import dev.flak.ai.domain.agent.TaskRepeat
import dev.flak.ai.domain.proactive.ExperimentalFeature
import dev.flak.ai.domain.proactive.ProactiveSettings
import dev.flak.ai.domain.web.WebService
import org.json.JSONArray
import org.json.JSONObject

/**
 * The settings a backup brings to another phone (DAT-06; the owner, 2026-12-08: settings and agents' schedules, without the model
 * choices). A list of what is carried, so a new key stays on its phone until someone decides otherwise. Never here: model choices,
 * the app lock, what an archive must not loosen (confirmation of device actions, the address a search key is sent to), caches.
 */
internal object BackupSettings {
    private val PLAIN = listOf(
        "theme", "dynamic", "palette", "aboutUser", "streaming", "ordinaryChatMemory", "context", "contextLimit", "generation", "rawParams",
        "reasoning", "web", "webResults", WebService.READER_KEY, WebService.VIA_KEY, "researchDepth", "researchAutoStart", "researchProjectFiles",
        "researchParallelism", "catalogAutoRefresh", "characterVoiceEnabled", ImageRoutingMode.KEY,
        dev.flak.ai.domain.visual.ImagePresetState.KEY, dev.flak.ai.domain.visual.FidelityMode.KEY, dev.flak.ai.domain.visual.AdaptationMode.KEY,
        ProactiveSettings.PAUSE_KEY, ProactiveSettings.QUIET_NIGHTS_KEY, ProactiveSettings.QUIET_FROM_KEY, ProactiveSettings.QUIET_TO_KEY,
    ) + MediaModule.entries.map { it.key } + (ExperimentalFeature.entries - ExperimentalFeature.PROACTIVE_MESSAGES).map { it.key }

    /** [stored]: the archive's settings; [ref]: a row's new id, null when the archive does not hold the row. */
    fun carried(stored: JSONObject, now: Long, ref: (table: String, id: String) -> String?): Map<String, String> = buildMap {
        fun value(key: String) = stored.optString(key).takeIf { it.isNotBlank() }
        PLAIN.forEach { key -> value(key)?.let { put(key, it) } }
        // A custom search is only its address, which stays behind.
        value("searchBackend")?.takeIf { it != WebService.CUSTOM.id }?.let { put("searchBackend", it) }
        val writers = ProactiveSettings.of(mapOf(ProactiveSettings.CHARACTERS_KEY to value(ProactiveSettings.CHARACTERS_KEY).orEmpty())).characters.mapNotNull { ref("Character", it) }
        if (writers.isNotEmpty()) {
            put(ProactiveSettings.CHARACTERS_KEY, JSONArray(writers.sorted()).toString())
            value(ExperimentalFeature.PROACTIVE_MESSAGES.key)?.let { put(ExperimentalFeature.PROACTIVE_MESSAGES.key, it) }
        }
        val schedules = AgentSchedules.parse(value(AgentSchedules.KEY)).mapNotNull { s ->
            val agent = ref("Agent", s.agentId) ?: return@mapNotNull null
            // A repeating task goes on from its next time; one whose only time has passed is over, never run on arrival.
            if (s.repeat == TaskRepeat.NONE && s.at <= now) null
            else s.copy(id = uid(), agentId = agent, conversationId = "", lastFiredAt = if (s.repeat == TaskRepeat.NONE) 0 else now)
        }
        if (schedules.isNotEmpty()) put(AgentSchedules.KEY, AgentSchedules.encode(schedules))
    }
}
