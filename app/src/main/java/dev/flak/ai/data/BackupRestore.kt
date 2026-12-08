package dev.flak.ai.data

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.zip.ZipInputStream
import javax.inject.Inject
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * Additive restore: imported IDs never collide with existing rows or credential identifiers.
 *
 * Accepts backups written by schema 4 through the current schema. Legacy conversations are converted to the typed
 * (type + ownerId) representation; columns missing from older backups take neutral defaults.
 * Dangling rows whose owner no longer exists in the archive (e.g. a photo record of a deleted
 * image) are dropped instead of being attached to the wrong entity.
 */
class BackupRestore
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val database: LumaDatabase,
    private val preferences: Preferences? = null,
) {
    /** What came back: the chats, and how many files the archive names but does not hold (deleted before the export). */
    data class Restored(val chats: Int, val missingFiles: Int)

    suspend fun restore(uri: Uri): Int = restoreAll(uri).chats

    suspend fun restoreAll(uri: Uri): Restored =
        withContext(Dispatchers.IO) {
            val stage = File(context.cacheDir, "restore-${uid()}").apply { mkdirs() }
            val published = mutableListOf<File>()
            var committed = false
            try {
                unpack(uri, stage)
                val bundle = BackupJson.read(File(stage, "data.json"))
                val schema = bundle.optInt("schema")
                require(bundle.optString("format") == "FlaK backup" && bundle.optInt("version") == 1 && schema in 4..LATEST_VERSION) {
                    ui(dev.flak.ai.R.string.backup_unsupported)
                }
                val rows =
                    TABLES.associateWith { table ->
                        val records = bundle.optJSONArray(table) ?: JSONArray()
                        (0 until records.length()).map { records.getJSONObject(it) }.toMutableList()
                    }
                if (schema < 6) rows.getValue("Conversation").forEach(::legacyConversation)
                // A photo or a document deleted in the Library leaves the rows that name it. Only that link is lost: refusing the
                // archive for it left the user with no chats at all (DAT-01).
                val staged = File(stage, "media").list().orEmpty().toSet()
                val missing = mutableSetOf<String>()
                fun held(path: String): Boolean = File(path).name.let { name -> (name in staged).also { if (!it) missing += name } }
                // A row that is nothing but its file goes before ids are given out, so nothing refers to it.
                FILE_TABLES.forEach { table -> rows.getValue(table).retainAll { held(it.optString("path")) } }
                val ids =
                    TABLES.filter { it !in setOf("ModelEntity", "CharacterState", "CharacterGoal", "CharacterPhoto", "VisualState") }
                        .associateWith { table ->
                            val originals = rows.getValue(table).map { it.getString("id") }
                            require(originals.distinct().size == originals.size) { ui(dev.flak.ai.R.string.backup_duplicate_ids, table) }
                            originals.associateWith { uid() }
                        }
                fun ref(table: String, id: String?): String? = id?.let { ids.getValue(table)[it] }
                fun modelRef(value: String): String =
                    if (value.isBlank()) ""
                    else ref("ProviderEntity", value.substringBefore('|'))?.let { "$it|${value.substringAfter('|')}" }.orEmpty()
                val media =
                    File(stage, "media").listFiles().orEmpty().associate { source ->
                        source.name to File(context.filesDir, "media/${uid()}-${portableName(source.name)}")
                    }
                val avatars =
                    File(stage, "character-avatars").listFiles().orEmpty().associate { source ->
                        source.name to File(context.filesDir, "character-avatars/${uid()}-${portableName(source.name)}")
                    }
                fun mediaPath(path: String): String? = if (held(path)) media.getValue(File(path).name).absolutePath else null
                fun attachment(value: String): String? =
                    if (value.startsWith("data:")) value
                    else {
                        require(value.contains('|')) { ui(dev.flak.ai.R.string.backup_damaged_attachment) }
                        mediaPath(value.substringAfter('|'))?.let { value.substringBefore('|') + "|" + it }
                    }
                /** An optional file of [o]: its new path, or no such field when the archive does not hold it. */
                fun optionalFile(o: JSONObject, field: String) {
                    val path = o.optString(field).takeIf(String::isNotBlank) ?: return
                    mediaPath(path)?.let { o.put(field, it) } ?: o.remove(field)
                }
                /** The entries of [list] whose own file ([field]) the archive holds. */
                fun withFiles(list: JSONArray, field: String): JSONArray =
                    JSONArray((0 until list.length()).map { list.getJSONObject(it) }.filter { o -> mediaPath(o.getString(field))?.let { o.put(field, it) } != null })
                /** Optional link: remapped, or null when the target is not part of the archive. */
                fun optional(row: JSONObject, field: String, table: String) {
                    if (!row.has(field) || row.isNull(field)) return
                    val value = row.getString(field)
                    if (value.isEmpty()) return
                    row.put(field, ref(table, value) ?: JSONObject.NULL)
                }
                /** Required link: false when the parent is missing, so the row gets dropped. */
                fun required(row: JSONObject, field: String, table: String): Boolean {
                    val mapped = ref(table, row.optString(field)) ?: return false
                    row.put(field, mapped)
                    return true
                }
                fun optionalText(row: JSONObject, field: String, table: String) {
                    val value = row.optString(field)
                    if (value.isNotEmpty()) row.put(field, ref(table, value).orEmpty())
                }
                val ownerTable = mapOf("PROJECT" to "Project", "AGENT" to "Agent", "CHARACTER" to "Character")
                /**
                 * Row ids nested in JSON (message metadata, image metadata, a pending visual proposal)
                 * follow their rows. An id that is not in the archive is cleared: left as it was, it
                 * would name the original row when the archive is restored next to it. Labels in a
                 * reference list ("attached", "previous_shot") are kept.
                 */
                fun remapNested(o: JSONObject) {
                    for (key in o.keys().asSequence().toList()) {
                        val value = o.get(key)
                        val scalar = NESTED_IDS[key]
                        val list = NESTED_ID_LISTS[key]
                        when {
                            scalar != null && value is String -> { if (value.isNotEmpty()) o.put(key, ref(scalar, value).orEmpty()) }
                            list != null && value is JSONArray -> {
                                val mapped = JSONArray()
                                for (i in 0 until value.length()) {
                                    val v = value.optString(i)
                                    (ref(list, v) ?: v.takeIf { it in REFERENCE_LABELS })?.let(mapped::put)
                                }
                                o.put(key, mapped)
                            }
                            value is JSONObject -> remapNested(value)
                            value is JSONArray -> for (i in 0 until value.length()) value.optJSONObject(i)?.let(::remapNested)
                        }
                    }
                }
                // Stances and the scene's focus name the chat they belong to (Stance.conversationId,
                // StateSnapshot.focusChat). Not remapped before, every chat's position vanished after a
                // restore. A chat missing from the archive keeps its old id: the position stays scoped (not
                // shown) instead of becoming the character's own ("").
                fun remapCharacterState(row: JSONObject) {
                    val raw = row.optString("state")
                    if (raw.isBlank()) return
                    val o = runCatching { JSONObject(raw) }.getOrNull() ?: return
                    o.optJSONArray("stances")?.let { arr ->
                        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { st ->
                            val id = if (st.has("conversationId") && !st.isNull("conversationId")) st.optString("conversationId") else ""
                            if (id.isNotEmpty()) st.put("conversationId", ref("Conversation", id) ?: id)
                        }
                    }
                    // The chat the mood was read from (StateSnapshot.readChat) too: left stale, the mood travelled next
                    // to the turns it was read from after a restore (the rc.7 «louder and longer» loop).
                    for (key in listOf("focusChat", "readChat")) {
                        val chat = o.optString(key)
                        if (chat.isNotEmpty()) o.put(key, ref("Conversation", chat) ?: chat)
                    }
                    row.put("state", o.toString())
                }
                fun remapNestedText(row: JSONObject, field: String) {
                    if (!row.has(field) || row.isNull(field)) return
                    val raw = row.getString(field)
                    if (raw.isBlank()) return
                    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
                    remapNested(json)
                    row.put(field, json.toString())
                }
                rows.forEach { (table, records) ->
                    records.retainAll { row ->
                        if (table in ids) row.put("id", ids.getValue(table).getValue(row.getString("id")))
                        when (table) {
                            "Project" -> {
                                listOf("textModel", "imageModel", "videoModel", "researchModel").forEach { f ->
                                    if (row.has(f)) row.put(f, modelRef(row.getString(f)))
                                }
                                true
                            }
                            "Agent" -> {
                                optional(row, "projectId", "Project")
                                val rawAvatar = row.optString("avatar")
                                if ('/' in rawAvatar || '\\' in rawAvatar) {
                                    row.put("avatar", media[File(rawAvatar).name]?.absolutePath.orEmpty())
                                }
                                row.put("model", modelRef(row.getString("model")))
                                row.put("fallbackModel", modelRef(row.getString("fallbackModel")))
                                true
                            }
                            "Character" -> {
                                optional(row, "projectId", "Project")
                                val rawAvatar = row.optString("avatar")
                                when {
                                    rawAvatar.startsWith("avatar:") -> {
                                        val mappedAvatar = avatars[File(rawAvatar.removePrefix("avatar:")).name]
                                        row.put("avatar", mappedAvatar?.let { "avatar:${it.absolutePath}" }.orEmpty())
                                    }
                                    '/' in rawAvatar || '\\' in rawAvatar -> {
                                        row.put("avatar", media[File(rawAvatar).name]?.absolutePath.orEmpty())
                                    }
                                }
                                row.put("textModel", modelRef(row.optString("textModel")))
                                row.put("imageModel", modelRef(row.optString("imageModel")))
                                if (row.has("videoModel")) row.put("videoModel", modelRef(row.optString("videoModel")))
                                if (row.has("photoConfig")) {
                                    val photo = JSONObject(row.optString("photoConfig").ifBlank { "{}" })
                                    if (photo.has(PHOTO_BRIEF_MODEL)) photo.put(PHOTO_BRIEF_MODEL, modelRef(photo.optString(PHOTO_BRIEF_MODEL)))
                                    if (photo.has(PHOTO_CHECK_MODEL)) photo.put(PHOTO_CHECK_MODEL, modelRef(photo.optString(PHOTO_CHECK_MODEL)))
                                    row.put("photoConfig", photo.toString())
                                }
                                if (row.has("voiceConfig")) {
                                    val voice = JSONObject(row.optString("voiceConfig", "{}"))
                                    val old = voice.optString("providerId")
                                    if (old.isNotBlank()) voice.put("providerId", ref("ProviderEntity", old).orEmpty())
                                    row.put("voiceConfig", voice.toString())
                                }
                                true
                            }
                            "Conversation" -> {
                                optional(row, "projectId", "Project")
                                val owner = ownerTable[row.optString("type")]
                                val keep =
                                    if (owner == null) { row.put("ownerId", JSONObject.NULL); true }
                                    else required(row, "ownerId", owner)
                                if (!keep) {
                                    // Owner is gone: keep the history as an ordinary chat, never re-home it.
                                    row.put("type", ConversationType.MAIN.name).put("ownerId", JSONObject.NULL)
                                }
                                if (row.has("modelOverride")) row.put("modelOverride", modelRef(row.getString("modelOverride")))
                                // The chat's own generator and reference choices name restored rows by id:
                                // copied unchanged, they pointed at providers and photos that no longer exist.
                                if (row.has("chatConfig")) {
                                    val config = runCatching { JSONObject(row.optString("chatConfig", "{}").ifBlank { "{}" }) }.getOrDefault(JSONObject())
                                    listOf("imageModel", "videoModel", "researchModel", "speechModel").forEach { f ->
                                        config.optString(f).takeIf { config.has(f) && !config.isNull(f) && it.isNotBlank() }?.let { value ->
                                            modelRef(value).let { mapped -> if (mapped.isBlank()) config.remove(f) else config.put(f, mapped) }
                                        }
                                    }
                                    config.optJSONArray("references")?.let { refs ->
                                        config.put("references", JSONArray((0 until refs.length()).mapNotNull { ref("CharacterReference", refs.optString(it)) }))
                                    }
                                    config.optJSONObject("room")?.let { room ->
                                        room.optJSONArray("members")?.let { members ->
                                            room.put("members", JSONArray((0 until members.length()).mapNotNull { ref("Character", members.optString(it)) }))
                                        }
                                    }
                                    row.put("chatConfig", config.toString())
                                }
                                val refs = JSONArray(row.optString("draftAttachments", "[]"))
                                val drafts = (0 until refs.length()).map { refs.getJSONObject(it) }.filter { a -> attachment(a.getString("value"))?.let { a.put("value", it) } != null }
                                drafts.forEach { optionalFile(it, "originalPath") }
                                row.put("draftAttachments", JSONArray(drafts).toString())
                                true
                            }
                            "Message" -> {
                                if (row.has("audio")) {
                                    val audio = JSONObject(row.optString("audio", "{}"))
                                    optionalFile(audio, "path")
                                    audio.optString("providerId").takeIf { it.isNotBlank() }?.let { audio.put("providerId", ref("ProviderEntity", it).orEmpty()) }
                                    if (audio.has("jobId")) audio.put("jobId", "") // execution jobs are intentionally not exported
                                    row.put("audio", audio.toString())
                                }
                                val images = JSONArray(row.getString("images"))
                                row.put("images", JSONArray((0 until images.length()).mapNotNull { attachment(images.getString(it)) }).toString())
                                val meta = JSONObject(row.optString("meta", "{}").ifBlank { "{}" })
                                meta.optJSONArray("files")?.let { files ->
                                    val kept = withFiles(files, "path")
                                    for (i in 0 until kept.length()) optionalFile(kept.getJSONObject(i), "originalPath")
                                    meta.put("files", kept)
                                }
                                meta.optJSONArray("videos")?.let { videos ->
                                    meta.put("videos", withFiles(videos, "path"))
                                }
                                meta.optString("video").takeIf { it.isNotBlank() }?.let { v ->
                                    val path = v.substringAfter('|')
                                    val mapped = media[File(path).name]?.absolutePath
                                    if (mapped != null) meta.put("video", if ('|' in v) v.substringBefore('|') + "|" + mapped else mapped)
                                    else meta.remove("video")
                                }
                                meta.optString("sourceImagePath").takeIf { it.isNotBlank() }?.let { p ->
                                    val path = p.substringAfter('|')
                                    val mapped = media[File(path).name]?.absolutePath
                                    if (mapped != null) meta.put("sourceImagePath", if ('|' in p) p.substringBefore('|') + "|" + mapped else mapped)
                                    else meta.remove("sourceImagePath")
                                }
                                optionalText(meta, "researchId", "Research")
                                // «@агент» / «@персонаж» (FlaK 3.0 E5) name rows by id; a mention whose target is
                                // not in the archive keeps its name for display and resolves to nothing.
                                meta.optJSONObject(dev.flak.ai.domain.Mention.KEY)?.let { m ->
                                    val table = when (m.optString("type")) {
                                        dev.flak.ai.domain.Mention.AGENT -> "Agent"
                                        dev.flak.ai.domain.Mention.CHARACTER -> "Character"
                                        else -> null
                                    }
                                    if (table != null) optionalText(m, "id", table)
                                }
                                meta.optJSONObject(dev.flak.ai.domain.AS_AGENT_META)?.let { optionalText(it, "id", "Agent") }
                                meta.optJSONObject(dev.flak.ai.domain.ROOM_SPEAKER_META)?.let { optionalText(it, "id", "Character") }
                                // Image failures, visual evidence and traces: retry, «Запропонувати альтернативу»
                                // and the photo referents read these ids.
                                remapNested(meta)
                                if (row.has("meta")) row.put("meta", meta.toString())
                                if (row.getString("status") in setOf("Connecting", "Preparing", "Streaming", "ToolCall", "Thinking"))
                                    row.put("status", "Cancelled")
                                required(row, "conversationId", "Conversation")
                            }
                            "ModelEntity" -> required(row, "providerId", "ProviderEntity")
                            // A character's sources (GOAL-06) are owned by `character:<id>`, a project's files by the project.
                            "Document" -> dev.flak.ai.domain.character.CharacterSources.characterOf(row.optString("projectId"))
                                ?.let { id -> ref("Character", id)?.let { row.put("projectId", dev.flak.ai.domain.character.CharacterSources.owner(it)); true } ?: false }
                                ?: required(row, "projectId", "Project")
                            "Research" -> {
                                optional(row, "agentId", "Agent")
                                if (row.has("config")) runCatching { JSONObject(row.optString("config", "{}").ifBlank { "{}" }) }.getOrNull()?.let { config ->
                                    listOf("plannerModel", "readerModel", "synthesisModel", "fallbackModel").forEach { f ->
                                        config.optString(f).takeIf { it.isNotBlank() }?.let { config.put(f, modelRef(it)) }
                                    }
                                    row.put("config", config.toString())
                                }
                                optionalText(row, "providerId", "ProviderEntity")
                                optional(row, "projectId", "Project")
                                optional(row, "conversationId", "Conversation")
                                if (row.getString("state") in setOf("Planning", "Running", "Synthesizing", "PLANNING", "SEARCHING", "READING", "ANALYZING", "VERIFYING", "SYNTHESIZING", "VALIDATING"))
                                    row.put("state", "CANCELLED")
                                true
                            }
                            "ResearchQuery", "ResearchClaim" -> required(row, "researchId", "Research")
                            "ResearchSource" -> {
                                optional(row, "discoveredBy", "ResearchQuery")
                                required(row, "researchId", "Research")
                            }
                            "ResearchChunk" -> required(row, "researchId", "Research") && required(row, "sourceId", "ResearchSource")
                            "ResearchEvidence" -> {
                                optional(row, "chunkId", "ResearchChunk")
                                required(row, "researchId", "Research") && required(row, "claimId", "ResearchClaim") && required(row, "sourceId", "ResearchSource")
                            }
                            "ResearchContradiction" -> required(row, "researchId", "Research") && required(row, "claimId", "ResearchClaim") && required(row, "sourceA", "ResearchSource") && required(row, "sourceB", "ResearchSource")
                            "ResearchCitation" -> {
                                optional(row, "sourceId", "ResearchSource")
                                required(row, "researchId", "Research")
                            }
                            "Usage" -> {
                                val oldCid = row.optString("conversationId")
                                if (oldCid.isNotEmpty()) {
                                    // Preserve non-chat scopes (researchId, projectId, GeneratedImage.id) when remapping; only replace matching ids.
                                    val mappedCid = ref("Conversation", oldCid)
                                        ?: ref("Research", oldCid)
                                        ?: ref("Project", oldCid)
                                        ?: ref("GeneratedImage", oldCid)
                                        ?: ""
                                    row.put("conversationId", mappedCid)
                                }
                                optional(row, "projectId", "Project")
                                val rawText = row.optString("raw")
                                if (rawText.isNotBlank()) {
                                    runCatching { JSONObject(rawText) }.getOrNull()?.let { rawObj ->
                                        for (k in listOf(dev.flak.ai.domain.UsageMath.TURN, dev.flak.ai.domain.UsageMath.ROOT_TURN)) {
                                            val v = rawObj.optString(k)
                                            if (v.isNotEmpty()) {
                                                val mappedMsg = ref("Message", v)
                                                if (mappedMsg != null) rawObj.put(k, mappedMsg) else rawObj.remove(k)
                                            }
                                        }
                                        row.put("raw", rawObj.toString())
                                    }
                                }
                                true
                            }
                            "GeneratedImage" -> {
                                row.put("path", mediaPath(row.getString("path")))
                                optionalText(row, "providerId", "ProviderEntity")
                                remapNestedText(row, "metadata")
                                if (row.has("references")) row.put("references", JSONArray(row.optString("references", "[]").ifBlank { "[]" }).let { refs ->
                                    // Reference ids, or labels of attached images, which stay as they are.
                                    JSONArray((0 until refs.length()).map { refs.optString(it) }.map { ref("CharacterReference", it) ?: it })
                                }.toString())
                                true
                            }
                            "LibraryItem" -> {
                                row.put("path", mediaPath(row.getString("path")))
                                optional(row, "conversationId", "Conversation")
                                true
                            }
                            "AgentReference" -> {
                                if (required(row, "agentId", "Agent")) {
                                    row.put("path", mediaPath(row.getString("path")))
                                    true
                                } else false
                            }
                            "CharacterState" -> required(row, "characterId", "Character").also { if (it) remapCharacterState(row) }
                            // GOAL-03: the notes follow their character; which chats were read is read again (chat ids are new).
                            "CharacterGoal" -> required(row, "characterId", "Character").also { if (it) row.put("cursors", "{}") }
                            "MemoryRecord" -> {
                                optional(row, "sourceConversationId", "Conversation")
                                val source = row.optString("sourceMessageId")
                                if (source.startsWith("consolidated:"))
                                    row.put("sourceMessageId", "consolidated:" + source.removePrefix("consolidated:").split(',').mapNotNull { ref("MemoryRecord", it) }.joinToString(","))
                                // MEM-18: the user's mark is no message to re-identify; read as one it became null and the record was no longer theirs.
                                else if (MemoryOrigin.carried(source) == null) optional(row, "sourceMessageId", "Message")
                                val ownerType = row.optString("ownerType")
                                when (ownerType) {
                                    "ORDINARY" -> row.optString("ownerId").isNotBlank()
                                    else -> ownerTable[ownerType]?.let { required(row, "ownerId", it) } ?: false
                                }
                            }
                            // Web learning (v24): the character's learned facts belong to the character.
                            "CharacterKnowledge" -> {
                                optional(row, "conversationId", "Conversation")
                                required(row, "characterId", "Character")
                            }
                            "OpenLoop" -> {
                                optional(row, "conversationId", "Conversation")
                                required(row, "characterId", "Character")
                            }
                            "CharacterReference" -> {
                                row.put("path", mediaPath(row.getString("path")))
                                required(row, "characterId", "Character")
                            }
                            "CharacterPhoto" -> {
                                optional(row, "conversationId", "Conversation")
                                val refs = JSONArray(row.optString("referenceIds", "[]"))
                                val mapped = JSONArray()
                                for (i in 0 until refs.length()) ref("CharacterReference", refs.getString(i))?.let(mapped::put)
                                row.put("referenceIds", mapped.toString())
                                required(row, "imageId", "GeneratedImage") && required(row, "characterId", "Character")
                            }
                            "AgentRun" -> {
                                optional(row, "agentId", "Agent")
                                required(row, "conversationId", "Conversation") && required(row, "messageId", "Message")
                            }
                            "AgentRunStep" -> required(row, "runId", "AgentRun")
                            "VisualSnapshot" -> {
                                optional(row, "characterId", "Character")
                                optionalText(row, "requestMessageId", "Message")
                                fun remapArray(field: String, table: String, keepUnknown: Boolean) {
                                    val source = JSONArray(row.optString(field, "[]").ifBlank { "[]" })
                                    val mapped = JSONArray()
                                    for (i in 0 until source.length()) {
                                        val v = source.getString(i)
                                        val target = ref(table, v)
                                        // Labels such as "previous_shot" / "attached" are kept; unknown ids are dropped.
                                        if (target != null) mapped.put(target) else if (keepUnknown && v in setOf("previous_shot", "previous", "attached")) mapped.put(v)
                                    }
                                    row.put(field, mapped.toString())
                                }
                                remapArray("images", "GeneratedImage", false)
                                remapArray("references", "CharacterReference", true)
                                required(row, "conversationId", "Conversation") && required(row, "messageId", "Message")
                            }
                            "VisualState" -> {
                                optional(row, "characterId", "Character")
                                optionalText(row, "activeImageId", "GeneratedImage")
                                optionalText(row, "activeSnapshotId", "VisualSnapshot")
                                remapNestedText(row, "pendingProposal")
                                row.put("activeImage", row.optString("activeImage").takeIf { it.isNotBlank() }?.let { runCatching { attachment(it) }.getOrNull() }.orEmpty())
                                required(row, "conversationId", "Conversation")
                            }
                            else -> true
                        }
                    }
                }
                rows.getValue("Research").forEach { optional(it, "parentId", "Research") }
                rows.getValue("ResearchSource").forEach { optional(it, "lineageId", "ResearchSource"); optional(it, "citedBy", "ResearchSource") }
                // Steps whose run was dropped above must go too.
                val runs = rows.getValue("AgentRun").map { it.getString("id") }.toSet()
                rows.getValue("AgentRunStep").retainAll { it.getString("runId") in runs }
                currentCoroutineContext().ensureActive()
                // Once publishing starts, complete the small commit/rollback section even if UI leaves.
                withContext(NonCancellable) {
                    media.forEach { (name, target) ->
                        target.parentFile!!.mkdirs()
                        published += target
                        move(File(stage, "media/$name"), target)
                    }
                    avatars.forEach { (name, target) ->
                        target.parentFile!!.mkdirs()
                        published += target
                        move(File(stage, "character-avatars/$name"), target)
                    }
                    database.withTransaction {
                        val db = database.openHelper.writableDatabase
                        fun usageDedupKey(created: Long, provider: String, model: String, latencyMs: Long, kind: String, raw: String): String {
                            val stripped = runCatching {
                                JSONObject(raw.ifBlank { "{}" }).apply {
                                    remove(dev.flak.ai.domain.UsageMath.TURN)
                                    remove(dev.flak.ai.domain.UsageMath.ROOT_TURN)
                                }.toString()
                            }.getOrDefault(raw)
                            return "$created|$provider|$model|$latencyMs|$kind|$stripped"
                        }
                        val existingUsage = db.query("SELECT created, provider, model, latencyMs, kind, raw FROM Usage").use { c ->
                            buildSet {
                                while (c.moveToNext()) {
                                    add(usageDedupKey(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3), c.getString(4), c.getString(5)))
                                }
                            }
                        }
                        TABLES.forEach { table ->
                            val columns = columns(db, table)
                            rows.getValue(table).forEach { row ->
                                if (table == "Usage") {
                                    val key = usageDedupKey(
                                        row.optLong("created"),
                                        row.optString("provider"),
                                        row.optString("model"),
                                        row.optLong("latencyMs"),
                                        row.optString("kind", "chat"),
                                        row.optString("raw"),
                                    )
                                    if (key in existingUsage) return@forEach
                                }
                                val keys = row.keys().asSequence().toSet()
                                if (schema == LATEST_VERSION) require(keys == columns.keys) { ui(dev.flak.ai.R.string.backup_bad_fields, table) }
                                else require(columns.keys.containsAll(keys)) { ui(dev.flak.ai.R.string.backup_bad_fields, table) }
                                val names = mutableListOf<String>()
                                val args = mutableListOf<Any?>()
                                columns.forEach { (column, info) ->
                                    val value = if (row.has(column)) row.get(column) else info.fallback
                                    if (value == null) return@forEach // SQLite column default applies
                                    names += column
                                    args +=
                                        when (value) {
                                            JSONObject.NULL -> null
                                            is Int, is Long -> (value as Number).toLong()
                                            is Number -> value.toDouble()
                                            is Boolean -> if (value) 1L else 0L
                                            is String -> value
                                            else -> error(ui(dev.flak.ai.R.string.backup_bad_value, "$table.$column"))
                                        }
                                }
                                // Identifiers are quoted: some columns (e.g. "references") are SQL keywords.
                                db.execSQL(
                                    "INSERT INTO \"$table\"(${names.joinToString(",") { "\"$it\"" }}) VALUES(${names.joinToString(",") { "?" }})",
                                    args.toTypedArray(),
                                )
                            }
                        }
                        db.execSQL(
                            "INSERT INTO document_fts(documentId,projectId,name,text) SELECT id,projectId,name,text FROM Document WHERE id NOT IN (SELECT documentId FROM document_fts)"
                        )
                    }
                    // Commit point: once DB rows commit, never delete published media/avatars even if post-commit prefs sync fails.
                    committed = true
                    runCatching { database.invalidationTracker.refreshVersionsAsync() }
                    val settingsJson = bundle.optJSONObject("settings")
                    if (preferences != null && settingsJson != null) {
                        // What the user has already set on this phone stays; a second import changes and doubles nothing.
                        runCatching {
                            val carried = BackupSettings.carried(settingsJson, System.currentTimeMillis(), ::ref)
                            preferences.edit { current -> carried.filterKeys { current[it].isNullOrBlank() } }
                        }
                        runCatching {
                            val summaryPrefs = LinkedHashMap<String, String>()
                            settingsJson.keys().forEach { key ->
                                val prefix = Preferences.CONVERSATION_KEYS.firstOrNull { key.startsWith(it) } ?: return@forEach
                                val oldCid = key.removePrefix(prefix)
                                val newCid = ref("Conversation", oldCid) ?: return@forEach
                                val raw = settingsJson.optString(key)
                                if (prefix == "summaryState.") {
                                    val st = dev.flak.ai.domain.context.IncrementalSummary.decode(raw) ?: return@forEach
                                    val newThrough = st.summaryThroughMessageId.takeIf { it.isNotBlank() }?.let { ref("Message", it) }.orEmpty()
                                    val newStart = st.sourceStartMessageId.takeIf { it.isNotBlank() }?.let { ref("Message", it) }.orEmpty()
                                    val newEnd = st.sourceEndMessageId.takeIf { it.isNotBlank() }?.let { ref("Message", it) }.orEmpty()
                                    val newCursor = (newThrough.takeIf { it.isNotBlank() } ?: newEnd.takeIf { it.isNotBlank() })
                                        ?.let { database.dao().messageRowid(it) } ?: 0L
                                    if (newCursor > 0L) {
                                        summaryPrefs[prefix + newCid] = st.copy(
                                            cursor = newCursor,
                                            summaryThroughMessageId = newThrough,
                                            sourceStartMessageId = newStart,
                                            sourceEndMessageId = newEnd,
                                        ).encode()
                                    }
                                } else if (raw.isNotBlank()) {
                                    summaryPrefs[prefix + newCid] = raw
                                }
                            }
                            if (summaryPrefs.isNotEmpty()) preferences.edit { summaryPrefs }
                        }
                    }
                }
                Restored(rows.getValue("Conversation").size, missing.size)
            } finally {
                if (!committed) published.forEach { it.delete() }
                stage.deleteRecursively()
            }
        }

    private class Column(val fallback: Any?)

    /** Column → value used when an older backup lacks it (null = let SQLite apply its DEFAULT). */
    private fun ui(id: Int, vararg args: Any) = dev.flak.ai.data.AppLanguageSettings.text(context, id, *args)

    private fun columns(db: androidx.sqlite.db.SupportSQLiteDatabase, table: String): Map<String, Column> =
        db.query("PRAGMA table_info($table)").use { c ->
            buildMap {
                while (c.moveToNext()) {
                    val type = c.getString(2).uppercase()
                    val notNull = c.getInt(3) == 1
                    val hasDefault = !c.isNull(4)
                    val fallback: Any? =
                        when {
                            hasDefault -> null
                            !notNull -> JSONObject.NULL
                            type.contains("INT") -> 0L
                            type.contains("REAL") -> 0.0
                            else -> ""
                        }
                    put(c.getString(1), Column(fallback))
                }
            }
        }

    private suspend fun unpack(uri: Uri, stage: File) {
        val entries = mutableSetOf<String>()
        var total = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    require(!entry.isDirectory && (name == "data.json" || isMediaEntry(name))) {
                        ui(dev.flak.ai.R.string.backup_bad_path)
                    }
                    require(entries.add(name) && entries.size <= MAX_ENTRIES) { ui(dev.flak.ai.R.string.backup_entries) }
                    val target = File(stage, name).apply { parentFile!!.mkdirs() }
                    var size = 0L
                    target.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            size += count
                            require(size <= if (name == "data.json") MAX_DATA_BYTES else MAX_FILE_BYTES) { ui(dev.flak.ai.R.string.backup_too_large) }
                            // The archive as a whole is bounded by the phone, not by a number the export never knew (DAT-02).
                            if (total / SPACE_CHECK_BYTES != (total + count) / SPACE_CHECK_BYTES)
                                require(stage.usableSpace > RESERVED_BYTES) { ui(dev.flak.ai.R.string.backup_no_space) }
                            total += count
                            out.write(buffer, 0, count)
                            currentCoroutineContext().ensureActive()
                        }
                    }
                }
            }
        } ?: error(ui(dev.flak.ai.R.string.backup_open_failed))
        require(File(stage, "data.json").isFile) { ui(dev.flak.ai.R.string.backup_no_data) }
    }

    /** Within the app's own storage the file moves: a large archive does not need its space twice. */
    private fun move(from: File, to: File) {
        if (!from.renameTo(to)) from.copyTo(to)
    }

    companion object {
        private const val MB = 1024L * 1024
        /** Above anything FlaK stores itself: an attachment is at most 100 MB, a generated video 250 MB. */
        private const val MAX_FILE_BYTES = 512 * MB
        private const val MAX_DATA_BYTES = 256 * MB
        private const val MAX_ENTRIES = 100_000
        private const val SPACE_CHECK_BYTES = 4 * MB
        private const val RESERVED_BYTES = 64 * MB

        /** Tables whose row is one stored file. */
        private val FILE_TABLES = listOf("GeneratedImage", "LibraryItem", "CharacterReference", "AgentReference")

        /** One file right in a media folder. Its name may be any the phone gave it («notes.txt (1)», «Договір.pdf»), never a path (DAT-05). */
        private fun isMediaEntry(name: String): Boolean {
            val file = name.substringAfter('/', "")
            return name.substringBefore('/') in setOf("media", "character-avatars") && file.isNotBlank() && file != "." && file != ".." &&
                file.none { it == '/' || it == '\\' || it.isISOControl() }
        }

        /** The name a restored file is stored under, its extension kept. */
        private fun portableName(name: String) = name.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(80)

        /** JSON keys (at any depth of stored metadata) that hold the id of a row in this table. */
        private val NESTED_IDS = mapOf(
            "userMessageId" to "Message", "failedMessageId" to "Message", "afterUserMessageId" to "Message",
            "derivedFromMessageId" to "Message", "messageId" to "Message", "requestMessageId" to "Message", "turnId" to "Message",
            "conversationId" to "Conversation", "referentOwnerConversationId" to "Conversation", "previousShotConversationId" to "Conversation",
            "characterId" to "Character", "previousShotCharacterId" to "Character",
            "primaryReferenceId" to "CharacterReference",
            "providerId" to "ProviderEntity", "imageProviderId" to "ProviderEntity",
            "snapshotId" to "VisualSnapshot", "previousShotId" to "GeneratedImage",
        )
        private val NESTED_ID_LISTS = mapOf(
            "referenceIds" to "CharacterReference", "faceReferenceIds" to "CharacterReference", "canonicalReferenceIds" to "CharacterReference",
            "secondaryReferenceIds" to "CharacterReference", "selectedReferenceIds" to "CharacterReference",
        )
        private val REFERENCE_LABELS = setOf("previous_shot", "previous", "attached")

        /** Insert order respects foreign keys. */
        val TABLES =
            listOf(
                "ProviderEntity", "Project", "Agent", "Character", "Conversation", "CharacterKnowledge", "Message", "ModelEntity",
                "Document", "Research", "Usage", "GeneratedImage", "CharacterState", "CharacterGoal", "MemoryRecord",
                "OpenLoop", "CharacterReference", "CharacterPhoto", "AgentRun", "AgentRunStep",
                "ResearchQuery", "ResearchSource", "ResearchChunk", "ResearchClaim", "ResearchEvidence",
                "ResearchContradiction", "ResearchCitation", "VisualSnapshot", "VisualState",
                "LibraryItem", "AgentReference",
            )

        /** v4/v5 stored identity as nullable agentId/projectId; derive the typed form. */
        fun legacyConversation(row: JSONObject) {
            val agent = row.optString("agentId").takeIf { row.has("agentId") && !row.isNull("agentId") && it.isNotEmpty() }
            val project = row.optString("projectId").takeIf { row.has("projectId") && !row.isNull("projectId") && it.isNotEmpty() }
            row.remove("agentId")
            when {
                agent != null -> row.put("type", ConversationType.AGENT.name).put("ownerId", agent)
                project != null -> row.put("type", ConversationType.PROJECT.name).put("ownerId", project)
                else -> row.put("type", ConversationType.MAIN.name).put("ownerId", JSONObject.NULL)
            }
        }
    }
}
