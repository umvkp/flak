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

    /**
     * dev.17 Issue 4: the character editor's tabs now share the same swipeable-pager pattern as the
     * project detail screen (see [projectTabsCloneAndDeleteThroughUi] above) instead of a plain
     * index switch. Tapping a distant tab must still work exactly as before, and a draft typed on one
     * tab must survive navigating away to another tab and back (the edited character lives above the
     * pager, so a page change never recomposes it away).
     */
    @Test
    fun characterEditorTabsNavigateAndPreserveDraft() {
        compose.onNodeWithContentDescription("Відкрити меню").performClick()
        compose.onNodeWithText("Персонажі").performClick()
        compose.onNodeWithText("Новий персонаж").performClick()
        compose.onNodeWithText("Ім’я").performTextInput("Ada")
        compose.onNodeWithText("Створити").performClick()
        compose.onNodeWithText("Короткий опис (для списку)").performTextInput("QA draft description")
        // A distant, non-adjacent tab: tapping it must still work, not only swiping.
        compose.onNodeWithText("Стан").performClick()
        compose.onNodeWithText("Поточний стан").assertIsDisplayed()
        // Back on the first tab, the draft typed before the tab change must still be there.
        compose.onNodeWithText("Профіль").performClick()
        compose.onNodeWithText("QA draft description").assertIsDisplayed()
    }
}
