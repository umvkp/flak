package dev.flak.ai.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import dev.flak.ai.domain.Citation
import dev.flak.ai.domain.GenerationState
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The main chat shows a streamed reply at an even pace (4.2.0-rc.12). Before, the text appeared in the portions
 * the provider sent and Room delivered (a save at most every 50 ms, then a re-query), so a burst of a whole
 * sentence showed in one frame and the next frames showed nothing. Since 4.2.0-rc.14 every chat (character, project,
 * agent) shows its reply this way too (the user: «зроби чати всюди плавними»).
 */
val LocalSmoothStreaming = staticCompositionLocalOf { false }

/**
 * Whether a growing reply's height follows its text over a short spring ([growingHeight]). Only where the list follows the
 * reply's end (a character chat, a messenger): there the spring turns each new line into a glide. In the main, project and
 * agent chats the sent message stands at the top and the reply grows under it with nothing moving (UI-14), so the spring only
 * clipped the newest line for ~200 ms (main chat audit, 2026-10-18: «мені не подобається робота основного чату»).
 */
val LocalGrowSmoothly = staticCompositionLocalOf { true }

/** How the reply's status lets the reveal move: still arriving, finished (show the rest quickly), or show it all now. */
internal enum class RevealMode {
    LIVE, DRAIN, SNAP;

    companion object {
        /** Stop and a failure show everything received at once: Stop never waits for the reveal. */
        fun of(status: GenerationState) = when (status) {
            GenerationState.Streaming -> LIVE
            GenerationState.Cancelled, GenerationState.Failed -> SNAP
            else -> DRAIN
        }
    }
}

/**
 * Decides, frame by frame, how much of the received text is shown. The speed follows the measured arrival
 * rate plus a correction toward a small buffer of about one arrival gap, so a reply arriving in bursts every
 * 50–250 ms is shown as a steady stream about one gap behind. A large burst is never more than [MAX_BEHIND]
 * behind; a finished reply shows its rest within [DRAIN_TIME].
 *
 * Positions are in UTF-16 units of the received text; [revealEnd] keeps a cut out of a character and out of
 * Markdown syntax that is invisible once rendered.
 */
internal class RevealPacer(start: Int, private val held: Boolean = false, private val drainTime: Double = DRAIN_TIME) {
    var shown = start
        private set

    private var known = start
    private var lastFrame = 0L
    private var lastUpdate = 0L
    private var lastArrival = 0L
    private var rate = 0.0
    private var gap = DEFAULT_GAP
    private var credit = 0.0
    private var behindAtLastFrame = false
    private var drainStart = 0L

    fun next(target: CharSequence, mode: RevealMode, now: Long): Int {
        val length = target.length
        if (shown > length) shown = length
        if (mode == RevealMode.SNAP) {
            shown = length
            known = length
            behindAtLastFrame = false
            return shown
        }
        // Not drawn for a while with text still to show (the row was scrolled away, the app was in the
        // background): what arrived meanwhile is not typed out again.
        if (behindAtLastFrame && lastFrame != 0L && now - lastFrame > UNWATCHED_NANOS) shown = length
        if (length > known) arrived(length - known, now) else if (length < known) lastArrival = 0L
        known = length
        val resumed = !behindAtLastFrame
        val dt = if (resumed || lastFrame == 0L) FRAME_SECONDS else ((now - lastFrame) / 1e9).coerceIn(0.0, MAX_STEP_SECONDS)
        lastFrame = now
        val limit = shownLimit(target, mode, now)
        val backlog = limit - shown
        if (backlog <= 0) {
            credit = 0.0
            behindAtLastFrame = false
            drainStart = 0L
            return shown
        }
        // The first character after a pause shows in this frame: no added latency.
        if (resumed) credit = max(credit, 1.0)
        else if (now - lastUpdate < MIN_UPDATE_NANOS) {
            // At most once a frame (a 120 Hz screen gets every frame; it was ~60 a second, every other frame, main chat audit
            // 2026-10-18): each update re-lays out only the live block.
            credit += speed(backlog, mode, now) * dt
            behindAtLastFrame = true
            return shown
        }
        credit += speed(backlog, mode, now) * dt
        val step = credit.toInt()
        if (step <= 0) {
            behindAtLastFrame = true
            return shown
        }
        val drainOver = mode == RevealMode.DRAIN && drainStart != 0L && now - drainStart >= (drainTime * 1e9).toLong()
        val end = if (drainOver) length else revealEnd(target, shown + step, limit)
        // A whole word may be more than this frame's share: the next frames wait for it.
        credit = max(-MAX_TOKEN.toDouble(), credit - (end - shown))
        shown = end
        lastUpdate = now
        behindAtLastFrame = shown < limit
        return shown
    }

