package dev.flak.ai.domain.agent

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * An investigation's working memory (docs/AGENT_AUDIT_2026-10-19.md, block B). What an agent found lived only in the chat's
 * text: between steps and runs there was no table of who and what it found, where, and how things connect, and the report was
 * written from memory. Entities, their sources and the links between them now live in the chat's own SQLite file, next to its
 * dataset tables (AgentDatasets): `osint_note` writes them, `osint_graph` reads them back, `dataset_query` can count them in SQL,
 * and the workspace export carries them as JSON and CSV. They go with the chat.
 *
 * An entity is one row per type and name (case-insensitive): the same person noted again merges its aliases and attributes.
 * A link names both ends by name; an end not noted before is created as type «other».
 */
@Singleton
class InvestigationGraph @Inject constructor(private val datasets: AgentDatasets) {

    /** Entities, sources and links of one `osint_note` call; returns what was stored. */
    suspend fun note(conversationId: String, args: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val entities = args.optJSONArray("entities") ?: JSONArray()
        val links = args.optJSONArray("links") ?: JSONArray()
        val sources = args.optJSONArray("sources") ?: JSONArray()
        require(entities.length() + links.length() + sources.length() > 0) { "Give entities, links or sources to note" }
        require(entities.length() + links.length() + sources.length() <= MAX_PER_NOTE) { "At most $MAX_PER_NOTE items per note" }
        val db = open(conversationId)
        try {
            db.transaction {
                val now = System.currentTimeMillis()
                var newEntities = 0
                var newLinks = 0
                (0 until sources.length()).mapNotNull { sources.optJSONObject(it) }.forEach { s -> sourceId(db, s.optString("url"), s, now) }
                val ids = JSONArray()
                (0 until entities.length()).mapNotNull { entities.optJSONObject(it) }.forEach { e ->
                    val (id, created) = upsertEntity(db, e, now)
                    if (created) newEntities++
                    ids.put(JSONObject().put("id", id).put("name", e.optString("name").trim()))
                    val source = e.optString("source").takeIf { it.isNotBlank() }?.let { sourceId(db, it, null, now) }
                    if (source != null) db.insertWithOnConflict("_osint_mentions", null, ContentValues().apply {
                        put("entity_id", id); put("source_id", source); put("quote", e.optString("quote").take(MAX_TEXT))
                    }, SQLiteDatabase.CONFLICT_IGNORE)
                }
                (0 until links.length()).mapNotNull { links.optJSONObject(it) }.forEach { l ->
                    val from = endpoint(db, l.optString("from"), now)
                    val to = endpoint(db, l.optString("to"), now)
                    val relation = l.optString("relation").trim().take(MAX_NAME)
                    require(relation.isNotEmpty()) { "A link needs a relation" }
                    val source = l.optString("source").takeIf { it.isNotBlank() }?.let { sourceId(db, it, null, now) }
                    val row = db.insertWithOnConflict("_osint_links", null, ContentValues().apply {
                        put("from_id", from); put("to_id", to); put("relation", relation)
                        if (source != null) put("source_id", source) else put("source_id", 0L)
                        put("date", l.optString("date").take(40)); put("confidence", confidence(l.optString("confidence")))
                        put("note", l.optString("note").take(MAX_TEXT)); put("created", now)
                    }, SQLiteDatabase.CONFLICT_IGNORE)
                    if (row != -1L) newLinks++
                }
                JSONObject().put("entities_noted", entities.length()).put("new_entities", newEntities).put("new_links", newLinks)
                    .put("ids", ids).put("totals", totals(db))
            }
        } finally {
            db.close()
        }
    }

