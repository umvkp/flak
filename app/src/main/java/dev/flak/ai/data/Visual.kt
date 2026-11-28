package dev.flak.ai.data

import androidx.room.*

/**
 * Conversation-scoped visual state: the active visual task, the character's current scene (when
 * character continuity is per chat) and which image "this" currently refers to. One row per chat;
 * deleted with the chat. Never shared between conversations.
 */
@Entity(foreignKeys = [ForeignKey(entity = Conversation::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)])
data class VisualState(
    @PrimaryKey val conversationId: String,
    /** Character this chat's scene belongs to (CHARACTER chats only). */
    val characterId: String? = null,
    /** VisualContext JSON: subject, environment, action, clothing, objects, camera, style… */
    @ColumnInfo(defaultValue = "'{}'") val context: String = "{}",
    /** CharacterSceneState JSON (VisualScene): location, activity, clothing, hair, held objects… */
    @ColumnInfo(defaultValue = "'{}'") val scene: String = "{}",
    /** Explicit user-established world facts. Model prose and image compiler output never write here. */
    @ColumnInfo(defaultValue = "'{}'") val world: String = "{}",
    /** "mime|path" of the image follow-ups refer to by default (last generated or selected). */
    @ColumnInfo(defaultValue = "''") val activeImage: String = "",
    @ColumnInfo(defaultValue = "''") val activeImageId: String = "",
    /** Snapshot that produced [activeImage]; follow-ups continue from it. */
    @ColumnInfo(defaultValue = "''") val activeSnapshotId: String = "",
    @ColumnInfo(defaultValue = "''") val lastIntent: String = "",
    /**
     * A blocked-image proposal awaiting the user's consent to retry (dev.20 section 20-21):
     * {"failedMessageId","imageRequestId","snapshot" (the failed request, replayable the same way
     * an explicit Retry replays it), "afterUserMessageId" (the user turn that triggered the failure
     * — the proposal is only live for the ONE user turn that follows it; every turn closes the
     * window in [dev.flak.ai.domain.ChatEngine]'s afterAnswer, consumed or not)}. Never a global
     * "waitingForYes" boolean — this is itself a conversational referent, scoped to this
     * conversation, with its own source action and a bounded lifetime.
     */
    @ColumnInfo(defaultValue = "'{}'") val pendingProposal: String = "{}",
    val updated: Long = System.currentTimeMillis(),
)

/** What the image engine actually used for one generation — for continuation and debugging. */
@Entity(
    indices = [Index("conversationId"), Index("messageId")],
    foreignKeys = [ForeignKey(entity = Conversation::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)],
)
data class VisualSnapshot(
    @PrimaryKey val id: String = uid(),
    val conversationId: String,
    /** Assistant message that carries the images. */
    val messageId: String,
    /** User message that asked for them (empty for character-initiated photos). */
    @ColumnInfo(defaultValue = "''") val requestMessageId: String = "",
    val intent: String,
    val characterId: String? = null,
    @ColumnInfo(defaultValue = "''") val subject: String = "",
    /** Full VisualContext / scene JSON used for this generation. */
    @ColumnInfo(defaultValue = "'{}'") val context: String = "{}",
    @ColumnInfo(defaultValue = "''") val prompt: String = "",
    /** Reference ids/labels sent with the request (character references or previous image). */
    @ColumnInfo(defaultValue = "'[]'") val references: String = "[]",
    /** GeneratedImage ids produced. */
    @ColumnInfo(defaultValue = "'[]'") val images: String = "[]",
    @ColumnInfo(defaultValue = "''") val provider: String = "",
    @ColumnInfo(defaultValue = "''") val model: String = "",
    val promptVersion: Int = 1,
    val created: Long = System.currentTimeMillis(),
)

@Dao
interface VisualDao {
    @Query("SELECT * FROM VisualState WHERE conversationId=:conversationId") suspend fun state(conversationId: String): VisualState?

    @Upsert suspend fun save(value: VisualState)

