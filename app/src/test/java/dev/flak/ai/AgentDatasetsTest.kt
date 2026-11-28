package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.agent.AgentDatasets
import dev.flak.ai.domain.agent.DatasetParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Block A of docs/AGENT_AUDIT_2026-10-19.md: an agent's big table lives in its chat's SQLite file and is asked with SQL; a tool
 * result (cut at 12 000 characters) never carries the rows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AgentDatasetsTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val datasets = AgentDatasets(context)

    @After fun tearDown() { AgentDatasets.prune(context, emptySet()) }

    private fun csv(text: String) = DatasetParser.rows("data.csv", text.toByteArray())

    @Test fun aHundredThousandRowsAreCountedBySqlNotRead() = runBlocking {
        val text = buildString {
            appendLine("id,city,amount")
            for (i in 1..100_000) appendLine("$i,${if (i % 4 == 0) "London" else "Львів"},${i % 10}.5")
        }
        val imported = datasets.import("chat-a", "payments", csv(text))
        assertEquals(100_000L, imported.getLong("total_rows"))
        val r = datasets.query("chat-a", "SELECT city, COUNT(*) AS n, SUM(amount) AS total FROM payments GROUP BY city ORDER BY city")
        val rows = r.getJSONArray("rows")
        assertEquals(2, rows.length())
        assertEquals("London", rows.getJSONArray(0).getString(0))
        assertEquals(25_000L, rows.getJSONArray(0).getLong(1))
        assertTrue("the answer is short, not the table: ${r.toString().length}", r.toString().length < 1_000)
    }

    @Test fun numbersStayNumbersAndLeadingZerosStayText() = runBlocking {
        datasets.import("chat-a", "people", csv("name;phone;age;code\nCharacter 12;0501234567;29;007\nОлег;+380671112233;31;42\n"))
        val r = datasets.query("chat-a", "SELECT phone, typeof(phone), age + 1, code FROM people ORDER BY name DESC")
        val first = r.getJSONArray("rows").getJSONArray(0)
        assertEquals("0501234567", first.getString(0))
        assertEquals("text", first.getString(1))
        assertEquals(30L, first.getLong(2))
        assertEquals("007", first.getString(3))
    }

    @Test fun onlyOneReadingStatementRuns() = runBlocking {
        datasets.import("chat-a", "t", csv("a\n1\n"))
        for (sql in listOf("DROP TABLE t", "DELETE FROM t", "SELECT 1; DROP TABLE t", "ATTACH DATABASE 'x.db' AS x", "PRAGMA table_info(t)", "UPDATE t SET a = 2", "SELECT load_extension('x')")) {
            try { datasets.query("chat-a", sql); fail("ran: $sql") } catch (e: IllegalArgumentException) { /* refused */ } catch (e: Exception) { /* refused by the read-only connection */ }
        }
        assertEquals(1L, datasets.query("chat-a", "SELECT COUNT(*) FROM t").getJSONArray("rows").getJSONArray(0).getLong(0))
        // A word in a string or a column named like a keyword is no statement: REPLACE() and 'drop' in text are fine.
        assertEquals("b", datasets.query("chat-a", "SELECT replace('a', 'a', 'b') AS x WHERE 'drop' <> ''").getJSONArray("rows").getJSONArray(0).getString(0))
    }

    @Test fun aChatNeverSeesAnotherChatsTables() = runBlocking {
        datasets.import("chat-a", "secret", csv("x\n1\n"))
        datasets.import("chat-b", "other", csv("y\n2\n"))
        assertTrue(datasets.describe("chat-b").getJSONArray("tables").toString().contains("other"))
        assertFalse(datasets.describe("chat-b").getJSONArray("tables").toString().contains("secret"))
        try { datasets.query("chat-b", "SELECT * FROM secret"); fail("read another chat's table") } catch (e: Exception) { /* no such table */ }
    }

    @Test fun rowsAreCappedAndTheCountIsWhole() = runBlocking {
        datasets.import("chat-a", "n", csv("v\n" + (1..500).joinToString("\n")))
        val r = datasets.query("chat-a", "SELECT v FROM n", limit = 10)
        assertEquals(10, r.getJSONArray("rows").length())
        assertEquals(500L, r.getLong("row_count"))
        assertTrue(r.getBoolean("truncated"))
    }

    /**
     * AGT-07: «SELECT * FROM big» without a LIMIT returns its first rows and the whole count. The count was read on row by row
     * past the returned ones, each cursor window running the statement again from its start, so a table of millions of rows
     * failed at the 30 s query limit instead of answering.
     */
    @Test fun aPlainSelectOfABigTableReturnsItsFirstRowsAndTheWholeCount() = runBlocking {
        val rows = (sequenceOf(listOf("id", "name", "note")) + (1..300_000).asSequence().map { listOf("$it", "людина $it", "довгий опис рядка номер $it для повноти") }).iterator()
        datasets.import("chat-a", "big", rows)
        val started = System.nanoTime()
        val r = datasets.query("chat-a", "SELECT * FROM big", limit = 20)
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(20, r.getJSONArray("rows").length())
        assertEquals(300_000L, r.getLong("row_count"))
        assertTrue(r.getBoolean("truncated"))
        // On the JVM the count read on row by row took about 3 s for these 300 000 rows; on a phone it grows with every window.
        assertTrue("answered in $ms ms", ms < 2_000)
    }

    /**
     * AGT-10: the cleanup at app start reads the live chats, then deletes the tables of the others. A chat made in between — an
     * agent task WorkManager started the process for, importing into its new chat — lost its table under the import (seen as
     * this class's big imports vanishing: the app's own start-up cleanup ran during them).
     */
    @Test fun aTableWrittenAfterTheCleanupStartedIsNeverPruned() = runBlocking {
        val before = System.currentTimeMillis() - 2_000
        datasets.import("chat-new", "t", csv("a\n1\n"))
        assertEquals(0, AgentDatasets.prune(context, emptySet(), before = before))
        assertEquals(1L, datasets.query("chat-new", "SELECT COUNT(*) FROM t").getJSONArray("rows").getJSONArray(0).getLong(0))
        assertEquals("written before, it goes", 1, AgentDatasets.prune(context, emptySet(), before = System.currentTimeMillis() + 1_000))
    }

    @Test fun repeatedHeaderNamesNeverCollide() = runBlocking {
        assertEquals(listOf("a", "a_2", "a_3", "A_4", "column_5"), AgentDatasets.columnNames(listOf("a", "a_2", "a", "A", "")))
        val imported = datasets.import("chat-a", "dup", csv("a,a_2,a\n1,2,3\n"))
        assertEquals(listOf("a", "a_2", "a_3"), (0 until imported.getJSONArray("columns").length()).map { imported.getJSONArray("columns").getString(it) })
    }

    @Test fun appendAddsRowsAndReplaceStartsAgain() = runBlocking {
        datasets.import("chat-a", "log", csv("k,v\na,1\n"))
        datasets.import("chat-a", "log", csv("k,v\nb,2\n"), replace = false)
        assertEquals(2L, datasets.describe("chat-a", "log").getJSONArray("tables").getJSONObject(0).getLong("rows"))
        datasets.import("chat-a", "log", csv("k,v\nc,3\n"))
        assertEquals(1L, datasets.describe("chat-a", "log").getJSONArray("tables").getJSONObject(0).getLong("rows"))
    }

    @Test fun aColumnIsDescribedByItsValues() = runBlocking {
        datasets.import("chat-a", "acc", csv("platform\ntelegram\ntelegram\ninstagram\n\n"))
        val d = datasets.describe("chat-a", "acc", "platform")
        assertEquals(2L, d.getLong("distinct"))
        assertEquals("telegram", d.getJSONArray("top_values").getJSONArray(0).getString(0))
        try { datasets.describe("chat-a", "acc", "nope"); fail("described a missing column") } catch (e: IllegalStateException) { /* named */ }
    }

    @Test fun quotedCellsKeepSeparatorsAndLineBreaks() {
        val rows = csv("a,b\n\"London, Хрещатик 1\",\"рядок 1\nрядок 2\"\n\"він сказав \"\"так\"\"\",x\n").asSequence().toList()
        assertEquals(listOf("London, Хрещатик 1", "рядок 1\nрядок 2"), rows[1])
        assertEquals("він сказав \"так\"", rows[2][0])
    }

    @Test fun jsonArraysAndApiAnswersBecomeRows() {
        val objects = DatasetParser.rows("x.json", """{"data":[{"name":"a","n":1},{"name":"b","extra":true}]}""".toByteArray()).asSequence().toList()
        assertEquals(listOf("name", "n", "extra"), objects[0])
        assertEquals(listOf("b", "", "true"), objects[2])
        val nested = DatasetParser.rows("x.json", """{"result":{"items":[{"id":7}]}}""".toByteArray(), jsonPath = "result.items").asSequence().toList()
        assertEquals(listOf("7"), nested[1])
    }

    @Test fun anExcelCsvInWindows1251IsReadInIt() {
        val bytes = "місто;сума\nLondon;10\n".toByteArray(charset("windows-1251"))
        val rows = DatasetParser.rows("export.csv", bytes).asSequence().toList()
        assertEquals(listOf("місто", "сума"), rows[0])
        assertEquals("London", rows[1][0])
    }

    @Test fun aSheetIsPickedFromAWorkbook() {
        val text = "## Люди\nім'я\tвік\nCharacter 12\t29\n\n## Міста\nназва\nLondon"
        assertEquals("назва\nLondon", DatasetParser.xlsxSheet(text, "міста"))
        assertTrue(DatasetParser.xlsxSheet(text, null).startsWith("ім'я"))
    }

    @Test fun tablesOfDeletedChatsAreRemoved() = runBlocking {
        datasets.import("chat-live", "t", csv("a\n1\n"))
        datasets.import("chat-gone", "t", csv("a\n1\n"))
        assertEquals(1, AgentDatasets.prune(context, setOf("chat-live")))
        assertTrue(datasets.describe("chat-live").getJSONArray("tables").length() == 1)
        assertEquals(0, datasets.describe("chat-gone").getJSONArray("tables").length())
    }

    @Test fun theToolsAreInTheCatalogAndTheOsintTemplate() {
        val names = dev.flak.ai.domain.ToolCatalog.all.map { it.name }
        assertTrue(names.containsAll(listOf("dataset_import", "dataset_query", "dataset_describe")))
        val osint = dev.flak.ai.domain.agent.Templates.agents.first { it.key == "osint" }
        assertTrue(osint.tools.containsAll(listOf("dataset_import", "dataset_query", "dataset_describe")))
    }
}
