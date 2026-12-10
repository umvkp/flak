package dev.flak.ai.domain.agent

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import androidx.core.database.sqlite.transaction
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.Reader
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * An agent chat's own tables (docs/AGENT_AUDIT_2026-10-19.md, block A). A tool result reaches the model cut at 12 000
 * characters, so a table of tens of thousands of rows was read in pieces and summed «by eye». The rows live in a SQLite
 * file of the chat; the model asks SQL and gets the answer, never the whole table.
 *
 * One file per chat (`files/datasets/<chat>.db`); a query runs on a read-only connection, one statement, SELECT/WITH only,
 * without ATTACH, so a chat never reads another chat's tables.
 */
@Singleton
class AgentDatasets @Inject constructor(@ApplicationContext private val context: Context) {

    internal fun file(conversationId: String): File {
        require(conversationId.isNotBlank()) { "Datasets need a chat" }
        return File(File(context.filesDir, DIR).apply { mkdirs() }, fileName(conversationId))
    }

    /** The chat's tables are gone with the chat. */
    fun forget(conversationId: String) {
        runCatching { val f = file(conversationId); listOf(f, File(f.path + "-journal"), File(f.path + "-wal"), File(f.path + "-shm")).forEach { it.delete() } }
    }

    /** Rows of [table] into the chat's file: [replace] drops the table first, otherwise rows are appended (same columns by name). */
    suspend fun import(conversationId: String, table: String, rows: Iterator<List<String>>, replace: Boolean = true): JSONObject = withContext(Dispatchers.IO) {
        val name = tableName(table)
        require(rows.hasNext()) { "The source has no rows" }
        val header = columnNames(rows.next())
        require(header.isNotEmpty()) { "The source has no columns" }
        val db = SQLiteDatabase.openOrCreateDatabase(file(conversationId), null)
        db.rawQuery("PRAGMA busy_timeout = 3000", null).use { it.moveToFirst() }
        db.rawQuery("PRAGMA journal_mode = WAL", null).use { it.moveToFirst() }
        val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        try {
            var count = 0L
            val exists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(name)).use { it.moveToFirst() }
            // Z5-03 (audit 9.5.0): an append is staged too — committed in batches into the table itself, a failure halfway left part of
            // the rows and a retry doubled them. The rows join the table in one transaction at the end.
            val replacing = replace || !exists
            val target = "__staging_${dev.flak.ai.data.uid().take(8)}"
            if (!replacing) {
                val existing = db.rawQuery("PRAGMA table_info(${quote(name)})", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
                val missing = header.filter { it !in existing }
                require(missing.isEmpty()) { "Columns not in ${name}: ${missing.joinToString()}" }
            }
            try {
                db.beginTransaction()
                try {
                    db.execSQL("DROP TABLE IF EXISTS ${quote(target)}")
                    // No declared type: each value keeps the type it is stored with (a number as a number, «0501234567» as text).
                    db.execSQL("CREATE TABLE ${quote(target)} (" + header.joinToString(", ") { quote(it) } + ")")
                    val insert = db.compileStatement("INSERT INTO ${quote(target)} (" + header.joinToString(", ") { quote(it) } + ") VALUES (" + header.joinToString(", ") { "?" } + ")")
                    try {
                        while (rows.hasNext()) {
                            val row = rows.next()
                            if (row.all { it.isBlank() }) continue
                            insert.clearBindings()
                            header.indices.forEach { i -> bind(insert, i + 1, row.getOrNull(i)) }
                            insert.executeInsert()
                            count++
                            require(count <= MAX_ROWS) { "More than $MAX_ROWS rows" }
                            // A long import commits in batches: the journal stays small and a phone never holds it all in one transaction.
                            if (count % BATCH == 0L) { db.setTransactionSuccessful(); db.endTransaction(); db.beginTransaction() }
                        }
                    } finally {
                        insert.close()
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                db.beginTransaction()
                try {
                    if (replacing) {
                        db.execSQL("DROP TABLE IF EXISTS ${quote(name)}")
                        db.execSQL("ALTER TABLE ${quote(target)} RENAME TO ${quote(name)}")
                    } else {
                        val cols = header.joinToString(", ") { quote(it) }
                        db.execSQL("INSERT INTO ${quote(name)} ($cols) SELECT $cols FROM ${quote(target)}")
                        db.execSQL("DROP TABLE ${quote(target)}")
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            } catch (t: Throwable) {
                runCatching { db.execSQL("DROP TABLE IF EXISTS ${quote(target)}") }
                throw t
            }
            val total = db.rawQuery("SELECT COUNT(*) FROM ${quote(name)}", null).use { it.moveToFirst(); it.getLong(0) }
            JSONObject().put("table", name).put("imported_rows", count).put("total_rows", total).put("columns", JSONArray(header))
                .put("sample", rowsOf(db, "SELECT * FROM ${quote(name)} LIMIT 3", 3, job).optJSONArray("rows"))
        } finally {
            db.close()
        }
    }

    /**
     * Posts of a public Telegram channel into the chat's own tables (OSINT-02): `telegram_posts`, one row a post by (channel, id),
     * and `telegram_post_versions`, the text a post had before each edit. A post seen before is never a second row: it is
     * «new» once, «edited» when its text changed (the old text kept), else «unchanged» (its views brought up to date). The time
     * it was collected and changed is kept with it. Returns the posts that are new or edited, and the counts.
     */
    suspend fun saveTelegram(conversationId: String, posts: List<dev.flak.ai.domain.osint.TelegramWeb.Post>, now: Long = System.currentTimeMillis()): Pair<List<Pair<String, dev.flak.ai.domain.osint.TelegramWeb.Post>>, JSONObject> = withContext(Dispatchers.IO) {
        val db = SQLiteDatabase.openOrCreateDatabase(file(conversationId), null)
        db.rawQuery("PRAGMA busy_timeout = 3000", null).use { it.moveToFirst() }
        db.rawQuery("PRAGMA journal_mode = WAL", null).use { it.moveToFirst() }
        val changed = mutableListOf<Pair<String, dev.flak.ai.domain.osint.TelegramWeb.Post>>()
        var unchanged = 0
        try {
            db.transaction {
                db.execSQL("CREATE TABLE IF NOT EXISTS telegram_posts (channel TEXT NOT NULL, id INTEGER NOT NULL, url TEXT, published_at TEXT, " +
                    "collected_at INTEGER, updated_at INTEGER, text TEXT, views TEXT, links TEXT, forwarded_from TEXT, media TEXT, versions INTEGER, PRIMARY KEY (channel, id))")
                // Columns added after the first tables were saved (Mark on @suspilnenews, 2026-10-21: a forward with no name
                // counted as none, no edited mark, views as text): a table of before gets them, its rows stay.
                val columns = db.rawQuery("PRAGMA table_info(telegram_posts)", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(1)) } }
                TELEGRAM_COLUMNS.filterKeys { it !in columns }.forEach { (name, type) -> db.execSQL("ALTER TABLE telegram_posts ADD COLUMN $name $type") }
                db.execSQL("CREATE TABLE IF NOT EXISTS telegram_post_versions (channel TEXT NOT NULL, id INTEGER NOT NULL, text TEXT, replaced_at INTEGER)")
                posts.forEach { p ->
                    val old = db.rawQuery("SELECT text FROM telegram_posts WHERE channel=? AND id=?", arrayOf(p.channel, p.id.toString())).use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    when {
                        old == null -> {
                            db.execSQL("INSERT INTO telegram_posts (channel, id, url, published_at, collected_at, updated_at, text, views, views_count, links, " +
                                "forwarded, forwarded_from, forwarded_link, media, edited, versions) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,1)",
                                arrayOf<Any?>(p.channel, p.id, p.url, p.publishedAt, now, now, p.text, p.views, p.viewsCount, p.links.joinToString("\n"),
                                    if (p.forwarded) 1 else 0, p.forwardedFrom, p.forwardedLink, p.media.joinToString(","), if (p.edited) 1 else 0))
                            changed += "new" to p
                        }
                        old != p.text -> {
                            db.execSQL("INSERT INTO telegram_post_versions VALUES (?,?,?,?)", arrayOf<Any?>(p.channel, p.id, old, now))
                            db.execSQL("UPDATE telegram_posts SET text=?, views=?, views_count=?, links=?, media=?, edited=?, forwarded=?, forwarded_link=?, " +
                                "updated_at=?, versions=versions+1 WHERE channel=? AND id=?", arrayOf<Any?>(p.text, p.views, p.viewsCount, p.links.joinToString("\n"),
                                p.media.joinToString(","), if (p.edited) 1 else 0, if (p.forwarded) 1 else 0, p.forwardedLink, now, p.channel, p.id))
                            changed += "edited" to p
                        }
                        else -> {
                            // A row saved before the new columns gets them from the same post read again.
                            db.execSQL("UPDATE telegram_posts SET views=?, views_count=?, edited=?, forwarded=?, forwarded_link=? WHERE channel=? AND id=?",
                                arrayOf<Any?>(p.views, p.viewsCount, if (p.edited) 1 else 0, if (p.forwarded) 1 else 0, p.forwardedLink, p.channel, p.id))
                            unchanged++
                        }
                    }
                }
            }
            val total = db.rawQuery("SELECT COUNT(*) FROM telegram_posts", null).use { it.moveToFirst(); it.getLong(0) }
            changed to JSONObject().put("table", "telegram_posts").put("new", changed.count { it.first == "new" }).put("edited", changed.count { it.first == "edited" })
                .put("unchanged", unchanged).put("total_rows", total)
        } finally { db.close() }
    }

    /** One read-only SQL statement over the chat's tables: at most [limit] rows, the count of all the statement returns. */
    suspend fun query(conversationId: String, sql: String, limit: Int = 100): JSONObject = withContext(Dispatchers.IO) {
        val statement = readOnlyStatement(sql)
        val f = file(conversationId)
        require(f.isFile) { "This chat has no tables yet: import one with dataset_import" }
        val db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
        db.rawQuery("PRAGMA busy_timeout = 3000", null).use { it.moveToFirst() }
        val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        try { rowsOf(db, statement, limit.coerceIn(1, MAX_LIMIT), job) } finally { db.close() }
    }

    /** The chat's tables with their columns, row counts and a few rows; with [table] and [column], that column's values. */
    suspend fun describe(conversationId: String, table: String? = null, column: String? = null): JSONObject = withContext(Dispatchers.IO) {
        val f = file(conversationId)
        if (!f.isFile) return@withContext JSONObject().put("tables", JSONArray())
        val db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
        db.rawQuery("PRAGMA busy_timeout = 3000", null).use { it.moveToFirst() }
        val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        try {
            // Android adds its own «android_metadata» to every database; it is no table of the agent's.
            val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT IN ('android_metadata') AND name NOT LIKE 'sqlite_%' ORDER BY name", null)
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            if (table != null && column != null) {
                val t = tables.firstOrNull { it.equals(table, true) } ?: error("No table $table")
                val columns = db.rawQuery("PRAGMA table_info(${quote(t)})", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
                // A quoted name SQLite does not know is read as a string; only a real column is asked about.
                val col = columns.firstOrNull { it.equals(column, true) } ?: error("No column $column in $t: ${columns.joinToString()}")
                val q = "${quote(t)}.${quote(col)}"
                val stats = db.rawQuery("SELECT COUNT(*), COUNT($q), COUNT(DISTINCT $q), MIN($q), MAX($q) FROM ${quote(t)}", null).use { c ->
                    c.moveToFirst(); JSONObject().put("rows", c.getLong(0)).put("non_empty", c.getLong(1)).put("distinct", c.getLong(2)).put("min", c.getString(3)).put("max", c.getString(4))
                }
                return@withContext stats.put("table", t).put("column", column)
                    .put("top_values", rowsOf(db, "SELECT $q AS value, COUNT(*) AS n FROM ${quote(t)} GROUP BY $q ORDER BY n DESC LIMIT 20", 20, job).optJSONArray("rows"))
            }
            JSONObject().put("tables", JSONArray(tables.filter { table == null || it.equals(table, true) }.map { t ->
                val columns = db.rawQuery("PRAGMA table_info(${quote(t)})", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
                val rows = db.rawQuery("SELECT COUNT(*) FROM ${quote(t)}", null).use { it.moveToFirst(); it.getLong(0) }
                JSONObject().put("table", t).put("rows", rows).put("columns", JSONArray(columns))
                    .put("sample", rowsOf(db, "SELECT * FROM ${quote(t)} LIMIT 3", 3, job).optJSONArray("rows"))
            }))
        } finally {
            db.close()
        }
    }

    private fun rowsOf(db: SQLiteDatabase, sql: String, limit: Int, job: kotlinx.coroutines.Job? = null): JSONObject {
        val cancel = CancellationSignal()
        val handle = job?.invokeOnCompletion { cancel.cancel() }
        val timeout = queryTimeout.schedule({ cancel.cancel() }, QUERY_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        try {
            db.rawQuery(sql, null, cancel).use { c ->
                val columns = c.columnNames.toList()
                val rows = JSONArray()
                var chars = 0
                var truncated = false
                while (c.moveToNext()) {
                    if (rows.length() >= limit || chars > MAX_RESULT_CHARS) { truncated = true; break }
                    val row = JSONArray()
                    for (i in columns.indices) {
                        val v: Any? = when (c.getType(i)) {
                            android.database.Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                            android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                            else -> c.getString(i)?.let { if (it.length > MAX_CELL) it.take(MAX_CELL) + "…" else it }
                        }
                        row.put(v)
                    }
                    chars += row.toString().length
                    rows.put(row)
                }
                // The count of everything the statement returns: the cursor counted every row when it filled its first window. Read on
                // row by row, each window past the first ran the statement again from its start, so the count of a few million rows
                // took longer than QUERY_MS and a plain «SELECT * FROM big» failed instead of returning its first rows (AGT-07).
                val total = c.count.toLong()
                return JSONObject().put("columns", JSONArray(columns)).put("rows", rows).put("row_count", total).put("truncated", truncated)
            }
        } catch (e: android.os.OperationCanceledException) {
            if (job?.isCancelled == true) throw kotlinx.coroutines.CancellationException("Dataset query cancelled")
            throw IllegalStateException("The query ran longer than ${QUERY_MS / 1000} s: narrow it (WHERE, LIMIT) or aggregate")
        } finally {
            handle?.dispose()
            timeout.cancel(false)
        }
    }

    companion object {
        private val queryTimeout = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "flak-dataset-timeout").apply { isDaemon = true }
        }
        const val DIR = "datasets"
        const val MAX_ROWS = 5_000_000L
        const val BATCH = 5_000L
        const val MAX_LIMIT = 1_000
        const val MAX_CELL = 300
        const val MAX_RESULT_CHARS = 10_000
        const val QUERY_MS = 30_000L
        /** A file an agent imports from the web or a chat: at most this many bytes. */
        const val MAX_FILE_BYTES = 150 * 1024 * 1024
        /** telegram_posts columns of 7.0.5: the preview's forward mark and link, its edited mark, the views as a number. */
        private val TELEGRAM_COLUMNS = linkedMapOf("views_count" to "INTEGER", "forwarded" to "INTEGER", "forwarded_link" to "TEXT", "edited" to "INTEGER")

        private fun quote(name: String) = "\"" + name.replace("\"", "\"\"") + "\""

        internal fun fileName(conversationId: String) = conversationId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80) + ".db"

        /**
         * Tables of chats that no longer exist are deleted (at app start). Returns how many files went. Only a file last changed
         * before [before] goes: [live] is read before the files are listed, so a chat made since — an agent task WorkManager
         * started this very process for, importing into its new chat — had its table deleted under it (AGT-10).
         */
        fun prune(context: Context, live: Set<String>, before: Long = Long.MAX_VALUE): Int {
            val keep = live.map(::fileName).toSet()
            val dir = File(context.filesDir, DIR)
            val gone = dir.listFiles().orEmpty().filter { f -> f.name.substringBefore(".db") + ".db" !in keep && f.lastModified() < before }
            gone.forEach { it.delete() }
            return gone.count { it.name.endsWith(".db") }
        }

        /** A table's name as SQL names it: letters, digits and «_», starting with a letter. */
        internal fun tableName(raw: String): String {
            val n = raw.trim().replace(Regex("[^\\p{L}\\p{N}_]+"), "_").trim('_').take(60)
            require(n.isNotEmpty()) { "Give the table a name" }
            require(!n.startsWith("sqlite", true) && !n.equals("android_metadata", true)) { "Reserved table name" }
            return if (n.first().isDigit()) "t_$n" else n
        }

        /**
         * Header cells as column names: trimmed, never empty, never repeated («name», «name_2»), compared as SQLite compares them
         * (case-insensitively). A header that already has «a_2» next to two «a» gets «a_3» for the second «a»: «a_2» twice made
         * CREATE TABLE fail with a duplicate column.
         */
        internal fun columnNames(header: List<String>): List<String> {
            val taken = header.map { it.trim().take(80).lowercase() }.toMutableSet()
            val used = mutableSetOf<String>()
            return header.mapIndexed { i, raw ->
                val base = raw.trim().ifBlank { "column_${i + 1}" }.take(80)
                var name = base
                var n = 1
                while (name.lowercase() in used || n > 1 && name.lowercase() in taken) name = "${base}_${++n}"
                used += name.lowercase()
                name
            }
        }

        private val INTEGER = Regex("-?(0|[1-9][0-9]{0,17})")
        private val REAL = Regex("-?(0|[1-9][0-9]*)\\.[0-9]+([eE][-+]?[0-9]+)?")

        /** A number is stored as a number; a phone number, an ID with a leading zero or anything else as the text it is. */
        internal fun typed(value: String?): Any? {
            val v = value?.trim() ?: return null
            if (v.isEmpty()) return null
            if (INTEGER.matches(v)) return v.toLongOrNull() ?: v
            if (REAL.matches(v)) return v.toDoubleOrNull()?.takeIf { it.isFinite() } ?: v
            return value
        }

        private fun bind(s: android.database.sqlite.SQLiteStatement, index: Int, value: String?) {
            when (val t = typed(value)) {
                null -> s.bindNull(index)
                is Long -> s.bindLong(index, t)
                is Double -> s.bindDouble(index, t)
                else -> s.bindString(index, t.toString())
            }
        }

        // The connection is read-only, so nothing can write; these reach another file or the engine itself.
        private val FORBIDDEN = Regex("(?i)\\b(attach|detach|pragma|load_extension|vacuum)\\b")

        /** One statement that only reads: SELECT or WITH, no second statement, nothing that writes or reaches another file. */
        internal fun readOnlyStatement(sql: String): String {
            val s = sql.trim().trimEnd(';').trim()
            require(s.isNotEmpty()) { "Empty query" }
            val code = s.replace(Regex("'([^']|'')*'"), "''").replace(Regex("\"([^\"]|\"\")*\""), "\"\"")
            require(!code.contains(';')) { "One statement at a time" }
            require(Regex("(?i)^(select|with)\\b").containsMatchIn(code)) { "Only SELECT or WITH queries" }
            require(!FORBIDDEN.containsMatchIn(code)) { "Only reading queries: ${FORBIDDEN.find(code)?.value?.uppercase().orEmpty()} is not allowed" }
            return s
        }
    }
}

/** What a data file holds as rows (the first row is the header): CSV/TSV/«;»-separated text, JSON, or an XLSX sheet. */
object DatasetParser {
    /** The byte-order mark Excel puts before a UTF-8 CSV. */
    private val BOM = Char(0xFEFF).toString()

    suspend fun <T> useFileRows(
        name: String,
        file: File,
        sheet: String? = null,
        jsonPath: String? = null,
        block: suspend (Iterator<List<String>>) -> T,
    ): T {
        val head = ByteArray(minOf(file.length(), 64L * 1024L).toInt().coerceAtLeast(0))
        if (head.isNotEmpty()) {
            file.inputStream().use { input ->
                var off = 0
                while (off < head.size) {
                    val n = input.read(head, off, head.size - off)
                    if (n < 0) break
                    off += n
                }
            }
        }
        val kind = dev.flak.ai.domain.kindOf(name, head)
        if (kind == "xlsx") return block(rows(name, file.readBytes(), sheet, jsonPath))
        val charset = detectCharset(file)
        val preview = openReader(file, charset).use { r ->
            val buf = CharArray(8192)
            val n = r.read(buf)
            if (n > 0) String(buf, 0, n) else ""
        }
        val firstChar = preview.trimStart().firstOrNull()
        if (firstChar == '{' || jsonPath != null) {
            return block(json(file.readText(charset).removePrefix(BOM), jsonPath))
        }
        if (firstChar == '[') {
            return useJsonArrayRows(file, charset, block)
        }
        val sep = delimiterOf(preview)
        return openReader(file, charset).use { r -> block(delimited(r, sep)) }
    }

    private fun openReader(file: File, charset: java.nio.charset.Charset): java.io.BufferedReader {
        val r = file.inputStream().bufferedReader(charset)
        r.mark(1)
        if (r.read() != 0xFEFF) r.reset()
        return r
    }

    private fun detectCharset(file: File): java.nio.charset.Charset {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        val byteBuf = java.nio.ByteBuffer.allocate(64 * 1024 + 16)
        val charBuf = java.nio.CharBuffer.allocate(64 * 1024 + 16)
        return runCatching {
            file.inputStream().use { input ->
                val raw = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(raw)
                    if (n < 0) {
                        byteBuf.flip()
                        if (decoder.decode(byteBuf, charBuf, true).isError) return@runCatching java.nio.charset.Charset.forName("windows-1251")
                        charBuf.clear()
                        if (decoder.flush(charBuf).isError) return@runCatching java.nio.charset.Charset.forName("windows-1251")
                        break
                    }
                    byteBuf.put(raw, 0, n)
                    byteBuf.flip()
                    if (decoder.decode(byteBuf, charBuf, false).isError) return@runCatching java.nio.charset.Charset.forName("windows-1251")
                    charBuf.clear()
                    byteBuf.compact()
                }
                Charsets.UTF_8
            }
        }.getOrElse { java.nio.charset.Charset.forName("windows-1251") }
    }

    private suspend fun <T> useJsonArrayRows(
        file: File,
        charset: java.nio.charset.Charset,
        block: suspend (Iterator<List<String>>) -> T,
    ): T {
        val columns = LinkedHashSet<String>()
        var isArrayOfArrays = false
        var empty = false
        android.util.JsonReader(openReader(file, charset)).use { reader ->
            reader.beginArray()
            if (!reader.hasNext()) {
                empty = true
            } else {
                when (reader.peek()) {
                    android.util.JsonToken.BEGIN_ARRAY -> isArrayOfArrays = true
                    else -> {
                        while (reader.hasNext()) {
                            if (reader.peek() == android.util.JsonToken.BEGIN_OBJECT) {
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    columns += reader.nextName()
                                    reader.skipValue()
                                }
                                reader.endObject()
                            } else {
                                reader.skipValue()
                            }
                        }
                    }
                }
            }
            if (!empty && !isArrayOfArrays) reader.endArray()
        }
        if (empty) return block(emptyList<List<String>>().iterator())
        return android.util.JsonReader(openReader(file, charset)).use { reader ->
            reader.beginArray()
            if (isArrayOfArrays) {
                val it = object : Iterator<List<String>> {
                    override fun hasNext() = reader.hasNext()
                    override fun next(): List<String> {
                        if (!hasNext()) throw NoSuchElementException()
                        reader.beginArray()
                        val row = mutableListOf<String>()
                        while (reader.hasNext()) row += readJsonCell(reader)
                        reader.endArray()
                        return row
                    }
                }
                block(it)
            } else {
                val header = columns.toList()
                val it = object : Iterator<List<String>> {
                    private var sentHeader = false
                    private var buffered: List<String>? = null
                    private fun advance(): List<String>? {
                        while (reader.hasNext()) {
                            if (reader.peek() != android.util.JsonToken.BEGIN_OBJECT) {
                                reader.skipValue()
                                continue
                            }
                            val map = HashMap<String, String>(header.size)
                            reader.beginObject()
                            while (reader.hasNext()) {
                                val k = reader.nextName()
                                map[k] = readJsonCell(reader)
                            }
                            reader.endObject()
                            return header.map { map[it].orEmpty() }
                        }
                        return null
                    }
                    override fun hasNext(): Boolean {
                        if (!sentHeader) return true
                        if (buffered == null) buffered = advance()
                        return buffered != null
                    }
                    override fun next(): List<String> {
                        if (!sentHeader) {
                            sentHeader = true
                            return header
                        }
                        if (!hasNext()) throw NoSuchElementException()
                        return buffered!!.also { buffered = null }
                    }
                }
                block(it)
            }
        }
    }

