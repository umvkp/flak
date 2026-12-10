package dev.flak.ai.data

import androidx.room.*
import java.util.UUID
import kotlinx.coroutines.flow.Flow

fun uid() = UUID.randomUUID().toString()

@Entity
data class ProviderEntity(
    @PrimaryKey val id: String = uid(),
    val name: String,
    val baseUrl: String,
    val protocol: String = "OPENAI",
    val modelsPath: String = "models",
    val chatPath: String = "chat/completions",
    val imagePath: String = "images/generations",
    val organization: String = "",
    val project: String = "",
)

@Entity(indices = [Index("projectId"), Index("updated"), Index(value = ["type", "ownerId"])])
data class Conversation(
    @PrimaryKey val id: String = uid(),
    /**
     * Sentinel for an untitled conversation. The display layer resolves this to a localized
     * "New chat" string; SQL comparisons use [UNTITLED] (not the localized display) so the
     * sentinel stays stable across locales and survives legacy rows written before this constant
     * existed (the legacy literal "Новий чат" is still recognized as the same sentinel).
     */
    val title: String = ConversationTitle.UNTITLED,
    /** [ConversationType] name; with [ownerId] this is the only source of conversation identity. */
    @ColumnInfo(defaultValue = "'MAIN'") val type: String = ConversationType.MAIN.name,
    /** MAIN → null, PROJECT → projectId, AGENT → agentId, CHARACTER → characterId. */
    val ownerId: String? = null,
    /** Workspace container (grouping and knowledge scope); equals ownerId for PROJECT chats. */
    val projectId: String? = null,
    val pinned: Boolean = false,
    val draft: String = "",
    @ColumnInfo(defaultValue = "'[]'") val draftAttachments: String = "[]",
    val updated: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0") val created: Long = System.currentTimeMillis(),
    /** Conversation-level model override ("providerId|modelId"), highest precedence. */
    @ColumnInfo(defaultValue = "''") val modelOverride: String = "",
    /** JSON: context strategy/limit overrides for this conversation. */
    @ColumnInfo(defaultValue = "'{}'") val contextConfig: String = "{}",
    /** JSON: memory overrides for this conversation (e.g. {"mode":"OFF"}). */
    @ColumnInfo(defaultValue = "'{}'") val memoryConfig: String = "{}",
    /** Bumped when owner instructions change, recorded on each answer for debugging. */
    @ColumnInfo(defaultValue = "0") val systemContextVersion: Int = 0,
    /** When the chat was pinned; pinned chats keep this order (activity never reorders them). */
    @ColumnInfo(defaultValue = "0") val pinnedAt: Long = 0,
    /**
     * Temporary chat: hidden from history, search and backups, writes no long-term memory and is
     * deleted with its files when the session ends (closing it, or the next app start).
     */
    @ColumnInfo(defaultValue = "0") val incognito: Boolean = false,
    /** JSON [ChatConfig]: this chat's own settings; absent keys follow the global defaults. */
    @ColumnInfo(defaultValue = "'{}'") val chatConfig: String = "{}",
) {
    val kind
        get() = ConversationType.of(type)

    /** Legacy accessor used by agent-aware code paths; derived, never stored separately. */
    val agentId
        get() = if (kind == ConversationType.AGENT) ownerId else null

    val characterId
        get() = if (kind == ConversationType.CHARACTER) ownerId else null

    companion object {
        fun main() = Conversation()

        fun project(projectId: String) = Conversation(type = ConversationType.PROJECT.name, ownerId = projectId, projectId = projectId)

        fun agent(agent: Agent) = Conversation(type = ConversationType.AGENT.name, ownerId = agent.id, projectId = agent.projectId, title = agent.name)

        /** A shared chat of [members] (character ids, in order) and the user; it has no owner. */
        fun room(title: String, members: List<String>) = Conversation(type = ConversationType.ROOM.name, title = title,
            chatConfig = ChatConfig(room = RoomSetup(members)).toJson())

        fun character(character: Character) =
            Conversation(type = ConversationType.CHARACTER.name, ownerId = character.id, projectId = character.projectId, title = character.name)
    }
}

@Entity(
    // (conversationId, created): the chat's newest messages come from the index in order. With the
    // conversationId index alone SQLite read and sorted the whole chat for recentMessages, and that query
    // re-runs on every streamed save (v26).
    indices = [Index(value = ["conversationId", "created"])],
    foreignKeys =
        [
            ForeignKey(
                entity = Conversation::class,
                parentColumns = ["id"],
                childColumns = ["conversationId"],
                onDelete = ForeignKey.CASCADE,
            )
        ],
)
data class Message(
    @PrimaryKey val id: String = uid(),
    val conversationId: String,
    val role: String,
    val text: String = "",
    val images: String = "[]",
    /** Local playable media metadata; text remains the canonical transcript. */
    @ColumnInfo(defaultValue = "'{}'") val audio: String = "{}",
    val status: String = "Completed",
    val diagnostics: String = "",
    val created: Long = System.currentTimeMillis(),
    /** Provider display name and model id that produced an assistant message. */
    @ColumnInfo(defaultValue = "''") val model: String = "",
    @ColumnInfo(defaultValue = "''") val provider: String = "",
    /** JSON: usage, ttftMs, latencyMs, finishReason, citations, errorKind, reasoning (bool only). */
    @ColumnInfo(defaultValue = "'{}'") val meta: String = "{}",
    /** User feedback on this (assistant) message: "" (none), "up", or "down". Local UI state only. */
    @ColumnInfo(defaultValue = "''") val feedback: String = "",
) {
    companion object {
        /** Role of the boundary `/clear` leaves: nothing before it is sent to a model again. */
        const val CONTEXT_RESET = "context_reset"
    }
}

/** Stable SQLite sequence for incremental conversation summaries. */
data class SummaryRow(@Embedded val message: Message, val seq: Long)

/** The reply that immediately followed a source user line, for provenance-only context filtering. */
data class SourceReplyMark(val sourceId: String, val sourceText: String, val replyMeta: String)

/** External-content FTS index kept in sync by Room triggers; originals stay in Message. */
@Fts4(contentEntity = Message::class)
@Entity(tableName = "message_fts")
data class MessageFts(val text: String)

@Entity
data class Project(
    @PrimaryKey val id: String = uid(),
    val name: String,
    val description: String = "",
    val instructions: String = "",
    val archived: Boolean = false,
    val textModel: String = "",
    val imageModel: String = "",
    val videoModel: String = "",
    @ColumnInfo(defaultValue = "''") val icon: String = "",
    @ColumnInfo(defaultValue = "0") val color: Long = 0,
    @ColumnInfo(defaultValue = "''") val researchModel: String = "",
    /** Optional persistent notes the user curates; added to context when memoryEnabled. */
    @ColumnInfo(defaultValue = "''") val memory: String = "",
    @ColumnInfo(defaultValue = "0") val memoryEnabled: Boolean = false,
    @ColumnInfo(defaultValue = "0") val created: Long = System.currentTimeMillis(),
)

@Entity(indices = [Index("projectId")])
data class Agent(
    @PrimaryKey val id: String = uid(),
    val name: String,
    val instruction: String,
    val model: String = "",
    val projectId: String? = null,
    val maxSteps: Int = 50,
    val tools: String = "project_search,calculator",
    @ColumnInfo(defaultValue = "''") val fallbackModel: String = "",
    @ColumnInfo(defaultValue = "'{}'") val parameters: String = "{}",
    @ColumnInfo(defaultValue = "''") val avatar: String = "",
    @ColumnInfo(defaultValue = "''") val description: String = "",
    /** conversation | project | none: which stored context the agent may reuse. */
    @ColumnInfo(defaultValue = "'conversation'") val memory: String = "conversation",
    /** JSON: http connector base URL, structured output schema, reasoning config. */
    @ColumnInfo(defaultValue = "'{}'") val config: String = "{}",
    /** Structured instruction sections JSON {IDENTITY, ROLE, GOAL, …}; compiled in fixed order. */
    @ColumnInfo(defaultValue = "'{}'") val sections: String = "{}",
    /** OFF | AUTOMATIC | MANUAL: long-term memory for this agent. */
    @ColumnInfo(defaultValue = "'MANUAL'") val memoryMode: String = "MANUAL",
    @ColumnInfo(defaultValue = "1") val instructionVersion: Int = 1,
    @ColumnInfo(defaultValue = "0") val updated: Long = System.currentTimeMillis(),
)

@Entity(primaryKeys = ["providerId", "id"])
data class ModelEntity(
    val providerId: String,
    val id: String,
    val name: String,
    val raw: String,
    val image: Boolean = false,
    val favorite: Boolean = false,
    val lastUsed: Long = 0,
)

@Entity(indices = [Index("projectId")])
data class Document(
    @PrimaryKey val id: String = uid(),
    val projectId: String,
    val name: String,
    val text: String,
    @ColumnInfo(defaultValue = "''") val source: String = "",
    @ColumnInfo(defaultValue = "0") val chunk: Int = 0,
    /** Base64 little-endian float32 vector; null when no embedding model was configured. */
    val embedding: String? = null,
    @ColumnInfo(defaultValue = "''") val embeddingModel: String = "",
)

/** A project file's size as SQL counts it (FILE-01). */
data class FileStat(val source: String, val parts: Int, val chars: Long, val embedded: Int)

/** Lightweight (id, name) SQL projection for Usage & filter labels. */
data class IdName(val id: String, val name: String)

/** Lightweight Conversation label projection for Usage breakdowns (avoids loading drafts & configs). */
data class ConversationLabelRow(
    val id: String,
    val title: String,
    val type: String,
    val ownerId: String?,
    val projectId: String?,
)

/** Lightweight Model price projection for Usage breakdowns. */
data class ModelPriceRow(
    val providerId: String,
    val id: String,
    val raw: String,
)

@Fts4
@Entity(tableName = "document_fts")
data class DocumentFts(
    val documentId: String,
    val projectId: String,
    val name: String,
    val text: String,
)

@Entity(indices = [Index("conversationId"), Index("created"), Index("projectId")])
data class Usage(
    @PrimaryKey val id: String = uid(),
    val conversationId: String,
    val provider: String,
    val model: String,
    val raw: String,
    val latencyMs: Long,
    val created: Long = System.currentTimeMillis(),
    val projectId: String? = null,
    @ColumnInfo(defaultValue = "0") val ttftMs: Long = 0,
    /** chat | image | research | embedding | summary */
    @ColumnInfo(defaultValue = "'chat'") val kind: String = "chat",
)

