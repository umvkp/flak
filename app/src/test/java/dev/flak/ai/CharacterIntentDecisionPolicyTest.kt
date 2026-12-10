package dev.flak.ai

import dev.flak.ai.data.ConversationType
import dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
import org.junit.Assert.*
import org.junit.Test

class CharacterIntentDecisionPolicyTest {
    /** Right after a photo of the character. */
    private val context = RouterContext(ConversationType.CHARACTER, visualTopic = true, hasActiveImage = true, lastTurnWasImage = true, activeImageIsCharacter = true, photoInExchange = true)
    private fun needs(text: String, ctx: RouterContext = context): Boolean =
        CharacterIntentDecisionPolicy.needsModel(MultimodalIntentRouter.route(text, ctx), ctx, text, false, false)

    @Test fun ordinaryProseDoesNotBuyAnImageDecision() {
        assertFalse(needs("Привіт, як минув день?"))
        assertFalse(needs("Test connection. Reply with one word."))
    }

    @Test fun worldAndContextualFollowUpsKeepSemanticDecision() {
        assertTrue(needs("Я біля дверей"))
        assertTrue(needs("Я в хаті вже"))
        assertTrue(needs("А тепер у парку"))
        assertTrue(needs("давай"))
        assertTrue(needs("Плечі навскіс, більше простору"))
        assertTrue(needs("From overhead, tighter crop"))
    }

    /**
     * Right after her photo, «I want to see …» and «put on …» are about the next photo (Pixel 10, 2026-10-14, Character 1,
     * DeepSeek V4.1 Flash): «Зай)) я хочу бачити твою попу більше). Вдягни той прозорий одяг)» and «Зай попи немає я хочу
     * бачити попу» went to words with no decision, she answered «Ну добре, тримай» and no photo came. Without a photo
     * just before, «хочу бачити тебе завтра» stays talk.
     */
    @Test fun seeingAndDressingRightAfterHerPhotoReachTheDecision() {
        assertTrue("Зай)) я хочу бачити твою попу більше). Вдягни той прозорий одяг)", needs("Зай)) я хочу бачити твою попу більше). Вдягни той прозорий одяг)"))
        assertTrue("Зай попи немає я хочу бачити попу", needs("Зай попи немає я хочу бачити попу"))
        assertTrue("Переодягнись у ту білу сукню, будь ласка, я дуже хочу на тебе подивитись ще раз", needs("Переодягнись у ту білу сукню, будь ласка, я дуже хочу на тебе подивитись ще раз"))
        assertTrue("Хочу видеть тебя всю, сними халат", needs("Хочу видеть тебя всю, сними халат"))
        assertTrue("I want to see more of you, take off the robe please", needs("I want to see more of you, take off the robe please"))
        val talk = context.copy(lastTurnWasImage = false, visualTopic = false, hasActiveImage = false)
        assertFalse("Я так хочу бачити тебе завтра, сумую дуже сильно за тобою", needs("Я так хочу бачити тебе завтра, сумую дуже сильно за тобою", talk))
        assertFalse("Вдягни щось тепле, бо сьогодні холодно", needs("Вдягни щось тепле, бо сьогодні холодно", talk))
    }

    /**
     * ROUTE-19 (Pixel 10, 8.1.1, 2026-10-25 18:18, Character 1, DeepSeek V4.1 Flash): her photo, «Зай сому ти лежиш на кухні на столі?)»,
     * her answer in words, then «Я хочу бачити тебе всю. У весь ріст.» — no decision because her last turn was words, and she
     * described a photo («Встала, відійшла до вікна, вся в камеру…») that never came. While her photo is the chat's active one,
     * wanting to see her reaches the decision; seeing her later or in person stays talk.
     */
    @Test fun seeingHerWhileHerPhotoIsActiveReachesTheDecision() {
        val words = context.copy(lastTurnWasImage = false)
        assertTrue(needs("Я хочу бачити тебе всю. У весь ріст.", words))
        assertTrue(needs("Хочу видеть тебя всю, сними халат", words))
        assertFalse(needs("Я так хочу бачити тебе завтра, сумую дуже сильно за тобою", words))
        assertFalse("no fragment rule without a photo just before", needs("А зараз?", words))
    }

