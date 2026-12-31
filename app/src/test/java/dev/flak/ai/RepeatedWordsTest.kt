package dev.flak.ai

import dev.flak.ai.domain.character.RepeatedWords
import org.json.JSONObject
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * REP-01 (the user, 2026-10-20: «шаблонних фраз не має бути. тільки ті патерни які притаманні якомусь персонажу по характеру»).
 * Character 1's own lines of that morning: coffee in five of six replies and «😌» in three, while the user talked about love; her
 * saved instructions give her «йой», «блін» and their emoji.
 */
class RepeatedWordsTest {
    private val character1 = listOf(
        "Блін, ти б хоч попередив 🫠 Я ж на кухні стояла з кавою в руці",
        "Ну добре, встала. Тільки кава вже холодна, і ти через неї точно на роботу запізнишся",
        "Що, мій? 😌 Ти мене покликав — я тут. Стою на кухні, в твоїй футболці, з холодною кавою",
        "Йой, а ти правий. Я як заведена — Марина, кава, «я дуюсь». Мені самій уже нудно це читати.",
        "І ти мій. Один-єдиний, і ніякі Character 2 з Маринами тут нічого не змінять 😌 Все, біжу прибирати",
        "Та нормальний, чесно. Прибираю потроху, музику ввімкнула, кава вже друга 😌",
    )
    private val own = "Будь щирою, емоційною, використовуй розмовні вставки («ало», «йой», «блін», «карочє») та доречні сучасні емодзі (типу 💀, 😭, ✨, 🥺, ❤️)"
    private val user = listOf("Зай який настрій маєш", "Ти моя єдина любов", "Звісно зайчик прийду. Люблю тебе")

    @Test fun herOwnWordsThatKeepComingBackAreNamed() {
        val found = RepeatedWords.find(character1, own, user)
        assertTrue("coffee in any of its forms: $found", found.any { it.startsWith("кав") })
        assertTrue("the emoji she ends on: $found", "😌" in found)
        assertTrue("what is hers by her character stays hers: $found", found.none { it.startsWith("блін") || it.startsWith("йой") })
        assertTrue("a name is who they talk about: $found", found.none { it.startsWith("марин") })
        val note = RepeatedWords.note(character1, own, user)!!
        assertTrue(note, note.startsWith("Came back in several of your latest replies, though not part of how you are written: "))
    }

    @Test fun theUsersTopicAndHerWrittenMannerAreNeverHerHabit() {
        val found = RepeatedWords.find(character1, own, user + "Ти каву вже допила?")
        assertTrue("the user talks about coffee now: $found", found.none { it.startsWith("кав") })
        val hers = RepeatedWords.find(character1.map { "$it 😭" }, own, user)
        assertTrue("an emoji her instructions give her: $hers", "😭" !in hers)
    }

    @Test fun anOpeningInterjectionCountsInAnyLength() {
        val replies = listOf("Мм, ну давай", "Ммм, я тут", "Мммм, а ти як", "Ну добре")
        assertTrue(RepeatedWords.find(replies, "", emptyList()).any { it.startsWith("Мм") })
        assertTrue("unless it is hers", RepeatedWords.find(replies, "часто починає з «Мм»", emptyList()).none { it.startsWith("Мм") })
    }

    @Test fun nothingIsSaidWhenNothingCameBack() {
        assertNull(RepeatedWords.note(character1.take(2), own, user))
        assertNull(RepeatedWords.note(listOf("Привіт, як ти?", "Сьогодні був дощ", "Йду гуляти з подругою"), own, user))
    }

