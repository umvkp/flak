package dev.flak.ai.domain

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.*
import dev.flak.ai.network.ProviderClient
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

/** Paragraph-aware chunking with overlap so retrieval keeps local context. */
class Chunker(private val size: Int = 4000, private val overlap: Int = 400) {
    fun chunks(text: String): List<String> {
        val clean = text.replace("\r\n", "\n").trim()
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= size) return listOf(clean)
        val out = mutableListOf<String>()
        var start = 0
        while (start < clean.length) {
            var end = (start + size).coerceAtMost(clean.length)
            if (end < clean.length) {
                val window = clean.substring(start, end)
                val cut =
                    listOf(window.lastIndexOf("\n\n"), window.lastIndexOf('\n'), window.lastIndexOf(". "), window.lastIndexOf(' '))
                        .firstOrNull { it > size / 2 }
                if (cut != null) end = start + cut + 1
            }
            out += clean.substring(start, end).trim()
            if (end >= clean.length) break
            start = (end - overlap).coerceAtLeast(start + 1)
        }
        return out.filter { it.isNotBlank() }
    }

    /**
     * The same parts as [chunks], read from [reader] a block at a time (FILE-01): a file of hundreds of megabytes is never one
     * string in memory. «\r» is dropped as it is read («\r\n» → «\n»).
     */
    suspend fun stream(reader: java.io.Reader, emit: suspend (String) -> Unit) {
        val buffer = StringBuilder()
        val block = CharArray(64 * 1024)
        var eof = false
        var started = false
        while (true) {
            // Enough after the window to know it is not the end, or the whole rest of the file.
            while (!eof && buffer.length <= size) {
                val n = reader.read(block)
                if (n < 0) eof = true
                else for (k in 0 until n) if (block[k] != '\r') buffer.append(block[k])
                // What [chunks] trims at the start of the text.
                if (!started) { val lead = buffer.indexOfFirst { !it.isWhitespace() }; if (lead < 0) buffer.setLength(0) else { buffer.delete(0, lead); started = true } }
            }
            if (eof) { val end = buffer.indexOfLast { !it.isWhitespace() }; buffer.setLength(end + 1) }
            if (buffer.isEmpty()) return
            var end = size.coerceAtMost(buffer.length)
            val more = end < buffer.length
            if (more) {
                val window = buffer.substring(0, end)
                val cut = listOf(window.lastIndexOf("\n\n"), window.lastIndexOf('\n'), window.lastIndexOf(". "), window.lastIndexOf(' '))
                    .firstOrNull { it > size / 2 }
                if (cut != null) end = cut + 1
            }
            buffer.substring(0, end).trim().takeIf { it.isNotBlank() }?.let { emit(it) }
            if (!more) return
            buffer.delete(0, (end - overlap).coerceAtLeast(1))
        }
    }
}

fun encodeVector(v: FloatArray): String {
    val buffer = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    v.forEach(buffer::putFloat)
    return java.util.Base64.getEncoder().encodeToString(buffer.array())
}

fun decodeVector(s: String): FloatArray {
    val bytes = java.util.Base64.getDecoder().decode(s)
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    return FloatArray(bytes.size / 4) { buffer.getFloat() }
}

fun cosine(a: FloatArray, b: FloatArray): Float {
    if (a.size != b.size || a.isEmpty()) return 0f
    var dot = 0f
    var na = 0f
    var nb = 0f
    for (i in a.indices) {
        dot += a[i] * b[i]
        na += a[i] * a[i]
        nb += b[i] * b[i]
    }
    return if (na == 0f || nb == 0f) 0f else dot / (sqrt(na) * sqrt(nb))
}

/**
 * Retrieval over a project's files. Always uses FTS; adds semantic ranking when an embedding
 * model is selected and chunks were embedded with it. Embeddings are never required.
 */
