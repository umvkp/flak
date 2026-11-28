package dev.flak.ai

import dev.flak.ai.domain.GenerationState
import dev.flak.ai.ui.chat.RevealMode
import dev.flak.ai.ui.chat.RevealPacer
import dev.flak.ai.ui.chat.firstWordEnd
import dev.flak.ai.ui.chat.liveTail
import dev.flak.ai.ui.chat.revealEnd
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

/**
 * Main chat, 4.2.0-rc.12: a streamed reply is shown at an even pace (RevealPacer), whatever portions the
 * provider and Room deliver; a cut never splits a character or shows Markdown syntax that is about to vanish
 * (revealEnd), and the streamed tail never shows raw Markdown that turns into something else (liveTail).
 */
class StreamRevealTest {
    /** One shown frame: time (s), received length, shown length. */
    private data class Frame(val t: Double, val received: Int, val shown: Int)

    /**
     * Runs the pacer over [seconds] at [hz] while [arrivals] (time in s → characters) come in; the reply
     * finishes at [finishAt] (DRAIN) or is stopped at [stopAt] (SNAP).
     */
    private fun run(
        arrivals: List<Pair<Double, Int>>,
        seconds: Double,
        hz: Int = 120,
        finishAt: Double = Double.MAX_VALUE,
        stopAt: Double = Double.MAX_VALUE,
        text: (Int) -> CharSequence = { "x".repeat(it) },
    ): List<Frame> {
        val pacer = RevealPacer(0)
        val frames = mutableListOf<Frame>()
        val frame = 1.0 / hz
        var t = 0.0
        while (t <= seconds) {
            val received = arrivals.filter { it.first <= t + 1e-9 }.sumOf { it.second }
            val mode = when {
                t >= stopAt -> RevealMode.SNAP
                t >= finishAt -> RevealMode.DRAIN
                else -> RevealMode.LIVE
            }
            val shown = pacer.next(text(received), mode, (t * 1e9).toLong() + 1_000_000_000L)
            frames += Frame(t, received, shown)
            t += frame
        }
        return frames
    }

    private fun every(intervalMs: Int, chars: Int, untilMs: Int, fromMs: Int = 0) =
        (fromMs..untilMs step intervalMs).map { it / 1000.0 to chars }

