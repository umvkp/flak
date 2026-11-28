package dev.flak.ai

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.ui.chat.FailureCard
import dev.flak.ai.ui.theme.FlakTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** PROV-01: the card names the host and the gateway, and offers the reply again without that host (one tap, the user's). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk")
class ProviderHostRefusalCardUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theCardNamesTheHostAndOffersTheReplyWithoutIt() {
        val raw = """{"object":"chat.completion.chunk","model":"deepseek/deepseek-v4.1-flash","provider":"Alibaba","choices":[],"error":{"code":403,"message":"Output data may contain inappropriate content.","metadata":{"error_type":"content_policy_violation"}}}"""
        val view = FailurePresenter.present(NormalizedError(ErrorKind.InvalidRequest, "Output data may contain inappropriate content.", "OpenRouter",
            endpoint = "https://openrouter.ai/api/v1/chat/completions", status = 200, raw = raw), FailureOperation.ANSWER)
        var tapped = 0
        compose.setContent { FlakTheme { FailureCard(view, onRetry = null, onChangeModel = {}, onRetryWithoutHost = { tapped++ }) } }
        compose.onNodeWithText("Від провайдера · Alibaba, через OpenRouter").assertIsDisplayed()
        compose.onNodeWithTag("failure-retry-without-host").assertIsDisplayed()
        compose.onNodeWithText("Повторити без Alibaba").performClick()
        assertEquals(1, tapped)
    }
}