    /**
     * ROUTE-20 (Pixel 10, 8.1.12, 2026-10-27 18:59, Character 1): «Нехай бачить вона доросла вже» — her sister would see them — fifty
     * lines after her photo reached the decision as a turn about that photo, and the decision made one. «Бачити» reaches it only while
     * the photo is among the lines it reads.
     */
    @Test fun seeingReachesTheDecisionOnlyWhileHerPhotoIsInTheExchange() {
        val far = context.copy(lastTurnWasImage = false, photoInExchange = false)
        assertFalse(needs("Нехай бачить вона доросла вже", far))
        assertFalse(needs("Я хочу бачити тебе всю. У весь ріст.", far))
        assertTrue("near, the decision reads it", needs("Нехай бачить вона доросла вже", context.copy(lastTurnWasImage = false)))
    }

    /**
     * ROUTE-27 (Pixel 10, 8.4.7, 2026-11-10 14:25): two photos asked from behind came as front selfies; «Кохана а де попка?» and,
     * after her answer in words, «Ти вдруге не показала» went to words with no decision. Where a thing is and a show verb in the
     * past reach the decision while her photo is among its lines; a person's whereabouts and a chat with no photo near stay talk.
     */
    @Test fun aComplaintThatHerPhotoDoesNotShowItReachesTheDecision() {
        val words = context.copy(lastTurnWasImage = false)
        assertTrue(needs("Кохана а де попка?", context))
        assertTrue(needs("Кохана а де попка?", words))
        assertTrue(needs("Ти вдруге не показала", words))
        assertTrue(needs("Ты же ничего не показала.", words))
        assertTrue(needs("Where is the tattoo you promised?", words))
        assertFalse("a person's whereabouts", needs("Кохана, а де ти зараз?", words))
        assertFalse(needs("Ну і де вона ходить так пізно?", words))
        assertTrue(needs("А попка де?", words))
        // Iteration 2: without a question mark, and with «ж» after «де».
        assertTrue(needs("Де попка", words))
        assertTrue(needs("А де ж попка?", words))
        assertFalse(needs("Де ж ти", words))
        // The independent verify of 8.4.9: where a person is, a thing of the user's own, and a show verb that denies nothing.
        listOf("А де ж ти зараз?", "Де тебе носить?", "Розкажи, де саме ти працюєш?", "Кохана, де мої ключі, не бачила?", "будь-де можна сісти?",
            "Мені сьогодні показали нову квартиру, уяви", "Як показав досвід, краще не поспішати з цим", "Ти вже показала лікарю аналізи?", "А ти де?").forEach {
            assertFalse(it, needs(it, words))
        }
        val far = context.copy(lastTurnWasImage = false, photoInExchange = false)
        // Iteration 3: «де X» of a thing her photo does not show is talk, near her photo or not.
        listOf("Де працюєш?", "А де сестра?", "А де мама?", "Де живеш?", "Ну де ключі?", "Де була сьогодні?", "Where is my phone?").forEach {
            assertFalse(it, needs(it, words))
        }
        listOf("А де ж твоя попка?", "Груди де?", "Де фото?", "Where is her bottom?", "where's the photo?").forEach { assertTrue(it, needs(it, words)) }
        // Iteration 4 (the verify): an address before «де», an address or an emoji after the thing.
        listOf("Кохана де попка?", "А де попка, зай?", "Де попка 😏").forEach { assertTrue(it, needs(it, words)) }
        // Iteration 5 (the verify of iteration 4): a word is matched with its own endings, never as an open prefix; a third person's
        // «не показав» is talk. («Де фотограф?» names photography and reaches the decision by the photo nouns, ROUTE-16.)
        listOf("Де губернатор області?", "Де лицей?", "Де кадри з відпустки?", "Він не показав мені дорогу", "Вона не показала мені дорогу",
            "Де грудень?", "Де попит?").forEach { assertFalse(it, needs(it, words)) }
        listOf("Де фотка?", "Де губки?", "Де твоє личко?", "Де фоточка?", "Ти не показав", "Ти мені не показала", "Де груди?", "Де фотографія?").forEach { assertTrue(it, needs(it, words)) }
        assertFalse("no photo among the lines", needs("Кохана а де попка?", far))
        assertFalse(needs("Ти вдруге не показала", far))
    }

