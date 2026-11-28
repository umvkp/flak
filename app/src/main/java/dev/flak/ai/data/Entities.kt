package dev.flak.ai.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * Single source of truth for what a conversation is. `ownerId` points at the owning entity
 * (project/agent/character); `projectId` is only the workspace container used for grouping and
 * knowledge scope.
 */
enum class ConversationType {
    MAIN,
    PROJECT,
    AGENT,
    CHARACTER,

    /** A shared chat of several characters and the user (docs/CHARACTER_ROOM_DESIGN.md, experimental). */
    ROOM;

    companion object {
        fun of(value: String?) = entries.find { it.name == value } ?: MAIN
    }
}

enum class MemoryMode {
    OFF,
    AUTOMATIC,
    MANUAL;

    companion object {
        fun of(value: String?) = entries.find { it.name == value } ?: MANUAL
    }
}

enum class Autonomy {
    LOW,
    NORMAL,
    HIGH,
    CUSTOM;

    companion object {
        fun of(value: String?) = entries.find { it.name == value } ?: NORMAL
    }
}

enum class PhotoAutonomy {
    OFF,
    RARE,
    NATURAL,
    FREQUENT,
    CUSTOM;

    companion object {
        fun of(value: String?) = entries.find { it.name == value } ?: OFF
    }
}

/** A blank character (BLANK-01): FlaK tells it the facts of the request only — no person, feeling, knowledge or past-events line. */
const val FICTION_BLANK = "blank"

/** A persistent persona. Separate from task Agents on purpose (different lifecycle and context). */
@Entity(indices = [Index("projectId"), Index("updated")])
data class Character(
    @PrimaryKey val id: String = uid(),
    val name: String,
    val avatar: String = "",
    val description: String = "",
    val projectId: String? = null,
    /** Simple-mode custom instructions (verbatim, highest user priority). */
    val instructions: String = "",
    /** Advanced-mode sections as JSON object {SECTION_KEY: text}; order is fixed by the app. */
    val instructionSections: String = "{}",
    val instructionMode: String = "simple",
    val instructionVersion: Int = 1,
    val instructionsUpdated: Long = System.currentTimeMillis(),
    /** User-controlled stable facts; never rewritten by the model. */
    val canon: String = "",
    /** CharacterProfile JSON: identity, personality, style, values, likes, dislikes, rules… */
    val profile: String = "{}",
    val textModel: String = "",
    /**
     * The character's own reasoning default for its text replies ([dev.flak.ai.domain.reasoningFor]):
     * "" inherits the global setting, [dev.flak.ai.domain.REASONING_AS_MODEL] leaves the model's own
     * default, "none" turns it off, any other value is an effort the model offers. A chat's own
     * choice still comes first.
     */
    @androidx.room.ColumnInfo(defaultValue = "''") val textReasoning: String = "",
    val imageModel: String = "",
    val videoModel: String = "",
    /** Per-character video settings JSON ([dev.flak.ai.domain.character.CharacterVideoSettings]). */
    @androidx.room.ColumnInfo(defaultValue = "'{}'") val videoConfig: String = "{}",
    /** When true, the character may use the provider's web search tool when answering. The chat
     * also has to opt in (chat.config.web == true) and the model has to support it. The default
     * is true so a new character behaves like the global default; the user can disable web access
     * per character from the character profile. */
    @androidx.room.ColumnInfo(defaultValue = "1") val webSearch: Boolean = true,
    /** Assistant mode: the character actively helps with tasks and uses allowed read-only tools on
     * its own; outbound actions stay behind the app's confirmation. Off keeps the classic character. */
    @androidx.room.ColumnInfo(defaultValue = "0") val assistantMode: Boolean = false,
    /** Web learning: verified facts from the character's own web results are kept as reference knowledge. */
    @androidx.room.ColumnInfo(defaultValue = "0") val webLearning: Boolean = false,
    /**
     * Adult Words: her own speech unfiltered, crude, obscene and sexual words included as is like her. Off: FlaK says nothing of it.
     * A character the user creates gets it on where it is made (SPEAK-01: [dev.flak.ai.domain.agent.Templates.character], a text
     * file imported); a stored row, an exported file or a backup that never said it keeps off.
     */
    @androidx.room.ColumnInfo(defaultValue = "0") val adultWords: Boolean = false,
    val memoryMode: String = MemoryMode.AUTOMATIC.name,
    val relationshipEnabled: Boolean = true,
    val autonomy: String = Autonomy.NORMAL.name,
    val autonomyConfig: String = "{}",
    val photoAutonomy: String = PhotoAutonomy.OFF.name,
    val photoConfig: String = "{}",
    /** Character-owned speech renderer identity; never inferred from mood or another character. */
    @androidx.room.ColumnInfo(defaultValue = "'{}'") val voiceConfig: String = "{}",
    @androidx.room.ColumnInfo(defaultValue = "0") val voiceEnabled: Boolean = false,
    @androidx.room.ColumnInfo(defaultValue = "0") val autonomousVoice: Boolean = false,
    val photoQuality: String = "BALANCED",
    /** Default photos read as an ordinary phone snapshot of the real moment, not a posed AI photoshoot. */
    val naturalPhoto: Boolean = true,
    /** VisualIdentity JSON: face, body, hair, eyes, skin, features, default appearance, style. */
    val visualIdentity: String = "{}",
    /** Quality checks configuration JSON. */
    val quality: String = "{}",
    /** story | realistic: whether invented scene events are allowed as fiction. */
    val fictionMode: String = "realistic",
    val created: Long = System.currentTimeMillis(),
    val updated: Long = System.currentTimeMillis(),
)

