package dev.flak.ai

import dev.flak.ai.domain.officeText
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Office attachments of the main chat (4.2.0-rc.15). A spreadsheet reached the model as its shared strings only — the labels
 * of a table without one figure — and the slides of a deck came in ZIP order («slide10» before «slide2»).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfficeDocumentTest {
    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (name, text) -> z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    private val ns = "xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""

    private fun sheet(rows: String) = """<?xml version="1.0" encoding="UTF-8"?><worksheet $ns><sheetData>$rows</sheetData></worksheet>"""

    private fun workbook() = zip(
        "[Content_Types].xml" to "<Types/>",
        "xl/workbook.xml" to """<?xml version="1.0"?><workbook $ns><sheets><sheet name="Звіт" sheetId="2" r:id="rId2"/><sheet name="Дані" sheetId="1" r:id="rId1"/></sheets></workbook>""",
        "xl/_rels/workbook.xml.rels" to """<?xml version="1.0"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Target="/xl/worksheets/sheet2.xml"/></Relationships>""",
        "xl/sharedStrings.xml" to """<?xml version="1.0"?><sst $ns><si><t>Місяць</t></si><si><t>Дохід</t></si><si><r><t>Сі</t></r><r><t>чень</t></r><rPh><t>фонетика</t></rPh></si></sst>""",
        "xl/worksheets/sheet1.xml" to sheet(
            """<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="D1" t="inlineStr"><is><t>Примітка</t></is></c></row>""" +
                """<row r="2"><c r="A2" t="s"><v>2</v></c><c r="B2"><v>1250.5</v></c><c r="C2" t="b"><v>1</v></c><c r="D2" t="str"><f>B2*2</f><v>2501</v></c></row>"""),
        "xl/worksheets/sheet2.xml" to sheet("""<row r="1"><c r="A1" t="inlineStr"><is><t>Разом</t></is></c><c r="B1"><v>42</v></c></row>"""),
    )

    @Test fun aSpreadsheetIsReadSheetBySheetWithItsFigures() {
        val text = officeText("xlsx", workbook())
        // The workbook's order and names, rows as lines, cells by their column, figures and formula results kept.
        assertEquals("## Звіт\nРазом\t42\n\n## Дані\nМісяць\tДохід\t\tПримітка\nСічень\t1250.5\tTRUE\t2501", text)
        assertFalse("phonetic runs are not text", text.contains("фонетика"))
    }

    @Test fun aSpreadsheetOfFiguresOnlyIsNoLongerEmpty() {
        val bare = zip("xl/worksheets/sheet1.xml" to sheet("""<row r="1"><c r="A1"><v>1</v></c><c r="B1"><v>2</v></c></row><row r="3"><c r="B3"><v>3.5</v></c></row>"""))
        assertEquals("1\t2\n\t3.5", officeText("xlsx", bare))
    }

    @Test fun slidesComeInTheirNumberOrder() {
        fun slide(text: String) = """<?xml version="1.0"?><p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>$text</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>"""
        val deck = zip("ppt/slides/slide1.xml" to slide("Перший"), "ppt/slides/slide10.xml" to slide("Десятий"), "ppt/slides/slide2.xml" to slide("Другий"))
        val text = officeText("pptx", deck)
        assertTrue(text, text.indexOf("Перший") < text.indexOf("Другий") && text.indexOf("Другий") < text.indexOf("Десятий"))
    }

    @Test fun aWordDocumentKeepsItsParagraphs() {
        val doc = zip("word/document.xml" to """<?xml version="1.0"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Перший абзац</w:t></w:r></w:p><w:p><w:r><w:t>Другий</w:t></w:r></w:p></w:body></w:document>""")
        assertEquals(listOf("Перший абзац", "Другий"), officeText("docx", doc).lines().map { it.trim() }.filter { it.isNotEmpty() })
    }

    @Test fun aWordTableKeepsItsRows() {
        val w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
        fun cell(vararg paragraphs: String) = "<w:tc>" + paragraphs.joinToString("") { "<w:p><w:r><w:t>$it</w:t></w:r></w:p>" } + "</w:tc>"
        val doc = zip("word/document.xml" to """<?xml version="1.0"?><w:document $w><w:body><w:p><w:r><w:t>Таблиця:</w:t></w:r></w:p><w:tbl>""" +
            "<w:tr>${cell("Назва")}${cell("Ціна")}</w:tr><w:tr>${cell("Кава", "з молоком")}${cell("45")}</w:tr></w:tbl><w:p><w:r><w:t>Кінець</w:t></w:r></w:p></w:body></w:document>")
        assertEquals(listOf("Таблиця:", "Назва\tЦіна", "Кава з молоком\t45", "Кінець"), officeText("docx", doc).lines().map { it.trim() }.filter { it.isNotEmpty() })
    }

    @Test fun nothingReadableIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { officeText("xlsx", zip("[Content_Types].xml" to "<Types/>")) }
    }
}
