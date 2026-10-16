package dev.flak.ai.domain

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.*
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lifecycle of agents and characters as first-class owners: duplicate, delete (keeping or deleting
 * their chats), and portable JSON import/export.
 *
 * Portable files never contain API keys, connector headers, provider IDs, memories, state or chats
 * unless explicitly requested; model choices are exported as model IDs only and re-resolved on
 * import against the local catalog.
 */
@Singleton
class OwnerRepository
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val database: LumaDatabase,
    private val dao: LumaDao,
    private val characters: CharacterDao,
    private val memory: MemoryDao,
) {
    // ---------- Characters ----------

    /** [full] = also memories, state and open loops (never chats). References are always copied. */
    suspend fun duplicateCharacter(id: String, full: Boolean): Character? =
        database.withTransaction {
            val source = characters.character(id) ?: return@withTransaction null
            val now = System.currentTimeMillis()
            val copy = source.copy(id = uid(), name = source.name + " · " + ui(dev.flak.ai.R.string.copy_suffix), created = now, updated = now)
            characters.save(copy)
            characters.references(id).forEach { r ->
                copyMedia(r.path)?.let { characters.save(r.copy(id = uid(), characterId = copy.id, path = it)) }
            }
            if (full) {
                // Mood/relationship carry over ("full copy WITH MEMORY" is the whole point), but the
                // visual scene (where they physically are, what they're wearing/holding right now) is
                // a momentary fact about the SOURCE character's own conversations, never the new,
                // independent character's identity or memory — DEVICE FAIL (dev.18): a duplicated
                // character started out already "in" the source's kitchen/bread scene and kept
                // returning to it. Canonical identity != episodic memory != active scene.
                characters.state(id)?.let { characters.save(it.copy(characterId = copy.id, visualScene = "{}")) }
                memory.memories("CHARACTER", id).first().forEach { memory.save(it.copy(id = uid(), ownerId = copy.id, sourceConversationId = null, sourceMessageId = null)) }
                characters.openLoops(id, 1000).forEach { characters.save(it.copy(id = uid(), characterId = copy.id, conversationId = null)) }
            }
            copy
        }

    suspend fun deleteCharacter(id: String, deleteChats: Boolean) {
        val paths = mutableListOf<String>()
        database.withTransaction {
            val c = characters.character(id) ?: return@withTransaction
            if (deleteChats) dao.ownerConversations(ConversationType.CHARACTER.name, id).forEach { dao.delete(it) } else dao.detachCharacter(id)
            memory.deleteOwner("CHARACTER", id)
            characters.deleteLoops(id)
            paths += characters.references(id).map { it.path }
            database.openHelper.writableDatabase.execSQL("DELETE FROM CharacterPhoto WHERE characterId=?", arrayOf(id))
            characters.delete(c) // state and references cascade
        }
        paths.forEach { runCatching { File(it).delete() } }
    }

    suspend fun deleteAgent(id: String, deleteChats: Boolean) =
        database.withTransaction {
            val a = dao.agent(id) ?: return@withTransaction
            if (deleteChats) dao.ownerConversations(ConversationType.AGENT.name, id).forEach { dao.delete(it) } else dao.detachAgent(id)
            memory.deleteOwner("AGENT", id)
            dao.delete(a)
        }

    suspend fun duplicateAgent(id: String): Agent? {
        val a = dao.agent(id) ?: return null
        val copy = a.copy(id = uid(), name = a.name + " · " + ui(dev.flak.ai.R.string.copy_suffix), updated = System.currentTimeMillis())
        dao.save(copy)
        return copy
    }

    // ---------- Portable JSON ----------

    /**
     * KNOWN LIMITATION: this exports only the Character's own scalar fields (profile, instructions,
     * canon, settings, memory when requested) — it does NOT include `CharacterReference` rows (photo
     * references or file attachments added via [dev.flak.ai.domain.character.CharacterReferenceStore]).
     * Importing this JSON elsewhere recreates the character with no references/attachments at all;
     * that is a real gap, not a bug — flagged here rather than silently losing data without saying so.
     */
    suspend fun exportCharacter(id: String, includeMemory: Boolean): String {
        val c = characters.character(id) ?: error(ui(dev.flak.ai.R.string.owner_character_missing))
        val o =
            JSONObject()
                .put("format", FORMAT_CHARACTER)
                .put("schemaVersion", SCHEMA)
                .put("name", c.name)
                // A local presentation photo is not a portable Character identity reference.
                // Never export its private filesystem path into a shareable JSON file.
                .put("avatar", c.avatar.takeUnless { it.startsWith("avatar:") }.orEmpty())
                .put("description", c.description)
                .put("instructions", c.instructions)
                .put("instructionSections", JSONObject(c.instructionSections.ifBlank { "{}" }))
                .put("instructionMode", c.instructionMode)
                .put("canon", c.canon)
                .put("profile", JSONObject(c.profile.ifBlank { "{}" }))
                .put("textModel", c.textModel.substringAfter('|'))
                .put("imageModel", c.imageModel.substringAfter('|'))
                .put("videoModel", c.videoModel.substringAfter('|'))
                .put("videoConfig", JSONObject(c.videoConfig.ifBlank { "{}" }))
                .put("assistantMode", c.assistantMode)
                .put("webLearning", c.webLearning)
                .put("adultWords", c.adultWords)
                .put("memoryMode", c.memoryMode)
                .put("relationshipEnabled", c.relationshipEnabled)
                .put("autonomy", c.autonomy)
                .put("autonomyConfig", JSONObject(c.autonomyConfig.ifBlank { "{}" }))
                .put("photoAutonomy", c.photoAutonomy)
                .put("photoConfig", JSONObject(c.photoConfig.ifBlank { "{}" }))
                .put("photoQuality", c.photoQuality)
                .put("naturalPhoto", c.naturalPhoto)
                .put("visualIdentity", JSONObject(c.visualIdentity.ifBlank { "{}" }))
                .put("quality", JSONObject(c.quality.ifBlank { "{}" }))
                .put("fictionMode", c.fictionMode)
                .put("voiceEnabled", c.voiceEnabled)
                .put("autonomousVoice", c.autonomousVoice)
                .put("voiceConfig", portableVoiceConfig(c.voiceConfig).apply { remove("providerId") })
        if (includeMemory)
            o.put(
                "memories",
                JSONArray(
                    memory.memories("CHARACTER", id).first().map { m ->
                        JSONObject().put("type", m.type).put("certainty", m.certainty).put("subject", MemorySubject.of(m.subject).name).put("content", m.content).put("importance", m.importance).put("pinned", m.pinned).put("status", m.status)
                    }
                ),
            )
        return o.toString(2)
    }

    /**
     * «Імпорт персонажа» with any file. A FlaK character file (a JSON object) is imported as before; any
     * other document — the character's instructions as TXT, MD, PDF or DOCX — becomes a new character with
     * those instructions verbatim, named after the file, with no template rules. A text starting with «[»
     * («[СИСТЕМНА РОЛЬ: ЮЛЯ…») was read as JSON and failed with «Unterminated array» (Pixel 10, 2026-10-11).
     */
    suspend fun importCharacterFile(fileName: String, bytes: ByteArray, parse: (String, ByteArray) -> String): Character {
        val raw = bytes.decodeToString().trim().removePrefix("\uFEFF")
        if (raw.startsWith("{") && runCatching { JSONObject(raw) }.isSuccess) return importCharacter(raw)
        val text = parse(fileName, bytes).trim()
        require(text.isNotBlank()) { "empty" }
        val name = fileName.substringBeforeLast('.').replace(Regex("[_\\-]+"), " ").replace(Regex("\\s+"), " ").trim().take(40)
            .ifBlank { dev.flak.ai.data.AppLanguageSettings.text(context, dev.flak.ai.R.string.char_default_name) }
        val c = Character(name = name, instructions = text, instructionMode = "simple", profile = dev.flak.ai.domain.character.CharacterProfile().toJson().toString())
        characters.save(c)
        return c
    }

    suspend fun importCharacter(json: String, projectId: String? = null): Character {
        val o = JSONObject(json)
        require(o.optString("format") == FORMAT_CHARACTER) { ui(dev.flak.ai.R.string.owner_not_character_file) }
        require(o.optInt("schemaVersion") in 1..SCHEMA) { ui(dev.flak.ai.R.string.owner_character_version) }
        val importedVoice = portableVoiceConfig(o.optJSONObject("voiceConfig")?.toString() ?: "{}")
        val voiceRef = localModel(importedVoice.optString("modelId"))
        if (voiceRef.isNotBlank()) importedVoice.put("providerId", voiceRef.substringBefore('|'))
        val c =
            Character(
                name = o.getString("name").ifBlank { ui(dev.flak.ai.R.string.owner_character_default_name) },
                avatar = o.optString("avatar").takeUnless { it.startsWith("avatar:") }.orEmpty().take(2),
                description = o.optString("description"),
                projectId = projectId,
                instructions = o.optString("instructions"),
                instructionSections = o.optJSONObject("instructionSections")?.toString() ?: "{}",
                instructionMode = o.optString("instructionMode", "simple"),
                canon = o.optString("canon"),
                profile = o.optJSONObject("profile")?.toString() ?: "{}",
                textModel = localModel(o.optString("textModel")),
                imageModel = localModel(o.optString("imageModel")),
                videoModel = localModel(o.optString("videoModel")),
                // Absent in a file exported before video settings existed: the same defaults as a migrated character.
                videoConfig = o.optJSONObject("videoConfig")?.toString() ?: "{}",
                assistantMode = o.optBoolean("assistantMode", false),
                webLearning = o.optBoolean("webLearning", false),
                adultWords = o.optBoolean("adultWords", false),
                memoryMode = MemoryMode.of(o.optString("memoryMode", "AUTOMATIC")).name,
                relationshipEnabled = o.optBoolean("relationshipEnabled", true),
                autonomy = Autonomy.of(o.optString("autonomy")).name,
                autonomyConfig = o.optJSONObject("autonomyConfig")?.toString() ?: "{}",
                photoAutonomy = PhotoAutonomy.of(o.optString("photoAutonomy")).name,
                photoConfig = o.optJSONObject("photoConfig")?.toString() ?: "{}",
                photoQuality = o.optString("photoQuality", "BALANCED"),
                // Absent in a file exported before this setting existed: default ON, same as a new character.
                naturalPhoto = o.optBoolean("naturalPhoto", true),
                visualIdentity = o.optJSONObject("visualIdentity")?.toString() ?: "{}",
                quality = o.optJSONObject("quality")?.toString() ?: "{}",
                fictionMode = o.optString("fictionMode", "realistic"),
                voiceEnabled = o.optBoolean("voiceEnabled", false),
                autonomousVoice = o.optBoolean("autonomousVoice", false),
                voiceConfig = importedVoice.toString(),
            )
        database.withTransaction {
            characters.save(c)
            o.optJSONArray("memories")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    memory.save(
                        MemoryRecord(
                            ownerType = "CHARACTER",
                            ownerId = c.id,
                            type = m.optString("type", "LONG_TERM"),
                            certainty = m.optString("certainty", "CONFIRMED"),
                            subject = MemorySubject.of(m.optString("subject")).name,
                            content = m.getString("content"),
                            importance = m.optInt("importance", 3).coerceIn(1, 5),
                            pinned = m.optBoolean("pinned"),
                            status = m.optString("status", "ACTIVE"),
                        )
                    )
                }
            }
        }
        return c
    }

    suspend fun exportAgent(id: String): String {
        val a = dao.agent(id) ?: error(ui(dev.flak.ai.R.string.owner_agent_missing))
        // Connector headers live in the encrypted credential store and are never read here.
        return JSONObject()
            .put("format", FORMAT_AGENT)
            .put("schemaVersion", SCHEMA)
            .put("name", a.name)
            .put("avatar", a.avatar)
            .put("description", a.description)
            .put("instruction", a.instruction)
            .put("sections", JSONObject(a.sections.ifBlank { "{}" }))
            .put("model", a.model.substringAfter('|'))
            .put("fallbackModel", a.fallbackModel.substringAfter('|'))
            .put("maxSteps", a.maxSteps)
            .put("tools", a.tools)
            .put("parameters", JSONObject(a.parameters.ifBlank { "{}" }))
            .put("memory", a.memory)
            .put("memoryMode", a.memoryMode)
            .put("config", JSONObject(a.config.ifBlank { "{}" }))
            .toString(2)
    }

    suspend fun importAgent(json: String, projectId: String? = null): Agent {
        val o = JSONObject(json)
        require(o.optString("format") == FORMAT_AGENT) { ui(dev.flak.ai.R.string.owner_not_agent_file) }
        require(o.optInt("schemaVersion") in 1..SCHEMA) { ui(dev.flak.ai.R.string.owner_agent_version) }
        val a =
            Agent(
                name = o.getString("name").ifBlank { ui(dev.flak.ai.R.string.owner_agent_default_name) },
                instruction = o.optString("instruction"),
                avatar = o.optString("avatar"),
                description = o.optString("description"),
                sections = o.optJSONObject("sections")?.toString() ?: "{}",
                model = localModel(o.optString("model")),
                fallbackModel = localModel(o.optString("fallbackModel")),
                maxSteps = o.optInt("maxSteps", 20).coerceAtLeast(1),
                tools = o.optString("tools"),
                parameters = o.optJSONObject("parameters")?.toString() ?: "{}",
                memory = o.optString("memory", "conversation"),
                memoryMode = MemoryMode.of(o.optString("memoryMode")).name,
                config = o.optJSONObject("config")?.toString() ?: "{}",
                projectId = projectId,
            )
        dao.save(a)
        return a
    }

    /** "vendor/model" → "providerId|vendor/model" if some configured provider offers it, else "". */
    private suspend fun localModel(id: String): String {
        if (id.isBlank()) return ""
        return dao.models().first().firstOrNull { it.id == id }?.let { "${it.providerId}|${it.id}" }.orEmpty()
    }

    /** Portable voice identity and profile; never export credential or arbitrary provider options. */
    private fun portableVoiceConfig(raw: String): JSONObject {
        val source = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
        return JSONObject().apply {
            listOf("providerId", "modelId", "voice", "instructions", "profile", "speed", "language")
                .forEach { key -> if (source.has(key)) put(key, source.opt(key)) }
        }
    }

    private fun copyMedia(path: String): String? {
        val source = File(path)
        if (!source.isFile) return null
        val target = File(context.filesDir, "media/${uid()}-${source.name.takeLast(40)}").apply { parentFile!!.mkdirs() }
        source.copyTo(target)
        return target.absolutePath
    }

    private fun ui(id: Int, vararg args: Any) = dev.flak.ai.data.AppLanguageSettings.text(context, id, *args)

    companion object {
        const val FORMAT_CHARACTER = "FlaK character"
        const val FORMAT_AGENT = "FlaK agent"
        const val SCHEMA = 1
    }
}