    /**
     * With [entity]: that entity, its attributes, aliases, sources and its links to [depth] steps (1–2). Without: counts by type,
     * the most connected entities and the latest links. The answer stays under [MAX_CHARS].
     */
    suspend fun graph(conversationId: String, entity: String? = null, depth: Int = 1, type: String? = null): JSONObject = withContext(Dispatchers.IO) {
        val f = datasets.file(conversationId)
        if (!f.isFile) return@withContext JSONObject().put("entities", 0).put("note", "Nothing noted yet: record findings with osint_note")
        val db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
        db.rawQuery("PRAGMA busy_timeout = 3000", null).use { it.moveToFirst() }
        try {
            if (!hasTables(db)) return@withContext JSONObject().put("entities", 0).put("note", "Nothing noted yet: record findings with osint_note")
            val out = if (entity.isNullOrBlank()) overview(db, type) else neighbourhood(db, entity, depth.coerceIn(1, 2))
            bounded(out)
        } finally {
            db.close()
        }
    }

    /** The whole graph as files for the workspace export: graph.json and three CSV tables; empty when nothing was noted. */
    suspend fun export(conversationId: String, dir: File): List<Pair<String, File>> = withContext(Dispatchers.IO) {
        val f = datasets.file(conversationId)
        if (!f.isFile) return@withContext emptyList()
        val db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
        db.rawQuery("PRAGMA busy_timeout = 3000", null).use { it.moveToFirst() }
        try {
            if (!hasTables(db) || count(db, "_osint_entities") + count(db, "_osint_sources") == 0L) return@withContext emptyList()
            dir.mkdirs()
            val entities = rows(db, "SELECT id, type, name, aliases, attributes, first_seen, updated FROM _osint_entities ORDER BY id")
            val links = rows(db, "SELECT l.id, a.name AS from_name, b.name AS to_name, l.relation, s.url AS source, l.date, l.confidence, l.note " +
                "FROM _osint_links l JOIN _osint_entities a ON a.id = l.from_id JOIN _osint_entities b ON b.id = l.to_id LEFT JOIN _osint_sources s ON s.id = l.source_id ORDER BY l.id")
            val sources = rows(db, "SELECT id, url, title, published, accessed, note FROM _osint_sources ORDER BY id")
            val mentions = rows(db, "SELECT e.name AS entity, s.url AS source, m.quote FROM _osint_mentions m JOIN _osint_entities e ON e.id = m.entity_id JOIN _osint_sources s ON s.id = m.source_id")
            val json = JSONObject().put("entities", entities).put("links", links).put("sources", sources).put("mentions", mentions)
            fun write(name: String, text: String) = File(dir, name).apply { writeText(text) }
            listOf(
                "graph/graph.json" to write("graph.json", json.toString(2)),
                "graph/entities.csv" to write("entities.csv", csv(entities, listOf("id", "type", "name", "aliases", "attributes", "first_seen", "updated"))),
                "graph/links.csv" to write("links.csv", csv(links, listOf("id", "from_name", "to_name", "relation", "source", "date", "confidence", "note"))),
                "graph/sources.csv" to write("sources.csv", csv(sources, listOf("id", "url", "title", "published", "accessed", "note"))),
            )
        } finally {
            db.close()
        }
    }

    private fun open(conversationId: String): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(datasets.file(conversationId), null).also { db ->
            db.rawQuery("PRAGMA busy_timeout = 3000", null).use { it.moveToFirst() }
            db.rawQuery("PRAGMA journal_mode = WAL", null).use { it.moveToFirst() }
            db.execSQL("CREATE TABLE IF NOT EXISTS _osint_entities (id INTEGER PRIMARY KEY, type TEXT NOT NULL, name TEXT NOT NULL, key TEXT NOT NULL UNIQUE, aliases TEXT, attributes TEXT, first_seen INTEGER, updated INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS _osint_sources (id INTEGER PRIMARY KEY, url TEXT NOT NULL UNIQUE, title TEXT, published TEXT, accessed INTEGER, note TEXT)")
            db.execSQL("CREATE TABLE IF NOT EXISTS _osint_links (id INTEGER PRIMARY KEY, from_id INTEGER NOT NULL, to_id INTEGER NOT NULL, relation TEXT NOT NULL, source_id INTEGER NOT NULL DEFAULT 0, date TEXT, confidence TEXT, note TEXT, created INTEGER, UNIQUE(from_id, to_id, relation, source_id))")
            db.execSQL("CREATE TABLE IF NOT EXISTS _osint_mentions (entity_id INTEGER NOT NULL, source_id INTEGER NOT NULL, quote TEXT, UNIQUE(entity_id, source_id, quote))")
        }

