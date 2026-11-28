package dev.flak.ai

import android.net.Uri
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import dev.flak.ai.data.*
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProjectRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun clonePreservesGraphWithoutDoubleCountingUsage() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LumaDatabase::class.java).build()
        try {
            val dao = db.dao()
            val repo = ProjectRepository(db, context)
            val project = Project(name = "Source", archived = true)
            val agent = Agent(name = "A", instruction = "Instruction", projectId = project.id)
            val conversation =
                Conversation(type = ConversationType.AGENT.name, ownerId = agent.id, projectId = project.id, draft = "draft")
            dao.save(project)
            dao.save(agent)
            dao.save(conversation)
            dao.saveDocument(
                Document(projectId = project.id, name = "notes", text = "uniqueword knowledge")
            )
            dao.save(
                Message(
                    conversationId = conversation.id,
                    role = "assistant",
                    text = "partial",
                    status = "Streaming",
                )
            )
            dao.save(
                Usage(
                    conversationId = conversation.id,
                    provider = "test",
                    model = "m",
                    raw = "{}",
                    latencyMs = 10,
                )
            )
            val copy = repo.duplicate(project.id)
            assertNotEquals(project.id, copy.id)
            assertFalse(copy.archived)
            val copiedAgent = dao.projectAgents(copy.id).single()
            val copiedChat = dao.projectConversations(copy.id).single()
            assertEquals(copiedAgent.id, copiedChat.agentId)
            assertNotEquals(agent.id, copiedAgent.id)
            assertEquals("draft", copiedChat.draft)
            assertEquals("Cancelled", dao.history(copiedChat.id).single().status)
            assertEquals("Streaming", dao.history(conversation.id).single().status)
            assertEquals(1, dao.retrieve("uniqueword", copy.id).size)
            assertEquals(1, dao.usage().first().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun deletingProjectCleansGraphAndSearchButKeepsOtherProject() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LumaDatabase::class.java).build()
        try {
            val dao = db.dao()
            val repo = ProjectRepository(db, context)
            val first = Project(name = "Delete")
            val other = Project(name = "Keep")
            val agent = Agent(name = "Agent", instruction = "", projectId = first.id)
            // The project's own chat goes with it; its agent stays, out of the project, with its chat (`OwnersTest` covers
            // `deleteMembers` on the JVM).
            val c = Conversation.project(first.id)
            val shared = Conversation(type = ConversationType.AGENT.name, ownerId = agent.id, projectId = first.id)
            dao.save(first)
            dao.save(other)
            dao.save(agent)
            dao.save(c)
            dao.save(shared)
            dao.save(Message(conversationId = c.id, role = "user", text = "remove"))
            dao.save(Message(conversationId = shared.id, role = "user", text = "keep"))
            dao.saveDocument(
                Document(projectId = first.id, name = "one", text = "uniqueword remove")
            )
            dao.saveDocument(Document(projectId = other.id, name = "two", text = "uniqueword keep"))
            dao.save(
                Usage(
                    conversationId = c.id,
                    provider = "test",
                    model = "m",
                    raw = "{}",
                    latencyMs = 1,
                )
            )
            repo.delete(first.id)
            assertNull(dao.project(first.id))
            assertNull(dao.conversation(c.id))
            assertTrue(dao.history(c.id).isEmpty())
            // Spending stays in Usage, shown as «Видалений чат» (FLAK3_PLAN, UsageBreakdownUiTest).
            assertEquals(c.id, dao.usage().first().single().conversationId)
            assertTrue(dao.retrieve("uniqueword", first.id).isEmpty())
            assertTrue(dao.projectDocuments(first.id).isEmpty())
            assertNull(dao.agent(agent.id)!!.projectId)
            assertEquals("keep", dao.history(shared.id).single().text)
            assertNull(dao.conversation(shared.id)!!.projectId)
            assertEquals(1, dao.retrieve("uniqueword", other.id).size)
            val document = dao.projectDocuments(other.id).single()
            repo.deleteDocument(document)
            assertTrue(dao.retrieve("uniqueword", other.id).isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun exportIncludesPortableMediaChatsAgentsAndDocuments() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LumaDatabase::class.java).build()
        val media =
            File(context.filesDir, "media/${uid()}.png").apply {
                parentFile!!.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3))
            }
        val archive = File(context.cacheDir, "${uid()}.zip")
        try {
            val dao = db.dao()
            val repo = ProjectRepository(db, context)
            val p = Project(name = "Export")
            val agent = Agent(name = "A", instruction = "User instruction", projectId = p.id)
            val ref = "image/png|${media.absolutePath}"
            val c =
                Conversation(type = ConversationType.AGENT.name, ownerId = agent.id, projectId = p.id,
                    draftAttachments = """[{"name":"ref","value":"$ref"}]""",
                )
            dao.save(p)
            dao.save(agent)
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", images = """["$ref"]"""))
            dao.saveDocument(Document(projectId = p.id, name = "doc", text = "knowledge"))
            repo.export(p.id, Uri.fromFile(archive))
            ZipFile(archive).use { zip ->
                val raw =
                    zip.getInputStream(zip.getEntry("project.json")).bufferedReader().readText()
                val data = JSONObject(raw)
                assertEquals("Export", data.getJSONObject("project").getString("name"))
                assertEquals(1, data.getJSONArray("agents").length())
                assertEquals(1, data.getJSONArray("documents").length())
                val images =
                    org.json.JSONArray(
                        data.getJSONArray("messages").getJSONObject(0).getString("images")
                    )
                assertEquals("image/png|media/${media.name}", images.getString(0))
                val refs =
                    org.json.JSONArray(
                        data
                            .getJSONArray("conversations")
                            .getJSONObject(0)
                            .getString("draftAttachments")
                    )
                assertEquals(images.getString(0), refs.getJSONObject(0).getString("value"))
                assertFalse(raw.contains(context.filesDir.absolutePath))
                assertFalse(data.has("ProviderEntity"))
                assertArrayEquals(
                    media.readBytes(),
                    zip.getInputStream(zip.getEntry("media/${media.name}")).readBytes(),
                )
            }
        } finally {
            db.close()
            media.delete()
            archive.delete()
        }
    }

    @Test
    fun imageDraftSurvivesStoreRecreationAndConcurrentUpdates() = runBlocking {
        val preferences = Preferences(context)
        val original = preferences.values.first()["imageDraft"].orEmpty()
        try {
            preferences.set("imageDraft", ImageDraft().encode())
            val store = ImageDraftStore(preferences)
            coroutineScope {
                launch { store.update { it.copy(prompt = "preserved prompt") } }
                launch {
                    store.update {
                        it.copy(references = listOf("image" to "image/png|/local/reference"))
                    }
                }
                launch { store.update { it.copy(parameters = "{\"seed\":7}") } }
            }
            val restored = ImageDraftStore(Preferences(context)).state.first()
            assertEquals("preserved prompt", restored.prompt)
            assertEquals("{\"seed\":7}", restored.parameters)
            assertEquals(1, restored.references.size)
        } finally {
            preferences.set("imageDraft", original)
        }
    }
}
