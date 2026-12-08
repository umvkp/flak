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

/**
 * Temporary (incognito) chats. While open they work like any chat, but they never appear in the
 * drawer, search or backups and write no long-term memory. When the session ends — the user closes
 * the chat, or the app starts again after the process ended — the chat is deleted together with its
 * attachments, generated images, jobs, research, photo metadata and summaries. What its requests cost
 * stays in Usage, linked to no chat.
 */
@Singleton
class IncognitoChats
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val database: LumaDatabase,
    private val dao: LumaDao,
    private val characters: CharacterDao,
    private val runs: RunDao,
    private val prefs: Preferences,
    private val session: Session,
) {
    /** Deletes a temporary chat and everything it created. Normal chats are never touched. */
    suspend fun purge(conversationId: String, cancel: suspend (String) -> Unit = {}) {
        val c = dao.conversation(conversationId) ?: return
        if (!c.incognito) return
        cancel(c.id)
        cancel(ChatEngine.ownVideoKey(c.id))
        // What its agents handed to others was written in temporary chats of their own.
        delegatedFrom(c.id).forEach { purge(it, cancel) }
        withContext(Dispatchers.IO) {
            val owned = database.withTransaction {
                val target = dao.conversation(conversationId)?.takeIf { it.incognito } ?: return@withTransaction emptyList()
                val history = dao.history(target.id)
                val libraryItems = dao.libraryItemsForConversation(target.id)
                val files = (history.flatMap { filesOf(it) } + attachmentPaths(target.draftAttachments) + libraryItems.map { it.path } + temporaryImages(target.id)).distinct()
                val otherProtected = otherConversationProtectedPaths(target.id)
                // Never delete a character/agent reference, library item of another chat, or non-incognito generated image.
                val protectedPaths = (
                    characters.allReferencePaths() +
                        dao.allAgentReferencePaths() +
                        dao.libraryItems().first().filter { it.conversationId != target.id }.map { it.path } +
                        dao.images().first().map { it.path } +
                        otherProtected
                    ).map(::canonical).toSet()
                val toDelete = files.filter { canonical(it) !in protectedPaths && isAppMedia(it) }
                if (toDelete.isNotEmpty()) toDelete.chunked(500).forEach { dao.deleteImagesAt(it) }
                dao.deleteLibraryItemsForConversation(target.id)
                // Spending is the user's record, not the chat's: its rows stay, detached from the deleted chat.
                dao.detachUsage(target.id)
                dao.deleteResearchFor(target.id)
                characters.deletePhotosFor(target.id)
                characters.deleteLoopsFor(target.id)
                runs.deleteFor(target.id)
                // Messages, visual state, snapshots and jobs go with the conversation (cascade).
                dao.delete(target)
                toDelete
            }
            prefs.forgetConversations(listOf(c.id))
            owned.forEach { path ->
                val file = File(path)
                dev.flak.ai.network.ImageInput.evict(file)
                runCatching { file.delete() }
            }
        }
    }

    private suspend fun delegatedFrom(conversationId: String): List<String> =
        dao.incognitoConversations().filter { chat ->
            chat.id != conversationId && dao.history(chat.id).any { m ->
                m.role == "user" && runCatching { JSONObject(m.meta).optJSONObject(dev.flak.ai.domain.agent.AgentDelegation.META)?.optString("conversationId") }.getOrNull() == conversationId
            }
        }.map { it.id }

    /** Every image made in the chat, also one whose message was regenerated or deleted: its snapshot still names it (DAT-07). */
    private suspend fun temporaryImages(conversationId: String): List<String> {
        val ids = database.openHelper.readableDatabase.query("SELECT images FROM VisualSnapshot WHERE conversationId = ?", arrayOf(conversationId)).use { c ->
            buildList { while (c.moveToNext()) runCatching { JSONArray(c.getString(0)) }.getOrNull()?.let { a -> repeat(a.length()) { add(a.optString(it)) } } }
        }
        return ids.distinct().mapNotNull { dao.image(it) }.filter { runCatching { JSONObject(it.metadata).optBoolean("incognito") }.getOrDefault(false) }.map { it.path }
    }

    private suspend fun otherConversationProtectedPaths(excludingConversationId: String): Set<String> {
        val out = HashSet<String>()
        val db = database.openHelper.readableDatabase
        db.query("SELECT images, audio, meta FROM Message WHERE conversationId != ?", arrayOf(excludingConversationId)).use { cursor ->
            while (cursor.moveToNext()) {
                val m = Message(
                    conversationId = "",
                    role = "",
                    images = cursor.getString(0).orEmpty(),
                    audio = cursor.getString(1).orEmpty(),
                    meta = cursor.getString(2).orEmpty(),
                )
                out.addAll(filesOf(m))
            }
        }
        db.query("SELECT draftAttachments FROM Conversation WHERE id != ? AND draftAttachments != '[]' AND draftAttachments != ''", arrayOf(excludingConversationId)).use { cursor ->
            while (cursor.moveToNext()) {
                out.addAll(attachmentPaths(cursor.getString(0).orEmpty()))
            }
        }
        db.query("SELECT activeImage, pendingProposal FROM VisualState WHERE conversationId != ?", arrayOf(excludingConversationId)).use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0).orEmpty().substringAfter('|').takeIf { it.isNotBlank() }?.let { out.add(it) }
                val proposalRaw = cursor.getString(1).orEmpty()
                if (proposalRaw.isNotBlank() && proposalRaw != "{}") {
                    runCatching { JSONObject(proposalRaw) }.getOrNull()?.let { obj ->
                        fun collectStrings(node: Any?) {
                            when (node) {
                                is String -> node.substringAfter('|').takeIf { it.isNotBlank() }?.let { out.add(it) }
                                is JSONObject -> node.keys().forEach { k -> collectStrings(node.opt(k)) }
                                is JSONArray -> for (i in 0 until node.length()) collectStrings(node.opt(i))
                            }
                        }
                        collectStrings(obj)
                    }
                }
            }
        }
        db.query("SELECT attachments FROM GenerationJob WHERE conversationId != ? AND state NOT IN ('COMPLETED','FAILED','RECOVERY_REQUIRED','CANCELLED','INTERRUPTED') AND attachments != '[]' AND attachments != ''", arrayOf(excludingConversationId)).use { cursor ->
            while (cursor.moveToNext()) out.addAll(attachmentPaths(cursor.getString(0).orEmpty()))
        }
        runCatching { ImageDraft.decode(prefs.values.first()["imageDraft"]) }.getOrNull()?.references?.forEach {
            it.second.substringAfter('|').takeIf(String::isNotBlank)?.let(out::add)
        }
        return out
    }

    /**
     * At start: temporary chats of an ended session (process death, force stop) are removed.
     * Excludes both [Session.incognito] (set when a temporary chat is created via [Session.opened])
     * and [Session.current] (also set by the plain [Session.open], e.g. a notification tap reopening
     * a temporary conversation after the process died and `_incognito` hasn't been restored) — either
     * one marks a conversation as "currently open", and neither may be purged out from under the user.
     */
    suspend fun purgeEnded(cancel: suspend (String) -> Unit = {}) {
        val open = setOfNotNull(session.incognito.value, session.current.value)
        dao.incognitoConversations().filter { it.id !in open }.forEach { purge(it.id, cancel) }
    }

    private fun filesOf(m: Message): List<String> {
        val images = runCatching { JSONArray(m.images).let { a -> (0 until a.length()).map { a.getString(it).substringAfter('|') } } }.getOrDefault(emptyList())
        val metaObj = runCatching { JSONObject(m.meta.ifBlank { "{}" }) }.getOrNull()
        val docs = metaObj?.optJSONArray("files")?.let { a ->
            (0 until a.length()).flatMap { idx ->
                val obj = a.optJSONObject(idx) ?: return@flatMap emptyList()
                listOf(obj.optString("path"), obj.optString("originalPath")).filter { it.isNotBlank() }
            }
        }.orEmpty()
        val audio = runCatching { JSONObject(m.audio).optString("path") }.getOrDefault("").takeIf(String::isNotBlank)
        val video = metaObj?.optString("video")?.substringAfter('|')?.takeIf(String::isNotBlank)
        val sourceImage = metaObj?.optString("sourceImagePath")?.substringAfter('|')?.takeIf(String::isNotBlank)
        val attachedVideos = dev.flak.ai.domain.context.attachedVideos(m.meta).map { it.second }
        return images + docs + attachedVideos + listOfNotNull(audio, video, sourceImage)
    }

    private fun attachmentPaths(json: String): List<String> =
        runCatching {
            JSONArray(json).let { a ->
                (0 until a.length()).flatMap { idx ->
                    val obj = a.optJSONObject(idx) ?: return@flatMap emptyList()
                    listOf(
                        obj.optString("value").substringAfter('|'),
                        obj.optString("originalPath"),
                    ).filter { it.isNotBlank() }
                }
            }
        }.getOrDefault(emptyList())

    private fun canonical(path: String): String = runCatching { File(path).canonicalPath }.getOrDefault(path)

    private fun isAppMedia(path: String) = runCatching { File(path).canonicalFile.parentFile == File(context.filesDir, "media").canonicalFile }.getOrDefault(false)
}
