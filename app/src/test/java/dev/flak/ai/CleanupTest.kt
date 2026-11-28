package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.CleanupRepository
import dev.flak.ai.testing.FakeCredentials
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings → Очистка: each action removes exactly its entity class and nothing else. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CleanupTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var cleanup: CleanupRepository

    @Before
    fun setUp() {
        hilt.inject()
        runBlocking {
            dao.save(ProviderEntity(id = "or", name = "OpenRouter", baseUrl = "https://openrouter.ai/api/v1"))
            credentials.put("or", "sk-secret")
            dao.save(Project(id = "p", name = "P", instructions = "Project rule", memory = "derived project notes"))
            dao.saveDocument(Document(projectId = "p", name = "a.md", text = "knowledge", source = "a.md"))
            dao.save(Agent(id = "g", name = "Agent", instruction = "Agent instruction", projectId = "p"))
            characters.save(Character(id = "c", name = "Char", canon = "User-defined canon", instructions = "Custom instruction", projectId = "p"))
            characters.save(CharacterState(characterId = "c", state = "{\"mood\":\"happy\"}", visualScene = "{\"location\":\"cafe\"}"))
            characters.save(OpenLoop(characterId = "c", summary = "open topic"))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "c", content = "auto memory about user"))
            memory.save(MemoryRecord(ownerType = "AGENT", ownerId = "g", content = "agent memory"))
            val main = Conversation(id = "main").also { dao.save(it) }
            dao.save(Conversation.project("p").copy(id = "pc"))
            dao.save(Conversation.agent(dao.agent("g")!!).copy(id = "ac"))
            dao.save(Conversation.character(characters.character("c")!!).copy(id = "cc", memoryConfig = "{\"mode\":\"OFF\",\"lastExtraction\":5}"))
            listOf("main", "pc", "ac", "cc").forEach { dao.save(Message(conversationId = it, role = "user", text = "hi $it")) }
            visual.save(VisualState(conversationId = "cc", characterId = "c", scene = "{\"location\":\"cafe\"}", context = "{\"subject\":\"Char\"}"))
            characters.save(CharacterPhoto(imageId = uid(), characterId = "c", conversationId = "cc", photoType = "SELFIE"))
            prefs.set("summary.main", "summary text")
            prefs.set("summaryHash.main", "1")
            prefs.set("textModel", "or|m")
            assertEquals(4, cleanup.counts().chats)
            assertEquals(main.id, "main")
        }
    }

    private fun conversations() = runBlocking { dao.conversations().first().map { it.id }.toSet() }

    @Test
    fun deleteAllChatsKeepsOwnersAndMemory() = runBlocking {
        assertEquals(1, characters.recentPhotos("c", 10).size)
        assertEquals(4, cleanup.deleteAllChats())
        assertTrue(conversations().isEmpty())
        assertNull(visual.state("cc"))
        assertNotNull(dao.project("p"))
        assertNotNull(dao.agent("g"))
        assertNotNull(characters.character("c"))
        assertEquals(1, memory.active("CHARACTER", "c").size)
        // P0-13: CharacterPhoto has no cascading foreign key, so "delete all chats" handles it itself. PHOTO-OWN-01 (2026-11-04):
        // her delivered photos stay hers, detached from the deleted chat (its id never survives), so an attached copy is still
        // told as her own; the file is the gallery's either way. Deleting the character still removes them (below).
        val photos = characters.recentPhotos("c", 10)
        assertTrue("a deleted chat's id must not survive on her photos", photos.isNotEmpty() && photos.all { it.conversationId == "" })
    }

    @Test
    fun deleteAllAgentsKeepsCharacters() = runBlocking {
        assertEquals(1, cleanup.deleteAllAgents(deleteChats = true))
        assertNull(dao.agent("g"))
        assertTrue(memory.active("AGENT", "g").isEmpty())
        assertFalse("ac" in conversations())
        assertNotNull(characters.character("c"))
        assertTrue("cc" in conversations())
        assertEquals(1, memory.active("CHARACTER", "c").size)
    }

    @Test
    fun deleteAllCharactersKeepsProjectsAndAgents() = runBlocking {
        assertEquals(1, cleanup.deleteAllCharacters(deleteChats = true))
        assertNull(characters.character("c"))
        assertNull(characters.state("c"))
        assertTrue(characters.openLoops("c", 10).isEmpty())
        assertTrue(memory.active("CHARACTER", "c").isEmpty())
        assertTrue("photo metadata must not outlive its deleted character", characters.recentPhotos("c", 10).isEmpty())
        assertFalse("cc" in conversations())
        assertNotNull(dao.project("p"))
        assertNotNull(dao.agent("g"))
        assertTrue("pc" in conversations() && "main" in conversations())
    }

    @Test
    fun countsAndBulkDeletionStayOwnerScopedWithMultipleRows() = runBlocking {
        assertEquals(1, cleanup.counts().agents)
        assertEquals(1, cleanup.counts().characters)
        dao.save(Agent(id = "g2", name = "Second agent", instruction = ""))
        characters.save(Character(id = "c2", name = "Second character"))
        assertEquals(2, cleanup.counts().agents)
        assertEquals(2, cleanup.counts().characters)
        assertEquals(2, cleanup.deleteAllCharacters(deleteChats = false))
        assertEquals(2, cleanup.counts().agents)
        assertEquals(0, cleanup.counts().characters)
        assertNotNull(dao.agent("g"))
        assertNotNull(dao.agent("g2"))
        assertEquals("MAIN", dao.conversation("cc")?.type)
        assertEquals(2, cleanup.deleteAllAgents(deleteChats = false))
        assertEquals(0, cleanup.counts().agents)
        assertEquals("MAIN", dao.conversation("ac")?.type)
        assertNotNull(dao.project("p"))
        assertEquals("knowledge", dao.projectDocuments("p").single().text)
    }

    @Test
    fun deleteAllProjectsDetachesMembers() = runBlocking {
        assertEquals(1, cleanup.deleteAllProjects())
        assertNull(dao.project("p"))
        assertTrue(dao.projectDocuments("p").isEmpty())
        assertFalse("pc" in conversations())
        assertNull(dao.agent("g")!!.projectId)
        assertNull(characters.character("c")!!.projectId)
        assertTrue("main" in conversations())
    }

    @Test
    fun clearMemoryKeepsCanonInstructionsChatsAndKeys() = runBlocking {
        cleanup.clearMemoryAndContext()
        assertTrue(memory.active("CHARACTER", "c").isEmpty())
        assertTrue(memory.active("AGENT", "g").isEmpty())
        assertNull(characters.state("c"))
        assertTrue(characters.openLoops("c", 10).isEmpty())
        assertNull(visual.state("cc"))
        assertEquals("", dao.project("p")!!.memory)
        val values = prefs.values.first()
        assertNull(values["summary.main"])
        assertNull(values["summaryHash.main"])
        // Preserved:
        val c = characters.character("c")!!
        assertEquals("User-defined canon", c.canon)
        assertEquals("Custom instruction", c.instructions)
        assertEquals("Agent instruction", dao.agent("g")!!.instruction)
        assertEquals("Project rule", dao.project("p")!!.instructions)
        assertEquals(setOf("main", "pc", "ac", "cc"), conversations())
        assertEquals(4, dao.history("main").size + dao.history("pc").size + dao.history("ac").size + dao.history("cc").size)
        assertEquals("sk-secret", credentials.get("or"))
        assertEquals("or|m", values["textModel"])
        // The user's per-chat memory choice stays; the extraction cursor moves to the clear: what the chat held
        // before it is context for the next extraction, never material again (it was removed, and the next
        // extraction wrote the cleared memory and state back from the surviving chat).
        val config = org.json.JSONObject(dao.conversation("cc")!!.memoryConfig)
        assertEquals("OFF", config.getString("mode"))
        assertTrue(config.getLong("lastExtraction") > 5)
    }

    @Test
    fun clearWebLearningRemovesOnlyLearnedKnowledge() = runBlocking {
        characters.save(Character(id = "c2", name = "Other"))
        characters.save(CharacterKnowledge(characterId = "c", topic = "weather", content = "Lviv gets rain in October", sourceUrl = "https://example.org/a", confidence = 0.8, retrievedAt = 1))
        characters.save(CharacterKnowledge(characterId = "c2", topic = "film", content = "A film premiered in 2026", sourceUrl = "https://example.org/b", confidence = 0.7, retrievedAt = 2, status = "DISABLED"))
        assertEquals(2, cleanup.counts().webKnowledge)
        val before = cleanup.counts()

        assertEquals(2, cleanup.clearWebLearning())

        assertEquals(0, cleanup.counts().webKnowledge)
        assertTrue(characters.knowledge("c").isEmpty())
        // Everything else is untouched: chats, memory, state, open topics, scene context, characters.
        assertEquals(before.copy(webKnowledge = 0), cleanup.counts())
        assertEquals(setOf("main", "pc", "ac", "cc"), conversations())
        assertEquals(listOf("auto memory about user"), memory.active("CHARACTER", "c").map { it.content })
        assertEquals("{\"mood\":\"happy\"}", characters.state("c")!!.state)
        assertEquals(1, characters.openLoops("c", 10).size)
        assertNotNull(visual.state("cc"))
        assertEquals("User-defined canon", characters.character("c")!!.canon)
        assertNotNull(characters.character("c2"))
        assertEquals("summary text", prefs.values.first()["summary.main"])
    }

    /**
     * CLEAN-01 (the user, 2026-10-24, «Очищення: чітке попередження»): Character 1's 77 records went with «Очистити всю пам’ять і
     * контекст» on 21.10, and twice more, while the dialog said only «пам’ять агентів і персонажів». It names whose memory goes and how much.
     */
    @Test
    fun theMemoryCleanupNamesWhoseMemoryGoesAndHowMuch() = kotlinx.coroutines.runBlocking {
        characters.save(Character(id = "k", name = "Character 1"))
        characters.save(Character(id = "y", name = "Character 2"))
        repeat(3) { memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "k", type = "PREFERENCE", certainty = "CONFIRMED", content = "факт $it", importance = 3)) }
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "y", type = "RELATIONSHIP", certainty = "CONFIRMED", content = "Character 2 кохає Олега", importance = 3))
        val owners = cleanup.counts().memoryOwners
        assertEquals("the most first, by name", "Character 1" to 3, owners.first())
        assertTrue(owners.toString(), "Character 2" to 1 in owners)
    }
}
