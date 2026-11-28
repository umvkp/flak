package dev.flak.ai

import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LineBackgroundSpan
import android.text.style.ReplacementSpan
import dev.flak.ai.ui.chat.MarkdownRenderer
import dev.flak.ai.ui.chat.Segment
import dev.flak.ai.ui.chat.foregroundOnlyCodeSpans
import dev.flak.ai.ui.chat.foregroundOnlyAnnotatedCode
import dev.flak.ai.ui.chat.segments
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class CodeBlockRenderingTest {
    @Test fun fencedCodeRetainsRawWhitespaceWithoutAnyPaintedTokenBackground() {
        val raw = "fun send(text: String) {\n    if (text.isBlank()) return\n\n    println(text)\n}"
        val renderer = MarkdownRenderer(RuntimeEnvironment.getApplication(), true, 14f)
        val highlighted = renderer.parse("```kotlin\n$raw\n```")
        val visible = foregroundOnlyCodeSpans(highlighted, raw)
        assertEquals(raw, visible.toString())
        assertTrue(visible.getSpans(0, visible.length, BackgroundColorSpan::class.java).isEmpty())
        assertTrue(visible.getSpans(0, visible.length, LineBackgroundSpan::class.java).isEmpty())
        assertTrue(visible.getSpans(0, visible.length, ReplacementSpan::class.java).isEmpty())
        assertTrue("Syntax colors must survive removal of fenced-code decoration", visible.getSpans(0, visible.length, ForegroundColorSpan::class.java).isNotEmpty())
        assertTrue(foregroundOnlyAnnotatedCode(highlighted, raw).spanStyles.all { it.item.background == androidx.compose.ui.graphics.Color.Unspecified })
    }

    /** A streamed block keeps the colours of its last highlight on the part it covers (4.2.0-rc.17: they blinked off per token). */
    @Test fun aStreamedBlockKeepsTheColoursItAlreadyHad() {
        val renderer = MarkdownRenderer(RuntimeEnvironment.getApplication(), true, 14f)
        val before = "fun send(text: String) {\n    println(text)"
        val now = "$before\n}\nval more = 1"
        val visible = foregroundOnlyCodeSpans(renderer.parse("```kotlin\n$before\n```"), now)
        assertEquals(now, visible.toString())
        val spans = visible.getSpans(0, visible.length, ForegroundColorSpan::class.java)
        assertTrue("the old highlight still colours its part", spans.isNotEmpty())
        assertTrue("and nothing past it", spans.all { visible.getSpanEnd(it) <= before.length })
    }

    @Test fun longLineIsKeptIntactForOneHorizontalViewport() {
        val raw = "val result = repository.loadConversation(conversationId = currentConversation.id, provider = selectedProvider, model = selectedModel)"
        val renderer = MarkdownRenderer(RuntimeEnvironment.getApplication(), true, 14f)
        assertEquals(raw, foregroundOnlyCodeSpans(renderer.parse("```kotlin\n$raw\n```"), raw).toString())
    }

    @Test fun fencedCodeKeepsIndentationAndIntentionalFinalBlankLineForCopy() {
        val code = segments("```kotlin\n    val x = 1  \n\n```").single() as Segment.Code
        assertEquals("    val x = 1  \n", code.code)
        assertTrue(code.closed)
    }
    /**
     * The languages replies use are coloured (the user, 2026-10-30: «зроби підсвітку синтаксису коду в блоці»): a «```bash»
     * audit script, PHP, TypeScript and Rust were one colour, and «```py»/«```sh» found no grammar.
     */
    @Test fun scriptsAndTheNamesModelsWriteAreColoured() {
        val renderer = MarkdownRenderer(RuntimeEnvironment.getApplication(), true, 14f)
        val samples = mapOf(
            "bash" to "#!/usr/bin/env bash\n# check\nif [ -f \"\$FILE\" ]; then\n  echo \"found \$FILE\"\nfi",
            "sh" to "for f in *.log; do grep -c error \"\$f\"; done",
            "zsh" to "export PATH=\$HOME/bin:\$PATH",
            "php" to "<?php\nfunction greet(\$name) {\n    return \"Hi \" . \$name; // say hi\n}",
            "ts" to "interface User { name: string }\nconst u: User = { name: 'a' };",
            "typescript" to "type Id = number;\nexport function id(x: Id): Id { return x }",
            "rust" to "fn main() {\n    let v: Vec<i32> = vec![1, 2];\n    println!(\"{:?}\", v);\n}",
            "py" to "def f(x):\n    return x + 1  # one",
            "go" to "package main\nfunc main() { fmt.Println(\"hi\") }",
            "html" to "<div class=\"a\">hi</div>",
            "yml" to "name: flak\nversion: 1",
            "kt" to "val x: Int = 1",
            "js" to "const a = () => 1;",
            "csharp" to "public class A { int x = 1; }",
        )
        for ((language, raw) in samples) {
            val visible = foregroundOnlyCodeSpans(renderer.parse("```$language\n$raw\n```"), raw)
            assertEquals(language, raw, visible.toString())
            val colours = visible.getSpans(0, visible.length, ForegroundColorSpan::class.java).map { it.foregroundColor }.toSet()
            assertTrue("$language is coloured: $colours", colours.size >= 2)
        }
    }

    @Test fun aLanguageNoGrammarKnowsStaysPlainText() {
        val raw = "some text"
        val renderer = MarkdownRenderer(RuntimeEnvironment.getApplication(), true, 14f)
        assertEquals(raw, foregroundOnlyCodeSpans(renderer.parse("```brainfuck2\n$raw\n```"), raw).toString())
        assertEquals(null, dev.flak.ai.ui.chat.CodeGrammars.canonical("  "))
        assertEquals("bash", dev.flak.ai.ui.chat.CodeGrammars.canonical("Shell"))
    }
}
