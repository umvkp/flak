package dev.flak.ai.spec

import dev.flak.ai.domain.estimateTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * INV-P01..P03 (STAGE2_TEST_PLAN_2026-12-11 § 3, RFC § 5.2): the character prompt for six fixture characters — a woman and a man,
 * simple and with an own long style, a long history, adult words, a user with no name or with her name.
 */
class PromptBuilderInvariantsTest {
    private val builder = PromptBuilders.current()
    private val engine = StateEngines.current()
    private val evening = LocalDateTime.of(2026, 12, 11, 20, 15).atZone(ZoneId.of("Europe/Kyiv")).toInstant().toEpochMilli()

    private fun history(her: String, n: Int) = (0 until n).map { i ->
        HistoryLine(Speaker(if (i % 2 == 0) "Олег" else her, isUser = i % 2 == 0), if (i % 2 == 0) "Як пройшов день? Що їла?" else "Та нормально, на роботі завал, їла салат")
    }

    private val fixtures: List<PromptInput> = listOf(
        PromptInput("Даша", "Олег", "Ukrainian", "Даша, 23, Київ, дизайнерка. Любить каву й собак.", state = engine.start(evening),
            history = history("Даша", 6), latest = "Привіт, ти вдома?"),
        PromptInput("Даша", "Олег", "Ukrainian", "Даша, 23. " + "Розповідає довго, з подробицями й відступами. ".repeat(40),
            ownStyle = "Пише довгими повідомленнями на 5–8 речень, з дужками й трьома крапками.", state = engine.start(evening),
            history = history("Даша", 10), latest = "Розкажи, як пройшла зустріч"),
        PromptInput("Андрій", "Оля", "Ukrainian", "Андрій, 27, інженер. Спокійний, з гумором.", state = engine.start(evening),
            history = (0 until 6).map { HistoryLine(Speaker(if (it % 2 == 0) "Оля" else "Андрій", it % 2 == 0), "рядок $it") }, latest = "Ти де?"),
        PromptInput("Mia", "Tom", "English", "Mia, 25, nurse in Leeds.", adultWords = true, photoTool = true,
            state = engine.start(evening).copy(arousal = 0.5, phase = Phase.INTIMATE),
            memories = (1..400).map { "Tom told her about his trip number $it to the sea with friends" },
            history = (0 until 200).map { HistoryLine(Speaker(if (it % 2 == 0) "Tom" else "Mia", it % 2 == 0), "line $it of a long evening") },
            latest = "Come here"),
        PromptInput("Даша", "", "Ukrainian", "Даша, 23.", state = engine.start(evening), history = history("Даша", 4), latest = "Привіт"),
        PromptInput("Даша", "даша", "Ukrainian", "Даша, 23.", photoTool = true, state = engine.start(evening), history = history("Даша", 4), latest = "Привіт"),
    )

    @Test fun invP01_theRuleStateAndTailLayersStayWithinTheirBudgets() {
        for (input in fixtures) {
            val p = builder.build(input)
            val who = "${input.characterName}/${input.userName}"
            assertTrue("$who: rules ${estimateTokens(p.rules)} tokens", estimateTokens(p.rules) <= builder.budgets.rulesTokens)
            assertTrue("$who: state ${estimateTokens(p.state)} tokens", estimateTokens(p.state) <= builder.budgets.stateTokens)
            assertTrue("$who: tail ${estimateTokens(p.tail)} tokens", estimateTokens(p.tail) <= builder.budgets.tailTokens)
            assertTrue("$who: her own text is never cut", p.text.contains(input.identity) && p.text.contains(input.ownStyle))
            if (input.ownStyle.isNotBlank()) assertTrue(p.ruleIds.contains("LENGTH_OWN"))
        }
    }

    @Test fun invP02_everyRuleOnceAndNoConflictingPair() {
        val ids = RuleRegistry.rules.map { it.id }
        assertEquals("rule IDs are unique", ids.size, ids.toSet().size)
        for (rule in RuleRegistry.rules) for (other in rule.conflictsWith) {
            assertTrue("${rule.id} conflicts with unknown $other", other in ids)
            assertTrue("${rule.id} ↔ $other is declared both ways", rule.id in RuleRegistry.byId(other).conflictsWith)
        }
        for (input in fixtures) {
            val p = builder.build(input)
            for (rule in RuleRegistry.rules) {
                val times = Regex(Regex.escape(rule.text)).findAll(p.text).count()
                assertTrue("${rule.id} appears $times times", times == if (rule.id in p.ruleIds) 1 else 0)
            }
            for (a in p.ruleIds) for (b in p.ruleIds) assertFalse("$a and $b travel together", b in RuleRegistry.byId(a).conflictsWith)
            assertFalse("PC-01: «match the heat» never travels with the state's pace", "MATCH_HEAT" in p.ruleIds)
            assertEquals("PC-04: one length rule", 1, p.ruleIds.count { it.startsWith("LENGTH_") })
            assertEquals("PC-07: photo rules only with the photo tool", input.photoTool, "PHOTO_TOOL" in p.ruleIds)
        }
    }

    @Test fun invP03_everyHistoryLineHasOneUnambiguousAuthor() {
        for (input in fixtures) {
            val p = builder.build(input)
            val labels = Regex("«([^»]+):»").findAll(p.legend).map { it.groupValues[1] }.toList()
            assertEquals("${input.characterName}: legend names two speakers: ${p.legend}", 2, labels.size)
            val (her, user) = labels
            assertFalse("the two speakers share a label: $her", her.equals(user, ignoreCase = true))
            val lines = input.history + HistoryLine(Speaker(input.userName, true), input.latest)
            assertEquals(lines.size, p.history.size)
            for ((line, rendered) in lines.zip(p.history)) {
                val expected = if (line.speaker.isUser) user else her
                assertTrue("«$rendered» should be by $expected", rendered.startsWith("$expected: "))
                assertFalse("«$rendered» is also by the other one", rendered.startsWith((if (line.speaker.isUser) her else user) + ": "))
            }
            for (word in listOf("User:", "Assistant:", "Користувач:", "Пользователь:")) assertFalse("«$word» in the prompt", p.text.contains(word))
        }
    }
}
