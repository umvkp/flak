package dev.flak.ai.domain.history

import dev.flak.ai.data.Conversation
import dev.flak.ai.data.ConversationType
import dev.flak.ai.data.Message
import dev.flak.ai.domain.HiddenBlocks
import org.json.JSONArray
import org.json.JSONObject

/**
 * HIST-01 (the user, 2026-10-26: Gemini 4 Argon and other models said the start of a chat was «beyond the horizon» and asked
 * him to copy his old messages back; a TXT of the whole chat was refused or came out partial).
 *
 * Four things, kept apart:
 * - the **archive** — every row of the chat in the database, whole, in order, with who wrote it and when ([entries]); nothing
 *   here ever trims it, and `/clear` only marks a boundary in it;
 * - the **working context** — what one request carries (`ContextAssembler`: the instructions, the summary, the newest
 *   turns that fit);
 * - **long-term memory** — facts kept across chats (`MemoryDao`, `ContinuityEngine`);
 * - the **search** over the archive ([search]; `message_fts` serves the global search of the drawer).
 *
 * A model reaches the archive through the `chat_history` tool and files it through `export_conversation`; the chat menu's
 * export renders the same [entries]. One reading of the rows for all three, so a file and a model see the same chat.
 */
object ConversationArchive {
    /** One message of the archive. [index] counts from 1 over the archive's entries in order. */
    data class Entry(
        val index: Int,
        val id: String,
        val role: String,
        val author: String,
        val created: Long,
        val text: String,
        val attachments: List<Attachment>,
        val status: String,
        val model: String,
        /** The `/clear` boundary: nothing before it was sent to a model after it. */
        val clear: Boolean,
    )

    data class Attachment(val kind: Kind, val name: String) {
        enum class Kind { IMAGE, FILE, VIDEO, VOICE }
    }

    /** Who the archive's speakers are: the user, and the chat's own assistant (a character's or an agent's name, else FlaK). */
    data class Names(val user: String, val assistant: String)