    private fun hasTables(db: SQLiteDatabase) =
        db.rawQuery("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('_osint_entities','_osint_links','_osint_sources','_osint_mentions')", null)
            .use { it.moveToFirst(); it.getInt(0) == 4 }

    private fun upsertEntity(db: SQLiteDatabase, e: JSONObject, now: Long): Pair<Long, Boolean> {
        val name = e.optString("name").trim().take(MAX_NAME)
        require(name.isNotEmpty()) { "An entity needs a name" }
        val type = entityType(e.optString("type"))
        val key = key(type, name)
        val aliases = e.optJSONArray("aliases")?.let { a -> (0 until a.length()).map { a.optString(it).trim().take(MAX_NAME) }.filter { it.isNotEmpty() } }.orEmpty()
        val attributes = e.optJSONObject("attributes") ?: JSONObject()
        val existing = db.rawQuery("SELECT id, aliases, attributes FROM _osint_entities WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) Triple(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty()) else null
        }
        if (existing == null) {
            val id = db.insertOrThrow("_osint_entities", null, ContentValues().apply {
                put("type", type); put("name", name); put("key", key)
                put("aliases", JSONArray(aliases.distinct()).toString()); put("attributes", attributes.toString())
                put("first_seen", now); put("updated", now)
            })
            return id to true
        }
        val (id, oldAliases, oldAttributes) = existing
        val mergedAliases = (runCatching { JSONArray(oldAliases) }.getOrDefault(JSONArray()).let { a -> (0 until a.length()).map { a.optString(it) } } + aliases)
            .distinctBy { it.lowercase() }
        val mergedAttributes = runCatching { JSONObject(oldAttributes) }.getOrDefault(JSONObject()).also { m -> attributes.keys().forEach { m.put(it, attributes.get(it)) } }
        db.update("_osint_entities", ContentValues().apply {
            put("aliases", JSONArray(mergedAliases).toString()); put("attributes", mergedAttributes.toString()); put("updated", now)
        }, "id = ?", arrayOf(id.toString()))
        return id to false
    }

    /** A link's end by name («Іван Петров» or «person:Іван Петров»), an alias included; a new name becomes an entity of type «other». */
    private fun endpoint(db: SQLiteDatabase, raw: String, now: Long): Long {
        val text = raw.trim()
        require(text.isNotEmpty()) { "A link needs both ends" }
        val typed = text.substringBefore(':', "").takeIf { it.lowercase() in TYPES }
        val name = if (typed != null) text.substringAfter(':').trim() else text
        if (typed != null) db.rawQuery("SELECT id FROM _osint_entities WHERE key = ?", arrayOf(key(typed.lowercase(), name))).use { if (it.moveToFirst()) return it.getLong(0) }
        db.rawQuery("SELECT id FROM _osint_entities WHERE lower(name) = lower(?) ORDER BY id LIMIT 1", arrayOf(name)).use { if (it.moveToFirst()) return it.getLong(0) }
        // An alias: aliases are a JSON array of names.
        db.rawQuery("SELECT id, aliases FROM _osint_entities WHERE aliases LIKE ?", arrayOf("%" + name.replace("%", "") + "%")).use { c ->
            while (c.moveToNext()) {
                val a = runCatching { JSONArray(c.getString(1)) }.getOrDefault(JSONArray())
                if ((0 until a.length()).any { a.optString(it).equals(name, true) }) return c.getLong(0)
            }
        }
        return upsertEntity(db, JSONObject().put("type", typed ?: "other").put("name", name), now).first
    }