    /**
     * How far the reveal may go now. While the reply still arrives, a word whose end has not arrived yet
     * waits for it (at most [MAX_HELD] characters, at most [HOLD_NANOS] after the last arrival): shown in
     * part, it grew past the line end and jumped to the next line. Text without spaces is never held.
     */
    private fun shownLimit(target: CharSequence, mode: RevealMode, now: Long): Int {
        val length = target.length
        if (mode != RevealMode.LIVE || length == 0 || target[length - 1].isWhitespace() || now - lastArrival >= HOLD_NANOS) return length
        var i = length - 1
        while (i >= 0 && length - i <= MAX_HELD) {
            if (target[i].isWhitespace()) return max(i + 1, shown)
            i--
        }
        return length
    }

    private fun speed(backlog: Int, mode: RevealMode, now: Long): Double {
        val lag = gap.coerceIn(MIN_LAG, MAX_LAG)
        var speed = max(rate, MIN_RATE) + (backlog - rate * lag) / CATCH_UP
        speed = max(speed, backlog / MAX_BEHIND)
        if (mode == RevealMode.DRAIN) {
            if (drainStart == 0L) drainStart = now
            val left = drainTime - (now - drainStart) / 1e9
            // A held reply arrived in one piece: no arrival rate to follow, an even pace over its own time.
            if (held) return max(backlog / max(left, FRAME_SECONDS), MIN_RATE)
            speed = max(speed, backlog / max(left, FRAME_SECONDS))
        } else drainStart = 0L
        return max(speed, MIN_RATE)
    }

    private fun arrived(chars: Int, now: Long) {
        if (lastArrival == 0L) {
            // Nothing measured yet: show the first portion over about one gap.
            rate = max(rate, max(MIN_RATE, chars / FIRST_SPREAD))
            lastArrival = now
            return
        }
        val dt = ((now - lastArrival) / 1e9).coerceAtLeast(FRAME_SECONDS)
        lastArrival = now
        val weight = 1 - exp(-dt / RATE_MEMORY)
        rate += (chars / dt - rate) * weight
        gap += (dt.coerceAtMost(MAX_GAP) - gap) * GAP_WEIGHT
    }

    companion object {
        const val FRAME_SECONDS = 1.0 / 60
        const val MAX_STEP_SECONDS = 0.05
        const val MIN_UPDATE_NANOS = 7_000_000L
        const val UNWATCHED_NANOS = 400_000_000L
        const val MIN_RATE = 40.0
        const val FIRST_SPREAD = 0.1
        const val DEFAULT_GAP = 0.08
        const val MIN_LAG = 0.04
        const val MAX_LAG = 0.25
        const val MAX_GAP = 0.5
        const val GAP_WEIGHT = 0.3
        const val RATE_MEMORY = 0.5
        const val CATCH_UP = 0.3
        const val MAX_BEHIND = 0.6
        const val DRAIN_TIME = 0.2
        const val MAX_HELD = 24
        const val HOLD_NANOS = 250_000_000L
        /** A reply held until complete (a character's checked prose) is typed out at about this pace, within [HELD_MIN]..[HELD_MAX]. */
        const val HELD_RATE = 900.0
        const val HELD_MIN = 0.35
        const val HELD_MAX = 1.2

        fun heldTime(length: Int) = (length / HELD_RATE).coerceIn(HELD_MIN, HELD_MAX)
    }
}

private const val ZWJ = '\u200D'
private const val MARKERS = "*_~`\\"

/** The longest word that is shown whole rather than split across frames. */
private const val MAX_TOKEN = 32

/**
 * Where a reveal of [wanted] characters may end, at most at [limit]: at the end of a word (with its punctuation:
 * «копій,» shown as «копій» first moved to the next line when the comma arrived), never inside a character (a
 * surrogate pair, a combining mark, an emoji sequence or flag), never right after a Markdown marker run (`**`,
 * `_`, `` ` ``, `\`: the run would show as raw syntax for a frame), and never inside a link destination, which is
 * invisible once rendered.
 */
