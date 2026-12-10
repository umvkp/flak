package dev.flak.ai.data

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Owns operations that must preserve the whole project graph, not individual UI rows. */
class ProjectRepository
@Inject
constructor(private val database: LumaDatabase, @ApplicationContext private val context: Context) {
    private val dao
        get() = database.dao()

    private fun ui(id: Int, vararg args: Any) = dev.flak.ai.data.AppLanguageSettings.text(context, id, *args)

    suspend fun duplicate(id: String): Project =
        database.withTransaction {
            val original = dao.project(id) ?: error(ui(dev.flak.ai.R.string.project_missing))
            val copy =
                original.copy(id = uid(), name = original.name + " · " + ui(dev.flak.ai.R.string.copy_suffix), archived = false)
            dao.save(copy)
            val agentIds =
                dao.projectAgents(id).associate { agent ->
                    val newId = uid()
                    // DAT-08/11 (audit 9.5.0): the copy's avatar and files are its own; shared, deleting one took the other's.
                    dao.save(agent.copy(id = newId, projectId = copy.id, avatar = dev.flak.ai.domain.copyOwnerAvatar(context, agent.avatar)))
                    dev.flak.ai.domain.copyAgentReferences(context, database, agent.id, newId)
                    agent.id to newId
                }
            // Characters copy configuration, canon and instructions only — never state or memories.
            database.characters().let { chars ->
                database.query(androidx.sqlite.db.SimpleSQLiteQuery("SELECT id FROM Character WHERE projectId=?", arrayOf(id))).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                }.forEach { characterId ->
                    chars.character(characterId)?.let { chars.save(it.copy(id = uid(), projectId = copy.id, avatar = dev.flak.ai.domain.copyOwnerAvatar(context, it.avatar), created = System.currentTimeMillis(), updated = System.currentTimeMillis())) }
                }
            }
            dao.projectDocuments(id).forEach {
                dao.saveDocument(it.copy(id = uid(), projectId = copy.id))
            }
            dao.projectConversations(id).forEach { conversation ->
                if (conversation.incognito) return@forEach
                val newChat =
                    when (conversation.kind) {
                        ConversationType.PROJECT -> conversation.copy(id = uid(), projectId = copy.id, ownerId = copy.id)
                        ConversationType.AGENT ->
                            agentIds[conversation.ownerId]?.let { conversation.copy(id = uid(), projectId = copy.id, ownerId = it) }
                        // Character histories are relationship memory: not cloned with the workspace.
                        else -> null
                    } ?: return@forEach
                dao.save(newChat)
                dao.history(conversation.id).forEach { message ->
                    dao.save(
                        message.copy(
                            id = uid(),
                            conversationId = newChat.id,
                            status =
                                if (message.status in activeStatuses) "Cancelled"
                                else message.status,
                        )
                    )
                }
            }
            // Usage is historical billing data and must not be duplicated with a conversation.
            copy
        }

    /**
     * Deletes the workspace, its own project chats and knowledge. Agents and characters of the
     * project are detached (kept, with their chats) unless [deleteMembers] is set. Conversations
     * owned by anything outside the project are never touched.
     */
    suspend fun delete(id: String, deleteMembers: Boolean = false) {
        val deletedCharacterIds = mutableListOf<String>()
        val deletedFiles = mutableListOf<String>()
        database.withTransaction {
            dao.project(id)?.let { project ->
                dao.ownerConversations(ConversationType.PROJECT.name, id).forEach { dao.deleteChat(it.id) }
                val db = database.openHelper.writableDatabase
                dao.projectAgents(id).forEach { agent ->
                    if (deleteMembers) {
                        db.query("SELECT path FROM AgentReference WHERE agentId=?", arrayOf(agent.id)).use { c ->
                            while (c.moveToNext()) deletedFiles += c.getString(0).orEmpty()
                        }
                        if ('/' in agent.avatar || '\\' in agent.avatar) deletedFiles += agent.avatar
                        dao.ownerConversations(ConversationType.AGENT.name, agent.id).forEach { dao.deleteChat(it.id) }
                        database.memory().deleteOwner("AGENT", agent.id)
                        dao.delete(agent)
                    } else {
                        dao.save(agent.copy(projectId = null))
                        db.execSQL("UPDATE Conversation SET projectId=NULL WHERE type='AGENT' AND ownerId=?", arrayOf(agent.id))
                    }
                }
                val characterIds =
                    db.query("SELECT id FROM Character WHERE projectId=?", arrayOf(id)).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                characterIds.forEach { cid ->
                    val chars = database.characters()
                    val character = chars.character(cid) ?: return@forEach
                    if (deleteMembers) {
                        chars.references(cid).forEach { deletedFiles += it.path }
                        dev.flak.ai.domain.character.CharacterAvatarStore.path(character.avatar)?.let { deletedFiles += it }
                        dao.ownerConversations(ConversationType.CHARACTER.name, cid).forEach { dao.deleteChat(it.id) }
                        database.memory().deleteOwner("CHARACTER", cid)
                        chars.deleteLoops(cid)
                        dev.flak.ai.domain.character.CharacterSources.owner(cid).let { owner ->
                            dao.deleteProjectFts(owner)
                            dao.deleteProjectDocuments(owner)
                        }
                        // CharacterPhoto has no cascading foreign key (its rows are metadata, not
                        // owned by Room's Character/Conversation graph), so every character-deleting
                        // path must clear it itself — same as OwnerRepository.deleteCharacter.
                        db.execSQL("DELETE FROM CharacterPhoto WHERE characterId=?", arrayOf(cid))
                        chars.delete(character)
                        deletedCharacterIds += cid
                    } else {
                        chars.save(character.copy(projectId = null))
                        db.execSQL("UPDATE Conversation SET projectId=NULL WHERE type='CHARACTER' AND ownerId=?", arrayOf(cid))
                    }
                }
                // Any remaining rows that only used the project for grouping lose the link.
                db.execSQL("UPDATE Conversation SET projectId=NULL WHERE projectId=?", arrayOf(id))
                db.execSQL("UPDATE Research SET projectId=NULL WHERE projectId=?", arrayOf(id))
                dao.deleteProjectFts(id)
                dao.deleteProjectDocuments(id)
                dao.delete(project)
            }
        }
        if (deletedFiles.isNotEmpty() || deletedCharacterIds.isNotEmpty()) {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                deletedFiles.forEach { path ->
                    val file = java.io.File(path)
                    dev.flak.ai.network.ImageInput.evict(file)
                    runCatching { file.delete() }
                }
                deletedCharacterIds.forEach { cid ->
                    runCatching { dev.flak.ai.domain.launch.AppShortcuts.removeCharacter(context, cid) }
                }
            }
        }
    }

    suspend fun deleteDocument(document: Document) =
        database.withTransaction {
            dao.deleteDocumentFts(document.id)
            dao.deleteDocument(document)
        }

    /** Self-contained archive: keys/headers are not read; media paths are made portable. */
    suspend fun export(id: String, destination: Uri) =
        withContext(Dispatchers.IO) {
            val media = linkedMapOf<String, File>()
            val mediaDir = File(context.filesDir, "media").canonicalFile
            fun portablePath(rawPath: String): String {
                if (rawPath.isBlank()) return rawPath
                val file = runCatching { File(rawPath).canonicalFile }.getOrNull() ?: return rawPath
                if (file.parentFile == mediaDir && file.isFile) {
                    val entry = "media/${file.name}"
                    media[entry] = file
                    return entry
                }
                return rawPath
            }
            /** Null: the file was deleted (in the Library); the message is exported without it. */
            fun portable(value: String): String? {
                if (!value.contains('|') || value.startsWith("data:")) return value
                val mime = value.substringBefore('|')
                val file = File(value.substringAfter('|')).canonicalFile
                if (file.parentFile != mediaDir || !file.isFile) return null
                val entry = "media/${file.name}"
                media[entry] = file
                return "$mime|$entry"
            }
            fun array(values: List<JSONObject>) = JSONArray(values)
            val data =
                database.withTransaction {
                    val project = dao.project(id) ?: error(ui(dev.flak.ai.R.string.project_missing))
                    val allProjectChats = dao.projectConversations(id)
                    val chats = allProjectChats.filter { !it.incognito }
                    val incognitoChatIds = allProjectChats.filter { it.incognito }.map { it.id }.toSet()
                    val chatIds = chats.map { it.id }.toSet()
                    val db = database.openHelper.readableDatabase
                    fun records(table: String, field: String, value: String): List<JSONObject> {
                        return db.query("SELECT * FROM $table WHERE $field=?", arrayOf(value))
                            .use { cursor ->
                                buildList {
                                    while (cursor.moveToNext()) {
                                        val row = JSONObject()
                                        for (column in 0 until cursor.columnCount) row.put(
                                            cursor.getColumnName(column),
                                            when (cursor.getType(column)) {
                                                android.database.Cursor.FIELD_TYPE_NULL ->
                                                    JSONObject.NULL
                                                android.database.Cursor.FIELD_TYPE_INTEGER ->
                                                    cursor.getLong(column)
                                                android.database.Cursor.FIELD_TYPE_FLOAT ->
                                                    cursor.getDouble(column)
                                                else -> cursor.getString(column)
                                            },
                                        )
                                        add(row)
                                    }
                                }
                            }
                    }
                    val conversations =
                        records("Conversation", "projectId", id)
                            .filter { it.optString("id") in chatIds }
                            .onEach { row ->
                                val attachments = JSONArray(row.getString("draftAttachments"))
                                val kept = (0 until attachments.length()).map { attachments.getJSONObject(it) }.filter { a -> portable(a.getString("value"))?.let { a.put("value", it) } != null }
                                kept.forEach { a -> a.optString("originalPath").takeIf { it.isNotBlank() }?.let { a.put("originalPath", portablePath(it)) } }
                                row.put("draftAttachments", JSONArray(kept).toString())
                            }
                    val messages =
                        chats
                            .flatMap { records("Message", "conversationId", it.id) }
                            .onEach { row ->
                                val images = JSONArray(row.getString("images"))
                                row.put("images", JSONArray((0 until images.length()).mapNotNull { portable(images.getString(it)) }).toString())
                                if (row.has("audio")) {
                                    runCatching { JSONObject(row.optString("audio", "{}")) }.getOrNull()?.let { audio ->
                                        audio.optString("path").takeIf { it.isNotBlank() }?.let { audio.put("path", portablePath(it)) }
                                        row.put("audio", audio.toString())
                                    }
                                }
                                if (row.has("meta")) {
                                    runCatching { JSONObject(row.optString("meta", "{}").ifBlank { "{}" }) }.getOrNull()?.let { meta ->
                                        meta.optJSONArray("files")?.let { files ->
                                            for (i in 0 until files.length()) files.optJSONObject(i)?.let { f ->
                                                f.optString("path").takeIf { it.isNotBlank() }?.let { f.put("path", portablePath(it)) }
                                                f.optString("originalPath").takeIf { it.isNotBlank() }?.let { f.put("originalPath", portablePath(it)) }
                                            }
                                        }
                                        meta.optJSONArray("videos")?.let { videos ->
                                            for (i in 0 until videos.length()) videos.optJSONObject(i)?.let { v ->
                                                v.optString("path").takeIf { it.isNotBlank() }?.let { v.put("path", portablePath(it)) }
                                            }
                                        }
                                        meta.optString("video").takeIf { it.isNotBlank() }?.let { v ->
                                            meta.put("video", if ('|' in v) portable(v) else portablePath(v))
                                        }
                                        meta.optString("sourceImagePath").takeIf { it.isNotBlank() }?.let { p ->
                                            meta.put("sourceImagePath", if ('|' in p) portable(p) else portablePath(p))
                                        }
                                        row.put("meta", meta.toString())
                                    }
                                }
                            }
                    // Include explicitly referenced external agents as context, while preserving
                    // their IDs.
                    val agents =
                        (dao.projectAgents(id) +
                                chats.mapNotNull { it.agentId?.let { a -> dao.agent(a) } })
                            .distinctBy { it.id }
                    JSONObject()
                        .put("format", "FlaK project")
                        .put("version", 1)
                        .put("schema", LATEST_VERSION)
                        .put("project", records("Project", "id", project.id).single())
                        .put("conversations", array(conversations))
                        .put("messages", array(messages))
                        .put("agents", array(agents.flatMap { records("Agent", "id", it.id) }))
                        .put("documents", array(records("Document", "projectId", id)))
                        .put(
                            "usage",
                            array(
                                (records("Usage", "projectId", id) + chats.flatMap { records("Usage", "conversationId", it.id) })
                                    .filter { it.optString("conversationId") !in incognitoChatIds }
                                    .distinctBy { it.optString("id") },
                            ),
                        )
                }
            context.contentResolver.openOutputStream(destination)?.use { output ->
                ZipOutputStream(output).use { zip ->
                    zip.putNextEntry(ZipEntry("project.json"))
                    zip.write(data.toString().toByteArray())
                    zip.closeEntry()
                    media.forEach { (name, file) ->
                        zip.putNextEntry(ZipEntry(name))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            } ?: error(ui(dev.flak.ai.R.string.project_export_open_failed))
        }

    private val activeStatuses = setOf("Connecting", "Preparing", "Streaming", "ToolCall", "Thinking") // Z1-05: a copied reply still thinking spun for ever
}
