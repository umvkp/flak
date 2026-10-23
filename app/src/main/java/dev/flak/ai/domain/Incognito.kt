package dev.flak.ai.domain

import android.content.Context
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
 * attachments, generated images, jobs, research, photo metadata and summaries.
 */
@Singleton
class IncognitoChats
@Inject
constructor(
    @ApplicationContext private val context: Context,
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
        withContext(Dispatchers.IO) {
            val history = dao.history(c.id)
            val libraryItems = dao.libraryItemsForConversation(c.id)
            val files = (history.flatMap { filesOf(it) } + attachmentPaths(c.draftAttachments) + libraryItems.map { it.path }).distinct()
            // Never delete a character's own reference file, even if the chat pointed at it.
            val protectedPaths = characters.allReferencePaths().toSet() + dao.libraryItems().first().map { it.path }
            val owned = files.filter { it !in protectedPaths && isAppMedia(it) }
            if (owned.isNotEmpty()) dao.deleteImagesAt(owned)
            dao.deleteLibraryItemsForConversation(c.id)
            dao.deleteUsageFor(c.id)
            dao.deleteResearchFor(c.id)
            characters.deletePhotosFor(c.id)
            characters.deleteLoopsFor(c.id)
            runs.deleteFor(c.id)
            prefs.removeWithPrefix("summary.${c.id}")
            prefs.removeWithPrefix("summaryState.${c.id}")
            // Messages, visual state, snapshots and jobs go with the conversation (cascade).
            dao.delete(c)
            owned.forEach { path ->
                val file = File(path)
                dev.flak.ai.network.ImageInput.evict(file)
                runCatching { file.delete() }
            }
        }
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
        val docs = runCatching { JSONObject(m.meta.ifBlank { "{}" }).optJSONArray("files")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("path")?.takeIf(String::isNotBlank) } } }.getOrNull().orEmpty()
        val audio = runCatching { JSONObject(m.audio).optString("path") }.getOrDefault("").takeIf(String::isNotBlank)
        val video = runCatching { JSONObject(m.meta).optString("video").substringAfter('|').takeIf(String::isNotBlank) }.getOrNull()
        val attachedVideos = dev.flak.ai.domain.context.attachedVideos(m.meta).map { it.second }
        return images + docs + attachedVideos + listOfNotNull(audio, video)
    }

    private fun attachmentPaths(json: String): List<String> =
        runCatching { JSONArray(json).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("value")?.substringAfter('|')?.takeIf(String::isNotBlank) } } }.getOrDefault(emptyList())

    private fun isAppMedia(path: String) = runCatching { File(path).canonicalFile.parentFile == File(context.filesDir, "media").canonicalFile }.getOrDefault(false)
}
