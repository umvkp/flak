package dev.flak.ai

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import dev.flak.ai.domain.files.FileTools
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * FILE-02 on Android itself (Robolectric has no PDF backend): `create_file` with format pdf, as a chat's model calls it,
 * gives a stored PDF that Android's own renderer opens, with every page, Cyrillic, a table, code and emoji. The file is
 * left in the app's files as `pdf-check.pdf` to be read off the device (`run-as … cat files/pdf-check.pdf`).
 */
class PdfArtifactDeviceTest {
    private val document = buildString {
        appendLine("# Звіт про харчування")
        appendLine()
        appendLine("Вечеря: **творог 350 г** (5 %) і *йогурт* 180 г — близько 530 ккал 🦔. Посилання: [FlaK](https://flak.dev).")
        appendLine()
        appendLine("## Таблиця")
        appendLine()
        appendLine("| Продукт | Білки, г | Жири, г | Вуглеводи, г |")
        appendLine("| --- | --- | --- | --- |")
        appendLine("| Творог 5 % | 57.75 | 17.5 | 10.5 |")
        appendLine("| Йогурт | 7.7 | 4.5 | 10.8 |")
        appendLine()
        appendLine("## Список")
        appendLine()
        appendLine("1. Перший пункт з ґанком і Євгенією")
        appendLine("2. Другий пункт")
        appendLine("   - вкладений пункт")
        appendLine("- [x] зроблено")
        appendLine("- [ ] не зроблено")
        appendLine()
        appendLine("> Цитата: їжте повільно.")
        appendLine()
        appendLine("```kotlin")
        appendLine("fun protein(grams: Double) = grams / 100 * 16.5 // коментар")
        appendLine("```")
        appendLine()
        appendLine("---")
        appendLine()
        // Long enough for several pages: a paragraph goes on across a page break line by line.
        repeat(40) { i -> appendLine("Абзац ${i + 1}. Довгий текст українською, щоб документ мав кілька сторінок і перенесення рядків працювало без втрат: Їїєґ.").appendLine() }
        appendLine("Кінець документа.")
    }

    @Test fun createFileMakesAPdfAndroidOpensWithEveryPage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = JSONObject().put("format", "pdf").put("file_name", "Звіт про харчування").put("title", "Звіт").put("content", document)
        val result = JSONObject(FileTools.create(context.filesDir, args, args.toString()))
        assertEquals("created", result.getString("status"))
        val file = result.getJSONObject("file")
        assertEquals("Звіт про харчування.pdf", file.getString("name"))
        assertEquals("application/pdf", file.getString("mime"))
        val stored = File(file.getString("path"))
        assertTrue(stored.isFile && stored.length() == file.getLong("size"))
        assertFalse("the model is never told the device path", FileTools.forModel(result.toString()).contains(stored.parent!!))

        val pages = ParcelFileDescriptor.open(stored, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                (0 until r.pageCount).forEach { i ->
                    r.openPage(i).use { p ->
                        assertEquals(595, p.width); assertEquals(842, p.height)
                        val bitmap = android.graphics.Bitmap.createBitmap(p.width, p.height, android.graphics.Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(android.graphics.Color.WHITE)
                        p.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        // Something is drawn on every page: no empty page between blocks.
                        var dark = 0
                        for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) if (bitmap.getPixel(x, y) and 0xFF < 128) dark++
                        assertTrue("page ${i + 1} has text", dark > 50)
                    }
                }
                r.pageCount
            }
        }
        assertTrue("a document this long takes several pages, got $pages", pages >= 3)
        stored.copyTo(File(context.filesDir, "pdf-check.pdf"), overwrite = true)
    }
}
