package dev.flak.ai.domain.files

import dev.flak.ai.domain.ToolSpec
import dev.flak.ai.domain.history.ArchiveExport
import dev.flak.ai.domain.history.ConversationArchive
import dev.flak.ai.domain.history.ConversationFiles
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * The tools every chat's model gets for its own chat and its files (HIST-01, FILE-01): the whole history read in parts or
 * searched, the chat exported as a file, a file of any supported format made from what the model writes. Their results
 * that name a `file` become a card on the reply (ChatEngine), and only what the tool returned is a file: a model's words
 * «here is your file» make none.
 */
object FileTools {
    const val HISTORY = "chat_history"
    const val EXPORT = "export_conversation"
    const val CREATE = "create_file"

    val NAMES = setOf(HISTORY, EXPORT, CREATE)

    /** Tools whose result may carry a made file for the reply's card. */
    val MAKES_FILES = setOf(EXPORT, CREATE)

    private val formats = FileFormat.entries.joinToString { it.extension }

    val specs: List<ToolSpec> = listOf(
        ToolSpec(HISTORY,
            "Read this whole chat from its first message, kept on the device: index, author, time, text, attachments. The request carries only the newest turns and a summary: " +
                "for anything earlier (quote, recount, analyse, check the whole chat) read it here, never say it is out of reach or ask the user to paste it. " +
                "overview: counts, first and last index and time; read: from `from` (1 = the first), up to `count` (1–${ConversationArchive.MAX_READ}); prefer `search` or a larger `count` (40–${ConversationArchive.MAX_READ}) in 1–3 calls rather than many small sequential reads; the result gives next_from and, inside one long message, message_continues with its offset; " +
                "search: messages with every word of `query`, oldest first, with snippets. Read a long chat part by part to the end.",
            JSONObject("""{"type":"object","properties":{
              "action":{"type":"string","enum":["overview","read","search"]},
              "from":{"type":"integer","description":"read: index of the first message, 1 = the start"},
              "count":{"type":"integer","description":"read: how many messages, default 30"},
              "offset":{"type":"integer","description":"read: character offset inside the first message, from message_continues"},
              "query":{"type":"string","description":"search: words to find"},
              "author":{"type":"string","description":"search: user or assistant"},
              "limit":{"type":"integer","description":"search: results to return, 1–50, default 20"}},"required":["action"]}""")),
        ToolSpec(EXPORT,
            "Save this whole chat as a real file the user gets in the chat (open, save, share): every message from the first, with authors and times, attachments named. " +
                "Use it when the user asks for the conversation as a file (TXT, Markdown, JSON) — never paste the chat as text instead and never say a file was made unless this tool returned it. Formats: txt, md, json.",
            JSONObject("""{"type":"object","properties":{"format":{"type":"string","enum":["txt","md","json"]}},"required":["format"]}""")),
        ToolSpec(CREATE,
            "Make a real file the user gets in the chat as an attachment (open, save, share). Use ONLY when the user explicitly asks to create, generate, or save a file/document; NEVER call proactively or during ordinary conversation or reactions to photos. Formats: $formats. " +
                "Documents (docx, pdf, rtf, html, md, txt): give `content` as Markdown — headings, lists, tables, **bold**, code — it is laid out in the format. " +
                "Tables (xlsx, csv, tsv): give `sheets` = [{name, rows: [[cell, …], …]}]; a cell is a string (always text: «00123», «=x» stay text), a number, true/false, {\"date\":\"2026-10-26\"} or {\"formula\":\"SUM(B2:B4)\"} (formulas are calculated when the file is opened); or a Markdown table in `content`. " +
                "json/xml/yaml: `content` is the file's exact text (JSON must be strict). DOC, XLS and PPTX cannot be made: offer DOCX or XLSX. " +
                "Never claim a file was created unless this tool returned it.",
            JSONObject("""{"type":"object","properties":{
              "format":{"type":"string","description":"$formats"},
              "file_name":{"type":"string","description":"name for the file, without a path"},
              "title":{"type":"string","description":"document title"},
              "content":{"type":"string"},
              "sheets":{"type":"array","items":{"type":"object","properties":{"name":{"type":"string"},"rows":{"type":"array","items":{"type":"array","items":{"anyOf":[{"type":"string"},{"type":"number"},{"type":"boolean"},{"type":"object"}]}}}}}}},
              "required":["format"]}""")),
    )

    fun history(archive: ConversationFiles.Archive, a: JSONObject): String = when (a.optString("action").ifBlank { "overview" }) {
        "read" -> ConversationArchive.read(archive.entries, a.optInt("from", 1), a.optInt("count", 30), a.optInt("offset", 0))
        "search" -> ConversationArchive.search(archive.entries, a.optString("query"), a.optInt("limit", 20), a.optString("author").ifBlank { null })
        else -> ConversationArchive.overview(archive.entries, archive.title)
    }.toString()

