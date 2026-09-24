package dev.flak.ai

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class NavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun landingDrawerAndProviderSettings() {
        compose.onNodeWithText("Що дослідимо сьогодні?").assertIsDisplayed()
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        compose.onNodeWithText("Налаштування").performClick()
        compose.onNodeWithText("API-провайдери").assertIsDisplayed()
        compose.onNodeWithText("Додати провайдера").performScrollTo().performClick()
        compose.onNodeWithText("OpenRouter").performClick()
        compose.onNodeWithText("HTTPS Base URL").assertIsDisplayed()
    }

    @Test
    fun projectCreation() {
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        compose.onNodeWithText("Проєкти").performClick()
        compose.onNodeWithText("Створити проєкт").performClick()
        compose.onNodeWithText("Назва").performTextInput("QA project")
        compose.onNodeWithText("Зберегти").performClick()
        compose.onNodeWithText("QA project").assertIsDisplayed()
    }

    @Test
    fun projectTabsCloneAndDeleteThroughUi() {
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        compose.onNodeWithText("Проєкти").performClick()
        compose.onNodeWithText("Створити проєкт").performClick()
        compose.onNodeWithText("Назва").performTextInput("Graph UI")
        compose.onNodeWithText("Зберегти").performClick()
        compose.onNodeWithText("Graph UI").performClick()
        compose.onNodeWithText("Файли").performClick()
        compose.onNodeWithText("Додати файл до бази знань").assertIsDisplayed()
        compose.onNodeWithText("Огляд").performClick()
        compose.onNodeWithText("Дублювати проєкт").performClick()
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Graph UI · копія").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Graph UI · копія").performClick()
        compose.onNodeWithText("Видалити проєкт").performClick()
        compose.onNodeWithText("Видалити").performClick()
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Graph UI · копія").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("Graph UI").assertIsDisplayed()
    }
}
