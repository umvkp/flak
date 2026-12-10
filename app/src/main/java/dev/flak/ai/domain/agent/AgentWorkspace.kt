package dev.flak.ai.domain.agent

import dev.flak.ai.domain.UiText
import dev.flak.ai.R
import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.BuildConfig
import dev.flak.ai.data.Agent
import dev.flak.ai.data.AgentRun
import dev.flak.ai.data.AgentRunStep
import dev.flak.ai.data.Conversation
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.LumaDatabase
import dev.flak.ai.data.MemoryDao
import dev.flak.ai.data.Message
import dev.flak.ai.data.RunDao
import dev.flak.ai.data.uid
import dev.flak.ai.domain.HiddenBlocks
import dev.flak.ai.domain.OwnerRepository
import dev.flak.ai.domain.character.SensitiveData
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * An agent chat as a portable workspace (docs/AGENT_SYSTEM_PLAN.md №5): what the task is, what was
 * done, the finished result, the sources, where the work stands — each as plain Markdown to copy, and
 * everything as one ZIP that another AI (Claude Code, ChatGPT, an editor) can continue from, or that
 * FlaK imports back into a new chat.
 *
 * Never in it: credentials (the encrypted store is not read), API keys or passwords that appear in
 * text (masked), hidden reasoning blocks.
 */