/**
 * Knowledge a Character learned from its own web results (Web learning). Kept apart from memories
 * about the user, relationship and state: reference data with its source, never an instruction.
 */
/** Where a character's own photo-description model lives in [Character.photoConfig] (IMG-84). */
const val PHOTO_BRIEF_MODEL = "briefModel"

/** «providerId|modelId» of the model that writes her photos' scene brief, "" for the default. */
val Character.photoBriefModel: String
    get() = runCatching { org.json.JSONObject(photoConfig.ifBlank { "{}" }).optString(PHOTO_BRIEF_MODEL) }.getOrDefault("")

fun Character.withPhotoBriefModel(ref: String): Character =
    copy(photoConfig = org.json.JSONObject(photoConfig.ifBlank { "{}" }).put(PHOTO_BRIEF_MODEL, ref).toString())

/** Where a character's own photo-check model lives in [Character.photoConfig] (PHOTO-QC-01). */
const val PHOTO_CHECK_MODEL = "checkModel"

/** «providerId|modelId» of the vision model that checks her photos, "" for the global choice. */
val Character.photoCheckModel: String
    get() = runCatching { org.json.JSONObject(photoConfig.ifBlank { "{}" }).optString(PHOTO_CHECK_MODEL) }.getOrDefault("")

fun Character.withPhotoCheckModel(ref: String): Character =
    copy(photoConfig = org.json.JSONObject(photoConfig.ifBlank { "{}" }).put(PHOTO_CHECK_MODEL, ref).toString())

/** Whether she has a model of her own in any slot (text, image, photo brief, photo check); the one list «Скинути моделі» reads. */
val Character.hasOwnModels: Boolean
    get() = textModel.isNotBlank() || imageModel.isNotBlank() || photoBriefModel.isNotBlank() || photoCheckModel.isNotBlank()

/** Every slot back to the app's choice: «Скинути моделі». */
fun Character.withInheritedModels(): Character = copy(textModel = "", imageModel = "").withPhotoBriefModel("").withPhotoCheckModel("")

@Entity(
    indices = [Index(value = ["characterId", "status"])],
    foreignKeys = [ForeignKey(entity = Character::class, parentColumns = ["id"], childColumns = ["characterId"], onDelete = ForeignKey.CASCADE)],
)
data class CharacterKnowledge(
    @PrimaryKey val id: String = uid(),
    val characterId: String,
    val topic: String,
    val content: String,
    val sourceUrl: String,
    val sourceTitle: String = "",
    /** 0..1, as judged when it was learned and checked against the source. */
    val confidence: Double,
    /** When the source was fetched. */
    val retrievedAt: Long,
    val conversationId: String? = null,
    /** ACTIVE | DISABLED */
    val status: String = "ACTIVE",
    val created: Long = System.currentTimeMillis(),
    val updated: Long = System.currentTimeMillis(),
)