    /**
     * REP-04 (the user, 2026-10-22: «ЗНОВУ ЗГАДКИ ПРО КАВУ ПОСТІЙНІ»). «Character 1 · копія»'s saved instructions describe her «власний смак (у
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
        val user = listOf("Ще анюнь боже як жу я кохаю тебе", "Покажи мені)", "Моя анюшка я закохався повторно і безповоротно)))", "Я на роботі анюш", "Добре кицюнчік")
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
        val character2 = listOf(
            "Добре, зайчику. Тримай мене міцніше, бо я вже не буду ніжна. Ось так, блядь — різкіше",
            "А, блядь, так! Ось так мене, Олеге, я відчуваю тебе всього, ліжко скрипить",
            "Ах ти ж, зайчику, ще командувати будеш? Скачу на тобі так, що ліжко скрипить, блядь",
            "Ох, сука, як же добре… ліжко скрипить, а мені плювати, блядь",
        )
        val found = RepeatedWords.find(character2, "", listOf("Матюкайся!!!", "Говори що робиш і матюкайся"))
        assertTrue("her swearing is the register he asked for: $found", found.none { it.startsWith("бляд") || it.startsWith("сук") })
        assertTrue("a word that keeps coming back is still named: $found", found.any { it.startsWith("ліжк") || it.startsWith("скрип") })
        // The crude names of the play are swearing too (2026-11-20 20:10, the user's own «шльондра» named back to her as a habit).
        val scene = listOf(
            "Ах ти ж... шльондра, значить, га? Ну то лижи свою шльондру як слід, тримай мене міцніше.",
            "Ах ти ж... не відривайся, я вже тремчу, як твоя шльондра, тримай мене міцніше.",
            "Ох... я вся тремчу, як твоя шльондра, тримай мене міцніше.",
        )
        val named = RepeatedWords.find(scene, "", listOf("Кінчай"))
        assertTrue("«шльондра» is swearing, never her habit: $named", named.none { it.contains("шльондр") })
        assertTrue("what keeps coming back is still named: $named", named.any { it.contains("тримай мене міцніше") })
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
     * доречно»). Character 1's last eight replies before 01:49 on 24.10 (DeepSeek V4.1 Flash), as she wrote them: FlaK named «скажу»,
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
        "Анюш я правда дурію мені це так подобається",
        "Зараз анюш мені потрібна твою попка придумай як фото скинуть будь ласка я хочу подрочиьь на тебе",
        "Попку зай",
        "Привіт, як ти?",
    ))
        assertTrue("everyday words are language: $found", found.none { it.lowercase().let { w -> w.startsWith("добр") || w.startsWith("значи") || w.startsWith("скаж") } })
        assertTrue("what came back as a habit is still named — her emoji: $found", "😌" in found || "🙂" in found)
    }

    /**
     * REP-06. Character 1 on MiniMax M3, 21.10 17:32–17:41, as she wrote them: «сама не своя від думок про тебе» closed five of eight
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

    @Test fun negatedCorrectiveUserLinesDoNotWhitelistRepeatedPrepositionalPhrases() {
        val replies = listOf(
            "Лежу в ліжку в твоїй футболці і посміхаюсь",
            "Стою на кухні в твоїй футболці, готую сніданок",
            "Сиджу на дивані в твоїй футболці і чекаю",
        )
        val ukCorrective = listOf(
            "На фото ти без моєї футболки!",
            "Ти ж не в твоїй футболці зараз, на тобі немає футболки",
        )
        val foundUk = RepeatedWords.find(replies, "", ukCorrective)
        assertTrue("prepositional 3-word phrase must be caught despite negated user correction: $foundUk",
            foundUk.any { it.contains("в твоїй футболці", ignoreCase = true) })

        val enReplies = listOf(
            "I am standing in your shirt by the window.",
            "Still sitting in your shirt on the sofa.",
            "Walking around in your shirt right now.",
        )
        val enCorrective = listOf("You are without my shirt, you are not wearing a shirt.")
        val foundEn = RepeatedWords.find(enReplies, "", enCorrective)
        assertTrue("English negated line must not whitelist repeated garment: $foundEn",
            foundEn.any { it.contains("in your shirt", ignoreCase = true) || it.startsWith("shirt") })
    }

    @Test fun consecutivePetNameEmojiCadenceParagraphBreaksAndOpeningEchoAreFlagged() {
        val ownPet = "Завжди ніжна, звертається «мій любий»."
        val replies = listOf(
            "Добре — то й добре 😏\n\nЯ тут поруч, мій любий.",
            "Та ні, мій любий 😌\n\nМені просто тепло з тобою.",
            "Рано — то й рано 🙈\n\nТримайся там, мій любий.",
            "Ммм, мій любий ❤️\n\nВсе буде гаразд.",
        )
        val note = RepeatedWords.note(replies, ownPet, listOf("Привіт", "Як твій день?", "Що робиш?"))!!
        assertTrue("4-in-a-row pet name caught even when in own instructions: $note", note.contains("мій любий"))
        // REP-07: each tic is said as a fact of her replies, never an order («skip», «drop», «keep») a model can echo in its reply
        // (backup 2026-11-24 20:50: «ой, ні, без смайлика. Перепишу:»).
        assertFalse("no emoji-count nag that causes meta-leaks: $note", note.contains("Your last four replies all carried emoji"))
        assertTrue("short replies broken by \\n\\n caught: $note", note.contains("the same shape: two short paragraphs"))
        assertTrue("formulaic opening echo caught: $note", note.contains("mirroring"))
        assertTrue("silent-use instruction present: $note", note.contains("Apply silently without mentioning or commenting on this note."))
        listOf("skip emoji", "drop it", "keep a brief reply").forEach { assertFalse("no order «$it»: $note", note.contains(it)) }
    }

    /**
     * REP-07 (the user, 2026-11-24, of 83 replies in one chat: «особливо Одна причина по колу. «Після зміни» повторюється 7 разів:
     * втома після роботи стала відмовкою на все підряд. Однакові звороти. «чуєш?» 10 разів, «аж …» 17, «тільки не …» 11. Однакова
     * будова. 49 відповідей з 83 — це два абзаци за однією схемою»). Measured on that chat: «після зміни» was 3 in 8 on only 5 turns
     * but 3 in 12 on 11; «аж» and «тільки не» were never named (word length); the order «keep a brief reply in one natural flowing
     * message» ran on ~65 turns and the two paragraphs went on.
     */
    @Test fun aReasonThatKeepsComingBackIsNamed() {
        val replies = listOf(
            "Я після зміни геть варена, обійми мене.", "Ну от, і какао є.", "Йду в душ, зачекай.", "Руки після зміни гудуть, чесно.",
            "Сирники завтра, добре?", "Монстера знову сохне.", "Таксі вже під'їжджає.", "Ой, чайник закипів.",
            "Я після зміни як вичавлений лимон.", "Поцілуй мене в щоку.", "Сонце сідає красиво.", "Ти сьогодні мовчазний.",
        )
        val note = RepeatedWords.note(replies, "", listOf("Як ти?", "Що робиш?"))
        assertTrue("the same reason in 3 of her last 12 replies: $note", note != null && note.contains("після зміни"))
    }