@Entity(indices = [Index("projectId")])
data class Research(
    @PrimaryKey val id: String = uid(),
    val question: String,
    val plan: String = "",
    val state: String = "Draft",
    val progress: String = "",
    val report: String = "",
    val sources: String = "[]",
    val providerId: String,
    val model: String,
    val maxSources: Int = 12,
    val timeoutMinutes: Int = 15,
    @ColumnInfo(defaultValue = "''") val findings: String = "",
    @ColumnInfo(defaultValue = "'[]'") val completedQueries: String = "[]",
    @ColumnInfo(defaultValue = "6") val maxSteps: Int = 6,
    @ColumnInfo(defaultValue = "32000") val tokenBudget: Int = 32000,
    val projectId: String? = null,
    @ColumnInfo(defaultValue = "0") val created: Long = System.currentTimeMillis(),
    /** ResearchConfig JSON (depth, limits, sources, instructions, models). */
    @ColumnInfo(defaultValue = "'{}'") val config: String = "{}",
    /** Resumable engine state: phase, wave, attempted tasks, gains, pending instructions. */
    @ColumnInfo(defaultValue = "'{}'") val checkpoint: String = "{}",
    /** Short answer; [report] is the full report. */
    @ColumnInfo(defaultValue = "''") val summary: String = "",
    @ColumnInfo(defaultValue = "''") val stopReason: String = "",
    /** Token/cost usage per role JSON. */
    @ColumnInfo(defaultValue = "'{}'") val usage: String = "{}",
    val parentId: String? = null,
    val conversationId: String? = null,
    @ColumnInfo(defaultValue = "0") val updated: Long = System.currentTimeMillis(),
    /** The user-created Agent driving this research as its planner/analyst, if any (null = Standard Deep Research). */
    val agentId: String? = null,
)

@Entity(indices = [Index("created")])
data class GeneratedImage(
    @PrimaryKey val id: String = uid(),
    val path: String,
    val prompt: String,
    val model: String,
    val metadata: String,
    val created: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "'{}'") val parameters: String = "{}",
    @ColumnInfo(defaultValue = "''") val providerId: String = "",
    @ColumnInfo(defaultValue = "'image/png'") val mime: String = "image/png",
    @ColumnInfo(defaultValue = "0") val width: Int = 0,
    @ColumnInfo(defaultValue = "0") val height: Int = 0,
    @ColumnInfo(defaultValue = "'[]'") val references: String = "[]",
)

/**
 * A general Library entry for content the [GeneratedImage] table doesn't own: today, images the
 * user imported into a chat (not AI-generated). `kind`/`source` are plain strings, not enums, so a
 * later migration can add a value without touching the schema. Deliberately excludes attached
 * documents: [ChatViewModel.attach] only keeps their extracted text on disk, not the original file,
 * so there is nothing real yet to list under the "Файли" filter — see [LibraryKind.FILE].
 */
@Entity(indices = [Index("created"), Index("conversationId")])
data class LibraryItem(
    @PrimaryKey val id: String = uid(),
    val path: String,
    val mime: String,
    val kind: String,
    val source: String,
    @ColumnInfo(defaultValue = "''") val displayName: String = "",
    @ColumnInfo(defaultValue = "0") val size: Long = 0,
    val conversationId: String? = null,
    val created: Long = System.currentTimeMillis(),
)

object LibraryKind {
    const val PHOTO = "photo"
    const val VIDEO = "video"
    const val FILE = "file"
}

/**
 * Sentinel for an untitled conversation. The display layer resolves this to a localized
 * "New chat" string; SQL comparisons use this constant (not the localized display) so the
 * sentinel stays stable across locales. The legacy literal "Новий чат" is still recognized
 * as the same sentinel for rows written before this constant existed.
 */
object ConversationTitle {
    const val UNTITLED = "Новий чат"
    /** Legacy alias kept for backward compatibility with rows written before the constant. */
    const val UNTITLED_LEGACY = "Новий чат"

    fun isUntitled(title: String) = title == UNTITLED || title == UNTITLED_LEGACY

    /** The title as shown outside Compose: the sentinel reads «New chat» in the app's language. */
    fun shown(title: String, context: android.content.Context) =
        if (isUntitled(title)) AppLanguageSettings.text(context, dev.flak.ai.R.string.shell_new_chat) else title
}

object LibrarySource {
    const val GENERATED = "generated"
    const val IMPORTED = "imported"
}

@Dao
interface LumaDao {
    @Query("SELECT * FROM ProviderEntity") fun providers(): Flow<List<ProviderEntity>>

    @Query("SELECT * FROM ProviderEntity WHERE id=:id")
    suspend fun provider(id: String): ProviderEntity?

    @Upsert suspend fun save(value: ProviderEntity)

    @Query("SELECT * FROM Conversation ORDER BY pinned DESC, pinnedAt DESC, updated DESC")
    fun conversations(): Flow<List<Conversation>>

    @Query("SELECT * FROM Conversation WHERE incognito = 1") suspend fun incognitoConversations(): List<Conversation>

    /** One chat's row: the open chat watched all chats and re-queried them on every write of any of them. */
    @Query("SELECT * FROM Conversation WHERE id=:id")
    fun conversationFlow(id: String): Flow<Conversation?>

    @Query("SELECT * FROM Conversation WHERE id=:id")
    suspend fun conversation(id: String): Conversation?

    @Upsert suspend fun save(value: Conversation)

    /**
     * Writes a changed copy of an existing chat. Never creates one: a copy read before the chat
     * was deleted (a background memory extraction, a settings change racing «Видалити всі чати»)
     * must not bring it back into Recents the way an upsert did.
     */
    @Update suspend fun update(value: Conversation): Int

    @Query("UPDATE Conversation SET memoryConfig=:config WHERE id=:id")
    suspend fun memoryConfig(id: String, config: String)

    @Query("UPDATE Conversation SET modelOverride=:modelRef WHERE id=:id")
    suspend fun modelOverride(id: String, modelRef: String)

    @Query("UPDATE Conversation SET title=CASE WHEN title='" + ConversationTitle.UNTITLED + "' OR title='" + ConversationTitle.UNTITLED_LEGACY + "' THEN :title ELSE title END, draft='', draftAttachments='[]', updated=:updated WHERE id=:id")
    suspend fun consumeDraft(id: String, title: String, updated: Long)

    @Query("UPDATE Conversation SET draft=:draft WHERE id=:id")
    suspend fun draft(id: String, draft: String)

    @Query("UPDATE Conversation SET draftAttachments=:attachments WHERE id=:id")
    suspend fun draftAttachments(id: String, attachments: String)

    /**
     * A deleted chat's photos stay hers, detached from it (`conversationId = ''`): the picture stays in the gallery, and when the
     * user sends it back she is told it is her photo (OwnPhotos). Deleted with its chat, Character 1 read two of her own photos as
     * another girl (PHOTO-OWN-01, backup 2026-11-04 00:12: «Це хто?», «ну яка це я»). A row goes only with its image.
     */
    @Query("UPDATE CharacterPhoto SET conversationId='' WHERE conversationId=:id")
    suspend fun detachChatPhotos(id: String)

    @Query("DELETE FROM OpenLoop WHERE conversationId=:id")
    suspend fun deleteChatLoops(id: String)

    @Query("DELETE FROM Conversation WHERE id=:id")
    suspend fun deleteConversationRow(id: String)

    /**
     * A new chat with its copied messages in one transaction (duplicate, branch): one write per message
     * left a half-copied chat when interrupted and woke every message observer once per row.
     */
    /**
     * An edited line: the tail it replaces goes and its new text is written in one transaction (CVM-11).
     * Deleted first and written last outside one, an interruption lost the old line, the new one and every reply.
     * [removed] null deletes everything of [fresh]'s chat from [from] on.
     */
    @Transaction
    suspend fun replaceTail(removed: List<Message>?, from: Long, fresh: Message) {
        if (removed != null) removed.forEach { delete(it) } else deleteFrom(fresh.conversationId, from)
        save(fresh)
    }

    @Transaction
    suspend fun copyChat(chat: Conversation, messages: List<Message>) {
        save(chat)
        messages.forEach { save(it) }
    }

    /** Agent runs of a chat (their steps cascade); AgentRun has no foreign key to the chat. */
    @Query("DELETE FROM AgentRun WHERE conversationId=:id")
    suspend fun deleteChatRuns(id: String)

    /** Runs of chats deleted before runs went with them. */
    @Query("DELETE FROM AgentRun WHERE conversationId NOT IN (SELECT id FROM Conversation)")
    suspend fun deleteOrphanRuns(): Int

    @Query("UPDATE LibraryItem SET conversationId=NULL WHERE conversationId=:id")
    suspend fun detachChatLibraryItems(id: String)

    /**
     * One chat with what has no foreign key to it — its open topics and runs — in one transaction (messages, visual state and
     * snapshots cascade); its photos and library items stay, detached ([detachChatPhotos], [detachChatLibraryItems]). Its owner stays.
     */
    @Transaction
    suspend fun deleteChat(id: String) {
        detachChatPhotos(id)
        detachChatLibraryItems(id)
        deleteChatLoops(id)
        deleteChatRuns(id)
        deleteConversationRow(id)
    }

    @Query("SELECT draftAttachments FROM Conversation WHERE id=:id")
    suspend fun draftAttachmentsOf(id: String): String?

    /**
     * Reads, changes and writes one chat's draft attachments in a transaction, so an addition from the
     * chat, the Images studio or the Library is never lost to another one made meanwhile. [transform]
     * returns null to leave the draft as it is. Returns what was written, or null.
     */
    @Transaction
    suspend fun editDraftAttachments(id: String, transform: (String) -> String?): String? {
        val raw = draftAttachmentsOf(id) ?: return null
        val next = transform(raw) ?: return null
        draftAttachments(id, next)
        return next
    }

    // One column at a time: a whole-row update from a copy read earlier (a rename dialog opened
    // seconds before, a settings change) undid what was written meanwhile — the memory-extraction
    // cursor, the draft cleared by Send, the pin.
    @Query("UPDATE Conversation SET title=:title WHERE id=:id")
    suspend fun renameConversation(id: String, title: String)

    @Query("UPDATE Conversation SET pinned=:pinned, pinnedAt=:pinnedAt WHERE id=:id")
    suspend fun pinConversation(id: String, pinned: Boolean, pinnedAt: Long)

    @Query("SELECT chatConfig FROM Conversation WHERE id=:id")
    suspend fun chatConfigOf(id: String): String?

    @Query("UPDATE Conversation SET chatConfig=:config WHERE id=:id")
    suspend fun chatConfig(id: String, config: String)

    @Query("UPDATE Conversation SET modelOverride=:modelRef, chatConfig=:config WHERE id=:id")
    suspend fun chatConfigAndModel(id: String, config: String, modelRef: String)

    /** Reads, changes and writes one chat's settings in a transaction; false when the chat is gone. */
    @Transaction
    suspend fun editChatConfig(id: String, transform: (ChatConfig) -> ChatConfig): Boolean {
        val raw = chatConfigOf(id) ?: return false
        chatConfig(id, transform(ChatConfig.parse(raw)).toJson())
        return true
    }