    private fun readJsonCell(reader: android.util.JsonReader): String = when (reader.peek()) {
        android.util.JsonToken.NULL -> { reader.nextNull(); "" }
        android.util.JsonToken.BOOLEAN -> reader.nextBoolean().toString()
        android.util.JsonToken.NUMBER, android.util.JsonToken.STRING -> reader.nextString()
        android.util.JsonToken.BEGIN_ARRAY -> JSONArray().apply {
            reader.beginArray()
            while (reader.hasNext()) put(readJsonAny(reader))
            reader.endArray()
        }.toString()
        android.util.JsonToken.BEGIN_OBJECT -> JSONObject().apply {
            reader.beginObject()
            while (reader.hasNext()) put(reader.nextName(), readJsonAny(reader))
            reader.endObject()
        }.toString()
        else -> { reader.skipValue(); "" }
    }

    private fun readJsonAny(reader: android.util.JsonReader): Any = when (reader.peek()) {
        android.util.JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
        android.util.JsonToken.BOOLEAN -> reader.nextBoolean()
        android.util.JsonToken.NUMBER -> {
            val s = reader.nextString()
            s.toLongOrNull() ?: s.toDoubleOrNull() ?: s
        }
        android.util.JsonToken.STRING -> reader.nextString()
        android.util.JsonToken.BEGIN_ARRAY -> JSONArray().apply {
            reader.beginArray()
            while (reader.hasNext()) put(readJsonAny(reader))
            reader.endArray()
        }
        android.util.JsonToken.BEGIN_OBJECT -> JSONObject().apply {
            reader.beginObject()
            while (reader.hasNext()) put(reader.nextName(), readJsonAny(reader))
            reader.endObject()
        }
        else -> { reader.skipValue(); JSONObject.NULL }
    }

