package dev.flak.ai

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class BackupTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var runs: RunDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var backup: Backup
    @Inject lateinit var restore: BackupRestore
    @Inject lateinit var db: LumaDatabase

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun setUp() = hilt.inject()

    private fun count(table: String): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun roundTripKeepsOwnershipAndNeverContainsKeys() = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs)
        credentials.put(provider.id, "sk-or-v1-TOPSECRETKEY")
        dao.save(Project(id = "p", name = "P", instructions = "proj rules", textModel = "or|x-ai/grok-4.7"))
        dao.save(Agent(id = "a", name = "A", instruction = "agent rules", tools = "", projectId = "p", model = "or|anthropic/claude-opus-5.5"))
        characters.save(Character(id = "c", name = "Alice", canon = "canon A", textModel = "or|google/gemini-3.8-flash"))
        characters.save(CharacterState(characterId = "c", state = "{\"mood\":\"calm\"}"))
        val chats = listOf(Conversation.main(), Conversation.project("p"), Conversation.agent(dao.agent("a")!!), Conversation.character(characters.character("c")!!))
        chats.forEach { dao.save(it); dao.save(Message(conversationId = it.id, role = "user", text = "hi ${it.type}")) }
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "c", content = "likes tea", sourceConversationId = chats[3].id))
        memory.save(MemoryRecord(ownerType = "AGENT", ownerId = "a", content = "agent memory"))
        characters.save(OpenLoop(characterId = "c", summary = "promised a recipe"))
        val media = File(context.filesDir, "media/img.png").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        dao.save(GeneratedImage(id = "g", path = media.absolutePath, prompt = "p", model = "m", metadata = "{}", providerId = "or"))
        characters.save(CharacterPhoto(imageId = "g", characterId = "c", photoType = "SELFIE", conversationId = chats[3].id))
        val msg = dao.history(chats[2].id).first()
        runs.save(AgentRun(id = "r", agentId = "a", conversationId = chats[2].id, messageId = msg.id, cost = 0.0125))
        runs.save(AgentRunStep(runId = "r", type = "TOOL", name = "calculator"))

        val file = File(context.cacheDir, "backup.zip")
        backup.export(Uri.fromFile(file))
        val data = ZipFile(file).use { z -> z.getInputStream(z.getEntry("data.json")).bufferedReader().readText() }
        assertFalse("API key leaked into backup", data.contains("TOPSECRETKEY"))
        assertEquals(LATEST_VERSION, JSONObject(data).getInt("schema"))

        val before = BackupRestore.TABLES.associateWith(::count)
        assertEquals(4, restore.restore(Uri.fromFile(file)))
        BackupRestore.TABLES.forEach { t -> assertEquals("rows in $t", before.getValue(t) * 2, count(t)) }

        // Every restored conversation points at a *restored* owner, never at the original one.
        val restored = dao.conversations().first().filter { it.id !in chats.map { c -> c.id } }
        assertEquals(chats.map { it.type }.sorted(), restored.map { it.type }.sorted())
        val newCharacter = restored.single { it.kind == ConversationType.CHARACTER }.ownerId!!
        assertNotEquals("c", newCharacter)
        assertEquals("canon A", characters.character(newCharacter)!!.canon)
        assertEquals("{\"mood\":\"calm\"}", characters.state(newCharacter)!!.state)
        assertEquals(listOf("likes tea"), memory.active("CHARACTER", newCharacter).map { it.content })
        val newAgent = restored.single { it.kind == ConversationType.AGENT }.ownerId!!
        assertEquals(listOf("agent memory"), memory.active("AGENT", newAgent).map { it.content })
        val agent = dao.agent(newAgent)!!
        assertNotEquals("p", agent.projectId)
        assertEquals(restored.single { it.kind == ConversationType.PROJECT }.ownerId, agent.projectId)
        // Real (fractional) values survive the round trip.
        db.openHelper.readableDatabase.query("SELECT cost FROM AgentRun WHERE id != 'r'").use {
            it.moveToFirst(); assertEquals(0.0125, it.getDouble(0), 1e-9)
        }
    }

    @Test
    fun legacySchema4BackupIsConvertedToTypedConversations() = runBlocking {
        val data =
            JSONObject()
                .put("format", "FlaK backup").put("version", 1).put("schema", 4)
                .put("ProviderEntity", JSONArray())
                .put("Project", JSONArray().put(JSONObject("{\"id\":\"p\",\"name\":\"P\",\"description\":\"\",\"instructions\":\"\",\"archived\":0,\"textModel\":\"\",\"imageModel\":\"\"}")))
                .put("Agent", JSONArray().put(JSONObject("{\"id\":\"a\",\"name\":\"A\",\"instruction\":\"x\",\"model\":\"\",\"projectId\":null,\"maxSteps\":5,\"tools\":\"\",\"fallbackModel\":\"\",\"parameters\":\"{}\"}")))
                .put(
                    "Conversation",
                    JSONArray()
                        .put(JSONObject("{\"id\":\"c1\",\"title\":\"t\",\"projectId\":\"p\",\"agentId\":null,\"pinned\":0,\"draft\":\"\",\"draftAttachments\":\"[]\",\"updated\":1}"))
                        .put(JSONObject("{\"id\":\"c2\",\"title\":\"t\",\"projectId\":null,\"agentId\":\"a\",\"pinned\":0,\"draft\":\"\",\"draftAttachments\":\"[]\",\"updated\":1}"))
                        .put(JSONObject("{\"id\":\"c3\",\"title\":\"t\",\"projectId\":null,\"agentId\":null,\"pinned\":0,\"draft\":\"\",\"draftAttachments\":\"[]\",\"updated\":1}")),
                )
                .put("Message", JSONArray().put(JSONObject("{\"id\":\"m\",\"conversationId\":\"c2\",\"role\":\"user\",\"text\":\"old\",\"images\":\"[]\",\"status\":\"Streaming\",\"diagnostics\":\"\",\"created\":1}")))
                .put("ModelEntity", JSONArray()).put("Document", JSONArray()).put("Research", JSONArray())
                .put("Usage", JSONArray()).put("GeneratedImage", JSONArray())
        val file = File(context.cacheDir, "legacy.zip")
        ZipOutputStream(file.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("data.json")); z.write(data.toString().toByteArray()); z.closeEntry()
        }
        assertEquals(3, restore.restore(Uri.fromFile(file)))
        val conversations = dao.conversations().first()
        assertEquals(setOf("PROJECT", "AGENT", "MAIN"), conversations.map { it.type }.toSet())
        val agentChat = conversations.single { it.kind == ConversationType.AGENT }
        assertEquals("A", dao.agent(agentChat.ownerId!!)!!.name)
        val message = dao.history(agentChat.id).single()
        assertEquals("Cancelled", message.status)
    }
}
