package dev.flak.ai

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.ui.chat.FailureCard
import dev.flak.ai.ui.chat.failureNeedsKey
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Stage 4 (a new user's path): a refused key or an empty balance leads straight to the key in one tap; a refused reply and a
 * provider's own timeout each say what helps — another wording or another model — instead of a bare provider message.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk")
class NewUserFailureCardUiTest {
    @get:Rule val compose = createComposeRule()

    private fun answer(kind: ErrorKind, status: Int, message: String = "m") =
        FailurePresenter.present(NormalizedError(kind, message, "OpenRouter", status = status), FailureOperation.ANSWER)

    @Test fun aRefusedKeyOpensTheKeys() {
        val view = answer(ErrorKind.Unauthorized, 401, "No auth credentials found")
        assertEquals(FailureCategory.AUTH, view.category)
        var opened = 0
        compose.setContent { FlakTheme { FailureCard(view, onRetry = {}, onChangeModel = {}, onOpenKeys = { opened++ }) } }
        compose.onNodeWithTag("failure-open-keys").assertIsDisplayed()
        compose.onNodeWithText("Перевірити ключ").performClick()
        assertEquals(1, opened)
    }

    @Test fun onlyTheKeysOwnerCanPutItRight() {
        assertEquals(FailureCategory.INSUFFICIENT_BALANCE, answer(ErrorKind.ProviderError, 402, "Insufficient credits").category)
        assertTrue(failureNeedsKey(FailureCategory.AUTH))
        assertTrue(failureNeedsKey(FailureCategory.INSUFFICIENT_BALANCE))
        assertTrue(failureNeedsKey(FailureCategory.ACCESS_DENIED))
        for (other in listOf(FailureCategory.RATE_LIMIT, FailureCategory.TIMEOUT, FailureCategory.CONTENT_BLOCKED, FailureCategory.CANCELLED, FailureCategory.NO_CONNECTION))
            assertFalse("$other is not the key's", failureNeedsKey(other))
    }

    @Test fun aRateLimitHasNoKeyButton() {
        val view = answer(ErrorKind.RateLimited, 429, "Rate limit exceeded")
        assertEquals(FailureCategory.RATE_LIMIT, view.category)
        compose.setContent { FlakTheme { FailureCard(view, onRetry = {}, onChangeModel = {}, onOpenKeys = {}) } }
        compose.onNodeWithTag("failure-open-keys").assertDoesNotExist()
        compose.onNodeWithTag("failure-retry").assertIsDisplayed()
    }

    @Test fun thePromptUnderAPhotoIsTheDevelopersSwitchOffByDefault() {
        val photoPrompt = dev.flak.ai.domain.proactive.ExperimentalFeature.PHOTO_PROMPT
        assertFalse("off for a fresh install", photoPrompt.enabled(emptyMap()))
        assertTrue(photoPrompt.enabled(mapOf(photoPrompt.key to "true")))
    }

    @Test fun aRefusedReplySaysWhatHelps() {
        val view = answer(ErrorKind.InvalidRequest, 400, "Your request was blocked by content policy")
        assertEquals(FailureCategory.CONTENT_BLOCKED, view.category)
        assertTrue(view.explanation, view.explanation.endsWith("Перефразуйте повідомлення або оберіть іншу модель."))
    }
}