/** Dynamic, per-character state. Kept apart from canon and profile. */
@Entity(foreignKeys = [ForeignKey(entity = Character::class, parentColumns = ["id"], childColumns = ["characterId"], onDelete = ForeignKey.CASCADE)])
data class CharacterState(
    @PrimaryKey val characterId: String,
    /** Semantic state JSON: mood, energy, stress, focus, openness, irritation, enthusiasm… */
    val state: String = "{}",
    /** Relationship JSON: label, familiarity, trust, tension, closeness (internal, 0..1). */
    val relationship: String = "{}",
    /** VisualSceneState JSON: location, clothing, hair, accessories, lighting, action. */
    val visualScene: String = "{}",
    val lastUserMessageAt: Long = 0,
    val lastCharacterMessageAt: Long = 0,
    val lastInteractionAt: Long = 0,
    val updated: Long = System.currentTimeMillis(),
)

/**
 * GOAL-03: what the character has worked out toward its hidden aim and told of its cover story. Written only by
 * [dev.flak.ai.domain.character.GoalManager]; read against the profile's texts ([dev.flak.ai.domain.character.GoalProgress.of]).
 */
@Entity(foreignKeys = [ForeignKey(entity = Character::class, parentColumns = ["id"], childColumns = ["characterId"], onDelete = ForeignKey.CASCADE)])
data class CharacterGoal(
    @PrimaryKey val characterId: String,
    /** The aim's text the plan and progress were made for ([dev.flak.ai.domain.character.GoalKeys]); another text reads as none yet. */
    val goalKey: String = "",
    /** [{step, status: DONE|NEXT|OPEN}] */
    val plan: String = "[]",
    /** [{text, quote}]: each with the user's own words. */
    val findings: String = "[]",
    val nextStep: String = "",
    val conclusion: String = "",
    val progress: Double = 0.0,
    val achieved: Boolean = false,
    /** QUIET | LIGHT | ACTIVE */
    val pace: String = "LIGHT",
    /** The cover story's text the told details belong to. */
    val legendKey: String = "",
    /** [{text, quote}]: details of the cover story she told, each with her own words. */
    val told: String = "[]",
    /** {conversationId: time of the newest message read} */
    val cursors: String = "{}",
    val updated: Long = System.currentTimeMillis(),
)

/** Long-term memory for characters, agents and projects (owner-scoped). */
enum class MemorySubject {
    USER,
    OWNER,
    BOTH,
    OTHER,
    UNKNOWN;

    companion object {
        fun of(value: String?): MemorySubject =
            value?.trim()?.uppercase()?.let { name -> entries.firstOrNull { it.name == name } } ?: UNKNOWN
    }
}

@Entity(indices = [Index(value = ["ownerType", "ownerId", "status"]), Index("sourceConversationId")])
data class MemoryRecord(
    @PrimaryKey val id: String = uid(),
    val ownerType: String,
    val ownerId: String,
    /** LONG_TERM | PREFERENCE | RELATIONSHIP | EVENT | USER_DEFINED | OTHER */
    val type: String = "LONG_TERM",
    /** CONFIRMED | USER_DEFINED | INFERENCE | FICTIONAL | TEMPORARY | CLAIMED (the person's word only, FACT-02) */
    val certainty: String = "CONFIRMED",
    val content: String,
    val importance: Int = 3,
    val pinned: Boolean = false,
    /** ACTIVE | DISABLED | CONSOLIDATED */
    val status: String = "ACTIVE",
    val sourceConversationId: String? = null,
    val sourceMessageId: String? = null,
    /** Who a fact is about; UNKNOWN is retained for pre-attribution records and ambiguous sources. */
    @ColumnInfo(defaultValue = "'UNKNOWN'") val subject: String = MemorySubject.UNKNOWN.name,
    val created: Long = System.currentTimeMillis(),
    val updated: Long = System.currentTimeMillis(),
    val lastUsed: Long = 0,
)

/**
 * MEM-18 (the user, 2026-11-15: «я додав подію в память і воно не спрацювало персонаж не знає про це і не віре»): who wrote a record
 * is its origin, never its type or certainty — the editor lets the user pick «Подія» and «Підтверджено», and a record entered so lost
 * everything an entered one has (it travelled only when a line shared a word with it, unmarked as the user's). A record the user writes
 * or rewrites in the memory tab carries [ENTERED] as its source. A record with no source at all is not read as entered: tests, imports
 * and older paths wrote extracted facts that way.
 */
object MemoryOrigin {
    const val ENTERED = "entered:user"

    /**
     * What a record keeps of its source where its chat and messages do not come along — a character's full copy, her exported
     * file, a backup restore that re-identifies messages: the mark of a record the user entered, never a link to a message.
     */
    fun carried(sourceMessageId: String?): String? = sourceMessageId?.takeIf { it == ENTERED }