    private fun coefficientOfVariation(values: List<Int>): Double {
        val mean = values.average()
        return sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size) / mean
    }

    /** What the user sees in 50 ms windows: the raw portions alternate 40 and 0; the reveal stays close to 20. */
    @Test fun burstsEvery100msAreShownAtAnEvenPace() {
        val frames = run(every(100, 40, 3000), seconds = 3.5, finishAt = 3.0)
        val windows = (10 until 56).map { w ->
            val from = frames.last { it.t <= w * 0.05 + 1e-9 }.shown
            val to = frames.last { it.t <= (w + 1) * 0.05 + 1e-9 }.shown
            to - from
        }
        val raw = (10 until 56).map { w -> every(100, 40, 3000).count { it.first > w * 0.05 + 1e-9 && it.first <= (w + 1) * 0.05 + 1e-9 } * 40 }
        assertTrue("the raw portions are uneven: ${coefficientOfVariation(raw)}", coefficientOfVariation(raw) > 0.9)
        assertTrue("shown per 50 ms $windows", coefficientOfVariation(windows) < 0.3)
        assertTrue("never a frozen window $windows", windows.all { it > 0 })
        // Steady state: no pause longer than three frames between visible updates.
        val steady = frames.filter { it.t in 0.3..2.9 }
        var still = 0
        steady.zipWithNext { a, b -> still = if (b.shown == a.shown) still + 1 else 0; assertTrue("paused at ${b.t}", still <= 3) }
    }

    @Test fun theShownTextIsNeverFarBehindAndNeverAhead() {
        val frames = run(every(100, 40, 3000), seconds = 3.5, finishAt = 3.0)
        frames.zipWithNext { a, b -> assertTrue("monotonic at ${b.t}", b.shown >= a.shown) }
        assertTrue(frames.all { it.shown <= it.received })
        // 400 chars/s: never more than ~0.3 s behind.
        assertTrue("max backlog ${frames.maxOf { it.received - it.shown }}", frames.all { it.received - it.shown <= 120 })
        val done = frames.first { it.shown == frames.last().received }
        assertTrue("the finished reply shows its rest within 0.25 s (at ${done.t})", done.t <= 3.25)
    }

    @Test fun theFirstCharactersShowInTheFrameTheyArrive() {
        val frames = run(listOf(0.2 to 6) + every(100, 30, 1000, fromMs = 300), seconds = 1.2)
        val first = frames.first { it.received > 0 }
        assertTrue("shown in the arrival frame: $first", first.shown > 0)
    }

    @Test fun aLargePortionIsTypedOutWithinAboutHalfASecond() {
        val frames = run(listOf(0.1 to 3000), seconds = 1.2)
        val arrival = frames.first { it.received > 0 }
        assertTrue("not all at once: $arrival", arrival.shown in 1 until 3000)
        val done = frames.first { it.shown == 3000 }
        assertTrue("within 0.75 s: ${done.t}", done.t - arrival.t <= 0.75)
    }

    @Test fun aSlowModelIsShownAsItArrives() {
        // ~30 chars/s in 5-character tokens.
        val frames = run(every(166, 5, 3000), seconds = 3.2)
        assertTrue("backlog ${frames.maxOf { it.received - it.shown }}", frames.all { it.received - it.shown <= 12 })
        assertEquals(frames.last().received, frames.last().shown)
    }

    @Test fun stopShowsEverythingReceivedAtOnce() {
        val frames = run(listOf(0.0 to 10, 0.5 to 900), seconds = 1.0, stopAt = 0.52)
        val stop = frames.first { it.t >= 0.52 }
        assertEquals("Stop never waits for the reveal", stop.received, stop.shown)
    }

    @Test fun theModeFollowsTheStatus() {
        assertEquals(RevealMode.LIVE, RevealMode.of(GenerationState.Streaming))
        assertEquals(RevealMode.SNAP, RevealMode.of(GenerationState.Cancelled))
        assertEquals(RevealMode.SNAP, RevealMode.of(GenerationState.Failed))
        assertEquals(RevealMode.DRAIN, RevealMode.of(GenerationState.Completed))
        assertEquals(RevealMode.DRAIN, RevealMode.of(GenerationState.ToolCall))
    }

    @Test fun textThatShrinksOrWasNotWatchedIsShownAsItIs() {
        val pacer = RevealPacer(0)
        val base = 1_000_000_000L
        pacer.next("x".repeat(500), RevealMode.LIVE, base)
        val partly = pacer.next("x".repeat(500), RevealMode.LIVE, base + 16_000_000)
        assertTrue(partly in 1 until 500)
        assertTrue("clamped to a shorter text", pacer.next("x".repeat(3), RevealMode.LIVE, base + 32_000_000) <= 3)
        val pacer2 = RevealPacer(0)
        pacer2.next("x".repeat(500), RevealMode.LIVE, base)
        pacer2.next("x".repeat(500), RevealMode.LIVE, base + 16_000_000)
        // No frame for a second with text still to show (the app was in the background): no typing it out again.
        assertEquals(800, pacer2.next("x".repeat(800), RevealMode.LIVE, base + 1_100_000_000))
    }

    // --- Where a cut may end --------------------------------------------------------------------

    @Test fun aCutNeverSplitsACharacter() {
        listOf("Ок 👍🏽 далі", "Прапор 🇺🇦🇺🇦 тут", "Сім'я 👨‍👩‍👧 разом", "й з бревісом", "Keycap 1️⃣ x").forEach { text ->
            val visible = (0..text.length).map { text.substring(0, revealEnd(text, it)) }.distinct()
            visible.forEach { prefix ->
                assertFalse("$text → «$prefix» ends in a surrogate", prefix.isNotEmpty() && prefix.last().isHighSurrogate())
                assertFalse("$text → «$prefix» ends before a joiner", text.length > prefix.length && text[prefix.length] == '‍')
                assertFalse("$text → «$prefix» ends after a joiner", prefix.endsWith("‍"))
                if (text.startsWith("Прапор") && prefix.length > 7) {
                    val flags = prefix.substring(7).codePoints().filter { it in 0x1F1E6..0x1F1FF }.count()
                    assertEquals("«$prefix» holds whole flags", 0L, flags % 2)
                }
            }
        }
        val combining = "\u0438\u0306 x"
        assertEquals("a combining mark stays with its letter", 2, revealEnd(combining, 1))
        assertEquals("a skin tone stays with its hand", "Ок 👍🏽".length, revealEnd("Ок 👍🏽 далі", "Ок 👍".length))
    }

    @Test fun aCutNeverEndsOnMarkdownSyntax() {
        val text = "Це **важливо** і `код` та [сайт](https://example.com/a/b) далі."
        (0..text.length).forEach { n ->
            val end = revealEnd(text, n)
            assertTrue(end >= n)
            if (end in 1 until text.length && !text[end].isWhitespace()) assertFalse("«${text.substring(0, end)}» ends on a marker", text[end - 1] in "*`_~\\")
            val prefix = text.substring(0, end)
            val open = prefix.lastIndexOf("](")
            if (open >= 0) assertTrue("«$prefix» stops inside a link destination", prefix.indexOf(')', open) >= 0)
        }
    }

    /** A word is shown whole, with its punctuation: in part it grew past the line end and jumped to the next line. */
    @Test fun wordsAreShownWhole() {
        val text = "Перевірте міграцію тестом, а потім — випуск. Дуже-дуже-довге-слово-що-перевищує-тридцять-два-символи кінець"
        (0..text.length).forEach { n ->
            val end = revealEnd(text, n)
            val wordStart = text.lastIndexOf(' ', (end - 1).coerceAtLeast(0)) + 1
            val wordEnd = text.indexOf(' ', end).let { if (it < 0) text.length else it }
            // The last word may still be arriving: the end of the received text is no word end.
            val longWord = wordEnd - wordStart >= 32 || wordEnd == text.length
            assertTrue("«${text.substring(0, end)}» ends inside a word", end == 0 || end == text.length || text[end].isWhitespace() || text[end - 1].isWhitespace() || longWord)
        }
        assertEquals("the word «Перевірте» whole", 9, revealEnd(text, 3, limit = 20))
        assertTrue("never past the limit", revealEnd(text, 3, limit = 5) <= 5)
    }

    /** While the reply arrives, a word whose end has not arrived waits for it; a stalled stream shows it. */
    @Test fun aWordStillArrivingWaitsForItsEnd() {
        val reply = "Після цього запустіть застосунок на старій версії бази і переконайтеся що все гаразд"
        val pacer = RevealPacer(0)
        var t = 1_000_000_000L
        var received = 0
        while (received < reply.length) {
            received = minOf(reply.length, received + 3)
            repeat(2) {
                val shown = pacer.next(reply.substring(0, received), RevealMode.LIVE, t)
                // Before the first space it may be a language without spaces: nothing is held.
                if (shown in 1 until received && reply.substring(0, received).contains(' ')) assertTrue("«${reply.substring(0, shown)}» of «${reply.substring(0, received)}»", reply[shown].isWhitespace() || reply[shown - 1].isWhitespace())
                t += 16_666_667L
            }
        }
        // The last word has no space after it: it shows once nothing more arrives for a quarter of a second.
        val partial = reply.substring(0, reply.length - 2)
        val p2 = RevealPacer(0)
        var shown = 0
        var now = 1_000_000_000L
        repeat(40) { shown = p2.next(partial, RevealMode.LIVE, now); now += 16_666_667L }
        assertEquals(partial.length, shown)
    }

    // --- The streamed tail as it is shown -------------------------------------------------------

    @Test fun pendingLinesAreNotShownUntilTheySayWhatTheyAre() {
        assertEquals("a dash under a line made it a heading for a moment", "Абзац", liveTail("Абзац\n-"))
        assertEquals("Абзац", liveTail("Абзац\n- "))
        assertEquals("Абзац", liveTail("Абзац\n="))
        assertEquals("Вступ", liveTail("Вступ\n1."))
        assertEquals("Вступ", liveTail("Вступ\n##"))
        assertEquals("a table row before its delimiter row", "Таблиця:", liveTail("Таблиця:\n| Модель | Ціна |"))
        assertEquals("", liveTail("**"))
        assertEquals("- пункт", liveTail("- пункт"))
        assertEquals("1. пункт", liveTail("1. пункт"))
        assertEquals("## Заголовок", liveTail("## Заголовок"))
        assertEquals("Рік 2024 був", liveTail("Рік 2024 був"))
    }

    @Test fun openSpansAreClosedAndBareMarkersHidden() {
        assertEquals("Це **важ**", liveTail("Це **важ"))
        assertEquals("trailing spaces stay after the closer", "Це **важливо** ", liveTail("Це **важливо "))
        assertEquals("Це **так** і **ще**", liveTail("Це **так** і **ще"))
        assertEquals("Виклич `run`", liveTail("Виклич `run"))
        assertEquals("Це **жирний `код`**", liveTail("Це **жирний `код"))
        assertEquals("a bare opener is hidden", "Це ", liveTail("Це **"))
        assertEquals("Це ", liveTail("Це `"))
        assertEquals("multiplication is no emphasis", "2 * 3 = 6", liveTail("2 * 3 = 6"))
        assertEquals("intraword stays as written", "x**2", liveTail("x**2"))
        assertEquals("a closed span is untouched", "**так**", liveTail("**так**"))
        assertEquals("only the last line", "**a\nb", liveTail("**a\nb"))
    }

    /**
     * MD-13 (Pixel 10 8.1.11, DeepSeek, Kotlin Channels): «returning ``» had no closing «``», so the finished render shows it as
     * written, but the live tail closed it as a code span: the rest of the paragraph streamed in monospace for seconds, with
     * «`isClosedForReceive`» in raw backticks, and turned back to prose when the paragraph ended. An opener whose run never
     * comes again is text once another code span follows it, as CommonMark reads it.
     */
    @Test fun aLoneDoubleBacktickNeverTurnsTheRestOfAParagraphIntoCode() {
        val prose = "On the receiving side, `tryReceive().getOrNull()` returning `` is ambiguous on purpose: it means either " +
            "that the channel is momentarily empty or that it is closed, and if you care which, you check `isClosedForReceive` as well."
        assertEquals("the paragraph as written", prose, liveTail(prose))
        assertEquals("the span being typed after it is the one closed", prose.substringBefore("Receive`") + "`",
            liveTail(prose.substringBefore("Receive`")))
        val longer = prose.substringBefore(" or that it is closed")
        assertEquals("a lone opener with a sentence after it is text", longer, liveTail(longer))
        assertEquals("a short span just opened is still shown as code", "Call ``run``", liveTail("Call ``run"))
        assertEquals("an inline call as long as the user's reply had", "chain `asFlow().map { parse(it) }.filter { it.isValid }`",
            liveTail("chain `asFlow().map { parse(it) }.filter { it.isValid }"))
        assertEquals("a double span with a backtick inside, closed", "Write `` `x` `` here", liveTail("Write `` `x` `` here"))
        assertEquals("a double span still being typed with nothing after it", "Use ``a b``", liveTail("Use ``a b"))
        assertEquals("a single backtick inside a double span", "Use `` a ` b `` here", liveTail("Use `` a ` b `` here"))
    }

    @Test fun aLinkStillArrivingShowsAsItsText() {
        assertEquals("a label that may become a link waits", "Див. ", liveTail("Див. [сай"))
        assertEquals("Див. ", liveTail("Див. [сайт]"))
        assertEquals("a citation shows once it is known not to be a link", "Див. [1] і", liveTail("Див. [1] і"))
        assertEquals("Див. [сайт]()", liveTail("Див. [сайт](https://exa"))
        assertEquals("Див. [сайт]()", liveTail("Див. [сайт]("))
        assertEquals("Див. [сайт](https://example.com) і", liveTail("Див. [сайт](https://example.com) і"))
    }

    /** UI-49: a reply revealed from its beginning starts with its first word, never empty (its bubble fell short of «Пише…»). */
    @Test fun aHeldReplyStartsWithItsFirstWord() {
        assertEquals("Ага,".length, firstWordEnd("Ага, іди. Я теж очі заплющу."))
        assertEquals("  Привіт".length, firstWordEnd("  Привіт ти"))
        assertEquals("Слово".length, firstWordEnd("Слово"))
        assertEquals(0, firstWordEnd(""))
        assertTrue("never inside a marker", firstWordEnd("**Так** звісно").let { it == 0 || it >= "**Так**".length })
    }
}