internal fun revealEnd(text: CharSequence, wanted: Int, limit: Int = text.length): Int {
    val end = limit.coerceIn(0, text.length)
    var n = wanted.coerceIn(0, end)
    var guard = 0
    while (n in 1 until end && guard++ < 64) {
        val before = n
        while (n < end && joinsPrevious(text, n)) n++
        if (n < end && text[n - 1] in MARKERS && !text[n].isWhitespace()) n++
        if (n < end) n = afterLinkDestination(text, n, end)
        if (n < end && !text[n - 1].isWhitespace() && !text[n].isWhitespace()) {
            var j = n
            while (j < end && !text[j].isWhitespace() && j - n < MAX_TOKEN) j++
            // The end of the received text is no word end: the word may still be arriving.
            if (j < end && text[j].isWhitespace()) n = j
        }
        if (n == before) break
    }
    return n
}

private fun joinsPrevious(text: CharSequence, i: Int): Boolean {
    val c = text[i]
    val previous = text[i - 1]
    if (c.isLowSurrogate() && previous.isHighSurrogate()) return true
    if (c == ZWJ || previous == ZWJ) return true
    val cp = Character.codePointAt(text, i)
    if (cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F) return true
    when (Character.getType(cp).toByte()) {
        Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> return true
    }
    // The second regional indicator of a flag.
    if (cp in 0x1F1E6..0x1F1FF) {
        var count = 0
        var j = i
        while (j >= 2 && Character.codePointAt(text, j - 2) in 0x1F1E6..0x1F1FF) { count++; j -= 2 }
        return count % 2 == 1
    }
    return false
}

/** Inside `](…` of the current line with its `)` already received: the cut moves past the `)`. */
private fun afterLinkDestination(text: CharSequence, n: Int, end: Int): Int {
    var i = n - 1
    val stop = max(0, n - 2000)
    while (i > stop && text[i] != '\n') {
        if (text[i] == ')') return n
        if (text[i] == '(' && text[i - 1] == ']') {
            var j = n
            while (j < end && text[j] != '\n') {
                if (text[j] == ')') return j + 1
                if (text[j] == ' ') return n
                j++
            }
            return n
        }
        i--
    }
    return n
}

/** The longest `[label` held back while it may still become a link. */
private const val MAX_PENDING_LABEL = 80

/**
 * The longest open code span the live tail shows as code (characters after its opener). An inline span names a call or a
 * value; past this the run is more likely a lone backtick in prose than code still being typed (MD-13).
 */
private const val MAX_OPEN_CODE = 48

/** A line that does not say yet what it is: a list, heading or quote marker without text, a table's first row. */
private val PENDING_LINE = Regex("\\s{0,3}(?:[-=]+|[*_+]{1,2}|#{1,6}|\\d{1,9}[.)]?|>)\\s*")

/**
 * The streamed tail block as the main chat shows it for one frame. Raw Markdown that is about to turn into
 * something else is not shown in between, so the line does not change and re-wrap when it does:
 * - a last line that does not say yet what it is (`-` under a line made that line a heading for a moment;
 *   `1.` was a paragraph before it became a list; a table row before its delimiter row was a line of pipes);
 * - a trailing marker run that opens nothing yet (`Це **`);
 * - a link destination still arriving (`[текст](https://exa` → `[текст]()`), and `[текст` before it is known
 *   whether it is a link;
 * - an open `**` or inline code span gets its closer, so it is bold or code from its first letter.
 * Only for display: the stored reply and the finished render are the text itself.
 */
internal fun liveTail(markdown: String): String {
    var text = markdown
    while (text.isNotEmpty()) {
        val start = text.lastIndexOf('\n') + 1
        val line = text.substring(start)
        if (PENDING_LINE.matches(line) || line.trimStart().startsWith("|")) text = text.substring(0, max(0, start - 1)) else break
    }
    if (text.isEmpty()) return text
    val start = text.lastIndexOf('\n') + 1
    var line = text.substring(start)
    // A destination still arriving.
    val link = line.lastIndexOf("](")
    if (link >= 0 && line.indexOf(')', link) < 0 && line.indexOf(' ', link) < 0) line = line.substring(0, link) + "]()"
    // `[текст` or `[текст]` may still become a link (its `[` and `]` then vanish): shown once that is known.
    else {
        val open = line.lastIndexOf('[')
        val close = if (open >= 0) line.indexOf(']', open) else -1
        if (open >= 0 && line.length - open <= MAX_PENDING_LABEL && (close < 0 || close == line.length - 1)) line = line.substring(0, open)
    }
    // A marker run that opens nothing yet.
    val bare = line.trimEnd()
    var runStart = bare.length
    while (runStart > 0 && bare[runStart - 1] in MARKERS) runStart--
    if (runStart < bare.length && (runStart == 0 || bare[runStart - 1].isWhitespace())) line = bare.substring(0, runStart)
    return text.substring(0, start) + closeOpenSpans(line)
}

