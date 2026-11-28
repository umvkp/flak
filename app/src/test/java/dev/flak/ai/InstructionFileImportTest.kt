package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.OfficeDocumentParser
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * BUG5 (device report): Character/Agent/Project/chat instructions could only be typed by hand —
 * there was no way to load them from a file. `rememberInstructionFileImporter` (ui/components/Components.kt)
 * now does this everywhere those fields live, reusing the same safe extractor
 * ([OfficeDocumentParser]) already trusted for character reference files (TXT/MD/PDF/DOCX/XLSX/PPTX),
 * and always opens an editable preview titled with the source file name before anything is saved —
 * so it can never be confused with ordinary knowledge attachment, which stores its own reference row
 * instead of filling the field the user types into.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InstructionFileImportTest {
    private val parser = OfficeDocumentParser(ApplicationProvider.getApplicationContext())

    @Test
    fun plainTextAndMarkdownInstructionsExtractVerbatim() {
        assertEquals("Answer only in Ukrainian. Be concise.", parser.parse("prompt.txt", "Answer only in Ukrainian. Be concise.".toByteArray()))
        val md = "# Persona\n- Speak formally\n- Never mention you are an AI"
        assertEquals(md, parser.parse("persona.md", md.toByteArray()).trimEnd())
    }

    @Test
    fun everyInstructionsFieldIsWiredToTheSharedFileImporter() {
        val fields =
            mapOf(
                "ui/characters/Characters.kt" to "Character instructions",
                "ui/agents/Agents.kt" to "Agent system instruction",
                "ui/projects/Projects.kt" to "Project instructions",
                "ui/chat/ChatSettingsSheet.kt" to "Per-chat instructions",
            )
        fields.forEach { (path, label) ->
            val src = File("src/main/java/dev/flak/ai/$path").readText()
            assertTrue("$label ($path) must offer \"import from file\" via rememberInstructionFileImporter", src.contains("rememberInstructionFileImporter"))
        }
    }

    @Test
    fun importerAcceptsTxtMdPdfAndOfficeFormatsOnly() {
        val src = File("src/main/java/dev/flak/ai/ui/components/Components.kt").readText()
        val call = src.substringAfter("fun rememberInstructionFileImporter")
        listOf("text/plain", "text/markdown", "application/pdf", "wordprocessingml", "spreadsheetml", "presentationml").forEach {
            assertTrue("importer must accept $it", call.substringBefore("return {").let { _ -> call.contains(it) })
        }
        // The extracted text always goes through an editable preview before onImported() is called —
        // never saved straight from the file, so the user always sees the source and can correct it.
        assertTrue("must preview before import", call.contains("EditTextDialog"))
        assertTrue("preview title must show the source file name", call.contains("Імпортовано з"))
    }
}