    /** [sheet]: an XLSX sheet by name (the first one when null). [jsonPath]: dot path to the array inside a JSON object. */
    fun rows(name: String, bytes: ByteArray, sheet: String? = null, jsonPath: String? = null): Iterator<List<String>> {
        val kind = dev.flak.ai.domain.kindOf(name, bytes)
        if (kind == "xlsx") return delimited(xlsxSheet(dev.flak.ai.domain.officeText("xlsx", bytes), sheet).reader(), '\t')
        val text = decode(bytes).removePrefix(BOM)
        val start = text.trimStart().firstOrNull()
        return if (start == '[' || start == '{') json(text, jsonPath) else delimited(text.reader(), delimiterOf(text))
    }

    /** UTF-8 when the bytes are valid UTF-8; otherwise windows-1251, the encoding of Excel's CSV on Ukrainian and Russian systems. */
    internal fun decode(bytes: ByteArray): String =
        runCatching {
            Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }.getOrElse { String(bytes, java.nio.charset.Charset.forName("windows-1251")) }

    /** The sheet [name] of `officeText`'s output («## Sheet» per sheet), or the first one. */
    internal fun xlsxSheet(text: String, name: String?): String {
        val sheets = Regex("(?m)^## (.*)$").findAll(text).toList()
        if (sheets.isEmpty()) return text
        val pick = name?.let { n -> sheets.firstOrNull { it.groupValues[1].trim().equals(n.trim(), true) } ?: error("No sheet «$n»: " + sheets.joinToString { it.groupValues[1] }) } ?: sheets.first()
        val from = pick.range.last + 1
        val to = sheets.firstOrNull { it.range.first > pick.range.first }?.range?.first ?: text.length
        return text.substring(from, to).trim('\n', '\r')
    }

