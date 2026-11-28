package dev.flak.ai

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.flak.ai.data.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Real schema migrations (exported Room schemas), executed on the JVM with Robolectric. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class MigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), LumaDatabase::class.java)

    @Test fun migrateFrom19PreservesHistoryAndAddsVideoAndWebSearch() {
        helper.createDatabase("m19rc6", 19).apply {
            execSQL("INSERT INTO Conversation(id,title,type,ownerId,projectId,pinned,draft,draftAttachments,updated) VALUES('c','Preserve','MAIN',NULL,NULL,0,'draft','[]',1)")
            execSQL("INSERT INTO Message(id,conversationId,role,text,images,status,diagnostics,created,model,provider,meta,feedback) VALUES('m','c','user','keep me','[]','Completed','',2,'','','{}','')")
            close()
        }
        val db = helper.runMigrationsAndValidate("m19rc6", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT text FROM Message WHERE id='m'").use { assertTrue(it.moveToFirst()); assertEquals("keep me", it.getString(0)) }
        db.query("PRAGMA table_info(Character)").use { cursor ->
            val columns = buildSet { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name"))) }
            assertTrue(columns.containsAll(listOf("videoModel", "webSearch")))
        }
    }

    @Test fun migrateFrom21KeepsCharactersAndGivesThemDefaultVideoSettings() {
        helper.createDatabase("m21video", 21).apply {
            execSQL("INSERT INTO `Character`(id,name,avatar,description,projectId,instructions,instructionSections,instructionMode,instructionVersion,instructionsUpdated,canon,profile,textModel,imageModel,videoModel,webSearch,memoryMode,relationshipEnabled,autonomy,autonomyConfig,photoAutonomy,photoConfig,voiceConfig,voiceEnabled,autonomousVoice,photoQuality,naturalPhoto,visualIdentity,quality,fictionMode,created,updated) VALUES('old','Стара','','',NULL,'','{}','',0,0,'','{}','','','or|alibaba/wan-3.0',1,'',1,'','{}','','{}','{}',0,0,'',1,'{}','{}','',0,0)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m21video", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT name, videoModel, videoConfig FROM `Character` WHERE id='old'").use {
            assertTrue(it.moveToFirst())
            assertEquals("Стара", it.getString(0))
            assertEquals("or|alibaba/wan-3.0", it.getString(1))
            assertEquals("{}", it.getString(2))
        }
        val settings = dev.flak.ai.domain.character.CharacterVideoSettings.parse("{}")
        assertTrue("video stays available on request", settings.enabled)
        assertFalse("and never starts on its own", settings.autonomous)
    }

    @Test fun migrateFrom22KeepsCharactersWithAssistantModeOff() {
        helper.createDatabase("m22assistant", 22).apply {
            execSQL("INSERT INTO `Character`(id,name,avatar,description,projectId,instructions,instructionSections,instructionMode,instructionVersion,instructionsUpdated,canon,profile,textModel,imageModel,videoModel,videoConfig,webSearch,memoryMode,relationshipEnabled,autonomy,autonomyConfig,photoAutonomy,photoConfig,voiceConfig,voiceEnabled,autonomousVoice,photoQuality,naturalPhoto,visualIdentity,quality,fictionMode,created,updated) VALUES('old','Стара','','',NULL,'','{}','',0,0,'','{}','','','','{}',1,'',1,'','{}','','{}','{}',0,0,'',1,'{}','{}','',0,0)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m22assistant", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT name, webSearch, assistantMode FROM `Character` WHERE id='old'").use {
            assertTrue(it.moveToFirst())
            assertEquals("Стара", it.getString(0))
            assertEquals("web access is untouched", 1, it.getInt(1))
            assertEquals("existing characters keep the classic behaviour", 0, it.getInt(2))
        }
    }

    @Test fun migrateFrom23AddsWebLearningOffAndAnEmptyKnowledgeTable() {
        helper.createDatabase("m23learning", 23).apply {
            execSQL("INSERT INTO `Character`(id,name,avatar,description,projectId,instructions,instructionSections,instructionMode,instructionVersion,instructionsUpdated,canon,profile,textModel,imageModel,videoModel,videoConfig,webSearch,assistantMode,memoryMode,relationshipEnabled,autonomy,autonomyConfig,photoAutonomy,photoConfig,voiceConfig,voiceEnabled,autonomousVoice,photoQuality,naturalPhoto,visualIdentity,quality,fictionMode,created,updated) VALUES('old','Стара','','',NULL,'','{}','',0,0,'','{}','','','','{}',1,1,'',1,'','{}','','{}','{}',0,0,'',1,'{}','{}','',0,0)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m23learning", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT assistantMode, webLearning FROM `Character` WHERE id='old'").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
            assertEquals("learning stays off until the user enables it", 0, it.getInt(1))
        }
        db.query("SELECT COUNT(*) FROM CharacterKnowledge").use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
    }

    @Test fun migrateFrom24KeepsCharactersWithAdultWordsOff() {
        helper.createDatabase("m24adult", 24).apply {
            execSQL("INSERT INTO `Character`(id,name,avatar,description,projectId,instructions,instructionSections,instructionMode,instructionVersion,instructionsUpdated,canon,profile,textModel,imageModel,videoModel,videoConfig,webSearch,assistantMode,webLearning,memoryMode,relationshipEnabled,autonomy,autonomyConfig,photoAutonomy,photoConfig,voiceConfig,voiceEnabled,autonomousVoice,photoQuality,naturalPhoto,visualIdentity,quality,fictionMode,created,updated) VALUES('old','Стара','','',NULL,'','{}','',0,0,'','{}','','','','{}',1,1,1,'',1,'','{}','','{}','{}',0,0,'',1,'{}','{}','',0,0)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m24adult", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT webLearning, adultWords FROM `Character` WHERE id='old'").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
            assertEquals("existing characters start with Adult Words off", 0, it.getInt(1))
        }
    }

    /** v27: a character's own reasoning default starts empty (inherit), so nothing changes until the user sets one. */
    @Test fun migrateFrom26KeepsCharactersAndInheritsReasoning() {
        helper.createDatabase("m26reasoning", 26).apply {
            execSQL("INSERT INTO `Character`(id,name,avatar,description,projectId,instructions,instructionSections,instructionMode,instructionVersion,instructionsUpdated,canon,profile,textModel,imageModel,videoModel,videoConfig,webSearch,assistantMode,webLearning,adultWords,memoryMode,relationshipEnabled,autonomy,autonomyConfig,photoAutonomy,photoConfig,voiceConfig,voiceEnabled,autonomousVoice,photoQuality,naturalPhoto,visualIdentity,quality,fictionMode,created,updated) VALUES('old','Character 2','','',NULL,'Ти — Character 2','{}','simple',1,0,'','{}','or|fireworks/ember-1','','','{}',1,0,0,0,'',1,'','{}','','{}','{}',0,0,'',1,'{}','{}','realistic',0,0)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m26reasoning", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT instructions, textModel, textReasoning FROM `Character` WHERE id='old'").use {
            assertTrue(it.moveToFirst())
            assertEquals("Ти — Character 2", it.getString(0))
            assertEquals("or|fireworks/ember-1", it.getString(1))
            assertEquals("", it.getString(2))
        }
    }

    /** v29 (GOAL-02): an empty table of a hidden aim's progress; a character keeps everything, and its row goes with it. */
    @Test fun migrateFrom28AddsAnEmptyGoalTableThatGoesWithItsCharacter() {
        helper.createDatabase("m28goal", 28).apply {
            execSQL("INSERT INTO `Character`(id,name,avatar,description,projectId,instructions,instructionSections,instructionMode,instructionVersion,instructionsUpdated,canon,profile,textModel,textReasoning,imageModel,videoModel,videoConfig,webSearch,assistantMode,webLearning,adultWords,memoryMode,relationshipEnabled,autonomy,autonomyConfig,photoAutonomy,photoConfig,voiceConfig,voiceEnabled,autonomousVoice,photoQuality,naturalPhoto,visualIdentity,quality,fictionMode,created,updated) VALUES('old','Персонаж 1','','',NULL,'Ти — Персонаж 1','{}','simple',1,0,'','{\"identity\":\"x\"}','','','','','{}',1,0,0,0,'',1,'','{}','','{}','{}',0,0,'',1,'{}','{}','realistic',0,0)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m28goal", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT instructions, profile FROM `Character` WHERE id='old'").use {
            assertTrue(it.moveToFirst())
            assertEquals("Ти — Персонаж 1", it.getString(0))
            assertEquals("{\"identity\":\"x\"}", it.getString(1))
        }
        db.query("SELECT COUNT(*) FROM CharacterGoal").use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
        db.execSQL("INSERT INTO CharacterGoal(characterId,goalKey,plan,findings,nextStep,conclusion,progress,achieved,pace,legendKey,told,cursors,updated) VALUES('old','k','[]','[]','','',0.0,0,'LIGHT','','[]','{}',1)")
        db.execSQL("PRAGMA foreign_keys=ON")
        db.execSQL("DELETE FROM `Character` WHERE id='old'")
        db.query("SELECT COUNT(*) FROM CharacterGoal").use { assertTrue(it.moveToFirst()); assertEquals("the progress goes with its character", 0, it.getInt(0)) }
    }

    /** v26 (data-layer audit): the chat's newest messages come from an index, not a sort of the whole chat. */
    @Test fun migrateFrom25IndexesMessagesByChatAndTime() {
        helper.createDatabase("m25index", 25).apply {
            execSQL("INSERT INTO Conversation(id,title,type,ownerId,projectId,pinned,draft,draftAttachments,updated) VALUES('c','Chat','MAIN',NULL,NULL,0,'','[]',1)")
            execSQL("INSERT INTO Message(id,conversationId,role,text,images,status,diagnostics,created,model,provider,meta,feedback) VALUES('m','c','user','Привіт','[]','Completed','',2,'','','{}','')")
            close()
        }
        val db = helper.runMigrationsAndValidate("m25index", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT text FROM Message WHERE id='m'").use { assertTrue(it.moveToFirst()); assertEquals("Привіт", it.getString(0)) }
        val plan = db.query("EXPLAIN QUERY PLAN SELECT *, rowid AS seq FROM Message WHERE conversationId='c' ORDER BY created DESC, rowid DESC LIMIT 50").use { c ->
            buildString { while (c.moveToNext()) append(c.getString(c.columnCount - 1)).append('\n') }
        }
        assertTrue("uses the chat+time index: $plan", plan.contains("index_Message_conversationId_created"))
        assertFalse("no sort of the whole chat: $plan", plan.contains("TEMP B-TREE"))
        db.query("SELECT name FROM sqlite_master WHERE type='index' AND name='index_LibraryItem_conversationId'").use { assertTrue(it.moveToFirst()) }
    }

    @Test
    fun migrateFrom18PreservesMessagesAndDefaultsVoiceOff() {
        helper.createDatabase("m18voice", 18).apply {
            execSQL("INSERT INTO Conversation(id,title,type,ownerId,projectId,pinned,draft,draftAttachments,updated) VALUES('c','Chat','MAIN',NULL,NULL,0,'','[]',1)")
            execSQL("INSERT INTO Message(id,conversationId,role,text,images,status,diagnostics,created,model,provider,meta,feedback) VALUES('m','c','assistant','Transcript','[]','Completed','',2,'','','{}','')")
            close()
        }
        val db = helper.runMigrationsAndValidate("m18voice", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT text, audio FROM Message WHERE id='m'").use {
            assertTrue(it.moveToFirst())
            assertEquals("Transcript", it.getString(0))
            assertEquals("{}", it.getString(1))
        }
        db.query("PRAGMA table_info(`Character`)").use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            val columns = buildSet { while (cursor.moveToNext()) add(cursor.getString(name)) }
            assertTrue(columns.containsAll(setOf("voiceConfig", "voiceEnabled", "autonomousVoice")))
        }
    }

    @Test
    fun migrateFrom17AddsExecutionLineageWithoutDroppingJobs() {
        helper.createDatabase("m17", 17).apply { close() }
        val db = helper.runMigrationsAndValidate("m17", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("PRAGMA table_info(`GenerationJob`)").use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            val columns = buildSet { while (cursor.moveToNext()) add(cursor.getString(name)) }
            assertTrue(columns.containsAll(setOf("semanticRequestKind", "parentJobId", "childJobId", "retryOfJobId", "imageRequestId", "sourceLineage", "adaptationRevision")))
        }
    }

    @Test
    fun migrateFromVersion4KeepsDataAndBuildsSearchIndex() {
        helper.createDatabase("m4", 4).apply {
            execSQL("INSERT INTO Conversation(id,title,projectId,agentId,pinned,draft,draftAttachments,updated) VALUES('c','Old chat',NULL,NULL,0,'','[]',1)")
            execSQL("INSERT INTO Message(id,conversationId,role,text,images,status,diagnostics,created) VALUES('m','c','user','Привіт світ','[]','Completed','',2)")
            execSQL("INSERT INTO Project(id,name,description,instructions,archived,textModel,imageModel) VALUES('p','P','','',0,'','')")
            execSQL("INSERT INTO Document(id,projectId,name,text) VALUES('d','p','notes.md','content')")
            close()
        }
        val db = helper.runMigrationsAndValidate("m4", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT text, model, meta FROM Message WHERE id='m'").use {
            assertTrue(it.moveToFirst())
            assertEquals("Привіт світ", it.getString(0))
            assertEquals("", it.getString(1))
            assertEquals("{}", it.getString(2))
        }
        db.query("SELECT Message.id FROM Message JOIN message_fts ON Message.rowid = message_fts.rowid WHERE message_fts MATCH 'світ*'").use { assertEquals(1, it.count) }
        db.query("SELECT source FROM Document WHERE id='d'").use {
            it.moveToFirst()
            assertEquals("notes.md", it.getString(0))
        }
    }

    @Test
    fun migrateFrom5DerivesConversationTypesAndKeepsHistory() {
        helper.createDatabase("m5", 5).apply {
            execSQL("INSERT INTO Project(id,name,description,instructions,archived,textModel,imageModel,icon,color,researchModel,memory,memoryEnabled,created) VALUES('p','P','','',0,'','','','','','',0,0)")
            execSQL("INSERT INTO Agent(id,name,instruction,model,projectId,maxSteps,tools,fallbackModel,parameters,avatar,description,memory,config) VALUES('a','A','be A','','p',5,'','','{}','','','','{}')")
            execSQL("INSERT INTO Conversation(id,title,projectId,agentId,pinned,draft,draftAttachments,updated) VALUES('main','M',NULL,NULL,0,'','[]',1)")
            execSQL("INSERT INTO Conversation(id,title,projectId,agentId,pinned,draft,draftAttachments,updated) VALUES('proj','P',  'p',NULL,1,'','[]',2)")
            execSQL("INSERT INTO Conversation(id,title,projectId,agentId,pinned,draft,draftAttachments,updated) VALUES('agent','A','p','a',0,'','[]',3)")
            // Dangling agent reference (agent deleted in an old build) must not stay AGENT.
            execSQL("INSERT INTO Conversation(id,title,projectId,agentId,pinned,draft,draftAttachments,updated) VALUES('ghost','G',NULL,'gone',0,'','[]',4)")
            listOf("main", "proj", "agent", "ghost").forEachIndexed { i, c ->
                execSQL("INSERT INTO Message(id,conversationId,role,text,images,status,diagnostics,created,model,provider,meta) VALUES('m$i','$c','user','hello $c','[]','Completed','',$i,'','','{}')")
            }
            close()
        }
        val db = helper.runMigrationsAndValidate("m5", LATEST_VERSION, true, *ALL_MIGRATIONS)
        val types =
            db.query("SELECT id, type, ownerId, projectId, pinned FROM Conversation").use { c ->
                buildMap { while (c.moveToNext()) put(c.getString(0), listOf(c.getString(1), c.getString(2), c.getString(3), c.getInt(4).toString())) }
            }
        assertEquals(listOf("MAIN", null, null, "0"), types["main"])
        assertEquals(listOf("PROJECT", "p", "p", "1"), types["proj"])
        assertEquals(listOf("AGENT", "a", "p", "0"), types["agent"])
        assertEquals("MAIN", types["ghost"]!![0])
        assertNull(types["ghost"]!![1])
        db.query("SELECT COUNT(*) FROM Message").use { it.moveToFirst(); assertEquals(4, it.getInt(0)) }
        db.query("SELECT sections, memoryMode FROM Agent WHERE id='a'").use {
            assertTrue(it.moveToFirst())
            assertNotNull(it.getString(0))
            assertNotNull(it.getString(1))
        }
        // New tables exist and are usable.
        db.execSQL("INSERT INTO Character(id,name,avatar,description,projectId,instructions,instructionSections,instructionMode,instructionVersion,instructionsUpdated,canon,profile,textModel,imageModel,memoryMode,relationshipEnabled,autonomy,autonomyConfig,photoAutonomy,photoConfig,photoQuality,visualIdentity,quality,fictionMode,created,updated) VALUES('c','C','','',NULL,'','{}','simple',1,0,'','{}','','','AUTOMATIC',1,'NORMAL','{}','OFF','{}','BALANCED','{}','{}','realistic',0,0)")
        db.execSQL("INSERT INTO MemoryRecord(id,ownerType,ownerId,type,certainty,content,importance,pinned,status,created,updated,lastUsed) VALUES('r','CHARACTER','c','LONG_TERM','CONFIRMED','likes tea',3,0,'ACTIVE',0,0,0)")
        db.query("SELECT MemoryRecord.id FROM MemoryRecord JOIN memory_fts ON MemoryRecord.rowid = memory_fts.rowid WHERE memory_fts MATCH 'tea'").use { assertEquals(1, it.count) }
    }

    @Test
    fun migrateAllTheWayFromVersion1() {
        helper.createDatabase("m1", 1).apply {
            execSQL("INSERT INTO Conversation(id,title,projectId,agentId,pinned,draft,updated) VALUES('c','t',NULL,NULL,0,'',1)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m1", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT draftAttachments FROM Conversation WHERE id='c'").use {
            it.moveToFirst()
            assertEquals("[]", it.getString(0))
        }
    }

    @Test
    fun migrateFrom6AddsResearchGraphAndConversationVisualState() {
        helper.createDatabase("m6", 6).apply {
            execSQL("INSERT INTO Conversation(id,title,type,ownerId,projectId,pinned,draft,draftAttachments,updated) VALUES('c','Chat','MAIN',NULL,NULL,0,'','[]',1)")
            execSQL("INSERT INTO Message(id,conversationId,role,text,images,status,diagnostics,created) VALUES('m','c','user','намалюй кота','[]','Completed','',2)")
            execSQL("INSERT INTO Research(id,question,plan,state,progress,report,sources,providerId,model,maxSources,timeoutMinutes) VALUES('r','Q?','[]','Completed','','Report','[]','or','m',10,30)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m6", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT report, config, checkpoint, conversationId FROM Research WHERE id='r'").use {
            assertTrue(it.moveToFirst())
            assertEquals("Report", it.getString(0))
            assertEquals("{}", it.getString(1))
            assertEquals("{}", it.getString(2))
            assertTrue(it.isNull(3))
        }
        db.query("SELECT text FROM Message WHERE id='m'").use { assertTrue(it.moveToFirst()); assertEquals("намалюй кота", it.getString(0)) }
        // New conversation-scoped visual tables work and cascade with their chat.
        db.execSQL("INSERT INTO VisualState(conversationId,updated) VALUES('c',1)")
        db.execSQL("INSERT INTO VisualSnapshot(id,conversationId,messageId,intent,promptVersion,created) VALUES('s','c','m','GENERATE_IMAGE',1,1)")
        db.query("SELECT context, scene, activeImage FROM VisualState WHERE conversationId='c'").use {
            assertTrue(it.moveToFirst())
            assertEquals("{}", it.getString(0))
            assertEquals("{}", it.getString(1))
            assertEquals("", it.getString(2))
        }
        db.execSQL("PRAGMA foreign_keys=ON")
        db.execSQL("DELETE FROM Conversation WHERE id='c'")
        db.query("SELECT COUNT(*) FROM VisualState").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        db.query("SELECT COUNT(*) FROM VisualSnapshot").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
    }

    @Test
    fun migrateFrom9KeepsPinnedOrderAndTurnsRolesIntoTagsAndOrder() {
        helper.createDatabase("m9", 9).apply {
            execSQL("INSERT INTO Conversation(id,title,type,pinned,draft,updated) VALUES('a','A','MAIN',1,'',10)")
            execSQL("INSERT INTO Conversation(id,title,type,pinned,draft,updated) VALUES('b','B','MAIN',1,'',20)")
            execSQL("INSERT INTO Conversation(id,title,type,pinned,draft,updated) VALUES('c','C','MAIN',0,'',30)")
            execSQL(
                "INSERT INTO Character(id,name,avatar,description,projectId,instructions,instructionSections,instructionMode,instructionVersion,instructionsUpdated,canon,profile,textModel,imageModel,memoryMode,relationshipEnabled,autonomy,autonomyConfig,photoAutonomy,photoConfig,photoQuality,visualIdentity,quality,fictionMode,created,updated) " +
                    "VALUES('mira','Character 7','','',NULL,'','{}','APPEND',1,0,'','{}','','','MANUAL',0,'OFF','{}','OFF','{}','BALANCED','{}','{}','OFF',0,0)"
            )
            execSQL("INSERT INTO CharacterReference(id,characterId,path,mime,role,created) VALUES('r1','mira','/x/1.png','image/png','OUTFIT',1)")
            execSQL("INSERT INTO CharacterReference(id,characterId,path,mime,role,created) VALUES('r2','mira','/x/2.png','image/png','PRIMARY',2)")
            execSQL("INSERT INTO CharacterReference(id,characterId,path,mime,role,created) VALUES('r3','mira','/x/3.txt','text/plain','DOCUMENT',3)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m9", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT id, pinnedAt, incognito, chatConfig FROM Conversation ORDER BY id").use { c ->
            val rows = buildList { while (c.moveToNext()) add(listOf(c.getString(0), c.getLong(1).toString(), c.getInt(2).toString(), c.getString(3))) }
            assertEquals(listOf(listOf("a", "10", "0", "{}"), listOf("b", "20", "0", "{}"), listOf("c", "0", "0", "{}")), rows)
        }
        db.query("SELECT id, tags, enabled, sortOrder, inDefaultSet, notes FROM CharacterReference ORDER BY sortOrder").use { c ->
            val rows = buildList { while (c.moveToNext()) add(listOf(c.getString(0), c.getString(1), c.getInt(2).toString(), c.getInt(3).toString(), c.getInt(4).toString(), c.getString(5))) }
            // The old primary photo comes first and keeps face + hair; the rest keep their creation order.
            assertEquals(
                listOf(
                    listOf("r2", "[\"FACE\",\"HAIR\"]", "1", "0", "1", ""),
                    listOf("r1", "[\"OUTFIT\"]", "1", "1", "1", ""),
                    listOf("r3", "[]", "1", "2", "1", ""),
                ),
                rows,
            )
        }
    }

    /** v11: existing research rows stay Standard Deep Research (no agent) after the upgrade. */
    @Test
    fun migrateFrom10AddsResearchAgentIdDefaultingToStandard() {
        helper.createDatabase("m10", 10).apply {
            execSQL("INSERT INTO Research(id,question,plan,state,progress,report,sources,providerId,model,maxSources,timeoutMinutes) VALUES('r','Q?','[]','Completed','','Report','[]','or','m',10,30)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m10", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT agentId FROM Research WHERE id='r'").use {
            assertTrue(it.moveToFirst())
            assertTrue(it.isNull(0))
        }
    }

    /** v12: existing character document references default to KNOWLEDGE_REFERENCE priority (unchanged behavior); Agents get their own (empty) reference table. */
    @Test
    fun migrateFrom11AddsDocRoleAndAgentReferenceTable() {
        helper.createDatabase("m11", 11).apply {
            execSQL(
                "INSERT INTO Character(id,name,avatar,description,projectId,instructions,instructionSections,instructionMode,instructionVersion,instructionsUpdated,canon,profile,textModel,imageModel,memoryMode,relationshipEnabled,autonomy,autonomyConfig,photoAutonomy,photoConfig,photoQuality,visualIdentity,quality,fictionMode,created,updated) " +
                    "VALUES('mira','Character 7','','',NULL,'','{}','APPEND',1,0,'','{}','','','MANUAL',0,'OFF','{}','OFF','{}','BALANCED','{}','{}','OFF',0,0)"
            )
            execSQL("INSERT INTO CharacterReference(id,characterId,path,mime,role,created,name,size,tags,enabled,sortOrder,notes,inDefaultSet) VALUES('r1','mira','/x/1.txt','text/plain','DOCUMENT',1,'notes.txt',10,'[]',1,0,'',1)")
            execSQL("INSERT INTO Agent(id,name,instruction,model,projectId,maxSteps,tools,fallbackModel,parameters,avatar,description,memory,config,sections,memoryMode,instructionVersion,updated) VALUES('mark','Mark','be Mark','',NULL,5,'','','{}','','','conversation','{}','{}','MANUAL',1,0)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m11", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT docRole FROM CharacterReference WHERE id='r1'").use {
            assertTrue(it.moveToFirst())
            assertEquals("", it.getString(0))
        }
        // New table is usable and cascades with its Agent.
        db.execSQL("INSERT INTO AgentReference(id,agentId,path,mime,name,size,created) VALUES('a1','mark','/x/a.txt','text/plain','know.txt',5,1)")
        db.query("SELECT enabled, sortOrder, docRole FROM AgentReference WHERE id='a1'").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
            assertEquals(0, it.getInt(1))
            assertEquals("", it.getString(2))
        }
        db.execSQL("PRAGMA foreign_keys=ON")
        db.execSQL("DELETE FROM Agent WHERE id='mark'")
        db.query("SELECT COUNT(*) FROM AgentReference").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
    }

    /**
     * v13: Natural Photo Mode. An existing character (created before this setting existed) must come
     * back with it ON — the migration only changes the compiler's own camera/gaze/style defaults, so
     * there is nothing unsafe about defaulting existing characters to it, same as new ones.
     */
    @Test
    fun migrateFrom12DefaultsExistingCharactersToNaturalPhotoOn() {
        helper.createDatabase("m12", 12).apply {
            execSQL(
                "INSERT INTO Character(id,name,avatar,description,projectId,instructions,instructionSections,instructionMode,instructionVersion,instructionsUpdated,canon,profile,textModel,imageModel,memoryMode,relationshipEnabled,autonomy,autonomyConfig,photoAutonomy,photoConfig,photoQuality,visualIdentity,quality,fictionMode,created,updated) " +
                    "VALUES('mira','Character 7','','',NULL,'','{}','APPEND',1,0,'','{}','','','MANUAL',0,'OFF','{}','OFF','{}','BALANCED','{}','{}','OFF',0,0)"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate("m12", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT naturalPhoto FROM Character WHERE id='mira'").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
        }
    }

    /**
     * v14: blocked-image proposal/consent/retry lineage (dev.20 section 20-21). An existing chat's
     * VisualState (created before this column existed) must survive the migration with its own data
     * intact, and the new column must default to an empty JSON object — no chat silently gets a
     * "pending proposal" it never actually had.
     */
    @Test
    fun migrateFrom13KeepsExistingVisualStateAndDefaultsPendingProposalEmpty() {
        helper.createDatabase("m13", 13).apply {
            execSQL("INSERT INTO Conversation(id,title,pinned,draft,updated) VALUES('c','Chat',0,'',1)")
            execSQL("INSERT INTO VisualState(conversationId,characterId,context,scene,activeImage,activeImageId,activeSnapshotId,lastIntent,updated) VALUES('c',NULL,'{}','{\"location\":\"park\"}','','','','',1)")
            close()
        }
        val db = helper.runMigrationsAndValidate("m13", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT scene, pendingProposal FROM VisualState WHERE conversationId='c'").use {
            assertTrue(it.moveToFirst())
            assertEquals("existing scene data must survive the migration", "{\"location\":\"park\"}", it.getString(0))
            assertEquals("{}", it.getString(1))
        }
    }

    /** v16: the general Library (dev.23 section AD) — a new, empty, usable table; nothing existing changes. */
    @Test
    fun migrateFrom15CreatesEmptyLibraryItemTable() {
        helper.createDatabase("m15", 15).apply { close() }
        val db = helper.runMigrationsAndValidate("m15", LATEST_VERSION, true, *ALL_MIGRATIONS)
        db.query("SELECT COUNT(*) FROM LibraryItem").use {
            it.moveToFirst()
            assertEquals(0, it.getInt(0))
        }
        db.execSQL("INSERT INTO LibraryItem(id,path,mime,kind,source,displayName,size,conversationId,created) VALUES('l1','/x/1.png','image/png','photo','imported','1.png',10,NULL,1)")
        db.query("SELECT kind, source FROM LibraryItem WHERE id='l1'").use {
            assertTrue(it.moveToFirst())
            assertEquals("photo", it.getString(0))
            assertEquals("imported", it.getString(1))
        }
    }
}
