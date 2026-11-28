package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.files.Cell
import dev.flak.ai.domain.files.FileArtifacts
import dev.flak.ai.domain.files.FileFormat
import dev.flak.ai.domain.files.FileNames
import dev.flak.ai.domain.files.FileTools
import dev.flak.ai.domain.files.Sheets
import dev.flak.ai.domain.files.StrictJson
import dev.flak.ai.domain.files.UnsupportedFormat
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FILE-01…03: every format FlaK writes is that format, checked by reading it back, never by its name. The shared data set of
 * the user's audit (2026-10-26): «Їжак, ґанок, Євгенія», emoji, a heading, a list, a table; for a workbook two sheets, a
 * number, a date, «00123», SUM and «=literal»; for JSON quotes, a line break, an array, a nested object, true, null, a number.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FileArtifactsTest {
    private val doc = """
        # Звіт: Їжак, ґанок, Євгенія 🦔

        Абзац із **жирним**, *курсивом*, `кодом` і [посиланням](https://example.com/шлях).

        - перший
        - другий
          - вкладений
        1. раз
        2. два

        | Назва | Кількість |
        | --- | ---: |
        | Їжак | 3 |
        | ґанок \| двір | 00123 |

        ```kotlin
        fun main() { println("Привіт") }
        ```
    """.trimIndent()

    private fun zipEntries(bytes: ByteArray): Map<String, String> = buildMap {
        ZipInputStream(ByteArrayInputStream(bytes)).use { z -> while (true) { val e = z.nextEntry ?: break; put(e.name, z.readBytes().toString(Charsets.UTF_8)) } }
    }

    @Test fun docxIsACompleteWordPackageWithTheTextStylesListsAndTable() {
        val bytes = FileArtifacts.render(FileFormat.DOCX, "Звіт", doc)
        assertEquals("a ZIP container", 'P'.code.toByte(), bytes[0])
        val parts = zipEntries(bytes)
        assertTrue(parts.keys.containsAll(listOf("[Content_Types].xml", "_rels/.rels", "word/document.xml", "word/styles.xml", "word/numbering.xml", "word/_rels/document.xml.rels")))
        val body = parts.getValue("word/document.xml")
        listOf("Їжак, ґанок, Євгенія 🦔", "жирним", "Привіт", "ґанок | двір", "00123").forEach { assertTrue("«$it» is in the document", body.contains(it)) }
        assertTrue("a real heading style", body.contains("<w:pStyle w:val=\"Heading1\"/>"))
        assertTrue("a list is Word's numbering", body.contains("<w:numId"))
        assertTrue("a table", body.contains("<w:tbl>"))
        assertTrue("bold is a run property", body.contains("<w:b/>"))
        assertTrue("the link is a relationship", parts.getValue("word/_rels/document.xml.rels").contains("https://example.com/шлях"))
    }

    @Test fun xlsxKeepsTypesTextFormulasAndSheets() {
        val args = """{"format":"xlsx","sheets":[
            {"name":"Дані","rows":[["Назва","Кількість","Дата"],["Їжак",3,{"date":"2026-10-26"}],["00123",12345678901234567890,{"date":"2026-10-26T14:30"}],["=literal",{"formula":"SUM(B2:B3)"},true]]},
            {"name":"Дані","rows":[["другий аркуш"]]}]}"""
        val sheets = Sheets.of(StrictJson.parse(args).let { (it as Map<*, *>)["sheets"] })
        assertEquals("two sheets, the second renamed apart", listOf("Дані", "Дані (2)"), sheets.map { it.name })
        assertEquals(Cell.Text("00123"), sheets[0].rows[2][0])
        assertEquals("a number longer than a spreadsheet keeps is text, never rounded", Cell.Text("12345678901234567890"), sheets[0].rows[2][1])
        assertEquals(Cell.Text("=literal"), sheets[0].rows[3][0])
        val parts = zipEntries(FileArtifacts.render(FileFormat.XLSX, "Книга", "", sheets))
        val sheet = parts.getValue("xl/worksheets/sheet1.xml")
        assertTrue(sheet.contains("<c r=\"B2\"><v>3</v></c>"))
        assertTrue("«00123» is a string", sheet.contains("<t xml:space=\"preserve\">00123</t>"))
        assertTrue("«=literal» is a string, not a formula", sheet.contains("<t xml:space=\"preserve\">=literal</t>"))
        assertTrue("the formula is a formula", sheet.contains("<f>SUM(B2:B3)</f>"))
        assertTrue("a date is a serial with a date style", sheet.contains("<c r=\"C2\" s=\"1\"><v>46321</v></c>"))
        assertTrue(sheet.contains("<c r=\"C3\" s=\"2\">"))
        assertTrue("the workbook asks to calculate on open", parts.getValue("xl/workbook.xml").contains("fullCalcOnLoad=\"1\""))
        assertTrue(parts.containsKey("xl/worksheets/sheet2.xml"))
    }

    // XLSX-01 (Mark, 2026-10-26): his workbook had no borders, no wrap and columns up to 60 characters, so a source ran into
    // the date beside it. Every cell is bordered and wraps, the header is bold on a fill, stays in view and filters.
    @Test fun xlsxIsAGridWithAHeaderThatStaysAndFilters() {
        val sheets = Sheets.of(StrictJson.parse("""[{"name":"Події London","rows":[["Дата","Подія","Джерело"],[{"date":"2026-10-12"},"${"Довгий опис події ".repeat(8)}"],["13.10","Влучання","знімок, 20:01 UTC"]]},{"name":"s","rows":[[1,2]]}]"""))
        val parts = zipEntries(FileArtifacts.render(FileFormat.XLSX, "Марк", "", sheets))
        val styles = parts.getValue("xl/styles.xml")
        assertTrue("the default style has a border and wraps at the top", styles.contains("<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyBorder=\"1\" applyAlignment=\"1\"><alignment wrapText=\"1\" vertical=\"top\"/></xf>"))
        assertTrue("the header is bold on a fill", styles.contains("fontId=\"1\" fillId=\"2\" borderId=\"1\""))
        val sheet = parts.getValue("xl/worksheets/sheet1.xml")
        assertTrue("the header row stays in view", sheet.contains("<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>"))
        assertTrue("the columns filter", sheet.contains("<autoFilter ref=\"A1:C3\"/>"))
        assertTrue("a short row is padded, so the grid has no gap", sheet.contains("<c r=\"C2\"/>"))
        assertTrue("a long text wraps in a column of at most 50", sheet.contains("<col min=\"2\" max=\"2\" width=\"50\" customWidth=\"1\"/>"))
        assertTrue(sheet.indexOf("<sheetViews>") < sheet.indexOf("<cols>") && sheet.indexOf("</sheetData>") < sheet.indexOf("<autoFilter"))
        assertTrue(parts.getValue("xl/workbook.xml").contains("<definedName name=\"_xlnm._FilterDatabase\" localSheetId=\"0\" hidden=\"1\">&apos;Події London&apos;!\$A\$1:\$C\$3</definedName>") ||
            parts.getValue("xl/workbook.xml").contains("<definedName name=\"_xlnm._FilterDatabase\" localSheetId=\"0\" hidden=\"1\">'Події London'!\$A\$1:\$C\$3</definedName>"))
        val second = parts.getValue("xl/worksheets/sheet2.xml")
        assertFalse("a sheet without a header row has no frozen pane or filter", second.contains("<pane") || second.contains("<autoFilter"))
        // Kept beside the screenshots to open in LibreOffice or Excel.
        java.io.File("build/screens").apply { mkdirs() }.resolve("xlsx_grid.xlsx").writeBytes(FileArtifacts.render(FileFormat.XLSX, "Марк", "", sheets))
    }

    @Test fun jsonIsStrictAndKeptAsWritten() {
        val good = """{"текст":"лапки \" і\nрядок","масив":[1,2.50,-3e2],"обʼєкт":{"так":true,"ні":null},"число":12345678901234567890}"""
        val bytes = FileArtifacts.render(FileFormat.JSON, "d", "```json\n$good\n```")
        assertEquals("the fence is no part of the file; the digits are kept", good + "\n", bytes.toString(Charsets.UTF_8))
        listOf("""{"a":1,}""", """{'a':1}""", """{a:1}""", "{\"a\":1} // c", """[1,2,]""", """{"a":01}""").forEach { bad ->
            assertThrows("«$bad» is not JSON", IllegalArgumentException::class.java) { FileArtifacts.render(FileFormat.JSON, "d", bad) }
        }
    }

    @Test fun csvQuotesFieldsAndDefusesTextThatWouldRunAsAFormula() {
        val sheets = Sheets.of(StrictJson.parse("""[{"name":"s","rows":[["a,b","лапка \"x\"","=1+1",-5,{"formula":"SUM(A1:A2)"},"рядок\nдругий","-текст"]]}]"""))
        val bytes = FileArtifacts.render(FileFormat.CSV, "t", "", sheets)
        assertArrayEquals("UTF-8 with a BOM", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.copyOf(3))
        val text = bytes.copyOfRange(3, bytes.size).toString(Charsets.UTF_8)
        assertEquals("\"a,b\",\"лапка \"\"x\"\"\",'=1+1,-5,=SUM(A1:A2),\"рядок\nдругий\",'-текст\r\n", text)
        val tsv = FileArtifacts.render(FileFormat.TSV, "t", "| a | b |\n|---|---|\n| 1 | 00123 |")
        assertEquals("a Markdown table: a plain number is a number, «00123» text", "a\tb\r\n1\t00123\r\n", tsv.copyOfRange(3, tsv.size).toString(Charsets.UTF_8))
    }

    @Test fun rtfEscapesUnicodeAndStaysBalanced() {
        val text = FileArtifacts.render(FileFormat.RTF, "r", "# Їжак {дужки} \\ 🦔\n\n**ґанок**").toString(Charsets.US_ASCII)
        assertTrue(text.startsWith("{\\rtf1"))
        assertTrue("Ї is \\u1031?", text.contains("\\u1031?"))
        assertTrue("an emoji is its two surrogates", text.contains("\\u-10178?\\u-8812?"))
        assertTrue(text.contains("\\{"))
        assertTrue(text.contains("\\\\"))
        assertTrue("only ASCII in the file", text.all { it.code < 128 })
    }

    @Test fun htmlEscapesAndRunsNoScript() {
        val html = FileArtifacts.render(FileFormat.HTML, "<b>", "Текст <script>alert(1)</script> [x](javascript:alert(1))").toString(Charsets.UTF_8)
        assertFalse(html.contains("<script>"))
        assertFalse("a javascript: link is not a link", html.contains("href=\"javascript"))
        assertTrue(html.contains("&lt;script&gt;"))
    }

    /**
     * FILE-07 (emulator, 2026-10-26): «1. Перший / 2. Другий / - вкладений / 3. Третій» came out of DOCX and HTML as
     * 1, 2, •, 1 — the nested bullet ended the numbered list. A nested list lives inside its item; the outer one goes on.
     */
    private val nested = "1. Перший\n2. Другий\n   - вкладений\n3. Третій\n\nАбзац\n\n1. Знову\n"

    @Test fun aNestedListNeverRestartsTheNumberedListAroundIt() {
        val body = zipEntries(FileArtifacts.render(FileFormat.DOCX, "x", nested)).getValue("word/document.xml")
        fun numIdOf(text: String) = Regex("<w:numId w:val=\"(\\d+)\"/>(?:(?!</w:p>).)*$text").find(body)!!.groupValues[1]
        assertEquals("«Третій» continues «Перший»", numIdOf("Перший"), numIdOf("Третій"))
        assertEquals(numIdOf("Перший"), numIdOf("Другий"))
        assertNotEquals("a list after a paragraph starts again", numIdOf("Перший"), numIdOf("Знову"))
        assertNotEquals("the nested item is a bullet", numIdOf("Перший"), numIdOf("вкладений"))

        val html = FileArtifacts.render(FileFormat.HTML, "x", nested).toString(Charsets.UTF_8)
        val list = html.substringAfter("<body>").substringBefore("<p>")
        assertEquals("<ol>\n<li>Перший</li>\n<li>Другий\n<ul>\n<li>вкладений</li>\n</ul>\n</li>\n<li>Третій</li>\n</ol>", list.trim())
        assertTrue(html.contains("<ol>\n<li>Знову</li>\n</ol>"))
        assertTrue("a list that starts at 4 says so", FileArtifacts.render(FileFormat.HTML, "x", "4. Четвертий\n5. П'ятий").toString(Charsets.UTF_8).contains("<ol start=\"4\">"))
    }

    @Test fun xmlMustBeWellFormedAndReadsNoEntity() {
        assertTrue(FileArtifacts.render(FileFormat.XML, "x", "<a><b>Їжак &amp; ґанок</b></a>").toString(Charsets.UTF_8).contains("Їжак"))
        assertThrows(IllegalArgumentException::class.java) { FileArtifacts.render(FileFormat.XML, "x", "<a><b></a>") }
        assertThrows("no DTD", IllegalArgumentException::class.java) {
            FileArtifacts.render(FileFormat.XML, "x", "<!DOCTYPE a [<!ENTITY e SYSTEM \"file:///etc/hosts\">]><a>&e;</a>")
        }
    }

    @Test fun txtAndMarkdownAreTheTextWithEveryCharacter() {
        val text = "Їжак, ґанок, Євгенія 🦔\r\nрядок\tтаб"
        assertEquals("Їжак, ґанок, Євгенія 🦔\nрядок\tтаб", FileArtifacts.render(FileFormat.TXT, "t", text).toString(Charsets.UTF_8))
        assertEquals(doc, FileArtifacts.render(FileFormat.MD, "t", doc).toString(Charsets.UTF_8))
    }

    @Test fun pdfIsAWholePdf() {
        // Robolectric has no Skia PDF backend (its PdfDocument is closed at birth): the PDF is checked on the device.
        org.junit.Assume.assumeTrue(runCatching { android.graphics.pdf.PdfDocument().run { startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(10, 10, 1).create()).also(::finishPage); close() } }.isSuccess)
        val bytes = FileArtifacts.render(FileFormat.PDF, "p", doc)
        val head = String(bytes, 0, 5, Charsets.ISO_8859_1)
        assertEquals("%PDF-", head)
    }

    @Test fun legacyOfficeFormatsAreRefusedWithTheModernOneOffered() {
        val files = ApplicationProvider.getApplicationContext<android.content.Context>().filesDir
        val doc = assertThrows(UnsupportedFormat::class.java) { FileTools.create(files, JSONObject().put("format", "doc").put("content", "x"), "{}") }
        assertEquals(FileFormat.DOCX, doc.instead)
        val xls = assertThrows(UnsupportedFormat::class.java) { FileTools.create(files, JSONObject().put("format", ".XLS").put("content", "x"), "{}") }
        assertEquals(FileFormat.XLSX, xls.instead)
    }

    @Test fun aCreatedFileIsStoredWholeUnderItsNameAndTheModelSeesNoPath() {
        val files = ApplicationProvider.getApplicationContext<android.content.Context>().filesDir
        val args = JSONObject().put("format", "docx").put("file_name", "../../Звіт / жовтень: 2026?").put("content", doc)
        val result = JSONObject(FileTools.create(files, args, args.toString()))
        val file = result.getJSONObject("file")
        assertEquals("Звіт _ жовтень_ 2026.docx", file.getString("name"))
        val stored = java.io.File(file.getString("path"))
        assertTrue(stored.isFile)
        assertTrue("in FlaK's media folder, which a backup carries", stored.parentFile!!.name == "media")
        assertEquals(stored.length(), file.getLong("size"))
        assertFalse("no part file is left", stored.parentFile!!.listFiles()!!.any { it.name.endsWith(".part") })
        val forModel = JSONObject(FileTools.forModel(result.toString()))
        assertFalse(forModel.toString().contains(stored.parent!!))
        assertEquals("Звіт _ жовтень_ 2026.docx", forModel.getJSONObject("file").getString("name"))
    }

    @Test fun namesComeFromTheTitleAndAreSafe() {
        val fb = "Чат без назви"
        assertEquals("Підготовка промту FlaK.md", FileNames.of("Підготовка промту FlaK", "md", fb))
        assertEquals("План подорожі.md", FileNames.of("План подорожі", "md", fb))
        assertEquals("the extension once", "План подорожі.md", FileNames.of("План подорожі.md", "md", fb))
        assertEquals("Звіт _ жовтень_ 2026.md", FileNames.of("Звіт / жовтень: 2026?", "md", fb))
        listOf("", "   ", "///", "..", "\u0000‮").forEach { assertEquals("«$it»", "$fb.md", FileNames.of(it, "md", fb)) }
        assertEquals("no path step, no line break", "звіт.md", FileNames.of("../../звіт", "md", fb))
        assertEquals("рядок перший рядок другий.md", FileNames.of("рядок перший\r\nрядок другий", "md", fb))
        assertEquals("CON_.txt", FileNames.of("CON", "txt", fb))
        // NFC: «й» typed as и + combining breve is one letter.
        assertEquals("Мій.md", FileNames.of("Мій".replace("й", "й"), "md", fb))
        assertEquals("Мій.md", FileNames.of("Мій", "md", fb))
        val long = "Дуже довга назва 👨‍👩‍👧 ".repeat(30)
        val name = FileNames.of(long, "md", fb)
        assertTrue(name.toByteArray().size <= FileNames.MAX_NAME_BYTES)
        assertTrue(name.endsWith(".md"))
        assertFalse("never half a character", name.contains('�'))
        val stem = name.removeSuffix(".md")
        assertFalse("never a lone surrogate", stem.last().isHighSurrogate())
        assertEquals("План подорожі (2).md", FileNames.unique("План подорожі.md", setOf("план подорожі.md")))
        assertEquals("План подорожі (3).md", FileNames.unique("План подорожі.md", setOf("План подорожі.md", "План подорожі (2).md")))
    }
}
