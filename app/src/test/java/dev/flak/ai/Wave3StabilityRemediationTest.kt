package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.character.CharacterPhotos
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.visual.PoseWords
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.domain.visual.isUnclothedDescription
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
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

/**
 * TDD regression suite for Wave 3 stability & photo non-frozen fixes:
 * - PHOTO-P1-2: PoseWords.hers() prefix hardening & brand/style proper-noun preservation.
 * - PHOTO-P1-3: Single-owner SceneContinuity.SHARED read/write & atomic VisualDao column updates.
 * - PHOTO-P1-4: Visual.isUnclothedDescription() distinguishes harmless bare body parts from bare torso/nude.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class Wave3StabilityRemediationTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var photos: CharacterPhotos
    @Inject lateinit var visual: VisualEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val requests = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        requests.clear()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            requests += body
            MockResponse().setBody(
                JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", """{"action":"TEXT_RESPONSE","depicts":"NONE"}""")))).toString(),
            )
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    @After
    fun tearDown() {
        TestServer.reset()
    }

    @Test
    fun poseWordsPreservesBrandsAndDetectsThirdPartyNamesCloseToHers() {
        // 1. Third-person names starting with the same 2 Latin letters as her transliterated name («Character 1» -> "an") must still be removed
        val withTwoLetterTrap = JSONObject()
            .put("others_in_frame", "Andriy, Anton, Anna")
            .put("activity", "sitting on a sofa, hugging Andriy")
            .put("posture", "leaning beside Anton")
        assertTrue("Andriy must count as someone else for Character 1", PoseWords.namesSomeone(withTwoLetterTrap, "Character 1"))
        val stripped = PoseWords.withoutOthers(JSONObject(withTwoLetterTrap.toString()), "Character 1")
        assertFalse("hugging Andriy must be removed: ${stripped.optString("activity")}", stripped.optString("activity").contains("Andriy", ignoreCase = true))
        assertFalse("beside Anton must be removed: ${stripped.optString("posture")}", stripped.optString("posture").contains("Anton", ignoreCase = true))

        // 2. Her transliterated names («Character 1», «Aniusha», «Anya»; «Character 4» -> «Lera») remain intact, while masculine/distinct prefixes («Oleh» vs «Олександра», «Ivan» vs «Іванна», «Victoria») stay separated
        val selfJson = JSONObject()
            .put("others_in_frame", "Character 1")
            .put("activity", "Character 1 smiling in warm light")
        assertFalse("Character 1 must be recognized as hers", PoseWords.namesSomeone(selfJson, "Character 1"))
        assertFalse("Lera must be recognized as hers for Character 4", PoseWords.namesSomeone(JSONObject().put("activity", "shot of Lera smiling"), "Character 4"))
        assertTrue("Oleh must NOT match Олександра", PoseWords.namesSomeone(JSONObject().put("activity", "standing beside Oleh"), "Олександра"))
        assertTrue("Ivan must NOT match Іванна", PoseWords.namesSomeone(JSONObject().put("activity", "talking to Ivan"), "Іванна"))
        assertTrue("hugging Victoria must be detected as someone else", PoseWords.namesSomeone(JSONObject().put("activity", "hugging Victoria"), "Character 1"))

        // 3. Brand/style proper nouns must NOT be falsely stripped as third-party people
        val brandJson = JSONObject()
            .put("clothing", "wearing a Nike hoodie, Levi's jeans, and a Victoria's Secret bra")
            .put("held_objects", "holding an iPhone and carrying a Prada bag")
            .put("activity", "wearing a Supreme jacket with a French braid")
        val cleaned = PoseWords.withoutOthers(JSONObject(brandJson.toString()), "Character 1")
        assertTrue("Nike hoodie kept: ${cleaned.optString("clothing")}", cleaned.optString("clothing").contains("Nike hoodie"))
        assertTrue("Levi's jeans kept: ${cleaned.optString("clothing")}", cleaned.optString("clothing").contains("Levi's jeans"))
        assertTrue("Victoria's Secret bra kept: ${cleaned.optString("clothing")}", cleaned.optString("clothing").contains("Victoria's Secret bra"))
        assertTrue("iPhone kept: ${cleaned.optString("held_objects")}", cleaned.optString("held_objects").contains("iPhone"))
        assertTrue("Prada bag kept: ${cleaned.optString("held_objects")}", cleaned.optString("held_objects").contains("Prada bag"))
        assertTrue("Supreme jacket kept: ${cleaned.optString("activity")}", cleaned.optString("activity").contains("Supreme jacket"))
        assertTrue("French braid kept: ${cleaned.optString("activity")}", cleaned.optString("activity").contains("French braid"))

        // 4. Genuine possessive third-person clothing («Maks's hoodie») is still normalized (IMG-71)
        val possessive = PoseWords.withoutOthers(JSONObject().put("clothing", "wearing Maks's oversized hoodie"), "Character 1")
        assertFalse("Maks's should be replaced cleanly: ${possessive.optString("clothing")}", possessive.optString("clothing").contains("Maks"))
        assertTrue("oversized hoodie kept: ${possessive.optString("clothing")}", possessive.optString("clothing").contains("oversized hoodie"))
    }

    @Test
    fun sharedSceneContinuityUsesSingleOwnerSharedStateInDecisionRoute() = runBlocking {
        val ch = Character(
            id = "shared-route",
            name = "Character 4",
            memoryMode = "OFF",
            photoConfig = """{"continuity":"SHARED"}""",
        ).also { characters.save(it) }
        val conv = Conversation.character(ch).copy(modelOverride = "${provider.id}|${model.id}").also { dao.save(it) }
        // Authoritative shared scene lives in CharacterState.visualScene, while per-chat VisualState.scene has stale legacy text
        characters.save(
            CharacterState(
                characterId = ch.id,
                visualScene = VisualScene(location = "sunlit botanical terrace", clothing = "linen dress").toJson().toString(),
            ),
        )
        visualDao.save(
            VisualState(
                conversationId = conv.id,
                characterId = ch.id,
                scene = VisualScene(location = "old dark basement").toJson().toString(),
            ),
        )
        assertEquals("sunlit botanical terrace", photos.scene(ch, conv.id).location)

        val userMsg = Message(conversationId = conv.id, role = "user", text = "Ну покажи попку швиденько!").also { dao.save(it) }
        val scope = ConversationScope.CharacterChat(conv, ch, characters.state(ch.id), null)
        visual.route(scope, userMsg, false, provider to model)
        val decisionReq = requests.firstOrNull { it.contains("CHARACTER_TURN_DECISION") }
            ?: error("Expected CHARACTER_TURN_DECISION request; saw: $requests")
        assertTrue("Decision must read SHARED CharacterState scene: $decisionReq", decisionReq.contains("sunlit botanical terrace"))
        assertFalse("Decision must NOT read stale per-chat VisualState.scene when SHARED: $decisionReq", decisionReq.contains("old dark basement"))

        // Atomic VisualDao upsertWorld / upsertScene / upsertDelivery never clobber sibling columns even under concurrent execution
        val atomicConv = Conversation.character(ch).copy(id = "atomic-conv").also { dao.save(it) }
        val baseTime = System.currentTimeMillis()
        visualDao.upsertWorld(atomicConv.id, ch.id, """{"characterLocation":"initial room"}""", baseTime)
        coroutineScope {
            val j1 = launch(Dispatchers.IO) {
                visualDao.upsertWorld(atomicConv.id, ch.id, """{"characterLocation":"botanical terrace"}""", baseTime + 1)
            }
            val j2 = launch(Dispatchers.IO) {
                visualDao.upsertScene(atomicConv.id, ch.id, """{"clothing":"linen dress"}""", baseTime + 2)
            }
            val j3 = launch(Dispatchers.IO) {
                visualDao.upsertDelivery(
                    conversationId = atomicConv.id,
                    characterId = ch.id,
                    context = """{"subject":"Character 4"}""",
                    activeImage = "image/png|/tmp/out.png",
                    activeImageId = "img-1",
                    activeSnapshotId = "snap-1",
                    lastIntent = "CHARACTER_PHOTO",
                    now = baseTime + 3,
                )
            }
            j1.join(); j2.join(); j3.join()
        }
        val finalState = visualDao.state(atomicConv.id)!!
        assertTrue("world column preserved: ${finalState.world}", finalState.world.contains("botanical terrace"))
        assertTrue("scene column preserved: ${finalState.scene}", finalState.scene.contains("linen dress"))
        assertEquals("image/png|/tmp/out.png", finalState.activeImage)
        assertEquals("img-1", finalState.activeImageId)
        assertEquals("snap-1", finalState.activeSnapshotId)
        assertEquals("CHARACTER_PHOTO", finalState.lastIntent)
    }

    @Test
    fun unclothedDescriptionDistinguishesHarmlessBarePartsFromBareTorsoAndUndressed() {
        val dressedWithBareLimbs = listOf(
            "",
            "off-shoulder dress with bare shoulders",
            "a bare-shouldered dress",
            "crop top with bare midriff",
            "denim shorts and bare legs",
            "bare feet on wooden floor",
            "sleeveless top showing bare arms",
            "backless top leaving bare neck",
        )
        dressedWithBareLimbs.forEach { desc ->
            assertFalse("Dressed description with bare limbs must return false: «$desc»", isUnclothedDescription(desc))
            assertFalse("BodyFrame.isUnclothedClothing must return false: «$desc»", dev.flak.ai.domain.character.BodyFrame.isUnclothedClothing(desc))
        }

        val unclothedOrTopless = listOf(
            "undressed",
            "topless",
            "bare chest",
            "bare breasts",
            "completely bare",
            "nothing on",
            "none",
            "no longer worn",
        )
        unclothedOrTopless.forEach { desc ->
            assertTrue("Unclothed description must return true: «$desc»", isUnclothedDescription(desc))
            assertTrue("BodyFrame.isUnclothedClothing must return true: «$desc»", dev.flak.ai.domain.character.BodyFrame.isUnclothedClothing(desc))
        }
    }
}