    @Query("UPDATE ModelEntity SET lastUsed=:time WHERE providerId=:provider AND id=:id")
    suspend fun touchModel(provider: String, id: String, time: Long)

    @Query("DELETE FROM ModelEntity WHERE providerId=:provider")
    suspend fun clearCatalog(provider: String)

    /** SCR-24: whether a file is shown in some chat (a message's pictures, videos or files name its path). */
    @Query("SELECT EXISTS(SELECT 1 FROM Message WHERE images LIKE '%' || :path || '%' OR meta LIKE '%' || :path || '%' LIMIT 1)")
    suspend fun fileInChats(path: String): Boolean

    /** SCR-12: the catalog FlaK read, not the models the user added by hand. */
    @Query("DELETE FROM ModelEntity WHERE providerId=:provider AND raw NOT LIKE '%\"_userConfigured\":true%'")
    suspend fun clearReadCatalog(provider: String)

    @Transaction
    suspend fun replaceCatalog(provider: String, models: List<ModelEntity>) {
        clearCatalog(provider)
        saveModels(models)
    }

    @Transaction
    suspend fun updateCatalogIfProviderExists(providerId: String, buildNext: (Map<String, ModelEntity>) -> List<ModelEntity>): Int {
        if (provider(providerId) == null) return -1
        val previous = catalog(providerId).associateBy { it.id }
        val next = buildNext(previous)
        replaceCatalog(providerId, next)
        return next.size
    }

    @Query("SELECT path FROM AgentReference")
    suspend fun allAgentReferencePaths(): List<String>

    @Delete suspend fun delete(value: Conversation)

    @Query("SELECT * FROM Message WHERE conversationId=:id ORDER BY created, rowid")
    fun messages(id: String): Flow<List<Message>>

    @Query("SELECT * FROM Message WHERE conversationId=:id ORDER BY created, rowid")
    suspend fun history(id: String): List<Message>

    @Query("SELECT EXISTS(SELECT 1 FROM Message WHERE conversationId=:id AND role='assistant' AND status='Completed' AND images!='[]' AND images!='' LIMIT 1)")
    suspend fun hasDeliveredImage(id: String): Boolean

    @Upsert suspend fun save(value: Message)

    @Query(
        "UPDATE Message SET status='Cancelled' WHERE status IN ('Streaming','Connecting','Preparing','ToolCall','Thinking') AND created < :before"
    )
    suspend fun recoverStreams(before: Long = System.currentTimeMillis())

    /** ENG-04: a tool card left running or awaiting a confirmation by a process that died is closed as cancelled. */
    @Query(
        "UPDATE Message SET text=REPLACE(REPLACE(text, '\"status\":\"running\"', '\"status\":\"cancelled\"'), '\"status\":\"pending\"', '\"status\":\"cancelled\"') " +
            "WHERE role='tool' AND created < :before AND (text LIKE '%\"status\":\"running\"%' OR text LIKE '%\"status\":\"pending\"%')"
    )
    suspend fun recoverToolRecords(before: Long = System.currentTimeMillis())

    @Query("UPDATE Conversation SET updated=:time WHERE id=:id")
    suspend fun touchConversation(id: String, time: Long)

    @Query("SELECT * FROM Message WHERE id=:id") suspend fun message(id: String): Message?

    @Query("UPDATE Message SET feedback=:feedback WHERE id=:id") suspend fun setFeedback(id: String, feedback: String)

    @Delete suspend fun delete(value: Message)

    @Query("DELETE FROM Message WHERE conversationId=:conversationId AND created>=:from")
    suspend fun deleteFrom(conversationId: String, from: Long)

    @Query(
        "SELECT Message.* FROM Message JOIN message_fts ON Message.rowid = message_fts.rowid WHERE message_fts MATCH :query AND Message.conversationId NOT IN (SELECT id FROM Conversation WHERE incognito = 1) ORDER BY Message.created DESC LIMIT 100"
    )
    suspend fun searchMessages(query: String): List<Message>

    @Query("SELECT * FROM Document WHERE projectId=:projectId AND embedding IS NOT NULL AND embeddingModel=:model")
    suspend fun embeddedDocuments(projectId: String, model: String): List<Document>

    @Query("UPDATE Document SET embedding=:vector, embeddingModel=:model WHERE id=:id")
    suspend fun saveEmbedding(id: String, vector: String, model: String)

    @Query("SELECT * FROM Research WHERE projectId=:projectId ORDER BY rowid DESC")
    fun projectResearch(projectId: String): Flow<List<Research>>

    @Delete suspend fun delete(value: Research)

    @Delete suspend fun delete(value: GeneratedImage)

    @Query("DELETE FROM GeneratedImage WHERE path IN (:paths)") suspend fun deleteImagesAt(paths: List<String>)

    /** What a closed temporary chat's requests cost stays, linked to no chat. No query deletes a Usage row. */
    @Query("UPDATE Usage SET conversationId='' WHERE conversationId=:id") suspend fun detachUsage(id: String)

    @Query("DELETE FROM Research WHERE conversationId=:id") suspend fun deleteResearchFor(id: String)

    @Query("SELECT * FROM GeneratedImage WHERE id=:id") suspend fun image(id: String): GeneratedImage?

    @Query("SELECT * FROM GeneratedImage WHERE path IN (:paths)") suspend fun imagesAtPaths(paths: List<String>): List<GeneratedImage>

    @Query("SELECT * FROM GeneratedImage WHERE id IN (:ids)") suspend fun images(ids: List<String>): List<GeneratedImage>

    /** The files of every image FlaK generated: what a reference is checked against (GeneratedReferences). */
    @Query("SELECT path FROM GeneratedImage") suspend fun generatedImagePaths(): List<String>

    /** Generated image paths belonging to [characterId], scoping per-turn SameBytes checks cleanly. */
    @Query("SELECT g.path FROM GeneratedImage g INNER JOIN CharacterPhoto cp ON cp.imageId = g.id WHERE cp.characterId = :characterId")
    suspend fun generatedImagePathsForCharacter(characterId: String): List<String>

    @Query("SELECT * FROM GeneratedImage WHERE metadata LIKE '%' || '\"turnId\":\"' || :turnId || '\"' || '%' ")
    suspend fun imagesForTurn(turnId: String): List<GeneratedImage>

    @Query("SELECT * FROM GeneratedImage WHERE metadata LIKE '%' || '\"imageRequestId\":\"' || :requestId || '\"' || '%' ")
    suspend fun imagesForImageRequest(requestId: String): List<GeneratedImage>

    @Query("SELECT * FROM Conversation WHERE projectId=:id AND incognito = 0 ORDER BY pinned DESC, pinnedAt DESC, updated DESC")
    fun projectChats(id: String): Flow<List<Conversation>>

    @Query("SELECT * FROM Agent WHERE projectId=:id ORDER BY name") fun projectAgentsFlow(id: String): Flow<List<Agent>>

    @Query("DELETE FROM ProviderEntity WHERE id=:id") suspend fun deleteProvider(id: String)

    @Query("SELECT COUNT(*) FROM Message") suspend fun messageCount(): Int

    @Query("SELECT * FROM Project ORDER BY name") fun projects(): Flow<List<Project>>

    @Query("SELECT * FROM Project WHERE id=:id") suspend fun project(id: String): Project?

    @Query("SELECT * FROM Conversation WHERE projectId=:id ORDER BY updated")
    suspend fun projectConversations(id: String): List<Conversation>

    @Query("SELECT * FROM Agent WHERE projectId=:id")
    suspend fun projectAgents(id: String): List<Agent>

    @Query("SELECT * FROM Document WHERE projectId=:id")
    suspend fun projectDocuments(id: String): List<Document>


    /** Keeps an agent's conversations as ordinary chats (explicit type change, no nullable heuristics). */
    @Query("UPDATE Conversation SET type='MAIN', ownerId=NULL WHERE type='AGENT' AND ownerId=:id")
    suspend fun detachAgent(id: String)

    @Query("UPDATE Conversation SET type='MAIN', ownerId=NULL, projectId=NULL WHERE type='CHARACTER' AND ownerId=:id")
    suspend fun detachCharacter(id: String)

    @Query("SELECT * FROM Conversation WHERE type=:type AND ownerId=:owner AND incognito = 0 ORDER BY pinned DESC, pinnedAt DESC, updated DESC")
    fun ownerChats(type: String, owner: String): Flow<List<Conversation>>

    @Query("SELECT * FROM Conversation WHERE type=:type AND ownerId=:owner")
    suspend fun ownerConversations(type: String, owner: String): List<Conversation>

    /** Every shared chat (ROOM-07): a member's other chats include the rooms she is in. */
    @Query("SELECT * FROM Conversation WHERE type='ROOM' AND incognito = 0")
    suspend fun rooms(): List<Conversation>

    /** Newest [limit] messages in chronological order: bounded work for very long chats. */
    @RewriteQueriesToDropUnusedColumns
    @Query("SELECT * FROM (SELECT *, rowid AS seq FROM Message WHERE conversationId=:id ORDER BY created DESC, rowid DESC LIMIT :limit) ORDER BY created, seq")
    fun recentMessages(id: String, limit: Int): Flow<List<Message>>

    /**
     * Newest [limit] messages the model may see, in insertion order: only what follows the
     * chat's last `/clear` ([Message.CONTEXT_RESET] row). Wall-clock timestamps may arrive out
     * of order (imports, skew, delayed writes); they must never make an older user turn outrank
     * the newly submitted request. The screen still keeps the full thread.
     */
    @RewriteQueriesToDropUnusedColumns
    @Query(
        "SELECT * FROM (SELECT *, rowid AS seq FROM Message WHERE conversationId=:id AND rowid > " +
            "COALESCE((SELECT MAX(rowid) FROM Message WHERE conversationId=:id AND role='context_reset'), 0) " +
            "ORDER BY rowid DESC LIMIT :limit) ORDER BY seq"
    )
    suspend fun recentHistory(id: String, limit: Int): List<Message>

    /** User and assistant messages strictly between [afterCreated] and [beforeCreated] after the last `/clear`. */
    @Query(
        "SELECT * FROM Message WHERE conversationId=:id AND role IN ('user','assistant') " +
            "AND created > :afterCreated AND created < :beforeCreated " +
            "AND rowid > COALESCE((SELECT MAX(rowid) FROM Message WHERE conversationId=:id AND role='context_reset'), 0) " +
            "ORDER BY created, rowid"
    )
    suspend fun turnsBetween(id: String, afterCreated: Long, beforeCreated: Long): List<Message>

    /** Latest user message after the chat's last `/clear`, unaffected by intervening tool rows. */
    @RewriteQueriesToDropUnusedColumns
    @Query(
        "SELECT *, rowid AS seq FROM Message WHERE conversationId=:id AND role='user' AND rowid > " +
            "COALESCE((SELECT MAX(rowid) FROM Message WHERE conversationId=:id AND role='context_reset'), 0) " +
            "ORDER BY rowid DESC LIMIT 1"
    )
    suspend fun latestUserMessage(id: String): Message?

