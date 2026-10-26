package dev.flak.ai.domain.history

import android.content.Context
import dev.flak.ai.R
import dev.flak.ai.data.CharacterDao
import dev.flak.ai.data.Conversation
import dev.flak.ai.data.ConversationTitle
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.domain.files.Artifact
import dev.flak.ai.domain.files.FileArtifacts
import dev.flak.ai.domain.files.FileFormat
import dev.flak.ai.domain.files.FileNames
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The chat's archive read from the database with its speakers' names, and its export as a file: one owner for the chat
 * menu's «Експорт», the model's `export_conversation` and `chat_history` (HIST-01/02). A file is named by the chat's title
 * ([FileNames]), never by an id.
 */
@Singleton
class ConversationFiles @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context,
    private val dao: LumaDao,
    private val characters: CharacterDao,
) {
    data class Archive(val conversation: Conversation, val title: String, val entries: List<ConversationArchive.Entry>)

    suspend fun archive(conversationId: String): Archive = withContext(Dispatchers.IO) {
        val c = dao.conversation(conversationId) ?: throw IllegalArgumentException("No such chat")
        val names = ConversationArchive.Names(
            user = AppLanguageSettings.text(context, R.string.chat_vm_export_you),
            assistant = ConversationArchive.assistantName(c, c.characterId?.let { characters.character(it)?.name }, c.agentId?.let { dao.agent(it)?.name }),
        )
        Archive(c, title(c), ConversationArchive.entries(dao.history(c.id), names))
    }

    fun title(c: Conversation): String = ConversationTitle.shown(c.title, context)

    fun labels() = ArchiveExport.Labels(
        exported = text(R.string.export_exported_by),
        messages = text(R.string.export_messages_word),
        cleared = text(R.string.chat_context_cleared),
        image = text(R.string.export_attachment_image),
        file = text(R.string.export_attachment_file),
        video = text(R.string.export_attachment_video),
        voice = text(R.string.export_attachment_voice),
        noReply = text(R.string.export_no_reply),
    )

    /** The file's name: the chat's title with [format]'s extension, «Чат без назви» for an untitled chat. */
    fun fileName(title: String, format: FileFormat): String = FileNames.of(title, format.extension, text(R.string.export_untitled))

    /** The whole chat's bytes in [format], counted against the archive: for a file the user saves where they pick. */
    suspend fun render(conversationId: String, format: FileFormat): Pair<ByteArray, Int> = withContext(Dispatchers.IO) {
        val a = archive(conversationId)
        val result = ArchiveExport.render(format, a.title, a.entries, labels())
        result.text.toByteArray(Charsets.UTF_8) to result.messages
    }

    /** The whole chat as a file in FlaK's own files (it outlives the cache); what it holds is counted against the archive. */
    suspend fun export(conversationId: String, format: FileFormat): Pair<Artifact, Int> = withContext(Dispatchers.IO) {
        val a = archive(conversationId)
        val result = ArchiveExport.render(format, a.title, a.entries, labels())
        val bytes = result.text.toByteArray(Charsets.UTF_8)
        FileArtifacts.store(context.filesDir, fileName(a.title, format), format.mime, bytes) to result.messages
    }

    private fun text(id: Int) = AppLanguageSettings.text(context, id)
}
