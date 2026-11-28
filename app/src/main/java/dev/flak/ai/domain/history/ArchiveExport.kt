package dev.flak.ai.domain.history

import dev.flak.ai.domain.files.FileFormat
import org.json.JSONArray
import org.json.JSONObject

/**
 * The whole chat as a file (HIST-02): every entry of [ConversationArchive.entries] — never only what the screen or a
 * request held — with its author, its time and its attachments named. [render] counts what it wrote and fails rather than
 * hand over a file with fewer messages than the archive.
 */
object ArchiveExport {
    /** The words a file is written with, in the app's language. */
    data class Labels(
        val exported: String,
        val messages: String,
        val cleared: String,
        val image: String,
        val file: String,
        val video: String,
        val voice: String,
        val noReply: String,
    )

    val FORMATS = setOf(FileFormat.TXT, FileFormat.MD, FileFormat.JSON)

    data class Result(val text: String, val messages: Int)

    fun render(format: FileFormat, title: String, entries: List<ConversationArchive.Entry>, labels: Labels, now: Long = System.currentTimeMillis()): Result {
        require(format in FORMATS) { "A chat is exported as ${FORMATS.joinToString { it.extension }}" }
        val messages = entries.count { !it.clear }
        var written = 0
        val text = when (format) {
            FileFormat.JSON -> JSONObject().put("format", "FlaK conversation").put("version", 2).put("title", title)
                .put("exported", java.time.Instant.ofEpochMilli(now).toString()).put("message_count", messages)
                .put("messages", JSONArray(entries.map { e ->
                    if (!e.clear) written++
                    JSONObject().put("index", e.index).put("id", e.id).put("role", if (e.clear) "context_cleared" else e.role).put("author", e.author)
                        .put("created", java.time.Instant.ofEpochMilli(e.created).toString()).put("text", e.text).put("status", e.status)
                        .apply {
                            if (e.model.isNotBlank()) put("model", e.model)
                            if (e.attachments.isNotEmpty()) put("attachments", JSONArray(e.attachments.map { a -> JSONObject().put("kind", a.kind.name.lowercase()).put("name", a.name) }))
                        }
                }))
                .toString(2) + "\n"
            FileFormat.MD -> buildString {
                append("# ").append(title.replace("\n", " ")).append("\n\n")
                append("_").append(labels.exported).append(" · ").append(ConversationArchive.time(now)).append(" · ").append(labels.messages).append(": ").append(messages).append("_\n\n")
                entries.forEach { e ->
                    if (e.clear) { append("---\n\n_").append(labels.cleared).append(" · ").append(ConversationArchive.time(e.created)).append("_\n\n"); return@forEach }
                    written++
                    append("### ").append(e.author).append(" · ").append(ConversationArchive.time(e.created)).append("\n\n")
                    append(body(e, labels)).append("\n\n")
                    attachmentLine(e, labels)?.let { append("_").append(it).append("_\n\n") }
                }
            }
            else -> buildString {
                append(title.replace("\n", " ")).append('\n')
                append(labels.exported).append(" · ").append(ConversationArchive.time(now)).append(" · ").append(labels.messages).append(": ").append(messages).append("\n\n")
                entries.forEach { e ->
                    if (e.clear) { append("— ").append(labels.cleared).append(" · ").append(ConversationArchive.time(e.created)).append(" —\n\n"); return@forEach }
                    written++
                    append('[').append(ConversationArchive.time(e.created)).append("] ").append(e.author).append(":\n")
                    append(body(e, labels)).append('\n')
                    attachmentLine(e, labels)?.let { append('[').append(it).append("]\n") }
                    append('\n')
                }
            }
        }
        // Never a file that silently lost messages.
        check(written == messages) { "Exported $written of $messages messages" }
        return Result(text, messages)
    }

    private fun body(e: ConversationArchive.Entry, labels: Labels) =
        e.text.ifBlank { if (e.role == "assistant" && e.attachments.isEmpty()) "(${labels.noReply})" else "" }.replace("\r\n", "\n")

    private fun attachmentLine(e: ConversationArchive.Entry, labels: Labels): String? = e.attachments.takeIf { it.isNotEmpty() }?.joinToString("; ") { a ->
        val kind = when (a.kind) {
            ConversationArchive.Attachment.Kind.IMAGE -> labels.image
            ConversationArchive.Attachment.Kind.FILE -> labels.file
            ConversationArchive.Attachment.Kind.VIDEO -> labels.video
            ConversationArchive.Attachment.Kind.VOICE -> labels.voice
        }
        if (a.name.isBlank()) kind else "$kind: ${a.name}"
    }
}
