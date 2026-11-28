package dev.flak.ai

import android.text.Spanned
import android.text.style.URLSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.SideEffect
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
import dev.flak.ai.ui.chat.MarkdownRenderer
import dev.flak.ai.ui.chat.MessageBlock
import dev.flak.ai.ui.chat.MessageContent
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

/**
 * Main chat, 4.2.0-rc.12: the reply text as SmoothMarkdown shows it, frame by frame, while the received text
 * grows in bursts (a 37-character portion every ~100 ms, as Room delivers it). The text grows on most frames
 * instead of once per portion, earlier lines never move to another line, a block keeps its TextView through
 * the stream and its end, the height never drops, only the text recomposes per frame, Stop shows all at once
 * and the finished render is the Markdown of the whole reply.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmoothStreamingUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var text by mutableStateOf("")
    private var status by mutableStateOf(GenerationState.Streaming)
    private var hostCompositions = 0

    private val reply = """
        Ось план **міграції** бази даних на нову схему, з урахуванням `Room` і резервних копій, щоб нічого не втратити по дорозі.

        1. Зробіть резервну копію: див. [документацію](https://developer.android.com/training/data-storage/room/migrating-db-versions) перед початком.
        2. Додайте нову колонку з **типовим значенням**, щоб старі рядки лишились коректними.
        3. Перевірте міграцію тестом `MigrationTestHelper` на копії реальних даних.

        Після цього запустіть застосунок на старій версії бази, оновіть його і переконайтеся, що всі записи на місці, а нові поля мають очікувані значення. Якщо щось пішло не так, відновіть копію і повторіть крок із тестом, перш ніж випускати оновлення для всіх.

        Готово — 👍🏽 і 🇺🇦, а сім'я 👨‍👩‍👧 задоволена.
    """.trimIndent()

    @Before fun setUp() { smoothParseDispatcher = Dispatchers.Unconfined }

    @After fun tearDown() { smoothParseDispatcher = Dispatchers.Default }

    private fun show(initial: String = "", initialStatus: GenerationState = GenerationState.Streaming) {
        text = initial
        status = initialStatus
        compose.setContent {
            FlakTheme(mode = "Light", palette = "Default") {
                Column(Modifier.width(380.dp).testTag("host")) {
                    SideEffect { hostCompositions++ }
                    SmoothMarkdown(text, status, emptyList(), {}, "m")
                }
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

    private fun normalize(s: String) = s.replace("▍", "").replace(Regex("\\s+"), " ").trim()

    private fun shown() = normalize(textViews().joinToString("\n") { it.text.toString() })

    private fun lines(view: TextView): List<String> {
        val layout = view.layout ?: return emptyList()
        // A line's trailing spaces are invisible (the caret's own space ends a line until the next word).
        return (0 until layout.lineCount).map { view.text.substring(layout.getLineStart(it), layout.getLineEnd(it)).trimEnd() }
    }

    private fun hostHeight() = compose.onNodeWithTag("host").fetchSemanticsNode().size.height

    /** The finished render of the whole reply, block by block (Markwon draws list numbers outside the text). */
    private fun rendered(markdown: String = reply): List<String> {
        val renderer = MarkdownRenderer(compose.activity, false, 42f)
        return MessageContent.parse(markdown).blocks.filterIsInstance<MessageBlock.Prose>().map { renderer.parse(it.markdown).toString() }
    }

    /** The received text grows by [chunk] characters every [every] frames until the reply is whole. */
    private fun stream(chunk: Int = 37, every: Int = 6, onFrame: (received: Int) -> Unit) {
        var received = 0
        var n = 0
        while (received < reply.length) {
            if (n % every == 0) {
                received = minOf(reply.length, received + chunk)
                text = reply.substring(0, received)
            }
            frame()
            onFrame(received)
            n++
        }
    }

    @Test fun aBurstyReplyGrowsFrameByFrameAndKeepsItsLinesAndTextViews() {
        show()
        val expected = rendered()
        val whole = normalize(expected.joinToString("\n"))
        val seenViews = linkedSetOf<TextView>()
        val linesOf = mutableMapOf<TextView, List<String>>()
        var growingFrames = 0
        var frames = 0
        var previous = ""
        var previousHeight = 0
        var arrivals = 0
        var lastReceived = 0
        var midShot = false
        stream { received ->
            if (received != lastReceived) { arrivals++; lastReceived = received }
            frames++
            val now = shown()
            assertTrue("never shows what did not arrive or will not stay:\n«$now»", whole.startsWith(now))
            if (now.length > previous.length) growingFrames++
            assertTrue("the text never shrinks", now.length >= previous.length)
            previous = now
            val height = hostHeight()
            assertTrue("the height never drops ($previousHeight → $height)", height >= previousHeight - 1)
            previousHeight = height
            textViews().forEach { view ->
                seenViews += view
                val now = lines(view)
                val before = linesOf[view]
                // Every line but the last is final: appended text never moves earlier words.
                if (before != null && before.size > 1) assertEquals("earlier lines of «${view.text.take(30)}» moved", before.dropLast(1), now.take(before.size - 1))
                linesOf[view] = now
            }
            if (!midShot && received > reply.length / 2) {
                compose.onRoot().captureRoboImage("build/screens/smooth_streaming_mid.png")
                midShot = true
            }
        }
        val streamingFrames = frames
        // The reply arrived in ~1 portion per 6 frames; it is shown growing on most frames.
        assertTrue("grew on $growingFrames of $streamingFrames frames", growingFrames >= streamingFrames * 0.6)
        assertTrue("arrivals $arrivals vs growing frames $growingFrames", growingFrames >= arrivals * 3)
        assertTrue("only the text recomposes per frame: host $hostCompositions, arrivals $arrivals", hostCompositions <= arrivals + 3)

        // The end: the rest within 0.25 s, then the finished Markdown.
        status = GenerationState.Completed
        val before = textViews().associateWith { lines(it) }
        repeat(16) { frame(); seenViews += textViews() }
        compose.mainClock.advanceTimeBy(500)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val finished = textViews()
        assertEquals("the finished render is the reply's Markdown", expected, finished.map { it.text.toString() })
        assertEquals("one TextView per block, never re-created", finished.toSet(), seenViews)
        before.forEach { (view, lines) -> if (lines.size > 1) assertEquals("the end re-wrapped «${view.text.take(30)}»", lines.dropLast(1), lines(view).take(lines.size - 1)) }
        val spans = finished.first().text as Spanned
        val bold = spans.getSpans(0, spans.length, io.noties.markwon.core.spans.StrongEmphasisSpan::class.java)
        assertTrue("bold «міграції»", bold.any { spans.subSequence(spans.getSpanStart(it), spans.getSpanEnd(it)).toString() == "міграції" })
        val list = finished[1].text as Spanned
        assertTrue("the link is a link", list.getSpans(0, list.length, URLSpan::class.java).any { it.url.startsWith("https://developer.android.com") })
        assertFalse("no caret after the end", finished.any { it.text.contains("▍") })
        compose.onRoot().captureRoboImage("build/screens/smooth_streaming_done.png")
    }

    @Test fun stopShowsEverythingReceivedInTheNextFrame() {
        show()
        text = reply.substring(0, 40)
        repeat(3) { frame() }
        text = reply
        frame()
        assertTrue("a large portion is not shown at once", shown().length < normalize(reply).length / 2)
        status = GenerationState.Cancelled
        // The text is whole in this frame's composition; the block that was streaming shows its parse in the next.
        repeat(2) { frame() }
        assertEquals(normalize(rendered().joinToString("\n")), shown())
    }

    @Test fun aFinishedReplyShowsItsRestWithinAFifthOfASecond() {
        show()
        text = reply.substring(0, 40)
        repeat(3) { frame() }
        text = reply
        status = GenerationState.Completed
        val whole = normalize(rendered().joinToString("\n"))
        var frames = 0
        while (shown() != whole || textViews().any { it.text.contains("▍") }) {
            frame()
            frames++
            assertTrue("still revealing after $frames frames: ${shown().length}/${whole.length}", frames <= 16)
        }
    }

    /** Opened while it streams, scrolled back into view, or finished: what was received is not typed out again. */
    @Test fun textReceivedBeforeTheRowAppearedIsShownWhole() {
        show(reply.substring(0, 300), GenerationState.Streaming)
        val first = shown()
        assertTrue(first, first.startsWith("Ось план міграції") && first.length > 200)
        repeat(10) { frame() }
        assertEquals("nothing is typed out again", first, shown())
    }
}
