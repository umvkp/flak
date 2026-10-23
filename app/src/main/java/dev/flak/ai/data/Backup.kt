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
            // Include only files referenced by exported rows. A sweep of files/media also picks up
            // unsent temporary drafts, original documents and files left by interrupted imports.
            val mediaDir = File(context.filesDir, "media").canonicalFile
            val allowedFiles = mutableSetOf<String>()
            fun allow(path: String) {
                val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return
                if (file.parentFile == mediaDir && file.isFile) allowedFiles += file.name
            }
            fun allowAttachment(value: String) {
                if (!value.startsWith("data:") && value.contains('|')) allow(value.substringAfter('|'))
            }
            fun rows(table: String) = bundle.optJSONArray(table) ?: JSONArray()
            fun each(table: String, visit: (JSONObject) -> Unit) {
                val records = rows(table)
                for (i in 0 until records.length()) visit(records.getJSONObject(i))
            }
            listOf("GeneratedImage", "LibraryItem", "CharacterReference", "AgentReference").forEach { table ->
                each(table) { allow(it.optString("path")) }
            }
            each("Project") { allow(it.optString("icon")) }
            listOf("Agent", "Character").forEach { table -> each(table) { allow(it.optString("avatar")) } }
            each("Conversation") { row ->
                val drafts = runCatching { JSONArray(row.optString("draftAttachments", "[]")) }.getOrNull() ?: JSONArray()
                for (i in 0 until drafts.length()) drafts.optJSONObject(i)?.let { allowAttachment(it.optString("value")); it.optString("originalPath").takeIf(String::isNotBlank)?.let(::allow) }
            }
            each("Message") { row ->
                runCatching { JSONObject(row.optString("audio", "{}")).optString("path") }.getOrNull()?.let(::allow)
                val images = runCatching { JSONArray(row.optString("images", "[]")) }.getOrNull() ?: JSONArray()
                for (i in 0 until images.length()) allowAttachment(images.optString(i))
                val files = runCatching { JSONObject(row.optString("meta", "{}")).optJSONArray("files") }.getOrNull()
                if (files != null) for (i in 0 until files.length()) files.optJSONObject(i)?.let { allow(it.optString("path")); it.optString("originalPath").takeIf(String::isNotBlank)?.let(::allow) }
                // VIDEO-01: the user's attached videos travel with their turn.
                val videos = runCatching { JSONObject(row.optString("meta", "{}")).optJSONArray("videos") }.getOrNull()
                if (videos != null) for (i in 0 until videos.length()) videos.optJSONObject(i)?.let { allow(it.optString("path")) }
            }
            each("VisualState") { allowAttachment(it.optString("activeImage")) }
            val stream =
                context.contentResolver.openOutputStream(uri)
                    ?: error("Cannot open backup destination")
            ZipOutputStream(stream).use { zip ->
                zip.putNextEntry(ZipEntry("data.json"))
                zip.write(bundle.toString().toByteArray())
                zip.closeEntry()
                File(context.filesDir, "media")
                    .listFiles()
                    ?.filter { it.isFile && it.name in allowedFiles }
                    ?.forEach { file ->
                        zip.putNextEntry(ZipEntry("media/${file.name}"))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
            }
        }
}
