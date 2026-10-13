package dev.flak.ai

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.ui.chat.SmoothMarkdown
import dev.flak.ai.ui.chat.smoothParseDispatcher
import dev.flak.ai.ui.theme.FlakTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Main chat: a streamed reply with a heading, a fenced code block, a table and a list, frame by frame. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmoothStreamingBlocksUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var text by mutableStateOf("")
    private var status by mutableStateOf(GenerationState.Streaming)

    private val reply = """
        ## Налаштування

        Ось приклад конфігурації для **Gradle**:

        ```kotlin
        android {
            compileSdk = 36
            defaultConfig { minSdk = 29 }
        }
        ```

        | Параметр | Значення | Опис |
        |---|---|---|
        | compileSdk | 36 | Версія SDK для збирання |
        | minSdk | 29 | Найстаріша підтримувана версія |

        - Перший пункт списку
        - Другий пункт із `кодом`

        Готово.
    """.trimIndent()

    @Before fun setUp() { smoothParseDispatcher = Dispatchers.Unconfined }

    @After fun tearDown() { smoothParseDispatcher = Dispatchers.Default }

    private fun show() {
        compose.setContent {
            FlakTheme(mode = "Light", palette = "Default") {
                Column(Modifier.width(380.dp).testTag("host")) { SmoothMarkdown(text, status, emptyList(), {}, "m") }
            }
        }
        compose.mainClock.autoAdvance = false
        frame()
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun textViews(): List<TextView> {
        val out = mutableListOf<TextView>()
        fun walk(v: View) {
            if (v is TextView && v.isShown) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(compose.activity.window.decorView)
        return out
    }

    private fun hostHeight() = compose.onNodeWithTag("host").fetchSemanticsNode().size.height

    @Test fun headingsCodeTablesAndListsNeverShowRawSyntaxOrJump() {
        show()
        val problems = linkedSetOf<String>()
        var previousHeight = 0
        var received = 0
        var n = 0
        var shot = false
        while (received < reply.length || n < 40) {
            if (n % 6 == 0 && received < reply.length) {
                received = minOf(reply.length, received + 23)
                text = reply.substring(0, received)
            }
            if (received == reply.length && n % 6 == 0) status = GenerationState.Completed
            frame()
            n++
            textViews().forEach { v ->
                val t = v.text.toString()
                if (t.contains("```")) problems += "raw fence in a text view: «${t.takeLast(60)}»"
                if (Regex("(?m)^\\s*#{1,6}(\\s|$)").containsMatchIn(t)) problems += "raw heading marker: «${t.take(40)}»"
                if (Regex("(?m)^\\s*\\|").containsMatchIn(t)) problems += "raw table row: «${t.take(60)}»"
                if (t.contains("**")) problems += "raw bold marker: «${t.takeLast(40)}»"
            }
            val height = hostHeight()
            if (height < previousHeight - 1) problems += "height dropped $previousHeight → $height at ${text.length} chars"
            previousHeight = height
            if (!shot && received > reply.length * 2 / 3) { compose.onRoot().captureRoboImage("build/screens/smooth_streaming_blocks_mid.png"); shot = true }
        }
        compose.mainClock.advanceTimeBy(500)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.onRoot().captureRoboImage("build/screens/smooth_streaming_blocks_done.png")
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