/**
 * Closes an inline code span and a `**` left open on the last line, before its trailing spaces.
 *
 * A backtick run opens a span only if the same run comes again, as CommonMark reads it: one that never does is text, and the
 * next run opens instead. A run still open at the end may yet be closed, so it is shown as code while it is short
 * ([MAX_OPEN_CODE]); longer, it is text until its closer comes. MD-13 (Pixel 10 8.1.11, DeepSeek): a lone «``» before
 * «`isClosedForReceive`» streamed the rest of its paragraph in monospace for seconds, and the finished render made it prose.
 */
private fun closeOpenSpans(line: String): String {
    var code = 0
    var openedAt = 0
    var strong = false
    var i = 0
    while (i < line.length) {
        val c = line[i]
        when {
            c == '\\' && code == 0 -> i += 2
            c == '`' -> {
                val run = runLength(line, i, '`')
                when {
                    code == 0 -> { code = run; openedAt = i + run }
                    code == run -> code = 0
                    // Inside a span whose closer is still to come in this line: a backtick of its text.
                    hasRun(line, i + run, code) -> {}
                    // The opener's run never comes again: it was text, and this run opens instead.
                    else -> { code = run; openedAt = i + run }
                }
                i += run
            }
            code > 0 -> i++
            c == '*' -> {
                val run = runLength(line, i, '*')
                if (run == 2) {
                    val before = line.getOrNull(i - 1)
                    val after = line.getOrNull(i + 2)
                    if (!strong) strong = after != null && !after.isWhitespace() && (before == null || !before.isLetterOrDigit())
                    else if (before != null && !before.isWhitespace()) strong = false
                }
                i += run
            }
            else -> i++
        }
    }
    if (code > 0 && line.length - openedAt > MAX_OPEN_CODE) code = 0
    if (code == 0 && !strong) return line
    val body = line.trimEnd()
    return body + "`".repeat(code) + (if (strong) "**" else "") + line.substring(body.length)
}

/** Whether a run of exactly [length] backticks comes at or after [from]. */
private fun hasRun(text: String, from: Int, length: Int): Boolean {
    var i = text.indexOf('`', from)
    while (i >= 0) {
        val run = runLength(text, i, '`')
        if (run == length) return true
        i = text.indexOf('`', i + run)
    }
    return false
}

private fun runLength(text: String, from: Int, c: Char): Int {
    var i = from
    while (i < text.length && text[i] == c) i++
    return i - from
}

/**
 * The received text that is shown now. Recomposes only its caller, once per shown frame; the rest of the
 * message recomposes only when Room delivers new text.
 *
 * [fromStart]: the row was seen waiting for this text («Пише…»), so whatever is there now is new and is revealed.
 * A character's text turn holds its prose until the step is complete and checked (ChatEngine `guardCharacterProse`),
 * so the whole reply arrived in one frame and the thread jumped by its height (Pixel 10, 4.2.0-rc.16). Without it
 * (a row opened later, scrolled back) the text is shown as it is.
 */
@Composable
internal fun rememberRevealedText(text: String, status: GenerationState, fromStart: Boolean = false): String {
    val mode = RevealMode.of(status)
    val pacer = remember {
        val held = fromStart && mode == RevealMode.DRAIN && text.isNotEmpty()
        RevealPacer(if (fromStart) 0 else text.length, held, if (held) RevealPacer.heldTime(text.length) else RevealPacer.DRAIN_TIME)
    }
    val shown = remember { mutableIntStateOf(if (fromStart) 0 else text.length) }
    val target = rememberUpdatedState(text)
    val currentMode = rememberUpdatedState(mode)
    LaunchedEffect(pacer) {
        while (true) {
            snapshotFlow { target.value.length != shown.intValue }.first { it }
            withFrameNanos { now -> shown.intValue = pacer.next(target.value, currentMode.value, now) }
        }
    }
    val end = if (mode == RevealMode.SNAP) text.length else shown.intValue.coerceAtMost(text.length)
    return if (end >= text.length) text else text.substring(0, end)
}

