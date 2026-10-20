package dev.flak.ai

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import dev.flak.ai.domain.ReplyTiming
import dev.flak.ai.ui.models.ModelIdentity
import dev.flak.ai.ui.models.ModelIdentitySheet
import dev.flak.ai.ui.theme.FlakTheme
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * DIAG-03 (Character System audit, 2026-10-20): where a text reply's time went, FlaK apart from the provider and the model.
 * The numbers are the reply «Тут я, зай 😌 ти чого не спиш у таку пору» of 03:24 (DeepSeek V4.1 Flash served by Morph): 13.3 s,
 * of which FlaK 1.9 s (its decision on «Ксюш» after an undelivered photo), the provider 2.1 s, thinking 1.8 s, writing 7.5 s for
 * 47 tokens — 6 tokens a second, where the same model wrote 60–280 a few minutes later.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp")
class ReplyTimingTest {
    @get:Rule val compose = createComposeRule()

    private val morph0324 = JSONObject()
        .put("timings", JSONObject("""{"user_action":0,"request_created":67,"semantic_ready":1716,"context_ready":1851,"request_started":1895,"connection_established":1897,"request_sent":1902,"headers_received":3955,"first_chunk_received":4212,"first_reasoning":5749,"first_text_token":5750,"stream_finished":13288}"""))
        .put("usage", JSONObject("""{"prompt_tokens":4484,"completion_tokens":60,"completion_tokens_details":{"reasoning_tokens":13}}"""))

    @Test fun theTurnsTimeSplitsIntoFlakTheProviderThinkingAndWriting() {
        val t = ReplyTiming.of(morph0324)!!
        assertEquals(1902, t.flakMs)
        assertEquals(2053, t.providerWaitMs)
        assertEquals(1795, t.thinkingMs)
        assertEquals(7538, t.writingMs)
        assertEquals(13288, t.totalMs)
        assertEquals(47, t.outputTokens)
        assertEquals(13, t.reasoningTokens)
        assertEquals(6.2, t.tokensPerSecond!!, 0.1)
        assertNull("an image turn has no text timeline", ReplyTiming.of(JSONObject().put("timings", JSONObject("""{"request_created":72,"semantic_ready":1275,"stream_finished":53055}"""))))
        assertNull(ReplyTiming.of(null))
    }

    private fun with(vararg marks: Pair<String, Long>) = JSONObject(morph0324.toString()).apply { marks.forEach { (k, v) -> getJSONObject("timings").put(k, v) } }

    private fun sheet(timing: ReplyTiming?) = compose.setContent {
        FlakTheme {
            ModelIdentitySheet(ModelIdentity("OpenRouter", "deepseek/deepseek-v4.1-flash", "DeepSeek V4.1 Flash", servedBy = "Morph"), timing = timing) {}
        }
    }

    @Test fun theModelSheetSaysWhereTheTimeWent() {
        // Streamed: on screen 40 ms after the first word, which is worth no line.
        sheet(ReplyTiming.of(with("stream_end" to 13_288, "first_shown" to 5_790)))
        compose.waitForIdle()
        compose.onNodeWithTag("model-identity-timing").assertIsDisplayed()
        compose.onNodeWithText("FlaK до запиту: 1,9 с", substring = true).assertExists()
        compose.onNodeWithText("Провайдер до відповіді: 2,1 с", substring = true).assertExists()
        compose.onNodeWithText("Текст: 7,5 с · 6 токенів/с", substring = true).assertExists()
        compose.onNodeWithText("Міркування: 13 токенів", substring = true).assertExists()
        compose.onNodeWithText("Показано через", substring = true).assertDoesNotExist()
    }

    /**
     * LAT-01: a character's prose that waited for the step's end and FlaK's checks was on screen long after its first word. The
     * writing ends at the last word (`stream_end`), not at the end of the checks after it.
     */
    @Test fun aReplyThatWaitedSaysHowLongAfterItsFirstWordItWasShown() {
        val t = ReplyTiming.of(with("stream_end" to 13_190, "first_shown" to 13_280))!!
        assertEquals(7_440, t.writingMs)
        assertEquals(7_530L, t.shownAfterMs)
        assertEquals(40L, ReplyTiming.of(with("stream_end" to 13_190, "first_shown" to 5_790))!!.shownAfterMs)
        assertNull("recorded before FlaK measured it", ReplyTiming.of(morph0324)!!.shownAfterMs)
        sheet(t)
        compose.waitForIdle()
        compose.onNodeWithText("Показано через 7,5 с після першого слова", substring = true).assertExists()
    }
}
