package dev.flak.ai.domain

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Xml
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream
import org.xmlpull.v1.XmlPullParser

/**
 * Canonical cap for ONE attached/imported file anywhere FlaK reads a user-picked file off local
 * storage: chat attachments, Character/Agent reference files, project (Deep Research) file
 * ingestion, instruction-file import, and the file-picker device action. Provider-specific payload
 * limits (e.g. [dev.flak.ai.network.ImageInput.MAX_BYTES], which decides re-encoding, not whether a
 * file can be picked at all) are separate and unaffected by this constant.
 */
const val MAX_ATTACHMENT_FILE_BYTES = 100 * 1024 * 1024

/**
 * Streams into [target] without holding the file in memory; over [limit] bytes the partial copy is
 * removed and an [IllegalArgumentException] is thrown, as [readBounded] does.
 */
fun InputStream.copyBounded(target: java.io.File, limit: Long) {
    var total = 0L
    try {
        target.outputStream().use { out ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = read(buffer)
                if (count < 0) break
                total += count
                require(total <= limit) { "File exceeds $limit bytes" }
                out.write(buffer, 0, count)
            }
        }
    } catch (e: Throwable) {
        target.delete()
        throw e
    }
}

fun InputStream.readBounded(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(out.size() + count <= limit) { "File exceeds $limit bytes" }
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

class OfficeDocumentParser(private val context: Context) : DocumentParser {
    override fun parse(name: String, bytes: ByteArray): String =
        when (kindOf(name, bytes)) {
            "pdf" -> {
                if (Build.VERSION.SDK_INT < 35)
                    throw IllegalArgumentException(
                        "PDF text extraction requires Android 15 or newer"
                    )
                val file = File.createTempFile("document-", ".pdf", context.cacheDir)
                try {
                    file.writeBytes(bytes)
                    PdfRenderer(
                            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                        )
                        .use { pdf ->
                            buildString {
                                for (i in 0 until pdf.pageCount) pdf.openPage(i).use { page ->
                                    page.textContents.forEach { appendLine(it.text) }
                                }
                            }
                        }
                        .also {
                            require(it.isNotBlank()) { "PDF has no text layer; OCR is required" }
                        }
                } finally {
                    file.delete()
                }
            }
            "docx",
            "xlsx",
            "pptx" ->
                ZipInputStream(bytes.inputStream()).use { zip ->
                    buildString {
                            var total = 0
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                if (
                                    entry.name == "word/document.xml" ||
                                        entry.name == "xl/sharedStrings.xml" ||
                                        entry.name.matches(Regex("ppt/slides/slide[0-9]+\\.xml"))
                                ) {
                                    val data = zip.readBounded(10 * 1024 * 1024)
                                    total += data.size
                                    require(total <= 20 * 1024 * 1024)
                                    val parser = Xml.newPullParser()
                                    parser.setInput(data.inputStream(), "UTF-8")
                                    var event = parser.eventType
                                    while (event != XmlPullParser.END_DOCUMENT) {
                                        if (event == XmlPullParser.TEXT)
                                            append(parser.text).append(' ')
                                        if (
                                            event == XmlPullParser.END_TAG &&
                                                parser.name in listOf("p", "si")
                                        )
                                            appendLine()
                                        event = parser.next()
                                    }
                                }
                                zip.closeEntry()
                            }
                        }
                        .also { require(it.isNotBlank()) { "Document contains no supported text" } }
                }
            else -> TextDocumentParser().parse(name, bytes)
        }
}

/**
 * The document's kind: its extension, or — for a name without one (shared from another app, a
 * download without it) — its content: «%PDF», or an Office ZIP by the part it holds.
 */
internal fun kindOf(name: String, bytes: ByteArray): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    if (ext.isNotBlank() && ext.length <= 5 && ext != name.lowercase()) return ext
    if (bytes.size >= 4 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "%PDF") return "pdf"
    if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())
        runCatching {
            ZipInputStream(bytes.inputStream()).use { zip ->
                var scanned = 0
                while (scanned++ < 200) {
                    val entry = zip.nextEntry ?: break
                    when {
                        entry.name.startsWith("word/") -> return "docx"
                        entry.name.startsWith("xl/") -> return "xlsx"
                        entry.name.startsWith("ppt/") -> return "pptx"
                    }
                }
            }
        }
    return ext
}
