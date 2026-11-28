package dev.flak.ai

import dev.flak.ai.ui.chat.MessageBlock
import dev.flak.ai.ui.chat.MessageContent
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pixel 10, 4.2.0-rc.25 (main chat, DeepSeek, 120 Hz recording): while a reply with a table, a code block and a list streamed,
 * the reply lost height and grew it back again and again. Every streamed prefix keeps the blocks of the one before: a block
 * never disappears and never changes its kind at its place. A table row being typed was a paragraph after the table for a
 * moment («| Kotlin | с»), and a closing fence being typed («`», «``») a line of the code; the block after it was disposed
 * and created again empty (blocks are keyed by place in the main chat).
 */
class StreamBlocksStabilityTest {
    private val reply = buildString {
        append("Ось порівняння чотирьох мов.\n\n")
        append("| Мова | Типізація | Пам'ять | Швидкість | Де найкраще |\n|---|---|---|---|---|\n")
        listOf("Kotlin", "Swift", "Rust", "Go").forEach { append("| $it | статична | різна | висока | сервери |\n") }
        append("\nПриклад коду на Kotlin:\n\n```kotlin\n")
        repeat(6) { append("val value$it = listOf(1, 2, 3).map { x -> x * $it } // рядок $it\n") }
        append("```\n\n### Пояснення\n\n")
        repeat(4) { append("- **Пункт $it** — `suspend fun` не блокує потік; `when` перевіряє гілки.\n") }
        append("\n### Висновок\n\n")
        append("Вибір визначає не «швидкість», а тип задачі. ".repeat(3))
    }

    @Test fun everyStreamedPrefixKeepsTheBlocksOfTheOneBefore() {
        var previous: List<MessageBlock> = emptyList()
        val problems = mutableListOf<String>()
        for (i in 1..reply.length) {
            val blocks = MessageContent.parse(reply.substring(0, i), streaming = true).blocks
            val kinds = blocks.map { it::class.simpleName }
            val before = previous.map { it::class.simpleName }
            if (blocks.size < previous.size) problems += "at $i «${reply.substring(maxOf(0, i - 20), i)}»: ${before} → $kinds"
            // The newest block may still change its kind (a header becomes a table, «```» code): nothing after it is disposed.
            else before.indices.filter { it < before.lastIndex && kinds[it] != before[it] }.forEach { problems += "at $i block $it: ${before[it]} → ${kinds[it]}" }
            val code = blocks.filterIsInstance<MessageBlock.Code>().lastOrNull()
            val codeBefore = previous.filterIsInstance<MessageBlock.Code>().lastOrNull()
            if (code != null && codeBefore != null && code.rawCode.lines().size < codeBefore.rawCode.lines().size)
                problems += "at $i the code lost a line"
            previous = blocks
        }
        assertTrue(problems.take(6).joinToString("\n"), problems.isEmpty())
    }
}
