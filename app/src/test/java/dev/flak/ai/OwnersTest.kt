package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.OwnerRepository
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Agents and characters are real owners: lifecycle operations keep their data separate. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class OwnersTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var database: LumaDatabase
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var owners: OwnerRepository
    @Inject lateinit var projects: ProjectRepository

    @Before fun setUp() = hilt.inject()

    private suspend fun seedCharacter(id: String): Character {
        val c = Character(id = id, name = "Char $id", canon = "canon $id", textModel = "or|google/gemini-3.8-flash")
        characters.save(c)
        characters.save(CharacterState(characterId = id, state = "{\"mood\":\"happy\"}"))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = id, content = "memory of $id"))
        characters.save(OpenLoop(characterId = id, summary = "loop of $id"))
        val chat = Conversation.character(c)
        dao.save(chat)
        dao.save(Message(conversationId = chat.id, role = "user", text = "hello $id"))
        return c
    }

    /** DAT-08, DAT-11 (audit 9.5.0): a duplicate's avatar and an agent's files are its own copies; deleting the copy keeps the original's. */
    @Test
    fun duplicatesOwnTheirAvatarAndFiles() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val avatar = java.io.File(ctx.filesDir, "character-avatars/orig.png").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        val file = java.io.File(ctx.filesDir, "media/agent-instructions.txt").apply { parentFile!!.mkdirs(); writeText("Будь коротким") }
        val project = Project(name = "Робота").also { dao.save(it) }
        characters.save(Character(id = "p-char", name = "Оля", projectId = project.id, avatar = "avatar:" + avatar.absolutePath))
        val agent = Agent(name = "Помічник", instruction = "", projectId = project.id).also { dao.save(it) }
        database.agentReferences().save(AgentReference(agentId = agent.id, path = file.absolutePath, name = "instructions.txt"))

        val agentCopy = owners.duplicateAgent(agent.id)!!
        val copied = database.agentReferences().references(agentCopy.id)
        assertEquals("the duplicate agent has its files", 1, copied.size)
        assertNotEquals(file.absolutePath, copied.single().path)

        val projectCopy = projects.duplicate(project.id)
        val charCopy = characters.characters().first().first { it.projectId == projectCopy.id }
        assertNotEquals("the copy's avatar is its own file", "avatar:" + avatar.absolutePath, charCopy.avatar)
        owners.deleteCharacter(charCopy.id, deleteChats = true)
        assertTrue("the original's avatar stays", avatar.isFile)
    }

    @Test
    fun duplicateConfigOnlyCopiesNoMemoryStateOrChats() = runBlocking {
        seedCharacter("a")
        val copy = owners.duplicateCharacter("a", full = false)!!
        assertNotEquals("a", copy.id)
        assertEquals("canon a", copy.canon)
        assertNull(characters.state(copy.id))
        assertTrue(memory.active("CHARACTER", copy.id).isEmpty())
        assertTrue(dao.ownerConversations(ConversationType.CHARACTER.name, copy.id).isEmpty())
        // The original is untouched.
        assertEquals(1, memory.active("CHARACTER", "a").size)
    }

    @Test
    fun fullDuplicateCopiesMemoryAndStateButNeverChats() = runBlocking {
        seedCharacter("a")
        val copy = owners.duplicateCharacter("a", full = true)!!
        assertEquals(listOf("memory of a"), memory.active("CHARACTER", copy.id).map { it.content })
        assertEquals("{\"mood\":\"happy\"}", characters.state(copy.id)!!.state)
        assertEquals(1, characters.openLoops(copy.id, 10).size)
        assertTrue(dao.ownerConversations(ConversationType.CHARACTER.name, copy.id).isEmpty())
        // Editing the copy's memory does not affect the original.
        memory.deleteOwner("CHARACTER", copy.id)
        assertEquals(1, memory.active("CHARACTER", "a").size)
    }

    @Test
    fun deletingCharacterKeepsChatsAsMainOrDeletesThem() = runBlocking {
        seedCharacter("a")
        seedCharacter("b")
        owners.deleteCharacter("a", deleteChats = false)
        assertNull(characters.character("a"))
        assertTrue(memory.active("CHARACTER", "a").isEmpty())
        assertNull(characters.state("a"))
        val kept = dao.conversations().first().filter { it.kind == ConversationType.MAIN }
        assertEquals(1, kept.size)
        assertNull(kept.single().ownerId)
        assertEquals("hello a", dao.history(kept.single().id).single().text)

        owners.deleteCharacter("b", deleteChats = true)
        assertEquals(1, dao.conversations().first().size) // only the detached chat of "a" remains
        assertTrue(memory.active("CHARACTER", "b").isEmpty())
    }

    @Test
    fun deletingAgentRemovesOnlyItsOwnMemory() = runBlocking {
        dao.save(Agent(id = "x", name = "X", instruction = "x", tools = ""))
        dao.save(Agent(id = "y", name = "Y", instruction = "y", tools = ""))
        memory.save(MemoryRecord(ownerType = "AGENT", ownerId = "x", content = "mx"))
        memory.save(MemoryRecord(ownerType = "AGENT", ownerId = "y", content = "my"))
        val chat = Conversation.agent(dao.agent("x")!!)
        dao.save(chat)
        owners.deleteAgent("x", deleteChats = false)
        assertNull(dao.agent("x"))
        assertEquals(ConversationType.MAIN, dao.conversation(chat.id)!!.kind)
        assertEquals(listOf("my"), memory.active("AGENT", "y").map { it.content })
        assertTrue(memory.active("AGENT", "x").isEmpty())
    }

    @Test
    fun portableCharacterRoundTripExcludesSecretsAndRemapsModels() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        credentials.put("or", "sk-or-v1-NEVER-EXPORTED")
        seedCharacter("a")
        characters.save(characters.character("a")!!.copy(voiceEnabled = true, autonomousVoice = true,
            voiceConfig = JSONObject().put("providerId", "or").put("modelId", "google/gemini-3.8-flash")
                .put("voice", "Zephyr").put("profile", "Тепла вимова").put("apiKey", "SHOULD_NOT_EXPORT").toString()))
        val json = owners.exportCharacter("a", includeMemory = false)
        assertFalse(json.contains("NEVER-EXPORTED"))
        assertFalse(json.contains("SHOULD_NOT_EXPORT"))
        assertFalse("provider IDs are local and never exported", json.contains("or|"))
        assertFalse(json.contains("memory of a"))
        assertEquals(1, JSONObject(json).getInt("schemaVersion"))
        val imported = owners.importCharacter(json)
        assertEquals("canon a", imported.canon)
        assertEquals("or|google/gemini-3.8-flash", imported.textModel)
        assertTrue("Natural Photo Mode round-trips through export/import", imported.naturalPhoto)
        assertTrue(imported.voiceEnabled)
        assertTrue(imported.autonomousVoice)
        assertEquals("Zephyr", JSONObject(imported.voiceConfig).getString("voice"))
        assertEquals("Тепла вимова", JSONObject(imported.voiceConfig).getString("profile"))
        assertEquals("or", JSONObject(imported.voiceConfig).getString("providerId"))
        assertTrue(memory.active("CHARACTER", imported.id).isEmpty())

        val withMemory = owners.importCharacter(owners.exportCharacter("a", includeMemory = true))
        assertEquals(listOf("memory of a"), memory.active("CHARACTER", withMemory.id).map { it.content })
    }

    /** The review of 2026-11-15: her photo-brief and photo-check models travel as a model id and are remapped on import. */
    @Test
    fun herPhotoModelsTravelAsModelIdsAndAreRemappedOnImport() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        seedCharacter("b")
        characters.save(characters.character("b")!!.withPhotoBriefModel("or|google/gemini-3.8-flash").withPhotoCheckModel("or|google/gemini-3.8-flash"))
        val json = owners.exportCharacter("b", includeMemory = false)
        assertFalse("no provider id in the file", json.contains("or|"))
        assertEquals("google/gemini-3.8-flash", JSONObject(json).getJSONObject("photoConfig").getString(PHOTO_BRIEF_MODEL))
        val imported = owners.importCharacter(json)
        assertEquals("or|google/gemini-3.8-flash", imported.photoBriefModel)
        assertEquals("or|google/gemini-3.8-flash", imported.photoCheckModel)
        val elsewhere = owners.importCharacter(JSONObject(json).apply { getJSONObject("photoConfig").put(PHOTO_BRIEF_MODEL, "nobody/no-model") }.toString())
        assertEquals("a model this install has not got is no reference", "", elsewhere.photoBriefModel)
    }

    @Test
    fun portableAgentRoundTripNeverReadsConnectorHeaders() = runBlocking {
        val agent = Agent(id = "x", name = "X", instruction = "do x", tools = "calculator", sections = "{\"ROLE\":\"r\"}", config = "{\"http\":{\"baseUrl\":\"https://api.example.com\"}}")
        dao.save(agent)
        credentials.put("connector.x", "{\"Authorization\":\"Bearer SECRET-HEADER\"}")
        val json = owners.exportAgent("x")
        assertFalse(json.contains("SECRET-HEADER"))
        val imported = owners.importAgent(json)
        assertNotEquals("x", imported.id)
        assertEquals("do x", imported.instruction)
        assertEquals("r", JSONObject(imported.sections).getString("ROLE"))
        assertEquals("", credentials.get("connector.${imported.id}"))
    }

    @Test
    fun importRejectsForeignFiles() = runBlocking {
        assertThrows(IllegalArgumentException::class.java) { runBlocking { owners.importCharacter("{\"format\":\"FlaK agent\",\"schemaVersion\":1,\"name\":\"x\"}") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { owners.importAgent("{\"format\":\"FlaK agent\",\"schemaVersion\":99,\"name\":\"x\"}") } }
        Unit
    }

    /**
     * «Імпорт персонажа» with the character's instructions as a text file (Pixel 10, 2026-10-11): a text
     * starting with «[» was parsed as JSON and failed with «Unterminated array at character 11». Any
     * non-JSON document becomes a new character with those instructions verbatim and no template rules.
     */
    @Test
    fun aTextFileOfInstructionsBecomesACharacter() = runBlocking {
        val text = "[СИСТЕМНА РОЛЬ: ЮЛЯ — ЖИВА, ПОСЛІДОВНА]\nТи Character 2, дівчина Олега."
        val c = owners.importCharacterFile("01_CHARACTER2_CORE.md", text.toByteArray()) { _, b -> b.decodeToString() }
        val saved = characters.character(c.id)!!
        assertEquals("01 CHARACTER2 CORE", saved.name)
        assertEquals(text, saved.instructions)
        assertEquals("simple", saved.instructionMode)
        assertEquals("no template rules", "", dev.flak.ai.domain.character.CharacterProfile.parse(saved.profile).behaviorRules)
        // A FlaK character file still imports as one; a JSON file of something else is still refused.
        val again = owners.importCharacterFile("c.json", owners.exportCharacter(c.id, includeMemory = false).toByteArray()) { _, _ -> error("not parsed") }
        assertEquals(text, again.instructions)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { owners.importCharacterFile("a.json", "{\"format\":\"FlaK agent\",\"schemaVersion\":1,\"name\":\"x\"}".toByteArray()) { _, b -> b.decodeToString() } } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { owners.importCharacterFile("empty.txt", "   ".toByteArray()) { _, b -> b.decodeToString() } } }
        Unit
    }

    @Test
    fun deletingProjectDetachesMembersAndKeepsTheirIsolation() = runBlocking {
        dao.save(Project(id = "p", name = "P", instructions = "proj"))
        dao.save(Agent(id = "x", name = "X", instruction = "x", tools = "", projectId = "p"))
        characters.save(Character(id = "c", name = "C", projectId = "p"))
        val projectChat = Conversation.project("p")
        val agentChat = Conversation.agent(dao.agent("x")!!)
        val characterChat = Conversation.character(characters.character("c")!!)
        listOf(projectChat, agentChat, characterChat).forEach { dao.save(it) }
        projects.delete("p", deleteMembers = false)
        assertNull(dao.project("p"))
        assertNull(dao.conversation(projectChat.id))
        assertNull(dao.agent("x")!!.projectId)
        assertNull(characters.character("c")!!.projectId)
        assertEquals(ConversationType.AGENT, dao.conversation(agentChat.id)!!.kind)
        assertNull(dao.conversation(agentChat.id)!!.projectId)
        assertEquals(ConversationType.CHARACTER, dao.conversation(characterChat.id)!!.kind)
    }

    // P0-13: deleting a character via "delete project + its members" is a second code path from
    // OwnerRepository.deleteCharacter, and CharacterPhoto (no cascading foreign key) was only wired
    // into the latter — the project path left photo metadata behind.
    @Test
    fun deletingProjectWithMembersAlsoClearsCharacterPhotos() = runBlocking {
        dao.save(Project(id = "p2", name = "P2", instructions = "proj"))
        characters.save(Character(id = "c2", name = "C2", projectId = "p2"))
        val characterChat = Conversation.character(characters.character("c2")!!)
        dao.save(characterChat)
        characters.save(CharacterPhoto(imageId = uid(), characterId = "c2", conversationId = characterChat.id, photoType = "SELFIE"))
        assertEquals(1, characters.recentPhotos("c2", 10).size)

        projects.delete("p2", deleteMembers = true)

        assertNull(characters.character("c2"))
        assertTrue("photo metadata must not outlive the deleted character", characters.recentPhotos("c2", 10).isEmpty())
    }

    @Test
    fun fullDuplicateFiltersHeightenedMemoriesChatLoopsAndForeignStances() = runBlocking {
        val c = Character(id = "src", name = "Lina", canon = "canon", textModel = "or|google/gemini-3.8-flash")
        characters.save(c)
        val chat = Conversation.character(c)
        dao.save(chat)
        val now = System.currentTimeMillis()
        val uIntimate = Message(conversationId = chat.id, role = "user", text = "хочу жорстко", created = now - 20 * 60_000L)
        val aIntimate = Message(conversationId = chat.id, role = "assistant", text = "ммм", status = "Completed", meta = "{\"contextSubstagesMs\":{\"speechMoment\":\"AROUSED\"}}", created = now - 19 * 60_000L)
        val uPlan = Message(conversationId = chat.id, role = "user", text = "у суботу зустрічаємось о шостій", created = now - 15 * 60_000L)
        val aPlan = Message(conversationId = chat.id, role = "assistant", text = "домовились", status = "Completed", meta = "{\"contextSubstagesMs\":{\"speechMoment\":\"NONE\"}}", created = now - 14 * 60_000L)
        listOf(uIntimate, aIntimate, uPlan, aPlan).forEach { dao.save(it) }

        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "src", type = "PREFERENCE", certainty = "CONFIRMED", content = "хоче сьогодні дику", sourceConversationId = chat.id, sourceMessageId = uIntimate.id))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "src", type = "LONG_TERM", certainty = "CONFIRMED", content = "у суботу зустрічаємось о шостій", sourceConversationId = chat.id, sourceMessageId = uPlan.id))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "src", type = "LONG_TERM", certainty = "USER_DEFINED", content = "любить каву без цукру", sourceConversationId = null, sourceMessageId = MemoryOrigin.ENTERED))

        characters.save(OpenLoop(characterId = "src", conversationId = chat.id, type = "TOPIC", summary = "інтимна сцена в кімнаті"))
        characters.save(OpenLoop(characterId = "src", conversationId = null, type = "PLAN", summary = "зустріч у суботу о шостій"))

        val stateJson = dev.flak.ai.domain.character.StateSnapshot(
            mood = "warm",
            stances = listOf(
                dev.flak.ai.domain.character.Stance(topic = "chat only", kind = dev.flak.ai.domain.character.StanceKind.DESIRE, position = "зараз", conversationId = chat.id),
                dev.flak.ai.domain.character.Stance(topic = "general taste", kind = dev.flak.ai.domain.character.StanceKind.PREFERENCE, position = "любить осінь", conversationId = ""),
            ),
        ).toJson().toString()
        characters.save(CharacterState(characterId = "src", state = stateJson))

        val copy = owners.duplicateCharacter("src", full = true)!!
        val copiedMemories = memory.active("CHARACTER", copy.id).map { it.content }.toSet()
        assertFalse("heightened intimate preference must not leak into duplicate", "хоче сьогодні дику" in copiedMemories)
        assertTrue("everyday arrangement survives duplicate", "у суботу зустрічаємось о шостій" in copiedMemories)
        assertTrue("user-entered memory survives duplicate", "любить каву без цукру" in copiedMemories)

        val copiedLoops = characters.openLoops(copy.id, 20).map { it.summary }
        assertFalse("chat-scoped TOPIC loop must not be copied", "інтимна сцена в кімнаті" in copiedLoops)
        assertTrue("global PLAN loop survives duplicate", "зустріч у суботу о шостій" in copiedLoops)

        val copiedStances = dev.flak.ai.domain.character.StateSnapshot.parse(characters.state(copy.id)!!.state).stances.map { it.topic }
        assertFalse("chat-scoped stance must not be copied", "chat only" in copiedStances)
        assertTrue("global stance survives duplicate", "general taste" in copiedStances)
    }

    @Test
    fun portableCharacterRoundTripPreservesHiddenGoalAndImportsOldFilesWithoutIt() = runBlocking {
        val secretAim = "Secret aim: quietly learn which cafe the user visits after work."
        val withHiddenGoal = JSONObject()
            .put("format", "FlaK character")
            .put("schemaVersion", 1)
            .put("name", "Character 1")
            .put(
                "profile",
                JSONObject()
                    .put("personality", "observant, playful")
                    .put("goals", "Current daily routine")
                    .put("hiddenGoal", secretAim)
                    .put("hiddenGoalOn", true),
            )
            .toString()

        val imported = owners.importCharacter(withHiddenGoal)
        val parsedImported = dev.flak.ai.domain.character.CharacterProfile.parse(imported.profile)
        assertEquals(secretAim, parsedImported.hiddenGoal)
        assertTrue(parsedImported.hiddenGoalOn)

        val exported = owners.exportCharacter(imported.id, includeMemory = false)
        val exportedJson = JSONObject(exported)
        assertEquals(1, exportedJson.getInt("schemaVersion"))
        assertEquals(secretAim, exportedJson.getJSONObject("profile").getString("hiddenGoal"))
        assertTrue(exportedJson.getJSONObject("profile").getBoolean("hiddenGoalOn"))

        val reimported = owners.importCharacter(exported)
        val parsedReimported = dev.flak.ai.domain.character.CharacterProfile.parse(reimported.profile)
        assertEquals(secretAim, parsedReimported.hiddenGoal)
        assertTrue(parsedReimported.hiddenGoalOn)

        val legacyWithoutHiddenGoal = JSONObject()
            .put("format", "FlaK character")
            .put("schemaVersion", 1)
            .put("name", "Character 2")
            .put("profile", JSONObject().put("personality", "calm"))
            .toString()
        val parsedLegacy = dev.flak.ai.domain.character.CharacterProfile.parse(owners.importCharacter(legacyWithoutHiddenGoal).profile)
        assertEquals("", parsedLegacy.hiddenGoal)
        assertTrue(parsedLegacy.hiddenGoalOn)

        val aliasSecretGoal = JSONObject()
            .put("format", "FlaK character")
            .put("schemaVersion", 1)
            .put("name", "Character 3")
            .put("profile", JSONObject().put("secretGoal", "Alias goal from older template"))
            .toString()
        val parsedAlias = dev.flak.ai.domain.character.CharacterProfile.parse(owners.importCharacter(aliasSecretGoal).profile)
        assertEquals("Alias goal from older template", parsedAlias.hiddenGoal)
    }

    /**
     * DAT-03 (audit 9.5.0): Android reads a row through a 2 MB window. A text file of 2–4 MB was saved as one character's
     * instructions, could never be read back, and FlaK crashed at every start on the list of characters.
     */
    @Test
    fun aCharacterFileTooLargeToReadBackIsRefusedAndNothingIsSaved() = runBlocking {
        val before = characters.characters().first().size
        val huge = "слово ".repeat(200_000)
        val text = assertThrows(IllegalArgumentException::class.java) { runBlocking { owners.importCharacterFile("chat.txt", huge.toByteArray()) { _, b -> b.decodeToString() } } }
        assertTrue(text.message, text.message!!.startsWith("File exceeds"))
        val json = org.json.JSONObject().put("format", "FlaK character").put("schemaVersion", 1).put("name", "Big").put("instructions", huge).toString()
        assertThrows(IllegalArgumentException::class.java) { runBlocking { owners.importCharacterFile("big.json", json.toByteArray()) { _, _ -> error("not parsed") } } }
        assertEquals(before, characters.characters().first().size)
        val long = "слово ".repeat(40_000).trim()
        assertEquals("a long but readable text is kept whole", long, characters.character(owners.importCharacterFile("long.txt", long.toByteArray()) { _, b -> b.decodeToString() }.id)!!.instructions)
    }

    /** The same character saved by an earlier version: FlaK opens again with the beginning of its text. */
    @Test
    fun aCharacterAlreadySavedTooLargeIsShortenedWhenTheDatabaseOpens() = runBlocking {
        val db = database.openHelper.writableDatabase
        characters.save(Character(id = "big", name = "Big", instructions = "x"))
        characters.save(Character(id = "small", name = "Small", instructions = "свій текст"))
        db.execSQL("UPDATE Character SET instructions = ? WHERE id = 'big'", arrayOf("слово ".repeat(200_000)))
        CharacterRowSize.callback.onOpen(db)
        val length = db.query("SELECT length(CAST(instructions AS BLOB)) FROM Character WHERE id = 'big'").use { it.moveToFirst(); it.getInt(0) }
        assertTrue("$length", length in 1..CharacterRowSize.MAX_BYTES)
        assertTrue(characters.character("big")!!.instructions.startsWith("слово слово"))
        assertEquals("свій текст", characters.character("small")!!.instructions)
    }
}
