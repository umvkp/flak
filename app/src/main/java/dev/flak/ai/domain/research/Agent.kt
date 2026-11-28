package dev.flak.ai.domain.research

import dev.flak.ai.data.Agent
import dev.flak.ai.data.AgentReferenceDao
import dev.flak.ai.data.ContextFileRole
import dev.flak.ai.data.MemoryDao
import dev.flak.ai.data.MemoryMode
import dev.flak.ai.domain.agent.AgentInstructions
import dev.flak.ai.domain.agent.AgentReferenceStore
import java.io.File

/**
 * The selected Agent's own effective context, compiled once per research run: its structured
 * instructions/specialization (the same [AgentInstructions.compile] used for a normal agent chat
 * turn — no parallel prompt-building), its pinned/important long-term memory when memory is on, and
 * its enabled attached context files (same controlled architecture a normal agent chat turn reads:
 * [dev.flak.ai.domain.context.AgentContextProvider]). This is the researcher/brain; [ResearchEngine]
 * stays the infrastructure (search, sources, citations, progress, persistence, recovery) and only
 * reads [brief] at its existing prompt-building points.
 */
data class ResearchAgentContext(val agentId: String, val agentName: String, val brief: String)

object ResearchAgentCompiler {
    suspend fun compile(agent: Agent, memory: MemoryDao, references: AgentReferenceDao): ResearchAgentContext {
        val sections = AgentInstructions.compile(agent)
        val memories =
            if (MemoryMode.of(agent.memoryMode) == MemoryMode.OFF) emptyList()
            else runCatching { memory.active("AGENT", agent.id) }.getOrDefault(emptyList()).filter { it.pinned || it.importance >= 4 }
        val files =
            runCatching { references.references(agent.id) }.getOrDefault(emptyList()).filter { it.enabled }
                .sortedBy { ContextFileRole.of(it.docRole).priority }
        var left = AgentReferenceStore.MAX_CONTEXT_CHARS
        val brief =
            buildString {
                sections.forEach { (title, text) -> append("### ").append(title).append('\n').append(text).append("\n\n") }
                if (memories.isNotEmpty()) {
                    append("### Known memory\n")
                    memories.forEach { append("- ").append(it.content).append('\n') }
                    append('\n')
                }
                files.forEach { r ->
                    if (left <= 0) return@forEach
                    val text = readBoundedChars(File(r.path), left + 512).take(left)
                    if (text.isBlank()) return@forEach
                    left -= text.length
                    append("### Attached file (").append(ContextFileRole.of(r.docRole).label).append("): ").append(r.name.ifBlank { "reference.txt" }).append('\n').append(text).append("\n\n")
                }
            }.trim()
        return ResearchAgentContext(agent.id, agent.name, brief)
    }

    private fun readBoundedChars(file: File, maxChars: Int): String = runCatching {
        if (!file.isFile) return ""
        file.bufferedReader().use { reader ->
            val out = StringBuilder(minOf(maxChars, 8192))
            val buf = CharArray(4096)
            while (out.length < maxChars) {
                val n = reader.read(buf, 0, minOf(buf.size, maxChars - out.length))
                if (n < 0) break
                out.appendRange(buf, 0, n)
            }
            out.toString()
        }
    }.getOrDefault("")
}