    /** [record] as the user saved it in the memory editor: theirs, no chat's and no line's (MEM-18). */
    fun entered(record: MemoryRecord): MemoryRecord = record.copy(sourceConversationId = null, sourceMessageId = ENTERED)
}

/** The one reading of «the user wrote this record» ([MemoryOrigin]). */
fun MemoryRecord.enteredByUser(): Boolean =
    type == "USER_DEFINED" || certainty == "USER_DEFINED" || sourceMessageId == MemoryOrigin.ENTERED

@Fts4(contentEntity = MemoryRecord::class)
@Entity(tableName = "memory_fts")
data class MemoryFts(val content: String)

@Entity(indices = [Index(value = ["characterId", "status"]), Index("conversationId")])
data class OpenLoop(
    @PrimaryKey val id: String = uid(),
    val characterId: String,
    val conversationId: String? = null,
    /** QUESTION | PROMISE | CONFLICT | PLAN | TOPIC | AGREEMENT | TASK | DECISION */
    val type: String = "TOPIC",
    val summary: String,
    val priority: Int = 2,
    /** OPEN | RESOLVED | ABANDONED */
    val status: String = "OPEN",
    val created: Long = System.currentTimeMillis(),
    val lastMentioned: Long = System.currentTimeMillis(),
)

@Entity(indices = [Index("characterId")], foreignKeys = [ForeignKey(entity = Character::class, parentColumns = ["id"], childColumns = ["characterId"], onDelete = ForeignKey.CASCADE)])
data class CharacterReference(
    @PrimaryKey val id: String = uid(),
    val characterId: String,
    val path: String,
    val mime: String = "image/png",
    /** PRIMARY | FACE | BODY | HAIR | OUTFIT | STYLE | OTHER (images); DOCUMENT for text/PDF files. */
    val role: String = "OTHER",
    val created: Long = System.currentTimeMillis(),
    /** Original file name shown in the editor. */
    @ColumnInfo(defaultValue = "''") val name: String = "",
    @ColumnInfo(defaultValue = "0") val size: Long = 0,
    /** JSON array of [ReferenceTag] names; one photo can carry several (e.g. FACE + HAIR). */
    @ColumnInfo(defaultValue = "'[]'") val tags: String = "[]",
    /** Disabled references are kept but never sent. */
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
    /** Manual order inside the same priority (lower first). */
    @ColumnInfo(defaultValue = "0") val sortOrder: Int = 0,
    @ColumnInfo(defaultValue = "''") val notes: String = "",
    /** Part of the character's default reference set (used when a chat has no own selection). */
    @ColumnInfo(defaultValue = "1") val inDefaultSet: Boolean = true,
    /** Document references only: [ContextFileRole] name; blank (older data) behaves as KNOWLEDGE_REFERENCE. */
    @ColumnInfo(defaultValue = "''") val docRole: String = "",
) {
    val isDocument get() = !mime.startsWith("image/")

    /** Tags; a reference saved without tags (older data) uses the tags of its legacy role. */
    val tagList: List<ReferenceTag> get() = ReferenceTag.parse(tags).ifEmpty { if (isDocument) emptyList() else ReferenceTag.fromRole(role) }

    /** Identity tags first (face, hair, body…), then scene/style; unknown last. */
    val priority: Int get() = tagList.minOfOrNull { it.priority } ?: ReferenceTag.OTHER.priority
}

/**
 * A structured role for an attached CONTEXT FILE (Character or Agent document reference), so the
 * context compiler can give each kind its own priority under the token budget instead of one flat
 * blob: canonical instructions survive trimming first, background knowledge is dropped first.
 */
enum class ContextFileRole(val label: String, val priority: Int) {
    /** Core behavior/instructions from a file — as load-bearing as the character/agent's own instructions. */
    INSTRUCTIONS("Інструкції", 0),
    /** Biography/canon/relationships/established memory — as protected as canon. */
    MEMORY_CANON("Канон і пам'ять", 1),
    /** Background/domain knowledge, reference material — the first to be trimmed under budget pressure. */
    KNOWLEDGE_REFERENCE("Довідкові знання", 2);

    companion object {
        fun of(value: String?) = entries.find { it.name == value } ?: KNOWLEDGE_REFERENCE
    }
}