    @Test fun shortTurnsSheKeepsUsingAreNamedOnlyWhenFrequent() {
        fun eight(vararg withIt: String) = withIt.toList() + List(8 - withIt.size) { i -> listOf("Сирники вже готові.", "Монстера сохне знову.", "Таксі приїхало.", "Какао холоне.", "Пледом накрилась.", "Музику слухаю.", "Сонце сідає.", "Чайник гуде.")[i] }
        val often = RepeatedWords.find(eight("Отак, чуєш, повільно.", "Аж тремчу вся.", "Тільки не поспішай, чуєш?", "Аж мурашки, тільки не зупиняйся.",
            "Чуєш, аж серце б'ється.", "Тільки не відходь, чуєш.", "Аж дух перехопило, тільки не мовчи."), "", listOf("Ще"))
        assertTrue("«чуєш» in 4 of 8: $often", often.any { it.equals("чуєш", true) })
        assertTrue("«аж» in 4 of 8, though short: $often", often.any { it.equals("аж", true) })
        assertTrue("«тільки не» in 4 of 8: $often", often.any { it.equals("тільки не", true) })
        val rare = RepeatedWords.find(
            listOf(
                "Отак, чуєш, повільно.",
                "Аж тремчу, чуєш?",
                "Аж серце, тільки не спи.",
                "Тільки не йди, добре.",
                "Добре.",
                "Добре, йду.",
                "Добре.",
                "Ну добре.",
            ),
            "",
            listOf("Ще"),
        )
        assertFalse("«чуєш» in 2 of 8 is no habit: $rare", rare.any { it.equals("чуєш", true) })
        assertFalse("«аж» in 2 of 8 is no habit: $rare", rare.any { it.equals("аж", true) })
        assertFalse("«тільки не» in 2 of 8 is no habit: $rare", rare.any { it.equals("тільки не", true) })
        assertFalse("«добре» in 5 of 8 is the language's own word (REP-06): $rare", rare.any { it.equals("добре", true) })
    }

