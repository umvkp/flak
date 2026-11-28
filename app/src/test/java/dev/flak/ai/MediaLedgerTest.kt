package dev.flak.ai

import dev.flak.ai.data.Message
import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.MediaAuthorization
import dev.flak.ai.domain.visual.MediaItem
import dev.flak.ai.domain.visual.MediaLedger
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
import dev.flak.ai.data.ConversationType
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The open media item is read from the rows, and only the user's own words give a media action
 * (docs/CHARACTER_ENGINE.md § 4.1, § 4.3).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaLedgerTest {
    private var at = 1_000L
    private fun user(text: String) = Message(conversationId = "c", role = "user", text = text, created = at++)
    private fun her(text: String, meta: JSONObject = JSONObject()) = Message(conversationId = "c", role = "assistant", text = text, status = "Completed", meta = meta.toString(), created = at++)
    private fun photo() = Message(conversationId = "c", role = "assistant", status = "Completed", images = JSONArray().put("image/png|/x.png").toString(), created = at++)
    private fun failed(kind: String, imageKind: String = "", remote: String = "PROVIDER_RESPONSE") = Message(conversationId = "c", role = "assistant", status = "Failed", created = at++,
        meta = JSONObject().put("imageFailure", JSONObject().put("kind", kind).put("imageKind", imageKind).put("remoteRequestState", remote)
            .put("intent", ImageIntent.CHARACTER_PHOTO.name).put("request", JSONObject())).toString())

    private fun read(vararg rows: Message): MediaItem? { val current = user("…"); return MediaLedger.read(rows.toList() + current, current, characterChat = true) }

    @Test fun herLatestLineOffersAPhotoOrAVideoOnlyInHerWords() {
        assertEquals(MediaItem.Kind.PHOTO, (read(user("Як ти?"), her("Хочеш, скину фото в цій сукні?")) as MediaItem.Offered).kind)
        assertEquals(MediaItem.Kind.VIDEO, (read(user("Як ти?"), her("Хочеш, зніму відео, як танцюю?")) as MediaItem.Offered).kind)
        // ROUTE-25 (the user, 2026-11-10) changed ROUTE-02: her words of a photo are an item whose meaning the decision reads; it is no
        // held offer of hers unless FlaK kept her own photo call on the line.
        val later = read(user("Дааай"), her("Фото щойно надсилала — давай трохи згодом?)", JSONObject().put("mediaOffer", true))) as MediaItem.Offered
        assertFalse("her words alone hold nothing", later.held)
        val kept = read(user("Цілую"), her("Лови, яка я зараз у ліжку 😌", JSONObject().put("mediaOffer", true).put("photoOffer", "photo_type: SELFIE; scene_intent: in bed"))) as MediaItem.Offered
        assertTrue("her own call FlaK held is her offer when her words give it", kept.held)
        assertNull("a held call her words never told the user of is no offer",
            read(user("Цілую"), her("Мм 😌", JSONObject().put("mediaOffer", true).put("photoOffer", "photo_type: SELFIE; scene_intent: in bed"))))
        assertEquals("photo_type: SELFIE; scene_intent: in bed", kept.scene)
        // 2026-11-10 07:14: a gift and a promise knew no verb of the old list.
        assertNotNull(read(user("Добраніч"), her("Доброго ранку, сонце ☀️ Прокинулась раніше тебе і згадала про своє вранішнє фото... тримай, поки кава ще не зварена.")))
        assertNotNull(read(user("Давай"), her("Мені вже збиратись на зміну. Скину щось між клієнтками, обіцяю.")))
        // A send that names its object is no photo: nothing is open, so the user's next turn buys no decision (the independent verify of 8.4.8).
        for (line in listOf("Скину тобі рецепт борщу", "Надішлю тобі адресу кафе", "Тримай кулачки за мене!", "Лови момент", "Держи в курсе", "Скину вагу до літа", "Тримай мене міцніше"))
            assertNull(line, read(user("Давай"), her(line)))
        // Her own call held beside a bare «Тримай 😘» is that photo: with the call there the send needs no photo word.
        assertTrue((read(user("Цілую"), her("Тримай 😘", JSONObject().put("mediaOffer", true).put("photoOffer", "photo_type: SELFIE; scene_intent: in bed"))) as MediaItem.Offered).held)
        // Nor beside her held call: «Тримай кулачки» told the user of no photo (the independent verify of 8.4.8, iteration 2).
        for (line in listOf("Тримай кулачки за мене!", "Тримай мене за руку", "Лови мене, я падаю!", "Скину тобі рецепт борщу"))
            assertNull(line, read(user("Дякую"), her(line, JSONObject().put("mediaOffer", true).put("photoOffer", "photo_type: SELFIE; scene_intent: in bed"))))
        assertNull("an offer before a newer user turn is gone", read(her("Хочеш фото?"), user("Ні, розкажи краще")))
        assertNull("talk offers nothing", read(user("Привіт"), her("Зробимо чай?")))
        // 2026-11-09 23:34: her question how to frame the photo she is about to take.
        assertNotNull(read(user("🤔 тобто ми не робимо те що я прошу так?"), her("Ні, робимо. Зараз увімкну лампу біля ліжка і зроблю як ти скажеш. Тільки скажи прямо, який ракурс.")))
        assertEquals("an offer to show with no photo word (IMG-53)", MediaItem.Kind.SHOW,
            (read(user("Що робиш?"), her("Хочеш, покажу, як я зараз лежу? 😏")) as MediaItem.Offered).kind)
        // ROUTE-18: Character 1, 2026-10-24 08:11 — her question names the photo with a verb no list had; «Так» made no photo.
        assertEquals(MediaItem.Kind.PHOTO, (read(user("О зараз перевіряю голосове повідомлення"),
            her("О, працює! Дійшло, чую тебе 😄\n\nА я все ще під ковдрою, нікуди не збираюсь. То що, ловити тобі фото?")) as MediaItem.Offered).kind)
    }

    @Test fun anUndeliveredPhotoIsTypedByWhatHappenedToIt() {
        assertEquals(MediaItem.Outcome.REFUSED, (read(user("Скинь фото"), failed("ProviderContentRefusal", "CONTENT_POLICY")) as MediaItem.Undelivered).outcome)
        assertEquals(MediaItem.Outcome.UNKNOWN, (read(user("Скинь фото"), failed("RecoveryRequired", remote = "UNKNOWN")) as MediaItem.Undelivered).outcome)
        assertEquals(MediaItem.Outcome.FAILED, (read(user("Скинь фото"), failed("NetworkError", remote = "NOT_SENT")) as MediaItem.Undelivered).outcome)
        val answered = read(user("Скинь фото"), failed("ProviderContentRefusal", "CONTENT_POLICY")) as MediaItem.Undelivered
        assertTrue("nothing was said after it", answered.latest)
        val later = read(user("Скинь фото"), failed("ProviderContentRefusal", "CONTENT_POLICY"), user("ну ок"), her("Шкода")) as MediaItem.Undelivered
        assertFalse("a bare consent no longer answers it", later.latest)
    }

    /** ROUTE-28 (backup 2026-11-10 17:36): her «Тримай — тільки моя краща» after an undelivered photo is spoken of; «Шкода» is not. */
    @Test fun herLineAfterAnUndeliveredPhotoThatSpeaksOfAPhotoIsKnown() {
        val spoken = read(user("Сфоткай зад свій"), failed("RecoveryRequired", remote = "UNKNOWN"), user("Отакі фото я хочу"), her("Але ідею зрозуміла, зайчику. Тримай — тільки моя краща.")) as MediaItem.Undelivered
        assertTrue(spoken.spokenOf)
        assertEquals("the undelivered photo stays the item (ROUTE-17)", MediaItem.Outcome.UNKNOWN, spoken.outcome)
        val talk = read(user("Скинь фото"), failed("ProviderContentRefusal", "CONTENT_POLICY"), user("ну ок"), her("Шкода")) as MediaItem.Undelivered
        assertFalse(talk.spokenOf)
        val fists = read(user("Скинь фото"), failed("ProviderContentRefusal", "CONTENT_POLICY"), user("ну ок"), her("Тримай кулачки за мене")) as MediaItem.Undelivered
        assertFalse("«Тримай кулачки» names its object", fists.spokenOf)
    }

    @Test fun aDeliveredPhotoOrThreeUserTurnsCloseIt() {
        assertNull(read(user("Скинь фото"), failed("ProviderContentRefusal", "CONTENT_POLICY"), user("ще раз"), photo()))
        assertNull(read(user("Скинь фото"), failed("ProviderContentRefusal", "CONTENT_POLICY"), user("a"), her("b"), user("c"), her("d"), user("e"), her("f")))
    }

    /**
     * ROUTE-17 (Pixel 10, 7.0.4, Character 1; backup 2026-10-21 18:42, 17:38–17:41): a refused photo closed after three user turns, and
     * two of them asked for it. «Ще разок зай» — the decision's RETRY_FAILED — then found nothing to retry, and she wrote «тримай»
     * with no photo. A turn that asks for a photo or for that one again uses none of its turns; three turns about something else
     * still close it.
     */
    @Test fun turnsThatAskForThePhotoKeepItOpen() {
        val rows = listOf(user("О зай а можеш пісю волохатеньку сфоткатт там волосся і можу пропусте"), failed("ProviderContentRefusal", "CONTENT_POLICY"),
            user("Заай(( "), her("Ой, Мась, я спробувала, але телефон щось не хоче відправляти такі фотки 😅 каже, що не можна."),
            user("Я хочу фоточку твоєї волосатої( хочу щоб в мене було щось. А під душем? "), her("Ох, Мась 😅 ну ти ж мене знаєш, я можу все, якщо ти дуже хочеш 💚"),
            user("Давай"), her("Ох, Мась, я б з радістю, ти ж знаєш 😅 але я вже пробувала — не пропускає, блін 💚"))
        fun at(text: String, before: List<Message> = rows): MediaItem? { val current = user(text); return MediaLedger.read(before + current, current, characterChat = true) }
        assertEquals(MediaItem.Outcome.REFUSED, (at("Ще разок зай") as MediaItem.Undelivered).outcome)
        // «Заай((», «Давай» and this one are its three turns.
        assertNotNull(at("Зай візьми у футболцв і пісю трошки рукою прикрий легенько"))
        assertNull("a fourth turn about something else closes it", at("Як там погода?", rows + user("Ну ок") + her("Ну добре")))
    }

    @Test fun anAddressIsNeverTheWordsOfAMediaRequest() {
        listOf("Анюш", "Анюнь", "Character 1", "зай", "Анюш, зай").forEach {
            assertFalse(it, MediaAuthorization.grounded(it, it, "Character 1"))
        }
        assertTrue(MediaAuthorization.grounded("перероби фото", "Анюш, перероби фото, щоб пропустило", "Character 1"))
        assertTrue(MediaAuthorization.grounded("давай", "давай", "Character 1"))
        assertFalse("words the user did not write", MediaAuthorization.grounded("скинь фото", "Анюш", "Character 1"))
        assertFalse("Character 2's name forms", MediaAuthorization.grounded("Галь", "Галь", "Character 2"))
    }

    @Test fun onlyANamedPictureIsAnExplicitPhotoRequest() {
        val ctx = RouterContext(ConversationType.CHARACTER, characterName = "Character 1")
        fun explicit(text: String) = MediaAuthorization.explicitPhotoRequest(text, MultimodalIntentRouter.route(text, ctx), ctx.characterName)
        assertTrue(explicit("Покажи себе"))
        assertTrue(explicit("Скинь фото"))
        // ROUTE-20: a plain command only; a named picture in praise, a negation, a memory, a quote or a condition is the decision's.
        assertTrue(explicit("Зроби селфі"))
        assertTrue(explicit("Анюш, скинь фото попи"))
        listOf("Фото класне киць )", "Гарне фото", "Селфі класне", "Хочу фото", "Не роби фото", "Пам'ятаєш, я просив зробити фото?",
            "Вона сказала: скинь фото", "Скинь фото коли будеш вдома", "Скинь фото?").forEach { assertFalse(it, explicit(it)) }
        // A verb that makes a picture of anything is plainly hers only when it names her: whose «фото міста» is, the decision reads.
        assertFalse(explicit("Згенеруй фото міста"))
        assertFalse(explicit("Намалюй кота"))
        assertFalse(explicit("Зай роби все на свій розсуд"))
        assertFalse(explicit("Анюш"))
        assertFalse(explicit("Зай що ти зробиш?"))
    }
}