/**
 * The main chat's reply text: the received text at an even pace while it streams, Markdown as always. Blocks
 * keep their place-based identity through the stream and its end, and the text grows its height smoothly, so
 * the thread above glides up by a line instead of jumping.
 */
@Composable
internal fun SmoothMarkdown(text: String, status: GenerationState, citations: List<Citation>, onCitation: (Int) -> Unit, selectionId: String?, fromStart: Boolean = false,
    /** Whether the text has settled: all of it shown and its height its own. What sits under the reply waits for it. */
    onSettled: ((Boolean) -> Unit)? = null) {
    val revealed = rememberRevealedText(text, status, fromStart)
    val live = status == GenerationState.Streaming || revealed.length < text.length
    if (onSettled != null) SideEffect { onSettled(!live) }
    // Its fading words are measured against the text shown after them in the whole reply (UI-25).
    val front = remember { RevealFront() }
    front.shown = revealed.length
    // Only while live (4.2.0-rc.19): applied always (rc.17) the finished reply's bubble kept changing its height every frame on
    // Pixel 10 — a line in, a line out, the thread moving with it (screen recording, 1 198 frames in 10 s of a still chat).
    androidx.compose.runtime.CompositionLocalProvider(LocalRevealFront provides front) {
        Markdown(revealed, (if (live && LocalGrowSmoothly.current) Modifier.growingHeight(true) else Modifier).testTag("assistant-text-smooth"), citations, streaming = live, onCitation = onCitation, selectionId = selectionId, smooth = true)
    }
}

/**
 * Height follows the content over a short spring while [grow]; width at once. Shrinking is immediate (nothing is
 * clipped). Always applied: added only while live, it was dropped at the reply's end with the spring still under the
 * content, and the bubble jumped by the rest.
 */
@Composable
private fun Modifier.growingHeight(grow: Boolean): Modifier {
    val scope = rememberCoroutineScope()
    val height = remember { GrowingHeight() }
    val step = with(androidx.compose.ui.platform.LocalDensity.current) { androidx.compose.ui.unit.Dp(GROW_STEP_DP.toFloat()).roundToPx() }
    return clipToBounds().layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val shown = height.of(placeable.height, scope, grow, step)
        layout(placeable.width, shown) { placeable.place(0, 0) }
    }
}

/** The most a reply's height grows in smoothly in one step; a taller step is shown at once (about three lines). */
private const val GROW_STEP_DP = 96

private class GrowingHeight {
    private var animation: Animatable<Float, AnimationVector1D>? = null
    private var target = -1
    private var running: kotlinx.coroutines.Job? = null

    fun of(measured: Int, scope: CoroutineScope, grow: Boolean = true, step: Int = Int.MAX_VALUE): Int {
        val current = animation ?: Animatable(measured.toFloat()).also { animation = it; target = measured }
        // Not growing and settled: the height is the content's (a finished reply scrolled back, a rotation).
        if (!grow && !current.isRunning) {
            if (measured != target) { target = measured; scope.launch { current.snapTo(measured.toFloat()) } }
            return measured
        }
        if (measured != target) {
            // A line or two grows in; a step taller than [step] is shown at once. Grown in, it was clipped at the bottom
            // while the spring caught up — the newest lines hidden and the thread above sliding back for a screen (Pixel 10,
            // 4.2.0-rc.25, after a reply lost its height for a frame). The new height is this pass's and every later one's:
            // a fresh animatable now, never a snap launched for later (returned at once while the old value still stood,
            // the next pass read the old height and the layout swung between the two without end).
            if (measured - maxOf(target, current.value.roundToInt()) > step) {
                running?.cancel()
                animation = Animatable(measured.toFloat())
                target = measured
                return measured
            }
            target = measured
            running = scope.launch {
                if (measured < current.value) current.snapTo(measured.toFloat())
                else current.animateTo(measured.toFloat(), spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium))
            }
        }
        return current.value.roundToInt().coerceAtMost(measured)
    }
}
