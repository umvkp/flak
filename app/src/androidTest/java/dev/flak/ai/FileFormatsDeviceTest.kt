package dev.flak.ai

import androidx.test.platform.app.InstrumentationRegistry
import dev.flak.ai.domain.files.FileTools
import dev.flak.ai.domain.files.UnsupportedFormat
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * FILE-02 on Android: every format `create_file` offers, made as a chat's model calls it, on Android's own org.json, XML
 * parser and PdfDocument. The files are left in `files/formats-check/` to be read off the device and opened by other
 * programs (validators on the Mac): a file FlaK calls made must open elsewhere.
 */
class FileFormatsDeviceTest {
    private val markdown = """
        # Звіт: Їжак і ґанок 🦔

        Абзац з **жирним**, *курсивом*, `кодом`, ~~закресленим~~ і [посиланням](https://example.com/a?b=1&c=2). Символи: < > & " ' — № € ₴.

        ## Списки

        1. Перший
        2. Другий
           - вкладений
        3. Третій
        - [x] зроблено
        - [ ] не зроблено

        > Цитата з «лапками».

        ```python
        def f(x):
            return x * 2  # коментар
        ```

        | Назва | Кількість | Ціна, ₴ |
        | --- | ---: | ---: |
        | Яблука | 12 | 45.50 |
        | Груші \| сорт | 3 | 120 |

        ---

        עברית العربية — RTL text.
    """.trimIndent()

    private val sheets = JSONArray("""[
        {"name":"Продажі","rows":[
          ["Товар","Код","Кількість","Ціна","Дата","Сума","Оплачено"],
          ["Яблука","00123",12,45.5,{"date":"2026-10-26"},{"formula":"C2*D2"},true],
          ["=HYPERLINK(\"x\")","-5 тест",3,120,{"date":"2026-10-25T14:30"},{"formula":"C3*D3"},false],
          ["Груші, сорт \"Конференція\"","007",0.1,1234567890123456789,null,{"formula":"SUM(F2:F3)"},true]
        ]},
        {"name":"Аркуш/з:недозволеними*символами?і дуже довгою назвою","rows":[["a"]]}
    ]""")

    private fun create(context: android.content.Context, format: String, extra: JSONObject.() -> Unit): JSONObject {
        val args = JSONObject().put("format", format).put("file_name", "Перевірка $format").put("title", "Перевірка").apply(extra)
        return JSONObject(FileTools.create(context.filesDir, args, args.toString()))
    }

    @Test fun everyFormatIsMadeAndLeftToBeOpenedElsewhere() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val out = File(context.filesDir, "formats-check").apply { deleteRecursively(); mkdirs() }
        val made = mutableListOf<String>()
        fun keep(r: JSONObject) {
            assertEquals(r.toString(), "created", r.getString("status"))
            val f = r.getJSONObject("file")
            val source = File(f.getString("path"))
            assertTrue(source.isFile && source.length() == f.getLong("size") && source.length() > 0)
            source.copyTo(File(out, f.getString("name")), overwrite = true)
            made += f.getString("name")
        }
        for (format in listOf("docx", "pdf", "rtf", "html", "md", "txt")) keep(create(context, format) { put("content", markdown) })
        for (format in listOf("xlsx", "csv", "tsv")) keep(create(context, format) { put("sheets", sheets) })
        keep(create(context, "xlsx") { put("file_name", "З таблиці Markdown").put("content", markdown) })
        keep(create(context, "json") { put("content", "```json\n{\"назва\": \"Їжак 🦔\", \"числа\": [1, 2.5, -3e2], \"порожньо\": null, \"так\": true}\n```") })
        keep(create(context, "xml") { put("content", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<root><item id=\"1\">Їжак &amp; ґанок 🦔</item></root>") })
        keep(create(context, "yaml") { put("content", "назва: Їжак\nчисла:\n  - 1\n  - 2\n") })

        // Refused, never faked: broken JSON/XML, an XML entity, binary Office formats.
        for ((format, content) in listOf("json" to "{'a': 1,}", "xml" to "<a><b></a>", "xml" to "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/hosts\">]><x>&e;</x>")) {
            val error = runCatching { create(context, format) { put("content", content) } }.exceptionOrNull()
            assertNotNull("$format «$content» was accepted", error)
        }
        for (format in listOf("doc", "xls", "pptx")) assertTrue(runCatching { create(context, format) { put("content", "x") } }.exceptionOrNull() is UnsupportedFormat)
        File(out, "made.txt").writeText(made.joinToString("\n"))
    }
}
