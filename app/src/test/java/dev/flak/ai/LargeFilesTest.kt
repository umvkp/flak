package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.Chunker
import dev.flak.ai.domain.FileReading
import dev.flak.ai.domain.Ingestor
import dev.flak.ai.domain.LocalTools
import dev.flak.ai.domain.ToolCall
import dev.flak.ai.testing.FakeCredentials
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FILE-01 (the user, 2026-10-21: «Агенти повинні ефективно працювати із сотнями й тисячами файлів, включно з дуже великими
 * документами … Не завантажуй величезні файли повністю в контекст моделі»). Before: a project file was read into memory
 * whole (at most 100 MB) and parsed into one string; file_reader joined every part and cut it at 60 000 characters without
 * a word, after loading every part of every file of the project; the screen kept every part's text to count them.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class LargeFilesTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var ingestor: Ingestor
    @Inject lateinit var tools: LocalTools

    private lateinit var project: Project

    @Before fun setUp() {
        hilt.inject()
        project = Project(name = "Архів").also { runBlocking { dao.save(it) } }
    }

    private fun call(name: String, args: JSONObject) = runBlocking { tools.run(ToolCall("c", name, args.toString()), project.id) }

    /** The streamed parts are the parts [Chunker.chunks] makes of the same text. */
    @Test fun theStreamedPartsAreTheParts() = runBlocking {
        val texts = listOf("", "   ", "коротко", "  з пробілами на краях  \n\n",
            (1..3_000).joinToString(" ") { "слово$it" },
            (1..800).joinToString("\n") { "Рядок $it. Ще одне речення про подію номер $it." },
            (1..50).joinToString("\n\n") { "Абзац $it " + "x".repeat(it * 97) },
            "a".repeat(20_001))
        for (text in texts) {
            val streamed = mutableListOf<String>()
            Chunker().stream(java.io.StringReader(text)) { streamed += it }
            assertEquals("${text.length} characters", Chunker().chunks(text), streamed)
        }
    }

    /** A document of more than 100 MB is read as a stream, found by its words and read a few parts at a time, never whole. */
    @Test fun aFileOfMoreThan100MegabytesIsReadInParts() = runBlocking {
        val file = File.createTempFile("big", ".txt")
        try {
            file.bufferedWriter().use { w ->
                var i = 0
                while (file.length() < 105L * 1024 * 1024 || i % 1000 != 0) {
                    w.write("Запис $i: звіт про постачання, партія ${i * 7}, склад ${i % 13}.\n")
                    if (i == 600_000) w.write("MIDDLE_MARKER_QX посередині.\n")
                    i++
                    if (i % 10_000 == 0) w.flush()
                }
                w.write("FINAL_MARKER_QX наприкінці файла.\n")
            }
            assertTrue("${file.length()} bytes", file.length() > 100L * 1024 * 1024)
            val result = file.bufferedReader().use { ingestor.ingestText(project.id, "big.txt", it) }
            assertTrue("parts: ${result.chunks}", result.chunks > 15_000)
            assertEquals("too many parts to embed: found by words", 0, result.embedded)

            val listing = JSONObject(call("file_reader", JSONObject()))
            assertEquals(1, listing.getInt("count"))
            assertEquals(result.chunks, listing.getJSONArray("files").getJSONObject(0).getInt("parts"))

            val hits = JSONArray(call("project_search", JSONObject().put("query", "FINAL_MARKER_QX")))
            val hit = hits.getJSONObject(0)
            assertEquals("big.txt", hit.getString("file"))
            assertTrue("the end of the file", hit.getInt("part") >= result.chunks - 2)
            val there = JSONObject(call("file_reader", JSONObject().put("name", "big.txt").put("part", hit.getInt("part"))))
            assertTrue(there.getString("text").contains("FINAL_MARKER_QX"))
            assertTrue(there.optBoolean("end_of_file"))

            val start = JSONObject(call("file_reader", JSONObject().put("name", "big.txt").put("parts_count", 100)))
            assertEquals("a call reads at most ${FileReading.MAX_PARTS} parts", FileReading.MAX_PARTS - 1, start.getInt("to_part"))
            assertEquals(FileReading.MAX_PARTS, start.getInt("next_part"))
            assertTrue("never the whole file: ${start.getString("text").length}", start.getString("text").length < FileReading.MAX_PARTS * 4_100)
            assertTrue(JSONArray(call("project_search", JSONObject().put("query", "MIDDLE_MARKER_QX"))).getJSONObject(0).getInt("part") in 1 until result.chunks - 1)
        } finally { file.delete() }
    }

    /** A hundred files of different formats: each is listed, found by its own word and read; nothing is lost. */
    @Test fun aHundredFilesOfDifferentFormatsAreAllKept() = runBlocking {
        val formats = listOf("txt", "md", "csv", "json", "xml", "yaml", "log", "tsv", "html", "htm")
        repeat(100) { i ->
            val ext = formats[i % formats.size]
            val word = "FILEMARK" + ('A' + i / 26) + ('A' + i % 26)
            val body = when (ext) {
                "csv" -> "id,name,note\n$i,рядок $i,$word\n"
                "tsv" -> "id\tnote\n$i\t$word\n"
                "json" -> JSONObject().put("id", i).put("note", word).toString()
                "xml" -> "<doc><id>$i</id><note>$word</note></doc>"
                "yaml" -> "id: $i\nnote: $word\n"
                "html", "htm" -> "<html><body><h1>Документ $i</h1><p>$word у тексті сторінки.</p></body></html>"
                else -> "Документ номер $i.\n\n$word — його слово.\n"
            }
            val name = "file_$i.$ext"
            if (Ingestor.streamed(name)) java.io.StringReader(body).use { ingestor.ingestText(project.id, name, it) }
            else ingestor.ingest(project.id, name, body.toByteArray())
        }
        val listing = JSONObject(call("file_reader", JSONObject()))
        assertEquals(100, listing.getInt("count"))
        repeat(100) { i ->
            val word = "FILEMARK" + ('A' + i / 26) + ('A' + i % 26)
            val ext = formats[i % formats.size]
            val hits = JSONArray(call("project_search", JSONObject().put("query", word)))
            assertEquals(word, "file_$i.$ext", hits.getJSONObject(0).getString("file"))
            assertTrue(word, JSONObject(call("file_reader", JSONObject().put("name", "file_$i.$ext"))).getString("text").contains(word))
        }
        // The screen counts them in SQL, without their text.
        assertEquals(100, dao.projectFileStats(project.id).size)
        dao.deleteFile(project.id, "file_0.txt")
        assertEquals(99, dao.projectFileStats(project.id).size)
        assertEquals("No matching text.", call("project_search", JSONObject().put("query", "FILEMARKAA")))
    }
}
