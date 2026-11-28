package dev.flak.ai

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.AppLanguage
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.data.Credentials
import dev.flak.ai.data.Preferences
import dev.flak.ai.domain.UiText
import dev.flak.ai.testing.FakeCredentials
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Switching the in-app language changes the interface and the texts FlaK writes outside Compose
 * (notifications, errors, statuses) together; «System» with any other device language is English.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class LanguageSwitchUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var prefs: Preferences

    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before fun setUp() {
        hilt.inject()
        runBlocking {
            prefs.set("notificationsAsked", "true")
            prefs.set("whatsNewSeen", BuildConfig.VERSION_NAME)
        }
    }

    @After fun reset() = AppLanguageSettings.set(app, AppLanguage.SYSTEM)

    /** The composer's field label as the launched app shows it. */
    private fun composerIn(language: AppLanguage, label: String) {
        AppLanguageSettings.set(app, language)
        ActivityScenario.launch(MainActivity::class.java).use {
            val deadline = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < deadline) {
                compose.waitForIdle()
                val ready = compose.onAllNodesWithTag("app-starting").fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()
                if (ready) break
                Thread.sleep(50)
            }
            assertTrue("$language: the composer reads «$label»", compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test fun theInterfaceFollowsTheChosenLanguage() {
        composerIn(AppLanguage.ENGLISH, "Message")
        composerIn(AppLanguage.UKRAINIAN, "Повідомлення")
        composerIn(AppLanguage.RUSSIAN, "Сообщение")
        // Robolectric's device language is English; «System» resolves it as English.
        composerIn(AppLanguage.SYSTEM, "Message")
    }

    @Test fun textsWrittenOutsideComposeSwitchWithIt() {
        val text = UiText.of(app)
        val expected = mapOf(
            AppLanguage.ENGLISH to listOf("Research ready", "Generating a reply…", "Choose a contact"),
            AppLanguage.UKRAINIAN to listOf("Дослідження готове", "Генерую відповідь…", "Вибір контакту"),
            AppLanguage.RUSSIAN to listOf("Исследование готово", "Генерирую ответ…", "Выбор контакта"),
        )
        expected.forEach { (language, words) ->
            AppLanguageSettings.set(app, language)
            assertEquals(language.name, words, listOf(R.string.notif_research_ready, R.string.job_generating_reply, R.string.act_pick_contact).map { text.t(it) })
        }
    }

    @Test fun anUntitledChatReadsNewChatInEveryLanguage() {
        // The stored sentinel never changes; only how it reads. The drawer used to compare it with
        // the localized «New chat», so in English and Russian empty chats showed up as «Новий чат».
        val sentinel = dev.flak.ai.data.ConversationTitle.UNTITLED
        assertTrue(dev.flak.ai.data.ConversationTitle.isUntitled(dev.flak.ai.data.Conversation().title))
        mapOf(AppLanguage.ENGLISH to "New chat", AppLanguage.UKRAINIAN to "Новий чат", AppLanguage.RUSSIAN to "Новый чат").forEach { (language, shown) ->
            AppLanguageSettings.set(app, language)
            assertEquals(shown, dev.flak.ai.data.ConversationTitle.shown(sentinel, app))
            assertEquals("a real title stays", "Подорож", dev.flak.ai.data.ConversationTitle.shown("Подорож", app))
        }
    }
}
