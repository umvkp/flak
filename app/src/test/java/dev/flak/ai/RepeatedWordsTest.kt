package dev.flak.ai

import dev.flak.ai.domain.character.RepeatedWords
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REP-01 (the user, 2026-10-20: «шаблонних фраз не має бути. тільки ті патерни які притаманні якомусь персонажу по характеру»).
 * Ksyusha's own lines of that morning: coffee in five of six replies and «😌» in three, while the user talked about love; her
 * saved instructions give her «йой», «блін» and their emoji.
 */
class RepeatedWordsTest {
    private val ksyusha = listOf(
        "Блін, ти б хоч попередив 🫠 Я ж на кухні стояла з кавою в руці",
        "Ну добре, встала. Тільки кава вже холодна, і ти через неї точно на роботу запізнишся",
        "Що, мій? 😌 Ти мене покликав — я тут. Стою на кухні, в твоїй футболці, з холодною кавою",
        "Йой, а ти правий. Я як заведена — Марина, кава, «я дуюсь». Мені самій уже нудно це читати.",
        "І ти мій. Один-єдиний, і ніякі Юлі з Маринами тут нічого не змінять 😌 Все, біжу прибирати",
        "Та нормальний, чесно. Прибираю потроху, музику ввімкнула, кава вже друга 😌",
    )
    private val own = "Будь щирою, емоційною, використовуй розмовні вставки («ало», «йой», «блін», «карочє») та доречні сучасні емодзі (типу 💀, 😭, ✨, 🥺, ❤️)"
    private val user = listOf("Зай який настрій маєш", "Ти моя єдина любов", "Звісно зайчик прийду. Люблю тебе")

    @Test fun herOwnWordsThatKeepComingBackAreNamed() {
        val found = RepeatedWords.find(ksyusha, own, user)
        assertTrue("coffee in any of its forms: $found", found.any { it.startsWith("кав") })
        assertTrue("the emoji she ends on: $found", "😌" in found)
        assertTrue("what is hers by her character stays hers: $found", found.none { it.startsWith("блін") || it.startsWith("йой") })
        assertTrue("a name is who they talk about: $found", found.none { it.startsWith("марин") })
        val note = RepeatedWords.note(ksyusha, own, user)!!
        assertTrue(note, note.startsWith("Came back in several of your latest replies, though not part of how you are written: "))
    }

    @Test fun theUsersTopicAndHerWrittenMannerAreNeverHerHabit() {
        val found = RepeatedWords.find(ksyusha, own, user + "Ти каву вже допила?")
        assertTrue("the user talks about coffee now: $found", found.none { it.startsWith("кав") })
        val hers = RepeatedWords.find(ksyusha.map { "$it 😭" }, own, user)
        assertTrue("an emoji her instructions give her: $hers", "😭" !in hers)
    }

    @Test fun anOpeningInterjectionCountsInAnyLength() {
        val replies = listOf("Мм, ну давай", "Ммм, я тут", "Мммм, а ти як", "Ну добре")
        assertTrue(RepeatedWords.find(replies, "", emptyList()).any { it.startsWith("Мм") })
        assertTrue("unless it is hers", RepeatedWords.find(replies, "часто починає з «Мм»", emptyList()).none { it.startsWith("Мм") })
    }

    @Test fun nothingIsSaidWhenNothingCameBack() {
        assertNull(RepeatedWords.note(ksyusha.take(2), own, user))
        assertNull(RepeatedWords.note(listOf("Привіт, як ти?", "Сьогодні був дощ", "Йду гуляти з подругою"), own, user))
    }
}
