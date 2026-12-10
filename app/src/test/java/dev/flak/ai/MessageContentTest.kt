package dev.flak.ai

import dev.flak.ai.ui.chat.MessageBlock
import dev.flak.ai.ui.chat.MessageContent
import dev.flak.ai.ui.chat.ProseKind
import dev.flak.ai.ui.chat.proseBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageContentTest {
    @Test fun parsesMixedDocumentIntoSemanticBlocks() {
        val content = MessageContent.parse("""# Heading

A **bold** paragraph with `inline code`.

- [x] Done
- [ ] Pending

> A quote.

```kotlin
val value = 1
```

| Model | Provider |
| --- | --- |
| Alpha | OpenRouter |
""")
        assertEquals(6, content.blocks.size)
        assertEquals(ProseKind.HEADING, (content.blocks[0] as MessageBlock.Prose).kind)
        assertEquals(ProseKind.PARAGRAPH, (content.blocks[1] as MessageBlock.Prose).kind)
        assertEquals(ProseKind.CHECKLIST, (content.blocks[2] as MessageBlock.Prose).kind)
        assertEquals(ProseKind.BLOCK_QUOTE, (content.blocks[3] as MessageBlock.Prose).kind)
        assertEquals("val value = 1", (content.blocks[4] as MessageBlock.Code).rawCode)
        assertEquals(listOf("Model", "Provider"), (content.blocks[5] as MessageBlock.Table).headers)
    }

    @Test fun completedBlockIdsStayStableWhenStreamingTailGrows() {
        val first = MessageContent.parse("First paragraph.\n\nSecond", streaming = true)
        val next = MessageContent.parse("First paragraph.\n\nSecond paragraph continues", streaming = true)
        assertEquals(first.blocks.first().id, next.blocks.first().id)
        assertEquals(first.blocks.last().id, next.blocks.last().id)
    }

    @Test fun repeatedIdenticalBlocksHaveDistinctStableIds() {
        val content = MessageContent.parse("Same\n\nSame")
        assertEquals(2, content.blocks.size)
        assertTrue(content.blocks[0].id != content.blocks[1].id)
        assertEquals(content.blocks.map { it.id }, MessageContent.parse("Same\n\nSame").blocks.map { it.id })
    }

    @Test fun streamingTailBecomesFinalBlockOnlyAtStructuralCompletion() {
        val growing = MessageContent.parse("Intro\n\n```kotlin\nval x =", streaming = true)
        val next = MessageContent.parse("Intro\n\n```kotlin\nval x = 1", streaming = true)
        assertEquals(growing.blocks.first().id, next.blocks.first().id)
        assertEquals(growing.blocks.last().id, next.blocks.last().id)
        val completed = MessageContent.parse("Intro\n\n```kotlin\nval x = 1\n```", streaming = false)
        assertEquals(growing.blocks.first().id, completed.blocks.first().id)
        assertTrue(growing.blocks.last().id != completed.blocks.last().id)
    }

    @Test fun looseNestedListsRetainNumberingAndContinuationParagraphs() {
        val source = "1. First item\n   wrapped explanation\n\n   More detail in the same item.\n\n2. Second item\n   - Nested bullet\n\n3. Third item\n\nFinal paragraph."
        val blocks = proseBlocks(source)
        assertEquals(2, blocks.size)
        assertEquals(source.substringBefore("\n\nFinal paragraph."), blocks.first())
        assertEquals("Final paragraph.", blocks.last())
        val parsed = MessageContent.parse(source)
        assertEquals(ProseKind.ORDERED_LIST, (parsed.blocks.first() as MessageBlock.Prose).kind)
    }

    /**
     * Pixel 10 (2026-10-06): models often write a heading, its paragraph and lists without blank
     * lines. Inside one block Markwon puts a full empty line between them, so the heading sat
     * farther from its own text than from the section above. Each part is its own block now, and
     * every gap comes from ChatSurfaceTokens.
     */
    @Test fun headingsParagraphsAndListTypeChangesSplitWithoutBlankLines() {
        val source = "# Аналіз системи\nЗвичайний абзац.\n## Списки\n- Перший\n- Другий\n  - вкладений\n1. Крок перший\n2. Крок другий\n> Цитата"
        val blocks = proseBlocks(source)
        assertEquals(listOf("# Аналіз системи", "Звичайний абзац.", "## Списки", "- Перший\n- Другий\n  - вкладений", "1. Крок перший\n2. Крок другий", "> Цитата"), blocks)
        assertEquals(listOf("Intro paragraph", "- a\n- b"), proseBlocks("Intro paragraph\n- a\n- b"))
    }

    @Test fun nestedItemsAndContinuationLinesNeverBreakAListOrItsNumbering() {
        val source = "1. First\n   - nested bullet\n   wrapped line\n2. Second\n3. Third"
        assertEquals(listOf(source), proseBlocks(source))
        // A loose list of one kind stays one document; a different kind after a blank line does not merge.
        assertEquals(listOf("- a\n\n- b"), proseBlocks("- a\n\n- b"))
        assertEquals(listOf("- a", "1. b"), proseBlocks("- a\n\n1. b"))
    }

    @Test fun allSixHeadingLevelsStaySeparateFromFollowingParagraphs() {
        val source = (1..6).joinToString("\n\n") { "${"#".repeat(it)} Heading $it" }
        val parsed = MessageContent.parse("$source\n\nPlain text.")
        assertEquals(7, parsed.blocks.size)
        assertTrue(parsed.blocks.take(6).all { (it as MessageBlock.Prose).kind == ProseKind.HEADING })
        assertEquals(ProseKind.PARAGRAPH, (parsed.blocks.last() as MessageBlock.Prose).kind)
    }

    @Test fun streamingMixedFormattingKeepsCompletedParagraphId() {
        val first = MessageContent.parse("Український **жирний** абзац 🙂\n\n> Quote with *italic*", streaming = true)
        val next = MessageContent.parse("Український **жирний** абзац 🙂\n\n> Quote with *italic* and `code`", streaming = true)
        assertEquals(first.blocks.first().id, next.blocks.first().id)
        assertEquals(first.blocks.last().id, next.blocks.last().id)
        assertEquals(ProseKind.BLOCK_QUOTE, (next.blocks.last() as MessageBlock.Prose).kind)
    }

    private fun shown(markdown: String) = MessageContent.parse(markdown).blocks.joinToString("\n") {
        when (it) { is MessageBlock.Prose -> it.kind.name + ":" + it.markdown; is MessageBlock.Code -> "CODE(" + it.language + "):" + it.rawCode; is MessageBlock.Table -> "TABLE" }
    }

    /** UIR-01 (audit 9.5.0): a block that began with a rule was drawn as the rule alone, and the text right under it was gone. */
    @Test fun textRightUnderARuleIsShown() {
        listOf("---", "***", "___").forEach { rule ->
            assertEquals("PARAGRAPH:Перше.\nHORIZONTAL_RULE:$rule\nPARAGRAPH:Друге.", shown("Перше.\n\n$rule\nДруге."))
        }
        assertEquals("HORIZONTAL_RULE:---\nHEADING:## Далі\nPARAGRAPH:Текст", shown("---\n## Далі\nТекст"))
    }

    /** UIR-02: «[Олена]: Привіт» was taken for a link definition, which draws nothing; a dialogue written so was an empty reply. */
    @Test fun aLineOfDialogueInBracketsIsNoLinkDefinition() {
        assertEquals("PARAGRAPH:[Олена]: Привіт, як ти?\nPARAGRAPH:&#91;Марко]: Добре.", shown("[Олена]: Привіт, як ти?\n\n[Марко]: Добре."))
        assertEquals("PARAGRAPH:[Note]: read this first", shown("[Note]: read this first"))
        // A definition still goes into the text that uses it and is not shown itself.
        val linked = MessageContent.parse("Дивись [сайт][s].\n\n[s]: https://example.org/page \"Назва\"").blocks
        assertEquals(1, linked.size)
        assertTrue((linked.single() as MessageBlock.Prose).markdown.contains("[s]: https://example.org/page"))
    }

    /** UIR-03: a fence with anything after its language was no fence: the code became prose and the explanation after it became code. */
    @Test fun aFenceWithMoreThanItsLanguageIsStillCode() {
        mapOf("```kotlin title=\"Main.kt\"" to "kotlin", "```ts:src/app.ts" to "ts", "```js {1,2}" to "js", "~~~python linenos" to "python").forEach { (fence, language) ->
            assertEquals(fence, "CODE($language):val x = 1\nPARAGRAPH:Пояснення.", shown("$fence\nval x = 1\n${fence.take(3)}\n\nПояснення."))
        }
        assertEquals("inline code in three ticks stays in its line", "PARAGRAPH:```a``` і ```b```", shown("```a``` і ```b```"))
    }

    /** UIR-11 (audit 9.5.0): a line opening with a whole formula is no math block; the reply goes on in its own blocks. */
    @Test fun aLineStartingWithAWholeFormulaGluesNothing() {
        val formula = "\$\$" + "v_0" + "\$\$"
        assertEquals(listOf("$formula — швидкість", "Абзац", "## Заголовок"), proseBlocks("$formula — швидкість\n\nАбзац\n\n## Заголовок"))
    }

    /** UIR-08 (audit 9.5.0): a long list is split in linear time, and as before. */
    @Test fun aLongListIsOneBlockAndFast() {
        val list = (1..5000).joinToString("\n") { "$it. пункт" }
        val started = System.nanoTime()
        val blocks = proseBlocks("Вступ\n" + list)
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(2, blocks.size)
        assertTrue("took $ms ms", ms < 2_000)
    }

    /** UIR-10 (audit 9.5.0): a link without a scheme opens as https; one with a scheme is left as it is. */
    @Test fun aLinkWithoutASchemeOpensAsHttps() {
        assertEquals("https://example.com/docs", dev.flak.ai.ui.chat.withScheme("example.com/docs"))
        assertEquals("mailto:a@b.c", dev.flak.ai.ui.chat.withScheme("mailto:a@b.c"))
        assertEquals("https://x.org", dev.flak.ai.ui.chat.withScheme("https://x.org"))
    }
}
