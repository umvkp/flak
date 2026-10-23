package dev.flak.ai.domain

import androidx.room.withTransaction
import dev.flak.ai.data.*
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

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
    /**
     * Whose memory «Очистити всю пам’ять і контекст» takes: each character's and agent's name with its records (CLEAN-01). Ksyusha's 77
     * records went with one tap on 21.10 (and twice more), and the dialog said only «пам’ять агентів і персонажів».
     */
    val memoryOwners: List<Pair<String, Int>> = emptyList(),
)

/** Bulk clean-up actions from Settings → Очистка. Each is separate; none deletes another entity class. */
@Singleton
class CleanupRepository
@Inject
constructor(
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
    suspend fun counts(): CleanupCounts =
        withContext(Dispatchers.IO) {
            database.openHelper.readableDatabase
                .query(
                    """SELECT (SELECT COUNT(*) FROM Conversation),
                    (SELECT COUNT(*) FROM Project),
                    (SELECT COUNT(*) FROM Conversation WHERE type='PROJECT'),
                    (SELECT COUNT(DISTINCT projectId || '/' || CASE WHEN source='' THEN name ELSE source END) FROM Document),
                    (SELECT COUNT(*) FROM Agent),
                    (SELECT COUNT(*) FROM Conversation WHERE type='AGENT'),
                    (SELECT COUNT(*) FROM Character),
                    (SELECT COUNT(*) FROM Conversation WHERE type='CHARACTER'),
                    (SELECT COUNT(*) FROM MemoryRecord),
                    (SELECT COUNT(*) FROM CharacterKnowledge)"""
                )
                .use { c ->
                    c.moveToFirst()
                    CleanupCounts(c.getInt(0), c.getInt(1), c.getInt(2), c.getInt(3), c.getInt(4), c.getInt(5), c.getInt(6), c.getInt(7), c.getInt(8), c.getInt(9))
                }
                .copy(memoryOwners = database.openHelper.readableDatabase.query(
                    """SELECT COALESCE(c.name, a.name, m.ownerId), COUNT(*) FROM MemoryRecord m
                    LEFT JOIN Character c ON m.ownerType = 'CHARACTER' AND c.id = m.ownerId
                    LEFT JOIN Agent a ON m.ownerType = 'AGENT' AND a.id = m.ownerId
                    WHERE m.ownerType IN ('CHARACTER', 'AGENT') GROUP BY m.ownerType, m.ownerId ORDER BY COUNT(*) DESC"""
                ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getInt(1)) } })
        }

    /** Deletes every conversation of every type (main, project, agent, character) with its messages. Owners stay. */
    suspend fun deleteAllChats(): Int {
        continuity.forgetInFlight()
        val all = dao.conversations().first()
        all.forEach { engine.cancelAndJoin(it.id) }
        // Messages, visual state and snapshots cascade with their conversation. CharacterPhoto does
        // not (it has no foreign key), so it is cleared explicitly — otherwise a character's photo
        // metadata survives "delete all chats" even though its owning chat is gone.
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
        return database.withTransaction { database.openHelper.writableDatabase.delete("CharacterKnowledge", null, null) }
    }

    suspend fun clearMemoryAndContext() {
        // Extraction still running for a chat read before this clear writes nothing after it, and a
        // turn still running (a photo, its scene) is stopped like «Видалити всі чати» stops it.
        continuity.forgetInFlight()
        engine.active.value.toList().forEach { engine.cancelAndJoin(it) }
        database.withTransaction {
            val db = database.openHelper.writableDatabase
            listOf("MemoryRecord", "CharacterState", "OpenLoop", "CharacterPhoto", "VisualState", "VisualSnapshot").forEach { db.execSQL("DELETE FROM `$it`") }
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