@Singleton
class AgentWorkspace @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: LumaDatabase,
    private val dao: LumaDao,
    private val runs: RunDao,
    private val memory: MemoryDao,
    private val owners: OwnerRepository,
    private val investigation: InvestigationGraph,
) {
    private val text = UiText.of(context)

    enum class Part(val fileName: String) { CONTEXT("CONTEXT.md"), WORK_LOG("WORK_LOG.md"), RESULT("RESULT.md"), SOURCES("SOURCES.md"), AGENT_WORK("AGENT_WORK.md") }

    /** A file of the chat and where it goes in the archive. */
    data class WorkspaceFile(val path: String, val source: File)

    data class Snapshot(val title: String, val parts: Map<Part, String>, val json: JSONObject, val files: List<WorkspaceFile>) {
        fun markdown(part: Part): String = parts.getValue(part)
    }

    data class RunRecord(val run: AgentRun, val steps: List<AgentRunStep>)

    suspend fun build(conversationId: String): Snapshot = withContext(Dispatchers.IO) {
        val chat = dao.conversation(conversationId) ?: error(text.t(R.string.ws_chat_missing))
        val agent = chat.agentId?.let { dao.agent(it) }
        val messages = dao.history(chat.id)
        val records = runs.runsOf(chat.id).map { RunRecord(it, runs.steps(it.id)) }
        val memories = agent?.let { a -> memory.active("AGENT", a.id).map { it.content } }.orEmpty()
        val agentJson = agent?.let { runCatching { JSONObject(owners.exportAgent(it.id)) }.getOrNull() }
        val snapshot = render(chat, agent, agentJson, messages, records, memories, Date(), text)
        // The investigation's record (block B): graph.json and its tables as CSV, next to the Markdown parts.
        val graphRoot = File(context.cacheDir, "workspace-graph")
        val cutoff = System.currentTimeMillis() - 3_600_000L
        graphRoot.listFiles()?.forEach { child -> if (child.lastModified() < cutoff) child.deleteRecursively() }
        val dir = File(graphRoot, "${chat.id.replace(Regex("[^A-Za-z0-9_-]"), "_")}-${uid().take(8)}")
        dir.deleteRecursively()
        val graph = investigation.export(chat.id, dir)
        snapshot.copy(files = snapshot.files + graph.map { (path, file) -> WorkspaceFile(path, file) })
    }

    /** The whole workspace as a ZIP: the five Markdown files, workspace.json, artifacts/ and attachments/. */
    suspend fun writeZip(snapshot: Snapshot, out: OutputStream) = withContext(Dispatchers.IO) {
        ZipOutputStream(out).use { zip ->
            Part.entries.forEach { part -> zip.putNextEntry(ZipEntry(part.fileName)); zip.write(snapshot.markdown(part).toByteArray()); zip.closeEntry() }
            zip.putNextEntry(ZipEntry(JSON_NAME)); zip.write(snapshot.json.toString(2).toByteArray()); zip.closeEntry()
            snapshot.files.forEach { f ->
                if (!f.source.isFile) return@forEach
                zip.putNextEntry(ZipEntry(f.path))
                f.source.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /**
     * A workspace ZIP back into FlaK: a new chat of the same agent (re-created from the archive when no
     * agent of that name exists here) with its messages, runs and files. Returns the new chat.
     */
    suspend fun import(input: InputStream): Conversation = withContext(Dispatchers.IO) {
        val media = File(context.filesDir, "media").apply { mkdirs() }
        var json: JSONObject? = null
        val extracted = mutableMapOf<String, File>()
        var total = 0L
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    if (entry.isDirectory) continue
                    when {
                        name == JSON_NAME -> json = JSONObject(zip.readBounded(MAX_JSON_BYTES) { text.t(R.string.ws_json_too_large) }.decodeToString())
                        safeMediaPath(name) -> {
                            val target = File(media, "${uid()}-${name.substringAfterLast('/').takeLast(60)}")
                            // BGA-09 (audit 9.5.0): known before it is written, so a cut or oversized archive removes it too.
                            extracted[name] = target
                            target.outputStream().use { out ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val n = zip.read(buffer)
                                    if (n < 0) break
                                    total += n
                                    require(total <= MAX_ARCHIVE_BYTES) { text.t(R.string.ws_archive_too_large) }
                                    out.write(buffer, 0, n)
                                }
                            }
                            extracted[name] = target
                        }
                    }
                    zip.closeEntry()
                }
            }
            val o = json ?: error(text.t(R.string.ws_no_json))
            require(o.optString("format") == FORMAT) { text.t(R.string.ws_not_workspace) }
            require(o.optInt("schemaVersion") in 1..SCHEMA) { text.t(R.string.ws_version) }
            val agentJson = o.optJSONObject("agent")
            val agent = agentJson?.let { a ->
                dao.agents().first().firstOrNull { it.name == a.optString("name") }
                    ?: owners.importAgent(a.toString())
            }
            val chat = (agent?.let { Conversation.agent(it) } ?: Conversation()).copy(title = o.optJSONObject("chat")?.optString("title").orEmpty().ifBlank { text.t(R.string.ws_default_title) })
            val ids = mutableMapOf<String, String>()
            fun paths(a: JSONArray?) = JSONArray().apply { (0 until (a?.length() ?: 0)).forEach { i -> a!!.optJSONObject(i)?.let { f -> extracted[f.optString("file")]?.let { put(f.optString("mime", "application/octet-stream") + "|" + it.absolutePath) } } } }
            val messages = o.optJSONArray("messages") ?: JSONArray()
            val rows = (0 until messages.length()).map { i ->
                val m = messages.getJSONObject(i)
                val id = uid().also { ids[m.optString("id")] = it }
                val files = m.optJSONArray("files")
                val meta = JSONObject()
                if (files != null && files.length() > 0) meta.put("files", JSONArray().apply {
                    (0 until files.length()).forEach { k -> files.optJSONObject(k)?.let { f -> extracted[f.optString("file")]?.let { put(JSONObject().put("name", f.optString("name")).put("path", it.absolutePath)) } } }
                })
                Message(id = id, conversationId = chat.id, role = m.optString("role"), text = m.optString("text"), images = paths(m.optJSONArray("images")).toString(),
                    status = m.optString("status", "Completed"), created = m.optLong("created", System.currentTimeMillis() + i), model = m.optString("model"), meta = meta.toString())
            }
            val runRows = (o.optJSONArray("runs") ?: JSONArray()).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            database.withTransaction {
                dao.copyChat(chat, rows)
                runRows.forEach { r ->
                    val run = AgentRun(agentId = agent?.id, conversationId = chat.id, messageId = ids[r.optString("messageId")].orEmpty(), status = r.optString("status", "COMPLETED"),
                        model = r.optString("model"), usage = r.optJSONObject("usage")?.toString() ?: "{}", cost = r.optDouble("cost").takeIf { !it.isNaN() },
                        started = r.optLong("started"), finished = r.optLong("finished"))
                    runs.save(run)
                    val steps = r.optJSONArray("steps") ?: JSONArray()
                    (0 until steps.length()).forEach { k ->
                        val s = steps.getJSONObject(k)
                        runs.save(AgentRunStep(runId = run.id, type = s.optString("type", "TOOL"), name = s.optString("name"), status = s.optString("status", "DONE"),
                            input = s.optString("input"), output = s.optString("output"), started = s.optLong("started"), finished = s.optLong("finished")))
                    }
                }
            }
            chat
        } catch (e: Throwable) {
            extracted.values.forEach { runCatching { it.delete() } }
            throw e
        }
    }

    companion object {
        const val FORMAT = "flak-agent-workspace"
        const val SCHEMA = 1
        const val JSON_NAME = "workspace.json"
        const val MAX_ARCHIVE_BYTES = 512L * 1024 * 1024
        const val MAX_JSON_BYTES = 64 * 1024 * 1024

        /** Only artifacts/… and attachments/… with no way out of them are written to disk on import. */
        fun safeMediaPath(name: String): Boolean =
            (name.startsWith("artifacts/") || name.startsWith("attachments/")) && !name.contains("..") && !name.contains('\\') && name.count { it == '/' } == 1 && name.length < 200

        private fun InputStream.readBounded(max: Int, tooLarge: () -> String): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = read(buffer)
                if (n < 0) break
                require(out.size() + n <= max, tooLarge)
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }

        private val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
            .withZone(java.time.ZoneId.systemDefault())
        private fun time(t: Long) = if (t <= 0) "—" else stamp.format(java.time.Instant.ofEpochMilli(t))
        private fun clean(text: String) = SensitiveData.maskSecrets(HiddenBlocks.visible(text)).trim()
        private fun quote(text: String) = text.lines().joinToString("\n") { "> $it" }
        private fun mediaList(raw: String): List<Pair<String, String>> = runCatching { JSONArray(raw) }.getOrDefault(JSONArray()).let { a ->
            (0 until a.length()).map { a.getString(it) }.map { v -> v.substringBefore('|', "application/octet-stream") to v.substringAfter('|') }
        }
        private fun filesOf(m: Message): List<Pair<String, String>> = runCatching { JSONObject(m.meta.ifBlank { "{}" }).optJSONArray("files") }.getOrNull()?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { it.optString("name") to it.optString("path") }
        }.orEmpty()

        /** Pure rendering of a chat into the workspace (tested without a device). */
        fun render(chat: Conversation, agent: Agent?, agentJson: JSONObject?, messages: List<Message>, records: List<RunRecord>, memories: List<String>, now: Date, text: UiText): Snapshot {
            fun t(id: Int, vararg a: Any) = text.t(id, *a)
            val files = mutableListOf<WorkspaceFile>()
            val fileOf = mutableMapOf<String, String>()
            fun place(folder: String, path: String, name: String): String = fileOf.getOrPut(path) {
                val base = name.ifBlank { File(path).name }.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").takeLast(60)
                "$folder/${files.size + 1}-$base".also { files += WorkspaceFile(it, File(path)) }
            }
            val visible = messages.filter { it.role == "user" || it.role == "assistant" }
            val tools = messages.filter { it.role == "tool" }.mapNotNull { runCatching { JSONObject(it.text) }.getOrNull()?.let { j -> it to j } }
            val title = chat.title.ifBlank { agent?.name ?: t(R.string.ws_default_title) }

            val contextMd = buildString {
                append("# ").append(t(R.string.ws_title_context, title)).append("\n\n")
                append(t(R.string.ws_exported, BuildConfig.VERSION_NAME, stamp.format(now.toInstant()))).append("\n\n")
                if (agent != null) {
                    append("## ").append(t(R.string.ws_agent)).append("\n\n- ").append(t(R.string.ws_name)).append(": ").append(agent.name).append('\n')
                    if (agent.description.isNotBlank()) append("- ").append(t(R.string.ws_description)).append(": ").append(agent.description).append('\n')
                    if (agent.model.isNotBlank()) append("- ").append(t(R.string.ws_model)).append(": ").append(agent.model.substringAfter('|')).append('\n')
                    if (agent.tools.isNotBlank()) append("- ").append(t(R.string.ws_tools)).append(": ").append(agent.tools.split(',').joinToString(", ") { it.trim() }).append('\n')
                    val sections = AgentInstructions.compile(agent)
                    if (sections.isNotEmpty()) {
                        append("\n## ").append(t(R.string.ws_instructions)).append('\n')
                        sections.forEach { (t, v) -> append("\n### ").append(t).append("\n\n").append(SensitiveData.maskSecrets(v.trim())).append('\n') }
                    }
                }
                append("\n## ").append(t(R.string.ws_tasks)).append('\n')
                val asks = visible.filter { it.role == "user" }
                if (asks.isEmpty()) append("\n").append(t(R.string.ws_none)).append('\n')
                asks.forEachIndexed { i, m ->
                    append("\n### ").append(i + 1).append(". ").append(time(m.created)).append("\n\n").append(clean(m.text).ifBlank { t(R.string.ws_no_text) }).append('\n')
                    val attached = mediaList(m.images).map { (mime, p) -> place("attachments", p, File(p).name) to mime } + filesOf(m).map { (n, p) -> place("attachments", p, n) to "text/plain" }
                    if (attached.isNotEmpty()) append("\n").append(t(R.string.ws_attachments)).append(": ").append(attached.joinToString(", ") { "`${it.first}`" }).append('\n')
                }
                if (memories.isNotEmpty()) {
                    append("\n## ").append(t(R.string.ws_memory)).append("\n\n")
                    memories.forEach { append("- ").append(SensitiveData.maskSecrets(it)).append('\n') }
                }
            }

            val sources = linkedMapOf<String, String>()
            fun source(url: String, title: String) { if (url.startsWith("http")) sources.putIfAbsent(url, title) }
            visible.filter { it.role == "assistant" }.forEach { m ->
                runCatching { JSONObject(m.meta.ifBlank { "{}" }).optJSONArray("citations") }.getOrNull()?.let { a ->
                    (0 until a.length()).mapNotNull { a.optJSONObject(it) }.forEach { c -> source(c.optString("url"), c.optString("title")) }
                }
            }
            tools.forEach { (_, j) ->
                when (j.optString("tool")) {
                    "url_reader" -> runCatching { JSONObject(j.optString("arguments")).optString("url") }.getOrNull()?.let { u -> source(u, runCatching { JSONObject(j.optString("result")).optString("title") }.getOrNull().orEmpty()) }
                    "web_search" -> runCatching { JSONArray(j.optString("result")) }.getOrNull()?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.forEach { r -> source(r.optString("url"), r.optString("title")) } }
                }
            }

            val workMd = buildString {
                append("# ").append(t(R.string.ws_title_work_log, title)).append("\n\n")
                if (records.isEmpty()) append(t(R.string.ws_no_runs)).append('\n')
                records.forEachIndexed { i, (run, steps) ->
                    append("## ").append(t(R.string.ws_run, i + 1, run.status)).append("\n\n")
                    append("- ").append(t(R.string.ws_started, time(run.started), time(run.finished))).append('\n')
                    if (run.model.isNotBlank()) append("- ").append(t(R.string.ws_model)).append(": ").append(run.model).append('\n')
                    run.cost?.let { append("- ").append(t(R.string.ws_cost, "%.4f".format(Locale.ROOT, it))).append('\n') }
                    val request = visible.lastOrNull { it.role == "user" && it.created <= run.started }
                    if (request != null) append("\n**").append(t(R.string.ws_request)).append(":**\n\n").append(quote(clean(request.text).take(2000))).append('\n')
                    AgentRunStats.of(run, steps).plan?.let { append("\n**").append(t(R.string.ws_plan)).append(":**\n\n").append(AgentProgress.render(it)).append('\n') }
                    val work = steps.filter { it.type != "MODEL" && it.type != AgentProgress.PLAN_STEP }
                    if (work.isNotEmpty()) {
                        append("\n**").append(t(R.string.ws_steps)).append(":**\n")
                        work.forEachIndexed { k, s ->
                            append("\n").append(k + 1).append(". `").append(s.name).append("` — ").append(s.status).append('\n')
                            if (s.input.isNotBlank()) append("   - ").append(t(R.string.ws_input)).append(": `").append(SensitiveData.maskSecrets(s.input).take(500).replace('\n', ' ').replace('`', '\'')).append("`\n")
                            if (s.output.isNotBlank()) append("   - ").append(t(R.string.ws_output)).append(": ").append(SensitiveData.maskSecrets(s.output).take(1500).replace('\n', ' ')).append('\n')
                        }
                    }
                    visible.firstOrNull { it.id == run.messageId }?.let { a -> append("\n**").append(t(R.string.ws_answer)).append(":**\n\n").append(clean(a.text).ifBlank { t(R.string.ws_no_text) }).append('\n') }
                    append('\n')
                }
            }

            val finalAnswer = visible.lastOrNull { it.role == "assistant" && it.status == "Completed" && clean(it.text).isNotBlank() }
                ?: visible.lastOrNull { it.role == "assistant" && clean(it.text).isNotBlank() }
            val resultMd = buildString {
                append("# ").append(t(R.string.ws_title_result, title)).append("\n\n")
                if (finalAnswer == null) append(t(R.string.ws_no_result)).append('\n')
                else {
                    if (finalAnswer.status != "Completed") append("_").append(t(R.string.ws_unfinished, finalAnswer.status)).append("_\n\n")
                    append(clean(finalAnswer.text)).append('\n')
                    val made = mediaList(finalAnswer.images).map { (_, p) -> place("artifacts", p, File(p).name) }
                    if (made.isNotEmpty()) { append("\n## ").append(t(R.string.ws_created_files)).append("\n\n"); made.forEach { append("- `").append(it).append("`\n") } }
                }
            }
            // Images the agent made in earlier answers are artifacts too.
            visible.filter { it.role == "assistant" }.forEach { m -> mediaList(m.images).forEach { (_, p) -> place("artifacts", p, File(p).name) } }

            val sourcesMd = buildString {
                append("# ").append(t(R.string.ws_title_sources, title)).append("\n\n")
                if (sources.isEmpty()) append(t(R.string.ws_no_sources)).append('\n')
                sources.entries.forEachIndexed { i, (url, t) -> append(i + 1).append(". ").append(if (t.isNotBlank()) "[${t.replace("]", ")")}]($url)" else "<$url>").append('\n') }
            }

            val last = records.lastOrNull()
            val plan = last?.let { AgentRunStats.of(it.run, it.steps).plan }
            val agentWorkMd = buildString {
                append("# ").append(t(R.string.ws_title_state, title)).append("\n\n")
                append("- ").append(t(R.string.ws_status, last?.run?.status ?: t(R.string.ws_no_runs_status))).append('\n')
                append("- ").append(t(R.string.ws_runs, records.size, records.sumOf { r -> r.steps.count { it.type != "MODEL" && it.type != AgentProgress.PLAN_STEP } })).append('\n')
                records.mapNotNull { it.run.cost }.takeIf { it.isNotEmpty() }?.let { append("- ").append(t(R.string.ws_total_cost, "%.4f".format(Locale.ROOT, it.sum()))).append('\n') }
                if (plan != null) {
                    append("- ").append(t(R.string.ws_plan_progress, plan.count { it.status == "done" }, plan.size)).append("\n\n## ").append(t(R.string.ws_plan)).append("\n\n").append(AgentProgress.render(plan)).append('\n')
                }
                append("\n## ").append(t(R.string.ws_next_steps)).append("\n\n")
                val open = plan?.filter { it.status != "done" }.orEmpty()
                when {
                    open.isNotEmpty() -> open.forEach { append("- ").append(it.title).append('\n') }
                    last?.run?.status in AgentProgress.CONTINUED -> append("- ").append(t(R.string.ws_next_continue)).append('\n')
                    finalAnswer != null -> append("- ").append(t(R.string.ws_next_done)).append('\n')
                    else -> append("- ").append(t(R.string.ws_next_give_task)).append('\n')
                }
                append("\n## ").append(t(R.string.ws_continue_elsewhere)).append("\n\n").append(t(R.string.ws_continue_text)).append('\n')
            }

            fun mediaJson(raw: String) = JSONArray().apply { mediaList(raw).forEach { (mime, p) -> fileOf[p]?.let { put(JSONObject().put("mime", mime).put("file", it)) } } }
            val json = JSONObject()
                .put("format", FORMAT).put("schemaVersion", SCHEMA).put("exportedAt", now.time).put("app", BuildConfig.VERSION_NAME)
                .put("agent", agentJson?.let { JSONObject(SensitiveData.maskSecrets(it.toString())) } ?: JSONObject.NULL)
                .put("chat", JSONObject().put("title", title).put("created", chat.created))
                .put("messages", JSONArray().apply {
                    messages.filter { it.role in setOf("user", "assistant", "tool") }.forEach { m ->
                        put(JSONObject().put("id", m.id).put("role", m.role).put("text", if (m.role == "tool") SensitiveData.maskSecrets(m.text) else clean(m.text))
                            .put("status", m.status).put("created", m.created).put("model", m.model).put("images", mediaJson(m.images))
                            .put("files", JSONArray().apply { filesOf(m).forEach { (n, p) -> fileOf[p]?.let { put(JSONObject().put("name", n).put("file", it)) } } }))
                    }
                })
                .put("runs", JSONArray().apply {
                    records.forEach { (run, steps) ->
                        put(JSONObject().put("messageId", run.messageId).put("status", run.status).put("model", run.model)
                            .put("usage", runCatching { JSONObject(run.usage) }.getOrDefault(JSONObject())).put("cost", run.cost ?: JSONObject.NULL)
                            .put("started", run.started).put("finished", run.finished)
                            .put("steps", JSONArray().apply {
                                steps.forEach { s -> put(JSONObject().put("type", s.type).put("name", s.name).put("status", s.status)
                                    .put("input", SensitiveData.maskSecrets(s.input)).put("output", SensitiveData.maskSecrets(s.output)).put("started", s.started).put("finished", s.finished)) }
                            }))
                    }
                })
                .put("files", JSONArray().apply { files.forEach { put(it.path) } })
            return Snapshot(title, mapOf(Part.CONTEXT to contextMd, Part.WORK_LOG to workMd, Part.RESULT to resultMd, Part.SOURCES to sourcesMd, Part.AGENT_WORK to agentWorkMd), json, files)
        }
    }
}