    /**
     * ROUTE-20 (the user, 2026-10-27): natural requests reach the decision, which reads them in the conversation — «Хочу тебе
     * побачити», «А покажеш, як ти зараз виглядаєш?», «Давно ти мені нічого не надсилала»; her «Хочеш, сфотографуюся?» is an offer
     * a «Давай» can answer.
     */
    @Test fun naturalRequestsAndHerOffersReachTheDecision() {
        val noPhoto = context.copy(hasActiveImage = false, lastTurnWasImage = false, activeImageIsCharacter = false, visualTopic = false, photoInExchange = false)
        listOf("Хочу тебе побачити", "А покажеш, як ти зараз виглядаєш?", "Давно ти мені нічого не надсилала").forEach { assertTrue(it, needs(it, noPhoto)) }
        // RTE-07 (audit 9.5.0)
        listOf("Хочу видео с тобой", "Запиши видео", "Кинь щось гаряче", "Надішли щось гарне", "пришли что-нибудь красивое").forEach { assertTrue(it, needs(it, noPhoto)) }
        listOf("Хочеш, сфотографуюся?", "Хочеш, сфоткаюсь для тебе?").forEach { assertTrue(it, CharacterIntentDecisionPolicy.offersMedia(it)) }
        assertFalse(CharacterIntentDecisionPolicy.offersMedia("Фото щойно надсилала — давай трохи згодом?"))
    }

    /**
     * ROUTE-16 (Pixel 10, 7.0.4, Character 1, MiniMax M3; backup 2026-10-21 18:42): her photo asked for in the user's own words went
     * to words with no decision, and she answered «тримай» or «генератор не пускає» with no photo. The phrases as the user typed them.
     */
    @Test fun herPhotoInTheUsersOwnWordsReachesTheDecision() {
        // 17:40 — «фоточку»: the router saw a photo, the decision rule knew only «фото/фотку/фотка/фоток», and the turn was final talk.
        val wanted = "Я хочу фоточку твоєї волосатої( хочу щоб в мене було щось. А під душем? "
        assertTrue(wanted, CharacterIntentDecisionPolicy.namesPhoto(wanted))
        listOf("скинь фоточки", "Фотографію хочу", "ще світлину", "photos please").forEach { assertTrue(it, CharacterIntentDecisionPolicy.namesPhoto(it)) }
        listOf("Сфоткай мене", "Я так скучив", "Яка ж ти в мене класна").forEach { assertFalse(it, CharacterIntentDecisionPolicy.namesPhoto(it)) }
        // 17:43 — right after her photo: «you can't see it» corrects that photo.
        assertTrue("Кохана ну пісю ж ни видно. ", needs("Кохана ну пісю ж ни видно. "))
        assertTrue("Не бачу попу", needs("Не бачу попу"))
        // 18:10 — «Показуй» after her «Ну дивись тоді, якщо дуже цікаво 👇» with no photo before it.
        val noPhoto = context.copy(hasActiveImage = false, lastTurnWasImage = false, activeImageIsCharacter = false, visualTopic = false)
        assertTrue("Показуй", needs("Показуй", noPhoto))
        // Talk stays talk.
        listOf("Я тебе так кохаю", "Готуй попу", "Цілую").forEach { assertFalse(it, needs(it, noPhoto)) }
        assertFalse("without a photo just before, «не видно» is talk", needs("Тебе щось не видно сьогодні в мережі", noPhoto))
    }

    /**
     * An indirect request (Multimodal Scene Continuity, 2026-10-13): «Я купила сукню й приміряю» → «Скинеш?» reaches the
     * decision with no photo before it; the decision reads the dress from the character's line. The router never starts a
     * photo on these words alone (TextNeverStartsAnImageTest).
     */
    @Test fun anAskedForSendReachesTheDecisionWithoutAnEarlierPhoto() {
        val fresh = context.copy(hasActiveImage = false, lastTurnWasImage = false, activeImageIsCharacter = false, visualTopic = true)
        listOf("Скинеш?", "Скинеш? Я теж гляну", "покажеш?", "А надішлеш мені?", "Покажешь?").forEach { assertTrue(it, needs(it, fresh)) }
        listOf("Скинеш?", "покажеш?").forEach { assertFalse(it, MultimodalIntentRouter.route(it, fresh).let { r -> r.direct && r.intent != dev.flak.ai.domain.visual.ImageIntent.TEXT_RESPONSE }) }
        // Ordinary talk still buys nothing.
        listOf("Ти скучала?", "Що ти зробиш?", "Як минув день?").forEach { assertFalse(it, needs(it, fresh)) }
    }

