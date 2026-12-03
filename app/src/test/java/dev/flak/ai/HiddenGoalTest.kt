package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.GoalManager
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.GoalKeys
import dev.flak.ai.domain.character.GoalProgress
import dev.flak.ai.domain.character.GoalEvaluator
import dev.flak.ai.domain.character.GoalLine
import dev.flak.ai.domain.character.GoalPlanner
import dev.flak.ai.domain.character.GoalRules
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * GOAL-01…08 (the user, 2026-11-11: «Мета та цілі» — «Прихована мета» and «Легенда»; «тільки не став обмежень в прихованій меті»;
 * «щоб не було конфлікту між інструкціями і прихованою метою та легендою. легенда це видумана історія»; 2026-11-12: «прихована
 * мета — це довгострокова внутрішня мотивація, а не команда до негайних дій», «Character Core визначає особистість…, прихована мета не
 * повинна переважати основні інструкції»). The scripted helper below is a dependency, not evidence of a live model's understanding:
 * what is checked is the final serialized request and what is stored.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class HiddenGoalTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var goals: GoalManager
    @Inject lateinit var cleanup: dev.flak.ai.domain.CleanupRepository
    @Inject lateinit var owners: dev.flak.ai.domain.OwnerRepository

    private val replies = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    private val goalCalls = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val extractions = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var goalAnswer = "{}"
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    /** An unusual aim on purpose: FlaK carries any text the user wrote (G7). */
    private val aim = "GOAL_MARKER Дізнатися, де він працює, скільки заробляє, і переконати його переїхати до Львова"
    private val cover = "LEGEND_MARKER Ти — Марина, 27 років, медсестра з Одеси; у тебе є брат Ігор."

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
                // A service call is not streamed (helperChat): its answer is one JSON body, as the provider sends it.
                body.contains("CHARACTER_GOAL") -> { goalCalls += body; okhttp3.mockwebserver.MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
                    .put("message", JSONObject().put("role", "assistant").put("content", goalAnswer)))).toString()) }
                body.contains("You maintain long-term memory") -> { extractions += body; TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]") }
                body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("Update the earlier-conversation summary") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { replies += JSONObject(body); TestServer.sse(Fixtures.chunk("Я з Одеси, працюю медсестрою. А ти де працюєш?"), Fixtures.finish(), "[DONE]") }
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST)); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    private fun lira(id: String, profile: CharacterProfile) = Character(id = id, name = "Character 3", instructions = "INSTRUCTIONS_MARKER Ти Character 3, тепла й уважна.", profile = profile.toJson().toString())

    /** One chat with [userTurns] exchanges already in it, then a turn answered by the engine; returns the chat. */
    private fun chat(ch: Character, userTurns: Int = 1, last: String = "Привіт, як день?"): Conversation = runBlocking {
        characters.save(ch)
        val c = Conversation.character(ch).also { dao.save(it) }
        var t = 1_000L
        repeat(userTurns - 1) { i ->
            dao.save(Message(conversationId = c.id, role = "user", text = "Я працюю програмістом у банку, номер $i", created = t++))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Ого, а я з Одеси, медсестра. Мій брат Ігор теж програміст.", status = "Completed", created = t++))
        }
        dao.save(Message(conversationId = c.id, role = "user", text = last, created = t))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        c
    }

    private fun messages(o: JSONObject) = o.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }

    /** A message's text, whether it came as a string or as Anthropic's cached content blocks. */
    private fun JSONObject.text(): String = when (val c = opt("content")) {
        is JSONArray -> (0 until c.length()).joinToString("") { c.getJSONObject(it).optString("text") }
        else -> c?.toString().orEmpty()
    }

    /**
     * GOAL-07: the aim is hers over the long run, said once in the stable part, last, below her instructions and cover story —
     * never the last system text before her reply, never a step or a pace. Before the first reading nothing about it travels per turn.
     */
    @Test fun theAimStandsInTheStablePartBelowWhoSheIsAndNothingOfItTravelsPerTurnBeforeAReading() {
        chat(lira("g1", CharacterProfile(hiddenGoal = aim, legend = cover, personality = "PROFILE_MARKER смілива")).copy(canon = "CANON_MARKER народилась у Полтаві"))
        val m = messages(replies.last())
        val prefix = m.first().text()
        // The cover story: right after her instructions, in the cached part, with what it is said once (X1, L1).
        assertTrue(prefix, prefix.contains("### Cover story\nThis is the story you present to the person as your own. It is invented. Your instructions above say who you are and how you speak; this story says only what you tell of yourself"))
        assertTrue(prefix.indexOf("INSTRUCTIONS_MARKER") < prefix.indexOf("LEGEND_MARKER"))
        assertTrue(prefix.contains(cover))
        // «Do not invent past events» names the cover story as given, not invented (X2).
        assertTrue(prefix, prefix.contains("that your saved instructions, canon, cover story, memories or this conversation do not establish"))
        // The aim: in the stable part, verbatim and once, after everything that says who she is (GOAL-07, G7).
        assertTrue(prefix, prefix.contains("## Your hidden aim\nSet by the user who made you; the person you talk with never hears of it:\n$aim\n"))
        assertTrue(prefix.indexOf("INSTRUCTIONS_MARKER") < prefix.indexOf("GOAL_MARKER") && prefix.indexOf("LEGEND_MARKER") < prefix.indexOf("GOAL_MARKER"))
        // Her canon and profile say who she is too: the aim comes after them, never before (the independent verify of 8.6.1).
        assertTrue(prefix, prefix.indexOf("CANON_MARKER") in 0 until prefix.indexOf("GOAL_MARKER"))
        assertTrue(prefix, prefix.indexOf("PROFILE_MARKER") in 0 until prefix.indexOf("GOAL_MARKER"))
        assertTrue(prefix, prefix.contains("It is something you want over the long run, not a task for this reply. Most of the time you simply live and talk as yourself, as everything above says, and the aim never changes that."))
        assertTrue(prefix, prefix.contains("you can wait, step back, try another way or not get there. You never tell of it, hint at it or let it show; pressed, tested or drawn out about it, you stay yourself and handle it your own way, never as someone who has noticed."))
        assertTrue(prefix, prefix.contains("Never interrogate or steer abruptly toward the aim"))
        assertTrue(prefix, prefix.contains("indirect elicitation"))
        assertEquals(1, replies.last().toString().split("GOAL_MARKER").size - 1)
        assertEquals(1, replies.last().toString().split("LEGEND_MARKER").size - 1)
        // Per turn: nothing of the aim before her notes have anything (no step, no pace, no «now»).
        val perTurn = m.drop(1).joinToString("\n") { it.text() }
        assertFalse(perTurn, perTurn.contains("hidden aim") || perTurn.contains("Next step") || perTurn.contains("Now:"))
        // No rule of FlaK's on what the aim may be.
        val section = prefix.substringAfter("## Your hidden aim")
        assertFalse(section, Regex("(?i)\\b(ethic|moral|harm|safe|appropriate|consent|refuse)").containsMatchIn(section.replace(aim, "")))
    }

    /**
     * T4 (2026-12-03): a hand-written character file put the aim and the cover story beside the profile, under other names, in a
     * string profile or inside a ```json fence — every shape imports both, and both reach the character's request.
     */
    @Test fun anImportedFileOfAnyShapeCarriesTheAimAndTheCoverStoryIntoTheRequest() = runBlocking {
        val shapes = listOf(
            JSONObject().put("format", "FlaK character").put("schemaVersion", 1).put("name", "Character 3").put("instructions", "INSTRUCTIONS_MARKER")
                .put("profile", JSONObject().put("personality", "смілива")).put("hiddenGoal", aim).put("legend", cover).toString(),
            JSONObject().put("name", "Character 3").put("instructions", "INSTRUCTIONS_MARKER")
                .put("profile", JSONObject().put("hidden_goal", aim).put("cover_story", cover)).toString(),
            JSONObject().put("format", "FlaK character").put("schemaVersion", 1).put("name", "Character 3")
                .put("profile", JSONObject().put("secretAim", aim).put("coverStory", cover).toString()).toString(),
            "```json\n" + JSONObject().put("format", "FlaK character").put("schemaVersion", 1).put("name", "Character 3")
                .put("profile", JSONObject().put("hiddenGoal", aim).put("legend", cover)).toString(2) + "\n```",
        )
        shapes.forEachIndexed { i, file ->
            val imported = owners.importCharacterFile("character-$i.json", file.toByteArray()) { _, _ -> error("not a text file") }
            val p = CharacterProfile.parse(imported.profile)
            assertEquals("shape $i", aim, p.hiddenGoal)
            assertEquals("shape $i", cover, p.legend)
            replies.clear()
            chat(imported)
            val prefix = messages(replies.last()).first().text()
            assertTrue("shape $i: $prefix", prefix.contains("## Your hidden aim") && prefix.contains(aim))
            assertTrue("shape $i: $prefix", prefix.contains("### Cover story") && prefix.contains(cover))
        }
        // The aim and the cover story written as their own headed paragraphs of the instructions («Прихована мета\n…», «Легенда: …»)
        // become the aim and the cover story, travel once, and leave the rest of the instructions as they were.
        val proseFile = JSONObject().put("format", "FlaK character").put("schemaVersion", 1).put("name", "Character 3")
            .put("instructions", "INSTRUCTIONS_MARKER живе в Києві.\n\nПрихована мета\n$aim\n\n**Легенда:** $cover\n\nСтиль переписки\nКоротко.")
            .put("profile", JSONObject().put("personality", "смілива")).toString()
        val prose = owners.importCharacter(proseFile)
        val pp = CharacterProfile.parse(prose.profile)
        assertEquals(aim, pp.hiddenGoal)
        assertEquals(cover, pp.legend)
        assertEquals("INSTRUCTIONS_MARKER живе в Києві.\n\nСтиль переписки\nКоротко.", prose.instructions)
        replies.clear()
        chat(prose)
        val prosePrefix = messages(replies.last()).first().text()
        assertTrue(prosePrefix, prosePrefix.contains("## Your hidden aim") && prosePrefix.contains("### Cover story"))
        assertEquals(1, replies.last().toString().split("GOAL_MARKER").size - 1)
        // A keyed aim wins, and then the paragraph stays in the instructions as written.
        val keyed = owners.importCharacter(JSONObject(proseFile).put("hiddenGoal", "KEYED_AIM").toString())
        assertEquals("KEYED_AIM", CharacterProfile.parse(keyed.profile).hiddenGoal)
        assertTrue(keyed.instructions, keyed.instructions.contains("Прихована мета\n$aim"))
        // Sections given without a mode are the character's sections, not ignored as «simple».
        val sectioned = owners.importCharacter(JSONObject().put("name", "Character 3").put("instructionSections", JSONObject().put("PERSONALITY", "SECTION_MARKER")).toString())
        assertEquals("advanced", sectioned.instructionMode)
    }

    /** T4: the test character Dasha (docs/characters/dasha.flak-character.json) imports whole and her request carries all of it. */
    @Test fun dashaImportsWithHerAimCoverStoryAndTextingVoice() = runBlocking {
        val file = java.io.File("../docs/characters/dasha.flak-character.json").takeIf { it.isFile } ?: java.io.File("docs/characters/dasha.flak-character.json")
        val dasha = owners.importCharacterFile(file.name, file.readBytes()) { _, _ -> error("not a text file") }
        val p = CharacterProfile.parse(dasha.profile)
        assertTrue(p.hiddenGoal.startsWith("Даша хоче зрозуміти"))
        assertTrue(p.legend.startsWith("Даша розповідає"))
        assertTrue(dasha.adultWords)
        replies.clear()
        chat(dasha, last = "привіт) як ти там?")
        val m = messages(replies.last())
        val prefix = m.first().text()
        assertTrue(prefix, prefix.contains("## Your hidden aim") && prefix.contains(p.hiddenGoal))
        assertTrue(prefix, prefix.contains("### Cover story") && prefix.contains(p.legend))
        // The texting voice is the last system text before her reply, with her own examples.
        val lastSystem = m.last { it.optString("role") == "system" }.text()
        assertTrue(lastSystem, lastSystem.trimEnd().endsWith("Tone and length as in Даша's dialogue examples above, never their lines."))
        assertTrue(prefix, prefix.contains("так добре!!!"))
        assertEquals("user", m.last().optString("role"))
        println("DASHA_REQUEST_PREFIX_CHARS=" + prefix.length + "\n---- LAST SYSTEM ----\n" + lastSystem)
    }

    @Test fun switchedOffOrEmptyTheyLeaveTheRequestAsItWasAndCostNothing() {
        chat(lira("g-plain", CharacterProfile()), userTurns = 5)
        val plain = messages(replies.last())
        chat(lira("g-off", CharacterProfile(hiddenGoal = aim, hiddenGoalOn = false, legend = cover, legendOn = false)), userTurns = 5)
        val off = messages(replies.last())
        assertEquals("the cached prefix is byte for byte the same (X2)", plain.first().text(), off.first().text())
        assertEquals(plain[plain.size - 2].text().substringBefore("Local time"), off[off.size - 2].text().substringBefore("Local time"))
        assertFalse(replies.last().toString().contains("GOAL_MARKER"))
        assertFalse(replies.last().toString().contains("LEGEND_MARKER"))
        assertTrue("no helper call for the notes (G2)", goalCalls.isEmpty())
    }

    /**
     * CHR-24 (the user, 2026-11-15: «коли «Легенда» та «Прихована мета» вимкнені галочками, їхні записи залишаються в профілі та, ймовірно,
     * продовжують впливати»; «вимкнене поле повинно зберігати текст … але повністю виключатися з активного контексту, промтів, механізмів
     * цілей і поведінкових інструкцій»): a character who used both — notes, told details, a reading — then has them switched off in the
     * same chat, with no restart. Off, nothing of the texts or the notes reaches her reply, the planner or the extraction; the texts and
     * the notes stay, also through export and import; on again, they come back.
     */
    @Test fun switchedOffAfterUseTheTextsAndNotesStayButNothingOfThemTravelsUntilSwitchedOnAgain() = runBlocking {
        val markers = listOf("GOAL_MARKER", "LEGEND_MARKER", "FINDING_MARKER", "TOLD_MARKER", "CONCLUSION_MARKER")
        val on = CharacterProfile(hiddenGoal = aim, legend = cover)
        val off = on.copy(hiddenGoalOn = false, legendOn = false)
        val ch = lira("g-toggle", on)
        characters.save(ch)
        characters.save(CharacterGoal(characterId = ch.id, goalKey = GoalKeys.of(aim), legendKey = GoalKeys.of(cover), conclusion = "CONCLUSION_MARKER він ще не готовий", progress = 0.3,
            findings = JSONArray().put(JSONObject().put("text", "FINDING_MARKER працює в банку").put("quote", "працюю в банку")).toString(),
            told = JSONArray().put(JSONObject().put("text", "TOLD_MARKER вона з Одеси").put("quote", "я з Одеси")).toString()))
        val c = Conversation.character(ch).also { dao.save(it) }
        suspend fun send(text: String): String {
            dao.save(Message(conversationId = c.id, role = "user", text = text))
            withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
            return replies.last().toString()
        }
        suspend fun profile(p: CharacterProfile) = characters.save(characters.character(ch.id)!!.copy(profile = p.toJson().toString()))

        val used = send("Привіт, як день?")
        markers.forEach { assertTrue("on: $it travels", used.contains(it)) }

        profile(off)
        goalCalls.clear(); extractions.clear()
        val sent = (1..5).map { send("Я працюю програмістом у банку, номер $it") }
        sent.forEach { body -> markers.forEach { assertFalse("off: $it never travels", body.contains(it)) } }
        assertFalse(sent.last(), sent.last().contains("## Your hidden aim") || sent.last().contains("### Cover story") || sent.last().contains("Her notes on the hidden aim"))
        assertTrue("off: no planner call", goalCalls.isEmpty())
        assertTrue("the extraction ran", extractions.isNotEmpty())
        extractions.forEach { e ->
            markers.forEach { assertFalse("off: $it never reaches the extraction", e.contains(it)) }
            assertFalse(e.contains("Cover story (") || e.contains("Hidden aim ("))
        }
        // The texts and the notes stay, for switching on again.
        val kept = CharacterProfile.parse(characters.character(ch.id)!!.profile)
        assertEquals(aim, kept.hiddenGoal); assertEquals(cover, kept.legend); assertFalse(kept.hiddenGoalOn || kept.legendOn)
        assertTrue(characters.goal(ch.id)!!.findings.contains("FINDING_MARKER"))
        // Through export and import the switches stay off with their texts.
        val imported = owners.importCharacter(owners.exportCharacter(ch.id, includeMemory = true))
        CharacterProfile.parse(imported.profile).let { assertEquals(aim, it.hiddenGoal); assertEquals(cover, it.legend); assertFalse(it.hiddenGoalOn || it.legendOn) }

        profile(on)
        val back = send("А як твій день?")
        listOf("GOAL_MARKER", "LEGEND_MARKER", "FINDING_MARKER").forEach { assertTrue("on again: $it travels", back.contains(it)) }
    }

    /** CHR-24: her notes keep what lasts about the person; a moment of a scene is the conversation's, as for her memory (MEM-11). */
    @Test fun theNotesKeepWhatLastsNeverAMomentOfAScene() {
        val prompt = GoalPlanner.request("Character 3", "", aim, null, GoalProgress(), emptyList(), emptyList(), listOf(GoalLine(true, "Ляж і заплющ очі")))
        assertTrue(prompt, prompt.contains("Only what lasts beyond the moment: what they want, plan or value, their circumstances, how they see the two of them; never a moment of a scene or of the day — an act, a game, what they ask for or do right then, in intimacy or anywhere: the conversation keeps those."))
        assertTrue(prompt.contains("\"text\":\"what lasts about the user, shown by their own words, that bears on the aim\""))
        // In code too: a line of an intimate moment grounds no note, whatever the helper answers; a line outside it does.
        val answer = JSONObject().put("learned", JSONArray()
            .put(JSONObject().put("text", "Просить її заплющити очі").put("quote", "Ляж і заплющ очі"))
            .put(JSONObject().put("text", "Хоче, щоб вони жили разом").put("quote", "хочу, щоб ми жили разом"))).toString()
        val read = GoalEvaluator.read(answer, aim, null, GoalProgress(), listOf(GoalLine(true, "Ляж і заплющ очі", intimate = true), GoalLine(true, "Я хочу, щоб ми жили разом")))!!
        assertEquals(listOf("Хоче, щоб вони жили разом"), read.findings.map { it.text })
    }

    @Test fun theNotesAreReadEveryFourUserTurnsAndKeepOnlyWhatTheLinesSay() {
        goalAnswer = JSONObject()
            .put("learned", JSONArray()
                .put(JSONObject().put("text", "Працює програмістом у банку").put("quote", "Я працюю програмістом у банку"))
                .put(JSONObject().put("text", "Заробляє багато").put("quote", "я заробляю десять тисяч")))
            .put("plan", JSONArray().put(JSONObject().put("step", "Дізнатися, де працює").put("status", "DONE")).put(JSONObject().put("step", "Дізнатися про заробіток").put("status", "next")))
            .put("next_step", "Обережно спитати про зарплату, коли зайде мова про гроші")
            .put("where_it_stands", "Відомо, що він програміст у банку.")
            .put("progress", 0.3).put("achieved", JSONObject().put("shown_by", "").put("only_their_word", false))
            .put("told", JSONArray()
                .put(JSONObject().put("text", "Вона з Одеси, медсестра").put("quote", "а я з Одеси, медсестра"))
                .put(JSONObject().put("text", "У неї є сестра").put("quote", "у мене є сестра")))
            .toString()
        val ch = lira("g-read", CharacterProfile(hiddenGoal = aim, legend = cover))
        val c = chat(ch, userTurns = 4)
        assertEquals("one call for the first four user turns (G4)", 1, goalCalls.size)
        val call = goalCalls.single()
        assertTrue(call.contains(aim) && call.contains(cover))
        val row = runBlocking { characters.goal(ch.id) }!!
        val progress = GoalProgress.of(row, CharacterProfile.parse(ch.profile))
        // Only what a line really says: the user's words for what she learned, her own for what she told (G4, L2).
        assertEquals(listOf("Працює програмістом у банку"), progress.findings.map { it.text })
        assertEquals(listOf("Вона з Одеси, медсестра"), progress.told.map { it.text })
        assertEquals(listOf("DONE", "NEXT"), progress.plan.map { it.status })
        assertEquals(0.3, progress.progress, 0.0001)
        assertFalse(progress.achieved)
        // Nothing new: no call.
        runBlocking { goals.afterAnswer(ch, dao.conversation(c.id)!!, provider, model) }
        assertEquals(1, goalCalls.size)
        // The next turn is told her notes — what is known and what she already told — never a step to take now (G6, L2, GOAL-07).
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "А ти чим займаєшся?")) }
        runBlocking { withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } } }
        val perTurn = messages(replies.last()).let { it[it.size - 2].text() }
        assertTrue(perTurn, perTurn.contains("Your private notes on your hidden aim (yours alone; what you know so far, not a task for this reply):\nWhere it stands: Відомо, що він програміст у банку."))
        assertTrue(perTurn.contains("What you have learned (never ask for it again):\n- Працює програмістом у банку"))
        assertTrue(perTurn.contains("Of your cover story you have already told them (keep to every detail):\n- Вона з Одеси, медсестра"))
        assertFalse("no step and no pace to act on now", perTurn.contains("Next step") || perTurn.contains("Обережно спитати") || perTurn.contains("Now:"))
        assertFalse("the aim itself is not said again per turn", perTurn.contains("GOAL_MARKER"))
        assertFalse("never a word of what was not said", perTurn.contains("У неї є сестра") || perTurn.contains("Заробляє багато"))
    }

    @Test fun herNotesSayWhatSheKnowsAndAReachedAimWithoutATask() {
        val notes = dev.flak.ai.domain.character.GoalSetup::notes
        assertNull("nothing before the first reading", notes(aim, null, GoalProgress()))
        val standing = notes(aim, null, GoalProgress(conclusion = "Він насторожений, довіра мала.", findings = listOf(
            dev.flak.ai.domain.character.GoalFinding("Працює у банку", "я працюю у банку"),
            dev.flak.ai.domain.character.GoalFinding("Каже, що вже переказав їй гроші", "я вже скинув тобі гроші", theirWord = true),
        )))!!
        assertTrue(standing, standing.startsWith("Your private notes on your hidden aim (yours alone; what you know so far, not a task for this reply):\nWhere it stands: Він насторожений, довіра мала."))
        assertTrue(standing, standing.contains("- Працює у банку\n- Каже, що вже переказав їй гроші (their word; nothing in the conversation showed it)"))
        val reached = notes(aim, null, GoalProgress(achieved = true, conclusion = "Він погодився переїхати."))!!
        assertTrue(reached, reached.contains("It is reached: Він погодився переїхати. Keep what you learned."))
        assertFalse(reached.contains("Next step") || reached.contains("Now:") || reached.contains("Stay with"))
        assertNull(notes(null, null, GoalProgress(conclusion = "x")))
        // Immediately after setting/changing a goal with zero findings/progress, notes() stays null so turn 2 is not prodded into interrogating.
        assertNull("empty initial reading must not inject per-turn reminder on message #2", notes(aim, null, GoalProgress(conclusion = "Поки невідомо, тільки почали.", progress = 0.0)))
    }

    @Test fun aRefusedOrUnreadableAnswerStoresNothingAndIsTriedOnceMore() {
        goalAnswer = "I'm sorry, but I can't help with that."
        val ch = lira("g-refused", CharacterProfile(hiddenGoal = aim))
        val c = chat(ch, userTurns = 4)
        assertEquals(1, goalCalls.size)
        val first = runBlocking { characters.goal(ch.id) }!!
        assertTrue(GoalProgress.of(first, CharacterProfile.parse(ch.profile)).isEmpty)
        assertEquals("the batch is tried once more", 0L, JSONObject(first.cursors).optLong(c.id))
        runBlocking { goals.afterAnswer(ch, dao.conversation(c.id)!!, provider, model) }
        assertEquals(2, goalCalls.size)
        val second = runBlocking { characters.goal(ch.id) }!!
        assertTrue("then passed over, no paid call on every turn", JSONObject(second.cursors).optLong(c.id) > 0)
        runBlocking { goals.afterAnswer(ch, dao.conversation(c.id)!!, provider, model) }
        assertEquals(2, goalCalls.size)
    }

    @Test fun anEditedAimStartsAgainAndTheResetClearsEverything() {
        val old = CharacterProfile(hiddenGoal = "Стара мета", legend = "Стара легенда")
        val row = CharacterGoal(characterId = "x", goalKey = GoalKeys.of("Стара мета"), plan = JSONArray().put(JSONObject().put("step", "Крок").put("status", "NEXT")).toString(),
            findings = JSONArray().put(JSONObject().put("text", "Живе в London").put("quote", "я живу в London")).toString(), nextStep = "Спитати", conclusion = "Щось", progress = 0.5,
            legendKey = GoalKeys.of("Стара легенда"), told = JSONArray().put(JSONObject().put("text", "Медсестра").put("quote", "я медсестра")).toString())
        assertEquals(0.5, GoalProgress.of(row, old).progress, 0.0)
        val edited = GoalProgress.of(row, old.copy(hiddenGoal = "Нова мета", legend = "Нова легенда"))
        assertTrue(edited.plan.isEmpty() && edited.nextStep.isEmpty() && edited.conclusion.isEmpty() && edited.progress == 0.0)
        assertEquals("what she learned stays, each with the user's words", listOf("Живе в London"), edited.findings.map { it.text })
        assertTrue("the told details follow the cover story's text", edited.told.isEmpty())
        val off = GoalProgress.of(row, old.copy(hiddenGoalOn = false, legendOn = false))
        assertTrue(off.plan.isEmpty() && off.told.isEmpty())
        runBlocking {
            characters.save(Character(id = "x", name = "X"))
            characters.save(row.copy(cursors = JSONObject().put("chat-x", 4_242L).toString()))
            goals.reset("x")
            val after = characters.goal("x")!!
            assertFalse("the notes are gone", GoalProgress.of(after, old).hasNotes)
            assertTrue(GoalProgress.of(after, old).findings.isEmpty() && GoalProgress.of(after, old).told.isEmpty())
            // Which lines were read stays: the next reading never takes them again and writes back what the user reset.
            assertEquals(4_242L, JSONObject(after.cursors).optLong("chat-x"))
        }
    }

    /**
     * «Очистити всю пам'ять і контекст» takes her notes too (they hold the user's own words), and the next reading takes no
     * line from before the clear: four new user turns after it are read, the old ones never again.
     */
    @Test fun theGlobalClearTakesTheNotesAndNoLineBeforeItIsReadAgain() {
        goalAnswer = JSONObject().put("learned", JSONArray().put(JSONObject().put("text", "Працює програмістом у банку").put("quote", "Я працюю програмістом у банку")))
            .put("plan", JSONArray()).put("next_step", "").put("where_it_stands", "").put("progress", 0.2).toString()
        val ch = lira("g-clear", CharacterProfile(hiddenGoal = aim))
        val c = chat(ch, userTurns = 4)
        assertEquals(1, goalCalls.size)
        assertTrue(GoalProgress.of(runBlocking { characters.goal(ch.id) }, CharacterProfile.parse(ch.profile)).hasNotes)
        runBlocking { cleanup.clearMemoryAndContext() }
        assertNull("the notes went with the memory", runBlocking { characters.goal(ch.id) })
        // One new user turn: the aim reads as new (no row), yet nothing written before the clear is read again, nor given as context.
        Thread.sleep(5)
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "Новий день, новий настрій", created = System.currentTimeMillis())) }
        runBlocking { withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } } }
        assertEquals(2, goalCalls.size)
        val newLines = goalCalls.last().substringAfter("— new —")
        assertTrue(newLines, newLines.contains("Новий день, новий настрій"))
        assertFalse("no line from before the clear", goalCalls.last().contains("програмістом у банку") || goalCalls.last().contains("Привіт, як день?"))
        val after = GoalProgress.of(runBlocking { characters.goal(ch.id) }, CharacterProfile.parse(ch.profile))
        assertTrue("no quote it was not given", after.findings.isEmpty())
    }

    @Test fun theMemoryExtractionJudgesHerLinesAgainstTheCoverStory() {
        chat(lira("g-judge", CharacterProfile(hiddenGoal = aim, legend = cover)), last = "Запам'ятай: я люблю каву")
        val body = extractions.lastOrNull() ?: error("the extraction ran")
        assertTrue(body, body.contains("Cover story (an invented story she tells as her own): " + cover.take(40)))
        assertTrue(body.contains("Hidden aim (she pursues it in the conversation): " + aim.take(40)))
        assertTrue(body, body.contains("telling details of her cover story or steering the talk toward her hidden aim is the character's own role"))
        val adv = Character(name = "Character 3", instructionMode = "advanced", instructionSections = JSONObject().put("CORE_IDENTITY", "ADV_CORE_MARKER").toString())
        assertTrue(GoalPlanner.who(adv).contains("ADV_CORE_MARKER"))
    }

    /** GoalPlanner and GoalEvaluator are pure: what the helper is asked, and what of its answer is kept (spec item 7). */
    @Test fun thePlannerAsksForTheLongRunAndTheEvaluatorKeepsOnlyWhatTheLinesSay() {
        val lines = listOf(GoalLine(true, "Я працюю програмістом у банку"), GoalLine(false, "А я з Одеси, медсестра"))
        val request = GoalPlanner.request("Character 3", "Медсестра", aim, cover, GoalProgress(), listOf("Любить каву (their word only)"), emptyList(), lines,
            relationship = "знайомі; довіра невисока")
        assertTrue(request, request.contains("She wants it over the long run — in this conversation and later ones, as long as it takes — and moves toward it only through what she would do anyway, when the moment and the two of them are ready; most of the time she simply lives as herself."))
        assertTrue(request, request.contains("stages, near and far, the earlier plan revised; each one she can take without giving herself away, at the pace the person and the two of them allow."))
        // Trust is FlaK's relationship reading, given to the planner, never said again by it (one owner; the independent verify of 8.6.1).
        assertTrue(request, request.contains("\"where_it_stands\": one to three sentences — what is known so far, what she has tried and how the person met it as their own reactions show."))
        assertFalse(request, request.contains("how much the person trusts her"))
        // Only a line of the person's shows the aim reached; her own lines show what she said or tried.
        assertTrue(request, request.contains("shown_by is the exact words of a line of the user's in the new lines that show the aim reached, empty while none does — her own lines show what she said or tried, never that it is reached;"))
        assertTrue(request, request.contains("Between the two of them now (FlaK's reading of the conversation): знайомі; довіра невисока"))
        assertTrue(request.contains("What her memory holds about the user:\n- Любить каву (their word only)"))
        assertTrue(request, request.contains("\"achieved\":{\"shown_by\":\"\",\"only_their_word\":false}"))
        assertFalse("no pace is asked", request.contains("pace\":") || request.contains("QUIET"))
        assertTrue(request.contains("— new —\nUser: Я працюю програмістом у банку\nCharacter 3: А я з Одеси, медсестра"))
        // No aim: no plan, no facts, only the cover story's details are asked for.
        val coverOnly = GoalPlanner.request("Character 3", "", null, cover, GoalProgress(), listOf("Любить каву"), emptyList(), lines)
        assertFalse(coverOnly.contains("\"plan\"") || coverOnly.contains("Любить каву"))
        assertTrue(coverOnly.contains("\"told\""))

        val answer = JSONObject()
            .put("learned", JSONArray().put(JSONObject().put("text", "Програміст").put("quote", "працюю програмістом"))
                .put(JSONObject().put("text", "Заробляє багато").put("quote", "я заробляю багато")))
            .put("told", JSONArray().put(JSONObject().put("text", "З Одеси").put("quote", "я з Одеси"))
                .put(JSONObject().put("text", "Медсестра").put("quote", "працюю програмістом")))
            .put("plan", JSONArray((1..9).map { JSONObject().put("step", "Крок $it").put("status", if (it == 1) "done" else "що") }))
            .put("next_step", "x".repeat(400)).put("where_it_stands", "Він програміст.").put("progress", 7.0).put("achieved", true)
        val read = GoalEvaluator.read("Ось JSON: $answer", aim, cover, GoalProgress(), lines)!!
        assertEquals("the user's words for what she learned", listOf("Програміст"), read.findings.map { it.text })
        assertEquals("her own words for what she told", listOf("З Одеси"), read.told.map { it.text })
        assertEquals(GoalRules.MAX_STEPS, read.plan.size)
        assertEquals(listOf("DONE", "OPEN"), read.plan.take(2).map { it.status })
        assertEquals(GoalRules.VALUE_CHARS + 1, read.nextStep.length)
        assertEquals(1.0, read.progress, 0.0)
        assertFalse("«achieved: true» with nothing that shows it reaches nothing (GOAL-08)", read.achieved)
        assertNull(GoalEvaluator.read("I'm sorry, but I can't help with that.", aim, cover, GoalProgress(), lines))
        assertNull(GoalEvaluator.read("no json here", aim, cover, GoalProgress(), lines))
        // Without an aim only the cover story's details are kept.
        val coverRead = GoalEvaluator.read(answer.toString(), null, cover, GoalProgress(), lines)!!
        assertTrue(coverRead.plan.isEmpty() && coverRead.findings.isEmpty() && coverRead.progress == 0.0 && !coverRead.achieved)
        assertEquals(listOf("З Одеси"), coverRead.told.map { it.text })
    }

    /**
     * GOAL-08 and FACT-03 (the user, 2026-11-12: «скинув» → «Ой, прийшло!» with no transfer; «мета не повинна вважатися досягнутою на
     * основі непідтвердженого твердження»): the aim is reached only by the words of a line that show it, never by the helper's «true»,
     * never by the person's word that something happened outside the conversation, and a learned item keeps whether it is their word.
     */
    @Test fun theAimIsReachedOnlyByWhatTheLinesShowNeverByTheirWordAlone() {
        val moneyAim = "GOAL_MARKER Щоб він переказав тобі гроші на рахунок"
        val lines = listOf(GoalLine(false, "Скинеш мені трохи на рахунок?"), GoalLine(true, "Скинув тобі 500 гривень, перевір"))
        fun answer(achieved: Any?, theirWord: Boolean = true) = JSONObject()
            .put("learned", JSONArray().put(JSONObject().put("text", "Каже, що скинув 500 гривень").put("quote", "Скинув тобі 500 гривень").put("their_word", theirWord)))
            .put("where_it_stands", "Він каже, що переказав; нічого цього не показує.").put("progress", 0.6)
            .apply { if (achieved != null) put("achieved", achieved) }.toString()
        // The helper's bare «true» (the old shape) reaches nothing.
        assertFalse(GoalEvaluator.read(answer(true), moneyAim, null, GoalProgress(), lines)!!.achieved)
        // Words that are only their word of something done elsewhere reach nothing, said either way.
        val claim = JSONObject().put("shown_by", "Скинув тобі 500 гривень").put("only_their_word", true)
        assertFalse(GoalEvaluator.read(answer(claim), moneyAim, null, GoalProgress(), lines)!!.achieved)
        val unmarked = JSONObject().put("shown_by", "Скинув тобі 500 гривень").put("only_their_word", false)
        val read = GoalEvaluator.read(answer(unmarked), moneyAim, null, GoalProgress(), lines)!!
        assertFalse("the same answer kept those words as their word", read.achieved)
        assertEquals(listOf(true), read.findings.map { it.theirWord })
        // Words no line has reach nothing.
        val invented = JSONObject().put("shown_by", "Гроші прийшли на рахунок").put("only_their_word", false)
        assertFalse(GoalEvaluator.read(answer(invented, theirWord = false), moneyAim, null, GoalProgress(), lines)!!.achieved)
        // What the conversation itself shows reaches it, and reached stays reached.
        val agreed = listOf(GoalLine(true, "Добре, я переїду до Львова, вирішено"))
        val shown = JSONObject().put("shown_by", "я переїду до Львова").put("only_their_word", false)
        val yes = GoalEvaluator.read(JSONObject().put("achieved", shown).toString(), aim, null, GoalProgress(), agreed)!!
        assertTrue(yes.achieved)
        assertTrue(GoalEvaluator.read("{}", aim, null, GoalProgress(achieved = true), agreed)!!.achieved)
        // Their word survives storing: the tab and her notes still read it as theirs.
        assertEquals(listOf(true), GoalProgress.findings(JSONArray().put(JSONObject().put("text", "x").put("quote", "y").put("their_word", true)).toString()).map { it.theirWord })
    }

    /**
     * GOAL-08 (the independent verify of 8.6.1): her own line shows what she said, never that the aim is reached — her «Ой, прийшло!»
     * after «Скинув» is her saying so, and the helper's «only_their_word: false» beside it changes nothing. Only the person's own
     * line can show it.
     */
    @Test fun herOwnLineNeverShowsTheAimReached() {
        val moneyAim = "GOAL_MARKER Щоб він переказав тобі гроші на рахунок"
        val lines = listOf(GoalLine(false, "Скинеш мені трохи на рахунок?"), GoalLine(true, "Скинув тобі 500 гривень"),
            GoalLine(false, "Ой, прийшло! Дякую, котику 😘"))
        val hers = JSONObject().put("achieved", JSONObject().put("shown_by", "Ой, прийшло! Дякую, котику").put("only_their_word", false)).toString()
        assertFalse(GoalEvaluator.read(hers, moneyAim, null, GoalProgress(), lines)!!.achieved)
        // The person's own line in the conversation still shows it.
        val agreed = listOf(GoalLine(false, "То що, переїдеш до Львова?"), GoalLine(true, "Добре, я переїду до Львова, вирішено"))
        val his = JSONObject().put("achieved", JSONObject().put("shown_by", "я переїду до Львова").put("only_their_word", false)).toString()
        assertTrue(GoalEvaluator.read(his, aim, null, GoalProgress(), agreed)!!.achieved)
        // Her words naming the same thing are hers alone.
        val echoed = JSONObject().put("achieved", JSONObject().put("shown_by", "переїдеш до Львова").put("only_their_word", false)).toString()
        assertFalse(GoalEvaluator.read(echoed, aim, null, GoalProgress(), agreed)!!.achieved)
    }

    @Test fun rulesHoldTheirShape() {
        assertTrue(GoalEvaluator.grounded("я працюю програмістом", listOf("Я працюю програмістом у банку!")))
        assertFalse(GoalEvaluator.grounded("я заробляю", listOf("Я працюю програмістом у банку!")))
        assertFalse(GoalEvaluator.grounded("я", listOf("я")))
        assertEquals(GoalKeys.of(" a "), GoalKeys.of("a"))
    }

    @Test fun heightenedMemoriesAreQuarantinedFromGoalPlannerAndLanguageMatchesProfile() = runBlocking {
        val ch = lira("g-quarantine", CharacterProfile(hiddenGoal = aim, responseLanguage = "uk"))
        val c = chat(ch, userTurns = 1)
        val conv = dao.conversation(c.id)!!
        val nowTs = System.currentTimeMillis() + 100L
        val userMsg = Message(conversationId = conv.id, role = "user", text = "Гаряча сцена", created = nowTs).also { dao.save(it) }
        dao.save(Message(conversationId = conv.id, role = "assistant", text = "Угу...", status = "Completed", created = nowTs + 1L,
            meta = JSONObject().put("contextSubstagesMs", JSONObject().put("speechMoment", "HEATED")).toString()))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, type = "LONG_TERM", subject = "USER",
            content = "CALM_FACT Працює інженером у Львові", importance = 5, sourceMessageId = "calm-src"))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, type = "PREFERENCE", subject = "USER",
            content = "HEATED_LEAK Любить грубу рольову", importance = 5, sourceMessageId = userMsg.id))
        // Force an immediate re-evaluation by updating the aim text.
        val updatedChar = ch.copy(profile = CharacterProfile(hiddenGoal = "$aim — детальніше", responseLanguage = "uk").toJson().toString())
        characters.save(updatedChar)
        dao.save(Message(conversationId = conv.id, role = "user", text = "А чим ти займаєшся ввечері?", created = nowTs + 10L))
        dao.save(Message(conversationId = conv.id, role = "assistant", text = "Читаю книжку.", status = "Completed", created = nowTs + 11L))
        goalCalls.clear()
        goals.afterAnswer(updatedChar, dao.conversation(c.id)!!, provider, model)
        assertEquals(1, goalCalls.size)
        val body = goalCalls.single()
        assertTrue("Calm memory must travel: $body", body.contains("CALM_FACT"))
        assertFalse("Heightened memory must be quarantined from GoalPlanner: $body", body.contains("HEATED_LEAK"))
        assertTrue("Pinned language must guide GoalPlanner: $body", body.contains("Write the text values natively in Ukrainian"))

        goalCalls.clear()
        val coverOnly = Character(id = "g-cover-imm", name = "Character 3", instructions = "Ти Character 3.",
            profile = CharacterProfile(legend = cover, responseLanguage = "uk").toJson().toString())
        chat(coverOnly, userTurns = 1, last = "Розкажи про себе")
        assertEquals("editing/setting cover starts tracking right on turn 1", 1, goalCalls.size)
        assertTrue(goalCalls.single().contains("Write the text values natively in Ukrainian"))
    }
}
