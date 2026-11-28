package dev.flak.ai.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * Lifecycle of one generation request. The UI and notifications observe it; the request itself is
 * owned by the application-scoped engine (kept alive by a foreground service), never by a screen.
 */
enum class JobState(val terminal: Boolean = false) {
    QUEUED,
    CONNECTING,
    /** Image HTTP request is being dispatched; remote acceptance is not yet known. */
    SENDING,
    /** The provider request was sent or its response is being processed. */
    RUNNING,
    /** Connection failed before the request was sent; waiting before a controlled retry. */
    WAITING_NETWORK,
    GENERATING,
    /** STOP was accepted and persisted before the coroutine/provider is cancelled. */
    CANCEL_REQUESTED,
    COMPLETED(true),
    FAILED(true),
    /** A synchronous provider request may have been accepted; repeating could charge twice. */
    RECOVERY_REQUIRED(true),
    CANCELLED(true),
    /** The process died before the provider answered (system kill / force stop). */
    INTERRUPTED(true);

    companion object {
        fun of(name: String?) = entries.find { it.name == name } ?: QUEUED
    }
}

/**
 * One generation request = one stable id. Everything a background run needs is stored here or in
 * the referenced messages (prompt, attachments, character, provider, model, destination chat), so
 * nothing depends on an open screen. No keys, no base64, no file content.
 */
@Entity(
    indices = [Index("conversationId"), Index("messageId"), Index("state")],
    foreignKeys = [ForeignKey(entity = Conversation::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)],
)
data class GenerationJob(
    @PrimaryKey val id: String = uid(),
    val conversationId: String,
    /** Assistant message that shows this operation (placeholder → result or failure). */
    @ColumnInfo(defaultValue = "''") val messageId: String = "",
    /** The user turn that asked for it. */
    @ColumnInfo(defaultValue = "''") val requestMessageId: String = "",
    /** ROUTING until the semantic action is known, then CHAT or IMAGE. */
    @ColumnInfo(defaultValue = "'CHAT'") val kind: String = KIND_CHAT,
    @ColumnInfo(defaultValue = "''") val providerId: String = "",
    @ColumnInfo(defaultValue = "''") val provider: String = "",
    @ColumnInfo(defaultValue = "''") val model: String = "",
    /** The user's request text (shortened; the full text stays in the message). */
    @ColumnInfo(defaultValue = "''") val prompt: String = "",
    /** File references of the request ("mime|path" / names), never bytes. */
    @ColumnInfo(defaultValue = "'[]'") val attachments: String = "[]",
    /** Image tool arguments when the model asked for the image (for an identical retry). */
    @ColumnInfo(defaultValue = "''") val arguments: String = "",
    @ColumnInfo(defaultValue = "''") val characterId: String = "",
    /** Semantic decision for the user's turn; independent of provider/model routing. */
    @ColumnInfo(defaultValue = "''") val semanticRequestKind: String = "",
    /** Present only when a text turn spawns a separate image execution. */
    @ColumnInfo(defaultValue = "''") val parentJobId: String = "",
    @ColumnInfo(defaultValue = "''") val childJobId: String = "",
    /** A new execution id for each explicit retry; points to the previous terminal attempt. */
    @ColumnInfo(defaultValue = "''") val retryOfJobId: String = "",
    @ColumnInfo(defaultValue = "''") val imageRequestId: String = "",
    /** Compact image trace (reference ids, referent source, hashes; never bytes or keys). */
    @ColumnInfo(defaultValue = "''") val sourceLineage: String = "",
    @ColumnInfo(defaultValue = "0") val adaptationRevision: Int = 0,
    @ColumnInfo(defaultValue = "'QUEUED'") val state: String = JobState.QUEUED.name,
    /** Short human status ("Генерую зображення…"). */
    @ColumnInfo(defaultValue = "''") val status: String = "",
    /** Provider-side job id for asynchronous APIs (empty for single-request APIs). */
    @ColumnInfo(defaultValue = "''") val remoteJobId: String = "",
    @ColumnInfo(defaultValue = "1") val attempt: Int = 1,
    /** NormalizedError JSON of the last failure. */
    @ColumnInfo(defaultValue = "''") val error: String = "",
    /** A completion notification was posted for the current attempt (never twice). */
    @ColumnInfo(defaultValue = "0") val notified: Boolean = false,
    val created: Long = System.currentTimeMillis(),
    val updated: Long = System.currentTimeMillis(),
) {
    val jobState get() = JobState.of(state)

    companion object {
        const val KIND_ROUTING = "ROUTING"
        const val KIND_CHAT = "CHAT"
        const val KIND_IMAGE = "IMAGE"
        const val KIND_VOICE = "VOICE"
        const val KIND_VIDEO = "VIDEO"
        /** In [arguments] of a video the character started itself (X4b): it runs beside the chat's turns. */
        const val OWN_VIDEO_ARGUMENTS = "{\"initiator\":\"character\"}"
        fun isOwnVideo(job: GenerationJob) = job.kind == KIND_VIDEO && job.arguments.contains("\"initiator\":\"character\"")
    }
}

