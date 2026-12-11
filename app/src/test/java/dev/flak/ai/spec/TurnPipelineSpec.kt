package dev.flak.ai.spec

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Refactor Stage 2 (RFC_REFACTOR_2026-12-11 § 2 and § 5.4): the executable specification of one character turn's time. Today three
 * independent limits (45 s per stage, 120 s of stream silence, 45 s for the scene brief) all end in the same «Час очікування
 * вичерпано», and her text stays hidden until the step and the truth check end. The target: one budget to the first visible word,
 * a short decision, her text visible while it streams (only a tool-call tail cut), a truth check that never holds the reply, and
 * a failure that says which step failed. [ReferenceTurnPipeline] is the reference the invariants in TurnTimeoutInvariantsTest are
 * checked against; Stage 3 step 1 points [TurnPipelines.current] at the production turn, and the same invariants must hold for it.
 */
data class TurnBudgets(
    /** From the user's message to her first visible word, whatever the helper calls do. */
    val firstWordMs: Long = 90_000,
    /** «Is this a photo turn?»: one call; a slow answer means a text turn. */
    val decisionMs: Long = 6_000,
    /** A truth check that has not answered by then leaves her reply as it is. */
    val truthCheckMs: Long = 8_000,
    /** Silence in the middle of her reply, once it has started. */
    val streamIdleMs: Long = 120_000,
    val sceneBriefMs: Long = 45_000,
)

/** Every failure names its own step: never the one shared «Timeout» of today. */
enum class TurnFailure(val source: String, val message: String) {
    PROVIDER_SILENT("T1", "Модель не почала відповідати: провайдер мовчить."),
    STREAM_STOPPED("T1", "Модель зупинилася посеред відповіді."),
    SCENE_BRIEF_FAILED("T3", "Не вдалося описати сцену для фото."),
}

/** The model calls of one turn, as the pipeline sees them. */
interface TurnServices {
    /** «PHOTO» or «TEXT». */
    suspend fun decide(): String?
    fun reply(): Flow<String>
    /** true when what she says she did is backed by the app's records. */
    suspend fun truthCheck(text: String): Boolean
    suspend fun sceneBrief(): String
}

data class Shown(val atMs: Long, val text: String)

data class TurnOutcome(
    /** What the user saw, and when, while her reply streamed. */
    val shown: List<Shown>,
    val text: String,
    val decision: String?,
    val failure: TurnFailure? = null,
    val photoFailure: TurnFailure? = null,
    val brief: String? = null,
    val truthChecked: Boolean = false,
    val unsupportedClaim: Boolean = false,
    val replyEndedAtMs: Long? = null,
    val doneAtMs: Long,
) {
    val firstWordAtMs get() = shown.firstOrNull()?.atMs
}

interface TurnPipeline {
    /** One turn; [now] is the clock (virtual in tests). */
    suspend fun run(services: TurnServices, now: () -> Long): TurnOutcome
}

object TurnPipelines {
    /** Stage 3 step 1 replaces this with the production turn. */
    fun current(budgets: TurnBudgets = TurnBudgets()): TurnPipeline = ReferenceTurnPipeline(budgets)
}

class ReferenceTurnPipeline(val budgets: TurnBudgets = TurnBudgets()) : TurnPipeline {
    /** What she says she did in the app: the only replies a truth check runs on. */
    private val claim = Regex("(?iu)(надіслала|скинула|відправила|sent you|отправила).{0,40}(фото|photo|файл|file)|не вийшло|didn't work")

    /** Where a tool call starts in a streamed reply: everything from here on is never shown. */
    private val toolTail = Regex("<tool_call|<function|```tool|\\{\\s*\"(?:name|tool)\"\\s*:")

    private val toolStarts = listOf("<tool_call", "<function")

    private fun visiblePart(raw: String): String {
        var cut = toolTail.find(raw)?.let { raw.substring(0, it.range.first) } ?: raw
        // A tag still arriving («<too») is held back until it is known not to be a tool call; «<3» is shown at once.
        val open = cut.lastIndexOf('<')
        if (open >= 0 && toolStarts.any { it.startsWith(cut.substring(open)) }) cut = cut.substring(0, open)
        return cut.trimEnd()
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    override suspend fun run(services: TurnServices, now: () -> Long): TurnOutcome = coroutineScope {
        val start = now()
        fun left() = (budgets.firstWordMs - (now() - start)).coerceAtLeast(0L)

        val decision = withTimeoutOrNull(minOf(budgets.decisionMs, left())) { quietly { services.decide() } }

        val chunks = services.reply().buffer(Channel.UNLIMITED).produceIn(this)
        val raw = StringBuilder()
        val shown = mutableListOf<Shown>()
        var visible = ""
        var failure: TurnFailure? = null
        var ended: Long? = null
        while (true) {
            val wait = if (shown.isEmpty()) minOf(budgets.streamIdleMs, left()) else budgets.streamIdleMs
            val next = withTimeoutOrNull(wait) { chunks.receiveCatching() }
            if (next == null) {
                failure = if (shown.isEmpty()) TurnFailure.PROVIDER_SILENT else TurnFailure.STREAM_STOPPED
                break
            }
            if (next.isClosed) {
                if (next.exceptionOrNull() != null) failure = if (shown.isEmpty()) TurnFailure.PROVIDER_SILENT else TurnFailure.STREAM_STOPPED
                else ended = now()
                break
            }
            raw.append(next.getOrThrow())
            val part = visiblePart(raw.toString())
            if (part.isNotBlank() && part.length > visible.length) {
                visible = part
                shown += Shown(now(), part)
            }
        }
        chunks.cancel()

        val text = visible.trim()
        var checked = false
        var unsupported = false
        if (failure == null && claim.containsMatchIn(text)) {
            val supported = withTimeoutOrNull(budgets.truthCheckMs) { quietly { services.truthCheck(text) } }
            checked = supported != null
            unsupported = supported == false
        }

        var brief: String? = null
        var photoFailure: TurnFailure? = null
        if (failure == null && decision == "PHOTO") {
            brief = withTimeoutOrNull(budgets.sceneBriefMs) { quietly { services.sceneBrief() } }?.takeIf { it.isNotBlank() }
            if (brief == null) photoFailure = TurnFailure.SCENE_BRIEF_FAILED
        }

        TurnOutcome(
            shown = shown, text = text, decision = decision, failure = failure, photoFailure = photoFailure, brief = brief,
            truthChecked = checked, unsupportedClaim = unsupported, replyEndedAtMs = ended?.minus(start), doneAtMs = now() - start,
        ).let { o -> o.copy(shown = o.shown.map { it.copy(atMs = it.atMs - start) }) }
    }
}