    @Query("SELECT rowid FROM Message WHERE id=:id") suspend fun rowid(id: String): Long?

    /** Whether [messageId] follows the chat's last `/clear`, by the same rule as [recentHistory]. */
    @Query(
        "SELECT COUNT(*) FROM Message WHERE id=:messageId AND conversationId=:id AND rowid > " +
            "COALESCE((SELECT MAX(rowid) FROM Message WHERE conversationId=:id AND role='context_reset'), 0)"
    )
    suspend fun followsLastClear(id: String, messageId: String): Int

    @Query("SELECT * FROM Message WHERE id IN (:ids)") suspend fun messagesById(ids: List<String>): List<Message>

    @Query("""
        SELECT u.id AS sourceId, trim(u.text) AS sourceText,
               COALESCE((SELECT a.meta FROM Message a WHERE a.conversationId=u.conversationId AND a.role='assistant' AND a.rowid>u.rowid ORDER BY a.rowid LIMIT 1), '{}') AS replyMeta
        FROM Message u WHERE u.id IN (:ids) AND u.role='user'
    """)
    suspend fun replyMarksBySourceIds(ids: List<String>): List<SourceReplyMark>

    @Query("""
        SELECT u.id AS sourceId, trim(u.text) AS sourceText,
               a.meta AS replyMeta
        FROM Message u
        JOIN Conversation c ON c.id=u.conversationId
        JOIN Message a ON a.id=(SELECT m.id FROM Message m WHERE m.conversationId=u.conversationId AND m.role='assistant' AND m.rowid>u.rowid ORDER BY m.rowid LIMIT 1)
        WHERE c.type='CHARACTER' AND c.ownerId=:characterId AND u.role='user' AND a.meta LIKE '%speechMoment%'
    """)
    suspend fun heightenedUserTurnsForCharacter(characterId: String): List<SourceReplyMark>

    @Query("SELECT rowid FROM Message WHERE id=:id LIMIT 1")
    suspend fun messageRowid(id: String): Long?

    /** Changes a stored message's metadata only; a message deleted meanwhile stays deleted. */
    @Query("UPDATE Message SET meta=:meta WHERE id=:id") suspend fun messageMeta(id: String, meta: String)

    /** Eligible turns only; the extra row at [recentCount] is the newest turn to summarize. */
    @Query("SELECT Message.*, Message.rowid AS seq FROM Message WHERE conversationId=:id AND role IN ('user','assistant') AND text != '' AND Message.rowid > COALESCE((SELECT MAX(rowid) FROM Message WHERE conversationId=:id AND role='context_reset'), 0) ORDER BY Message.rowid DESC LIMIT :limit")
    suspend fun summaryWindow(id: String, limit: Int): List<SummaryRow>

    @Query("SELECT Message.*, Message.rowid AS seq FROM Message WHERE conversationId=:id AND role IN ('user','assistant') AND text != '' AND Message.rowid > :after AND Message.rowid <= :through AND Message.rowid > COALESCE((SELECT MAX(rowid) FROM Message WHERE conversationId=:id AND role='context_reset'), 0) ORDER BY Message.rowid LIMIT :limit")
    suspend fun summaryDelta(id: String, after: Long, through: Long, limit: Int): List<SummaryRow>

    /** Eligible turns up to [through] since the last `/clear`: the same rows [summaryDelta] can read. */
    @Query("SELECT COUNT(*) FROM Message WHERE conversationId=:id AND role IN ('user','assistant') AND text != '' AND Message.rowid <= :through AND Message.rowid > COALESCE((SELECT MAX(rowid) FROM Message WHERE conversationId=:id AND role='context_reset'), 0)")
    suspend fun summaryCoveredCount(id: String, through: Long): Int

    /** A small overlap migrates an existing legacy summary without replaying the entire history. */
    @Query("SELECT Message.*, Message.rowid AS seq FROM Message WHERE conversationId=:id AND role IN ('user','assistant') AND text != '' AND Message.rowid <= :through AND Message.rowid > COALESCE((SELECT MAX(rowid) FROM Message WHERE conversationId=:id AND role='context_reset'), 0) ORDER BY Message.rowid DESC LIMIT :limit")
    suspend fun summaryTail(id: String, through: Long, limit: Int): List<SummaryRow>

    @Query("SELECT * FROM Message WHERE conversationId=:id AND role='assistant' AND status='Completed' AND images!='[]' AND rowid > COALESCE((SELECT MAX(rowid) FROM Message WHERE conversationId=:id AND role='context_reset'), 0) ORDER BY created DESC, rowid DESC LIMIT 1")
    suspend fun latestDeliveredImage(id: String): Message?

    @Query("SELECT (SELECT rowid FROM Message WHERE id=:messageId AND conversationId=:conversationId) > COALESCE((SELECT MAX(rowid) FROM Message WHERE conversationId=:conversationId AND role='context_reset'), 0)")
    suspend fun deliveredAfterContextReset(conversationId: String, messageId: String): Boolean

    /** When the chat's last `/clear` was made; null: never. */
    @Query("SELECT MAX(created) FROM Message WHERE conversationId=:id AND role='context_reset'")
    suspend fun lastContextResetAt(id: String): Long?

    /** Replies since the last `/clear`, up to [through], whose meta names [key] (a pre-filter; the caller reads the value). */
    @Query("SELECT * FROM Message WHERE conversationId=:id AND role='assistant' AND created <= :through AND meta LIKE '%' || :key || '%' AND Message.rowid > COALESCE((SELECT MAX(rowid) FROM Message WHERE conversationId=:id AND role='context_reset'), 0)")
    suspend fun repliesWithMeta(id: String, through: Long, key: String): List<Message>

    @Query("SELECT COUNT(*) FROM Message WHERE conversationId=:id") suspend fun count(id: String): Int

    @Query("DELETE FROM document_fts WHERE projectId=:id") suspend fun deleteProjectFts(id: String)

    @Query("DELETE FROM Document WHERE projectId=:id")
    suspend fun deleteProjectDocuments(id: String)

    @Query("DELETE FROM document_fts WHERE documentId=:id")
    suspend fun deleteDocumentFts(id: String)

    @Delete suspend fun deleteDocument(document: Document)

    @Upsert suspend fun save(value: Project)

    @Delete suspend fun delete(value: Project)

    @Query("SELECT * FROM Agent ORDER BY name") fun agents(): Flow<List<Agent>>

    @Query("SELECT * FROM Agent WHERE id=:id") suspend fun agent(id: String): Agent?

    @Upsert suspend fun save(value: Agent)

    @Delete suspend fun delete(value: Agent)

    @Query("SELECT * FROM ModelEntity ORDER BY favorite DESC, lastUsed DESC, name")
    fun models(): Flow<List<ModelEntity>>

    @Upsert suspend fun saveModels(value: List<ModelEntity>)

    @Query("SELECT * FROM ModelEntity WHERE providerId=:providerId")
    suspend fun catalog(providerId: String): List<ModelEntity>

    @Query("UPDATE ModelEntity SET favorite=:favorite WHERE providerId=:provider AND id=:id")
    suspend fun favorite(provider: String, id: String, favorite: Boolean)

    @Query("SELECT * FROM Document WHERE projectId=:projectId")
    fun documents(projectId: String): Flow<List<Document>>

    @Query("SELECT * FROM Document WHERE projectId=:projectId ORDER BY chunk")
    suspend fun documentsOf(projectId: String): List<Document>

    @Insert suspend fun insert(value: Document)

    @Insert suspend fun insert(value: DocumentFts)

    @Transaction
    suspend fun saveDocument(value: Document) {
        insert(value)
        insert(DocumentFts(value.id, value.projectId, value.name, value.text))
    }

    /** A large file's parts saved together (FILE-01): one transaction a batch, never the whole file at once. */
    @Transaction
    suspend fun saveDocuments(values: List<Document>) = values.forEach { saveDocument(it) }

    /** Each file of a project with its size, counted in SQL: the screen and file_reader never load the text to count it (FILE-01). */
    @Query("SELECT CASE WHEN source = '' THEN (CASE WHEN instr(name, ' · ') > 0 THEN substr(name, 1, instr(name, ' · ') - 1) ELSE name END) ELSE source END AS source, COUNT(*) AS parts, SUM(LENGTH(text)) AS chars, SUM(CASE WHEN embedding IS NULL THEN 0 ELSE 1 END) AS embedded " +
        "FROM Document WHERE projectId=:id GROUP BY CASE WHEN source = '' THEN (CASE WHEN instr(name, ' · ') > 0 THEN substr(name, 1, instr(name, ' · ') - 1) ELSE name END) ELSE source END ORDER BY source COLLATE NOCASE")
    fun projectFiles(id: String): Flow<List<FileStat>>

    @Query("SELECT CASE WHEN source = '' THEN (CASE WHEN instr(name, ' · ') > 0 THEN substr(name, 1, instr(name, ' · ') - 1) ELSE name END) ELSE source END AS source, COUNT(*) AS parts, SUM(LENGTH(text)) AS chars, SUM(CASE WHEN embedding IS NULL THEN 0 ELSE 1 END) AS embedded " +
        "FROM Document WHERE projectId=:id GROUP BY CASE WHEN source = '' THEN (CASE WHEN instr(name, ' · ') > 0 THEN substr(name, 1, instr(name, ' · ') - 1) ELSE name END) ELSE source END ORDER BY source COLLATE NOCASE")
    suspend fun projectFileStats(id: String): List<FileStat>

    /** Parts [from]… of one file, in order (FILE-01). */
    @Query("SELECT * FROM Document WHERE projectId=:id AND CASE WHEN source = '' THEN (CASE WHEN instr(name, ' · ') > 0 THEN substr(name, 1, instr(name, ' · ') - 1) ELSE name END) ELSE source END = :file AND chunk >= :from ORDER BY chunk LIMIT :limit")
    suspend fun fileParts(id: String, file: String, from: Int, limit: Int): List<Document>

    @Query("SELECT * FROM Document WHERE id IN (:ids)")
    suspend fun documentsByIds(ids: List<String>): List<Document>

    @Query("DELETE FROM document_fts WHERE documentId IN (SELECT id FROM Document WHERE projectId=:id AND CASE WHEN source = '' THEN (CASE WHEN instr(name, ' · ') > 0 THEN substr(name, 1, instr(name, ' · ') - 1) ELSE name END) ELSE source END = :file)")
    suspend fun deleteFileFts(id: String, file: String)

    @Query("DELETE FROM Document WHERE projectId=:id AND CASE WHEN source = '' THEN (CASE WHEN instr(name, ' · ') > 0 THEN substr(name, 1, instr(name, ' · ') - 1) ELSE name END) ELSE source END = :file")
    suspend fun deleteFileRows(id: String, file: String)

