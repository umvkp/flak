package dev.flak.ai

import dev.flak.ai.ui.chat.MessageBlock
import dev.flak.ai.ui.chat.MessageContent
import dev.flak.ai.ui.chat.ProseKind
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
}