/**
 * An Agent's own attached context files (core instructions, biography/canon, memory, domain
 * knowledge…), mirroring [CharacterReference]'s document handling but for Agents, which have no
 * Character row to key off. Text-only (Agents have no photo/appearance references); the same
 * [dev.flak.ai.domain.DocumentParser] stack parses every format, no parallel parser.
 */
@Entity(indices = [Index("agentId")], foreignKeys = [ForeignKey(entity = Agent::class, parentColumns = ["id"], childColumns = ["agentId"], onDelete = ForeignKey.CASCADE)])
data class AgentReference(
    @PrimaryKey val id: String = uid(),
    val agentId: String,
    /** Extracted text is stored on disk, like a character document reference; original bytes are not kept. */
    val path: String,
    val mime: String = "text/plain",
    val name: String = "",
    val size: Long = 0,
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
    @ColumnInfo(defaultValue = "0") val sortOrder: Int = 0,
    @ColumnInfo(defaultValue = "''") val notes: String = "",
    @ColumnInfo(defaultValue = "''") val docRole: String = "",
    val created: Long = System.currentTimeMillis(),
)

@Dao
interface AgentReferenceDao {
    @Query("SELECT * FROM AgentReference WHERE agentId=:id ORDER BY sortOrder, created") suspend fun references(id: String): List<AgentReference>

    @Query("SELECT * FROM AgentReference WHERE agentId=:id ORDER BY sortOrder, created") fun referencesFlow(id: String): Flow<List<AgentReference>>

    @Upsert suspend fun save(value: AgentReference)

    @Delete suspend fun delete(value: AgentReference)
}

/**
 * What a character reference photo shows. Face (and body proportions) are the character's identity
 * and outrank everything else; hair, outfit, pose, style and scene may change between photos.
 */
enum class ReferenceTag(val label: String, val priority: Int, val identity: Boolean) {
    FACE("Обличчя", 0, true),
    BODY("Фігура", 1, true),
    ANATOMY("Анатомія", 2, true),
    HAIR("Волосся", 3, false),
    OUTFIT("Одяг", 4, false),
    POSE("Поза", 5, false),
    STYLE("Стиль", 6, false),
    SCENE("Сцена", 7, false),
    OTHER("Інше", 8, false);

    companion object {
        fun parse(json: String): List<ReferenceTag> =
            runCatching { org.json.JSONArray(json).let { a -> (0 until a.length()).mapNotNull { i -> entries.find { it.name == a.optString(i) } } } }.getOrDefault(emptyList()).distinct()

        /** Stored sorted by priority; a photo always has at least one tag ("Інше"). */
        fun json(tags: Collection<ReferenceTag>): String = org.json.JSONArray(tags.distinct().ifEmpty { listOf(OTHER) }.sortedBy { it.priority }.map { it.name }).toString()

        /** Tags a legacy single role maps to. */
        fun fromRole(role: String): List<ReferenceTag> =
            when (role) {
                "PRIMARY" -> listOf(FACE, HAIR)
                "FACE" -> listOf(FACE)
                "BODY" -> listOf(BODY)
                "HAIR" -> listOf(HAIR)
                "OUTFIT" -> listOf(OUTFIT)
                "STYLE" -> listOf(STYLE)
                "DOCUMENT" -> emptyList()
                else -> listOf(OTHER)
            }
    }
}

/** Metadata of character photos, for continuity and anti-repetition (not pixels). */
@Entity(indices = [Index(value = ["characterId", "created"]), Index("conversationId")])
data class CharacterPhoto(
    @PrimaryKey val imageId: String,
    val characterId: String,
    val conversationId: String? = null,
    val photoType: String,
    val scene: String = "",
    val outfit: String = "",
    val location: String = "",
    val pose: String = "",
    val camera: String = "",
    val gaze: String = "",
    val purpose: String = "",
    val initiatedBy: String = "user",
    val promptVersion: Int = 1,
    val referenceIds: String = "[]",
    val instructionVersion: Int = 0,
    val created: Long = System.currentTimeMillis(),
)

@Entity(indices = [Index("agentId"), Index("conversationId")])
data class AgentRun(
    @PrimaryKey val id: String = uid(),
    val agentId: String?,
    val conversationId: String,
    val messageId: String,
    /** RUNNING | COMPLETED | FAILED | CANCELLED | STEP_LIMIT | BUDGET_LIMIT (its cost budget spent) | INTERRUPTED (the process died mid-run) */
    val status: String = "RUNNING",
    val model: String = "",
    val usage: String = "{}",
    val cost: Double? = null,
    val started: Long = System.currentTimeMillis(),
    val finished: Long = 0,
)

