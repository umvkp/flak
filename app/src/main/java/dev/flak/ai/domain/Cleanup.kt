package dev.flak.ai.domain

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.*
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What each Settings → Очистка action would touch; shown in its confirmation. */
data class CleanupCounts(
    val chats: Int = 0,
    val projects: Int = 0,
    val projectChats: Int = 0,
    val projectFiles: Int = 0,
    val agents: Int = 0,
    val agentChats: Int = 0,
    val characters: Int = 0,
    val characterChats: Int = 0,
    val memories: Int = 0,
    val webKnowledge: Int = 0,
    val unusedMedia: Int = 0,
    val unusedMediaBytes: Long = 0L,
    /** Of [unusedMedia]: her photos of deleted chats; once their files go she no longer knows them as hers (PHOTO-OWN-01). */
    val unusedCharacterPhotos: Int = 0,
    /**
     * Whose memory «Очистити всю пам’ять і контекст» takes: each character's and agent's name with its records (CLEAN-01). Character 1's 77
     * records went with one tap on 21.10 (and twice more), and the dialog said only «пам’ять агентів і персонажів».
     */
    val memoryOwners: List<Pair<String, Int>> = emptyList(),
)

/** Bulk clean-up actions from Settings → Очистка. Each is separate; none deletes another entity class. */
@Singleton
class CleanupRepository
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val database: LumaDatabase,
    private val dao: LumaDao,
    private val characters: CharacterDao,
    private val owners: OwnerRepository,
    private val projects: ProjectRepository,
    private val engine: ChatEngine,
    private val session: Session,
    private val preferences: Preferences,
    private val continuity: dev.flak.ai.domain.character.ContinuityEngine,
) {
    /**
     * What «Очистити зайві медіафайли» takes: the gallery rows of chats that no longer exist (a picture made for a turn
     * whose message is gone, a Library item whose chat is gone) with their files, and files in `files/media` nothing
     * names. Never the Images studio's pictures (made with no chat turn, so no `turnId`): they are the user's gallery,
     * shown in «Зображення» and the Library, not something left over (9.3.8 deleted every picture no message named, the
     * whole studio with it). Never what a message, draft, photo snapshot, avatar, reference, project icon or a kept
     * gallery row names, and never a file younger than [ORPHAN_GRACE_MS] (a save in progress). A character photo of a
     * deleted chat goes with its file, and she no longer knows it as hers when it is sent back (PHOTO-OWN-01 reads the
     * file): the confirmation says so ([CleanupCounts.unusedCharacterPhotos]).
     */
    private data class UnusedMediaScan(
        val keptNames: Set<String>,
        val generatedIds: List<String>,
        val libraryIds: List<String>,
        val characterPhotos: Int,
        val orphanFiles: Int,
        val filesToDelete: List<File>,
        val totalBytes: Long,
    ) {
        val itemCount: Int get() = generatedIds.size + libraryIds.size + orphanFiles
    }

    private suspend fun scanUnusedMedia(now: Long = System.currentTimeMillis()): UnusedMediaScan {
        val db = database.openHelper.readableDatabase
        val mediaDir = File(context.filesDir, "media").canonicalFile
        val kept = mutableSetOf<String>()
        val keptImageIds = HashSet<String>()

        fun nameIn(path: String): String? {
            if (path.isBlank()) return null
            val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
            return file.name.takeIf { file.parentFile == mediaDir }
        }
        fun markFile(path: String) { nameIn(path)?.let { kept += it } }
        fun markAttachment(value: String) {
            if (value.isBlank() || value.startsWith("data:")) return
            markFile(if (value.contains('|')) value.substringAfter('|') else value)
        }
        fun markArray(raw: String) {
            if (raw.isBlank() || raw == "[]") return
            runCatching { JSONArray(raw) }.getOrNull()?.let { arr ->
                for (i in 0 until arr.length()) {
                    when (val item = arr.opt(i)) {
                        is String -> markAttachment(item)
                        is JSONObject -> {
                            markAttachment(item.optString("value"))
                            markFile(item.optString("path"))
                            markFile(item.optString("originalPath"))
                        }
                    }
                }
            }
        }
        fun markJsonStrings(node: Any?) {
            when (node) {
                is String -> markAttachment(node)
                is JSONObject -> node.keys().forEach { k -> markJsonStrings(node.opt(k)) }
                is JSONArray -> for (i in 0 until node.length()) markJsonStrings(node.opt(i))
            }
        }

        val messageIds = HashSet<String>()
        db.query("SELECT id, images, audio, meta FROM Message").use { c ->
            while (c.moveToNext()) {
                messageIds += c.getString(0)
                markArray(c.getString(1).orEmpty())
                val audioRaw = c.getString(2).orEmpty()
                if (audioRaw.isNotBlank() && audioRaw != "{}") runCatching { JSONObject(audioRaw).optString("path") }.getOrNull()?.let(::markFile)
                val metaRaw = c.getString(3).orEmpty()
                if (metaRaw.isNotBlank() && metaRaw != "{}") {
                    runCatching { JSONObject(metaRaw) }.getOrNull()?.let { meta ->
                        meta.optJSONArray("files")?.let { files ->
                            for (i in 0 until files.length()) files.optJSONObject(i)?.let {
                                markFile(it.optString("path"))
                                markFile(it.optString("originalPath"))
                            }
                        }
                        meta.optJSONArray("videos")?.let { videos ->
                            for (i in 0 until videos.length()) videos.optJSONObject(i)?.let { markFile(it.optString("path")) }
                        }
                        markAttachment(meta.optString("video"))
                        markAttachment(meta.optString("sourceImagePath"))
                    }
                }
            }
        }
        val conversationIds = HashSet<String>()
        db.query("SELECT id, draftAttachments FROM Conversation").use { c ->
            while (c.moveToNext()) {
                conversationIds += c.getString(0)
                val drafts = c.getString(1).orEmpty()
                if (drafts.isBlank() || drafts == "[]") continue
                runCatching { JSONArray(drafts) }.getOrNull()?.let { list ->
                    for (i in 0 until list.length()) list.optJSONObject(i)?.let {
                        markAttachment(it.optString("value"))
                        markFile(it.optString("originalPath"))
                    }
                }
            }
        }
        runCatching { ImageDraft.decode(preferences.values.first()["imageDraft"]) }.getOrNull()?.references?.forEach {
            markAttachment(it.second)
        }
        db.query("SELECT attachments FROM GenerationJob WHERE state NOT IN ('COMPLETED','FAILED','RECOVERY_REQUIRED','CANCELLED','INTERRUPTED') AND attachments != '[]' AND attachments != ''").use { c ->
            while (c.moveToNext()) markArray(c.getString(0).orEmpty())
        }
        listOf(
            "SELECT path FROM CharacterReference",
            "SELECT path FROM AgentReference",
            "SELECT avatar FROM Character WHERE avatar != ''",
            "SELECT avatar FROM Agent WHERE avatar != ''",
            "SELECT icon FROM Project WHERE icon != ''",
        ).forEach { sql -> db.query(sql).use { c -> while (c.moveToNext()) markFile(c.getString(0).orEmpty()) } }
        db.query("SELECT activeImage, activeImageId, pendingProposal FROM VisualState WHERE activeImage != '' OR activeImageId != '' OR (pendingProposal != '' AND pendingProposal != '{}')").use { c ->
            while (c.moveToNext()) {
                markAttachment(c.getString(0).orEmpty())
                c.getString(1).orEmpty().takeIf { it.isNotBlank() }?.let { keptImageIds += it }
                val proposalRaw = c.getString(2).orEmpty()
                if (proposalRaw.isNotBlank() && proposalRaw != "{}") {
                    runCatching { JSONObject(proposalRaw) }.getOrNull()?.let { markJsonStrings(it) }
                }
            }
        }
        // A photo's snapshot names GeneratedImage.id values a later «ще одне»/edit reads as the previous photo.
        db.query("SELECT conversationId, images FROM VisualSnapshot").use { c ->
            while (c.moveToNext()) if (c.getString(0) in conversationIds) {
                val raw = c.getString(1).orEmpty()
                markArray(raw)
                runCatching { JSONArray(raw) }.getOrNull()?.let { arr ->
                    for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { keptImageIds += it }
                }
            }
        }

        // Gallery rows: a row is taken only when its chat is gone and nothing above names its file.
        val generated = mutableListOf<Pair<String, String?>>()
        db.query("SELECT id, path, metadata FROM GeneratedImage").use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = nameIn(c.getString(1).orEmpty())
                val turnId = runCatching { JSONObject(c.getString(2).orEmpty().ifBlank { "{}" }).optString("turnId") }.getOrDefault("")
                if (id in keptImageIds || (name != null && name in kept)) { name?.let { kept += it }; continue }
                // No turn: the studio's picture, or a chat picture whose turn is still here — the gallery keeps both.
                if (turnId.isBlank() || turnId in messageIds) { name?.let { kept += it }; continue }
                generated += id to name
            }
        }
        val library = mutableListOf<Pair<String, String?>>()
        db.query("SELECT id, path, conversationId FROM LibraryItem").use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = nameIn(c.getString(1).orEmpty())
                val chat = if (c.isNull(2)) null else c.getString(2)
                if (name != null && name in kept) continue
                if (chat != null && chat in conversationIds) { name?.let { kept += it }; continue }
                library += id to name
            }
        }
        // A file two rows share stays while one of them is kept.
        val generatedIds = generated.map { it.first }
        val libraryIds = library.map { it.first }
        val candidates = (generated + library).mapNotNull { it.second }.filter { it !in kept }.toSet()
        val characterPhotos = if (generatedIds.isEmpty()) 0 else {
            val ids = generatedIds.toHashSet()
            db.query("SELECT imageId FROM CharacterPhoto").use { c -> var n = 0; while (c.moveToNext()) if (c.getString(0) in ids) n++; n }
        }
        val files = linkedMapOf<String, File>()
        var orphans = 0
        val cutoff = now - ORPHAN_GRACE_MS
        mediaDir.listFiles()?.forEach { raw ->
            val file = runCatching { raw.canonicalFile }.getOrNull() ?: return@forEach
            if (!file.isFile || file.parentFile != mediaDir || file.name in kept) return@forEach
            when {
                file.name in candidates -> files[file.name] = file
                file.lastModified() < cutoff -> { files[file.name] = file; orphans++ }
            }
        }
        val toDelete = files.values.toList()
        return UnusedMediaScan(kept, generatedIds, libraryIds, characterPhotos, orphans, toDelete, toDelete.sumOf { it.length() })
    }

    suspend fun counts(): CleanupCounts =
        withContext(Dispatchers.IO) {
            val media = scanUnusedMedia()
            database.openHelper.readableDatabase
                .query(
                    """SELECT (SELECT COUNT(*) FROM Conversation),
                    (SELECT COUNT(*) FROM Project),
                    (SELECT COUNT(*) FROM Conversation WHERE type='PROJECT'),
                    (SELECT COUNT(DISTINCT projectId || '/' || CASE WHEN source='' THEN name ELSE source END) FROM Document WHERE projectId NOT LIKE 'character:%'),
                    (SELECT COUNT(*) FROM Agent),
                    (SELECT COUNT(*) FROM Conversation WHERE type='AGENT'),
                    (SELECT COUNT(*) FROM Character),
                    (SELECT COUNT(*) FROM Conversation WHERE type='CHARACTER'),
                    (SELECT COUNT(*) FROM MemoryRecord),
                    (SELECT COUNT(*) FROM CharacterKnowledge WHERE sourceUrl NOT LIKE 'study:%')"""
                )
                .use { c ->
                    c.moveToFirst()
                    CleanupCounts(
                        chats = c.getInt(0),
                        projects = c.getInt(1),
                        projectChats = c.getInt(2),
                        projectFiles = c.getInt(3),
                        agents = c.getInt(4),
                        agentChats = c.getInt(5),
                        characters = c.getInt(6),
                        characterChats = c.getInt(7),
                        memories = c.getInt(8),
                        webKnowledge = c.getInt(9),
                        unusedMedia = media.itemCount,
                        unusedMediaBytes = media.totalBytes,
                        unusedCharacterPhotos = media.characterPhotos,
                    )
                }
                .copy(memoryOwners = database.openHelper.readableDatabase.query(
                    """SELECT COALESCE(c.name, a.name, m.ownerId), COUNT(*) FROM MemoryRecord m
                    LEFT JOIN Character c ON m.ownerType = 'CHARACTER' AND c.id = m.ownerId
                    LEFT JOIN Agent a ON m.ownerType = 'AGENT' AND a.id = m.ownerId
                    WHERE m.ownerType IN ('CHARACTER', 'AGENT') GROUP BY m.ownerType, m.ownerId ORDER BY COUNT(*) DESC"""
                ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getInt(1)) } })
        }

    /**
     * Deletes what [scanUnusedMedia] finds: rows are read and deleted in one transaction, so a row a chat names in the
     * meantime is not taken; files go after, and only those no kept row names. Returns (items, bytes freed).
     */
    suspend fun clearUnusedMedia(): Pair<Int, Long> =
        withContext(Dispatchers.IO) {
            val mediaDir = File(context.filesDir, "media").canonicalFile
            val scan = database.withTransaction {
                val found = scanUnusedMedia()
                val db = database.openHelper.writableDatabase
                fun deleteByIds(table: String, col: String, ids: List<String>) {
                    ids.chunked(500).forEach { chunk ->
                        db.execSQL("DELETE FROM `$table` WHERE $col IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray())
                    }
                }
                deleteByIds("CharacterPhoto", "imageId", found.generatedIds)
                deleteByIds("GeneratedImage", "id", found.generatedIds)
                deleteByIds("LibraryItem", "id", found.libraryIds)
                found
            }
            var freed = 0L
            scan.filesToDelete.forEach { file ->
                val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return@forEach
                if (canonical.parentFile == mediaDir && canonical.name !in scan.keptNames && canonical.isFile) {
                    val length = canonical.length()
                    if (canonical.delete()) freed += length
                }
            }
            scan.itemCount to freed
        }

    companion object {
        /** A file this young may be a save in progress (an attachment being copied, a picture being written). */
        const val ORPHAN_GRACE_MS = 10 * 60_000L
    }

    /** Deletes every conversation of every type (main, project, agent, character) with its messages. Owners stay. */
    suspend fun deleteAllChats(): Int {
        continuity.forgetInFlight()
        val all = dao.conversations().first()
        all.forEach { engine.cancelAndJoin(it.id); engine.cancelAndJoin(ChatEngine.ownVideoKey(it.id)) }
        // Messages, visual state and snapshots cascade with their conversation. A character's photos stay hers, detached from
        // the deleted chat, as long as their pictures stay (PHOTO-OWN-01, Dao.detachChatPhotos).
        database.withTransaction { all.forEach { dao.deleteChat(it.id) } }
        preferences.forgetConversations(all.map { it.id })
        session.open(null)
        return all.size
    }

    /** Deletes every project with its chats and files; agents/characters of a project are kept, detached. */
    suspend fun deleteAllProjects(): Int {
        val all = dao.projects().first()
        all.forEach { projects.delete(it.id, deleteMembers = false) }
        return all.size
    }

    /** Agents with their memory and runs; characters are a separate entity and are not touched. */
    suspend fun deleteAllAgents(deleteChats: Boolean): Int {
        val all = dao.agents().first()
        all.forEach { owners.deleteAgent(it.id, deleteChats) }
        return all.size
    }

    /** Characters with canon, memory, state, open loops, references and photo metadata. */
    suspend fun deleteAllCharacters(deleteChats: Boolean): Int {
        val all = characters.characters().first()
        all.forEach { owners.deleteCharacter(it.id, deleteChats) }
        return all.size
    }

    /**
     * Clears accumulated memory and context: memory records (agents, characters), character state
     * and relationship, open loops, photo continuity metadata, conversation visual context and
     * snapshots, conversation summaries and project notes. Canon, instructions, profiles, chats,
     * API keys and provider settings are not touched.
     */
    /**
     * Deletes everything Web Learning stored, for every character: the knowledge facts with their
     * sources. Chats, memory, state, context, characters and each character's Web Learning switch stay.
     */
    suspend fun clearWebLearning(): Int {
        continuity.forgetInFlight()
        // Her notes of a studied source (GOAL-06) are no Web learning: they go with their source.
        return database.withTransaction { database.openHelper.writableDatabase.delete("CharacterKnowledge", "sourceUrl NOT LIKE 'study:%'", null) }
    }

    suspend fun clearMemoryAndContext() {
        // Extraction still running for a chat read before this clear writes nothing after it, and a
        // turn still running (a photo, its scene) is stopped like «Видалити всі чати» stops it.
        continuity.forgetInFlight()
        engine.active.value.toList().forEach { engine.cancelAndJoin(it) }
        database.withTransaction {
            val db = database.openHelper.writableDatabase
            // Her hidden aim's notes (GOAL-03) hold the user's own words; the engine reads no line before MEMORY_CLEARED_AT below.
            listOf("MemoryRecord", "CharacterState", "CharacterGoal", "OpenLoop", "CharacterPhoto", "VisualState", "VisualSnapshot").forEach { db.execSQL("DELETE FROM `$it`") }
            db.execSQL("UPDATE Project SET memory=''")
            // Only the extraction bookkeeping; per-chat memory settings chosen by the user stay. Everything the
            // chats hold so far counts as processed: removing the cursor made the next extraction read the
            // surviving chats' lines as new and write back the memory, state and positions just cleared.
            val at = System.currentTimeMillis()
            dao.conversations().first().forEach { c ->
                val config = runCatching { org.json.JSONObject(c.memoryConfig.ifBlank { "{}" }) }.getOrNull() ?: return@forEach
                config.put("lastExtraction", at)
                // Nor are the chats' earlier lines told in a character's other chats (CTX-03).
                config.put(dev.flak.ai.domain.character.MEMORY_CLEARED_AT, at)
                dao.memoryConfig(c.id, config.toString())
            }
        }
        preferences.removeWithPrefix("summary.", "summaryHash.", "summaryFormat.", "summaryState.")
    }
}