    /** The separator of the first line outside quotes: tab, «;», «|» or «,». */
    internal fun delimiterOf(text: String): Char {
        val line = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        var quoted = false
        val counts = mutableMapOf('\t' to 0, ';' to 0, '|' to 0, ',' to 0)
        for (ch in line) {
            if (ch == '"') quoted = !quoted
            else if (!quoted && ch in counts) counts[ch] = counts.getValue(ch) + 1
        }
        return counts.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key ?: ','
    }

    /** RFC 4180 rows: quoted cells with separators, line breaks and «""» inside; read as they are needed. */
    internal fun delimited(reader: Reader, separator: Char): Iterator<List<String>> = object : Iterator<List<String>> {
        private val input = reader.buffered()
        private var next: List<String>? = read()

        private fun read(): List<String>? {
            val cells = mutableListOf<String>()
            val cell = StringBuilder()
            var quoted = false
            var any = false
            while (true) {
                val c = input.read()
                if (c < 0) return if (any || cell.isNotEmpty()) cells.apply { add(cell.toString()) } else null
                any = true
                val ch = c.toChar()
                when {
                    quoted && ch == '"' -> {
                        input.mark(1)
                        if (input.read() == '"'.code) cell.append('"') else { input.reset(); quoted = false }
                    }
                    quoted -> cell.append(ch)
                    ch == '"' && cell.isEmpty() -> quoted = true
                    ch == separator -> { cells += cell.toString(); cell.setLength(0) }
                    ch == '\r' -> Unit
                    ch == '\n' -> { cells += cell.toString(); return cells }
                    else -> cell.append(ch)
                }
            }
        }

        override fun hasNext() = next != null
        override fun next(): List<String> = (next ?: throw NoSuchElementException()).also { next = read() }
    }

