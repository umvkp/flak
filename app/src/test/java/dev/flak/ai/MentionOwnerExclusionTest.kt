package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.Mention
import dev.flak.ai.domain.Mentions
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * «@» never offers the open chat's own owner: a character chat leaves out that character, an agent
 * chat that agent. Exclusion is by type and id, so a namesake (another character or agent with the
 * same name) and owners of other kinds stay available.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class MentionOwnerExclusionTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var notices: Notices
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var images: ImageService
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var modelResolver: ModelResolver
    @Inject lateinit var research: dev.flak.ai.domain.research.ResearchService
    @Inject lateinit var visual: dev.flak.ai.domain.visual.VisualEngine
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var deviceActions: dev.flak.ai.domain.android.AndroidActionExecutor
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var speech: dev.flak.ai.domain.ChatSpeech

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver, modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao))

    private suspend fun offered(chat: Conversation): Set<String> {
        session.open(chat.id)
        val s = withTimeout(10_000) { vm().state.first { it.conversation?.id == chat.id && it.mentionables.size >= 3 } }
        // Typing «@» lists every name the composer would offer.
        return Mentions.suggestions("@", s.mentionables, limit = 100).map { "${it.type}:${it.id}" }.toSet()
    }

    @Test
    fun theChatsOwnOwnerIsNeverOfferedButNamesakesAndOtherKindsAre() = runBlocking {
        characters.save(Character(id = "yu", name = "Character 2"))
        characters.save(Character(id = "yu2", name = "Character 2"))
        dao.save(Agent(id = "res", name = "Researcher", instruction = "Шукай."))
        dao.save(Agent(id = "res2", name = "Researcher", instruction = "Шукай теж."))

        val characterChat = Conversation(type = ConversationType.CHARACTER.name, ownerId = "yu").also { dao.save(it) }
        val inCharacter = offered(characterChat)
        assertFalse("the character of this chat is not offered", "CHARACTER:yu" in inCharacter)
        assertEquals(setOf("CHARACTER:yu2", "AGENT:res", "AGENT:res2"), inCharacter)

        val agentChat = Conversation(type = ConversationType.AGENT.name, ownerId = "res").also { dao.save(it) }
        val inAgent = offered(agentChat)
        assertFalse("the agent of this chat is not offered", "AGENT:res" in inAgent)
        assertEquals(setOf("CHARACTER:yu", "CHARACTER:yu2", "AGENT:res2"), inAgent)

        // Negative: a plain chat has no owner, so everything stays available.
        val mainChat = Conversation().also { dao.save(it) }
        assertEquals(setOf("CHARACTER:yu", "CHARACTER:yu2", "AGENT:res", "AGENT:res2"), offered(mainChat))
    }

    @Test
    fun excludingOwnerMatchesTypeAndIdNotName() {
        val all = listOf(Mentions.Candidate(Mention.CHARACTER, "x", "Same"), Mentions.Candidate(Mention.AGENT, "x", "Same"))
        assertEquals(listOf(all[1]), Mentions.excludingOwner(all, "CHARACTER", "x"))
        assertEquals(listOf(all[0]), Mentions.excludingOwner(all, "AGENT", "x"))
        assertEquals("a project chat keeps everyone", all, Mentions.excludingOwner(all, "PROJECT", "x"))
        assertEquals(all, Mentions.excludingOwner(all, null, null))
    }
}
