package dev.flak.ai

import android.net.Uri
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import dev.flak.ai.data.*
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BackupRestoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun roundTripAddsIndependentGraphAndMediaWithoutOverwritingExistingData() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LumaDatabase::class.java).build()
        val archive = File(context.cacheDir, "${uid()}.zip")
        val media =
            File(context.filesDir, "media/${uid()}.png").apply {
                parentFile!!.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3))
            }
        var importedFile: File? = null
        try {
            val dao = db.dao()
            val provider = ProviderEntity(name = "Provider", baseUrl = "https://example.invalid/v1")
            val project = Project(name = "Keep", textModel = "${provider.id}|model")
            val agent =
                Agent(
                    name = "Agent",
                    instruction = "Instruction",
                    projectId = project.id,
                    model = "${provider.id}|model",
                )
            val chat = Conversation(type = ConversationType.AGENT.name, ownerId = agent.id, projectId = project.id, draft = "Draft")
            dao.save(provider)
            dao.save(project)
            dao.save(agent)
            dao.save(chat)
            dao.save(
                Message(
                    conversationId = chat.id,
                    role = "assistant",
                    text = "Partial",
                    status = "Streaming",
                    images = """["image/png|${media.absolutePath}"]""",
                )
            )
            dao.saveDocument(
                Document(projectId = project.id, name = "file", text = "restorable knowledge")
            )
            dao.saveModels(listOf(ModelEntity(provider.id, "model", "Model", "{}")))
            val preferences = Preferences(context)
            val originalTheme = preferences.values.first()["theme"].orEmpty()
            Backup(context, db, preferences).export(Uri.fromFile(archive))
            val count = BackupRestore(context, db).restore(Uri.fromFile(archive))
            assertEquals(1, count)
            assertEquals(2, dao.projects().first().size)
            val copy = dao.projects().first().first { it.id != project.id }
            val copiedProvider = dao.providers().first().first { it.id != provider.id }
            assertEquals("${copiedProvider.id}|model", copy.textModel)
            val copiedChat = dao.projectConversations(copy.id).single()
            assertEquals(dao.projectAgents(copy.id).single().id, copiedChat.agentId)
            assertEquals("Draft", copiedChat.draft)
            val copiedMessage = dao.history(copiedChat.id).single()
            assertEquals("Cancelled", copiedMessage.status)
            assertEquals("Streaming", dao.history(chat.id).single().status)
            assertEquals(1, dao.retrieve("restorable", copy.id).size)
            importedFile =
                File(org.json.JSONArray(copiedMessage.images).getString(0).substringAfter('|'))
            assertNotEquals(media.absolutePath, importedFile!!.absolutePath)
            assertArrayEquals(media.readBytes(), importedFile!!.readBytes())
            assertEquals(originalTheme, preferences.values.first()["theme"].orEmpty())
        } finally {
            db.close()
            archive.delete()
            media.delete()
            importedFile?.delete()
        }
    }

    @Test
    fun rejectsTraversalAndLeavesDatabaseUnchanged() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LumaDatabase::class.java).build()
        val archive = File(context.cacheDir, "${uid()}.zip")
        try {
            val project = Project(name = "Preserved")
            db.dao().save(project)
            ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("../outside.json"))
                zip.write("{}".toByteArray())
                zip.closeEntry()
            }
            try {
                BackupRestore(context, db).restore(Uri.fromFile(archive))
                fail("Traversal must fail")
            } catch (expected: IllegalArgumentException) {} catch (
                expected: java.util.zip.ZipException) {}
            assertEquals(listOf(project), db.dao().projects().first())
        } finally {
            db.close()
            archive.delete()
        }
    }

    @Test
    fun invalidRowRollsBackAllInsertedRows() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LumaDatabase::class.java).build()
        val archive = File(context.cacheDir, "${uid()}.zip")
        val damaged = File(context.cacheDir, "${uid()}.zip")
        try {
            val project = Project(name = "Original")
            db.dao().save(project)
            val provider =
                ProviderEntity(name = "Keep provider", baseUrl = "https://example.invalid")
            db.dao().save(provider)
            Backup(context, db, Preferences(context)).export(Uri.fromFile(archive))
            val data =
                java.util.zip.ZipFile(archive).use { zip ->
                    org.json.JSONObject(
                        zip.getInputStream(zip.getEntry("data.json")).bufferedReader().readText()
                    )
                }
            data.getJSONArray("Project").getJSONObject(0).put("unexpected", "invalid column")
            ZipOutputStream(damaged.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("data.json"))
                zip.write(data.toString().toByteArray())
                zip.closeEntry()
            }
            try {
                BackupRestore(context, db).restore(Uri.fromFile(damaged))
                fail("Invalid columns must fail")
            } catch (expected: IllegalArgumentException) {}
            assertEquals(listOf(project), db.dao().projects().first())
            assertEquals(listOf(provider), db.dao().providers().first())
        } finally {
            db.close()
            archive.delete()
            damaged.delete()
        }
    }
}