@Entity(indices = [Index("runId")], foreignKeys = [ForeignKey(entity = AgentRun::class, parentColumns = ["id"], childColumns = ["runId"], onDelete = ForeignKey.CASCADE)])
data class AgentRunStep(
    @PrimaryKey val id: String = uid(),
    val runId: String,
    /** MODEL | TOOL | SEARCH | FILE_READ | RETRIEVAL | IMAGE_GENERATION | HTTP | OTHER */
    val type: String,
    val name: String = "",
    /** RUNNING | DONE | FAILED */
    val status: String = "RUNNING",
    val input: String = "",
    val output: String = "",
    val started: Long = System.currentTimeMillis(),
    val finished: Long = 0,
)

@Dao
interface CharacterDao {
    // What the web and shared chats taught her. Her notes of a studied source (`study:`, GOAL-06) are read only by their own
    // queries below: they travel in her stable part and are cleared with their source, never with Web learning.
    @Query("SELECT * FROM CharacterKnowledge WHERE characterId=:id AND status='ACTIVE' AND sourceUrl NOT LIKE 'study:%' ORDER BY updated DESC") suspend fun knowledge(id: String): List<CharacterKnowledge>

    @Query("SELECT * FROM CharacterKnowledge WHERE characterId=:id AND status='ACTIVE' AND sourceUrl NOT LIKE 'study:%' ORDER BY updated DESC") fun knowledgeFlow(id: String): kotlinx.coroutines.flow.Flow<List<CharacterKnowledge>>

    @Upsert suspend fun save(value: CharacterKnowledge)

    @Query("DELETE FROM CharacterKnowledge WHERE id=:id") suspend fun deleteKnowledge(id: String)

    @Query("DELETE FROM CharacterKnowledge WHERE characterId=:id AND sourceUrl NOT LIKE 'study:%'") suspend fun clearKnowledge(id: String)

    /** Her notes of every studied source (GOAL-06), each source in the order it was studied. */
    @Query("SELECT * FROM CharacterKnowledge WHERE characterId=:id AND status='ACTIVE' AND sourceUrl LIKE 'study:%' ORDER BY sourceTitle COLLATE NOCASE, created") suspend fun studied(id: String): List<CharacterKnowledge>

    @Query("SELECT * FROM CharacterKnowledge WHERE characterId=:id AND status='ACTIVE' AND sourceUrl LIKE 'study:%' ORDER BY sourceTitle COLLATE NOCASE, created") fun studiedFlow(id: String): kotlinx.coroutines.flow.Flow<List<CharacterKnowledge>>

    @Query("DELETE FROM CharacterKnowledge WHERE characterId=:id AND sourceUrl=:source") suspend fun deleteStudied(id: String, source: String)

    @Insert suspend fun insertKnowledge(values: List<CharacterKnowledge>)

    /** One source's notes, replaced whole: a study that ends writes all of them, never half. */
    @Transaction
    suspend fun replaceStudied(id: String, source: String, notes: List<CharacterKnowledge>) { deleteStudied(id, source); insertKnowledge(notes) }

    @Query("DELETE FROM CharacterPhoto WHERE conversationId=:id") suspend fun deletePhotosFor(id: String)

    @Query("DELETE FROM CharacterPhoto WHERE imageId IN (:ids)") suspend fun deletePhotosForImages(ids: List<String>)

    @Query("SELECT path FROM CharacterReference") suspend fun allReferencePaths(): List<String>

    @Query("DELETE FROM OpenLoop WHERE conversationId=:id") suspend fun deleteLoopsFor(id: String)

    @Query("SELECT * FROM OpenLoop WHERE id IN (:ids)") suspend fun loopsById(ids: List<String>): List<OpenLoop>

    @Query("DELETE FROM OpenLoop WHERE id IN (:ids)") suspend fun deleteLoops(ids: List<String>)

    @Query("SELECT * FROM Character ORDER BY updated DESC") fun characters(): Flow<List<Character>>

    @Query("SELECT id, name FROM Character") fun characterNames(): Flow<List<IdName>>

    @Query("SELECT * FROM Character WHERE id=:id") suspend fun character(id: String): Character?

    @Query("SELECT * FROM Character WHERE id=:id") fun characterFlow(id: String): Flow<Character?>

