package dev.flak.ai

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.domain.character.*
import dev.flak.ai.domain.files.*
import dev.flak.ai.domain.history.ConversationArchive
import dev.flak.ai.domain.privacy.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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
class FullAuditStage2DataTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var database: LumaDatabase
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var agentRefs: AgentReferenceDao
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var backup: Backup
    @Inject lateinit var restore: BackupRestore
    @Inject lateinit var incognito: IncognitoChats
    @Inject lateinit var cleanup: CleanupRepository
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var owners: OwnerRepository
    @Inject lateinit var projects: ProjectRepository
    @Inject lateinit var ingestor: Ingestor

    private val app: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        AppLanguageSettings.set(app, AppLanguage.UKRAINIAN)
    }

    @After fun tearDown() {
        TestServer.reset()
    }

    private fun mediaFile(name: String, bytes: ByteArray = byteArrayOf(1, 2, 3, 4)): File =
        File(app.filesDir, "media/$name").apply {
            parentFile!!.mkdirs()
            writeBytes(bytes)
        }

    @Test fun incognitoChatsExcludedFromLabelsFailuresAndPurgeProtectsSharedAndCancelsOwnVideo() = runBlocking {
        val normal = Conversation(title = "VisibleChat", incognito = false).also { dao.save(it) }
        val temp = Conversation(title = "SecretIncognito", incognito = true).also { dao.save(it) }

        jobDao.save(GenerationJob(id = "job-n", conversationId = normal.id, state = JobState.FAILED.name, error = "Normal error"))
        jobDao.save(GenerationJob(id = "job-i", conversationId = temp.id, state = JobState.FAILED.name, error = "Incognito secret error"))

        val labels = dao.conversationLabels().first().map { it.id }
        assertTrue(normal.id in labels)
        assertFalse("incognito chat must stay out of usage labels", temp.id in labels)

        val failures = jobDao.recentFailures().map { it.id }
        assertTrue("job-n" in failures)
        assertFalse("incognito job error must stay out of diagnostics", "job-i" in failures)

        val studioFile = mediaFile("studio_${System.nanoTime()}.png")
        val studioImage = GeneratedImage(id = "studio-1", path = studioFile.absolutePath, prompt = "sky", model = "m", metadata = "{}")
        dao.save(studioImage)

        val agent = Agent(name = "A1", instruction = "help", model = "p|m").also { dao.save(it) }
        val agentDoc = mediaFile("agent_doc_${System.nanoTime()}.txt")
        agentRefs.save(AgentReference(agentId = agent.id, path = agentDoc.absolutePath, mime = "text/plain", name = "doc.txt", size = 4))

        val normalShared = mediaFile("shared_other_${System.nanoTime()}.png")
        dao.save(Message(conversationId = normal.id, role = "user", images = JSONArray().put("image/png|${normalShared.absolutePath}").toString()))

        val incogOrig = mediaFile("incog_orig_${System.nanoTime()}.pdf")
        val incogSrcImg = mediaFile("incog_src_img_${System.nanoTime()}.png")
        val incogGenFile = mediaFile("incog_gen_${System.nanoTime()}.png")
        dao.save(GeneratedImage(id = "incog-img", path = incogGenFile.absolutePath, prompt = "secret", model = "m", metadata = """{"incognito":true}"""))

        val filesMeta = JSONArray().put(JSONObject().put("name", "a.pdf").put("path", studioFile.absolutePath).put("originalPath", incogOrig.absolutePath))
        val msgMeta = JSONObject().put("files", filesMeta).put("sourceImagePath", "image/png|${incogSrcImg.absolutePath}")
        dao.save(
            Message(
                conversationId = temp.id,
                role = "user",
                images = JSONArray()
                    .put("image/png|${studioFile.absolutePath}")
                    .put("image/png|${agentDoc.absolutePath}")
                    .put("image/png|${normalShared.absolutePath}")
                    .put("image/png|${incogGenFile.absolutePath}")
                    .toString(),
                meta = msgMeta.toString(),
            )
        )

        val cancelled = mutableListOf<String>()
        incognito.purge(temp.id) { cancelled += it }

        assertEquals(listOf(temp.id, ChatEngine.ownVideoKey(temp.id)), cancelled)
        assertNull(dao.conversation(temp.id))
        assertNotNull("studio GeneratedImage row must survive incognito purge", dao.image(studioImage.id))
        assertNull("incognito GeneratedImage row must be deleted", dao.image("incog-img"))
        assertTrue("studio file must survive", studioFile.exists())
        assertTrue("AgentReference file must survive", agentDoc.exists())
        assertTrue("normal chat shared file must survive", normalShared.exists())
        assertFalse("incognito originalPath must be deleted", incogOrig.exists())
        assertFalse("incognito sourceImagePath (mime|path) must be deleted", incogSrcImg.exists())
        assertFalse("incognito generated image must be deleted", incogGenFile.exists())
    }

    @Test fun backupAndRestorePreserveOrdinaryMemoriesRoomAvatarsEmojiAndVideos() = runBlocking {
        val avatarDir = File(app.filesDir, "character-avatars").apply { mkdirs() }
        val avatarFile = File(avatarDir, "char_ava_${System.nanoTime()}.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val character = Character(name = "Mira", avatar = "avatar:${avatarFile.absolutePath}").also { characters.save(it) }
        val emojiChar = Character(name = "Spark", avatar = "✨").also { characters.save(it) }
        val emojiAgent = Agent(name = "Coder", instruction = "code", avatar = "💻", model = "p|m").also { dao.save(it) }

        val vidFile = mediaFile("vid_${System.nanoTime()}.mp4")
        val srcImgFile = mediaFile("src_${System.nanoTime()}.png")
        val cleanupSrcImgFile = mediaFile("cleanup_src_${System.nanoTime()}.png")
        val roomCfg = ChatConfig(room = RoomSetup(members = listOf(character.id)))
        val room = Conversation(title = "Room", type = ConversationType.ROOM.name, chatConfig = roomCfg.toJson()).also { dao.save(it) }
        val msgMeta = JSONObject()
            .put("video", "video/mp4|${vidFile.absolutePath}")
            .put("sourceImagePath", "image/png|${srcImgFile.absolutePath}")
            .put(ROOM_SPEAKER_META, JSONObject().put("id", character.id).put("name", character.name))
        dao.save(Message(conversationId = room.id, role = "assistant", text = "hi", meta = msgMeta.toString()))

        val ordMem = MemoryRecord(ownerType = "ORDINARY", ownerId = "ordinary", type = "LONG_TERM", content = "User likes tea", importance = 4)
        memory.save(ordMem)

        // Orphan incognito image row (with zero incognito conversations) must STILL be excluded.
        val orphanIncogFile = mediaFile("orphan_incog_${System.nanoTime()}.png")
        dao.save(GeneratedImage(id = "orphan-incog-img", path = orphanIncogFile.absolutePath, prompt = "secret", model = "m", metadata = """{"incognito":true}"""))

        val zipFile = File(app.cacheDir, "stage2_backup_${System.nanoTime()}.zip")
        backup.export(Uri.fromFile(zipFile))

        ZipFile(zipFile).use { zip ->
            val dataJson = JSONObject(zip.getInputStream(zip.getEntry("data.json")).bufferedReader().readText())
            val memArr = dataJson.getJSONArray("MemoryRecord")
            assertEquals(1, memArr.length())
            val imgArr = dataJson.getJSONArray("GeneratedImage")
            assertEquals("orphan incognito image must be excluded even with 0 incognito chats", 0, imgArr.length())
            assertNotNull("avatar file must be archived under character-avatars/", zip.getEntry("character-avatars/${avatarFile.name}"))
        }

        // Remove originals before restore so restore proves self-contained copies.
        avatarFile.delete(); vidFile.delete(); srcImgFile.delete()
        dao.delete(room); characters.delete(character); characters.delete(emojiChar); dao.delete(emojiAgent); memory.delete(ordMem)

        val restoredCount = restore.restore(Uri.fromFile(zipFile))
        assertEquals(1, restoredCount)

        val restoredChar = characters.characters().first().first { it.name == "Mira" }
        val restoredAvatarPath = CharacterAvatarStore.path(restoredChar.avatar)
        assertNotNull("restored Character.avatar must keep avatar: prefix & existing file", restoredAvatarPath)
        assertTrue(File(restoredAvatarPath!!).exists())

        val restoredEmojiChar = characters.characters().first().first { it.name == "Spark" }
        assertEquals("emoji character avatar must survive restore", "✨", restoredEmojiChar.avatar)
        val restoredEmojiAgent = dao.agents().first().first { it.name == "Coder" }
        assertEquals("emoji agent avatar must survive restore", "💻", restoredEmojiAgent.avatar)

        val restoredOrd = memory.memories("ORDINARY", "ordinary").first()
        assertEquals("ORDINARY MemoryRecord must survive restore", listOf("User likes tea"), restoredOrd.map { it.content })

        val restoredRoom = dao.conversations().first().first { it.title == "Room" }
        val restoredMembers = ChatConfig.of(restoredRoom).room!!.members
        assertEquals("room.members must remap to new Character id", listOf(restoredChar.id), restoredMembers)

        val restoredMsg = dao.history(restoredRoom.id).single()
        val rMeta = JSONObject(restoredMsg.meta)
        assertEquals(restoredChar.id, rMeta.getJSONObject(ROOM_SPEAKER_META).getString("id"))
        val rVidPath = rMeta.getString("video").substringAfter('|')
        val rSrcVal = rMeta.getString("sourceImagePath")
        assertTrue("sourceImagePath must preserve mime| prefix", rSrcVal.startsWith("image/png|"))
        assertTrue("restored video file must exist", File(rVidPath).exists())
        assertTrue("restored sourceImagePath file must exist", File(rSrcVal.substringAfter('|')).exists())

        // Also check Cleanup protects mime|path sourceImagePath
        val normalChat = Conversation(title = "CleanSrc").also { dao.save(it) }
        dao.save(Message(conversationId = normalChat.id, role = "assistant", text = "m", meta = JSONObject().put("sourceImagePath", "image/png|${cleanupSrcImgFile.absolutePath}").toString()))
        cleanup.clearUnusedMedia()
        assertTrue("Cleanup must protect mime|path sourceImagePath", cleanupSrcImgFile.exists())
    }

    @Test fun cleanupProtectsImageDraftActiveJobPendingProposalAndVisualSnapshotById() = runBlocking {
        val chat = Conversation(title = "Keep").also { dao.save(it) }
        val msg = Message(conversationId = chat.id, role = "assistant", text = "ok").also { dao.save(it) }

        val draftRef = mediaFile("keep_draft_${System.nanoTime()}.png")
        prefs.set("imageDraft", ImageDraft(prompt = "p", references = listOf("ref" to "image/png|${draftRef.absolutePath}")).encode())

        val activeJobFile = mediaFile("keep_job_${System.nanoTime()}.png")
        jobDao.save(GenerationJob(conversationId = chat.id, state = JobState.RUNNING.name, attachments = JSONArray().put("image/png|${activeJobFile.absolutePath}").toString()))

        val proposalFile = mediaFile("keep_proposal_${System.nanoTime()}.png")
        visualDao.save(VisualState(conversationId = chat.id, pendingProposal = JSONObject().put("sourceImagePath", proposalFile.absolutePath).toString()))

        val snapFile = mediaFile("keep_snap_${System.nanoTime()}.png")
        val missingTurnMsgId = "deleted-turn-${System.nanoTime()}"
        val snapImg = GeneratedImage(id = "snap-img-1", path = snapFile.absolutePath, prompt = "p", model = "m", metadata = JSONObject().put("turnId", missingTurnMsgId).toString())
        dao.save(snapImg)
        visualDao.save(VisualSnapshot(conversationId = chat.id, messageId = msg.id, intent = "EDIT_IMAGE", images = JSONArray().put(snapImg.id).toString()))

        val orphanFile = mediaFile("delete_orphan_${System.nanoTime()}.png").apply { setLastModified(1_000L) }

        cleanup.clearUnusedMedia()

        assertTrue("ImageDraft ref must be protected", draftRef.exists())
        assertTrue("Active job attachment must be protected", activeJobFile.exists())
        assertTrue("VisualState pendingProposal path must be protected", proposalFile.exists())
        assertTrue("VisualSnapshot GeneratedImage file must be protected", snapFile.exists())
        assertNotNull("VisualSnapshot GeneratedImage row must remain", dao.image(snapImg.id))
        assertFalse("Orphan old media file must be deleted", orphanFile.exists())
    }

    @Test fun modelRepositoryRefreshSkipsWriteWhenProviderDeletedDuringHttpCall() = runBlocking {
        val provider = ProviderEntity(name = "RaceP", protocol = "OPENAI", baseUrl = TestServer.baseUrl())
        dao.save(provider)
        credentials.put(provider.id, "secret")

        TestServer.handler = {
            runBlocking { dao.deleteProvider(provider.id) }
            MockResponse().setBody("""{"data":[{"id":"gpt-test","name":"GPT Test"}]}""")
        }

        models.refresh(provider)
        assertNull(dao.provider(provider.id))
        assertTrue("deleted provider must not leave orphaned catalog rows", dao.catalog(provider.id).isEmpty())
    }

    @Test fun stage2EdgeCasesArchiveDatesXlsxPdfPngCleanerAndKnowledgeReplace() = runBlocking {
        assertEquals(ImageDraft(), ImageDraft.decode("{not valid json"))

        val entries = listOf(ConversationArchive.Entry(1, "m1", "user", "User", 1L, "hello", emptyList(), "Completed", "", false))
        val archiveRes = ConversationArchive.read(entries, from = 1, count = 1, offset = 9999)
        assertEquals("", archiveRes.getJSONArray("messages").getJSONObject(0).getString("text"))

        assertTrue(Sheets.cell(mapOf("date" to "2026-02-30")) is Cell.Text)

        // Sparse XFD1 column, invalid OOB column BEFORE active column (nextColumn < 16384), and large sheet index XML
        val xlsxBytes = ByteArrayOutputStream().use { bos ->
            ZipOutputStream(bos).use { z ->
                z.putNextEntry(ZipEntry("xl/worksheets/sheet9999999999.xml"))
                z.write("""<worksheet><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>ok</t></is></c><c r="ZZZZ1" t="inlineStr"><is><t>oob</t></is></c><c r="B1" t="inlineStr"><is><t>bval</t></is></c><c r="XFD1" t="inlineStr"><is><t>far</t></is></c></row></sheetData></worksheet>""".toByteArray())
                z.closeEntry()
            }
            bos.toByteArray()
        }
        val parsed = OfficeDocumentParser(app).parse("sparse.xlsx", xlsxBytes)
        assertTrue("ok and bval stay at columns A/B: $parsed", parsed.startsWith("ok\tbval\t"))
        assertTrue(parsed.contains("far"))
        assertFalse(parsed.contains("oob"))

        // JpegCleaner handles short APP1 segment (payload < 6 bytes) without throwing
        val shortApp1Jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE1.toByte(), 0x00, 0x05, 0x45, 0x78, 0x69,
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02, 0xFF.toByte(), 0xD9.toByte(),
        )
        assertTrue(JpegCleaner.clean(shortApp1Jpeg, "short.jpg").bytes.isNotEmpty())

        // PngCleaner keeps orientation from post-IDAT eXIf before IEND
        val ihdr = PngCleaner.chunk("IHDR", ByteArray(13).apply { this[3] = 1; this[7] = 1; this[8] = 8; this[9] = 2 })
        val idat = PngCleaner.chunk("IDAT", byteArrayOf(0x78, 0x9C.toByte(), 0x63, 0x00, 0x00, 0x00, 0x02, 0x00, 0x01))
        val exif = PngCleaner.chunk("eXIf", Tiff.orientationOnly(6))
        val iend = PngCleaner.chunk("IEND", byteArrayOf())
        val postIdatPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ihdr + idat + exif + iend
        val cleanedPng = PngCleaner.clean(postIdatPng, "test.png")
        assertTrue("orientation kept", "orientation" in cleanedPng.report.kept)
        assertTrue(String(cleanedPng.bytes, Charsets.ISO_8859_1).contains("eXIf"))

        // PdfCleaner handles unmodified /ObjStm (/Annot without T/M/CreationDate) without rewriting or throwing
        val objStmPlain = "10 0 << /Type /Annot /Contents (note) >>".toByteArray(Charsets.ISO_8859_1)
        val objDef = Deflater().apply { setInput(objStmPlain); finish() }
        val objComp = ByteArray(128).let { buf -> val n = objDef.deflate(buf); objDef.end(); buf.copyOf(n) }
        val objStmPdf = "%PDF-1.5\n1 0 obj\n<< /Type /ObjStm /N 1 /First 5 /Filter /FlateDecode /Length ${objComp.size} >>\nstream\n".toByteArray(Charsets.ISO_8859_1) +
            objComp + "\nendstream\nendobj\n%%EOF".toByteArray(Charsets.ISO_8859_1)
        assertTrue(PdfCleaner.clean(objStmPdf, "stm.pdf").bytes.isNotEmpty())

        // MetadataVerifier handles FlateDecode stream needing dictionary without hanging
        val dictDef = Deflater().apply {
            setDictionary("dict".toByteArray())
            setInput("<dc:creator>Ada</dc:creator>".toByteArray())
            finish()
        }
        val compressed = ByteArray(128).let { buf -> val n = dictDef.deflate(buf); dictDef.end(); buf.copyOf(n) }
        val pdfStr = "%PDF-1.4\n1 0 obj\n<< /Type /Metadata /Filter /FlateDecode /Length ${compressed.size} >>\nstream\n"
        val pdfBytes = pdfStr.toByteArray(Charsets.ISO_8859_1) + compressed + "\nendstream\nendobj\n%%EOF".toByteArray(Charsets.ISO_8859_1)
        val store = object : Store {
            override val size: Long = pdfBytes.size.toLong()
            override fun read(at: Long, into: ByteArray, off: Int, len: Int) { System.arraycopy(pdfBytes, at.toInt(), into, off, len) }
            override fun write(at: Long, from: ByteArray, off: Int, len: Int) = Unit
        }
        MetadataVerifier.residue(dev.flak.ai.domain.privacy.FileFormat.PDF, store)

        // Ingestor replace = true preserves old document when new file fails to parse
        val proj = Project(name = "Docs").also { dao.save(it) }
        dao.saveDocument(Document(projectId = proj.id, name = "notes.docx · 1", text = "Keep me safe", source = "notes.docx", chunk = 0))
        val err = runCatching { ingestor.ingest(proj.id, "notes.docx", "not a docx".toByteArray(), embed = false, replace = true) }.exceptionOrNull()
        assertNotNull(err)
        assertEquals(listOf("Keep me safe"), dao.documentsOf(proj.id).map { it.text })

        // Owners duplicateCharacter copies avatar:, preserves emoji avatars on duplicateCharacter/duplicateAgent, deleteAgent cleans AgentReference
        val avaDir = File(app.filesDir, "character-avatars").apply { mkdirs() }
        val ava = File(avaDir, "dup_${System.nanoTime()}.png").apply { writeBytes(byteArrayOf(7, 8, 9)) }
        val srcChar = Character(name = "Orig", avatar = "avatar:${ava.absolutePath}").also { characters.save(it) }
        val dupChar = owners.duplicateCharacter(srcChar.id, full = false)!!
        assertNotEquals(srcChar.avatar, dupChar.avatar)
        assertTrue(File(CharacterAvatarStore.path(dupChar.avatar)!!).exists())

        val emoChar = Character(name = "EmoC", avatar = "🌸").also { characters.save(it) }
        assertEquals("🌸", owners.duplicateCharacter(emoChar.id, full = false)!!.avatar)
        val emoAg = Agent(name = "EmoA", instruction = "h", avatar = "💻", model = "p|m").also { dao.save(it) }
        assertEquals("💻", owners.duplicateAgent(emoAg.id)!!.avatar)

        val ag = Agent(name = "Ag", instruction = "help", model = "p|m").also { dao.save(it) }
        val agRefFile = mediaFile("ag_ref_${System.nanoTime()}.txt")
        agentRefs.save(AgentReference(agentId = ag.id, path = agRefFile.absolutePath, mime = "text/plain", name = "a.txt", size = 4))
        owners.deleteAgent(ag.id, deleteChats = true)
        assertFalse("AgentReference file must be deleted on deleteAgent", agRefFile.exists())

        val projNormal = Conversation(title = "PNormal", type = ConversationType.PROJECT.name, ownerId = proj.id, projectId = proj.id, incognito = false).also { dao.save(it) }
        val projIncog = Conversation(title = "PIncog", type = ConversationType.PROJECT.name, ownerId = proj.id, projectId = proj.id, incognito = true).also { dao.save(it) }
        val projSrcFile = mediaFile("proj_src_${System.nanoTime()}.png")
        dao.save(Message(conversationId = projNormal.id, role = "assistant", text = "p", meta = JSONObject().put("sourceImagePath", "image/png|${projSrcFile.absolutePath}").toString()))
        dao.save(Usage(conversationId = projIncog.id, provider = "p", model = "m", raw = "{}", latencyMs = 10L, projectId = proj.id))
        val cloned = projects.duplicate(proj.id)
        val clonedTitles = dao.projectConversations(cloned.id).map { it.title }
        assertTrue("PNormal" in clonedTitles)
        assertFalse("incognito chat must not clone with project", "PIncog" in clonedTitles)

        val projZip = File(app.cacheDir, "proj_export_${System.nanoTime()}.zip")
        projects.export(proj.id, Uri.fromFile(projZip))
        ZipFile(projZip).use { z ->
            val json = JSONObject(z.getInputStream(z.getEntry("project.json")).bufferedReader().readText())
            assertEquals(LATEST_VERSION, json.getInt("schema"))
            val convIds = json.getJSONArray("conversations").let { arr -> (0 until arr.length()).map { arr.getJSONObject(it).getString("id") } }
            assertTrue(projNormal.id in convIds)
            assertFalse(projIncog.id in convIds)
            assertEquals("incognito project Usage must be excluded", 0, json.getJSONArray("usage").length())
            assertNotNull("mime|path sourceImagePath archived in project export", z.getEntry("media/${projSrcFile.name}"))
        }
    }

    /**
     * NET-01 (audit 9.5.0): OpenRouter's image models come from a list of their own. When only that list failed, the refresh stored
     * the catalog without them: the chosen generator was gone, no photo could be made, and the favourite mark was lost for good.
     */
    @Test fun aListThatFailedLeavesItsModelsOfTheCatalogAsTheyWere() = runBlocking {
        val provider = ProviderEntity(id = "or", name = "OpenRouter", baseUrl = TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        dao.save(provider)
        credentials.put(provider.id, "secret")
        var imagesDown = false
        var images = """{"data":[{"id":"seed/dream","name":"Seedream"},{"id":"old/image","name":"Old"}]}"""
        TestServer.handler = { request ->
            val path = request.path.orEmpty()
            when {
                path.contains("images/models") -> if (imagesDown) MockResponse().setResponseCode(503) else MockResponse().setBody(images)
                path.contains("embeddings/models") || path.contains("videos/models") || path.contains("output_modalities") -> MockResponse().setBody("""{"data":[]}""")
                path.endsWith("/models") -> MockResponse().setBody("""{"data":[{"id":"chat/model","name":"Chat"}]}""")
                else -> MockResponse().setBody("""{"data":{}}""")
            }
        }
        models.refresh(provider)
        assertEquals(setOf("chat/model", "seed/dream", "old/image"), dao.catalog("or").map { it.id }.toSet())
        dao.favorite("or", "seed/dream", true)

        imagesDown = true
        models.refresh(provider)
        assertEquals(setOf("chat/model", "seed/dream", "old/image"), dao.catalog("or").map { it.id }.toSet())
        assertTrue(dao.catalog("or").single { it.id == "seed/dream" }.favorite)

        // A list that did answer still removes what the provider no longer offers.
        imagesDown = false
        images = """{"data":[{"id":"seed/dream","name":"Seedream"}]}"""
        models.refresh(provider)
        assertEquals(setOf("chat/model", "seed/dream"), dao.catalog("or").map { it.id }.toSet())
    }

    /** DAT-07 (audit 9.5.0): a photo regenerated or deleted inside a temporary chat stayed on the phone, with its prompt, after the chat was closed. */
    @Test fun aClosedTemporaryChatLeavesNoPhotoItsMessagesNoLongerName() = runBlocking {
        val chat = Conversation(title = "Private", incognito = true).also { dao.save(it) }
        val ordinary = Conversation(title = "Ordinary").also { dao.save(it) }
        fun image(id: String, incognito: Boolean) = GeneratedImage(id = id, path = mediaFile("$id-${System.nanoTime()}.png").absolutePath, prompt = "private prompt", model = "m",
            metadata = JSONObject().apply { if (incognito) put("incognito", true) }.toString())
        val replaced = image("replaced", true).also { dao.save(it) }
        val shown = image("shown", true).also { dao.save(it) }
        val kept = image("kept", false).also { dao.save(it) }
        fun message(c: Conversation, i: GeneratedImage) = Message(conversationId = c.id, role = "assistant", text = "", images = JSONArray().put("image/png|${i.path}").toString())
        val first = message(chat, replaced).also { dao.save(it) }
        val second = message(chat, shown).also { dao.save(it) }
        val other = message(ordinary, kept).also { dao.save(it) }
        listOf(first to replaced, second to shown, other to kept).forEach { (m, i) ->
            visualDao.save(VisualSnapshot(conversationId = m.conversationId, messageId = m.id, intent = "GENERATE_IMAGE", images = JSONArray().put(i.id).toString()))
        }
        dao.delete(first)
        incognito.purge(chat.id)
        listOf(replaced, shown).forEach { assertFalse(it.id, File(it.path).exists()); assertNull(it.id, dao.image(it.id)) }
        assertTrue(File(kept.path).exists())
        assertNotNull(dao.image(kept.id))
    }
}