    /** Every row the user sees in the chat, in order: user and assistant messages and `/clear` marks (tool records are the replies' work, not messages). */
    fun entries(history: List<Message>, names: Names): List<Entry> {
        var n = 0
        // A reply being written right now (the one that reads or exports the archive) has nothing to tell yet.
        return history.filter { it.role == "user" || it.role == Message.CONTEXT_RESET || (it.role == "assistant" && !(it.status in IN_PROGRESS && it.text.isBlank())) }.map { m ->
            val meta = runCatching { JSONObject(m.meta.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            val author = when (m.role) {
                "user" -> names.user
                Message.CONTEXT_RESET -> ""
                else -> meta.optJSONObject(dev.flak.ai.domain.ROOM_SPEAKER_META)?.optString("name")?.takeIf { it.isNotBlank() }
                    ?: meta.optJSONObject(dev.flak.ai.domain.AS_AGENT_META)?.optString("name")?.takeIf { it.isNotBlank() }
                    ?: names.assistant
            }
            Entry(++n, m.id, m.role, author, m.created, if (m.role == "assistant") HiddenBlocks.visible(m.text) else m.text,
                attachments(m, meta), m.status, m.model, m.role == Message.CONTEXT_RESET)
        }
    }

    private val IN_PROGRESS = setOf("Connecting", "Preparing", "Streaming", "ToolCall", "Thinking")

    private fun attachments(m: Message, meta: JSONObject): List<Attachment> = buildList {
        runCatching { JSONArray(m.images.ifBlank { "[]" }) }.getOrNull()?.let { a ->
            for (i in 0 until a.length()) add(Attachment(Attachment.Kind.IMAGE, java.io.File(a.optString(i).substringAfter('|')).name))
        }
        meta.optJSONArray("files")?.let { a ->
            for (i in 0 until a.length()) when (val f = a.opt(i)) {
                is JSONObject -> add(Attachment(Attachment.Kind.FILE, f.optString("name")))
                is String -> add(Attachment(Attachment.Kind.FILE, f))
            }
        }
        meta.optJSONArray("videos")?.let { a -> for (i in 0 until a.length()) add(Attachment(Attachment.Kind.VIDEO, java.io.File(a.optJSONObject(i)?.optString("path").orEmpty()).name)) }
        if (m.audio.length > 2 && runCatching { JSONObject(m.audio).length() > 0 }.getOrDefault(false)) add(Attachment(Attachment.Kind.VOICE, ""))
    }

    /** The chat's own assistant name: a character's or an agent's, else «FlaK». */
    fun assistantName(conversation: Conversation, characterName: String?, agentName: String?): String = when (conversation.kind) {
        ConversationType.CHARACTER -> characterName?.takeIf { it.isNotBlank() } ?: "FlaK"
        ConversationType.AGENT -> agentName?.takeIf { it.isNotBlank() } ?: "FlaK"
        else -> "FlaK"
    }

    // --- the chat_history tool ---------------------------------------------------------------------------------------

    /** Characters of message text one read returns at most; a longer read goes on with `from`. */
    const val READ_CHARS = 24_000

    /** One message is returned in parts of this size; `offset` reads on. */
    const val MESSAGE_CHARS = 8_000

    const val MAX_READ = 60

    fun overview(entries: List<Entry>, title: String): JSONObject {
        val messages = entries.filterNot { it.clear }
        return JSONObject().put("title", title).put("messages", messages.size)
            .put("first_index", messages.firstOrNull()?.index ?: 0).put("last_index", messages.lastOrNull()?.index ?: 0)
            .put("first_at", messages.firstOrNull()?.created?.let(::time) ?: "").put("last_at", messages.lastOrNull()?.created?.let(::time) ?: "")
            .put("user_messages", messages.count { it.role == "user" }).put("assistant_messages", messages.count { it.role == "assistant" })
            .put("characters", messages.sumOf { it.text.length })
            .put("clears", JSONArray(entries.filter { it.clear }.map { JSONObject().put("index", it.index).put("at", time(it.created)) }))
            .put("note", "Every message of this chat is kept on the device. Read them with action=read (from, count) or find them with action=search; the request itself carries only the newest turns and a summary.")
    }

    /** Messages [from] (1-based) on, up to [count] and [READ_CHARS] characters; [offset] reads one long message on. */
    fun read(entries: List<Entry>, from: Int, count: Int, offset: Int = 0): JSONObject {
        val start = from.coerceAtLeast(1)
        val wanted = entries.filter { it.index >= start }.take(count.coerceIn(1, MAX_READ))
        val out = JSONArray()
        var budget = READ_CHARS
        var next: Int? = null
        var continueAt: JSONObject? = null
        for ((i, e) in wanted.withIndex()) {
            val skip = if (i == 0) offset.coerceIn(0, e.text.length) else 0
            val rest = e.text.length - skip
            val take = minOf(rest, MESSAGE_CHARS, budget)
            if (take <= 0 && rest > 0) { next = e.index; break }
            out.put(json(e, e.text.substring(skip, skip + take)).apply { if (skip > 0) put("offset", skip) })
            budget -= take
            if (take < rest) {
                continueAt = JSONObject().put("from", e.index).put("offset", skip + take).put("characters_total", e.text.length)
                break
            }
            if (budget <= 0 && i + 1 < wanted.size) { next = wanted[i + 1].index; break }
        }
        if (next == null && continueAt == null) entries.firstOrNull { it.index > (wanted.lastOrNull()?.index ?: Int.MAX_VALUE) }?.let { next = it.index }
        return JSONObject().put("messages", out).put("total", entries.count { !it.clear }).apply {
            continueAt?.let { put("message_continues", it) }
            val after = next
            if (after != null) put("next_from", after) else if (continueAt == null) put("end_of_chat", true)
        }
    }

    /**
     * Messages that contain every word of [query] (case-insensitive; a Cyrillic word matches its other case endings: the
     * first letters but the last two of a word of five or more), oldest first, each with a snippet around the first hit.
     */
    fun search(entries: List<Entry>, query: String, limit: Int, author: String? = null): JSONObject {
        val terms = WORD.findAll(query.lowercase()).map { it.value }.filter { it.length >= 2 }.toList()
        require(terms.isNotEmpty()) { "query has no words" }
        val hits = entries.filter { e ->
            !e.clear && (author == null || e.role == author || e.author.equals(author, true)) &&
                e.text.lowercase().let { t -> val words = WORD.findAll(t).map { it.value }.toList(); terms.all { term -> t.contains(term) || words.any { sameWord(term, it) } } }
        }
        return JSONObject().put("query", query).put("matches", hits.size)
            .put("results", JSONArray(hits.take(limit.coerceIn(1, 50)).map { e ->
                val lower = e.text.lowercase()
                val at = lower.indexOf(terms.first()).takeIf { it >= 0 }
                    ?: WORD.findAll(lower).firstOrNull { sameWord(terms.first(), it.value) }?.range?.first ?: 0
                val from = (at - 160).coerceAtLeast(0)
                val to = (at + 340).coerceAtMost(e.text.length)
                json(e, (if (from > 0) "…" else "") + e.text.substring(from, to) + (if (to < e.text.length) "…" else "")).put("characters_total", e.text.length)
            }))
            .apply { if (hits.size > limit) put("more", hits.size - limit) }
    }

    private val WORD = Regex("[\\p{L}\\p{N}'’]+")

    /**
     * One word in another form: «останнього» — «останнє», «пароля» — «пароль», «London» — «London». A common beginning of at
     * least four letters that leaves each word no more than four letters of ending; «мама» — «мамонта» is another word.
     */
    internal fun sameWord(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.length < 4 || b.length < 4) return false
        val common = a.zip(b).takeWhile { (x, y) -> x == y || (x in STEM_VOWELS && y in STEM_VOWELS) }.size
        return common >= 4 && a.length - common <= 4 && b.length - common <= 4 && common * 2 > maxOf(a.length, b.length)
    }

    private const val STEM_VOWELS = "іоеєї"

    private fun json(e: Entry, text: String) = JSONObject().put("index", e.index).put("id", e.id).put("author", e.author.ifBlank { "—" })
        .put("role", if (e.clear) "context_cleared" else e.role).put("at", time(e.created)).put("text", text).apply {
            if (e.attachments.isNotEmpty()) put("attachments", JSONArray(e.attachments.map { "${it.kind.name.lowercase()}${if (it.name.isNotBlank()) ": ${it.name}" else ""}" }))
            if (e.role == "assistant" && e.status != "Completed") put("status", e.status)
        }

    fun time(at: Long): String = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
}
