package dev.flak.ai

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The FlaK 4.0 localization audit (docs/LOCALIZATION_AUDIT_4_0.md) as checks on the resources and
 * sources: English, Ukrainian and Russian carry the same keys, placeholders and plural forms; no
 * Russian letters in Ukrainian or Ukrainian letters in Russian; the Ukrainian apostrophe is ’; no
 * dead keys; no user-visible Cyrillic literal in the UI code.
 */
class LocalizationResourcesTest {
    private val res = File("src/main/res")
    private val src = File("src/main/java/dev/flak/ai")

    /** name → text (plurals as name#quantity), every values*.xml file of one language. */
    private fun load(dir: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        File(res, dir).listFiles { f -> f.name.endsWith(".xml") }!!.sorted().forEach { file ->
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.documentElement.childNodes
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? Element ?: continue
                val name = el.getAttribute("name")
                when (el.tagName) {
                    "string" -> {
                        if (el.getAttribute("translatable") == "false") continue
                        assertTrue("$dir: duplicate key $name", out.put(name, el.textContent) == null)
                    }
                    "plurals" -> {
                        val items = el.getElementsByTagName("item")
                        for (j in 0 until items.length) {
                            val item = items.item(j) as Element
                            out["$name#${item.getAttribute("quantity")}"] = item.textContent
                        }
                    }
                }
            }
        }
        return out
    }

    private val en by lazy { load("values") }
    private val uk by lazy { load("values-uk") }
    private val ru by lazy { load("values-ru") }
    private fun names(m: Map<String, String>) = m.keys.map { it.substringBefore('#') }.toSet()

    private val placeholder = Regex("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[sdfxXc]")
    private fun placeholders(text: String) = placeholder.findAll(text.replace("%%", "")).map { it.value }.sorted().toList()

    @Test fun everyLanguageHasTheSameKeys() {
        assertEquals("Ukrainian keys", names(en), names(uk))
        assertEquals("Russian keys", names(en), names(ru))
    }

    @Test fun placeholdersMatchTheEnglishText() {
        val wrong = en.filterKeys { '#' !in it }.flatMap { (k, v) ->
            listOf("uk" to uk, "ru" to ru).mapNotNull { (lang, other) ->
                other[k]?.takeIf { placeholders(it) != placeholders(v) }?.let { "$lang/$k: ${placeholders(v)} ≠ ${placeholders(it)}" }
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun pluralsHaveEveryFormTheLanguageNeeds() {
        val plurals = en.keys.filter { '#' in it }.map { it.substringBefore('#') }.toSet()
        val missing = plurals.flatMap { p ->
            listOf("uk" to uk, "ru" to ru).flatMap { (lang, m) -> listOf("one", "few", "many", "other").filter { "$p#$it" !in m }.map { "$lang/$p#$it" } } +
                listOf("one", "other").filter { "$p#$it" !in en }.map { "en/$p#$it" }
        }
        assertTrue(missing.joinToString(), missing.isEmpty())
    }

    @Test fun noRussianLettersInUkrainianAndNoUkrainianLettersInRussian() {
        // The language picker names each language in itself.
        val names = setOf("setting_language_uk", "settings_language_uk")
        val inUk = uk.filterValues { Regex("[ыэёъЫЭЁЪ]").containsMatchIn(it) }.keys
        val inRu = ru.filter { (k, v) -> k !in names && Regex("[іїєґІЇЄҐ]").containsMatchIn(v) }.keys
        assertTrue("Russian letters in Ukrainian: $inUk", inUk.isEmpty())
        assertTrue("Ukrainian letters in Russian: $inRu", inRu.isEmpty())
    }

    @Test fun ukrainianUsesTheTypographicApostropheAndProjectSpelling() {
        val straight = uk.filterValues { Regex("[А-Яа-яІіЇїЄєҐґ]'[А-Яа-яІіЇїЄєҐґ]").containsMatchIn(it) }.keys
        assertTrue("use ’ in Ukrainian words: $straight", straight.isEmpty())
        val proekt = uk.filterValues { Regex("[Пп]роект").containsMatchIn(it) }.keys
        assertTrue("«проєкт» in Ukrainian: $proekt", proekt.isEmpty())
    }

    @Test fun onlyNamesAndTermsStayInEnglish() {
        // Product names, model parameters and identifiers that every interface language keeps as they are.
        val kept = setOf(
            "setting_language_en", "settings_language_en", "tools_deep_research", "chat_mode_research", "shell_deep_research", "research_deep_research", "usage_scope_research",
            "connectors_google_title", "connectors_service_drive", "connectors_service_docs", "connectors_service_sheets",
            "connectors_picker_drive_title", "connectors_picker_docs_title", "connectors_picker_sheets_title", "settings_section_connectors_subtitle",
            "shell_flak", "components_flak", "settings_top_p", "agent_top_p", "settings_provider_anthropic_messages",
            "image_cfg_scale", "image_sampler", "image_scheduler", "image_controlnet", "image_lora", "image_embedding", "image_vae",
            "image_clip_skip", "image_tiling", "image_hires_fix",
            // VEN-02: the user named the mark's text «🔓 Uncensored» (2026-11-14); its meaning is translated (model_badge_uncensored_hint).
            "model_badge_uncensored", "model_filter_uncensored",
        )
        val same = en.filter { (k, v) -> '#' !in k && k !in kept && Regex("[A-Za-z]{3,}").containsMatchIn(v) && (uk[k] == v || ru[k] == v) }.keys
        assertTrue("untranslated: $same", same.isEmpty())
    }

    @Test fun everyKeyIsUsed() {
        val code = src.walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        val xml = File("src/main").walk().filter { it.extension == "xml" && !it.path.contains("/values") }.joinToString("\n") { it.readText() }
        val used = Regex("R\\.(?:string|plurals)\\.(\\w+)").findAll(code).map { it.groupValues[1] }.toSet() +
            Regex("@(?:string|plurals)/(\\w+)").findAll(xml).map { it.groupValues[1] }.toSet()
        val unused = names(en) - used
        assertTrue("unused keys (remove them in every language): $unused", unused.isEmpty())
    }

    @Test fun theUiCodeHasNoCyrillicLiterals() {
        // Command words the user types are input, not interface text.
        val allowed = setOf("\"/очистити\"")
        val literal = Regex("\"(?:[^\"\\\\\\n]|\\\\.)*\"")
        val found = File(src, "ui").walk().filter { it.extension == "kt" }.flatMap { file ->
            file.readLines().withIndex().flatMap { (i, line) ->
                val code = line.trim()
                if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) emptyList()
                else literal.findAll(line).map { it.value }.filter { Regex("[А-Яа-яІіЇїЄєҐґ]").containsMatchIn(it) && it !in allowed }
                    .map { "${file.relativeTo(src)}:${i + 1}: $it" }.toList()
            }
        }.toList()
        assertTrue(found.joinToString("\n"), found.isEmpty())
    }
}