    /** One file of a project, all its parts and their index entries. */
    @Transaction
    suspend fun deleteFile(id: String, file: String) { deleteFileFts(id, file); deleteFileRows(id, file) }

    @Transaction
    suspend fun replaceFileDocuments(id: String, file: String, values: List<Document>) {
        deleteFile(id, file)
        saveDocuments(values)
    }

    @Query(
        "SELECT * FROM document_fts WHERE document_fts MATCH :query AND projectId=:project LIMIT :limit"
    )
    suspend fun retrieve(query: String, project: String, limit: Int = 8): List<DocumentFts>

    @Query("SELECT * FROM Message WHERE text LIKE '%' || :query || '%' AND conversationId NOT IN (SELECT id FROM Conversation WHERE incognito = 1) LIMIT 100")
    suspend fun search(query: String): List<Message>

    @Query(
        "SELECT * FROM Document WHERE (name LIKE '%' || :query || '%' OR text LIKE '%' || :query || '%') AND projectId NOT LIKE 'character:%' LIMIT 100"
    )
    suspend fun searchDocuments(query: String): List<Document>

    @Insert suspend fun save(value: Usage)

    @Query("SELECT * FROM Usage ORDER BY created DESC") fun usage(): Flow<List<Usage>>

    @Query("SELECT * FROM Usage WHERE created >= :since ORDER BY created DESC") fun usageSinceFlow(since: Long): Flow<List<Usage>>

    @Query("SELECT * FROM Usage WHERE created >= :since ORDER BY created") suspend fun usageSince(since: Long): List<Usage>

    @Query("SELECT id, title, type, ownerId, projectId FROM Conversation WHERE incognito = 0") fun conversationLabels(): Flow<List<ConversationLabelRow>>

    @Query("SELECT id, name FROM Project ORDER BY name") fun projectNames(): Flow<List<IdName>>

    @Query("SELECT id, name FROM ProviderEntity") fun providerNames(): Flow<List<IdName>>

    @Query("SELECT providerId, id, raw FROM ModelEntity") fun modelPrices(): Flow<List<ModelPriceRow>>

    /** Every recorded request of one reply: the reply itself and its helper calls ([marker] is `"flak_turn":"<id>"`). */
    @Query("SELECT * FROM Usage WHERE conversationId=:conversationId AND raw LIKE '%' || :marker || '%' ORDER BY created")
    suspend fun usageOfTurn(conversationId: String, marker: String): List<Usage>

    /**
     * [usageOfTurn] plus the rows of agent runs this reply delegated (in their own chats; [rootMarker]
     * is `"flak_root_turn":"<id>"`), so a reply's cost includes the work it handed to other agents.
     */
    @Query("SELECT * FROM Usage WHERE (conversationId=:conversationId AND raw LIKE '%' || :marker || '%') OR raw LIKE '%' || :rootMarker || '%' ORDER BY created")
    suspend fun usageOfTurnTree(conversationId: String, marker: String, rootMarker: String): List<Usage>

    @Query("SELECT * FROM Usage WHERE (conversationId=:conversationId AND raw LIKE '%' || :marker || '%') OR raw LIKE '%' || :rootMarker || '%' ORDER BY created")
    fun usageOfTurnTreeFlow(conversationId: String, marker: String, rootMarker: String): Flow<List<Usage>>

    @Upsert suspend fun save(value: Research)

    @Query("SELECT * FROM Research ORDER BY rowid DESC") fun research(): Flow<List<Research>>

    @Query("SELECT * FROM Research WHERE id=:id") fun researchFlow(id: String): Flow<Research?>

    @Query("SELECT * FROM Research WHERE id=:id") suspend fun research(id: String): Research?

    /** Rows a previous process left mid-run (see [ResearchStatus.active]); checked against WorkManager's own truth on cold start. */
    @Query("SELECT * FROM Research WHERE state IN ('PLANNING','SEARCHING','READING','ANALYZING','VERIFYING','SYNTHESIZING','VALIDATING')")
    suspend fun activeResearch(): List<Research>

    @Insert suspend fun save(value: GeneratedImage)

    /** The gallery; images made in a temporary chat are not part of it. */
    @Query("SELECT * FROM GeneratedImage WHERE metadata NOT LIKE '%\"incognito\":true%' ORDER BY created DESC")
    fun images(): Flow<List<GeneratedImage>>

    @Insert suspend fun save(value: LibraryItem)

    @Query("SELECT * FROM LibraryItem WHERE conversationId IS NULL OR conversationId NOT IN (SELECT id FROM Conversation WHERE incognito = 1) ORDER BY created DESC")
    fun libraryItems(): Flow<List<LibraryItem>>

    @Query("SELECT * FROM LibraryItem WHERE conversationId = :conversationId")
    suspend fun libraryItemsForConversation(conversationId: String): List<LibraryItem>

    @Query("DELETE FROM LibraryItem WHERE conversationId = :conversationId")
    suspend fun deleteLibraryItemsForConversation(conversationId: String)

    @Delete suspend fun delete(value: LibraryItem)

    @Query("DELETE FROM LibraryItem WHERE id IN (:ids)") suspend fun deleteLibraryItems(ids: List<String>)
}

const val LATEST_VERSION = 29

@Database(
    entities =
        [
            ProviderEntity::class,
            Conversation::class,
            Message::class,
            Project::class,
            Agent::class,
            ModelEntity::class,
            Document::class,
            DocumentFts::class,
            MessageFts::class,
            Usage::class,
            Research::class,
            GeneratedImage::class,
            Character::class,
            CharacterState::class,
            CharacterGoal::class,
            CharacterKnowledge::class,
            MemoryRecord::class,
            MemoryFts::class,
            OpenLoop::class,
            CharacterReference::class,
            CharacterPhoto::class,
            AgentRun::class,
            AgentRunStep::class,
            dev.flak.ai.domain.research.ResearchQuery::class,
            dev.flak.ai.domain.research.ResearchSource::class,
            dev.flak.ai.domain.research.ResearchChunk::class,
            dev.flak.ai.domain.research.ResearchClaim::class,
            dev.flak.ai.domain.research.ResearchEvidence::class,
            dev.flak.ai.domain.research.ResearchContradiction::class,
            dev.flak.ai.domain.research.ResearchCitation::class,
            VisualState::class,
            VisualSnapshot::class,
            GenerationJob::class,
            AgentReference::class,
            LibraryItem::class,
        ],
    version = LATEST_VERSION,
    exportSchema = true,
)
abstract class LumaDatabase : RoomDatabase() {
    abstract fun dao(): LumaDao

    abstract fun characters(): CharacterDao

    abstract fun memory(): MemoryDao

    abstract fun runs(): RunDao

    abstract fun research(): dev.flak.ai.domain.research.ResearchDao

    abstract fun visual(): VisualDao

    abstract fun jobs(): GenerationJobDao

    abstract fun agentReferences(): AgentReferenceDao
}

val MIGRATION_1_2 =
    object : androidx.room.migration.Migration(1, 2) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE Conversation ADD COLUMN draftAttachments TEXT NOT NULL DEFAULT '[]'"
            )
        }
    }

val MIGRATION_2_3 =
    object : androidx.room.migration.Migration(2, 3) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE Research ADD COLUMN findings TEXT NOT NULL DEFAULT ''")
            db.execSQL(
                "ALTER TABLE Research ADD COLUMN completedQueries TEXT NOT NULL DEFAULT '[]'"
            )
            db.execSQL("ALTER TABLE Research ADD COLUMN maxSteps INTEGER NOT NULL DEFAULT 6")
            db.execSQL("ALTER TABLE Research ADD COLUMN tokenBudget INTEGER NOT NULL DEFAULT 32000")
        }
    }

val MIGRATION_3_4 =
    object : androidx.room.migration.Migration(3, 4) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE Agent ADD COLUMN fallbackModel TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE Agent ADD COLUMN parameters TEXT NOT NULL DEFAULT '{}'")
        }
    }

val MIGRATION_4_5 =
    object : androidx.room.migration.Migration(4, 5) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            listOf(
                    "ALTER TABLE Message ADD COLUMN model TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE Message ADD COLUMN provider TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE Message ADD COLUMN meta TEXT NOT NULL DEFAULT '{}'",
                    "ALTER TABLE Project ADD COLUMN icon TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE Project ADD COLUMN color INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE Project ADD COLUMN researchModel TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE Project ADD COLUMN memory TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE Project ADD COLUMN memoryEnabled INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE Project ADD COLUMN created INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE Agent ADD COLUMN avatar TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE Agent ADD COLUMN description TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE Agent ADD COLUMN memory TEXT NOT NULL DEFAULT 'conversation'",
                    "ALTER TABLE Agent ADD COLUMN config TEXT NOT NULL DEFAULT '{}'",
                    "ALTER TABLE Document ADD COLUMN source TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE Document ADD COLUMN chunk INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE Document ADD COLUMN embedding TEXT",
                    "ALTER TABLE Document ADD COLUMN embeddingModel TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE Usage ADD COLUMN projectId TEXT",
                    "ALTER TABLE Usage ADD COLUMN ttftMs INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE Usage ADD COLUMN kind TEXT NOT NULL DEFAULT 'chat'",
                    "ALTER TABLE Research ADD COLUMN projectId TEXT",
                    "ALTER TABLE Research ADD COLUMN created INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE GeneratedImage ADD COLUMN parameters TEXT NOT NULL DEFAULT '{}'",
                    "ALTER TABLE GeneratedImage ADD COLUMN providerId TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE GeneratedImage ADD COLUMN mime TEXT NOT NULL DEFAULT 'image/png'",
                    "ALTER TABLE GeneratedImage ADD COLUMN width INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE GeneratedImage ADD COLUMN height INTEGER NOT NULL DEFAULT 0",
                    "ALTER TABLE GeneratedImage ADD COLUMN `references` TEXT NOT NULL DEFAULT '[]'",
                    "CREATE INDEX IF NOT EXISTS `index_Usage_created` ON `Usage` (`created`)",
                    "CREATE INDEX IF NOT EXISTS `index_Usage_projectId` ON `Usage` (`projectId`)",
                    "CREATE INDEX IF NOT EXISTS `index_Research_projectId` ON `Research` (`projectId`)",
                    "CREATE INDEX IF NOT EXISTS `index_GeneratedImage_created` ON `GeneratedImage` (`created`)",
                    // Existing project usage rows gain their project link from the conversation.
                    "UPDATE Usage SET projectId = (SELECT projectId FROM Conversation WHERE Conversation.id = Usage.conversationId)",
                    "UPDATE Document SET source = name",
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `message_fts` USING FTS4(`text` TEXT NOT NULL, content=`Message`)",
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_message_fts_BEFORE_UPDATE BEFORE UPDATE ON `Message` BEGIN DELETE FROM `message_fts` WHERE `docid`=OLD.`rowid`; END",
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_message_fts_BEFORE_DELETE BEFORE DELETE ON `Message` BEGIN DELETE FROM `message_fts` WHERE `docid`=OLD.`rowid`; END",
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_message_fts_AFTER_UPDATE AFTER UPDATE ON `Message` BEGIN INSERT INTO `message_fts`(`docid`, `text`) VALUES (NEW.`rowid`, NEW.`text`); END",
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_message_fts_AFTER_INSERT AFTER INSERT ON `Message` BEGIN INSERT INTO `message_fts`(`docid`, `text`) VALUES (NEW.`rowid`, NEW.`text`); END",
                    "INSERT INTO message_fts(message_fts) VALUES('rebuild')",
                )
                .forEach(db::execSQL)
        }
    }


