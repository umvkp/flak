package dev.flak.ai.data

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class Backup
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val database: LumaDatabase,
    private val preferences: Preferences,
) {
    suspend fun export(uri: Uri) =
        withContext(Dispatchers.IO) {
            val tables = BackupRestore.TABLES
            val bundle =
                JSONObject()
                    .put("format", "FlaK backup")
                    .put("version", 1)
                    .put("schema", LATEST_VERSION)
                    .put("created", System.currentTimeMillis())
            // Credentials live in a separate encrypted store, which is deliberately never read
            // here.
            val db = database.openHelper.readableDatabase
            // Temporary (incognito) chats and everything they produced are never backed up.
            val temporary = db.query("SELECT id FROM Conversation WHERE incognito = 1").use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            val skippedFiles = mutableSetOf<String>()
            if (temporary.isNotEmpty()) {
                val marks = temporary.joinToString(",") { "?" }
                db.query("SELECT images, meta FROM Message WHERE conversationId IN ($marks)", temporary.toTypedArray()).use { c ->
                    while (c.moveToNext()) {
                        runCatching { JSONArray(c.getString(0)).let { a -> (0 until a.length()).forEach { i -> skippedFiles += java.io.File(a.getString(i).substringAfter('|')).name } } }
                        runCatching { JSONObject(c.getString(1)).optJSONArray("files")?.let { a -> (0 until a.length()).forEach { i -> skippedFiles += java.io.File(a.getJSONObject(i).optString("path")).name } } }
                    }
                }
            }
            fun filter(table: String): String {
                if (temporary.isEmpty()) return ""
                val list = temporary.joinToString(",") { "'" + it.replace("'", "''") + "'" }
                val columns = db.query("PRAGMA table_info(`$table`)").use { c -> buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) } }
                return when {
                    table == "Conversation" -> " WHERE incognito = 0"
                    table == "GeneratedImage" -> " WHERE metadata NOT LIKE '%\"incognito\":true%'"
                    "conversationId" in columns -> " WHERE conversationId IS NULL OR conversationId NOT IN ($list)"
                    else -> ""
                }
            }
            database.runInTransaction {
                for (table in tables) {
                    val records = JSONArray()
                    db.query("SELECT * FROM $table" + filter(table)).use { cursor
                        ->
                        while (cursor.moveToNext()) {
                            val row = JSONObject()
                            for (i in 0 until cursor.columnCount) row.put(
                                cursor.getColumnName(i),
                                when (cursor.getType(i)) {
                                    android.database.Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                                    android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                                    android.database.Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
                                    else -> cursor.getString(i)
                                },
                            )
                            records.put(row)
                        }
                    }
                    bundle.put(table, records)
                }
            }
            bundle.put("settings", JSONObject(preferences.values.first().filterKeys { key -> temporary.none { key.endsWith(it) } }))
            val stream =
                context.contentResolver.openOutputStream(uri)
                    ?: error("Cannot open backup destination")
            ZipOutputStream(stream).use { zip ->
                zip.putNextEntry(ZipEntry("data.json"))
                zip.write(bundle.toString().toByteArray())
                zip.closeEntry()
                File(context.filesDir, "media")
                    .listFiles()
                    ?.filter { it.isFile && it.name !in skippedFiles }
                    ?.forEach { file ->
                        zip.putNextEntry(ZipEntry("media/${file.name}"))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
            }
        }
}
