package dev.flak.ai

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * docs/BEHAVIOR_CONTRACTS.md is the regression barrier: every contract names the tests that hold it. A renamed or deleted
 * test would leave a contract with nothing behind it, so every `Class#method` there must exist in the test sources.
 */
class ContractRegistryTest {
    private fun root(): File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "docs/BEHAVIOR_CONTRACTS.md").isFile }

    @Test fun everyContractNamesTestsThatExist() {
        val root = root()
        val registry = File(root, "docs/BEHAVIOR_CONTRACTS.md").readText()
        val refs = Regex("`([A-Z][A-Za-z0-9]+)#([a-zA-Z0-9_]+)`").findAll(registry).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertTrue("the registry lists tests", refs.size > 30)
        val missing = refs.filterNot { (cls, method) ->
            val file = File(root, "app/src/test/java/dev/flak/ai/$cls.kt")
            file.isFile && Regex("fun $method\\(").containsMatchIn(file.readText())
        }
        assertTrue("contracts pointing at no test: $missing", missing.isEmpty())
        val ids = Regex("\\| ([A-Z]{2,5}-\\d{2}) \\|").findAll(registry).map { it.groupValues[1] }.toList()
        assertTrue("contract ids are unique: $ids", ids.size == ids.toSet().size)
    }

    /**
     * ARC-07 (audit 9.5.0): every contract ID the main code names is in the registry, with its tests or marked «без перевірки».
     * Built from the tests alone, it did not show 64 rules that had no test. After adding an ID, run
     * `python3 -I scripts/behavior_contracts.py`.
     */
    @Test fun everyContractOfTheMainCodeIsInTheRegistry() {
        val root = root()
        val registry = File(root, "docs/BEHAVIOR_CONTRACTS.md").readLines()
            .mapNotNull { Regex("""^\| ((?:PHOTO-)?[A-Z]+)-(\d+) \|""").find(it)?.let { m -> m.groupValues[1] to m.groupValues[2] } }
        val ids = registry.map { "${it.first}-${it.second}" }.toSet()
        val families = registry.map { it.first.removePrefix("PHOTO-") }.toSet()
        val id = Regex("""(?<![A-Za-z0-9-])((?:PHOTO-)?(?:${families.joinToString("|")}))-(\d{1,3})(?![0-9])""")
        val missing = File(root, "app/src/main/java/dev/flak/ai").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> id.findAll(f.readText()).map { "${it.groupValues[1]}-${it.groupValues[2]}" to f.name } }
            .filter { it.first !in ids }.distinctBy { it.first }.toList()
        assertTrue("not in docs/BEHAVIOR_CONTRACTS.md (run scripts/behavior_contracts.py): $missing", missing.isEmpty())
    }
}
