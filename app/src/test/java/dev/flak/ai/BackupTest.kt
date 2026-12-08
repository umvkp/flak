package dev.flak.ai

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.Mention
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
import dev.flak.ai.domain.character.StateSnapshot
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
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var projects: ProjectRepository

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun setUp() = hilt.inject()

    /** The settings store outlives a test: a restored «photo module off» switched photos off for every test after this class. */
    @org.junit.After fun forgetRestoredSettings() = runBlocking {
        val mine = listOf("theme", "streaming", "contextLimit", "aboutUser", "modulePhoto", "exp.proactive.", "textModel", "imageModel", "appLockEnabled", "androidConfirm",
            "currentConversation", "searchBackend", "webResults", ImageRoutingMode.KEY, dev.flak.ai.domain.agent.AgentSchedules.KEY)
        prefs.removeWithPrefix(*mine.toTypedArray())
        Unit
    }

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
        characters.save(CharacterGoal(characterId = "c", goalKey = "k1", findings = "[{\"text\":\"works nights\",\"quote\":\"я в нічну\"},{\"text\":\"says he paid\",\"quote\":\"я скинув\",\"their_word\":true}]", progress = 0.4, cursors = "{\"old-chat\":\"old-message\"}"))
        val chats = listOf(Conversation.main(), Conversation.project("p"), Conversation.agent(dao.agent("a")!!), Conversation.character(characters.character("c")!!))
        chats.forEach { dao.save(it); dao.save(Message(conversationId = it.id, role = "user", text = "hi ${it.type}")) }
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "c", content = "likes tea", sourceConversationId = chats[3].id))
        // FACT-02: a claim keeps its level of confirmation through a backup.
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "c", content = "says he paid for her tickets", certainty = "CLAIMED", sourceConversationId = chats[3].id))
        // MEM-18: the user's mark is no message to re-identify.
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "c", content = "entered by hand", type = "EVENT", sourceMessageId = MemoryOrigin.ENTERED))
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
        // GOAL-02: her aim's progress goes with her; the read cursors named the old chats' messages and start again.
        characters.goal(newCharacter)!!.let { goal ->
            assertEquals("k1", goal.goalKey)
            assertEquals(0.4, goal.progress, 1e-9)
            assertTrue(goal.findings, goal.findings.contains("works nights"))
            assertEquals("their word stays their word (FACT-03)", listOf(false, true), dev.flak.ai.domain.character.GoalProgress.findings(goal.findings).map { it.theirWord })
            assertEquals("{}", goal.cursors)
        }
        assertEquals(mapOf("likes tea" to "CONFIRMED", "says he paid for her tickets" to "CLAIMED", "entered by hand" to "CONFIRMED"), memory.active("CHARACTER", newCharacter).associate { it.content to it.certainty })
        assertTrue("restored, it is still the user's", memory.active("CHARACTER", newCharacter).single { it.content == "entered by hand" }.enteredByUser())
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

    /**
     * Web learning (v24) and every per-owner generator choice survive a restore. The knowledge table
     * was missing from the backup, and video models, the chat's own generators and its reference
     * photos were copied unchanged, naming providers and photos that the restore re-identified.
     */
    @Test
    fun roundTripKeepsWebLearningAndRemapsEveryGeneratorAndReferenceChoice() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        dao.save(Project(id = "p", name = "P", videoModel = "or|vid/model-p"))
        characters.save(Character(id = "c", name = "Alice", videoModel = "or|vid/model-c", webLearning = true))
        characters.save(CharacterKnowledge(characterId = "c", topic = "Резиденція", content = "Екскурсії щодня до 17:00.", sourceUrl = "https://example.org/r", confidence = 0.9, retrievedAt = 1))
        val media = File(context.filesDir, "media/ref.png").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        characters.save(CharacterReference(id = "ref", characterId = "c", path = media.absolutePath, role = "PRIMARY"))
        val chat = Conversation.character(characters.character("c")!!).copy(
            chatConfig = ChatConfig(imageModel = "or|openai/gpt-image-2.5-flare", videoModel = "or|vid/model-chat", researchModel = "gone|x/y", references = listOf("ref")).toJson())
        dao.save(chat)
        dao.save(Message(conversationId = chat.id, role = "user", text = "hi"))

        val file = File(context.cacheDir, "backup-knowledge.zip")
        backup.export(Uri.fromFile(file))
        assertEquals(1, restore.restore(Uri.fromFile(file)))

        val provider = dao.providers().first().single { it.id != "or" }.id
        val restoredChat = dao.conversations().first().single { it.id != chat.id && it.kind == ConversationType.CHARACTER }
        val character = restoredChat.ownerId!!
        assertEquals(listOf("Екскурсії щодня до 17:00."), characters.knowledge(character).map { it.content })
        assertEquals("$provider|vid/model-c", characters.character(character)!!.videoModel)
        assertEquals("$provider|vid/model-p", dao.projects().first().single { it.id != "p" }.videoModel)
        val config = ChatConfig.of(restoredChat)
        assertEquals("$provider|openai/gpt-image-2.5-flare", config.imageModel)
        assertEquals("$provider|vid/model-chat", config.videoModel)
        assertNull("a choice naming a provider that is not in the archive falls back to the default", config.researchModel)
        val newReference = characters.references(character).single().id
        assertEquals(listOf(newReference), config.references)
    }

    /** FlaK 3.0 E5/E10: a restore gives rows new ids; the chat's voice choice and the mentions in messages follow them. */
    @Test
    fun roundTripRemapsTheSpeechChoiceAndMentionedAgentsAndCharacters() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        dao.save(Agent(id = "a", name = "Дослідник", instruction = "Шукай джерела."))
        characters.save(Character(id = "c", name = "Character 2"))
        val chat = Conversation(id = "chat", title = "Звичайний", chatConfig = ChatConfig(speechModel = "or|openai/gpt-4o-mini-tts", speechVoice = "alloy").toJson())
        dao.save(chat)
        dao.save(Message(conversationId = chat.id, role = "user", text = "@Дослідник знайди", created = 1,
            meta = JSONObject().put(Mention.KEY, Mention(Mention.AGENT, "a", "Дослідник").toJson()).toString()))
        dao.save(Message(conversationId = chat.id, role = "assistant", text = "Знайшов.", status = "Done", created = 2,
            meta = JSONObject().put(dev.flak.ai.domain.AS_AGENT_META, JSONObject().put("id", "a").put("name", "Дослідник")).toString()))
        dao.save(Message(conversationId = chat.id, role = "user", text = "@Character 2 привіт", created = 3,
            meta = JSONObject().put(Mention.KEY, Mention(Mention.CHARACTER, "c", "Character 2").toJson()).toString()))

        val file = File(context.cacheDir, "backup-mentions.zip")
        backup.export(Uri.fromFile(file))
        restore.restore(Uri.fromFile(file))

        val provider = dao.providers().first().single { it.id != "or" }.id
        val agent = dao.agents().first().single { it.id != "a" }.id
        val character = characters.characters().first().single { it.id != "c" }.id
        val restored = dao.conversations().first().single { it.id != chat.id && it.title == "Звичайний" }
        val config = ChatConfig.of(restored)
        assertEquals("$provider|openai/gpt-4o-mini-tts", config.speechModel)
        assertEquals("alloy", config.speechVoice)
        val history = dao.history(restored.id)
        assertEquals(agent, Mention.of(history[0].meta)!!.id)
        assertEquals(agent, JSONObject(history[1].meta).getJSONObject(dev.flak.ai.domain.AS_AGENT_META).getString("id"))
        assertEquals(character, Mention.of(history[2].meta)!!.id)
    }

    /**
     * Ids nested in stored JSON follow their rows. Restored next to the originals, a stale id named the
     * ORIGINAL row: a retry went to the chat's current generator instead of the failed one, «Запропонувати
     * альтернативу» found no request, the character's own photo was not its own, and an open photo
     * proposal was dropped.
     */
    @Test
    fun roundTripRemapsIdsNestedInMessageImageAndVisualMetadata() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        characters.save(Character(id = "c", name = "Alice"))
        val media = File(context.filesDir, "media/nested-ref.png").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        characters.save(CharacterReference(id = "ref", characterId = "c", path = media.absolutePath, role = "PRIMARY"))
        val chat = Conversation.character(characters.character("c")!!).copy(id = "chat")
        dao.save(chat)
        val user = Message(id = "u", conversationId = chat.id, role = "user", text = "сфоткайся", created = 1)
        val trace = JSONObject().put("primaryReferenceId", "ref").put("referenceIds", JSONArray().put("ref").put("attached")).put("providerId", "or")
        val failed = Message(id = "f", conversationId = chat.id, role = "assistant", text = "", status = "Failed", created = 2,
            meta = JSONObject().put("imageFailure", JSONObject().put("userMessageId", "u").put("imageProviderId", "or").put("imageModel", "openai/gpt-image-2.5-flare")
                .put("request", JSONObject().put("providerPayload", JSONObject().put("providerId", "or").put("modelId", "openai/gpt-image-2.5-flare")))
                .put("trace", trace)).toString())
        val photoFile = File(context.filesDir, "media/nested-photo.png").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val photo = Message(id = "p", conversationId = chat.id, role = "assistant", text = "", status = "Completed", created = 3,
            images = JSONArray().put("image/png|${photoFile.absolutePath}").toString(),
            meta = JSONObject().put("visual", JSONObject().put("characterId", "c").put("conversationId", "chat").put("messageId", "p")
                .put("canonicalReferenceIds", JSONArray().put("ref")).put("previousShotId", "img")).toString())
        listOf(user, failed, photo).forEach { dao.save(it) }
        dao.save(GeneratedImage(id = "img", path = photoFile.absolutePath, prompt = "p", model = "m", providerId = "or",
            metadata = JSONObject().put("turnId", "p").put("characterId", "c").toString(), references = JSONArray().put("ref").put("attached").toString()))
        visual.save(VisualState(conversationId = chat.id, characterId = "c",
            pendingProposal = JSONObject().put("kind", "PHOTO_OFFER").put("afterUserMessageId", "u").put("failedMessageId", "f").toString()))
        dao.save(Research(id = "r", question = "q", providerId = "or", model = "x",
            config = JSONObject().put("plannerModel", "or|anthropic/claude-opus-5.5").put("fallbackModel", "gone|y").toString()))

        val file = File(context.cacheDir, "backup-nested.zip")
        backup.export(Uri.fromFile(file))
        restore.restore(Uri.fromFile(file))

        val provider = dao.providers().first().single { it.id != "or" }.id
        val character = characters.characters().first().single { it.id != "c" }.id
        val reference = characters.references(character).single().id
        val restored = dao.conversations().first().single { it.id != chat.id && it.kind == ConversationType.CHARACTER }
        val history = dao.history(restored.id)
        val (u, f, p) = Triple(history[0], history[1], history[2])
        val failure = JSONObject(f.meta).getJSONObject("imageFailure")
        assertEquals(u.id, failure.getString("userMessageId"))
        assertEquals(provider, failure.getString("imageProviderId"))
        assertEquals(provider, failure.getJSONObject("request").getJSONObject("providerPayload").getString("providerId"))
        assertEquals(reference, failure.getJSONObject("trace").getString("primaryReferenceId"))
        assertEquals(listOf(reference, "attached"), failure.getJSONObject("trace").getJSONArray("referenceIds").let { a -> (0 until a.length()).map(a::getString) })
        val evidence = JSONObject(p.meta).getJSONObject("visual")
        assertEquals(character, evidence.getString("characterId"))
        assertEquals(restored.id, evidence.getString("conversationId"))
        assertEquals(p.id, evidence.getString("messageId"))
        assertEquals(reference, evidence.getJSONArray("canonicalReferenceIds").getString(0))
        val image = dao.images().first().single { it.id != "img" }
        assertEquals(image.id, evidence.getString("previousShotId"))
        assertEquals(p.id, JSONObject(image.metadata).getString("turnId"))
        assertEquals(character, JSONObject(image.metadata).getString("characterId"))
        assertEquals(listOf(reference, "attached"), JSONArray(image.references).let { a -> (0 until a.length()).map(a::getString) })
        val proposal = JSONObject(visual.state(restored.id)!!.pendingProposal)
        assertEquals(u.id, proposal.getString("afterUserMessageId"))
        assertEquals(f.id, proposal.getString("failedMessageId"))
        val config = JSONObject(dao.research().first().single { it.id != "r" }.config)
        assertEquals("$provider|anthropic/claude-opus-5.5", config.getString("plannerModel"))
        assertEquals("a role model naming a provider that is not in the archive falls back to the research's own", "", config.getString("fallbackModel"))
    }

    /**
     * A position, the scene's focus and the chat the mood was read from name their chat: restored, they name the restored chat
     * (before, every position vanished; a stale readChat sent the mood next to the turns it was read from, the rc.7 loop).
     */
    @Test
    fun restoreRemapsTheChatOfEachPositionAndOfTheFocus() = runBlocking {
        val ch = Character(id = "state-owner", name = "Character 3", instructions = "")
        characters.save(ch)
        val chat = Conversation.character(ch).copy(id = "scene-chat")
        dao.save(chat)
        dao.save(Message(id = "s1", conversationId = chat.id, role = "user", text = "привіт", created = 1))
        val state = JSONObject().put("mood", "calm").put("focusChat", chat.id).put("readChat", chat.id).put("readAt", 1L)
            .put("stances", JSONArray()
                .put(JSONObject().put("kind", "DESIRE").put("topic", "в цьому чаті").put("position", "x").put("conversationId", chat.id))
                .put(JSONObject().put("kind", "OPINION").put("topic", "своя").put("position", "y").put("conversationId", ""))
                .put(JSONObject().put("kind", "DESIRE").put("topic", "з видаленого чату").put("position", "z").put("conversationId", "deleted-chat")))
        characters.save(CharacterState(ch.id, state = state.toString()))
        val file = File(context.cacheDir, "backup-state.zip")
        backup.export(Uri.fromFile(file))
        restore.restore(Uri.fromFile(file))
        val restoredCharacter = characters.characters().first().single { it.name == "Character 3" && it.id != ch.id }
        val restoredChat = dao.conversations().first().single { it.ownerId == restoredCharacter.id }
        val snap = StateSnapshot.parse(characters.state(restoredCharacter.id)!!.state)
        assertEquals(restoredChat.id, snap.focusChat)
        assertEquals("the mood is read from the restored chat", restoredChat.id, snap.readChat)
        assertEquals(restoredChat.id, snap.stances.single { it.topic == "в цьому чаті" }.conversationId)
        assertEquals("the character's own stays its own", "", snap.stances.single { it.topic == "своя" }.conversationId)
        assertEquals("a chat not in the archive is not made the character's own", "deleted-chat", snap.stances.single { it.topic == "з видаленого чату" }.conversationId)
    }

    @Test
    fun roundTripPreservesLibraryAgentFilesAndResearchOwnership() = runBlocking {
        val agent = Agent(id = "backup-agent", name = "Agent", instruction = "", model = "")
        dao.save(agent)
        val chat = Conversation.agent(agent)
        dao.save(chat)
        val document = File(context.filesDir, "media/agent-context.txt").apply {
            parentFile!!.mkdirs(); writeText("Agent context survives restore")
        }
        val photo = File(context.filesDir, "media/library-photo.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        db.agentReferences().save(AgentReference(id = "agent-file", agentId = agent.id, path = document.path, name = "context.txt", docRole = "INSTRUCTIONS"))
        dao.save(LibraryItem(id = "library-photo", path = photo.path, mime = "image/png", kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED, conversationId = chat.id))
        dao.save(Research(id = "agent-research", question = "Question", providerId = "", model = "", agentId = agent.id, conversationId = chat.id))
        val archive = File(context.cacheDir, "files-roundtrip.zip")
        backup.export(Uri.fromFile(archive))
        restore.restore(Uri.fromFile(archive))
        val restoredChat = dao.conversations().first().single { it.id != chat.id }
        val restoredAgent = restoredChat.ownerId!!
        val reference = db.agentReferences().references(restoredAgent).single()
        assertNotEquals("agent-file", reference.id)
        assertNotEquals(document.path, reference.path)
        assertEquals(document.readText(), File(reference.path).readText())
        assertEquals("INSTRUCTIONS", reference.docRole)
        val item = dao.libraryItems().first().single { it.id != "library-photo" }
        assertEquals(restoredChat.id, item.conversationId)
        assertNotEquals(photo.path, item.path)
        assertArrayEquals(photo.readBytes(), File(item.path).readBytes())
        db.openHelper.readableDatabase.query("SELECT agentId, conversationId FROM Research WHERE id != 'agent-research'").use {
            assertTrue(it.moveToFirst())
            assertEquals(restoredAgent, it.getString(0))
            assertEquals(restoredChat.id, it.getString(1))
        }
    }

    @Test
    fun restoredMessageDocumentsUseRestoredFilesAfterOriginalsAreRemoved() = runBlocking {
        val chat = Conversation(title = "Document chat")
        dao.save(chat)
        val document = File(context.filesDir, "media/message-document.txt").apply {
            parentFile!!.mkdirs(); writeText("The document body")
        }
        val meta = JSONObject().put("files", JSONArray().put(JSONObject().put("name", "notes.txt").put("path", document.path).put("mime", "text/plain")))
        dao.save(Message(conversationId = chat.id, role = "user", text = "Read this", meta = meta.toString()))
        val archive = File(context.cacheDir, "message-documents.zip")
        backup.export(Uri.fromFile(archive))
        restore.restore(Uri.fromFile(archive))
        document.delete()
        val restored = dao.conversations().first().single { it.id != chat.id }
        val path = JSONObject(dao.history(restored.id).single().meta).getJSONArray("files").getJSONObject(0).getString("path")
        assertNotEquals(document.path, path)
        assertEquals("The document body", File(path).readText())
    }

    @Test
    fun originalOfficeFilesInMessagesAndDraftsSurviveRestoreWithoutALibraryRow() = runBlocking {
        val chat = Conversation(title = "Original documents")
        dao.save(chat)
        fun media(name: String) = File(context.filesDir, "media/$name").apply { parentFile!!.mkdirs(); writeText(name) }
        val text = media("extracted.txt")
        val original = media("original.docx")
        val draftOriginal = media("draft.xlsx")
        val draft = JSONArray().put(JSONObject().put("name", "draft.xlsx").put("value", "text/plain|${text.path}").put("originalPath", draftOriginal.path))
        dao.draftAttachments(chat.id, draft.toString())
        dao.save(Message(conversationId = chat.id, role = "user", text = "read",
            meta = JSONObject().put("files", JSONArray().put(JSONObject().put("name", "original.docx").put("path", text.path).put("originalPath", original.path))).toString()))
        val archive = File(context.cacheDir, "original-documents.zip")
        backup.export(Uri.fromFile(archive))
        ZipFile(archive).use { z -> listOf(text, original, draftOriginal).forEach { assertNotNull(it.name, z.getEntry("media/${it.name}")) } }
        restore.restore(Uri.fromFile(archive))
        listOf(text, original, draftOriginal).forEach { it.delete() }
        val restored = dao.conversations().first().single { it.id != chat.id }
        val file = JSONObject(dao.history(restored.id).single().meta).getJSONArray("files").getJSONObject(0)
        assertEquals("extracted.txt", File(file.getString("path")).readText())
        assertEquals("original.docx", File(file.getString("originalPath")).readText())
        assertEquals("draft.xlsx", File(JSONArray(restored.draftAttachments).getJSONObject(0).getString("originalPath")).readText())
    }

    @Test
    fun backupContainsOnlyMediaReferencedByExportedRows() = runBlocking {
        val normal = Conversation(title = "Normal")
        val temporary = Conversation(title = "Private", incognito = true)
        dao.save(normal)
        dao.save(temporary)
        fun media(name: String) = File(context.filesDir, "media/$name").apply { parentFile!!.mkdirs(); writeText(name) }
        val normalFile = media("normal-${System.nanoTime()}.txt")
        val normalDraft = media("normal-draft-${System.nanoTime()}.txt")
        val privateFile = media("private-${System.nanoTime()}.txt")
        val privateDraft = media("private-draft-${System.nanoTime()}.txt")
        val orphan = media("orphan-${System.nanoTime()}.txt")
        fun draft(file: File) = JSONArray().put(JSONObject().put("name", file.name).put("value", "text/plain|${file.path}")).toString()
        dao.draftAttachments(normal.id, draft(normalDraft))
        dao.draftAttachments(temporary.id, draft(privateDraft))
        dao.save(LibraryItem(path = normalFile.path, mime = "text/plain", kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, conversationId = normal.id))
        dao.save(LibraryItem(path = privateFile.path, mime = "text/plain", kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, conversationId = temporary.id))
        val archive = File(context.cacheDir, "private-media.zip")
        backup.export(Uri.fromFile(archive))
        ZipFile(archive).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertTrue(names.contains("media/${normalFile.name}"))
            assertTrue(names.contains("media/${normalDraft.name}"))
            assertFalse(names.contains("media/${privateFile.name}"))
            assertFalse(names.contains("media/${privateDraft.name}"))
            assertFalse(names.contains("media/${orphan.name}"))
            val data = JSONObject(zip.getInputStream(zip.getEntry("data.json")).bufferedReader().readText())
            assertEquals(1, data.getJSONArray("LibraryItem").length())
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

    private fun mediaFile(name: String, text: String = name) = File(context.filesDir, "media/$name").apply { parentFile!!.mkdirs(); writeText(text) }

    /**
     * DAT-01 (audit 9.5.0): a photo, a document or a video deleted in the Library leaves its message behind. The export passed and
     * the restore then refused the whole archive, so nothing at all came back.
     */
    @Test
    fun aDeletedFileCostsOnlyItsOwnLinkWhenABackupIsRestored() = runBlocking {
        characters.save(Character(id = "c", name = "Alice"))
        val chat = Conversation.character(characters.character("c")!!)
        dao.save(chat)
        val kept = mediaFile("kept.png")
        val gone = mediaFile("gone.png")
        val text = mediaFile("doc.txt")
        val original = mediaFile("doc.docx")
        val lostText = mediaFile("lost.txt")
        val voice = mediaFile("voice.wav")
        val clip = mediaFile("clip.mp4")
        dao.save(Message(conversationId = chat.id, role = "user", text = "words stay",
            images = JSONArray(listOf("image/png|${gone.path}", "image/png|${kept.path}")).toString(),
            audio = JSONObject().put("path", voice.path).toString(),
            meta = JSONObject()
                .put("files", JSONArray()
                    .put(JSONObject().put("name", "doc.docx").put("path", text.path).put("originalPath", original.path))
                    .put(JSONObject().put("name", "lost.txt").put("path", lostText.path)))
                .put("videos", JSONArray().put(JSONObject().put("path", clip.path))).toString()))
        dao.draftAttachments(chat.id, JSONArray()
            .put(JSONObject().put("name", "gone.png").put("value", "image/png|${gone.path}"))
            .put(JSONObject().put("name", "kept.png").put("value", "image/png|${kept.path}")).toString())
        dao.save(GeneratedImage(id = "g", path = gone.path, prompt = "p", model = "m", metadata = "{}"))
        characters.save(CharacterPhoto(imageId = "g", characterId = "c", photoType = "SELFIE", conversationId = chat.id))
        dao.save(LibraryItem(path = clip.path, mime = "video/mp4", kind = LibraryKind.VIDEO, source = LibrarySource.GENERATED, conversationId = chat.id))
        listOf(gone, original, lostText, voice, clip).forEach { assertTrue(it.delete()) }

        val archive = File(context.cacheDir, "deleted-media.zip")
        backup.export(Uri.fromFile(archive))
        assertEquals("the user is told how many files are gone", BackupRestore.Restored(chats = 1, missingFiles = 5), restore.restoreAll(Uri.fromFile(archive)))

        val restored = dao.conversations().first().single { it.id != chat.id }
        val message = dao.history(restored.id).single()
        assertEquals("words stay", message.text)
        val images = JSONArray(message.images)
        assertEquals(1, images.length())
        assertEquals("kept.png", File(images.getString(0).substringAfter('|')).readText())
        assertEquals("", JSONObject(message.audio).optString("path"))
        val files = JSONObject(message.meta).getJSONArray("files")
        assertEquals("only the document whose text is there", 1, files.length())
        assertEquals("doc.txt", File(files.getJSONObject(0).getString("path")).readText())
        assertFalse("its deleted original is not named", files.getJSONObject(0).has("originalPath"))
        assertEquals(0, JSONObject(message.meta).getJSONArray("videos").length())
        assertEquals(1, JSONArray(restored.draftAttachments).length())
        // Rows that are nothing but a file go with it: the deleted ones were not added a second time.
        assertEquals(1, count("GeneratedImage"))
        assertEquals(1, count("CharacterPhoto"))
        assertEquals(1, count("LibraryItem"))
    }

    /** DAT-02: FlaK itself accepts a 100 MB attachment and makes larger videos; the restore refused any file over 64 MB. */
    @Test
    fun aFileLargerThanSixtyFourMegabytesIsRestored() = runBlocking {
        val chat = Conversation(title = "Large")
        dao.save(chat)
        val size = 65L * 1024 * 1024
        val large = File(context.filesDir, "media/large.bin").apply { parentFile!!.mkdirs(); java.io.RandomAccessFile(this, "rw").use { it.setLength(size) } }
        dao.save(LibraryItem(path = large.path, mime = "application/octet-stream", kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, conversationId = chat.id))
        val archive = File(context.cacheDir, "large.zip")
        backup.export(Uri.fromFile(archive))
        assertEquals(1, restore.restore(Uri.fromFile(archive)))
        val copy = dao.libraryItems().first().single { it.path != large.path }
        assertEquals(size, File(copy.path).length())
        File(copy.path).delete(); large.delete(); archive.delete()
        Unit
    }

    /** DAT-05: «notes.txt (1)» is stored with the extension «txt (1)», and an agent's files keep their Ukrainian names. */
    @Test
    fun mediaNamesWithSpacesBracketsAndCyrillicAreRestored() = runBlocking {
        val chat = Conversation(title = "Names")
        dao.save(chat)
        val names = listOf("a.txt (1)", "x-Договір.pdf", "звіт..docx")
        names.forEach { dao.save(LibraryItem(path = mediaFile(it).path, mime = "text/plain", kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, displayName = it, conversationId = chat.id)) }
        val originals = dao.libraryItems().first().map { it.path }.toSet()
        val archive = File(context.cacheDir, "names.zip")
        backup.export(Uri.fromFile(archive))
        assertEquals(1, restore.restore(Uri.fromFile(archive)))
        val copies = dao.libraryItems().first().filter { it.path !in originals }
        assertEquals(names.toSet(), copies.map { File(it.path).readText() }.toSet())
        copies.forEach { assertTrue(it.path, File(it.path).name.matches(Regex("[A-Za-z0-9._-]+"))) }
    }

    @Test
    fun anArchiveNameThatLeavesTheMediaFolderIsStillRefused() = runBlocking {
        val before = count("Conversation")
        listOf("media/../evil", "media/..", "media/a/b", "media/a\\b", "other/x").forEach { name ->
            val archive = File(context.cacheDir, "evil.zip")
            ZipOutputStream(archive.outputStream()).use { z ->
                z.putNextEntry(ZipEntry("data.json")); z.write("{}".toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry(name)); z.write(1); z.closeEntry()
            }
            assertThrows(name, IllegalArgumentException::class.java) { runBlocking { restore.restore(Uri.fromFile(archive)) } }
        }
        assertEquals(before, count("Conversation"))
    }

    /** The same deleted photo stopped the export of its project. */
    @Test
    fun aProjectWithADeletedPhotoIsStillExported() = runBlocking {
        dao.save(Project(id = "p", name = "P"))
        val chat = Conversation.project("p")
        dao.save(chat)
        val kept = mediaFile("project-kept.png")
        val gone = File(context.filesDir, "media/project-gone.png")
        dao.save(Message(conversationId = chat.id, role = "user", text = "hi", images = JSONArray(listOf("image/png|${gone.path}", "image/png|${kept.path}")).toString()))
        val archive = File(context.cacheDir, "project.zip")
        projects.export("p", Uri.fromFile(archive))
        val data = ZipFile(archive).use { z -> JSONObject(z.getInputStream(z.getEntry("project.json")).bufferedReader().readText()) }
        val images = JSONArray(data.getJSONArray("messages").getJSONObject(0).getString("images"))
        assertEquals(listOf("image/png|media/project-kept.png"), (0 until images.length()).map { images.getString(it) })
    }

    /**
     * DAT-06 (audit 9.5.0): the screen promises «налаштування» in a backup, and the restore threw them all away. The owner,
     * 2026-12-08: the settings and the agents' schedules come back, the model choices do not.
     */
    @Test
    fun settingsAndAgentSchedulesComeBackOnANewPhoneWithoutModelChoices() = runBlocking {
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        Fixtures.seedProvider(dao, prefs)
        dao.save(Agent(id = "a", name = "A", instruction = "x", tools = ""))
        characters.save(Character(id = "c", name = "Alice"))
        val stored = mapOf(
            "theme" to "Dark", "streaming" to "false", "contextLimit" to "25", "aboutUser" to "Мене звати Олег", "modulePhoto" to "false",
            "exp.proactive.enabled" to "true", "exp.proactive.characters" to "[\"c\",\"deleted\"]",
            "textModel" to "or|x", "imageModel" to "or|y", "appLockEnabled" to "true", "androidConfirm" to "sensitive", "currentConversation" to "old",
            "searchBackend" to "brave", "webResults" to "9",
        )
        stored.forEach { (k, v) -> prefs.set(k, v) }
        fun task(id: String, at: Long, repeat: dev.flak.ai.domain.agent.TaskRepeat, agent: String = "a") =
            dev.flak.ai.domain.agent.AgentSchedule(id = id, agentId = agent, instruction = id, at = at, repeat = repeat, conversationId = "old-chat")
        listOf(
            task("daily", now - 10 * day - 3_600_000L, dev.flak.ai.domain.agent.TaskRepeat.DAILY),
            task("later", now + day, dev.flak.ai.domain.agent.TaskRepeat.NONE),
            task("missed long ago", now - day, dev.flak.ai.domain.agent.TaskRepeat.NONE),
            task("of a deleted agent", now + day, dev.flak.ai.domain.agent.TaskRepeat.DAILY, agent = "gone"),
        ).forEach { dev.flak.ai.domain.agent.AgentSchedules.save(prefs, it) }
        val archive = File(context.cacheDir, "settings.zip")
        backup.export(Uri.fromFile(archive))

        // A new phone, where the user has already chosen how many web results to read.
        (stored.keys + dev.flak.ai.domain.agent.AgentSchedules.KEY).forEach { prefs.removeWithPrefix(it) }
        prefs.set("webResults", "3")
        restore.restore(Uri.fromFile(archive))

        val values = prefs.values.first()
        listOf("theme", "streaming", "contextLimit", "aboutUser", "modulePhoto", "exp.proactive.enabled", "searchBackend").forEach { assertEquals(it, stored[it], values[it]) }
        assertEquals("what the user chose on this phone stays", "3", values["webResults"])
        listOf("textModel", "imageModel", "appLockEnabled", "androidConfirm", "currentConversation").forEach { assertTrue("$it is not carried over", values[it].isNullOrBlank()) }
        val character = characters.characters().first().single { it.id != "c" }.id
        assertEquals(setOf(character), dev.flak.ai.domain.proactive.ProactiveSettings.of(values).characters)

        val agent = dao.agents().first().single { it.id != "a" }.id
        val schedules = dev.flak.ai.domain.agent.AgentSchedules.all(prefs)
        assertEquals(setOf("daily", "later"), schedules.map { it.instruction }.toSet())
        assertEquals(setOf(agent), schedules.map { it.agentId }.toSet())
        schedules.forEach { s ->
            assertTrue("${s.instruction} never runs at once", s.next()!! > System.currentTimeMillis())
            assertEquals("the chat of its runs is a new one", "", s.conversationId)
        }

        // A second import does not double the paid runs.
        restore.restore(Uri.fromFile(archive))
        assertEquals(2, dev.flak.ai.domain.agent.AgentSchedules.all(prefs).size)
    }
}