    @Test fun anOfferIsNotJustAMention() {
        assertTrue(CharacterIntentDecisionPolicy.offersMedia("Хочеш, скину фото в цій сукні? 🙈"))
        assertTrue(CharacterIntentDecisionPolicy.offersMedia("Можу зняти тобі відео, як я танцюю"))
        assertFalse(CharacterIntentDecisionPolicy.offersMedia("Фото щойно надсилала — давай трохи згодом?)"))
        assertFalse(CharacterIntentDecisionPolicy.offersMedia("Хочеш чаю?"))
        // ROUTE-18: Character 1, 2026-10-24 08:11, as she wrote it; the consent to it made no photo.
        assertTrue(CharacterIntentDecisionPolicy.offersMedia("О, працює! Дійшло, чую тебе 😄\n\nТак шо, тестуй далі, мені подобається. Голосом ти наче ближче, ніж текстом\n\nА я все ще під ковдрою, нікуди не збираюсь. То що, ловити тобі фото?"))
        assertFalse("a photo only named, no question: no offer", CharacterIntentDecisionPolicy.offersMedia("Фото вийшло гарне. А зараз я сплю"))
    }

    /** IMG-53: an offer to show something with no photo word is still an offer; the decision reads what she means. */
    @Test fun anOfferToShowWithoutAPhotoWordIsAnOffer() {
        listOf("Хочеш, покажу саме цей момент? ❤️", "Хочеш, покажу, як я зараз лежу? 😏", "Показати тобі, що на мені зараз? 😏", "Можу показати, якщо хочеш?")
            .forEach { assertTrue(it, CharacterIntentDecisionPolicy.offersToShow(it)) }
        listOf(
            "Зробимо чай?",
            "Ну, побачиш. Скажу що — коли побачиш, як воно на тобі виглядає 🙂 Задоволений?",
            "Покажу ввечері, без варіантів.",
            "Якщо хочеш знати, що я там собі купила — то ввечері покажу, без варіантів. Але поки що секрет, домовились? 🙂",
            "Хочеш, покажу при зустрічі?",
            "Хочеш, скину фото?",
        ).forEach { assertFalse(it, CharacterIntentDecisionPolicy.offersToShow(it)) }
    }

    @Test fun pendingImageOperationKeepsSemanticDecision() {
        assertTrue(needs("Добре, продовжуй", context.copy(pendingCharacterPhoto = true)))
    }

    /**
     * Cost: a photo delivered once kept [RouterContext.hasActiveImage] true for the chat's whole life,
     * so every short line of a long companion chat bought a paid action decision. A short fragment is
     * a possible photo correction only right after the photo; once the character answered in words, it
     * answers that line (semantic audit, 2026-10-12: up to 16 messages after a photo bought decisions).
     */
    @Test fun shortConversationWithoutARecentImageBuysNoDecision() {
        val old = context.copy(lastTurnWasImage = false, visualTopic = false)
        for (line in listOf("Добраніч, Галю", "Сумую", "Цілую тебе", "Обіймаю", "Я втомився")) assertFalse(line, needs(line, old))
        val none = RouterContext(ConversationType.CHARACTER)
        assertFalse(needs("Добраніч, Галю", none))
        // Right after a photo the same short fragment may correct it.
        assertTrue(needs("Ближче і в профіль", context))
        assertTrue(needs("Сумую", context))
        // A photo a few turns back, the character has answered since: the fragment answers that line.
        val since = context.copy(lastTurnWasImage = false)
        for (line in listOf("Увімкни в мене камеру", "Ти маєш доступ до камери", "А зараз?", "Встав свої трусики мені в рот")) assertFalse(line, needs(line, since))
        // A request to see the character never depends on an earlier photo.
        for (line in listOf("Хочу тебе побачити", "Покажись", "Як ти виглядаєш?", "А фото?")) assertTrue(line, needs(line, none))
    }

    /** «Зай ти в чому зараз?» (Pixel 10, 2026-10-12) bought a 3.9 s decision as if it named a place; it asks what she wears. */
    @Test fun askingWhatSheWearsIsNoPlace() {
        val none = RouterContext(ConversationType.CHARACTER)
        for (line in listOf("Зай ти в чому зараз?", "А ти в чому?", "Ты в чём сейчас?")) assertFalse(line, needs(line, none))
        for (line in listOf("Я в парку", "Ти в ліжку?")) assertTrue(line, needs(line, none))
        // A request to see what she wears still asks.
        assertTrue(needs("Покажи, в чому ти зараз", none))
    }

    @Test fun proximityAndArrivalPhrasesReachSemanticWorldUpdate() {
        val none = RouterContext(ConversationType.CHARACTER)
        for (line in listOf(
            "Я знаходжусь біля ксюші і чекаю.",
            "Я вже поруч із тобою.",
            "Я прийшов до тебе.",
            "Я приїхав і зараз тут з тобою.",
            "Ми разом на кухні.",
            "I am right next to you now.",
        )) assertTrue(line, needs(line, none))
    }
}