/**
 * v6: conversations get an explicit type/owner (derived once from the legacy nullable columns),
 * plus characters, state, memory, open loops, visual references, photo metadata and agent runs.
 * The Conversation table is rebuilt; foreign keys are not enforced during Room migrations, and
 * message rows keep their conversationId values, so history is preserved.
 */
val MIGRATION_5_6 =
    object : androidx.room.migration.Migration(5, 6) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            listOf(
                    "CREATE TABLE IF NOT EXISTS `Conversation_new` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `type` TEXT NOT NULL DEFAULT 'MAIN', `ownerId` TEXT, `projectId` TEXT, `pinned` INTEGER NOT NULL, `draft` TEXT NOT NULL, `draftAttachments` TEXT NOT NULL DEFAULT '[]', `updated` INTEGER NOT NULL, `created` INTEGER NOT NULL DEFAULT 0, `modelOverride` TEXT NOT NULL DEFAULT '', `contextConfig` TEXT NOT NULL DEFAULT '{}', `memoryConfig` TEXT NOT NULL DEFAULT '{}', `systemContextVersion` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
                    """INSERT INTO `Conversation_new` (id, title, type, ownerId, projectId, pinned, draft, draftAttachments, updated, created)
                       SELECT c.id, c.title,
                         CASE WHEN c.agentId IS NOT NULL AND EXISTS (SELECT 1 FROM Agent a WHERE a.id = c.agentId) THEN 'AGENT'
                              WHEN c.projectId IS NOT NULL AND EXISTS (SELECT 1 FROM Project p WHERE p.id = c.projectId) THEN 'PROJECT'
                              ELSE 'MAIN' END,
                         CASE WHEN c.agentId IS NOT NULL AND EXISTS (SELECT 1 FROM Agent a WHERE a.id = c.agentId) THEN c.agentId
                              WHEN c.projectId IS NOT NULL AND EXISTS (SELECT 1 FROM Project p WHERE p.id = c.projectId) THEN c.projectId
                              ELSE NULL END,
                         CASE WHEN c.projectId IS NOT NULL AND EXISTS (SELECT 1 FROM Project p WHERE p.id = c.projectId) THEN c.projectId ELSE NULL END,
                         c.pinned, c.draft, c.draftAttachments, c.updated, c.updated
                       FROM Conversation c""",
                    "DROP TABLE Conversation",
                    "ALTER TABLE Conversation_new RENAME TO Conversation",
                    "CREATE INDEX IF NOT EXISTS `index_Conversation_projectId` ON `Conversation` (`projectId`)",
                    "CREATE INDEX IF NOT EXISTS `index_Conversation_updated` ON `Conversation` (`updated`)",
                    "CREATE INDEX IF NOT EXISTS `index_Conversation_type_ownerId` ON `Conversation` (`type`, `ownerId`)",
                    "ALTER TABLE Agent ADD COLUMN sections TEXT NOT NULL DEFAULT '{}'",
                    "ALTER TABLE Agent ADD COLUMN memoryMode TEXT NOT NULL DEFAULT 'MANUAL'",
                    "ALTER TABLE Agent ADD COLUMN instructionVersion INTEGER NOT NULL DEFAULT 1",
                    "ALTER TABLE Agent ADD COLUMN updated INTEGER NOT NULL DEFAULT 0",
                    "CREATE TABLE IF NOT EXISTS `Character` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `avatar` TEXT NOT NULL, `description` TEXT NOT NULL, `projectId` TEXT, `instructions` TEXT NOT NULL, `instructionSections` TEXT NOT NULL, `instructionMode` TEXT NOT NULL, `instructionVersion` INTEGER NOT NULL, `instructionsUpdated` INTEGER NOT NULL, `canon` TEXT NOT NULL, `profile` TEXT NOT NULL, `textModel` TEXT NOT NULL, `imageModel` TEXT NOT NULL, `memoryMode` TEXT NOT NULL, `relationshipEnabled` INTEGER NOT NULL, `autonomy` TEXT NOT NULL, `autonomyConfig` TEXT NOT NULL, `photoAutonomy` TEXT NOT NULL, `photoConfig` TEXT NOT NULL, `photoQuality` TEXT NOT NULL, `visualIdentity` TEXT NOT NULL, `quality` TEXT NOT NULL, `fictionMode` TEXT NOT NULL, `created` INTEGER NOT NULL, `updated` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `index_Character_projectId` ON `Character` (`projectId`)",
                    "CREATE INDEX IF NOT EXISTS `index_Character_updated` ON `Character` (`updated`)",
                    "CREATE TABLE IF NOT EXISTS `CharacterState` (`characterId` TEXT NOT NULL, `state` TEXT NOT NULL, `relationship` TEXT NOT NULL, `visualScene` TEXT NOT NULL, `lastUserMessageAt` INTEGER NOT NULL, `lastCharacterMessageAt` INTEGER NOT NULL, `lastInteractionAt` INTEGER NOT NULL, `updated` INTEGER NOT NULL, PRIMARY KEY(`characterId`), FOREIGN KEY(`characterId`) REFERENCES `Character`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                    "CREATE TABLE IF NOT EXISTS `MemoryRecord` (`id` TEXT NOT NULL, `ownerType` TEXT NOT NULL, `ownerId` TEXT NOT NULL, `type` TEXT NOT NULL, `certainty` TEXT NOT NULL, `content` TEXT NOT NULL, `importance` INTEGER NOT NULL, `pinned` INTEGER NOT NULL, `status` TEXT NOT NULL, `sourceConversationId` TEXT, `sourceMessageId` TEXT, `created` INTEGER NOT NULL, `updated` INTEGER NOT NULL, `lastUsed` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `index_MemoryRecord_ownerType_ownerId_status` ON `MemoryRecord` (`ownerType`, `ownerId`, `status`)",
                    "CREATE INDEX IF NOT EXISTS `index_MemoryRecord_sourceConversationId` ON `MemoryRecord` (`sourceConversationId`)",
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `memory_fts` USING FTS4(`content` TEXT NOT NULL, content=`MemoryRecord`)",
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_memory_fts_BEFORE_UPDATE BEFORE UPDATE ON `MemoryRecord` BEGIN DELETE FROM `memory_fts` WHERE `docid`=OLD.`rowid`; END",
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_memory_fts_BEFORE_DELETE BEFORE DELETE ON `MemoryRecord` BEGIN DELETE FROM `memory_fts` WHERE `docid`=OLD.`rowid`; END",
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_memory_fts_AFTER_UPDATE AFTER UPDATE ON `MemoryRecord` BEGIN INSERT INTO `memory_fts`(`docid`, `content`) VALUES (NEW.`rowid`, NEW.`content`); END",
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_memory_fts_AFTER_INSERT AFTER INSERT ON `MemoryRecord` BEGIN INSERT INTO `memory_fts`(`docid`, `content`) VALUES (NEW.`rowid`, NEW.`content`); END",
                    "CREATE TABLE IF NOT EXISTS `OpenLoop` (`id` TEXT NOT NULL, `characterId` TEXT NOT NULL, `conversationId` TEXT, `type` TEXT NOT NULL, `summary` TEXT NOT NULL, `priority` INTEGER NOT NULL, `status` TEXT NOT NULL, `created` INTEGER NOT NULL, `lastMentioned` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `index_OpenLoop_characterId_status` ON `OpenLoop` (`characterId`, `status`)",
                    "CREATE INDEX IF NOT EXISTS `index_OpenLoop_conversationId` ON `OpenLoop` (`conversationId`)",
                    "CREATE TABLE IF NOT EXISTS `CharacterReference` (`id` TEXT NOT NULL, `characterId` TEXT NOT NULL, `path` TEXT NOT NULL, `mime` TEXT NOT NULL, `role` TEXT NOT NULL, `created` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`characterId`) REFERENCES `Character`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                    "CREATE INDEX IF NOT EXISTS `index_CharacterReference_characterId` ON `CharacterReference` (`characterId`)",
                    "CREATE TABLE IF NOT EXISTS `CharacterPhoto` (`imageId` TEXT NOT NULL, `characterId` TEXT NOT NULL, `conversationId` TEXT, `photoType` TEXT NOT NULL, `scene` TEXT NOT NULL, `outfit` TEXT NOT NULL, `location` TEXT NOT NULL, `pose` TEXT NOT NULL, `camera` TEXT NOT NULL, `gaze` TEXT NOT NULL, `purpose` TEXT NOT NULL, `initiatedBy` TEXT NOT NULL, `promptVersion` INTEGER NOT NULL, `referenceIds` TEXT NOT NULL, `instructionVersion` INTEGER NOT NULL, `created` INTEGER NOT NULL, PRIMARY KEY(`imageId`))",
                    "CREATE INDEX IF NOT EXISTS `index_CharacterPhoto_characterId_created` ON `CharacterPhoto` (`characterId`, `created`)",
                    "CREATE INDEX IF NOT EXISTS `index_CharacterPhoto_conversationId` ON `CharacterPhoto` (`conversationId`)",
                    "CREATE TABLE IF NOT EXISTS `AgentRun` (`id` TEXT NOT NULL, `agentId` TEXT, `conversationId` TEXT NOT NULL, `messageId` TEXT NOT NULL, `status` TEXT NOT NULL, `model` TEXT NOT NULL, `usage` TEXT NOT NULL, `cost` REAL, `started` INTEGER NOT NULL, `finished` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                    "CREATE INDEX IF NOT EXISTS `index_AgentRun_agentId` ON `AgentRun` (`agentId`)",
                    "CREATE INDEX IF NOT EXISTS `index_AgentRun_conversationId` ON `AgentRun` (`conversationId`)",
                    "CREATE TABLE IF NOT EXISTS `AgentRunStep` (`id` TEXT NOT NULL, `runId` TEXT NOT NULL, `type` TEXT NOT NULL, `name` TEXT NOT NULL, `status` TEXT NOT NULL, `input` TEXT NOT NULL, `output` TEXT NOT NULL, `started` INTEGER NOT NULL, `finished` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`runId`) REFERENCES `AgentRun`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                    "CREATE INDEX IF NOT EXISTS `index_AgentRunStep_runId` ON `AgentRunStep` (`runId`)",
                )
                .forEach(db::execSQL)
        }
    }

