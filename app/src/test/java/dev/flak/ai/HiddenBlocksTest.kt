package dev.flak.ai

import dev.flak.ai.domain.HiddenBlocks
import org.junit.Assert.*
import org.junit.Test

/**
 * DEV.15 Task 8: message-level Copy/Share both pass [HiddenBlocks.split]'s `.visible` string
 * straight to the clipboard / share intent, unmodified and untruncated (see `copyToClipboard` and
 * `shareMessage` call sites in Messages.kt) — so this canonical split is what decides whether a
 * "complete response" copy/share is actually complete. It must keep ordinary Markdown structure
 * (paragraphs, headings, lists, code fences, mixed content) byte-for-byte, for short and long
 * responses alike, while still excluding internal-only blocks (reasoning/state) that are not part
 * of the reply the user asked to copy or share.
 */
class HiddenBlocksTest {
    @Test
    fun aSimpleResponseIsReturnedUnchanged() {
        val text = "Привіт! Як я можу допомогти?"
        assertEquals(text, HiddenBlocks.split(text).visible)
    }

    @Test
    fun aLongResponseIsReturnedInFull() {
        val paragraph = "Це один абзац довгої відповіді з поясненнями та деталями. "
        val text = (1..200).joinToString("\n\n") { "$it. ${paragraph.repeat(3)}" }
        val visible = HiddenBlocks.split(text).visible
        assertTrue("nothing truncated", visible.length >= text.length - 10)
        assertTrue(visible.contains("1. "))
        assertTrue(visible.contains("200. "))
    }

    @Test
    fun headingsAndListsSurviveIntact() {
        val text = "# Заголовок\n\nВступний текст.\n\n## Підзаголовок\n\n- Перший пункт\n- Другий пункт\n- Третій пункт\n\n1. Раз\n2. Два"
        assertEquals(text, HiddenBlocks.split(text).visible)
    }

    @Test
    fun codeBlocksAreKeptVerbatimEvenWhenTheyLookLikeHiddenTags() {
        // A hidden-tag name inside a fence is content, not a block to strip — the router regex only
        // matches outside fences.
        val text = "Ось приклад:\n\n```kotlin\nval x = \"<thinking>not a hidden block</thinking>\"\nprintln(x)\n```\n\nОтак це працює."
        assertEquals(text, HiddenBlocks.split(text).visible)
    }

    @Test
    fun mixedMarkdownStructureIsPreserved() {
        val text = "# Звіт\n\n> Цитата джерела\n\n- пункт А\n- пункт Б\n\n```python\nprint('ok')\n```\n\nЗавершальний абзац з **жирним** текстом."
        assertEquals(text, HiddenBlocks.split(text).visible)
    }

    @Test
    fun internalReasoningBlocksAreExcludedFromWhatGetsCopiedOrShared() {
        val text = "<thinking>план дій, не для користувача</thinking>\n\nОсь моя відповідь користувачу."
        val split = HiddenBlocks.split(text)
        assertEquals("Ось моя відповідь користувачу.", split.visible)
        assertFalse(split.visible.contains("план дій"))
        assertEquals(1, split.hidden.size)
    }

    @Test
    fun leakedNoPhotoRuntimeNotesAreStrippedWhileOrdinaryBracketsAndCodeFencesStay() {
        val leaked = "Ну ось, дивись... Я вся твоя 💞\n[No photo was sent with this reply.]"
        val split = HiddenBlocks.split(leaked)
        assertEquals("Ну ось, дивись... Я вся твоя 💞", split.visible)
        assertEquals(listOf(HiddenBlocks.Block("runtime", "[No photo was sent with this reply.]")), split.hidden)

        // Streaming holds partial "[No photo" prefix until closed, never flashing it on screen.
        assertEquals("Ось тут", HiddenBlocks.split("Ось тут\n[No photo was", complete = false).visible)
        // Normal bracketed text and Markdown links stay untouched even during streaming.
        assertEquals("Гаразд [усміхається](test)", HiddenBlocks.split("Гаразд [усміхається](test)", complete = false).visible)
        val fenced = "```text\n[No photo was sent with this reply.]\n```"
        assertEquals(fenced, HiddenBlocks.split(fenced).visible)
    }

    /** NET-02 (audit 9.5.0): a server whose template opens <think> itself sends only the closing tag; the reasoning was shown as the reply. */
    @Test
    fun reasoningBeforeALoneClosingTagIsHidden() {
        val split = HiddenBlocks.split("Okay, the user greets me. I should be warm.\n</think>\n\nПривіт!")
        assertEquals("Привіт!", split.visible.trim())
        assertTrue(split.hidden.any { it.text.contains("the user greets me") })
        assertEquals("a tag shown in code is text", "Закрий `</think>` так.", HiddenBlocks.split("Закрий `</think>` так.").visible)
        assertEquals("a stray service tag hides nothing before it", "Привіт!", HiddenBlocks.split("Привіт!</metadata>").visible.trim())
    }

    /** NET-08: one apostrophe typed as a backtick opened «code» to the end of the reply, and the service block after it was shown. */
    @Test
    fun aLoneBacktickEndsWithItsParagraph() {
        assertEquals("Мені п`ять хвилин.", HiddenBlocks.split("Мені п`ять хвилин.\n\n<internal_state>mood: angry</internal_state>").visible.trim())
    }
}