    suspend fun export(files: ConversationFiles, conversationId: String, a: JSONObject): String {
        val format = FileFormat.of(a.optString("format").ifBlank { "txt" })?.takeIf { it in ArchiveExport.FORMATS }
            ?: throw IllegalArgumentException("A chat is exported as txt, md or json")
        val (artifact, messages) = files.export(conversationId, format)
        return JSONObject().put("status", "created").put("file", artifact.toJson()).put("messages_exported", messages)
            .put("note", "The file is attached to your reply as a card; tell the user it is there and how many messages it holds.").toString()
    }

    fun create(filesDir: File, a: JSONObject, rawArguments: String): String {
        val requested = a.optString("format").trim().trimStart('.').lowercase()
        val format = FileFormat.of(requested) ?: throw (if (requested in FileFormat.UNSUPPORTED) UnsupportedFormat(requested, FileFormat.UNSUPPORTED[requested])
            else IllegalArgumentException("Unknown format «$requested». Supported: $formats"))
        val title = a.optString("title").ifBlank { a.optString("file_name").substringBeforeLast('.') }.ifBlank { "FlaK" }
        val sheets = if (a.has("sheets")) Sheets.of(strictArguments(rawArguments)["sheets"]) else null
        val content = a.optString("content")
        require(content.isNotBlank() || sheets != null) { "Give content (or sheets for a table)" }
        val bytes = FileArtifacts.render(format, title, content, sheets)
        val name = FileNames.of(a.optString("file_name").ifBlank { title }, format.extension, "FlaK")
        val artifact = FileArtifacts.store(filesDir, name, format.mime, bytes)
        return JSONObject().put("status", "created").put("file", artifact.toJson())
            .put("note", "The file is attached to your reply as a card.").apply {
                if (format == FileFormat.XLSX && sheets?.any { s -> s.rows.any { r -> r.any { it is Cell.Formula } } } == true)
                    put("formulas", "stored as formulas; their values are calculated when the file is opened in a spreadsheet app")
            }.toString()
    }

    /** The arguments read strictly, so a sheet's numbers keep their digits; a lenient model's arguments still read through org.json. */
    private fun strictArguments(raw: String): Map<*, *> = runCatching { StrictJson.parse(raw) as Map<*, *> }.getOrElse { fromOrgJson(JSONObject(raw)) as Map<*, *> }

    private fun fromOrgJson(v: Any?): Any = when (v) {
        is JSONObject -> v.keys().asSequence().associateWith { fromOrgJson(v.opt(it)) }
        is JSONArray -> (0 until v.length()).map { fromOrgJson(v.opt(it)) }
        is Number -> StrictJson.Num(v.toString())
        null, JSONObject.NULL -> StrictJson.Null
        else -> v
    }

    private val EXPLICIT_FILE_REQUEST_RX = Regex(
        "(?iu)(?<![\\p{L}])(" +
            "файл\\p{L}*|документ\\p{L}*|таблиц\\p{L}*|звіт\\p{L}*|чек\\s+файлом|архів\\p{L}*|резюме\\s+в|" +
            "(?:створ\\p{L}*|зроб\\p{L}*|збереж\\p{L}*|надішл\\p{L}*|скин\\p{L}*|експорт\\p{L}*|вивантаж\\p{L}*)\\s+(?:[^.!?\\n]{0,24}\\s+)?(?:файл|документ|таблиц|чек\\s+файлом|звіт|пдф|ворд|ексель|pdf|txt|csv|xlsx|docx|json|md|html|rtf|xml|yaml)|" +
            "созда\\p{L}*\\s+файл|сдела\\p{L}*\\s+файл|сохран\\p{L}*\\s+(?:в\\s+)?файл|экспорт\\p{L}*|" +
            "(?:create|make|generate|save|export|write|send)\\s+(?:[^.!?\\n]{0,20}\\s+)?(?:a\\s+|as\\s+|to\\s+)?(?:file|document|spreadsheet|report|receipt)\\b|" +
            "\\b(?:pdf|txt|csv|xlsx|docx|json|markdown|rtf|yaml)\\b" +
            ")(?![\\p{L}])|\\.(?:pdf|txt|md|csv|xlsx|docx|json|html|rtf|xml|yaml)\\b"
    )

    /** True when the user's latest message explicitly asks to create, save, or export a file/document. */
    fun explicitlyRequested(userText: String): Boolean = userText.isNotBlank() && EXPLICIT_FILE_REQUEST_RX.containsMatchIn(userText)

    /** What the model is told of a made file: its name, type and size — never a path on the device. */
    fun forModel(result: String): String = runCatching {
        val o = JSONObject(result)
        o.optJSONObject("file")?.let { f -> o.put("file", JSONObject().put("name", f.optString("name")).put("mime", f.optString("mime")).put("size", f.optLong("size"))) }
        o.toString()
    }.getOrDefault(result)
}
