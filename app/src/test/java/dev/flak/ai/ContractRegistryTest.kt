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
}
