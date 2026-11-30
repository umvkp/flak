package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.agent.Templates
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.CharacterTemplateText
import dev.flak.ai.domain.character.effective
import dev.flak.ai.domain.visual.Signals
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * CHR-26 / CHR-27: blank and partial profiles act as living adult people (never AI assistants), explicit age
 * flows naturally from profile -> Signals -> context without stereotypes, and nothing leaks across characters.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterPersonaContractTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val requests = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
                body.contains("You maintain long-term memory") || body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("Update the earlier-conversation summary") || body.contains("CHARACTER_GOAL") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { requests += JSONObject(body); TestServer.sse(Fixtures.chunk("Ага"), Fixtures.finish(), "[DONE]") }
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    /** The character's request for one line in a new chat: (stable system text, per-turn system text, the whole request). */
    private fun request(ch: Character, text: String = "Привіт, як ти?"): Triple<String, String, String> = runBlocking {
        characters.save(ch)
        val c = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        val m = requests.last().getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        Triple(m.first().getString("content"), m[m.size - 2].getString("content"), m.joinToString("\n") { it.optString("content") })
    }

    private fun template(key: String, name: String) = Templates.character(Templates.characters.first { it.key == key }, name, null)
    private fun Character.with(p: CharacterProfile.() -> CharacterProfile) = copy(profile = CharacterProfile.parse(profile).p().toJson().toString())

    /** Lines an assistant persona or a servile default would come from: never FlaK's, in any character's request. */
    private val assistantOrServile = Regex("(?i)(helpful assistant|how can i help|i'?m here to help|always agree|do whatever|obey|serve the user|please the user|the user is always right|never (argue|refuse|disagree)|the user's wishes)")

    /** 1, 2: an empty profile and a name only — a person with FlaK's base, no assistant, nothing invented. */
    @Test fun anEmptyOrNameOnlyProfileIsALivingPersonNeverAnAssistant() {
        for ((key, name) in listOf("blank" to "Марина", "realistic" to "Оксана", "story" to "Зоя")) {
            val (stable, perTurn, all) = request(template(key, name))
            assertTrue("$key: «You are a person»", stable.contains("You are a person, as your saved character describes, never an AI"))
            assertTrue("$key: how a person feels, per turn", perTurn.contains("How $name feels (FlaK's default; the saved instructions come first): ${CharacterTemplateText.FEELING}"))
            assertTrue("$key: no automatic agreement", perTurn.contains("without automatic agreement or praise"))
            assertTrue("$key: her own side", perTurn.contains("the person you are, from your own side"))
            assertFalse("$key: no assistant or servile line of FlaK's: $all", assistantOrServile.containsMatchIn(all))
            if (key != "story") assertTrue("$key: invents no past", stable.contains("Do not invent past events or shared history"))
        }
    }

    /** 3, 4, 5, 6, 18: every field the user fills reaches the request once, in its place; the empty ones leave no header behind. */
    @Test fun eachFilledFieldReachesTheRequestAndEmptyOnesLeaveNothing() {
        val base = template("realistic", "Ніна")
        val (onlyPersonality, _, _) = request(base.with { copy(personality = "PERS_MARK спокійна, іронічна") })
        assertTrue(onlyPersonality.contains("Personality: PERS_MARK спокійна, іронічна"))
        listOf("Identity:", "Age:", "Values:", "Likes:", "Dislikes:", "Boundaries:", "Goals:").forEach { assertFalse("no empty «$it»", onlyPersonality.contains(it)) }
        val (_, styleTurn, styleAll) = request(base.copy(id = "style-only").with { copy(communicationStyle = "STYLE_MARK коротко, сухо, без емодзі") })
        assertTrue(styleTurn.contains("How Ніна writes (their saved communication style): STYLE_MARK коротко, сухо, без емодзі"))
        assertEquals("the style once", 1, styleAll.split("STYLE_MARK").size - 1)
        val full = base.copy(id = "full", description = "DESC_MARK").with {
            copy(identity = "ID_MARK", age = "24", personality = "PERS_MARK", values = "VAL_MARK", likes = "FAV_MARK", dislikes = "HATE_MARK",
                goals = "GOAL_MARK", boundaries = "BOUND_MARK", relationshipRules = "REL_MARK", initiative = "INIT_MARK",
                stateBehavior = "STATE_MARK", dialogueExamples = "EX_MARK", relationshipLabel = "LABEL_MARK")
        }
        val (stable, perTurn, all) = request(full)
        listOf("DESC_MARK", "ID_MARK", "Age: 24", "PERS_MARK", "VAL_MARK", "BOUND_MARK", "REL_MARK", "INIT_MARK", "STATE_MARK", "EX_MARK")
            .forEach { assertTrue("$it in the stable part", stable.contains(it)); assertEquals("$it once", 1, all.split(it).size - 1) }
        listOf("FAV_MARK", "HATE_MARK", "GOAL_MARK").forEach {
            assertFalse("$it stays out on unrelated Hi", all.contains(it))
        }
        val (topicalStable, topicalTurn, _) = request(full.copy(id = "full-topical"), "FAV_MARK HATE_MARK GOAL_MARK")
        listOf("FAV_MARK", "HATE_MARK", "GOAL_MARK").forEach {
            assertFalse("$it stays out of stable prefix", topicalStable.contains(it))
            assertTrue("$it surfaces per-turn when topically matched", topicalTurn.contains(it))
            assertEquals("$it once in per-turn system context", 1, topicalTurn.split(it).size - 1)
        }
        assertTrue("the relationship label is the per-turn state", perTurn.contains("LABEL_MARK"))
        assertTrue("explicit age grounded in stable instructions", stable.contains("Age (24):"))
    }

    /** 7: null, empty and whitespace-only fields are the same as missing — no empty header, no «null». */
    @Test fun blankAndMissingFieldsAreTheSame() {
        val parsed = CharacterProfile.parse("""{"personality":null,"identity":"   ","values":"","age":null}""")
        assertEquals("", parsed.personality.trim()); assertEquals("", parsed.identity.trim()); assertEquals("", parsed.values); assertEquals("", parsed.age)
        assertTrue(parsed.sections().none { it.second.isBlank() })
        val (stable, _, all) = request(template("realistic", "Character 12").with { copy(identity = "   ", personality = "\n", age = "  ") })
        assertFalse(stable.contains("Identity:")); assertFalse(stable.contains("Personality:")); assertFalse(stable.contains("Age:")); assertFalse(all.contains("Age (")); assertFalse(all.contains("null"))
    }

    /** 8, 9: contradictory traits travel as the user wrote them (the model reads both); changing one field keeps the others. */
    @Test fun contradictoryTraitsTravelAsWrittenAndOneEditKeepsTheRest() {
        val ch = template("realistic", "Ніна").with { copy(personality = "сором'язлива, але зухвала й прямолінійна", values = "чесність", age = "26") }
        val (stable, _, _) = request(ch)
        assertTrue(stable.contains("Personality: сором'язлива, але зухвала й прямолінійна"))
        val edited = ch.copy(id = "edited").with { copy(values = "свобода") }
        val after = CharacterProfile.parse(edited.profile)
        assertEquals("сором'язлива, але зухвала й прямолінійна", after.personality)
        assertEquals("26", after.age)
        assertEquals(CharacterTemplateText.STYLE, after.communicationStyle)
        assertEquals("свобода", after.values)
    }

    /** 10: a profile saved and read back (a restart) is the same profile, age included. */
    @Test fun theProfileSurvivesASaveAndReadBack() = runBlocking {
        val ch = template("realistic", "Іра").with { copy(age = "29", personality = "уважна", dislikes = "брехня", boundaries = "не позичає гроші") }
        characters.save(ch)
        val read = CharacterProfile.parse(characters.character(ch.id)!!.profile)
        assertEquals(CharacterProfile.parse(ch.profile), read)
        assertEquals("29", read.age)
    }

    /** 11: two characters never share a trait — each request names only its own. */
    @Test fun twoCharactersNeverShareATrait() {
        val a = template("realistic", "Ада").with { copy(personality = "TRAIT_ADA") }
        val b = template("realistic", "Бея").with { copy(personality = "TRAIT_BEYA") }
        val (_, _, allA) = request(a)
        val (_, _, allB) = request(b)
        assertTrue(allA.contains("TRAIT_ADA")); assertFalse(allA.contains("TRAIT_BEYA")); assertFalse(allA.contains("Бея"))
        assertTrue(allB.contains("TRAIT_BEYA")); assertFalse(allB.contains("TRAIT_ADA")); assertFalse(allB.contains("Ада"))
    }

    /** Explicit profile.age grounds natural age-appropriate speech without stereotypes and stays isolated from hidden goals / disabled legends. */
    @Test fun explicitAgeGroundsCharacterWithoutLeakingHiddenGoalOrLegend() {
        val young = template("realistic", "Дана").copy(id = "age-21").with {
            copy(age = "21", personality = "допитлива, пряма", hiddenGoal = "з'ясувати скільки тобі 12 чи 45", legend = "мені 16 років", legendOn = false)
        }
        assertEquals(21, Signals.savedAge(young))
        val (stable21, _, _) = request(young)
        assertTrue(stable21.contains("Age: 21"))
        assertTrue(stable21.contains("Age (21): your vocabulary, reactions, life context and references fit a 21-year-old naturally"))
        assertTrue(stable21.contains("without caricature or stereotypes"))
    }

    /** Multi-age isolation: characters of different saved ages carry distinct natural age anchors without cross-character leakage. */
    @Test fun differentSavedAgesDifferentiateContextNaturallyWithoutStereotypes() {
        val c21 = template("realistic", "Дана").copy(id = "multi-age-21").with { copy(age = "21", personality = "енергійна, прямолінійна") }
        val c42 = template("realistic", "Character 10").copy(id = "multi-age-42").with { copy(age = "42", personality = "зібрана, іронічна") }
        assertEquals(21, Signals.savedAge(c21))
        assertEquals(42, Signals.savedAge(c42))

        val (stable21, _, _) = request(c21)
        val (stable42, _, _) = request(c42)

        assertTrue(stable21.contains("Age: 21"))
        assertTrue(stable21.contains("Age (21):"))
        assertFalse("age 21 stays out of 42's request", stable42.contains("Age (21):"))
        assertFalse("age 42 stays out of 21's request", stable21.contains("Age (42):"))
        assertTrue(stable42.contains("Age: 42"))
        assertTrue(stable42.contains("Age (42):"))
    }

    /** 17: the lasting character is the stable part; the moment (time, state) is the per-turn part — FEELING never sits in the cached prefix. */
    @Test fun lastingCharacterAndTheMomentStayApart() {
        val (stable, perTurn, _) = request(template("realistic", "Character 9").with { copy(personality = "LASTING_MARK") })
        assertTrue(stable.contains("LASTING_MARK")); assertFalse(perTurn.contains("LASTING_MARK"))
        assertTrue(perTurn.contains("Local time:")); assertFalse(stable.contains("Local time:"))
        assertFalse(stable.contains(CharacterTemplateText.FEELING))
    }

    /** An older realistic character keeps FlaK's «a yes is not automatic» line: its old template text follows the current one. */
    @Test fun anOldBehaviourTemplateFollowsTheCurrentWill() {
        val old = "Has own opinions, wishes and moods, and reacts from them: agrees, disagrees, hesitates or changes their mind as they actually see it. Does not end every message with a question. Does not invent past events that were not established."
        assertEquals(CharacterTemplateText.WILL, CharacterProfile(behaviorRules = old).effective().behaviorRules)
        val story = "Stays in character and advances the scene. Fictional scene events are allowed and are part of the story, not real history."
        assertEquals("", CharacterProfile(behaviorRules = story).effective().behaviorRules)
        assertEquals("the user's own text stays", "моя власна", CharacterProfile(behaviorRules = "моя власна").effective().behaviorRules)
    }

    /** 20: nothing of this rework touches the photo pipeline's text (the frozen fingerprint is pinned by MediaRecoveryTest). */
    @Test fun thePersonaWorkLeavesThePhotoPipelineAlone() {
        val frozen = listOf("Photos.kt", "VeniceImages.kt", "NewPhotoCanvas.kt", "IdentityImage.kt", "ImagePresets.kt")
        val root = java.io.File("src/main/java/dev/flak/ai")
        frozen.forEach { name ->
            val f = root.walkTopDown().first { it.name == name }
            assertFalse("$name names no persona line", f.readText().contains("without automatic agreement or praise"))
        }
    }
}