@Singleton
class Retriever
@Inject
constructor(private val dao: LumaDao, private val models: ModelRepository, private val client: ProviderClient) {
    suspend fun retrieve(query: String, projectId: String, limit: Int = 8): List<Document> {
        // A turn with no topic word («ok, дякую») retrieves nothing: its one- and two-letter words
        // and common words matched nearly every file, and up to [limit] chunks rode along each turn.
        val words = KnowledgeTerms.of(query)
        if (words.isEmpty()) return emptyList()
        val terms = words.map { "\"$it\"" }
        // Parts with every word first, then those with some (FILE-01): «A OR B OR C» alone came back in no order, and over thousands
        // of parts a part with two of three words stood before the one the query named.
        val all = if (terms.size > 1) dao.retrieve(terms.joinToString(" "), projectId, limit) else emptyList()
        val lexical = (all + dao.retrieve(terms.joinToString(" OR "), projectId, limit)).distinctBy { it.documentId }.take(limit)
            .map { Document(it.documentId, it.projectId, it.name, it.text) }
        val semantic =
            runCatching {
                    val (provider, model) = models.selected(ModelSlot.EMBEDDING) ?: return@runCatching emptyList()
                    val candidates = dao.embeddedDocuments(projectId, model.id)
                    if (candidates.isEmpty() || query.isBlank()) return@runCatching emptyList()
                    val q = metered(CallCost.EMBEDDING) { client.embed(provider, model.id, listOf(query.take(8000))) }.single()
                    candidates
                        .map { it to cosine(q, decodeVector(it.embedding!!)) }
                        .sortedByDescending { it.second }
                        .take(limit)
                        .filter { it.second > 0.2f }
                        .map { it.first }
                }
                .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it else emptyList() }
        // Interleave so both signals contribute, then de-duplicate.
        val merged = LinkedHashMap<String, Document>()
        val max = maxOf(lexical.size, semantic.size)
        for (i in 0 until max) {
            semantic.getOrNull(i)?.let { merged.putIfAbsent(it.id, it) }
            lexical.getOrNull(i)?.let { merged.putIfAbsent(it.id, it) }
        }
        return merged.values.take(limit)
    }
}