    private fun sourceId(db: SQLiteDatabase, url: String, details: JSONObject?, now: Long): Long {
        val u = url.trim().take(2000)
        require(u.isNotEmpty()) { "A source needs a url" }
        db.rawQuery("SELECT id FROM _osint_sources WHERE url = ?", arrayOf(u)).use { c ->
            if (c.moveToFirst()) {
                val id = c.getLong(0)
                if (details != null) db.update("_osint_sources", ContentValues().apply {
                    details.optString("title").takeIf { it.isNotBlank() }?.let { put("title", it.take(MAX_NAME)) }
                    details.optString("published").takeIf { it.isNotBlank() }?.let { put("published", it.take(40)) }
                    details.optString("note").takeIf { it.isNotBlank() }?.let { put("note", it.take(MAX_TEXT)) }
                }.takeIf { it.size() > 0 } ?: return id, "id = ?", arrayOf(id.toString()))
                return id
            }
        }
        return db.insertOrThrow("_osint_sources", null, ContentValues().apply {
            put("url", u); put("title", details?.optString("title")?.take(MAX_NAME).orEmpty())
            put("published", details?.optString("published")?.take(40).orEmpty()); put("accessed", now)
            put("note", details?.optString("note")?.take(MAX_TEXT).orEmpty())
        })
    }

    private fun overview(db: SQLiteDatabase, type: String?): JSONObject {
        val filter = type?.trim()?.lowercase()?.takeIf { it in TYPES }
        val where = if (filter != null) " WHERE e.type = '$filter'" else ""
        return JSONObject()
            .put("totals", totals(db))
            .put("by_type", rows(db, "SELECT type, COUNT(*) AS n FROM _osint_entities GROUP BY type ORDER BY n DESC"))
            .put("most_connected", rows(db, "SELECT e.id, e.type, e.name, (SELECT COUNT(*) FROM _osint_links l WHERE l.from_id = e.id OR l.to_id = e.id) AS links " +
                "FROM _osint_entities e$where ORDER BY links DESC, e.updated DESC LIMIT 25"))
            .put("latest_links", rows(db, "SELECT a.name AS from_name, l.relation, b.name AS to_name, l.confidence, s.url AS source, l.date FROM _osint_links l " +
                "JOIN _osint_entities a ON a.id = l.from_id JOIN _osint_entities b ON b.id = l.to_id LEFT JOIN _osint_sources s ON s.id = l.source_id ORDER BY l.id DESC LIMIT 25"))
    }

    private fun neighbourhood(db: SQLiteDatabase, entity: String, depth: Int): JSONObject {
        val start = db.rawQuery("SELECT id FROM _osint_entities WHERE lower(name) = lower(?) OR CAST(id AS TEXT) = ? ORDER BY id LIMIT 1", arrayOf(entity.trim(), entity.trim()))
            .use { if (it.moveToFirst()) it.getLong(0) else null }
            ?: return JSONObject().put("error", "No entity named «$entity»").put("totals", totals(db))
        val seen = linkedSetOf(start)
        var frontier = setOf(start)
        val linkRows = JSONArray()
        val linkIds = mutableSetOf<Long>()
        repeat(depth) {
            if (frontier.isEmpty()) return@repeat
            val ids = frontier.joinToString(",")
            val next = mutableSetOf<Long>()
            db.rawQuery("SELECT l.id, l.from_id, l.to_id, a.name, l.relation, b.name, l.confidence, s.url, l.date FROM _osint_links l " +
                "JOIN _osint_entities a ON a.id = l.from_id JOIN _osint_entities b ON b.id = l.to_id LEFT JOIN _osint_sources s ON s.id = l.source_id " +
                "WHERE l.from_id IN ($ids) OR l.to_id IN ($ids) ORDER BY l.id LIMIT 200", null).use { c ->
                while (c.moveToNext()) {
                    if (linkIds.add(c.getLong(0))) linkRows.put(JSONObject().put("from", c.getString(3)).put("relation", c.getString(4)).put("to", c.getString(5))
                        .put("confidence", c.getString(6).orEmpty()).put("source", c.getString(7).orEmpty()).put("date", c.getString(8).orEmpty()))
                    listOf(c.getLong(1), c.getLong(2)).filter { it !in seen }.forEach { next += it }
                }
            }
            seen += next
            frontier = next
        }
        val entities = rows(db, "SELECT id, type, name, aliases, attributes FROM _osint_entities WHERE id IN (${seen.joinToString(",")})")
        val mentions = rows(db, "SELECT s.url, s.title, m.quote FROM _osint_mentions m JOIN _osint_sources s ON s.id = m.source_id WHERE m.entity_id = $start LIMIT 30")
        return JSONObject().put("entity_id", start).put("depth", depth).put("entities", entities).put("links", linkRows).put("sources_of_entity", mentions)
    }

