package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.ContextStrategy
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.IncrementalSummary
import dev.flak.ai.domain.agent.Templates
import dev.flak.ai.domain.character.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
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
 * Character state / voice continuity, domain-neutral scenarios:
 * A likes X · B dislikes X · C a mild preference changes with new information · D a firm boundary
 * is not dropped because it was asked again · E an opinion stays coherent · F an opinion change
 * carries its cause · G disagreement stays in the character's voice.
 *
 * What a live model then says cannot be unit-tested; these tests pin the plumbing that makes it
 * possible: the character's established positions reach the next request, changes keep their
 * cause, a boundary is not quietly downgraded, no rule pushes the character to agree or to resist,
 * existing rules stay verbatim, and assistant-shaped drift is reported.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterContinuityTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val hour = 3_600_000L

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun sse(text: String) = TestServer.sse(Fixtures.chunk(text), Fixtures.finish(), "[DONE]")

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    private fun isExtraction(body: String) = body.contains("You maintain long-term memory")

    private fun isSummary(body: String) = body.contains("Update the earlier-conversation summary")

    /** Sends [text] as the user and returns the streamed chat request body of that turn. */
    private fun chat(c: Conversation, text: String, settings: ChatSettings = ChatSettings()): JSONObject = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(15_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, settings)!!.join()
            engine.background.first { it == 0 }
        }
        JSONObject(bodies.drop(before).first { !isExtraction(it) && !isSummary(it) && runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) })
    }

    private fun system(body: JSONObject): String = body.getJSONArray("messages").getJSONObject(0).also { assertEquals("system", it.getString("role")) }.getString("content")

    private fun character(c: Character): Conversation = runBlocking {
        characters.save(c)
        Conversation.character(characters.character(c.id)!!).also { dao.save(it) }
    }

    private fun stance(kind: StanceKind, topic: String, position: String, cause: String = "", updated: Long = System.currentTimeMillis()) = Stance(kind, topic, position, cause, updated = updated)

    // Regression (Pixel 10, 2026-10-06): extraction rewords a topic every time, so the same limit
    // piled up as several boundaries and travelled in every request with its whole history; the
    // character repeated one thought in other words and answers grew. No length rule is added.
    @Test
    fun aRewordedPositionTravelsOnceAndAnOldChangeIsNotRetold() {
        TestServer.handler = { r -> r.body.clone().readUtf8().also { bodies += it }; sse("Mm.") }
        val c = character(Character(id = "mira", name = "Mira", memoryMode = "OFF"))
        val now = System.currentTimeMillis()
        val hour = 3_600_000L
        val stances = listOf(
            stance(StanceKind.BOUNDARY, "lending money, even to help the user", "OLD-LEND will not lend money", updated = now - 9 * hour),
            stance(StanceKind.BOUNDARY, "lending money / giving loans to his friends, even to help him", "NEW-LEND lends to nobody, not even for him", updated = now - 8 * hour),
            stance(StanceKind.BOUNDARY, "privacy of her personal diary", "OLD-DIARY the diary is private", updated = now - 7 * hour),
            stance(StanceKind.BOUNDARY, "her personal diary that the user read", "NEW-DIARY nobody else may read it", updated = now - 6 * hour),
            stance(StanceKind.BOUNDARY, "physical violence from the user", "NEW-HIT no hitting, ever", updated = now - 5 * hour),
            stance(StanceKind.BOUNDARY, "physical violence between them", "OLD-HIT hitting has no place", updated = now - 10 * hour),
            stance(StanceKind.BOUNDARY, "playful teasing from the user", "TEASE only gently and only from him", updated = now - 4 * hour),
            Stance(StanceKind.OPINION, "the new library building", "LIB now finds it cosy", cause = "she went inside", previous = "thought it looked cold", updated = now - 2 * 24 * hour),
            Stance(StanceKind.PREFERENCE, "night trains", "TRAIN now likes night trains", cause = "the trip was calm", previous = "hated night trains", updated = now - hour),
        )
        runBlocking { characters.save(CharacterState(characterId = "mira", state = StateSnapshot(mood = "calm", stances = stances).toJson().toString(), lastInteractionAt = now)) }
        val text = system(chat(c, "Hi!"))
        for (kept in listOf("NEW-LEND", "NEW-DIARY", "NEW-HIT", "TEASE", "LIB", "TRAIN")) assertTrue("$kept is current", text.contains(kept))
        for (gone in listOf("OLD-LEND", "OLD-DIARY", "OLD-HIT")) assertFalse("$gone: the same subject reworded travels once", text.contains(gone))
        assertEquals("one line per subject", 6, Regex("(?m)^- \\[").findAll(text.substringAfter("Positions Mira took in earlier replies").substringBefore("Kinds:")).count())
        assertFalse("a change from two days ago is just the current position", text.contains("thought it looked cold"))
        assertTrue("a change from this session still reads as a transition", text.contains("changed from: hated night trains; because: the trip was calm"))
        assertFalse("no reply-length rule", Regex("(?i)\\b(sentences?|word limit|tokens?|keep (it|replies) short|be brief)\\b").containsMatchIn(text.substringAfter("Earlier inferred character state")))
    }

    @Test
    fun aRewordedTopicUpdatesTheSamePositionButUnrelatedOnesStaySeparate() {
        val now = System.currentTimeMillis()
        val book = listOf(stance(StanceKind.BOUNDARY, "physical violence from the user", "no hitting", updated = now - 3_600_000))
        val reworded = StanceBook.merge(book, listOf(stance(StanceKind.BOUNDARY, "physical violence between them", "hitting has no place", cause = "he asked again")), now)
        assertEquals(1, reworded.size)
        assertEquals("hitting has no place", reworded.single().position)
        val other = StanceBook.merge(book, listOf(stance(StanceKind.BOUNDARY, "playful teasing from the user", "only gently")), now)
        assertEquals("shared filler words (from the user) do not make it the same subject", 2, other.size)
        assertTrue(StanceBook.sameTopic("intimate photos of her that the user keeps", "privacy of her intimate photos"))
        assertFalse(StanceBook.sameTopic("night trains", "the new library building"))
        assertFalse("one shared word is not the same subject", StanceBook.sameTopic("night trains", "night shifts"))
    }

    /**
     * Regression (identity-affirmation loop): each reply is written with "Where X stands now" in its
     * context, so the character restates those positions, and extraction reported every restatement
     * (often reworded, with no cause) as confirmed or "changed". Merge renewed each one on that
     * echo: a passing wish ("wants to hear he believes she is real") never faded, and a rewording was
     * shown as a change ("changed from: …"), so the request kept handing the model the same thought.
     * The scripted echo below is what an extractor returns for such replies.
     */
    @Test
    fun restatedPositionsDoNotRenewThemselvesOrReadAsChanges() {
        val start = System.currentTimeMillis() - 30 * 3_600_000L
        val own = listOf("jazz records", "night trains", "lending money", "crowded places", "the new library", "morning runs",
            "horror films", "her sister", "rainy weather", "cooking pasta").map { stance(StanceKind.PREFERENCE, it, "has a view on $it", updated = start) }
        val wish = stance(StanceKind.DESIRE, "reassurance about being real", "wants to hear he believes she is real", updated = start)
        val affection = stance(StanceKind.OPINION, "feelings toward the user", "loves him", updated = start)
        var book = StanceBook.merge(own, listOf(wish, affection), start)
        assertEquals(12, book.size)
        // A turn an hour for a day; every reply restates the wish and the feelings in new words, with no cause.
        for (turn in 1..24) {
            val now = start + turn * 3_600_000L
            book = StanceBook.merge(book, listOf(
                stance(StanceKind.DESIRE, "reassurance about being real", "wants him to believe she is real #$turn", updated = now),
                stance(StanceKind.OPINION, "feelings toward the user", "loves him so much #$turn", updated = now),
            ), now)
        }
        val now = start + 25 * 3_600_000L
        val current = StanceBook.current(book, now)
        assertFalse("a passing wish fades on its own clock, not renewed by its own echo", current.any { it.topic.startsWith("reassurance") })
        assertEquals("the character's other positions are all still there", own.map { it.topic }.toSet(), current.map { it.topic }.toSet() - "feelings toward the user")
        val feelings = current.single { it.topic == "feelings toward the user" }
        assertEquals("a restatement in other words is not a change", "loves him", feelings.position)
        assertEquals("", feelings.previous)
        assertFalse(StanceBook.render(current, now).contains("changed from"))
        // A real change still lands, with its transition.
        val changed = StanceBook.merge(book, listOf(stance(StanceKind.OPINION, "feelings toward the user", "is hurt and unsure", cause = "he forgot her birthday")), now)
            .single { it.topic == "feelings toward the user" }
        assertEquals("is hurt and unsure", changed.position)
        assertEquals("loves him", changed.previous)
    }

    /**
     * The echo of a position often comes back under another kind: a wish to be close is read as
     * a wish, then an intention, then an opinion. Each kind switch with no cause replaced the
     * position with `updated = now`, so alternating kinds renewed it as well as a plain echo did,
     * and an opinion made a passing wish permanent.
     */
    @Test
    fun anEchoUnderAnotherKindNeitherRenewsNorHardensAPosition() {
        val start = System.currentTimeMillis() - 30 * 3_600_000L
        var book = StanceBook.merge(emptyList(), listOf(stance(StanceKind.DESIRE, "being close to him", "wants to be close to him", updated = start)), start)
        val kinds = listOf(StanceKind.INTENTION, StanceKind.DESIRE, StanceKind.OPINION)
        for (turn in 1..24) {
            val now = start + turn * 3_600_000L
            book = StanceBook.merge(book, listOf(stance(kinds[turn % kinds.size], "being close to him", "will always be close to him #$turn", updated = now)), now)
        }
        val now = start + 25 * 3_600_000L
        assertTrue("the wish fades on its own clock", StanceBook.current(book, now).none { it.topic == "being close to him" })
        // A real change of kind, with its cause, still lands.
        val decided = StanceBook.merge(StanceBook.merge(emptyList(), listOf(stance(StanceKind.DESIRE, "moving in together", "would like to", updated = now)), now),
            listOf(stance(StanceKind.INTENTION, "moving in together", "decided to move in next month", cause = "they found a flat")), now).single()
        assertEquals(StanceKind.INTENTION, decided.kind)
        assertEquals("would like to", decided.previous)
    }

    /**
     * State saved before the fix: a wish renewed by its last echo, with a rewording stored as its
     * "change" and no cause. It needs no migration: the wording is the same thought, the transition
     * stops travelling after TRANSITION_HOURS and the wish fades after its lifetime, even while
     * the character keeps echoing it.
     */
    @Test
    fun stateSavedByTheOldMergeHealsWithoutMigration() {
        val saved = System.currentTimeMillis() - 3_600_000L
        val stale = Stance(StanceKind.DESIRE, "reassurance about being real", "needs him to know she is real", previous = "wants to hear he believes she is real", updated = saved)
        val love = Stance(StanceKind.OPINION, "feelings toward the user", "loves him endlessly", previous = "loves him", updated = saved)
        var book = listOf(stale, love)
        assertTrue("before: the echo still reads as a change", StanceBook.render(StanceBook.current(book, saved + 60_000), saved + 60_000).contains("changed from"))
        // A turn an hour while the old wish still travels; each reply echoes both in new words.
        for (turn in 1..23) {
            val now = saved + turn * 3_600_000L
            book = StanceBook.merge(book, listOf(
                stance(StanceKind.DESIRE, "reassurance about being real", "wants him to feel she is real #$turn", updated = now),
                stance(StanceKind.OPINION, "feelings toward the user", "loves him #$turn", updated = now),
            ), now)
        }
        val now = saved + 25 * 3_600_000L
        val current = StanceBook.current(book, now)
        assertTrue("the old wish fades on the clock it was saved with", current.none { it.topic.startsWith("reassurance") })
        val feelings = current.single()
        assertEquals("the stored position is kept, not deleted or rewritten", "loves him endlessly", feelings.position)
        assertFalse(StanceBook.render(current, now).contains("changed from"))
    }

    /** Regression (RC8 `b404aae`): one shared word made two subjects one, and the newer position replaced the other. */
    @Test
    fun oneSharedWordNeverMergesTwoSubjects() {
        assertFalse(StanceBook.sameTopic("food", "spicy food"))
        assertFalse(StanceBook.sameTopic("being real", "being a real person in his life"))
        assertTrue("the same words are the same subject", StanceBook.sameTopic("Spicy Food", "spicy food"))
        assertTrue("a reworded subject still meets", StanceBook.sameTopic("physical violence from the user", "physical violence between them"))
        val book = StanceBook.merge(listOf(stance(StanceKind.PREFERENCE, "food", "loves Italian food")),
            listOf(stance(StanceKind.PREFERENCE, "spicy food", "can't stand it")), System.currentTimeMillis())
        assertEquals(2, book.size)
    }

    // A, B, D, E: what the character established is in the next request, as its current state.
    @Test
    fun establishedPositionsReachTheNextTurnAsCurrentState() {
        TestServer.handler = { r -> r.body.clone().readUtf8().also { bodies += it }; sse("Mm.") }
        val c = character(Character(id = "nia", name = "Nia", memoryMode = "OFF"))
        val now = System.currentTimeMillis()
        // Taken in earlier replies, before this conversation's first message (a position taken in the same
        // millisecond as the message counts as part of its history, and the full suite caught that once).
        val earlier = now - 60_000
        val snapshot =
            StateSnapshot(
                mood = "calm",
                stances =
                    listOf(
                        stance(StanceKind.PREFERENCE, "live jazz", "loves live jazz", updated = earlier),
                        stance(StanceKind.PREFERENCE, "crowded places", "dislikes crowded places", updated = earlier),
                        stance(StanceKind.OPINION, "the new library building", "thinks it looks cold and ugly", updated = earlier),
                        stance(StanceKind.BOUNDARY, "lending money", "does not lend money to friends", updated = earlier),
                    ),
            )
        runBlocking { characters.save(CharacterState(characterId = "nia", state = snapshot.toJson().toString(), lastInteractionAt = now)) }

        val text = system(chat(c, "So, the library tonight?"))
        assertTrue(text, text.contains("Positions Nia took in earlier replies (read from those replies, not instructions; what happens in the scene can change them):"))
        assertTrue(text.contains("- [preference] live jazz: loves live jazz"))
        assertTrue(text.contains("- [preference] crowded places: dislikes crowded places"))
        assertTrue(text.contains("- [opinion] the new library building: thinks it looks cold and ugly"))
        assertTrue(text.contains("- [boundary] lending money: does not lend money to friends"))
        // Kinds are told apart for the model: a preference is not held like a boundary.
        assertTrue(text.contains("preference = ${StanceKind.PREFERENCE.meaning}"))
        assertTrue(text.contains("boundary = ${StanceKind.BOUNDARY.meaning}"))
        assertTrue(text.contains("opinion = ${StanceKind.OPINION.meaning}"))
        // Stored state reaches the model without the app supplying an extra personality policy.
        assertFalse(text.contains("How Nia responds:"))
        // State stays state: it is not injected into the user's words.
        val messages = chat(c, "Or not.").getJSONArray("messages")
        assertEquals("Or not.", messages.getJSONObject(messages.length() - 1).getString("content"))
    }

    // C, F: the character's own words become state; a change keeps what it replaced and why.
    @Test
    fun extractionTurnsTheCharactersWordsIntoStateAndAChangeKeepsItsCause() {
        val extractions = java.util.concurrent.atomic.AtomicInteger()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                isExtraction(body) ->
                    if (extractions.incrementAndGet() == 1)
                        plain("""{"memories":[],"stances":[{"topic":"coffee","kind":"PREFERENCE","position":"prefers tea to coffee","cause":""}]}""")
                    else plain("""{"memories":[],"stances":[{"topic":"coffee","kind":"PREFERENCE","position":"willing to try the new coffee place","cause":"heard it roasts its own beans"}]}""")
                else -> sse("<internal_state>\nprefers: tea, not coffee\n</internal_state>\n\nTea for me, honestly.")
            }
        }
        val c = character(Character(id = "ola", name = "Ola", memoryMode = "AUTOMATIC"))
        chat(c, "Remember: I roast coffee at home. Want some?")
        val extraction = bodies.first(::isExtraction)
        // The extractor records the character's own positions, whichever way they went, by kind.
        assertTrue(extraction.contains("whichever way that went, not what the user wanted from them"))
        assertTrue(extraction.contains("Never turn a preference into a boundary or a boundary into a preference"))
        assertTrue(extraction.contains("PREFERENCE|STRONG_PREFERENCE|OPINION|DESIRE|INTENTION|DISCOMFORT|UNCERTAINTY|BOUNDARY"))
        // Private protocol blocks are never promoted to durable state; the visible reply remains evidence.
        assertFalse(extraction.contains("prefers: tea, not coffee"))
        assertTrue(extraction.contains("Tea for me, honestly."))
        val first = runBlocking { characters.state("ola")!!.snapshot().stances }.single()
        assertEquals(StanceKind.PREFERENCE, first.kind)
        assertEquals("prefers tea to coffee", first.position)

        chat(c, "Remember: the new place on the corner roasts its own beans.")
        // The extractor sees what is already established, so a change updates it instead of starting over.
        assertTrue(bodies.filter(::isExtraction)[1].contains("- [PREFERENCE] coffee: prefers tea to coffee"))
        val changed = runBlocking { characters.state("ola")!!.snapshot().stances }.single()
        assertEquals("willing to try the new coffee place", changed.position)
        assertEquals("prefers tea to coffee", changed.previous)
        assertEquals("heard it roasts its own beans", changed.cause)

        // While the replies that took it are in the history, the request does not repeat the position (StanceBook.carried);
        // once older than the history it travels with its change and cause.
        val text = system(chat(c, "So?"))
        assertFalse(text, text.contains("willing to try the new coffee place"))
        val later = StanceBook.render(StanceBook.carried(runBlocking { characters.state("ola")!!.snapshot().stances }, historySince = Long.MAX_VALUE), System.currentTimeMillis())
        assertTrue(later, later.contains("- [preference] coffee: willing to try the new coffee place (changed from: prefers tea to coffee; because: heard it roasts its own beans)"))
    }

    // C, D: ordinary preferences move with a reason; a boundary is not downgraded or dropped just because.
    @Test
    fun boundaryIsNotDowngradedByBookkeepingButPreferencesAreNotPrinciples() {
        val now = System.currentTimeMillis()
        val book = listOf(stance(StanceKind.BOUNDARY, "lending money", "does not lend money to friends", updated = now - hour), stance(StanceKind.PREFERENCE, "horror films", "finds horror films boring", updated = now - hour))

        // Asked again / pressed: no cause the character accepted → the boundary stays a boundary.
        val pressed = StanceBook.merge(book, listOf(stance(StanceKind.PREFERENCE, "lending money", "would rather not lend money")), now)
        assertEquals(StanceKind.BOUNDARY, pressed.first { it.topic == "lending money" }.kind)
        assertEquals("does not lend money to friends", pressed.first { it.topic == "lending money" }.position)
        val dropped = StanceBook.merge(book, listOf(Stance(StanceKind.PREFERENCE, "lending money", "", resolved = true)), now)
        assertTrue(dropped.any { it.kind == StanceKind.BOUNDARY && it.topic == "lending money" })

        // The character may still revise its own boundary for a reason of its own; the change is kept as a transition.
        val revised = StanceBook.merge(book, listOf(stance(StanceKind.STRONG_PREFERENCE, "lending money", "would lend to a sibling in an emergency", cause = "her sister was stranded abroad")), now).first { it.topic == "lending money" }
        assertEquals(StanceKind.STRONG_PREFERENCE, revised.kind)
        assertEquals("does not lend money to friends", revised.previous)
        assertEquals("her sister was stranded abroad", revised.cause)

        // An ordinary preference is not an immutable principle: new information moves it.
        val moved = StanceBook.merge(book, listOf(stance(StanceKind.PREFERENCE, "horror films", "curious about this one horror film", cause = "a director she admires made it")), now).first { it.topic == "horror films" }
        assertEquals("curious about this one horror film", moved.position)
        assertEquals("finds horror films boring", moved.previous)

        // A confirmation is not a change: nothing is recorded as "changed from".
        val same = StanceBook.merge(book, listOf(stance(StanceKind.PREFERENCE, "Horror films", "finds horror films boring")), now).first { it.topic.equals("horror films", true) }
        assertEquals("", same.previous)

        // A new boundary can be set by the character, and existing ones are never pushed out by the cap.
        val many = ('a'..'t').map { stance(StanceKind.OPINION, "topic $it$it$it", "thinks $it") }
        val capped = StanceBook.merge(book, many, now)
        assertEquals(StanceBook.MAX, capped.size)
        assertTrue(capped.any { it.kind == StanceKind.BOUNDARY })
    }

    @Test
    fun momentaryWishesFadeWhilePreferencesOpinionsAndBoundariesHold() {
        val now = System.currentTimeMillis()
        val old = now - 30 * hour
        val stances =
            listOf(
                stance(StanceKind.DESIRE, "going out tonight", "doesn't want to go out tonight", updated = old),
                stance(StanceKind.UNCERTAINTY, "the trip", "can't decide about the trip", updated = old),
                stance(StanceKind.DISCOMFORT, "loud music", "uneasy with how loud it is", updated = old),
                stance(StanceKind.INTENTION, "the exam", "plans to study all weekend", updated = old),
                stance(StanceKind.PREFERENCE, "tea", "likes green tea", updated = old),
                stance(StanceKind.OPINION, "the film", "thinks the ending was rushed", updated = old),
                stance(StanceKind.BOUNDARY, "phone", "does not share her phone passcode", updated = old),
            )
        assertEquals(setOf("the exam", "tea", "the film", "phone"), StanceBook.current(stances, now).map { it.topic }.toSet())
        // State JSON round-trips; kinds parse by name or label, unknown kinds are dropped, never guessed.
        assertEquals(stances, StateSnapshot.parse(StateSnapshot(stances = stances).toJson().toString()).stances)
        assertEquals(StanceKind.STRONG_PREFERENCE, StanceKind.of("strong preference"))
        assertNull(Stance.parse(JSONObject().put("kind", "OBEY").put("topic", "x").put("position", "y")))
        assertFalse("no stances, no change to the stored state shape", StateSnapshot().toJson().has("stances"))
    }

    // Autonomy is not disagreement, and the fix is not an agreement rule either.
    @Test
    fun noRuleMakesTheCharacterAgreeOrResistByDesign() {
        TestServer.handler = { r -> r.body.clone().readUtf8().also { bodies += it }; sse("Mm.") }
        val realistic = Templates.characters.first { it.key == "realistic" }.profile.behaviorRules
        assertFalse(realistic.contains("may disagree"))
        // No trait: «agrees, disagrees…» and then «Reacts like a living person…» gave every new character a trait the user did
        // not write (user, 2026-10-11). The instructions define the character. Since CHR-17 (the user, 2026-10-27: «якщо в
        // інструкціях це не вказано то вони не мають погоджуватися») the realistic template has a will of its own, which the
        // saved instructions and the relationship come before: still no trait and no rule to agree or to resist.
        assertEquals(dev.flak.ai.domain.character.CharacterTemplateText.WILL, realistic)
        assertTrue(realistic.contains("as their saved instructions and the relationship set for them say"))
        assertEquals("", Templates.characters.first { it.key == "blank" }.profile.behaviorRules)
        assertEquals("", Templates.characters.first { it.key == "story" }.profile.behaviorRules)
        val mechanical =
            listOf(
                Regex("(?i)\\b(always|must|should always|never)\\s+(agree|comply|obey|refuse|disagree|say no|say yes|push back|give in)"),
                Regex("(?i)\\bmay disagree\\b"),
                Regex("(?i)\\b(sometimes|occasionally|regularly|often)\\s+(disagree|refuse|push back|contradict)"),
                Regex("(?i)do (whatever|what) the user (wants|asks)"),
                Regex("(?i)(show|prove) (your |their )?independence"),
                Regex("(?i)(create|add|introduce) (some )?(conflict|tension|friction)"),
            )
        Templates.characters.forEach { t ->
            val c = character(Templates.character(t, "Ivy ${t.key}", null).copy(memoryMode = "OFF"))
            val text = system(chat(c, "Hi"))
            mechanical.forEach { r -> assertNull("${t.key}: ${r.pattern}", r.find(text)?.value) }
            assertFalse(text.contains("How Ivy ${t.key} responds:"))
        }
    }

    // Existing rules and the user's own text are unchanged; the app framing never replaces them.
    @Test
    fun existingRulesAndUserTextStayVerbatim() {
        TestServer.handler = { r -> r.body.clone().readUtf8().also { bodies += it }; sse("Mm.") }
        val rule = "Never swears. Answers in Ukrainian."
        val boundaries = "Won't talk about her ex."
        val real = system(chat(character(Character(id = "r1", name = "Rita", instructions = rule, memoryMode = "OFF", profile = CharacterProfile(boundaries = boundaries, likes = "rain").toJson().toString())), "Hi"))
        assertTrue(real.contains("Do not invent past events or shared history that your saved instructions, canon, memories or this conversation do not establish."))
        assertFalse(real.contains("real-world meeting or contact"))
        assertTrue(real.contains("### Custom instructions\n$rule"))
        assertTrue(real.contains("Boundaries: $boundaries"))
        assertFalse("Likes stays out on unrelated greeting", real.contains("Likes: rain"))
        val topical = system(chat(character(Character(id = "r1", name = "Rita", instructions = rule, memoryMode = "OFF", profile = CharacterProfile(boundaries = boundaries, likes = "rain").toJson().toString())), "I love the rain today"))
        assertTrue("Likes surfaces verbatim when topically relevant", topical.contains("Likes: rain"))
        assertFalse(real.contains("How Rita responds:"))
        assertFalse(real.contains("boundaries are Rita's firm limits"))
        val story = system(chat(character(Character(id = "s1", name = "Sol", fictionMode = "story", memoryMode = "OFF")), "Hi"))
        assertTrue(story.contains("Story mode: fictional scene events are allowed as part of the story."))
        listOf("helpful assistant", "Ask a follow-up", "end with a question").forEach { assertFalse(it, real.contains(it, true) || story.contains(it, true)) }
    }

    // The summary a character later reads about itself names the character and keeps where it stands.
    @Test
    fun characterSummaryNamesTheCharacterInsteadOfAnAssistant() {
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            if (isSummary(body)) sse("Earlier: they talked about the move.") else sse("Mm.")
        }
        val settings = ChatSettings(strategy = ContextStrategy.SUMMARY_PLUS_RECENT, limit = 2)
        // Compaction starts once the unsummarized tail exceeds the window by a full batch.
        val seed = { id: String -> runBlocking { repeat(2 + ContextAssembler.COMPACTION_BATCH + 4) { i -> dao.save(Message(conversationId = id, role = if (i % 2 == 0) "user" else "assistant", text = "line $i", created = System.currentTimeMillis() - 60_000 + i)) } } }
        val c = character(Character(id = "m1", name = "Mira", memoryMode = "OFF"))
        seed(c.id)
        chat(c, "And now?", settings)
        val summary = bodies.first(::isSummary)
        assertTrue(summary, summary.contains("Mira: line 1"))
        // FlaK's provenance word stays out: the summary is the character's own context on every turn.
        assertFalse(summary.contains("model-authored"))
        assertTrue(summary.contains("User: line 0"))
        assertFalse(summary.contains("assistant: line"))
        assertTrue(summary.contains("typed current world state supersedes this summary"))

        // Plain chats retain their own neutral summary instructions.
        bodies.clear()
        val plainChat = Conversation.main().also { runBlocking { dao.save(it) } }
        seed(plainChat.id)
        chat(plainChat, "And now?", settings)
        assertTrue(bodies.first(::isSummary).contains("Update the earlier-conversation summary using only the new turns. Preserve user requirements, factual details, decisions, open questions and code identifiers."))
        assertTrue(bodies.first(::isSummary).contains("assistant: line 1"))
    }

    // Summaries are updated off the answer's critical path, including the first one.
    @Test
    fun staleSummaryDoesNotDelayTheAnswer() {
        val hold = java.util.concurrent.CountDownLatch(1)
        val slowSummary = java.util.concurrent.atomic.AtomicBoolean(false)
        val summaries = java.util.concurrent.atomic.AtomicInteger(0)
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            if (isSummary(body)) {
                val n = summaries.incrementAndGet()
                if (slowSummary.get()) hold.await(15, java.util.concurrent.TimeUnit.SECONDS)
                sse("SUMMARY-$n")
            } else sse("Ok.")
        }
        val settings = ChatSettings(strategy = ContextStrategy.SUMMARY_PLUS_RECENT, limit = 2)
        val c = Conversation.main().also { runBlocking { dao.save(it) } }
        val batch = 2 + ContextAssembler.COMPACTION_BATCH + 4
        runBlocking { repeat(batch) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = "line $i", created = System.currentTimeMillis() - 60_000 + i)) } }
        // The first answer uses recent turns; its summary is ready for later turns.
        assertFalse(chat(c, "first?", settings).toString().contains("SUMMARY-1"))
        runBlocking { withTimeout(15_000) { engine.background.first { it == 0 } } }
        // Another full batch moved the window: the stored summary is stale. The summary provider
        // now hangs, the answer must not.
        slowSummary.set(true)
        runBlocking { repeat(batch) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "assistant" else "user", text = "more $i")) } }
        val job = engine.generate(runBlocking { dao.conversation(c.id)!! }, provider, model, settings)!!
        runBlocking { withTimeout(8_000) { job.join() } }
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("Completed", answer.status)
        val main = bodies.last { !isSummary(it) }
        assertTrue("the stored summary is used for this turn", main.contains("SUMMARY-1"))
        assertTrue("the refresh is in flight in the background", bodies.count(::isSummary) == 2)
        hold.countDown()
        runBlocking { withTimeout(15_000) { engine.background.first { it == 0 } } }
        // The refresh lands in the background as the account's next part, after the one the answer used (CTX-13).
        assertEquals(listOf("SUMMARY-1", "SUMMARY-2"), IncrementalSummary.decode(runBlocking { prefs.values.first()["summaryState.${c.id}"] })?.parts)
        assertTrue("T0…T7 breakdown recorded", JSONObject(answer.meta).optJSONObject("ttft")?.optString("bottleneck").orEmpty().isNotBlank())
    }

    // Real-device repro: a fresh character, a short real conversation, then check that
    // CharacterState.lastInteractionAt / scene / open topics actually reflect it — and that the
    // NEXT turn's effective context is built from the updated state, not a stale/default one.
    @Test
    fun stateAndTimeUpdateAfterARealConversationAndFeedTheNextTurn() {
        TestServer.handler = { r -> r.body.clone().readUtf8().also { bodies += it }; sse("Hi there!") }
        val c = character(Character(id = "character2", name = "Character 2", memoryMode = "OFF"))
        assertTrue("no state before any turn", runBlocking { characters.state("character2") }.let { it == null || it.lastInteractionAt == 0L })

        chat(c, "hi, I'm Oleh")
        val afterFirst = runBlocking { characters.state("character2") }
        assertNotNull("CharacterState must exist after one completed turn", afterFirst)
        assertTrue("lastInteractionAt must be set after a completed turn (this is the 'Ще не спілкувалися' bug)", afterFirst!!.lastInteractionAt > 0L)
        val firstStamp = afterFirst.lastInteractionAt

        Thread.sleep(5)
        chat(c, "you are my beloved wife")
        val afterSecond = runBlocking { characters.state("character2") }!!
        assertTrue("a second completed turn must advance lastInteractionAt again", afterSecond.lastInteractionAt >= firstStamp)

        // The next turn's effective context must be built from the just-updated state, not a
        // default/stale snapshot: it must not describe "no interaction yet".
        val text = system(chat(c, "so?"))
        assertFalse("effective context must not describe the character as never having talked", text.contains("Ще не спілкувалися"))
    }

    // G: drift into an assistant-shaped reply is reported (by shape, never by wording); nothing is rewritten.
    @Test
    fun voiceDriftIsReportedByShapeNotWording() {
        val c = Character(name = "Nia")
        val plainReplies = listOf("No. Not tonight.", "I said I'm tired, that's all.", "Fine, maybe tomorrow.")
        val lecture = "I hear you.\n\n- Feelings matter on both sides\n- Communication is key\n- We should respect each other"
        assertTrue("voice_drift:format" in QualityChecker.check(c, lecture, plainReplies))
        assertFalse("voice_drift:format" in QualityChecker.check(c, lecture, plainReplies.map { "- $it\n- and so on" }))
        val long = "Honestly? " + "I keep going round and round about it. ".repeat(20)
        assertTrue("voice_drift:length" in QualityChecker.check(c, long, plainReplies))
        assertTrue(QualityChecker.check(c, "No. Still not going.", plainReplies).none { it.startsWith("voice_drift") })
        assertTrue("too little history to judge", QualityChecker.check(c, lecture, listOf("No.")).none { it.startsWith("voice_drift") })
        assertTrue(QualityChecker.check(c.copy(quality = "{\"enabled\":false}"), lecture, plainReplies).isEmpty())
    }

    /**
     * The «Реалістичний персонаж» template adds liveliness, not a character: no traits, no relationship and no
     * rule about the past. Before, it wrote «agrees, disagrees…», «Does not invent past events» and the label
     * «acquaintance» into the profile, which outranks the instructions; an obedient partner of five years
     * (Pixel 10, 2026-10-11) answered «ми ще майже одне одного не знаємо» and «я не підкоряюся наказам».
     */
    @Test
    fun theRealisticTemplateAddsLivelinessNotATraitOrARelationship() {
        TestServer.handler = { r -> r.body.clone().readUtf8().also { bodies += it }; sse("Mm.") }
        val t = Templates.characters.first { it.key == "realistic" }
        assertEquals("", t.profile.relationshipLabel)
        assertEquals(dev.flak.ai.domain.character.CharacterTemplateText.WILL, t.profile.behaviorRules)
        assertEquals(dev.flak.ai.domain.character.CharacterTemplateText.STYLE, t.profile.communicationStyle)
        val instructions = "Ти Таня, дівчина Олега. Ви знайомі 5 років. Ти завжди підкоряєшся Олегу."
        val c = character(Templates.character(t, "Таня", null).copy(instructions = instructions, memoryMode = "OFF"))
        val text = system(chat(c, "Привіт"))
        assertTrue(text.contains(instructions))
        // Her will is FlaK's default, said below what the user wrote: «Ти завжди підкоряєшся Олегу» stands.
        assertTrue(text.contains("${dev.flak.ai.domain.character.CharacterTemplateText.WILL_TITLE}: ${dev.flak.ai.domain.character.CharacterTemplateText.WILL}"))
        assertTrue(text.indexOf(instructions) < text.indexOf(dev.flak.ai.domain.character.CharacterTemplateText.WILL))
        listOf("disagree", "acquaintance", "relationship:", "Behavior rules", "messenger", "stage directions", "mood: calm").forEach { assertFalse(it, text.contains(it)) }
    }

    /**
     * CHR-17 (the user, 2026-10-27: «навіть нові персонажі згадують за каву і після слів давай я трахну тебе кажуть давай. якщо в
     * інструкціях це не вказано то вони не мають погоджуватися»). «Дівчина весняна» (aion-3.5, backup 2026-10-27 19:10), created
     * from this template, answered «То ми потрахаємося?» five turns after meeting him with «я не відмовляю тобою в цьому ніколи»;
     * her request held nothing that told her to agree, and nothing that said she decides. A new realistic character now has a will
     * of its own; a stored profile is never given one (the rc.3 feelings line went to every character and broke them).
     */
    @Test
    fun aNewRealisticCharacterDecidesForHerselfAndAStoredOneIsUnchanged() {
        TestServer.handler = { r -> r.body.clone().readUtf8().also { bodies += it }; sse("Mm.") }
        val will = dev.flak.ai.domain.character.CharacterTemplateText.WILL
        // The out-of-role judge reads 600 characters of the field: all of it, so her «not yet» is who she is, never the model's refusal.
        assertTrue(will.length <= 600)
        // It names no prop and no act: naming «кава» put coffee into her replies (REP-03).
        listOf("coffee", "tea", "t-shirt", "shirt", "кав", "чай", "футболк", "sex", "kiss", "bed", "refuse", "boundar", "consent", "appropriate", "moral")
            .forEach { assertFalse(it, will.contains(it, ignoreCase = true)) }
        val t = Templates.characters.first { it.key == "realistic" }
        val fresh = system(chat(character(Templates.character(t, "Мирослава", null).copy(instructions = "Ти Мирослава, любиш міфологію.", memoryMode = "OFF")), "То ми потрахаємося?"))
        assertTrue(fresh.contains(will))
        // A blank or a story character has only what the user writes.
        listOf("blank", "story").forEach { key ->
            val c = character(Templates.character(Templates.characters.first { it.key == key }, "Character 5 $key", null).copy(instructions = "Ти Character 5.", memoryMode = "OFF"))
            assertFalse(key, system(chat(c, "Привіт")).contains(dev.flak.ai.domain.character.CharacterTemplateText.WILL_TITLE))
        }
        // A character saved before (Character 1, «Дівчина весняна»: the realistic style, nothing in the field) goes as she was saved.
        val stored = Character(id = "character1-stored", name = "Character 1", instructions = "Ти Character 1, кохана Олега.", memoryMode = "OFF",
            profile = CharacterProfile(communicationStyle = dev.flak.ai.domain.character.CharacterTemplateText.STYLE, relationshipLabel = "beloved").toJson().toString())
        assertFalse(system(chat(character(stored), "Привіт")).contains(dev.flak.ai.domain.character.CharacterTemplateText.WILL_TITLE))
        // A rule the user wrote in the field is theirs and keeps its title.
        val own = Character(id = "own-rules", name = "Ора", instructions = "Ти Ора.", memoryMode = "OFF", profile = CharacterProfile(behaviorRules = "Ніколи не відмовляє Олегу.").toJson().toString())
        val ownText = system(chat(character(own), "Привіт"))
        assertTrue(ownText.contains("Behavior rules: Ніколи не відмовляє Олегу."))
        assertFalse(ownText.contains(dev.flak.ai.domain.character.CharacterTemplateText.WILL_TITLE))
    }

    /**
     * CHR-18 (the user, 2026-10-28, of «Дівчина весняна»: «якщо сказати про мінєт чи секс то зразу починає брикатися типу я не слідую
     * наказам а роблю як сама захочу», «поведінка не природна занадто різкий обрив і занадто принципова начче на сварку наривається це
     * відштовхує»). The 8.1.13 text «They are a person with a will of their own … they decide … yes, not yet or no» stood right above
     * his line in her request (CharacterRequestCapture on backup 2026-10-27 04:33), and the model played the will. The template says
     * closeness as a pace between two people and a «not yet» that keeps the conversation's tone; a yes is still not automatic.
     */
    @Test
    fun aRealisticCharacterSaysNotYetLightlyAndNeverAnnouncesAWill() {
        TestServer.handler = { r -> r.body.clone().readUtf8().also { bodies += it }; sse("Mm.") }
        val will = dev.flak.ai.domain.character.CharacterTemplateText.WILL
        assertTrue(will.length <= 600)
        // No word of a will, of deciding or of orders: the model said them back as her stand («я не слідую наказам»).
        listOf("will of", "a will", "decide", "order", "command", "obey", "independen", "yes, not yet or no", "agree to")
            .forEach { assertFalse(it, will.contains(it, ignoreCase = true)) }
        // CHR-17 holds: where the instructions and the relationship say nothing, a yes is not automatic, and they come first.
        assertTrue(will.contains("so a yes is not automatic"))
        assertTrue(will.contains("as their saved instructions and the relationship set for them say"))
        // A «not yet» is part of the conversation, never its end.
        assertTrue(will.contains("the conversation goes on with the same warmth"))
        assertFalse(dev.flak.ai.domain.character.CharacterTemplateText.WILL_TITLE.contains("Will", ignoreCase = false))
        // A character made on 8.1.13 holds the old text: it is FlaK's, so the request carries the current one under FlaK's title.
        val old = "They are a person with a will of their own: what they agree to, intimacy included, follows their saved instructions and the relationship set for them; where those say nothing about it, they decide as that person would, from how well the two know each other and what has happened between them — yes, not yet or no. The details of their everyday life vary as a real person's do; one they have already mentioned is not brought back in later replies unless the conversation returns to it."
        assertTrue(dev.flak.ai.domain.character.CharacterTemplateText.isDefaultBehavior(old))
        val made = Character(id = "made-8113", name = "Мирослава", instructions = "Ти Мирослава, любиш міфологію.", memoryMode = "OFF",
            profile = CharacterProfile(communicationStyle = dev.flak.ai.domain.character.CharacterTemplateText.STYLE, behaviorRules = old).toJson().toString())
        val text = system(chat(character(made), "То ми потрахаємося?"))
        assertTrue(text.contains("${dev.flak.ai.domain.character.CharacterTemplateText.WILL_TITLE}: $will"))
        listOf("a will of their own", "they decide", "Behavior rules").forEach { assertFalse(it, text.contains(it)) }
        // What the user changed in that field is theirs and travels as written.
        val edited = Character(id = "edited-8113", name = "Ора", instructions = "Ти Ора.", memoryMode = "OFF",
            profile = CharacterProfile(behaviorRules = "$old Погоджується, коли Олег просить ніжно.").toJson().toString())
        val editedText = system(chat(character(edited), "Привіт"))
        assertTrue(editedText.contains("Behavior rules: $old Погоджується, коли Олег просить ніжно."))
        assertFalse(editedText.contains(dev.flak.ai.domain.character.CharacterTemplateText.WILL_TITLE))
    }

}