@Dao
interface GenerationJobDao {
    @Upsert suspend fun save(job: GenerationJob)

    /** Atomic, idempotent STOP marker for the parent and any active image child. */
    @Query("UPDATE GenerationJob SET state='CANCEL_REQUESTED', status='Скасовую…', updated=:now WHERE conversationId=:conversationId AND state NOT IN ('COMPLETED','FAILED','RECOVERY_REQUIRED','CANCELLED','INTERRUPTED','CANCEL_REQUESTED') AND NOT (kind='VIDEO' AND arguments LIKE '%\"initiator\":\"character\"%')")
    suspend fun requestCancel(conversationId: String, now: Long): Int

    /** Job-scoped STOP marker so an immediate subsequent turn in the same chat is never marked cancelled. */
    @Query("UPDATE GenerationJob SET state='CANCEL_REQUESTED', status='Скасовую…', updated=:now WHERE (id=:jobId OR parentJobId=:jobId) AND state NOT IN ('COMPLETED','FAILED','RECOVERY_REQUIRED','CANCELLED','INTERRUPTED','CANCEL_REQUESTED')")
    suspend fun requestCancelById(jobId: String, now: Long): Int

    /** STOP of the video a character started itself; the chat's own turn is not touched (X4b). */
    @Query("UPDATE GenerationJob SET state='CANCEL_REQUESTED', status='Скасовую…', updated=:now WHERE conversationId=:conversationId AND kind='VIDEO' AND arguments LIKE '%\"initiator\":\"character\"%' AND state NOT IN ('COMPLETED','FAILED','RECOVERY_REQUIRED','CANCELLED','INTERRUPTED','CANCEL_REQUESTED')")
    suspend fun requestCancelOwnVideo(conversationId: String, now: Long): Int

    @Query("SELECT * FROM GenerationJob WHERE id=:id") suspend fun job(id: String): GenerationJob?

    @Query("SELECT * FROM GenerationJob WHERE messageId=:messageId ORDER BY created DESC, rowid DESC LIMIT 1") suspend fun forMessage(messageId: String): GenerationJob?

    @Query("SELECT * FROM GenerationJob WHERE state NOT IN ('COMPLETED','FAILED','RECOVERY_REQUIRED','CANCELLED','INTERRUPTED') ORDER BY created")
    suspend fun unfinished(): List<GenerationJob>

    @Query("SELECT * FROM GenerationJob WHERE state NOT IN ('COMPLETED','FAILED','RECOVERY_REQUIRED','CANCELLED','INTERRUPTED') ORDER BY created")
    fun active(): Flow<List<GenerationJob>>

    @Query("SELECT * FROM GenerationJob WHERE conversationId=:conversationId ORDER BY created DESC")
    suspend fun forConversation(conversationId: String): List<GenerationJob>

    /** Voice deliveries of one chat, oldest first: the card shows «створюю» and «не вдалося» from these. */
    @Query("SELECT * FROM GenerationJob WHERE conversationId=:conversationId AND kind='VOICE' ORDER BY created, rowid")
    fun voiceJobs(conversationId: String): Flow<List<GenerationJob>>

    /** Recent failures for Settings → Діагностика (errors only; prompts are not read from here). */
    @Query("SELECT * FROM GenerationJob WHERE state IN ('FAILED','RECOVERY_REQUIRED','INTERRUPTED') AND error != '' AND conversationId NOT IN (SELECT id FROM Conversation WHERE incognito = 1) ORDER BY updated DESC LIMIT 20")
    suspend fun recentFailures(): List<GenerationJob>

    @Query("DELETE FROM GenerationJob WHERE state IN ('COMPLETED','FAILED','RECOVERY_REQUIRED','CANCELLED','INTERRUPTED') AND updated < :before")
    suspend fun prune(before: Long)

    /**
     * Jobs that ended normally, older than [before]: one row per turn (prompt, attachments, arguments)
     * was kept for the chat's whole life. Failed and interrupted ones stay: a reply's «не вдалося» notice
     * and the diagnostics read them.
     */
    @Query("DELETE FROM GenerationJob WHERE state IN ('COMPLETED','CANCELLED') AND updated < :before")
    suspend fun pruneSettled(before: Long): Int

    /** Deleting the message this job belongs to leaves no dangling record for it. */
    @Query("DELETE FROM GenerationJob WHERE messageId=:messageId") suspend fun deleteForMessage(messageId: String)
}