/** Declared last: top-level properties initialise in file order. */
/** v7: source-first research (queries, sources, chunks, claims, evidence, contradictions, citations). */
val MIGRATION_6_7 =
    object : androidx.room.migration.Migration(6, 7) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            listOf(
                    "ALTER TABLE Research ADD COLUMN `config` TEXT NOT NULL DEFAULT '{}'",
                    "ALTER TABLE Research ADD COLUMN `checkpoint` TEXT NOT NULL DEFAULT '{}'",
                    "ALTER TABLE Research ADD COLUMN `summary` TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE Research ADD COLUMN `stopReason` TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE Research ADD COLUMN `usage` TEXT NOT NULL DEFAULT '{}'",
                    "ALTER TABLE Research ADD COLUMN `parentId` TEXT",
                    "ALTER TABLE Research ADD COLUMN `conversationId` TEXT",
                    "ALTER TABLE Research ADD COLUMN `updated` INTEGER NOT NULL DEFAULT 0",
                    "CREATE TABLE IF NOT EXISTS `ResearchQuery` (`id` TEXT NOT NULL, `researchId` TEXT NOT NULL, `wave` INTEGER NOT NULL, `subQuestion` TEXT NOT NULL, `query` TEXT NOT NULL, `purpose` TEXT NOT NULL, `provider` TEXT NOT NULL, `status` TEXT NOT NULL, `resultCount` INTEGER NOT NULL, `error` TEXT NOT NULL, `created` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`researchId`) REFERENCES `Research`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                    "CREATE INDEX IF NOT EXISTS `index_ResearchQuery_researchId` ON `ResearchQuery` (`researchId`)",
                    "CREATE TABLE IF NOT EXISTS `ResearchSource` (`id` TEXT NOT NULL, `researchId` TEXT NOT NULL, `url` TEXT NOT NULL, `canonicalUrl` TEXT NOT NULL, `title` TEXT NOT NULL, `domain` TEXT NOT NULL, `sourceType` TEXT NOT NULL, `origin` TEXT NOT NULL, `status` TEXT NOT NULL, `snippet` TEXT NOT NULL, `publishedAt` INTEGER, `dateConfidence` TEXT NOT NULL, `retrievedAt` INTEGER NOT NULL, `contentHash` TEXT NOT NULL, `lineageId` TEXT, `citedBy` TEXT, `discoveredBy` TEXT, `priority` INTEGER NOT NULL, `quality` TEXT NOT NULL, `error` TEXT NOT NULL, `pages` INTEGER NOT NULL, `number` INTEGER NOT NULL, `created` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`researchId`) REFERENCES `Research`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_ResearchSource_researchId_canonicalUrl` ON `ResearchSource` (`researchId`, `canonicalUrl`)",
                    "CREATE INDEX IF NOT EXISTS `index_ResearchSource_researchId_status` ON `ResearchSource` (`researchId`, `status`)",
                    "CREATE TABLE IF NOT EXISTS `ResearchChunk` (`id` TEXT NOT NULL, `researchId` TEXT NOT NULL, `sourceId` TEXT NOT NULL, `ordinal` INTEGER NOT NULL, `page` INTEGER, `text` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`sourceId`) REFERENCES `ResearchSource`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                    "CREATE INDEX IF NOT EXISTS `index_ResearchChunk_sourceId` ON `ResearchChunk` (`sourceId`)",
                    "CREATE INDEX IF NOT EXISTS `index_ResearchChunk_researchId` ON `ResearchChunk` (`researchId`)",
                    "CREATE TABLE IF NOT EXISTS `ResearchClaim` (`id` TEXT NOT NULL, `researchId` TEXT NOT NULL, `subQuestion` TEXT NOT NULL, `statement` TEXT NOT NULL, `importance` INTEGER NOT NULL, `status` TEXT NOT NULL, `numeric` TEXT NOT NULL, `created` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`researchId`) REFERENCES `Research`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                    "CREATE INDEX IF NOT EXISTS `index_ResearchClaim_researchId` ON `ResearchClaim` (`researchId`)",
                    "CREATE TABLE IF NOT EXISTS `ResearchEvidence` (`id` TEXT NOT NULL, `researchId` TEXT NOT NULL, `claimId` TEXT NOT NULL, `sourceId` TEXT NOT NULL, `chunkId` TEXT, `passage` TEXT NOT NULL, `stance` TEXT NOT NULL, `page` INTEGER, `date` TEXT NOT NULL, `created` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`researchId`) REFERENCES `Research`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                    "CREATE INDEX IF NOT EXISTS `index_ResearchEvidence_researchId` ON `ResearchEvidence` (`researchId`)",
                    "CREATE INDEX IF NOT EXISTS `index_ResearchEvidence_claimId` ON `ResearchEvidence` (`claimId`)",
                    "CREATE INDEX IF NOT EXISTS `index_ResearchEvidence_sourceId` ON `ResearchEvidence` (`sourceId`)",
                    "CREATE TABLE IF NOT EXISTS `ResearchContradiction` (`id` TEXT NOT NULL, `researchId` TEXT NOT NULL, `claimId` TEXT NOT NULL, `sourceA` TEXT NOT NULL, `sourceB` TEXT NOT NULL, `nature` TEXT NOT NULL, `resolution` TEXT NOT NULL, `created` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`researchId`) REFERENCES `Research`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                    "CREATE INDEX IF NOT EXISTS `index_ResearchContradiction_researchId` ON `ResearchContradiction` (`researchId`)",
                    "CREATE TABLE IF NOT EXISTS `ResearchCitation` (`id` TEXT NOT NULL, `researchId` TEXT NOT NULL, `number` INTEGER NOT NULL, `sourceId` TEXT, `sentence` TEXT NOT NULL, `valid` INTEGER NOT NULL, `reason` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`researchId`) REFERENCES `Research`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                    "CREATE INDEX IF NOT EXISTS `index_ResearchCitation_researchId` ON `ResearchCitation` (`researchId`)",
                )
                .forEach(db::execSQL)
        }
    }

/** v8: conversation-scoped visual context (active visual task, character scene) and generation snapshots. */
val MIGRATION_7_8 =
    object : androidx.room.migration.Migration(7, 8) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            listOf<String>(
                "CREATE TABLE IF NOT EXISTS `VisualState` (`conversationId` TEXT NOT NULL, `characterId` TEXT, `context` TEXT NOT NULL DEFAULT '{}', `scene` TEXT NOT NULL DEFAULT '{}', `activeImage` TEXT NOT NULL DEFAULT '', `activeImageId` TEXT NOT NULL DEFAULT '', `activeSnapshotId` TEXT NOT NULL DEFAULT '', `lastIntent` TEXT NOT NULL DEFAULT '', `updated` INTEGER NOT NULL, PRIMARY KEY(`conversationId`), FOREIGN KEY(`conversationId`) REFERENCES `Conversation`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                "CREATE TABLE IF NOT EXISTS `VisualSnapshot` (`id` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `messageId` TEXT NOT NULL, `requestMessageId` TEXT NOT NULL DEFAULT '', `intent` TEXT NOT NULL, `characterId` TEXT, `subject` TEXT NOT NULL DEFAULT '', `context` TEXT NOT NULL DEFAULT '{}', `prompt` TEXT NOT NULL DEFAULT '', `references` TEXT NOT NULL DEFAULT '[]', `images` TEXT NOT NULL DEFAULT '[]', `provider` TEXT NOT NULL DEFAULT '', `model` TEXT NOT NULL DEFAULT '', `promptVersion` INTEGER NOT NULL, `created` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`conversationId`) REFERENCES `Conversation`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                "CREATE INDEX IF NOT EXISTS `index_VisualSnapshot_conversationId` ON `VisualSnapshot` (`conversationId`)",
                "CREATE INDEX IF NOT EXISTS `index_VisualSnapshot_messageId` ON `VisualSnapshot` (`messageId`)",
                )
                .forEach(db::execSQL)
        }
    }

/** Persistent generation jobs (background execution) and character reference files. */
val MIGRATION_8_9 =
    object : androidx.room.migration.Migration(8, 9) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            listOf(
                "CREATE TABLE IF NOT EXISTS `GenerationJob` (`id` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `messageId` TEXT NOT NULL DEFAULT '', `requestMessageId` TEXT NOT NULL DEFAULT '', `kind` TEXT NOT NULL DEFAULT 'CHAT', `providerId` TEXT NOT NULL DEFAULT '', `provider` TEXT NOT NULL DEFAULT '', `model` TEXT NOT NULL DEFAULT '', `prompt` TEXT NOT NULL DEFAULT '', `attachments` TEXT NOT NULL DEFAULT '[]', `arguments` TEXT NOT NULL DEFAULT '', `characterId` TEXT NOT NULL DEFAULT '', `state` TEXT NOT NULL DEFAULT 'QUEUED', `status` TEXT NOT NULL DEFAULT '', `remoteJobId` TEXT NOT NULL DEFAULT '', `attempt` INTEGER NOT NULL DEFAULT 1, `error` TEXT NOT NULL DEFAULT '', `notified` INTEGER NOT NULL DEFAULT 0, `created` INTEGER NOT NULL, `updated` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`conversationId`) REFERENCES `Conversation`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                "CREATE INDEX IF NOT EXISTS `index_GenerationJob_conversationId` ON `GenerationJob` (`conversationId`)",
                "CREATE INDEX IF NOT EXISTS `index_GenerationJob_messageId` ON `GenerationJob` (`messageId`)",
                "CREATE INDEX IF NOT EXISTS `index_GenerationJob_state` ON `GenerationJob` (`state`)",
                "ALTER TABLE `CharacterReference` ADD COLUMN `name` TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE `CharacterReference` ADD COLUMN `size` INTEGER NOT NULL DEFAULT 0",
            ).forEach(db::execSQL)
        }
    }

/**
 * v10: pinned order, temporary (incognito) chats and per-chat settings; character references
 * become managed (several tags, enabled, order, notes, default set). Old single roles become tags.
 */