    private fun totals(db: SQLiteDatabase) = JSONObject()
        .put("entities", count(db, "_osint_entities")).put("links", count(db, "_osint_links")).put("sources", count(db, "_osint_sources"))

    private fun count(db: SQLiteDatabase, table: String): Long = db.rawQuery("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); it.getLong(0) }

    private fun rows(db: SQLiteDatabase, sql: String): JSONArray = db.rawQuery(sql, null).use { c ->
        JSONArray().apply {
            while (c.moveToNext()) put(JSONObject().apply {
                for (i in 0 until c.columnCount) when (c.getType(i)) {
                    android.database.Cursor.FIELD_TYPE_INTEGER -> put(c.getColumnName(i), c.getLong(i))
                    android.database.Cursor.FIELD_TYPE_FLOAT -> put(c.getColumnName(i), c.getDouble(i))
                    android.database.Cursor.FIELD_TYPE_NULL -> put(c.getColumnName(i), JSONObject.NULL)
                    else -> put(c.getColumnName(i), c.getString(i))
                }
            })
        }
    }

    companion object {
        const val MAX_PER_NOTE = 200
        const val MAX_CHARS = 10_000
        private const val MAX_NAME = 300
        private const val MAX_TEXT = 1_000
        val TYPES = setOf("person", "organization", "account", "domain", "address", "phone", "email", "place", "event", "document", "vehicle", "other")
        private val CONFIDENCE = setOf("confirmed", "single_source", "unverified")

        internal fun entityType(raw: String): String = raw.trim().lowercase().let { t ->
            when (t) { "organisation", "org", "company" -> "organization"; "username", "profile" -> "account"; "website", "site", "url" -> "domain"; else -> t } }
            .takeIf { it in TYPES } ?: "other"

        internal fun key(type: String, name: String) = type + "|" + name.trim().lowercase()
        internal fun confidence(raw: String) = raw.trim().lowercase().replace(' ', '_').takeIf { it in CONFIDENCE } ?: "unverified"

        /** A graph answer cut to [MAX_CHARS]: lists shortened from their end, with how many were left out. */
        internal fun bounded(out: JSONObject): JSONObject {
            if (out.toString().length <= MAX_CHARS) return out
            val lists = out.keys().asSequence().filter { out.opt(it) is JSONArray }.toList()
            while (out.toString().length > MAX_CHARS) {
                val longest = lists.maxByOrNull { out.getJSONArray(it).length() } ?: break
                val a = out.getJSONArray(longest)
                if (a.length() <= 1) break
                a.remove(a.length() - 1)
                out.put("${longest}_cut", true)
            }
            return out
        }

        internal fun csv(rows: JSONArray, columns: List<String>): String = buildString {
            appendLine(columns.joinToString(","))
            for (i in 0 until rows.length()) {
                val r = rows.getJSONObject(i)
                appendLine(columns.joinToString(",") { col ->
                    val v = r.opt(col)?.takeIf { it != JSONObject.NULL }?.toString().orEmpty()
                    if (v.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + v.replace("\"", "\"\"") + "\"" else v
                })
            }
        }
    }
}
