package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.testing.FakeCredentials
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ProfileBackgroundContextTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var assembler: ContextAssembler

    private lateinit var character: Character
    private lateinit var chat: Conversation
    private val baseTime = System.currentTimeMillis() - 600_000L

    @Before
    fun setUp() = runBlocking {
        hilt.inject()
        val profile = CharacterProfile(
            identity = "25 років, бариста-аматорка",
            personality = "Тепла, іронічна",
            communicationStyle = "Коротка жива мова",
            likes = "кава з вівсяним молоком, довгі прогулянки",
            dislikes = "запізнення",
            goals = "відкрити власну студію",
        ).toJson().toString()
        character = Character(id = "bg-profile-char", name = "Ліна", profile = profile, memoryMode = "OFF")
        characters.save(character)
        chat = Conversation.character(character).also { dao.save(it) }
    }

    @Test
    fun tenTurnsWithoutDrinkTopicNeverExposeCoffeeOrOatMilkFromProfile() = runBlocking {
        val prompts = listOf(
            "Привіт, як день?",
            "Яка погода?",
            "Що дивишся ввечері?",
            "Сьогодні багато роботи",
            "Втомився трохи",
            "Яку музику слухаєш?",
            "Планую вихідні",
            "Спина болить після тренування",
            "Читаю нову книжку",
            "Добраніч",
        )
        prompts.forEachIndexed { i, text ->
            val at = baseTime + i * 20_000L
            dao.save(Message(conversationId = chat.id, role = "user", text = text, status = "Completed", created = at))
            val assembled = assembler.assemble(chat.id, ContextAssembler.Options(model = "test", now = at + 1_000L))
            val system = assembled.system.lowercase()
            assertFalse("Turn $i must not leak «кав*»: ${assembled.system}", system.contains("кав"))
            assertFalse("Turn $i must not leak «вівсян*»: ${assembled.system}", system.contains("вівсян"))
            assertFalse("Turn $i must not include Likes: header", assembled.system.contains("Likes:"))
            assertFalse("Turn $i must not include Dislikes: header", assembled.system.contains("Dislikes:"))
            assertFalse("Turn $i must not include Goals: header", assembled.system.contains("Goals:"))
            assertTrue("Turn $i must keep core Identity", assembled.system.contains("25 років, бариста-аматорка"))
            assertTrue("Turn $i must keep core Personality", assembled.system.contains("Тепла, іронічна"))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "Зрозуміла тебе ($i).", status = "Completed", created = at + 2_000L))
        }
    }

    @Test
    fun topicalUserMessageSurfacesMatchingProfileItemInRelevantProfilePart() = runBlocking {
        dao.save(Message(conversationId = chat.id, role = "user", text = "Хочеш кави чи чаю?", status = "Completed", created = baseTime))
        val assembled = assembler.assemble(chat.id, ContextAssembler.Options(model = "test", now = baseTime + 1_000L))
        assertTrue("Topical message should surface matching Likes item: ${assembled.system}", assembled.system.contains("кава з вівсяним молоком"))
        assertFalse("Unrelated Likes item should stay out", assembled.system.contains("довгі прогулянки"))
        assertFalse("Unrelated Dislikes item should stay out", assembled.system.contains("запізнення"))
        assertFalse("Unrelated Goals item should stay out", assembled.system.contains("відкрити власну студію"))
        val stable = assembled.turns.firstOrNull { it.role == "system" && !it.perTurn }?.text.orEmpty()
        assertFalse("Relevant profile item belongs per-turn, never in stable prefix", stable.contains("кава з вівсяним молоком"))
    }

    @Test
    fun repeatedProfileWordSuppressesWholeProfileItemInsteadOfSingleWordBan() = runBlocking {
        val exchanges = listOf(
            "Як день?" to "Нормально, якраз захотілося кави на перерві.",
            "Що робиш?" to "Допиваю склянку кави за столом.",
            "Який план?" to "Думаю взяти ще кави і почитати.",
        )
        exchanges.forEachIndexed { i, (u, a) ->
            val t = baseTime + i * 20_000L
            dao.save(Message(conversationId = chat.id, role = "user", text = u, status = "Completed", created = t))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = a, status = "Completed", created = t + 5_000L))
        }
        dao.save(Message(conversationId = chat.id, role = "user", text = "Зробиш щось з молоком?", status = "Completed", created = baseTime + 80_000L))
        val assembled = assembler.assemble(chat.id, ContextAssembler.Options(model = "test", now = baseTime + 85_000L))
        val systemLower = assembled.system.lowercase()
        assertFalse("Repeated word from profile must suppress entire profile item (no кав*): ${assembled.system}", systemLower.contains("кав"))
        assertFalse("Repeated word from profile must suppress entire profile item (no вівсян*): ${assembled.system}", systemLower.contains("вівсян"))
        assertFalse("Suppressing profile item must avoid pink-elephant 'Leave them out' note for кави", assembled.system.contains("Leave them out"))
    }
}