    /** An array of objects (the columns: every key met, in order) or of arrays (the first is the header). */
    internal fun json(text: String, path: String?): Iterator<List<String>> {
        var root: Any = JSONTokener(text).nextValue()
        path?.split('.')?.filter { it.isNotBlank() }?.forEach { key -> root = (root as? JSONObject)?.opt(key) ?: error("No «$key» in the JSON") }
        // An object with one array inside (an API's {"data":[…]}): that array.
        if (root is JSONObject) root = (root as JSONObject).let { o -> o.keys().asSequence().map { o.opt(it) }.firstOrNull { it is JSONArray } } ?: error("The JSON has no array of rows; give json_path")
        val array = root as JSONArray
        if (array.length() == 0) return emptyList<List<String>>().iterator()
        if (array.opt(0) is JSONArray) return (0 until array.length()).asSequence().map { i -> array.getJSONArray(i).let { r -> (0 until r.length()).map { cell(r.opt(it)) } } }.iterator()
        val columns = LinkedHashSet<String>()
        for (i in 0 until array.length()) (array.opt(i) as? JSONObject)?.keys()?.forEach { columns += it }
        val header = columns.toList()
        return (sequenceOf(header) + (0 until array.length()).asSequence().mapNotNull { array.opt(it) as? JSONObject }.map { o -> header.map { cell(o.opt(it)) } }).iterator()
    }

    private fun cell(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is JSONObject, is JSONArray -> v.toString()
        else -> v.toString()
    }
}
