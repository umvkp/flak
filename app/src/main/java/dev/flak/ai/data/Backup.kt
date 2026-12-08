package dev.flak.ai.data

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** [busy]: an export or an import is running, whichever screen started it. */
@Singleton
class Backup
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val database: LumaDatabase,
    private val preferences: Preferences,
) {
    val busy = MutableStateFlow(false)

    suspend fun export(uri: Uri) =
        withContext(Dispatchers.IO) {
            var opened = false
            try {
                write(uri) { opened = true }
            } catch (e: Throwable) {
                // The document was made before the export began: an empty or a cut one must not pass for a backup.
                if (opened || isEmpty(uri)) runCatching { delete(uri) }
                throw e
            }
        }

    private fun isEmpty(uri: Uri) = runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize == 0L } }.getOrNull() == true

    private fun delete(uri: Uri) {
        if (uri.scheme == "file") File(requireNotNull(uri.path)).delete()
        else if (android.provider.DocumentsContract.isDocumentUri(context, uri)) android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri)
    }

    private suspend fun write(uri: Uri, opened: () -> Unit) =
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
            var temporary: List<String> = emptyList()
            database.runInTransaction {
                temporary = db.query("SELECT id FROM Conversation WHERE incognito = 1").use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                val list = temporary.joinToString(",") { "'" + it.replace("'", "''") + "'" }
                fun filter(table: String): String {
                    val columns = db.query("PRAGMA table_info(`$table`)").use { c -> buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) } }
                    return when {
                        table == "Conversation" -> " WHERE incognito = 0"
                        table == "GeneratedImage" -> " WHERE metadata NOT LIKE '%\"incognito\":true%'"
                        temporary.isEmpty() -> ""
                        "conversationId" in columns -> " WHERE conversationId IS NULL OR conversationId NOT IN ($list)"
                        "runId" in columns -> " WHERE runId IN (SELECT id FROM AgentRun WHERE conversationId IS NULL OR conversationId NOT IN ($list))"
                        "researchId" in columns -> " WHERE researchId IN (SELECT id FROM Research WHERE conversationId IS NULL OR conversationId NOT IN ($list))"
                        else -> ""
                    }
                }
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
            val avatarDir = File(context.filesDir, "character-avatars").canonicalFile
            val allowedFiles = mutableSetOf<String>()
            val allowedAvatars = mutableSetOf<String>()
            fun allow(path: String) {
                val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return
                if (file.parentFile == mediaDir && file.isFile) allowedFiles += file.name
            }
            fun allowAvatar(value: String) {
                val avatarPath = dev.flak.ai.domain.character.CharacterAvatarStore.path(value)
                if (avatarPath != null) {
                    val file = runCatching { File(avatarPath).canonicalFile }.getOrNull()
                    if (file != null && file.parentFile == avatarDir && file.isFile) allowedAvatars += file.name
                } else {
                    allow(value)
                }
            }
            fun allowAttachment(value: String) {
                if (value.isBlank() || value.startsWith("data:")) return
                allow(if (value.contains('|')) value.substringAfter('|') else value)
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
            listOf("Agent", "Character").forEach { table -> each(table) { allowAvatar(it.optString("avatar")) } }
            each("Conversation") { row ->
                val drafts = runCatching { JSONArray(row.optString("draftAttachments", "[]")) }.getOrNull() ?: JSONArray()
                for (i in 0 until drafts.length()) drafts.optJSONObject(i)?.let { allowAttachment(it.optString("value")); it.optString("originalPath").takeIf(String::isNotBlank)?.let(::allow) }
            }
            each("Message") { row ->
                runCatching { JSONObject(row.optString("audio", "{}")).optString("path") }.getOrNull()?.let(::allow)
                val images = runCatching { JSONArray(row.optString("images", "[]")) }.getOrNull() ?: JSONArray()
                for (i in 0 until images.length()) allowAttachment(images.optString(i))
                val meta = runCatching { JSONObject(row.optString("meta", "{}") ) }.getOrNull()
                val files = meta?.optJSONArray("files")
                if (files != null) for (i in 0 until files.length()) files.optJSONObject(i)?.let { allow(it.optString("path")); it.optString("originalPath").takeIf(String::isNotBlank)?.let(::allow) }
                // VIDEO-01: the user's attached videos travel with their turn.
                val videos = meta?.optJSONArray("videos")
                if (videos != null) for (i in 0 until videos.length()) videos.optJSONObject(i)?.let { allow(it.optString("path")) }
                meta?.optString("video")?.takeIf(String::isNotBlank)?.let(::allowAttachment)
                meta?.optString("sourceImagePath")?.takeIf(String::isNotBlank)?.let(::allowAttachment)
            }
            each("VisualState") { allowAttachment(it.optString("activeImage")) }
            val stream =
                context.contentResolver.openOutputStream(uri)
                    ?: error("Cannot open backup destination")
            opened()
            ZipOutputStream(stream).use { zip ->
                zip.putNextEntry(ZipEntry("data.json"))
                zip.bufferedWriter().let { BackupJson.write(bundle, it); it.flush() }
                zip.closeEntry()
                File(context.filesDir, "media")
                    .listFiles()
                    ?.filter { it.isFile && it.name in allowedFiles }
                    ?.forEach { file ->
                        zip.putNextEntry(ZipEntry("media/${file.name}"))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                File(context.filesDir, "character-avatars")
                    .listFiles()
                    ?.filter { it.isFile && it.name in allowedAvatars }
                    ?.forEach { file ->
                        zip.putNextEntry(ZipEntry("character-avatars/${file.name}"))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
            }
        }
}
