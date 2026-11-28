package dev.flak.ai

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.ui.chat.FADE_CHARS
import dev.flak.ai.ui.chat.LocalComposeProse
import dev.flak.ai.ui.chat.SmoothMarkdown
import dev.flak.ai.ui.chat.smoothParseDispatcher
import dev.flak.ai.ui.theme.FlakTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI-25 (the user, 2026-10-21: «в головному чаті коли швидко зявляється текст таке враження наче миготить»): a fast reply
 * through the real SmoothMarkdown and Compose prose, frame by frame. Each word faded over 360 ms whatever the pace, so at
 * ~800 characters a second about 200 characters — three to four lines — were fading at once and the end of the reply
 * shimmered. Now the soft front is a few words, and a word that is shown never gets fainter again (UI-08).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FastReplyFadeFrontUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var text by mutableStateOf("")
    private var status by mutableStateOf(GenerationState.Streaming)

    private val reply = """
        Привіт! Ось короткий **огляд** того, що треба знати про `withTimeoutOrNull` і корутини в Kotlin, якщо ви пишете під Android.

        ## Основне

        1. **Скасування** — корутина перевіряє `isActive` у точках призупинення й завершується чисто.
        2. *Таймаут* повертає `null`, якщо час вийшов [1], а не кидає виняток, як `withTimeout`.
        3. Детальніше в [документації](https://kotlinlang.org/docs/cancellation-and-timeouts.html) і на сторінці 2 * 3 = 6.

        - Перший пункт із _курсивом_ і ~~закресленим~~ текстом, щоб перевірити стилі в списку
        - Другий пункт: ціна 100 $ або 20 % знижки 😊

        Отже, коротко: використовуйте `withTimeoutOrNull`, коли таймаут — це нормальний результат, а не помилка. Якщо потрібно, я можу показати приклад із тестом і поясненням кожного рядка.
    """.trimIndent()

    @Before fun setUp() { smoothParseDispatcher = Dispatchers.Unconfined }
    @After fun tearDown() { smoothParseDispatcher = Dispatchers.Default }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    /** Every Compose prose text of the reply with each character's alpha. */
    private fun shown(): List<Pair<String, FloatArray>> =
        compose.onAllNodes(hasAnyAncestor(hasTestTag("compose-prose")), useUnmergedTree = true).fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull() }
            .map { it.text to alphas(it) }

    private fun alphas(s: AnnotatedString) = FloatArray(s.length) { 1f }.also { a ->
        s.spanStyles.forEach { r -> val c = r.item.color; if (c != Color.Unspecified) for (i in r.start until r.end.coerceAtMost(s.length)) a[i] = minOf(a[i], c.alpha) }
    }

    @Test fun aFastReplyFadesInOverAFewWordsAndNoShownWordGetsFainter() {
        compose.setContent {
            FlakTheme(mode = "Light", palette = "Default") {
                CompositionLocalProvider(LocalComposeProse provides true) {
                    Column(Modifier.width(380.dp)) { SmoothMarkdown(text, status, emptyList(), {}, "m") }
                }
            }
        }
        compose.mainClock.autoAdvance = false
        frame()
        val problems = mutableListOf<String>()
        var previous = emptyList<Pair<String, FloatArray>>()
        var mostFading = 0
        var received = 0
        // A fast provider: 45 characters every 3 frames, about 900 a second (DeepSeek V4.1 Flash on Pixel 10, 2026-10-20).
        for (n in 0 until 160) {
            if (n % 3 == 0 && received < reply.length) { received = minOf(reply.length, received + 45); text = reply.substring(0, received) }
            if (received == reply.length) status = GenerationState.Completed
            frame()
            val now = shown()
            now.forEachIndexed { i, (t, a) ->
                val (pt, pa) = previous.getOrNull(i) ?: return@forEachIndexed
                for (j in 0 until minOf(t.length, pt.length)) if (t[j] == pt[j] && a[j] < pa[j] - 0.01f) {
                    problems += "frame $n: «${t.substring(maxOf(0, j - 10), minOf(t.length, j + 10))}» got fainter ${pa[j]} → ${a[j]}"; break
                }
            }
            if (received < reply.length) mostFading = maxOf(mostFading, now.sumOf { (_, a) -> a.count { it < 0.99f } })
            previous = now
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
        // The newest portion of a frame plus a front of FADE_CHARS in the live block and in the one before it.
        assertTrue("at most a few words fade at once, not lines: $mostFading characters", mostFading <= 3 * FADE_CHARS)
        assertEquals("the reply ends whole and opaque", 0, previous.sumOf { (_, a) -> a.count { it < 1f } })
    }
}