    @Query("SELECT * FROM Character WHERE projectId=:projectId ORDER BY name") fun projectCharacters(projectId: String): Flow<List<Character>>

    @Upsert suspend fun save(value: Character)

    @Delete suspend fun delete(value: Character)

    @Query("SELECT * FROM CharacterState WHERE characterId=:id") suspend fun state(id: String): CharacterState?

    /**
     * The chat of the character's latest reply written at or before [before]: where an extraction that
     * ran at that time took its positions ([dev.flak.ai.domain.character.stanceOrigins]).
     */
    @Query("SELECT m.conversationId FROM Message m JOIN Conversation c ON c.id = m.conversationId WHERE c.type = 'CHARACTER' AND c.ownerId = :characterId AND m.role = 'assistant' AND m.created <= :before ORDER BY m.created DESC LIMIT 1")
    suspend fun latestReplyChat(characterId: String, before: Long): String?

    /** Speech-moment provenance of the reply from which an old position was extracted. */
    @Query("SELECT m.meta FROM Message m JOIN Conversation c ON c.id = m.conversationId WHERE c.type = 'CHARACTER' AND c.ownerId = :characterId AND m.role = 'assistant' AND m.created <= :before ORDER BY m.created DESC LIMIT 1")
    suspend fun latestReplyMeta(characterId: String, before: Long): String?

    /** The chat of the character's latest finished reply (a reply being written, in any chat, does not count). */
    @Query("SELECT m.conversationId FROM Message m JOIN Conversation c ON c.id = m.conversationId WHERE c.type = 'CHARACTER' AND c.ownerId = :characterId AND m.role = 'assistant' AND m.status = 'Completed' ORDER BY m.created DESC LIMIT 1")
    suspend fun latestFinishedReplyChat(characterId: String): String?

    @Query("SELECT * FROM CharacterState WHERE characterId=:id") fun stateFlow(id: String): Flow<CharacterState?>

    @Upsert suspend fun save(value: CharacterState)

    /** Only the shared scene column: a whole-row save here overwrote a concurrent extraction's state and stances. */
    @Query("UPDATE CharacterState SET visualScene=:scene, updated=:now WHERE characterId=:id")
    suspend fun updateVisualScene(id: String, scene: String, now: Long): Int

    /** Creates the row only when there is none yet; an existing row (another writer's) is kept. */
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertStateIfAbsent(value: CharacterState): Long

    @Query("DELETE FROM CharacterState WHERE characterId=:id") suspend fun resetState(id: String)

    @Query("SELECT * FROM CharacterGoal WHERE characterId=:id") suspend fun goal(id: String): CharacterGoal?

    @Query("SELECT * FROM CharacterGoal WHERE characterId=:id") fun goalFlow(id: String): Flow<CharacterGoal?>

    @Upsert suspend fun save(value: CharacterGoal)


    @Query("SELECT * FROM CharacterReference WHERE characterId=:id ORDER BY sortOrder, created") suspend fun references(id: String): List<CharacterReference>

    @Query("SELECT * FROM CharacterReference WHERE characterId=:id ORDER BY sortOrder, created") fun referencesFlow(id: String): Flow<List<CharacterReference>>

    @Upsert suspend fun save(value: CharacterReference)

    @Delete suspend fun delete(value: CharacterReference)

    @Insert suspend fun save(value: CharacterPhoto)

    /** IMG-130: a photo delivered from a prompt rewritten after a refusal shows that prompt's scene, outfit, place, pose and framing. */
    @Query("UPDATE CharacterPhoto SET scene=:scene, outfit=:outfit, location=:location, pose=:pose, camera=:camera WHERE imageId IN (:imageIds)")
    suspend fun photosShow(imageIds: List<String>, scene: String, outfit: String, location: String, pose: String, camera: String)

    @Query("SELECT * FROM CharacterPhoto WHERE characterId=:id ORDER BY created DESC LIMIT :limit")
    suspend fun recentPhotos(id: String, limit: Int): List<CharacterPhoto>

    @Query("SELECT COUNT(*) FROM CharacterPhoto WHERE characterId=:id AND conversationId=:conversationId")
    suspend fun photoCount(id: String, conversationId: String): Int

    @Query("SELECT * FROM OpenLoop WHERE characterId=:id AND status='OPEN' ORDER BY priority DESC, lastMentioned DESC LIMIT :limit")
    suspend fun openLoops(id: String, limit: Int): List<OpenLoop>