    /** Inserts an empty/initial row only if absent so concurrent column updaters never replace each other's columns. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertStateIfAbsent(value: VisualState): Long

    @Query("UPDATE VisualState SET characterId=COALESCE(:characterId, characterId), world=:world, updated=:now WHERE conversationId=:conversationId")
    suspend fun updateWorld(conversationId: String, characterId: String?, world: String, now: Long): Int

    @Query("UPDATE VisualState SET characterId=COALESCE(:characterId, characterId), scene=:scene, updated=:now WHERE conversationId=:conversationId")
    suspend fun updateScene(conversationId: String, characterId: String?, scene: String, now: Long): Int

    @Query("UPDATE VisualState SET characterId=COALESCE(:characterId, characterId), context=:context, activeImage=:activeImage, activeImageId=:activeImageId, activeSnapshotId=:activeSnapshotId, lastIntent=:lastIntent, updated=:now WHERE conversationId=:conversationId")
    suspend fun updateDelivery(
        conversationId: String,
        characterId: String?,
        context: String,
        activeImage: String,
        activeImageId: String,
        activeSnapshotId: String,
        lastIntent: String,
        now: Long,
    ): Int

    @Transaction
    suspend fun upsertWorld(conversationId: String, characterId: String?, world: String, now: Long = System.currentTimeMillis()) {
        if (updateWorld(conversationId, characterId, world, now) == 0) {
            insertStateIfAbsent(VisualState(conversationId = conversationId, characterId = characterId, world = world, updated = now))
            updateWorld(conversationId, characterId, world, now)
        }
    }

    @Transaction
    suspend fun upsertScene(conversationId: String, characterId: String?, scene: String, now: Long = System.currentTimeMillis()) {
        if (updateScene(conversationId, characterId, scene, now) == 0) {
            insertStateIfAbsent(VisualState(conversationId = conversationId, characterId = characterId, scene = scene, updated = now))
            updateScene(conversationId, characterId, scene, now)
        }
    }

    @Transaction
    suspend fun upsertDelivery(
        conversationId: String,
        characterId: String?,
        context: String,
        activeImage: String,
        activeImageId: String,
        activeSnapshotId: String,
        lastIntent: String,
        now: Long = System.currentTimeMillis(),
    ) {
        if (updateDelivery(conversationId, characterId, context, activeImage, activeImageId, activeSnapshotId, lastIntent, now) == 0) {
            insertStateIfAbsent(
                VisualState(
                    conversationId = conversationId,
                    characterId = characterId,
                    context = context,
                    activeImage = activeImage,
                    activeImageId = activeImageId,
                    activeSnapshotId = activeSnapshotId,
                    lastIntent = lastIntent,
                    updated = now,
                ),
            )
            updateDelivery(conversationId, characterId, context, activeImage, activeImageId, activeSnapshotId, lastIntent, now)
        }
    }

    @Upsert suspend fun save(value: VisualSnapshot)

    @Delete suspend fun delete(value: VisualSnapshot)

    @Query("SELECT * FROM VisualSnapshot WHERE id=:id") suspend fun snapshot(id: String): VisualSnapshot?

    @Query("SELECT * FROM VisualSnapshot WHERE messageId=:messageId ORDER BY created DESC LIMIT 1") suspend fun snapshotFor(messageId: String): VisualSnapshot?

    @Query("DELETE FROM VisualSnapshot WHERE messageId=:messageId") suspend fun deleteSnapshotsFor(messageId: String)

    @Query("SELECT * FROM VisualSnapshot WHERE conversationId=:conversationId ORDER BY created DESC LIMIT :limit")
    suspend fun snapshots(conversationId: String, limit: Int = 20): List<VisualSnapshot>

    @Query("SELECT * FROM VisualSnapshot WHERE conversationId=:conversationId ORDER BY created ASC, rowid ASC")
    suspend fun allSnapshots(conversationId: String): List<VisualSnapshot>

    /** Library links only images actually delivered by a successful non-temporary chat turn. */
    @Query("SELECT VisualSnapshot.* FROM VisualSnapshot JOIN Message ON Message.id=VisualSnapshot.messageId JOIN Conversation ON Conversation.id=VisualSnapshot.conversationId WHERE Message.status='Completed' AND Message.images!='[]' AND Conversation.incognito=0 ORDER BY VisualSnapshot.created DESC")
    fun deliveredSnapshots(): kotlinx.coroutines.flow.Flow<List<VisualSnapshot>>

    @Query("DELETE FROM VisualState") suspend fun clearStates()

    @Query("DELETE FROM VisualSnapshot") suspend fun clearSnapshots()
}
