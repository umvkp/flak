package dev.flak.ai

import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.*
import dev.flak.ai.data.*
import dev.flak.ai.domain.character.ContinuityEngine
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.loggedSpan
import dev.flak.ai.testing.FakeCredentials
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Technical audit 2.0 items #13 and #14, which had no test of their own. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AuditStateAndLogTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var database: LumaDatabase
    @Inject lateinit var continuity: ContinuityEngine

    /**
     * #13: afterAnswer reads and rewrites the whole state row. An extraction committing between its
     * read and write was lost. Interleave 40 «extraction» commits (each raises tension by 0.01 in
     * its own transaction) with 40 afterAnswer calls on many threads: every commit must survive.
     */
    @Test fun afterAnswerNeverLosesAConcurrentStateCommit() = runBlocking {
        hilt.inject()
        val ch = Character(id = "atomic", name = "Nova", relationshipEnabled = true)
        characters.save(ch)
        characters.save(CharacterState(ch.id, state = """{"mood":"calm"}""", relationship = """{"tension":0.0,"familiarity":0.1}"""))
        val conv = Conversation.character(ch).also { dao.save(it) }
        val scope = ConversationScope.CharacterChat(conv, ch, characters.state(ch.id), null)
        val n = 40
        (0 until n).flatMap { i ->
            listOf(
                async(Dispatchers.IO) {
                    database.withTransaction {
                        val old = characters.state(ch.id)!!
                        val rel = JSONObject(old.relationship)
                        characters.save(old.copy(relationship = rel.put("tension", rel.optDouble("tension") + 0.01).toString()))
                    }
                },
                async(Dispatchers.IO) { continuity.afterAnswer(scope, userAt = 1_000L + i) },
            )
        }.awaitAll()
        val tension = JSONObject(characters.state(ch.id)!!.relationship).optDouble("tension")
        assertEquals("every concurrent commit survived", n * 0.01, tension, 1e-6)
    }

    /** #14: a release build logs only the length of a character's words, never the words. */
    @Test fun aReleaseLogCarriesOnlyTheLength() {
        val words = "Ось моє фото з пляжу, тримай 📸"
        assertEquals("${words.length} chars", loggedSpan(words, debug = false))
        assertFalse(loggedSpan(words, debug = false).contains("фото"))
        assertEquals(words, loggedSpan(words, debug = true))
        assertEquals(160, loggedSpan("x".repeat(500), debug = true).length)
    }
}
