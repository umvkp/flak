package dev.flak.ai

import java.io.File
import org.json.JSONObject
import org.junit.Test

/**
 * Dumps every Regex held by the routing/character objects together with JVM match results for a
 * phrase matrix. `tools/icu_regex_check.c` replays the dump with ICU4C (the engine behind
 * java.util.regex on Android) to prove the patterns compile and match identically on devices.
 */
class RegexDumpTest {
    private val owners: List<Any> =
        listOf(
            dev.flak.ai.domain.visual.MultimodalIntentRouter,
            dev.flak.ai.domain.character.PhotoDecisionEngine,
            dev.flak.ai.domain.character.QualityChecker,
            dev.flak.ai.domain.character.ExtractionParser,
            dev.flak.ai.domain.character.MemoryConsolidator,
            dev.flak.ai.domain.character.CharacterInstructions,
            dev.flak.ai.domain.character.MemoryRanker,
            dev.flak.ai.domain.visual.ReferenceModes,
            dev.flak.ai.domain.visual.ExplicitAttributes,
            dev.flak.ai.domain.visual.PromptAdapter,
            dev.flak.ai.domain.FailurePresenter,
            // Companion-object regexes live as static fields of the outer class.
            dev.flak.ai.domain.visual.Signals::class.java,
        )

    /** Every Regex in [owner]'s fields, including regexes inside lists of rules/terms (one level). */
    private fun regexesOf(owner: Any): List<Pair<String, Regex>> {
        val type = owner as? Class<*> ?: owner.javaClass
        val target = if (owner is Class<*>) null else owner
        return type.declaredFields.flatMap { f ->
            f.isAccessible = true
            val value = runCatching { f.get(target) }.getOrNull()
            val name = type.simpleName + "." + f.name
            when (value) {
                is Regex -> listOf(name to value)
                is Collection<*> ->
                    value.withIndex().flatMap { (i, item) ->
                        when (item) {
                            is Regex -> listOf("$name[$i]" to item)
                            null -> emptyList()
                            else -> item.javaClass.declaredFields.filter { it.type == Regex::class.java }.map { g -> g.isAccessible = true; "$name[$i].${g.name}" to (g.get(item) as Regex) }
                        }
                    }
                else -> emptyList()
            }
        }
    }

    private val phrases =
        listOf(
            "намалюй кота астронавта", "створи мені логотип", "Розкажи, як зробити логотип", "що таке селфі?", "зроби", "зроби його",
            "ще одне", "з іншого ракурсу", "таке саме", "тепер ввечері", "зроби фон трохи світлішим, більше нічого не змінюй", "прибери це",
            "покажи фото", "скинь селфі", "покажи себе", "покажи як ти п'єш каву", "зроби RAW фото", "фото raw дівчина та сама",
            "створи логотип для мого магазину", "тепер ти вже вдома на дивані", "зроби три варіанти логотипу", "draw a cat astronaut",
            "How to draw a cat?", "Tell me about coffee", "привіт, як справи?", "зміни тільки светр на білий", "Мене звати Character 8", "лого",
            "екологія", "фотосинтез пояснити", "Send me a selfie please", "show me yourself", "а тепер без тексту",
            "зроби фото у білій майці і шортах на кухні вранці, з чашкою, по пояс", "те саме, але в білій майці замість светра", "покажи своє фото",
            "зроби так", "те саме, але на кухні замість дивана", "візьми лише обличчя", "одяг як на фото", "обличчя як на фото, це я",
            "доросла жінка в майці, сексуально", "дівчина в майці, сексуально", "Character 7, 27 років", "їй 15 років", "фото для компанії", "школяр у формі",
            "tasteful non-explicit styling", "Adult woman in a fitted tank top, sexy", "red t-shirt", "tired, in a sweater", "паркет на підлозі",
            "гаряче фото на пляжі", "реалістично, без фільтрів", "Your request was rejected by the safety system", "content_policy_violation",
        )

    @Test
    fun dump() {
        val out = StringBuilder()
        val all = owners.flatMap { regexesOf(it) }
        org.junit.Assert.assertTrue("new rule holders are dumped", all.any { it.first.startsWith("PromptAdapter.rules") } && all.any { it.first.startsWith("ExplicitAttributes.terms") } && all.any { it.first.startsWith("Signals.") })
        all.forEach { (owner, regex) ->
            phrases.forEach { p ->
                out.append(JSONObject().put("owner", owner).put("pattern", regex.pattern).put("text", p).put("match", regex.containsMatchIn(p)).toString()).append('\n')
            }
        }
        File("build/regex-dump.jsonl").apply { parentFile.mkdirs() }.writeText(out.toString())
    }

    /**
     * Android's ICU regex accepts only the inline flags i, m, s, x, d, u, w. `(?U)` compiles on the
     * JVM (so Robolectric tests pass) but throws at class init on a device — the cause of the
     * "app closes when I send a message" crash in 0.9.0-dev.2. Guard every source file.
     */
    @Test
    fun onlyAndroidCompatibleInlineFlags() {
        val flag = Regex("""\(\?([A-Za-z-]+)[):]""")
        val offenders =
            File("src/main/java").walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
                f.readLines().withIndex().filterNot { it.value.trimStart().startsWith("*") || it.value.trimStart().startsWith("//") }.flatMap { (n, line) ->
                    flag.findAll(line).map { it.groupValues[1] }.filter { flags -> flags.any { it !in "imsxduw-" } }.map { "${f.name}:${n + 1} (?$it)" }
                }
            }.toList()
        org.junit.Assert.assertTrue("ICU-incompatible regex flags: $offenders", offenders.isEmpty())
        val options = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.filter { it.readText().contains("Pattern.UNICODE_CHARACTER_CLASS") }.toList()
        org.junit.Assert.assertTrue("UNICODE_CHARACTER_CLASS is not supported on Android: $options", options.isEmpty())
    }
}