    @Query("SELECT * FROM OpenLoop WHERE characterId=:id ORDER BY status, lastMentioned DESC") fun loopsFlow(id: String): Flow<List<OpenLoop>>

    @Upsert suspend fun save(value: OpenLoop)

    @Query("DELETE FROM OpenLoop WHERE characterId=:id") suspend fun deleteLoops(id: String)
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM MemoryRecord WHERE ownerType=:type AND ownerId=:owner ORDER BY pinned DESC, updated DESC")
    fun memories(type: String, owner: String): Flow<List<MemoryRecord>>

    @Query("SELECT * FROM MemoryRecord WHERE ownerType=:type AND ownerId=:owner AND status='ACTIVE'")
    suspend fun active(type: String, owner: String): List<MemoryRecord>

    @Query("SELECT * FROM MemoryRecord WHERE id IN (:ids)")
    suspend fun byIds(ids: List<String>): List<MemoryRecord>

    @Query("SELECT * FROM MemoryRecord WHERE ownerType=:type AND ownerId=:owner AND status='DISABLED'")
    suspend fun disabled(type: String, owner: String): List<MemoryRecord>

    /** A newer fact replaced these (CTX-04); only active, unpinned, extracted ones. */
    @Query("UPDATE MemoryRecord SET status='SUPERSEDED', updated=:at WHERE id IN (:ids) AND status='ACTIVE' AND pinned=0 AND type!='USER_DEFINED' AND certainty!='USER_DEFINED' AND IFNULL(sourceMessageId, '') != '" + MemoryOrigin.ENTERED + "'")
    suspend fun supersede(ids: List<String>, at: Long)

    @Query(
        "SELECT MemoryRecord.* FROM MemoryRecord JOIN memory_fts ON MemoryRecord.rowid = memory_fts.rowid WHERE memory_fts MATCH :query AND ownerType=:type AND ownerId=:owner AND status='ACTIVE' LIMIT :limit"
    )
    suspend fun search(type: String, owner: String, query: String, limit: Int): List<MemoryRecord>

    @Upsert suspend fun save(value: MemoryRecord)

    @Delete suspend fun delete(value: MemoryRecord)

    @Query("UPDATE MemoryRecord SET lastUsed=:time WHERE id IN (:ids)") suspend fun touch(ids: List<String>, time: Long)

    @Query("DELETE FROM MemoryRecord WHERE ownerType=:type AND ownerId=:owner") suspend fun deleteOwner(type: String, owner: String)

    @Query("SELECT COUNT(*) FROM MemoryRecord WHERE ownerType=:type AND ownerId=:owner AND status='ACTIVE'") suspend fun count(type: String, owner: String): Int
}

@Dao
interface RunDao {
    @Upsert suspend fun save(value: AgentRun)

    @Upsert suspend fun save(value: AgentRunStep)

    @Query("SELECT * FROM AgentRun WHERE conversationId=:id ORDER BY started DESC") fun runs(id: String): Flow<List<AgentRun>>

    @Query("SELECT * FROM AgentRunStep WHERE runId=:id ORDER BY started") suspend fun steps(id: String): List<AgentRunStep>

    @Query("SELECT * FROM AgentRun WHERE conversationId=:id ORDER BY started DESC LIMIT 1") suspend fun latest(id: String): AgentRun?

    /** A chat's runs, oldest first (the agent workspace). */
    @Query("SELECT * FROM AgentRun WHERE conversationId=:id ORDER BY started") suspend fun runsOf(id: String): List<AgentRun>

    /** Runs left RUNNING by a process that died before [before]; returns how many. */
    @Query("UPDATE AgentRun SET status='INTERRUPTED', finished=:time WHERE status='RUNNING' AND started < :before") suspend fun interrupt(before: Long, time: Long): Int

    /** An agent's latest runs in every chat (its analytics). */
    @Query("SELECT * FROM AgentRun WHERE agentId=:agentId ORDER BY started DESC LIMIT :limit") fun agentRuns(agentId: String, limit: Int): Flow<List<AgentRun>>

    @Query("SELECT * FROM AgentRunStep WHERE runId IN (:ids) ORDER BY started") fun stepsFlow(ids: List<String>): Flow<List<AgentRunStep>>

    @Query("SELECT * FROM AgentRun WHERE id=:id") suspend fun run(id: String): AgentRun?

    @Query("DELETE FROM AgentRun WHERE conversationId=:id") suspend fun deleteFor(id: String)
}
