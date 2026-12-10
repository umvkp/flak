package dev.flak.ai.domain.visual

import org.json.JSONArray
import org.json.JSONObject

/** A runtime claim is about an operation FlaK performed, not a description of a photograph. */
internal object RuntimeClaimGuard {
    private val completedAction = Regex(
        "(?iu)(?:(?:^|[^\\p{L}])(?:я|ми|i|we)(?![\\p{L}])[^.!?\\n]{0,90}(?:відредагувал[аи]|згенерувал[аи]|створил[аи]|надіслав|надіслала|скинув|скинула|відправив|відправила|кинув|кинула|скидаю|надсилаю|відправляю|отправил[аи]?|прислал[аи]?|скинул[аи]?|зберегл[аи]|обробил[аи]|edited|generated|created|sent|saved|uploaded)(?![\\p{L}])|(?:^|(?:щойно|вже|уже|тільки що|только что|just|already)\\s+)(?:надіслала|надіслав|скинула|скинув|відправила|відправив|кинула|кинула|кинув|отправила|отправил|прислала|прислал|скинул[аи]?|sent|uploaded)(?![\\p{L}])|(?:фото|зображення|photo|image)[^.!?\\n]{0,70}(?:не проходить|не вдалось|не вдалося|failed|was blocked|could not be sent))"
    )

    /**
     * A photo, picture or video named in the reply or in the user's turn it answers (uk/ru/en, or a
     * camera emoji). Without one, «я створила плейлист» / "I saved you a seat" is not an image action;
     * such sentences bought a paid truth check on ordinary replies. The user's turn counts too: after
     * «скинь фото», «Надіслала, лови 😘» names no photo but still claims one. After a failed image
     * action the check runs regardless (see VisualEngine.unsupportedCharacterRuntimeSpans). «Знімок»/«снимок» only as a
     * noun: «знімаю футболку», «снимаю платье» is undressing, and with «скидаю» it bought a paid check on scene prose.
     */
    private val media = Regex(
        "(?iu)((?<![\\p{L}])(${CharacterIntentDecisionPolicy.PHOTO_NOUN_STEMS}|відео\\p{L}*|видео\\p{L}*|ролик\\p{L}*|кліп\\p{L}*|клип\\p{L}*|video\\p{L}*|clip\\p{L}*)(?![\\p{L}])|[\\x{1F4F7}\\x{1F4F8}\\x{1F5BC}\\x{1F3A5}\\x{1F933}\\x{1F4F9}])"
    )

    /** Whether [sentence] could be a claim the truth check cuts (a completed media action said in the first person). */
    fun mayClaim(sentence: String): Boolean = completedAction.containsMatchIn(sentence)

    fun candidates(prose: String, userText: String = ""): List<String> = if (!media.containsMatchIn(prose) && !media.containsMatchIn(userText)) emptyList()
        else prose.split(Regex("(?<=[.!?])\\s+|\\n+")).map(String::trim).filter { it.isNotBlank() && completedAction.containsMatchIn(it) }

    /** The verifier may nominate exact spans only; never permit a model to erase the entire reply. */
    fun unsupportedSpans(prose: String, decision: JSONObject?, allowFailureClaims: Boolean = false, userText: String = ""): List<String> {
        val candidates = candidates(prose, userText)
        if (decision == null || candidates.isEmpty() && !allowFailureClaims) return emptyList()
        val spans = decision.optJSONArray("unsupported_spans") ?: JSONArray()
        val nominated = (0 until spans.length()).mapNotNull { i ->
            val value = spans.optJSONObject(i)?.optString("text") ?: spans.optString(i)
            value.takeIf { it.isNotBlank() && prose.contains(it) && (allowFailureClaims || candidates.any { candidate -> candidate.contains(it) }) }
        }
        // Old verifier responses were Boolean. Narrow those to qualifying action sentences.
        return if (nominated.isNotEmpty()) nominated else if (decision.optBoolean("unsupported_runtime_claim", false)) candidates else emptyList()
    }

    fun suppress(prose: String, spans: List<String>, replacement: String = "Цю дію з фото не підтверджено."): String {
        var result = prose
        spans.distinct().sortedByDescending(String::length).forEach { span ->
            result = result.replaceFirst(span, replacement)
        }
        return if (replacement.isEmpty()) tidyCut(result) else result
    }

    /**
     * The punctuation a cut leaves behind: «не дійшло. . Так», «і не зі мною щось — .», «[приватна репліка вилучена]» (Pixel 10,
     * 2026-10-19, her lines after a cut claim). Only marks the cut stranded; her words stay as she wrote them.
     */
    fun tidyCut(text: String): String = text
        .replace(Regex("\\.\\.\\.[ \\t]+\\.(?!\\.)"), "...")
        .replace(Regex("[ \\t][—–-][ \\t]*(?=[.,!?…])"), "")
        .replace(Regex("[ \\t]+(?=[.,!?…])"), "")
        .replace(Regex("(?<!\\.)\\.\\.(?!\\.)"), ".")
        .replace(Regex(",(?=[.!?])"), "")
        .replace(Regex("[ \\t]{2,}"), " ")
}
