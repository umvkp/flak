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
    /** "mime|path" of the image follow-ups refer to by default (last generated or selected). */
    @ColumnInfo(defaultValue = "''") val activeImage: String = "",
    @ColumnInfo(defaultValue = "''") val activeImageId: String = "",
    /** Snapshot that produced [activeImage]; follow-ups continue from it. */
    @ColumnInfo(defaultValue = "''") val activeSnapshotId: String = "",
    @ColumnInfo(defaultValue = "''") val lastIntent: String = "",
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

    @Upsert suspend fun save(value: VisualSnapshot)

    @Query("SELECT * FROM VisualSnapshot WHERE id=:id") suspend fun snapshot(id: String): VisualSnapshot?

    @Query("SELECT * FROM VisualSnapshot WHERE messageId=:messageId ORDER BY created DESC LIMIT 1") suspend fun snapshotFor(messageId: String): VisualSnapshot?

    @Query("SELECT * FROM VisualSnapshot WHERE conversationId=:conversationId ORDER BY created DESC LIMIT :limit")
    suspend fun snapshots(conversationId: String, limit: Int = 20): List<VisualSnapshot>

    @Query("DELETE FROM VisualState") suspend fun clearStates()

    @Query("DELETE FROM VisualSnapshot") suspend fun clearSnapshots()
}
