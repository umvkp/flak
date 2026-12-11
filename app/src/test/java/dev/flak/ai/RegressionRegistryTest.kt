package dev.flak.ai

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Refactor Stage 2 (the owner, 2026-12-11): bugs that were fixed and came back are listed in docs/REGRESSION_REGISTRY.md, and
 * each one stays held by a test. A row without a guard, a guard that no longer exists or a reused ID fails here.
 */
class RegressionRegistryTest {
    private data class Row(val id: String, val status: String, val guards: List<String>, val planned: List<String>)

    private val rows: List<Row> by lazy {
        File("../docs/REGRESSION_REGISTRY.md").readLines()
            .filter { it.startsWith("| RR-") }
            .map { line ->
                val cells = line.trim().trim('|').split('|').map { it.trim() }
                assertTrue("a registry row has 7 cells: $line", cells.size == 7)
                Row(
                    id = cells[0],
                    status = cells[1],
                    guards = cells[5].split(',').map { it.trim() }.filter { it.isNotEmpty() },
                    planned = cells[6].split(',').map { it.trim() }.filter { it.isNotEmpty() },
                )
            }
    }

    @Test fun theRegistryHasRowsWithUniqueWellFormedIds() {
        assertTrue("the registry lists at least the 17 regressions of the 2026-12-11 audit", rows.size >= 17)
        val ids = rows.map { it.id }
        assertTrue("IDs are unique: $ids", ids.toSet().size == ids.size)
        for (row in rows) {
            assertTrue("${row.id}: an ID is RR-<two or more digits>", Regex("RR-\\d{2,}").matches(row.id))
            assertTrue("${row.id}: status is GUARDED or OPEN, not «${row.status}»", row.status in setOf("GUARDED", "OPEN"))
        }
    }

    @Test fun everyRowIsHeldByATestOrAPlannedInvariant() {
        for (row in rows) {
            when (row.status) {
                "GUARDED" -> assertTrue("${row.id} is GUARDED but names no guard test", row.guards.isNotEmpty())
                "OPEN" -> assertTrue("${row.id} is OPEN but names neither a guard nor a planned invariant", row.guards.isNotEmpty() || row.planned.isNotEmpty())
            }
        }
    }

    @Test fun everyGuardTestExists() {
        val missing = rows.flatMap { row ->
            row.guards.filterNot { guard ->
                val (cls, method) = guard.split('#').let { it.getOrNull(0).orEmpty() to it.getOrNull(1).orEmpty() }
                val file = File("src/test/java/dev/flak/ai/$cls.kt")
                cls.isNotEmpty() && method.isNotEmpty() && file.isFile &&
                    Regex("fun\\s+`?" + Regex.escape(method) + "`?\\s*\\(").containsMatchIn(file.readText())
            }.map { "${row.id}: $it" }
        }
        if (missing.isNotEmpty()) fail("guard tests named in docs/REGRESSION_REGISTRY.md do not exist:\n" + missing.joinToString("\n"))
    }
}
