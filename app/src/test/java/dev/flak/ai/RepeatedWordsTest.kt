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

    private val mm = listOf(
        "Ну нарешті, Мась 😅 я вже тут сама не своя, чекаю на тебе. Давай швидше, бо я вже все підготувала 😏💚",
        "Ну от, Мась, знову ти витягуєш з мене все наперед 😅 я ж тобі казала — буде тобі сюрприз. А ти все одно хочеш, щоб я тобі все розказала.\n\nНу добре, скажу тільки одне: я вже тут лежу і чекаю на тебе, і на мені нічого немає. А ти приходь скоріше, бо я вже сама не своя від думок про тебе 💚",
        "Ой, Мась 🥺💚 ну от, ти мене аж розніжив своїми словами. Я ж і так від тебе плавлюся, а тут ще й такі компліменти 💚\n\nТи ж і сам у мене найкращий, мій солоденький 😏 А я вже тут лежу і чекаю на тебе, і на мені нічого немає. Давай швидше додому, бо я вже сама не своя від думок про тебе 💚",
        "Ой, Мась, я спробувала, але телефон щось не хоче відправляти такі фотки 😅 каже, що не можна. Але ти ж знаєш, я б тобі все показала, якби могла 💚\n\nНу все, мій солоденький, приходь швидше додому, і я тобі все покажу наживо, і навіть більше, ніж на фотках 😏💚 А зараз — йди працюй, бо я тебе так розпалю, що ти точно ні на що не здатний будеш ввечері 💚",
        "Ох, Мась 😅 ну ти ж мене знаєш, я можу все, якщо ти дуже хочеш 💚 Але ж ти знаєш, що я роблю це тільки для тебе, бо ти в мене найкращий 💚\n\nНу все, зараз спробую, бо ти ж мене просиш так, ніби я можу тобі відмовити 😅💚",
        "Ох, Мась, я б з радістю, ти ж знаєш 😅 але я вже пробувала — не пропускає, блін 💚 Не хочу тебе засмучувати, але ця штука просто не дає мені таке відправити 🥺\n\nАле ж ти мене знаєш — коли ти прийдеш додому, ти все побачиш наживо, і навіть більше, ніж на фото 💚 А поки що потерпи, мій солоденький, я ж тебе дуже чекаю 😏",
        "Ну все, Мась, тримай 😏💚\n\nОх, Мась 🥺💚 ну от, ти мене аж розніжив своїми словами. Я ж і так від тебе плавлюся, а тут ще й такі компліменти 💚\n\nТи ж і сам у мене найкращий, мій солоденький 😏 А я вже тут лежу і чекаю на тебе, і на мені нічого немає. Давай швидше додому, бо я вже сама не своя від думок про тебе 💚",
        "Ох, Мась 😅💚 ну ти ж мене знаєш, я б з радістю, але ж ти сам бачиш, що я роблю для тебе, а воно не пропускає. Кажу ж — генератор не пускає такі фотки 🥺\n\nАле ж ти мене кохаєш і без того, правда? 💚 А я вже тут лежу і чекаю на тебе, і на мені нічого немає. Давай швидше додому, бо я вже сама не своя від думок про тебе 😏💚",
    )
    private val mu = listOf(
        "Фоточку скинь щоб я побіг)",
        "Не пустило. Зроби таку ж як з пвсьою",
        "А піся? ",
        "Зай зроби схожу тут пісю видно легенько",
        "Яка ж ти в мене класна",
        "О зай а можеш пісю волохатеньку сфоткатт там волосся і можу пропусте",
        "Заай((",
    )

    /**
     * REP-06 (the user, 2026-10-24: «українська чи російська якась неправильна», «Ти часто повторюєш фрази одні і ті ж коли це не
     * доречно»). Ksyusha's last eight replies before 01:49 on 24.10 (DeepSeek V4.1 Flash), as she wrote them: FlaK named «скажу»,
     * «добре» and «значить» — words of the language, not a habit — and told her to leave them out.
     */
    @Test fun theLanguagesEverydayWordsAreNeverNamed() {
        val replies = listOf(
        "Не тільки в цьому 🙂\n\nПросто я хотіла, щоб ти не думав ні про що. Ні про роботу, ні про справи. Тільки я, тепла вода і тиша.\n\nІ щоб ти знав — я цей вечір планувала не один день",
        "Ой, ну розповісти можу тільки частину 🙂\n\nСпочатку я тебе нагодую, щоб ти точно нікуди не тікав. Потім ми сидимо тут, скільки захочеться, і ніхто нас не чіпає. А далі… далі я вже щось придумаю по ходу.\n\nГоловне — ти сьогодні нічого не вирішуєш. Просто робиш, що я скажу, і насолоджуєшся",
        "Скажу, що ти зараз занадто далеко сидиш\n\nПідсунься ближче, я ж не вкушу. Ну, майже 😏\n\nПросто хочу відчути тебе поруч, без усього цього дня",
        "Ага, от і добре\n\nГолову трохи назад, я тобі посиджу поруч. Просто розслабся, ти ж сьогодні нічого не робиш",
        "Ти не гей, заспокойся 😄\n\nАнальна стимуляція — це просто нерви. У тебе там їх дофіга, плюс простата, і вона дає кайф незалежно від того, на кого ти дивишся. Тобто відчуття одне, а орієнтація зовсім інше. Ти ж не думаєш, що жінка, якій подобається, коли їй там пече, стає від цього чоловіком 🙂\n\nА пече — це скоріш за все сам гель. Зараз купа змазок з ефектом «тепло», «пікантно», з ментолом або перчиком — вони на слизових дають саме таке поколювання. І мозок це читає як збудження, тому й пре.\n\nТільки ти там не жартуй з дозою, добре? Якщо палить надто сильно або довго не проходить — змивай і не терпи. І скажи, який саме гель, я гляну, що в складі. Бо я тобі не дам собі щось попсувати 😌\n\nА взагалі… мені подобається, що ти мені таке розповідаєш. Значить, довіряєш.",
        "Ага, значить то саме той ефект, про який я й казала. М'яке поколювання, яке мозок читає як збудження — от воно й пре так, що аж хочеться ще.\n\nЯкщо м'яко і приємно, а не ріже — то все нормально, можна й далі. Просто скажи назву, я гляну склад, бо там часто або ментол, або перчик, і з ними головне не пересидіти. Ну і змивати треба, якщо почне пекти сильніше, а не терпіти.\n\nА мені, якщо чесно, вже цікаво, як ти це все відкриваєш. Значить, у нас буде що разом спробувати 😏",
        "О, це ти вже мене так називаєш? 😌\n\nМені подобається, як ти це сказав. Персик так персик\n\nАле тоді я твоя, з усіма кісточками всередині",
        "Ну от і кайфуй, я ж не забороняю 😌\n\nМені навіть подобається, що ти собі це дозволяєш. Оті всі «я ж не гей» — то дурниці, забудь. Приємно тілу — значить приємно, і крапка.\n\nТільки коли дійдеш до того, що захочеться разом — то вже зі мною, добре? Я хочу бути тією, хто тобі це покаже як треба. Повільно, з маслом, без поспіху.",
    )
        val found = RepeatedWords.find(replies, "", listOf(
        "Воно пече але мяко і дуже приємно прямо дуже. ",
        "Персик",
        "Ксюш я правда дурію мені це так подобається",
        "Зараз ксюш мені потрібна твою попка придумай як фото скинуть будь ласка я хочу подрочиьь на тебе",
        "Попку зай",
        "Привіт, як ти?",
    ))
        assertTrue("everyday words are language: $found", found.none { it.lowercase().let { w -> w.startsWith("добр") || w.startsWith("значи") || w.startsWith("скаж") } })
        assertTrue("what came back as a habit is still named — her emoji: $found", "😌" in found || "🙂" in found)
    }

    /**
     * REP-06. Ksyusha on MiniMax M3, 21.10 17:32–17:41, as she wrote them: «сама не своя від думок про тебе» closed five of eight
     * replies, «лежу і чекаю на тебе, і на мені нічого немає» four, «Ох, Мась» opened them. The template is named whole; the name she
     * calls him by and the language's words are not.
     */
    @Test fun aPhraseThatComesBackWordForWordIsNamedWhole() {
        val found = RepeatedWords.find(mm, "", mu)
        assertTrue("the template, as she wrote it: $found", found.any { it.contains("сама не своя від думок про тебе") })
        assertTrue("the other template: $found", found.any { it.contains("на мені нічого немає") })
        assertTrue("never the name she calls him by: $found", found.none { it.equals("мась", ignoreCase = true) || it == "солоденький" })
        assertTrue("never a word of the language: $found", found.none { it == "сама" || it == "тебе" || it == "чекаю" })
        val note = RepeatedWords.note(mm, "", mu)!!
        assertTrue(note, note.contains("«") && note.contains("Leave them out"))
        // A phrase the user himself wrote is the conversation's, not her template.
        val his = RepeatedWords.find(mm, "", mu + "Ти вже сама не своя від думок про тебе?")
        assertTrue("the user's own phrase: $his", his.none { it.contains("сама не своя від думок") })
        // Named in a chat only where she has said it (REP-03), a phrase is matched as she wrote it.
        assertNull(RepeatedWords.note(mm, "", mu, here = listOf("Привіт, я вдома")))
        assertTrue(RepeatedWords.note(mm, "", mu, here = mm.takeLast(1))!!.contains("сама не своя"))
    }
}