    @Test fun everydayWordsAndClauseOpeningsAcrossLanguagesStayUnflagged() {
        val en = listOf(
            "When you come home, for me it is calm in this room.",
            "When you are here, and then we sit on the couch for dinner.",
            "She says it is warm, and then he smiles at her in the hall.",
            "When you talk like that, for me it is all good in my head.",
            "She laughs softly, and then we make tea on the stove for us.",
            "When you look at me, for her it is just fine by the door.",
            "It is late now, and then I rest on my bed without worry.",
            "All is quiet here, for me it is peaceful on this night.",
        )
        assertTrue("English 2-3 letter everyday words & clause openings must stay unflagged: ${RepeatedWords.find(en, "", emptyList())}",
            RepeatedWords.find(en, "", emptyList()).isEmpty())

        val uk = listOf(
            "Коли ти прийдеш, ти просто сідай тут біля вікна, мій світлий.",
            "А потім ми підемо в парк, якщо ти не втомився там на роботі.",
            "Ну добре, ти просто скажи мені все без зайвих слів, мій рідний.",
            "Коли ти поруч, я просто дивлюся на тебе й радію, що ми всі вдома.",
            "Якщо ти хочеш чаю, то я все вже приготувала для тебе тут, мій хороший.",
            "А потім буде вечір, і там ти побачиш усе від початку, без поспіху.",
            "Коли ти мовчиш, я просто знаю, що про це не варто казати всім.",
            "Якщо ти вже вдома, ну добре, розкажи мені про свій день тут.",
        )
        assertTrue("Ukrainian 2-3 letter function words & everyday clause openings must stay unflagged: ${RepeatedWords.find(uk, "", emptyList())}",
            RepeatedWords.find(uk, "", emptyList()).isEmpty())

        val ru = listOf(
            "Когда ты дома, ты просто садись тут рядом, мой хороший.",
            "А потом мы пойдём гулять, и там всё будет как надо, без спешки.",
            "Когда ты так говоришь, я просто улыбаюсь, и все мысли уходят.",
            "Ну ладно, ты просто расскажи мне всё от души, без всяких тайн.",
            "Когда ты рядом, мы тут сидим вдвоём, и для меня это важно.",
            "А потом станет тихо, и там ты поймёшь, что всё в порядке.",
            "Когда ты смотришь так, моя усталость уходит, и мы отдыхаем.",
            "Ну ладно, ты просто останься тут, для меня этого довольно.",
        )
        assertTrue("Russian 2-3 letter function words & everyday clause openings must stay unflagged: ${RepeatedWords.find(ru, "", emptyList())}",
            RepeatedWords.find(ru, "", emptyList()).isEmpty())
    }

    @Test fun noToolCommandsInTheNote() {
        val replies = listOf(
            "Добре — то й добре 😏\n\nЯ тут поруч, мій любий.",
            "Та ні, мій любий 😌\n\nМені просто тепло з тобою.",
            "Рано — то й рано 🙈\n\nТримайся там, мій любий.",
            "Ммм, мій любий ❤️\n\nВсе буде гаразд.",
        )
        val note = RepeatedWords.note(replies, "Завжди ніжна, звертається «мій любий».", listOf("Привіт"))!!
        listOf("skip emoji", "drop it", "keep a brief reply", "one natural flowing message")
            .forEach { order -> assertFalse("no order «$order»: $note", note.contains(order)) }
    }

    @Test fun theSameShapeIsToldAsAFact() {
        val replies = List(8) { i -> if (i < 6) "Реакція номер $i, ох.\n\nА тепер прохання $i, зроби щось." else "Одне речення $i." }
        val note = RepeatedWords.note(replies, "", listOf("Ще"))!!
        assertTrue(note, note.contains("6 of your last 8 replies have the same shape: two short paragraphs"))
        assertFalse("one owner of the shape: the old order is gone: $note", note.contains("one natural flowing message"))
    }

    @Test fun quotingTheUserBackIsNamed() {
        val replies = listOf("О, «не буду зай» — це ти так відмовився?", "Ну от і добре.", "«мою кицю» мені найбільше сподобалось.", "Йду, зачекай.",
            "Какао вже є.", "Обійми мене.", "Сонце сідає.", "Чайник закипів.")
        val note = RepeatedWords.note(replies, "", listOf("Я не буду зай", "Чекаю мою кицю"))
        assertTrue("2 of 8 replies quote his words back: $note", note != null && note.contains("quoted the user's own words back"))
    }

