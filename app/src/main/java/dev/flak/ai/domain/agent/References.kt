package dev.flak.ai.domain.agent

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.AgentReference
import dev.flak.ai.data.AgentReferenceDao
import dev.flak.ai.data.uid
import dev.flak.ai.domain.MAX_ATTACHMENT_FILE_BYTES
import dev.flak.ai.domain.OfficeDocumentParser
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * An Agent's own attached context files: core instructions, biography/canon, memory, domain
 * knowledge… as several separate text sources, each independently enabled/disabled/removable and
 * tagged with a [dev.flak.ai.data.ContextFileRole]. Mirrors [dev.flak.ai.domain.character.CharacterReferenceStore]'s
 * document handling (same size limit, same rejection messages, same parser stack) — Agents just
 * have no Character row to key a [dev.flak.ai.data.CharacterReference] off, so they get their own
 * small table with the same shape for documents.
 */
@Singleton
class AgentReferenceStore
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val dao: AgentReferenceDao,
) {
    class Rejected(message: String) : IllegalArgumentException(message)

    suspend fun add(agentId: String, name: String, bytes: ByteArray, declaredMime: String?, docRole: String = "", replacing: AgentReference? = null): AgentReference =
        withContext(Dispatchers.IO) {
            if (bytes.size > MAX_BYTES) throw Rejected("Файл «$name» завеликий: ${bytes.size / 1024 / 1024} МБ (максимум ${MAX_BYTES / 1024 / 1024} МБ)")
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext !in TEXT_EXTENSIONS && ext != "pdf" && declaredMime !in DOCUMENT_TYPES && !(declaredMime?.startsWith("text/") == true))
                throw Rejected("Формат «${name.substringAfterLast('.', name)}» не підтримується. Додайте TXT, MD або PDF.")
            val docMime = when {
                ext == "pdf" || declaredMime == "application/pdf" -> "application/pdf"
                ext == "md" || ext == "markdown" || declaredMime == "text/markdown" -> "text/markdown"
                else -> "text/plain"
            }
            val text =
                try {
                    OfficeDocumentParser(context).parse(if (docMime == "application/pdf" && ext != "pdf") "$name.pdf" else name, bytes)
                } catch (e: IllegalArgumentException) {
                    throw Rejected(
                        when {
                            e.message.orEmpty().contains("Android 15") -> "Читання тексту з PDF потребує Android 15 або новішого."
                            e.message.orEmpty().contains("no text layer") -> "У PDF «$name» немає текстового шару (скановані сторінки не розпізнаються)."
                            else -> "Не вдалося прочитати «$name»: ${e.message}"
                        }
                    )
                }
            if (text.isBlank()) throw Rejected("Файл «$name» порожній")
            // The extracted text is what the model reads; the original bytes are not kept.
            val path = File(dir(), "${uid()}.txt").apply { writeText(text) }.absolutePath
            val existing = dao.references(agentId)
            val next =
                if (replacing != null) replacing.copy(path = path, mime = docMime, name = name, size = bytes.size.toLong(), docRole = docRole.ifBlank { replacing.docRole })
                else AgentReference(agentId = agentId, path = path, mime = docMime, name = name, size = bytes.size.toLong(), docRole = docRole, sortOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1)
            dao.save(next)
            if (replacing != null && replacing.path != path) File(replacing.path).delete()
            next
        }

    /** Enabled/disabled, notes, role of one file. */
    suspend fun update(ref: AgentReference) = dao.save(ref)

    suspend fun move(ref: AgentReference, delta: Int) {
        val list = dao.references(ref.agentId).toMutableList()
        val from = list.indexOfFirst { it.id == ref.id }
        val to = (from + delta).coerceIn(0, list.lastIndex)
        if (from < 0 || from == to) return
        list.add(to, list.removeAt(from))
        list.forEachIndexed { i, r -> if (r.sortOrder != i) dao.save(r.copy(sortOrder = i)) }
    }

    suspend fun remove(ref: AgentReference) =
        withContext(Dispatchers.IO) {
            dao.delete(ref)
            File(ref.path).delete()
        }

    suspend fun preview(ref: AgentReference, chars: Int = 160): String =
        withContext(Dispatchers.IO) { runCatching { File(ref.path).bufferedReader().use { r -> CharArray(chars).let { b -> String(b, 0, r.read(b).coerceAtLeast(0)) } } }.getOrDefault("").replace(Regex("\\s+"), " ").trim() }

    private fun dir() = File(context.filesDir, "media").apply { mkdirs() }

    companion object {
        const val MAX_BYTES = MAX_ATTACHMENT_FILE_BYTES
        val TEXT_EXTENSIONS = setOf("txt", "md", "markdown")
        val DOCUMENT_TYPES = setOf("text/plain", "text/markdown", "application/pdf")
        /** Upper bound of reference text given to the model per turn, same shape as the Character equivalent. */
        const val MAX_CONTEXT_CHARS = 60_000

        fun typeLabel(ref: AgentReference) =
            when (ref.mime) {
                "application/pdf" -> "PDF"
                "text/markdown" -> "MD"
                else -> "TXT"
            }
    }
}
