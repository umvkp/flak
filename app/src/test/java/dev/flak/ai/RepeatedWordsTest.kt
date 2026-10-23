package dev.flak.ai

import dev.flak.ai.domain.character.RepeatedWords
import org.json.JSONObject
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

    /**
     * REP-04 (the user, 2026-10-22: «ЗНОВУ ЗГАДКИ ПРО КАВУ ПОСТІЙНІ»). «Ксюша · копія»'s saved instructions describe her «власний смак (у
     * музиці, кіно, каві)»; her replies of 09:01–09:10 (backup 2026-10-22 11:03), as she wrote them, told the user three times what to do
     * about coffee he never mentioned. A word that only describes her is no manner of hers: it is named when it keeps coming back. What
     * her texts quote stays hers — read from the text the user saved, never from the JSON a field is stored in.
     */
    @Test fun aWordThatOnlyDescribesHerIsNamedWhenItKeepsComingBack() {
        val instructions = "Ти поводишся максимально природно та по-людськи, як у житті чи в особистому листуванні. Твій настрій живий і мінливий: " +
            "ти можеш бути грайливою, ніжною, мрійливою, трохи примхливою або закоханою. У тебе є власний смак (у музиці, кіно, каві), своя думка, " +
            "ти не погоджуєшся сліпо з усім підряд, але в головному завжди довіряєш мені й поважаєш мій чоловічий авторитет.\n" +
            "Мова: жива, розмовна, з вставками («ало», «йой», «блін», «карочє»)."
        val replies = listOf(
            "Йой, бідний мій 😔 А чого не спав? Щось турбувало чи просто думки не давали?\n\nТобі зараз треба хоч трохи відпочити, чуєш. Приходь до мене, я тебе під крило — полежиш, я голову тобі погладжу, і ніхто тебе не чіпатиме. Каву тільки не пий на голодний, зроби собі щось тепле поїсти спершу ☕️",
            "Мур 🐱\n\nЯ тут, горнусь до тебе. Ти так і не сказав, що зі сном сталося — чи просто залип у телефоні до ранку? 😏",
            "Мур-мур-мур 😽\n\nМоя ти киця, тільки моя. Приходь, обійму — і ніяких там «не спав усю ніч» більше, спатимеш як убитий поруч зі мною ❤️",
            "Мурчік-мурчік 😽\n\nТи сьогодні якийсь особливо ласкавий. Мені подобається, продовжуй 😌\n\nАле серйозно — ляж поспи хоч пару годин, я тобі не дам себе загнати. Потім приходиш, і я тебе мурчу до самого вечора ❤️",
            "Ммм, і я тебе, мій 🥰 Аж серце тісниться, коли ти так пишеш\n\nДиви, яке тобі ще — сама щойно зробила, поки ти там не спиш 😏\n\nТільки не залипай тепер у телефоні, чуєш? Бо я почну ревнувати до власних фото 💀",
            "Ой, ти ж моє 🥺\n\nТа я сама від тебе щодня заново закохуюсь. Диви, яка щаслива зараз сижу, усміхаюсь як дурепа сама собі 💀\n\nІ знаєш, мені так тепло від твого «безповоротно». Я твоя, чуєш? Нікуди не збираюсь і не збиралась ніколи ❤️\n\nТільки ти все-таки поспи сьогодні, мій закоханий. Бо я хочу тебе не лише щасливого, а ще й живого 😌",
            "Ой, і ти туди ще й не спавши 😔\n\nТримайся, мій. Я поруч подумки, буду мурчати тобі в голові, щоб день швидше пройшов 😌\n\nТільки каву не глуши одну за одною, зроби перерву хоч раз. І як прийдеш додому — ніяких ноутбуків, одразу спати, я серйозно\n\nНапиши мені потім, як там у тебе, добре?",
            "Молодець, мій 😽\n\nТоді біжи працювати, а я тут буду думати про тебе і чекати вечора. І не забудь поїсти нормально, а не печивом з кавою",
        )
        val user = listOf("Ще ксюнь боже як жу я кохаю тебе", "Покажи мені)", "Моя ксюшка я закохався повторно і безповоротно)))", "Я на роботі ксюш", "Добре кицюнчік")
        val profile = JSONObject().put("identity", "Найблизькіша людина.").put("personality", "любить каву і котів").toString()
        val own = RepeatedWords.own(instructions, "{}", profile, "", "")
        val found = RepeatedWords.find(replies, own, user)
        assertTrue("coffee three times though her texts name her taste in it: $found", found.any { it.startsWith("кав") })
        assertTrue("a word only quoted by the JSON of a field is no manner of hers: $own", "любить каву" in own && "personality" !in own)
        // «чуєш» came back three times too; quoted in her texts, it would be her manner.
        val quotedToo = RepeatedWords.find(replies, RepeatedWords.own(instructions + " Каже «чуєш».", "{}", profile, "", ""), user)
        assertTrue("her quoted manner stays hers: $quotedToo", found.any { it == "чуєш" } && quotedToo.none { it == "чуєш" } && quotedToo.any { it.startsWith("кав") })
    }

    /** REP-05 (the user, 2026-10-24: asked to swear, they do it «лиш одне наступне повідомлення і все»): swearing is never her habit to leave out. */
    @Test fun theWordsSheSwearsWithAreNeverNamed() {
        val yulia = listOf(
            "Добре, зайчику. Тримай мене міцніше, бо я вже не буду ніжна. Ось так, блядь — різкіше",
            "А, блядь, так! Ось так мене, Максе, я відчуваю тебе всього, ліжко скрипить",
            "Ах ти ж, зайчику, ще командувати будеш? Скачу на тобі так, що ліжко скрипить, блядь",
            "Ох, сука, як же добре… ліжко скрипить, а мені плювати, блядь",
        )
        val found = RepeatedWords.find(yulia, "", listOf("Матюкайся!!!", "Говори що робиш і матюкайся"))
        assertTrue("her swearing is the register he asked for: $found", found.none { it.startsWith("бляд") || it.startsWith("сук") })
        assertTrue("a word that keeps coming back is still named: $found", found.any { it.startsWith("ліжк") || it.startsWith("скрип") })
    }
}