    @Test fun calqueFillerWithLeadingOneLetterPronounIsCaughtWithoutFlaggingEverydayLanguage() {
        val calqueReplies = listOf(
            "Та звісно, я вся увага!",
            "Розказуй далі, я вся увага.",
            "Ага, я вся увага, слухаю тебе.",
        )
        val found = RepeatedWords.find(calqueReplies, "", listOf("Привіт"))
        assertTrue("calque «я вся увага» flagged: $found", found.any { it.contains("я вся увага", ignoreCase = true) })

        val naturalEveryday = listOf(
            "Ой, ну я вся твоя сьогодні.",
            "Та ну, я вся твоя на весь вечір.",
            "Правда, я вся твоя зараз.",
        )
        val everydayFound = RepeatedWords.find(naturalEveryday, "", emptyList())
        assertTrue("everyday phrase «я вся твоя» stays unflagged per REP-06: $everydayFound",
            everydayFound.none { it.contains("я вся твоя", ignoreCase = true) })
    }

    @Test fun unfinishedBarePossessivesAreCaughtWhenRepeatedWithoutFlaggingCompletePhrases() {
        val bare = RepeatedWords.find(
            replies = listOf("Ой, я твоя!", "Ну все, я твоя.", "Слухай, ти мій?"),
            own = "",
            userLines = listOf("Розкажи"),
        )
        assertTrue("repeated bare «я твоя» must be flagged: $bare", bare.any { it.equals("я твоя", ignoreCase = true) })
        // The owner, 2026-12-17: a single bare «ти мій» is flagged at once, not only on its second time.
        assertTrue("a single bare «ти мій» is flagged: $bare", bare.any { it.equals("ти мій", ignoreCase = true) })

        val bothBare = RepeatedWords.find(
            replies = listOf("Ой, я твоя!", "Ну все, я твоя.", "Слухай, ти мій?", "Так, ти мій."),
            own = "",
            userLines = listOf("Розкажи"),
        )
        assertTrue("repeated bare «ти мій» must be flagged: $bothBare", bothBare.any { it.equals("ти мій", ignoreCase = true) })

        val complete = RepeatedWords.find(
            replies = listOf("Ти мій коханий завжди.", "Я вся твоя сьогодні.", "Я твоя дівчина назавжди."),
            own = "",
            userLines = emptyList(),
        )
        assertTrue("complete possessive phrases stay unflagged: $complete",
            complete.none { it.equals("ти мій", true) || it.equals("я вся твоя", true) || it.equals("я твоя", true) })
    }

    @Test fun catchesShortTeaAndAlternatingDomesticPropsWithoutPinkElephantWords() {
        val teaReplies = listOf("П’ю чай зараз.", "Знову чай заварила.", "Ще один чай перед сном.")
        val teaFound = RepeatedWords.find(teaReplies, "", listOf("Як справи?"))
        assertTrue("3-letter «чай» must be caught: $teaFound", teaFound.any { it.equals("чай", ignoreCase = true) })

        val mixed = listOf("Сиджу з чашкою кави.", "Потім ще чай зроблю.", "Ок, слухаю тебе.")
        val note = RepeatedWords.note(mixed, "", listOf("Як день?")) ?: ""
        assertTrue("alternating drinks must trigger prop note: $note", note.contains("domestic filler props"))
        assertFalse("pink-elephant check: note must not echo кава", note.contains("кав", ignoreCase = true))
        assertFalse("pink-elephant check: note must not echo чай", note.contains("чай", ignoreCase = true))

        val userAsked = RepeatedWords.note(mixed, "", listOf("Яку каву любиш?")) ?: ""
        assertFalse("when user brings up coffee, do not suppress it: $userAsked", userAsked.contains("domestic filler props"))
    }

    @Test fun flagsHobbyWordLoopingFourTimesEvenIfUserMentionedItEarlier() {
        val replies = listOf(
            "Пішла до макетів, поки є час.",
            "Та я тут, доробила трохи макетів.",
            "А зараз знову до макетів.",
            "Добре, сиджу над макетами.",
            "Все, вертаюсь до макетів.",
        )
        val userLines = listOf("Професійні макети!", "Добре)", "Ок", "Як ти?")
        val found = RepeatedWords.find(replies, "", userLines)
        assertTrue("hobby loop repeating 4+ times after stale user echo must be caught: $found",
            found.any { it.startsWith("макет", ignoreCase = true) })
    }
}
