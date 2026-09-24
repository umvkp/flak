package dev.flak.ai

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import dev.flak.ai.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StorageTest {
    @Test
    fun projectRetrievalIsIsolatedAndConversationDeleteCascades() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LumaDatabase::class.java).build()
        try {
            val dao = db.dao()
            dao.saveDocument(Document(projectId = "one", name = "a", text = "secret alpha"))
            dao.saveDocument(Document(projectId = "two", name = "b", text = "secret beta"))
            assertEquals("a", dao.retrieve("secret", "one").single().name)
            val c = Conversation()
            dao.save(c)
            dao.save(Message(conversationId = c.id, role = "user", text = "hello"))
            assertEquals(1, dao.history(c.id).size)
            dao.delete(c)
            assertTrue(dao.history(c.id).isEmpty())
        } finally {
            db.close()
        }
    }
}

class CredentialTest {
    @Test
    fun credentialsRoundTripAndDoNotStorePlaintext() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val vault = Credentials(context)
        val key = "test-${java.util.UUID.randomUUID()}"
        vault.put("qa-vault", key)
        assertEquals(key, vault.get("qa-vault"))
        val ciphertext =
            context
                .getSharedPreferences(
                    "credential_ciphertexts",
                    android.content.Context.MODE_PRIVATE,
                )
                .getString("qa-vault", "")!!
        assertFalse(ciphertext.contains(key))
        assertNotEquals(key, ciphertext)
    }
}

class MigrationTest {
    @org.junit.Rule
    @JvmField
    val helper =
        androidx.room.testing.MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            LumaDatabase::class.java,
        )

    @Test
    fun migrationPreservesDraft() {
        helper.createDatabase("migration-test", 1).apply {
            execSQL(
                "INSERT INTO Conversation (id,title,projectId,agentId,pinned,draft,updated) VALUES ('kept','Existing',NULL,NULL,0,'My draft',1)"
            )
            close()
        }
        helper
            .runMigrationsAndValidate(
                "migration-test",
                4,
                true,
                MIGRATION_1_2,
                MIGRATION_2_3,
                MIGRATION_3_4,
            )
            .use { db ->
                db.query("SELECT draft,draftAttachments FROM Conversation WHERE id='kept'").use { c
                    ->
                    assertTrue(c.moveToFirst())
                    assertEquals("My draft", c.getString(0))
                    assertEquals("[]", c.getString(1))
                }
            }
    }
}