/** Parses, chunks, indexes and (optionally) embeds a project file. */
@Singleton
class Ingestor
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val dao: LumaDao,
    private val models: ModelRepository,
    private val client: ProviderClient,
) {
    data class Result(val chunks: Int, val embedded: Int, val embeddingError: String?)

    /**
     * A file the user picked, added to [ownerId]'s files — a project's, or a character's sources (GOAL-06, owner
     * `character:<id>`): the one path from a picked file to its parts. A plain-text file is read as a stream, of any size
     * (FILE-01); a document is parsed whole, within the limit. With [replace] a file of the same name is replaced, never doubled.
     * Without [embed] no embedding request is made: a character's sources are read whole by «Вивчити», never searched by meaning.
     */
    suspend fun ingestUri(ownerId: String, uri: android.net.Uri, replace: Boolean = false, embed: Boolean = true): Pair<String, Result> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            context.contentResolver.query(uri, null, null, null, null)?.use {
                if (it.moveToFirst()) it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME).takeIf { i -> i >= 0 }?.let { i -> name = it.getString(i) }
            }
            if (streamed(name)) {
                val buffered = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)
                    ?: error("Не вдалося відкрити файл")
                name to buffered.use { ingestText(ownerId, name, it, embed, replace = replace) }
            } else {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(MAX_ATTACHMENT_FILE_BYTES) }
                    ?: error("Не вдалося відкрити файл")
                name to ingest(ownerId, name, bytes, embed, replace = replace)
            }
        }

    /**
     * A plain-text file read as a stream (FILE-01): parts saved a batch at a time, the file never one string in memory, no size
     * limit of its own. A file of more than [EMBED_PARTS] parts is found by its words only: embedding it would cost a request
     * per 32 parts.
     */
    suspend fun ingestText(projectId: String, name: String, reader: java.io.Reader, embed: Boolean = true, replace: Boolean = false): Result {
        val batch = mutableListOf<Document>()
        var count = 0
        var replaced = !replace
        Chunker().stream(reader) { part ->
            batch += Document(projectId = projectId, name = "$name · ${count + 1}", text = part, source = name, chunk = count)
            count++
            if (batch.size >= 200) {
                if (!replaced) {
                    dao.replaceFileDocuments(projectId, name, batch.toList())
                    replaced = true
                } else {
                    dao.saveDocuments(batch.toList())
                }
                batch.clear()
            }
        }
        if (batch.isNotEmpty()) {
            if (!replaced) dao.replaceFileDocuments(projectId, name, batch.toList())
            else dao.saveDocuments(batch)
        }
        require(count > 0) { "Файл не містить тексту" }
        if (!embed) return Result(count, 0, null)
        if (count > EMBED_PARTS) return Result(count, 0, "$count parts: found by words, not embedded")
        var embedded = 0
        var error: String? = null
        models.selected(ModelSlot.EMBEDDING)?.let { (provider, model) ->
            try {
                var from = 0
                while (from < count) {
                    val parts = dao.fileParts(projectId, name, from, 32)
                    if (parts.isEmpty()) break
                    kotlinx.coroutines.withContext(CallCost(projectId, "", CallCost.EMBEDDING)) {
                        client.embed(provider, model.id, parts.map { it.text })
                    }.zip(parts).forEach { (v, doc) -> dao.saveEmbedding(doc.id, encodeVector(v), model.id); embedded++ }
                    from += parts.size
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.normalized(provider.name).message }
        }
        return Result(count, embedded, error)
    }

    companion object {
        /** Above this many parts a streamed file is not embedded (FILE-01). */
        const val EMBED_PARTS = 500

        /** Plain-text files read as a stream, whatever their size (FILE-01). */
        val TEXT_EXTENSIONS = setOf("txt", "md", "markdown", "csv", "tsv", "json", "jsonl", "ndjson", "log", "xml", "yaml", "yml", "sql", "srt", "ini", "conf", "tex", "rst")

        fun streamed(name: String) = name.substringAfterLast('.', "").lowercase() in TEXT_EXTENSIONS
    }

    suspend fun ingest(projectId: String, name: String, bytes: ByteArray, embed: Boolean = true, replace: Boolean = false): Result {
        val text = OfficeDocumentParser(context).parse(name, bytes)
        val chunks = Chunker().chunks(text)
        require(chunks.isNotEmpty()) { "Файл не містить тексту" }
        val docs =
            chunks.mapIndexed { i, chunk ->
                Document(projectId = projectId, name = if (chunks.size > 1) "$name · ${i + 1}" else name, text = chunk, source = name, chunk = i)
            }
        if (replace) dao.replaceFileDocuments(projectId, name, docs) else dao.saveDocuments(docs)
        var embedded = 0
        var error: String? = null
        if (embed) models.selected(ModelSlot.EMBEDDING)?.let { (provider, model) ->
            try {
                docs.chunked(32).forEach { batch ->
                    val vectors = kotlinx.coroutines.withContext(CallCost(projectId, "", CallCost.EMBEDDING)) {
                        client.embed(provider, model.id, batch.map { it.text })
                    }
                    batch.zip(vectors).forEach { (doc, v) ->
                        dao.saveEmbedding(doc.id, encodeVector(v), model.id)
                        embedded++
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.normalized(provider.name).message
            }
        }
        return Result(docs.size, embedded, error)
    }
}

/**
 * The topic words of a project-file query: at least three letters (two for an acronym or code),
 * no common word (uk/ru/en), as
 * typed (the files' FTS index folds case for ASCII only), at most 12.
 */
object KnowledgeTerms {
    private val stop: Set<String> = dev.flak.ai.domain.character.MemoryRanker.stopWords + setOf(
        // uk
        "дякую", "спасибі", "будь", "ласка", "привіт", "добре", "гаразд", "окей", "ага", "угу", "або", "які", "яка", "яке", "який",
        "цей", "цю", "ось", "щоб", "тому", "коли", "теж", "також", "вже", "дуже", "мене", "тебе", "нас", "вас", "них", "нам", "вам",
        "мій", "моя", "моє", "мої", "твій", "твоя", "воно", "вони", "був", "була", "було", "буде", "бути", "від", "над", "під", "при",
        "без", "через", "після", "перед", "між", "цього", "цієї", "цим", "цьому", "того", "ото", "саме", "лише", "тільки", "усе", "все",
        "всі", "можна", "треба", "хочу", "можеш", "чому", "звісно", "зрозуміло", "супер", "клас",
        // ru
        "спасибо", "пожалуйста", "привет", "хорошо", "ладно", "этот", "эта", "эти", "где", "когда", "или", "уже", "еще", "ещё", "очень",
        "меня", "тебя", "мне", "тебе", "его", "она", "они", "был", "была", "было", "будет", "есть", "нет", "без", "через", "после", "перед",
        "тоже", "также", "только", "все", "всё", "можно", "нужно", "почему", "понятно", "конечно",
        // en
        "ok", "ок", "thanks", "thank", "please", "hello", "okay", "yes", "yeah", "sure", "were", "have", "has", "had", "not", "but", "what", "which",
        "who", "how", "when", "where", "why", "can", "could", "would", "should", "will", "just", "also", "then", "than", "there", "here",
        "from", "into", "about", "your", "our", "its", "his", "her", "they", "them", "their", "been", "being", "does", "did", "all", "any",
        "some", "very", "much", "more", "most", "great", "cool", "nice", "got", "get",
    )

    fun of(query: String): List<String> = Regex("[\\p{L}\\p{N}]{2,}").findAll(query).map { it.value }
        // Two characters only as an acronym or a code («AI», «UX», «5G»), never «як», «on».
        .filter { it.length >= 3 || it.all { c -> c.isUpperCase() || c.isDigit() } }
        .filter { it.lowercase() !in stop }.distinctBy { it.lowercase() }.take(12).toList()
}
