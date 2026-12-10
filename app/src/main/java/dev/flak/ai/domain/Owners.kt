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
    private val engine: dagger.Lazy<ChatEngine>,
    private val session: Session,
    private val prefs: Preferences,
    private val rooms: dagger.Lazy<dev.flak.ai.domain.room.RoomEngine>,
) {
    // ---------- Characters ----------

    /** [full] = also memories, state and open loops (never chats). References are always copied. */
    suspend fun duplicateCharacter(id: String, full: Boolean): Character? =
        database.withTransaction {
            val source = characters.character(id) ?: return@withTransaction null
            val now = System.currentTimeMillis()
            val avatarCopy = copyAvatar(source.avatar)
            val copy = source.copy(id = uid(), avatar = avatarCopy, name = source.name + " · " + ui(dev.flak.ai.R.string.copy_suffix), created = now, updated = now)
            characters.save(copy)
            characters.references(id).forEach { r ->
                copyMedia(r.path)?.let { characters.save(r.copy(id = uid(), characterId = copy.id, path = it)) }
            }
            // Her sources and what she studied of them (GOAL-06) are part of who the user made, as her references are.
            val owner = dev.flak.ai.domain.character.CharacterSources.owner(copy.id)
            dao.documentsOf(dev.flak.ai.domain.character.CharacterSources.owner(id)).forEach { dao.saveDocument(it.copy(id = uid(), projectId = owner)) }
            val studied = characters.studied(id)
            if (studied.isNotEmpty()) characters.insertKnowledge(studied.map { it.copy(id = uid(), characterId = copy.id, conversationId = null) })
            if (full) {
                // Mood/relationship carry over ("full copy WITH MEMORY" is the whole point), but the
                // visual scene (where they physically are, what they're wearing/holding right now) is
                // a momentary fact about the SOURCE character's own conversations, never the new,
                // independent character's identity or memory — DEVICE FAIL (dev.18): a duplicated
                // character started out already "in" the source's kitchen/bread scene and kept
                // returning to it. Canonical identity != episodic memory != active scene.
                characters.state(id)?.let { state ->
                    val snapshot = dev.flak.ai.domain.character.StateSnapshot.parse(state.state)
                    val keptStances = snapshot.stances.filter { it.conversationId.isNullOrBlank() }
                    val cleanedState = if (keptStances.size == snapshot.stances.size) state.state
                    else snapshot.copy(stances = keptStances).toJson().toString()
                    characters.save(state.copy(characterId = copy.id, state = cleanedState, visualScene = "{}"))
                }
                val allMemories = memory.memories("CHARACTER", id).first()
                val contaminated = dev.flak.ai.domain.character.contaminatedHeightenedIds(dao, memory, allMemories)
                allMemories.filterNot { it.id in contaminated }.forEach {
                    memory.save(it.copy(id = uid(), ownerId = copy.id, sourceConversationId = null, sourceMessageId = dev.flak.ai.data.MemoryOrigin.carried(it.sourceMessageId)))
                }
                characters.openLoops(id, 1000)
                    .filterNot { it.conversationId != null && it.type in setOf("TOPIC", "TASK") }
                    .forEach { characters.save(it.copy(id = uid(), characterId = copy.id, conversationId = null)) }
            }
            copy
        }

    private suspend fun stopChats(chatIds: List<String>) {
        chatIds.forEach { cid ->
            rooms.get().stop(cid)
            engine.get().cancelAll(cid)
            engine.get().cancelAndJoin(cid)
        }
    }

    private suspend fun forgetChats(chatIds: List<String>) {
        if (chatIds.isEmpty()) return
        prefs.forgetConversations(chatIds)
        if (session.current.value in chatIds) session.open(null)
    }

    suspend fun deleteCharacter(id: String, deleteChats: Boolean) {
        val chatIds = if (deleteChats) dao.ownerConversations(ConversationType.CHARACTER.name, id).map { it.id } else emptyList()
        stopChats(chatIds)
        val paths = mutableListOf<String>()
        database.withTransaction {
            val c = characters.character(id) ?: return@withTransaction
            if (deleteChats) dao.ownerConversations(ConversationType.CHARACTER.name, id).forEach { dao.deleteChat(it.id) } else dao.detachCharacter(id)
            memory.deleteOwner("CHARACTER", id)
            characters.deleteLoops(id)
            paths += characters.references(id).map { it.path }
            dev.flak.ai.domain.character.CharacterAvatarStore.path(c.avatar)?.let { paths += it }
            database.openHelper.writableDatabase.execSQL("DELETE FROM CharacterPhoto WHERE characterId=?", arrayOf(id))
            // Her sources (GOAL-06); her notes of them cascade with her.
            dev.flak.ai.domain.character.CharacterSources.owner(id).let { dao.deleteProjectFts(it); dao.deleteProjectDocuments(it) }
            characters.delete(c) // state and references cascade
        }
        forgetChats(chatIds)
        paths.forEach { path ->
            val file = File(path)
            dev.flak.ai.network.ImageInput.evict(file)
            runCatching { file.delete() }
        }
        dev.flak.ai.domain.launch.AppShortcuts.removeCharacter(context, id)
    }

    suspend fun deleteAgent(id: String, deleteChats: Boolean) {
        val chatIds = if (deleteChats) dao.ownerConversations(ConversationType.AGENT.name, id).map { it.id } else emptyList()
        stopChats(chatIds)
        val paths = mutableListOf<String>()
        val mediaDir = File(context.filesDir, "media").canonicalFile
        database.withTransaction {
            val a = dao.agent(id) ?: return@withTransaction
            if (deleteChats) dao.ownerConversations(ConversationType.AGENT.name, id).forEach { dao.deleteChat(it.id) } else dao.detachAgent(id)
            database.openHelper.readableDatabase.query("SELECT path FROM AgentReference WHERE agentId=?", arrayOf(id)).use { cursor ->
                while (cursor.moveToNext()) cursor.getString(0)?.takeIf { it.isNotBlank() }?.let { paths += it }
            }
            if (a.avatar.isNotBlank() && ('/' in a.avatar || '\\' in a.avatar)) {
                val canonical = runCatching { File(a.avatar).canonicalFile }.getOrNull()
                if (canonical != null && canonical.path.startsWith(mediaDir.path + File.separator)) paths += canonical.path
            }
            memory.deleteOwner("AGENT", id)
            dao.delete(a)
        }
        forgetChats(chatIds)
        paths.forEach { path ->
            val file = File(path)
            dev.flak.ai.network.ImageInput.evict(file)
            runCatching { file.delete() }
        }
    }

    suspend fun duplicateAgent(id: String): Agent? {
        val a = dao.agent(id) ?: return null
        val avatarCopy = copyAvatar(a.avatar)
        val copy = a.copy(id = uid(), avatar = avatarCopy, name = a.name + " · " + ui(dev.flak.ai.R.string.copy_suffix), updated = System.currentTimeMillis())
        database.withTransaction {
            dao.save(copy)
            // DAT-11 (audit 9.5.0): its files (instructions, canon, knowledge) go with it, each its own copy.
            copyAgentReferences(context, database, id, copy.id)
        }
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
                .put("textReasoning", c.textReasoning)
                .put("imageModel", c.imageModel.substringAfter('|'))
                .put("videoModel", c.videoModel.substringAfter('|'))
                .put("videoConfig", JSONObject(c.videoConfig.ifBlank { "{}" }))
                .put("assistantMode", c.assistantMode)
                .put("webSearch", c.webSearch)
                .put("webLearning", c.webLearning)
                .put("adultWords", c.adultWords)
                .put("memoryMode", c.memoryMode)
                .put("relationshipEnabled", c.relationshipEnabled)
                .put("autonomy", c.autonomy)
                .put("autonomyConfig", JSONObject(c.autonomyConfig.ifBlank { "{}" }))
                .put("photoAutonomy", c.photoAutonomy)
                .put("photoConfig", portablePhotoConfig(c.photoConfig))
                .put("photoQuality", c.photoQuality)
                .put("naturalPhoto", c.naturalPhoto)
                .put("visualIdentity", JSONObject(c.visualIdentity.ifBlank { "{}" }))
                .put("quality", JSONObject(c.quality.ifBlank { "{}" }))
                .put("fictionMode", c.fictionMode)
                .put("voiceEnabled", c.voiceEnabled)
                .put("autonomousVoice", c.autonomousVoice)
                .put("voiceConfig", portableVoiceConfig(c.voiceConfig).apply { remove("providerId") })
        val studied = characters.studied(id)
        if (studied.isNotEmpty()) {
            o.put(
                "studiedNotes",
                JSONArray(
                    studied.map { n ->
                        JSONObject().put("topic", n.topic).put("content", n.content).put("sourceUrl", n.sourceUrl).put("sourceTitle", n.sourceTitle)
                    }
                ),
            )
        }
        if (includeMemory) {
            o.put(
                "memories",
                JSONArray(
                    memory.memories("CHARACTER", id).first().map { m ->
                        JSONObject().put("type", m.type).put("certainty", m.certainty).put("subject", MemorySubject.of(m.subject).name).put("content", m.content).put("importance", m.importance).put("pinned", m.pinned).put("status", m.status)
                            .apply { if (dev.flak.ai.data.MemoryOrigin.carried(m.sourceMessageId) != null) put("entered", true) }
                    }
                ),
            )
            characters.goal(id)?.let { g ->
                o.put(
                    "goalProgress",
                    JSONObject()
                        .put("goalKey", g.goalKey)
                        .put("plan", JSONArray(g.plan.ifBlank { "[]" }))
                        .put("findings", JSONArray(g.findings.ifBlank { "[]" }))
                        .put("nextStep", g.nextStep)
                        .put("conclusion", g.conclusion)
                        .put("progress", g.progress)
                        .put("achieved", g.achieved)
                        .put("legendKey", g.legendKey)
                        .put("told", JSONArray(g.told.ifBlank { "[]" })),
                )
            }
        }
        return o.toString(2)
    }

    /**
     * «Імпорт персонажа» with any file. A FlaK character file (a JSON object) is imported as before; any
     * other document — the character's instructions as TXT, MD, PDF or DOCX — becomes a new character with
     * those instructions verbatim, named after the file, with no template rules. A text starting with «[»
     * («[СИСТЕМНА РОЛЬ: ЮЛЯ…») was read as JSON and failed with «Unterminated array» (Pixel 10, 2026-10-11).
     */
    suspend fun importCharacterFile(fileName: String, bytes: ByteArray, parse: (String, ByteArray) -> String): Character {
        val raw = withoutCodeFence(bytes.decodeToString().trim().removePrefix("\uFEFF").trim())
        if (raw.startsWith("{") && runCatching { JSONObject(raw) }.isSuccess) return importCharacter(raw)
        val text = parse(fileName, bytes).trim()
        require(text.isNotBlank()) { "empty" }
        val name = fileName.substringBeforeLast('.').replace(Regex("[_\\-]+"), " ").replace(Regex("\\s+"), " ").trim().take(40)
            .ifBlank { dev.flak.ai.data.AppLanguageSettings.text(context, dev.flak.ai.R.string.char_default_name) }
        // A new character made from the user's text: Adult words on, as one made from a template (SPEAK-01).
        val c = Character(name = name, instructions = text, instructionMode = "simple", profile = dev.flak.ai.domain.character.CharacterProfile().toJson().toString(), adultWords = true)
        CharacterRowSize.requireReadable(c)
        characters.save(c)
        return c
    }

    suspend fun importCharacter(json: String, projectId: String? = null): Character {
        val o = JSONObject(withoutCodeFence(json.trim().removePrefix("\uFEFF").trim()))
        // A hand-written character file (no «format»/«schemaVersion», but a name and a profile or instructions) is a character file too.
        val handWritten = !o.has("format") && o.optString("name").isNotBlank() && (o.has("profile") || o.has("instructions") || o.has("instructionSections"))
        require(handWritten || o.optString("format") == FORMAT_CHARACTER) { ui(dev.flak.ai.R.string.owner_not_character_file) }
        require(handWritten || o.optInt("schemaVersion") in 1..SCHEMA) { ui(dev.flak.ai.R.string.owner_character_version) }
        // T4: an aim or a cover story written as its own paragraph of the instructions («Прихована мета\n…», «Легенда: …») is the
        // character's hidden aim / cover story, not one more line of instructions (a hand-written file of 2026-12-03 never started its aim).
        val profileJson = importedProfile(o)
        val prose = proseAimAndCover(o.optString("instructions"), takeAim = profileJson.optString("hiddenGoal").isBlank(),
            takeCover = profileJson.optString("legend").isBlank())
        if (prose.aim.isNotBlank()) profileJson.put("hiddenGoal", prose.aim)
        if (prose.cover.isNotBlank()) profileJson.put("legend", prose.cover)
        val sectionsJson = o.optJSONObject("instructionSections")
        val importedVoice = portableVoiceConfig(o.optJSONObject("voiceConfig")?.toString() ?: "{}")
        val voiceRef = localModel(importedVoice.optString("modelId"))
        if (voiceRef.isNotBlank()) importedVoice.put("providerId", voiceRef.substringBefore('|'))
        val c =
            Character(
                name = o.getString("name").ifBlank { ui(dev.flak.ai.R.string.owner_character_default_name) },
                avatar = o.optString("avatar").takeUnless { it.startsWith("avatar:") }.orEmpty().take(2),
                description = o.optString("description"),
                projectId = projectId,
                instructions = prose.rest,
                instructionSections = sectionsJson?.toString() ?: "{}",
                // Sections without a mode were ignored as «simple» (the hand-written file's sections never reached the model).
                instructionMode = o.optString("instructionMode").ifBlank { if (sectionsJson != null && sectionsJson.length() > 0) "advanced" else "simple" },
                canon = o.optString("canon"),
                profile = profileJson.toString(),
                textModel = localModel(o.optString("textModel")),
                textReasoning = o.optString("textReasoning"),
                imageModel = localModel(o.optString("imageModel")),
                videoModel = localModel(o.optString("videoModel")),
                // Absent in a file exported before video settings existed: the same defaults as a migrated character.
                videoConfig = o.optJSONObject("videoConfig")?.toString() ?: "{}",
                assistantMode = o.optBoolean("assistantMode", false),
                webSearch = o.optBoolean("webSearch", true),
                webLearning = o.optBoolean("webLearning", false),
                adultWords = o.optBoolean("adultWords", false),
                memoryMode = MemoryMode.of(o.optString("memoryMode", "AUTOMATIC")).name,
                relationshipEnabled = o.optBoolean("relationshipEnabled", true),
                autonomy = Autonomy.of(o.optString("autonomy")).name,
                autonomyConfig = o.optJSONObject("autonomyConfig")?.toString() ?: "{}",
                photoAutonomy = PhotoAutonomy.of(o.optString("photoAutonomy")).name,
                photoConfig = localPhotoConfig(o.optJSONObject("photoConfig")),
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
        CharacterRowSize.requireReadable(c)
        database.withTransaction {
            characters.save(c)
            o.optJSONArray("studiedNotes")?.let { arr ->
                val now = System.currentTimeMillis()
                val notes = (0 until arr.length()).mapNotNull { i ->
                    val n = arr.getJSONObject(i)
                    val content = n.optString("content").trim()
                    if (content.isEmpty()) null else CharacterKnowledge(
                        characterId = c.id,
                        topic = n.optString("topic"),
                        content = content,
                        sourceUrl = n.optString("sourceUrl").takeIf { it.startsWith(dev.flak.ai.domain.character.CharacterSources.STUDY) }
                            ?: dev.flak.ai.domain.character.CharacterSources.studySource(n.optString("sourceTitle").ifBlank { "imported" }),
                        sourceTitle = n.optString("sourceTitle").ifBlank { "imported" },
                        confidence = 1.0,
                        retrievedAt = now,
                        created = now + i,
                        updated = now + i,
                    )
                }
                if (notes.isNotEmpty()) characters.insertKnowledge(notes)
            }
            o.optJSONObject("goalProgress")?.let { g ->
                characters.save(
                    CharacterGoal(
                        characterId = c.id,
                        goalKey = g.optString("goalKey"),
                        plan = g.optJSONArray("plan")?.toString() ?: "[]",
                        findings = g.optJSONArray("findings")?.toString() ?: "[]",
                        nextStep = g.optString("nextStep"),
                        conclusion = g.optString("conclusion"),
                        progress = g.optDouble("progress", 0.0).coerceIn(0.0, 1.0),
                        achieved = g.optBoolean("achieved", false),
                        legendKey = g.optString("legendKey"),
                        told = g.optJSONArray("told")?.toString() ?: "[]",
                        updated = System.currentTimeMillis(),
                    )
                )
            }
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
                            // MEM-18: a record the user entered stays theirs in the file and back.
                            sourceMessageId = if (m.optBoolean("entered")) dev.flak.ai.data.MemoryOrigin.ENTERED else null,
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
            .put("avatar", a.avatar.takeUnless { '/' in it || '\\' in it }.orEmpty())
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
                avatar = o.optString("avatar").takeUnless { '/' in it || '\\' in it }.orEmpty(),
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

    /**
     * Her photo-brief and photo-check models travel as a model id, as her text and image models do: a «providerId|modelId» is this
     * install's (the review of 2026-11-15: copied as stored, it pointed at nothing on another device and carried the provider id).
     */
    private fun portablePhotoConfig(raw: String): JSONObject {
        val o = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
        for (key in listOf(dev.flak.ai.data.PHOTO_BRIEF_MODEL, dev.flak.ai.data.PHOTO_CHECK_MODEL))
            if (o.has(key)) o.put(key, o.optString(key).substringAfter('|'))
        return o
    }

    private suspend fun localPhotoConfig(o: JSONObject?): String {
        val photo = o ?: return "{}"
        for (key in listOf(dev.flak.ai.data.PHOTO_BRIEF_MODEL, dev.flak.ai.data.PHOTO_CHECK_MODEL))
            if (photo.has(key)) photo.put(key, localModel(photo.optString(key).substringAfter('|')))
        return photo.toString()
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

    private fun copyMedia(path: String): String? = copyOwnerMedia(context, path)

    private fun copyAvatar(value: String): String = copyOwnerAvatar(context, value)

    private fun ui(id: Int, vararg args: Any) = dev.flak.ai.data.AppLanguageSettings.text(context, id, *args)

    companion object {
        const val FORMAT_CHARACTER = "FlaK character"
        const val FORMAT_AGENT = "FlaK agent"
        const val SCHEMA = 1

        /** The instructions with the aim's and the cover story's own paragraphs taken out ([proseAimAndCover]). */
        data class ProseAimAndCover(val rest: String, val aim: String = "", val cover: String = "")

        private val AIM_HEADING = Regex("(?iu)^(?:прихована|таємна|секретна|скрита|скрытая|тайная)\\s+(?:мета|ціль|цель)|^(?:hidden|secret)\\s+(?:goal|aim)")
        private val COVER_HEADING = Regex("(?iu)^(?:легенда|cover\\s+story|legend)")

        /**
         * A paragraph of [instructions] headed «Прихована мета» / «Hidden goal» (or «Легенда» / «Cover story»): the heading on its own
         * line, or followed by «:» and the text. The paragraph runs to the next blank line. Both are taken out of the instructions so
         * they travel once, as the aim and the cover story.
         */
        internal fun proseAimAndCover(instructions: String, takeAim: Boolean = true, takeCover: Boolean = true): ProseAimAndCover {
            if (instructions.isBlank()) return ProseAimAndCover(instructions)
            val paragraphs = instructions.replace("\r\n", "\n").split(Regex("\n\\s*\n"))
            var aim = ""; var cover = ""
            val kept = paragraphs.filter { para ->
                val first = para.trim().lineSequence().firstOrNull().orEmpty()
                val heading = first.trim().trimStart('#', '*', ' ').replace("**", "").trim()
                val label = heading.substringBefore(':').trim()
                val body = (heading.substringAfter(':', "").trim() + "\n" + para.trim().lineSequence().drop(1).joinToString("\n")).trim()
                val short = label.split(Regex("\\s+")).size <= 4 && (heading.contains(':') || heading.length <= 40)
                when {
                    takeAim && short && aim.isEmpty() && AIM_HEADING.containsMatchIn(label) && body.isNotBlank() -> { aim = body; false }
                    takeCover && short && cover.isEmpty() && COVER_HEADING.containsMatchIn(label) && body.isNotBlank() -> { cover = body; false }
                    else -> true
                }
            }
            return if (aim.isEmpty() && cover.isEmpty()) ProseAimAndCover(instructions)
            else ProseAimAndCover(kept.joinToString("\n\n").trim(), aim, cover)
        }

        private val HIDDEN_GOAL_KEYS = listOf("hiddenGoal", "hidden_goal", "secretGoal", "secret_goal", "hiddenAim", "hidden_aim", "secretAim", "прихована_мета", "прихована мета")
        private val LEGEND_KEYS = listOf("legend", "coverStory", "cover_story", "cover", "backstory", "легенда")

        /** «```json … ```» around a file (as a chat model hands it out) is no part of the JSON. */
        internal fun withoutCodeFence(text: String): String {
            val t = text.trim()
            if (!t.startsWith("```")) return t
            return t.removePrefix("```").substringAfter('\n', "").substringBeforeLast("```").trim()
        }

        private fun JSONObject.firstText(keys: List<String>): String? =
            keys.firstNotNullOfOrNull { k -> if (has(k) && !isNull(k)) optString(k).trim().takeIf { it.isNotEmpty() } else null }

        /**
         * The profile of an imported file with the hidden aim and the cover story where [dev.flak.ai.domain.character.CharacterProfile.parse]
         * reads them. A hand-written file put them beside the profile («hiddenGoal»/«legend» at the top), under another name
         * («hidden_goal», «coverStory»…) or gave the profile as a string, and both were lost without a word (T4, 2026-12-03).
         */
        internal fun importedProfile(o: JSONObject): JSONObject {
            val profile = o.optJSONObject("profile")
                ?: o.optString("profile").takeIf { it.trim().startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?: JSONObject()
            if (profile.optString("hiddenGoal").isBlank()) (profile.firstText(HIDDEN_GOAL_KEYS) ?: o.firstText(HIDDEN_GOAL_KEYS))?.let { profile.put("hiddenGoal", it) }
            if (profile.optString("legend").isBlank()) (profile.firstText(LEGEND_KEYS) ?: o.firstText(LEGEND_KEYS))?.let { profile.put("legend", it) }
            listOf("hiddenGoalOn", "legendOn", "age", "gender", "responseLanguage", "dialogueExamples").forEach { k ->
                if (!profile.has(k) && o.has(k) && !o.isNull(k)) profile.put(k, o.get(k))
            }
            return profile
        }
    }
}

/** A file of an owner copied for its duplicate: the copy is the duplicate's own, deleting one never takes the other's (DAT-08, DAT-11). */
internal fun copyOwnerMedia(context: Context, path: String): String? {
    if (path.isBlank()) return null
    val source = File(path)
    if (!source.isFile) return null
    val target = File(context.filesDir, "media/${uid()}-${source.name.takeLast(40)}").apply { parentFile!!.mkdirs() }
    source.copyTo(target)
    return target.absolutePath
}

/** An avatar copied for a duplicate: a stored photo is copied, an emoji stays as it is. */
internal fun copyOwnerAvatar(context: Context, value: String): String {
    val avatarPath = dev.flak.ai.domain.character.CharacterAvatarStore.path(value)
    if (avatarPath != null) {
        val source = File(avatarPath)
        if (!source.isFile) return ""
        val ext = source.extension.ifBlank { "png" }
        val target = File(context.filesDir, "character-avatars/${uid()}.$ext").apply { parentFile!!.mkdirs() }
        source.copyTo(target)
        return "avatar:" + target.absolutePath
    }
    if ('/' !in value && '\\' !in value) return value
    return copyOwnerMedia(context, value).orEmpty()
}

/** An agent's files for its duplicate, each a copy of its own (DAT-11). */
internal suspend fun copyAgentReferences(context: Context, database: LumaDatabase, from: String, to: String) {
    val refs = database.agentReferences()
    refs.references(from).forEach { r -> copyOwnerMedia(context, r.path)?.let { refs.save(r.copy(id = uid(), agentId = to, path = it)) } }
}