val MIGRATION_9_10 =
    object : androidx.room.migration.Migration(9, 10) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            listOf(
                "ALTER TABLE `Conversation` ADD COLUMN `pinnedAt` INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE `Conversation` ADD COLUMN `incognito` INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE `Conversation` ADD COLUMN `chatConfig` TEXT NOT NULL DEFAULT '{}'",
                // Already pinned chats keep their current relative order.
                "UPDATE `Conversation` SET `pinnedAt` = `updated` WHERE `pinned` = 1",
                "ALTER TABLE `CharacterReference` ADD COLUMN `tags` TEXT NOT NULL DEFAULT '[]'",
                "ALTER TABLE `CharacterReference` ADD COLUMN `enabled` INTEGER NOT NULL DEFAULT 1",
                "ALTER TABLE `CharacterReference` ADD COLUMN `sortOrder` INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE `CharacterReference` ADD COLUMN `notes` TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE `CharacterReference` ADD COLUMN `inDefaultSet` INTEGER NOT NULL DEFAULT 1",
                """UPDATE `CharacterReference` SET `tags` = CASE `role`
                     WHEN 'PRIMARY' THEN '["FACE","HAIR"]'
                     WHEN 'FACE' THEN '["FACE"]'
                     WHEN 'BODY' THEN '["BODY"]'
                     WHEN 'HAIR' THEN '["HAIR"]'
                     WHEN 'OUTFIT' THEN '["OUTFIT"]'
                     WHEN 'STYLE' THEN '["STYLE"]'
                     WHEN 'DOCUMENT' THEN '[]'
                     ELSE '["OTHER"]' END""",
                // Order = the old priority (primary first), then the order they were added in.
                """UPDATE `CharacterReference` SET `sortOrder` = (
                     SELECT COUNT(*) FROM `CharacterReference` r2
                     WHERE r2.`characterId` = `CharacterReference`.`characterId`
                       AND ((CASE WHEN r2.`role` = 'PRIMARY' THEN 0 ELSE 1 END) < (CASE WHEN `CharacterReference`.`role` = 'PRIMARY' THEN 0 ELSE 1 END)
                         OR ((CASE WHEN r2.`role` = 'PRIMARY' THEN 0 ELSE 1 END) = (CASE WHEN `CharacterReference`.`role` = 'PRIMARY' THEN 0 ELSE 1 END)
                             AND (r2.`created` < `CharacterReference`.`created` OR (r2.`created` = `CharacterReference`.`created` AND r2.`id` < `CharacterReference`.`id`)))))""",
            ).forEach(db::execSQL)
        }
    }

/** v11: Deep Research can be driven by a user-created Agent instead of the standard engine alone. */
val MIGRATION_10_11 =
    object : androidx.room.migration.Migration(10, 11) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `Research` ADD COLUMN `agentId` TEXT")
        }
    }

/**
 * v12: attached context files gain a structured role (Instructions / Canon-memory / Knowledge)
 * so the context compiler can prioritise them instead of one flat blob; Agents get their own
 * document references (Characters already had them via [CharacterReference]).
 */
val MIGRATION_11_12 =
    object : androidx.room.migration.Migration(11, 12) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `CharacterReference` ADD COLUMN `docRole` TEXT NOT NULL DEFAULT ''")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `AgentReference` (`id` TEXT NOT NULL, `agentId` TEXT NOT NULL, `path` TEXT NOT NULL, `mime` TEXT NOT NULL, `name` TEXT NOT NULL, `size` INTEGER NOT NULL, `enabled` INTEGER NOT NULL DEFAULT 1, `sortOrder` INTEGER NOT NULL DEFAULT 0, `notes` TEXT NOT NULL DEFAULT '', `docRole` TEXT NOT NULL DEFAULT '', `created` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`agentId`) REFERENCES `Agent`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_AgentReference_agentId` ON `AgentReference` (`agentId`)")
        }
    }

/**
 * v13: Natural Photo Mode — default Character photos read as an ordinary phone snapshot instead of
 * a posed AI photoshoot (see [dev.flak.ai.domain.character.CharacterImagePromptCompiler]). Defaults
 * to ON for every existing character too: it only changes camera/gaze/style defaults the compiler
 * picks on its own, never identity, references, canon or the stored scene, so there is nothing
 * unsafe about turning it on retroactively — a character can turn it back off in its settings.
 */
val MIGRATION_12_13 =
    object : androidx.room.migration.Migration(12, 13) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `Character` ADD COLUMN `naturalPhoto` INTEGER NOT NULL DEFAULT 1")
        }
    }

/** Blocked-image proposal-and-consent lineage (dev.20 section 20-21): see [VisualState.pendingProposal]. */
val MIGRATION_13_14 =
    object : androidx.room.migration.Migration(13, 14) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `VisualState` ADD COLUMN `pendingProposal` TEXT NOT NULL DEFAULT '{}'")
        }
    }

/** Message quick-action feedback (dev.20 section 44): 👍 / 👎 as real, persisted UI state. */
val MIGRATION_14_15 =
    object : androidx.room.migration.Migration(14, 15) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `Message` ADD COLUMN `feedback` TEXT NOT NULL DEFAULT ''")
        }
    }

/** v16: general Library (imported images today; see [LibraryItem]). */
val MIGRATION_15_16 =
    object : androidx.room.migration.Migration(15, 16) {
        override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `LibraryItem` (`id` TEXT NOT NULL, `path` TEXT NOT NULL, `mime` TEXT NOT NULL, `kind` TEXT NOT NULL, `source` TEXT NOT NULL, `displayName` TEXT NOT NULL DEFAULT '', `size` INTEGER NOT NULL DEFAULT 0, `conversationId` TEXT, `created` INTEGER NOT NULL, PRIMARY KEY(`id`))"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_LibraryItem_created` ON `LibraryItem` (`created`)")
        }
    }

/** v17: conversation-owned explicit world facts, separate from generated visual scenes. */
val MIGRATION_16_17 = object : androidx.room.migration.Migration(16, 17) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `VisualState` ADD COLUMN `world` TEXT NOT NULL DEFAULT '{}'")
    }
}

/** v18: immutable execution and retry lineage for text-routed image work. */
val MIGRATION_17_18 = object : androidx.room.migration.Migration(17, 18) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        listOf("semanticRequestKind", "parentJobId", "childJobId", "retryOfJobId", "imageRequestId", "sourceLineage")
            .forEach { db.execSQL("ALTER TABLE `GenerationJob` ADD COLUMN `$it` TEXT NOT NULL DEFAULT ''") }
        db.execSQL("ALTER TABLE `GenerationJob` ADD COLUMN `adaptationRevision` INTEGER NOT NULL DEFAULT 0")
    }
}

/** v19: additive, opt-in Character voice identity and per-message audio metadata. */
val MIGRATION_18_19 = object : androidx.room.migration.Migration(18, 19) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `Character` ADD COLUMN `voiceConfig` TEXT NOT NULL DEFAULT '{}'")
        db.execSQL("ALTER TABLE `Character` ADD COLUMN `voiceEnabled` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `Character` ADD COLUMN `autonomousVoice` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `Message` ADD COLUMN `audio` TEXT NOT NULL DEFAULT '{}'")
    }
}

/** v20: per-character, per-project, and per-chat video-model selection (mirrors imageModel). */
val MIGRATION_19_20 = object : androidx.room.migration.Migration(19, 20) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `Character` ADD COLUMN `videoModel` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE `Project` ADD COLUMN `videoModel` TEXT NOT NULL DEFAULT ''")
    }
}

/** v21: per-character web-search toggle (default ON; user can disable per character). */
val MIGRATION_20_21 = object : androidx.room.migration.Migration(20, 21) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `Character` ADD COLUMN `webSearch` INTEGER NOT NULL DEFAULT 1")
    }
}

/** v22: per-character video settings (enable, default length, quality, references, autonomy). */
val MIGRATION_21_22 = object : androidx.room.migration.Migration(21, 22) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `Character` ADD COLUMN `videoConfig` TEXT NOT NULL DEFAULT '{}'")
    }
}

/** v23: per-character Assistant mode (default OFF, so every existing character behaves as before). */
val MIGRATION_22_23 = object : androidx.room.migration.Migration(22, 23) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `Character` ADD COLUMN `assistantMode` INTEGER NOT NULL DEFAULT 0")
    }
}

/** v24: per-character Web learning (default OFF) and its separate knowledge table. */
val MIGRATION_23_24 = object : androidx.room.migration.Migration(23, 24) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `Character` ADD COLUMN `webLearning` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE TABLE IF NOT EXISTS `CharacterKnowledge` (`id` TEXT NOT NULL, `characterId` TEXT NOT NULL, `topic` TEXT NOT NULL, `content` TEXT NOT NULL, `sourceUrl` TEXT NOT NULL, `sourceTitle` TEXT NOT NULL, `confidence` REAL NOT NULL, `retrievedAt` INTEGER NOT NULL, `conversationId` TEXT, `status` TEXT NOT NULL, `created` INTEGER NOT NULL, `updated` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`characterId`) REFERENCES `Character`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_CharacterKnowledge_characterId_status` ON `CharacterKnowledge` (`characterId`, `status`)")
    }
}

/** v25: per-character Adult Words (default OFF). */
val MIGRATION_24_25 = object : androidx.room.migration.Migration(24, 25) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `Character` ADD COLUMN `adultWords` INTEGER NOT NULL DEFAULT 0")
    }
}

/**
 * v26: indexes for hot paths (data-layer audit). Message (conversationId, created) replaces the single
 * conversationId index; LibraryItem.conversationId (chat delete and temporary-chat purge scanned it all).
 */
val MIGRATION_25_26 = object : androidx.room.migration.Migration(25, 26) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("DROP INDEX IF EXISTS `index_Message_conversationId`")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_Message_conversationId_created` ON `Message` (`conversationId`, `created`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_LibraryItem_conversationId` ON `LibraryItem` (`conversationId`)")
    }
}

/** v27: a character's own reasoning default (empty: inherit, as before). */
val MIGRATION_26_27 = object : androidx.room.migration.Migration(26, 27) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `Character` ADD COLUMN `textReasoning` TEXT NOT NULL DEFAULT ''")
    }
}

/** v28: retain the person each durable memory is about; existing records stay explicitly UNKNOWN. */
val MIGRATION_27_28 = object : androidx.room.migration.Migration(27, 28) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `MemoryRecord` ADD COLUMN `subject` TEXT NOT NULL DEFAULT 'UNKNOWN'")
    }
}

/** v29 (GOAL-03): a character's notes toward its hidden aim and its cover story; empty until the user sets either. */
val MIGRATION_28_29 = object : androidx.room.migration.Migration(28, 29) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `CharacterGoal` (`characterId` TEXT NOT NULL, `goalKey` TEXT NOT NULL, `plan` TEXT NOT NULL, `findings` TEXT NOT NULL, `nextStep` TEXT NOT NULL, `conclusion` TEXT NOT NULL, `progress` REAL NOT NULL, `achieved` INTEGER NOT NULL, `pace` TEXT NOT NULL, `legendKey` TEXT NOT NULL, `told` TEXT NOT NULL, `cursors` TEXT NOT NULL, `updated` INTEGER NOT NULL, PRIMARY KEY(`characterId`), FOREIGN KEY(`characterId`) REFERENCES `Character`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
    }
}

val ALL_MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29)
