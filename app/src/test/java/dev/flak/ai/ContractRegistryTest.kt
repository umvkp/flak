package dev.flak.ai

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ARC-07 (audit 9.5.0): every contract ID the main code names is in docs/BEHAVIOR_CONTRACTS.md, with its tests or marked
 * «без перевірки». Built from the tests alone, the registry did not show 64 rules that had no test, and one could go unnoticed.
 * After adding an ID, run `python3 -I scripts/behavior_contracts.py`.
 */
class ContractRegistryTest {
    @Test fun everyContractOfTheMainCodeIsInTheRegistry() {
        val registry = java.io.File("../docs/BEHAVIOR_CONTRACTS.md").readLines()
            .mapNotNull { Regex("""^\| ((?:PHOTO-)?[A-Z]+)-(\d+) \|""").find(it)?.let { m -> m.groupValues[1] to m.groupValues[2] } }
        val ids = registry.map { "${it.first}-${it.second}" }.toSet()
        val families = registry.map { it.first.removePrefix("PHOTO-") }.toSet()
        val id = Regex("""(?<![A-Za-z0-9-])((?:PHOTO-)?(?:${families.joinToString("|")}))-(\d{1,3})(?![0-9])""")
        val missing = java.io.File("src/main/java/dev/flak/ai").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> id.findAll(f.readText()).map { "${it.groupValues[1]}-${it.groupValues[2]}" to f.name } }
            .filter { it.first !in ids }.distinctBy { it.first }.toList()
        assertTrue("not in docs/BEHAVIOR_CONTRACTS.md (run scripts/behavior_contracts.py): $missing", missing.isEmpty())
    }
}
