package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.character.*
import dev.flak.ai.testing.FakeCredentials
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A SHARED photo scene lives in the same CharacterState row as the mood, relationship and
 * positions that extraction writes. Saving the scene touches only its own column: the row is never
 * rewritten from a copy read before a concurrent extraction.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class SharedSceneUpdateTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var photos: CharacterPhotos

    private val shared = Character(id = "scene-shared", name = "Mira", photoConfig = """{"continuity":"SHARED"}""")

    @Before fun setup() { hilt.inject() }

    @Test
    fun aSharedSceneUpdatesOnlyItsColumnAndKeepsStateAndPositions() = runBlocking {
        characters.save(shared)
        val positions = StateSnapshot(mood = "tense", stances = listOf(
            Stance(StanceKind.BOUNDARY, "late calls", "does not take calls after midnight", updated = 10),
            Stance(StanceKind.OPINION, "the new café", "thinks it is overrated", cause = "the coffee was cold", updated = 20),
        )).toJson().toString()
        val relationship = """{"label":"friend","trust":0.7}"""
        characters.save(CharacterState(characterId = shared.id, state = positions, relationship = relationship,
            visualScene = VisualScene(location = "kitchen").toJson().toString(),
            lastUserMessageAt = 111, lastCharacterMessageAt = 222, lastInteractionAt = 333, updated = 1))

        photos.saveScene(shared, "conversation-1", VisualScene(location = "park", clothing = "green coat"))

        val after = characters.state(shared.id)!!
        assertEquals(positions, after.state)
        assertEquals(relationship, after.relationship)
        assertEquals(listOf(111L, 222L, 333L), listOf(after.lastUserMessageAt, after.lastCharacterMessageAt, after.lastInteractionAt))
        val scene = VisualScene.parse(after.visualScene)
        assertEquals("park", scene.location)
        assertEquals("green coat", scene.clothing)
        assertTrue(after.updated > 1)
        assertEquals(listOf("late calls", "the new café"), StateSnapshot.parse(after.state).stances.map { it.topic })
    }

    @Test
    fun aSharedSceneForACharacterWithoutStateCreatesTheRow() = runBlocking {
        characters.save(shared)
        assertNull(characters.state(shared.id))

        photos.saveScene(shared, "conversation-1", VisualScene(location = "beach"))

        val row = characters.state(shared.id)!!
        assertEquals("beach", VisualScene.parse(row.visualScene).location)
        assertEquals("{}", row.state)
        assertEquals("{}", row.relationship)
    }

    @Test
    fun theRowCreatedForASceneKeepsAnExistingRowInsteadOfReplacingIt() = runBlocking {
        characters.save(shared)
        val existing = CharacterState(characterId = shared.id, state = StateSnapshot(mood = "warm").toJson().toString(), relationship = """{"label":"partner"}""")
        characters.save(existing)

        assertEquals(-1L, characters.insertStateIfAbsent(CharacterState(characterId = shared.id)))

        val row = characters.state(shared.id)!!
        assertEquals(existing.state, row.state)
        assertEquals(existing.relationship, row.relationship)
        assertEquals("warm", JSONObject(row.state).getString("mood"))
    }
}
