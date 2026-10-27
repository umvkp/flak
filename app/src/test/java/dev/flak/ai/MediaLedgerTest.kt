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
        // A held photo tool with «later» offers nothing (ROUTE-02), whatever FlaK recorded about the tool.
        assertNull(read(user("Дааай"), her("Фото щойно надсилала — давай трохи згодом?)", JSONObject().put("mediaOffer", true))))
        assertNull("an offer before a newer user turn is gone", read(her("Хочеш фото?"), user("Ні, розкажи краще")))
        assertNull("talk offers nothing", read(user("Привіт"), her("Зробимо чай?")))
        assertEquals("an offer to show with no photo word (IMG-53)", MediaItem.Kind.SHOW,
            (read(user("Що робиш?"), her("Хочеш, покажу, як я зараз лежу? 😏")) as MediaItem.Offered).kind)
        // ROUTE-18: Ksyusha, 2026-10-24 08:11 — her question names the photo with a verb no list had; «Так» made no photo.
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

    @Test fun aDeliveredPhotoOrThreeUserTurnsCloseIt() {
        assertNull(read(user("Скинь фото"), failed("ProviderContentRefusal", "CONTENT_POLICY"), user("ще раз"), photo()))
        assertNull(read(user("Скинь фото"), failed("ProviderContentRefusal", "CONTENT_POLICY"), user("a"), her("b"), user("c"), her("d"), user("e"), her("f")))
    }

    /**
     * ROUTE-17 (Pixel 10, 7.0.4, Ksyusha; backup 2026-10-21 18:42, 17:38–17:41): a refused photo closed after three user turns, and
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
        listOf("Ксюш", "Ксюнь", "Ксюха", "зай", "Ксюш, зай").forEach {
            assertFalse(it, MediaAuthorization.grounded(it, it, "Ксюша"))
        }
        assertTrue(MediaAuthorization.grounded("перероби фото", "Ксюш, перероби фото, щоб пропустило", "Ксюша"))
        assertTrue(MediaAuthorization.grounded("давай", "давай", "Ксюша"))
        assertFalse("words the user did not write", MediaAuthorization.grounded("скинь фото", "Ксюш", "Ксюша"))
        assertFalse("Юля's name forms", MediaAuthorization.grounded("Юль", "Юль", "Юля"))
    }

    @Test fun onlyANamedPictureIsAnExplicitPhotoRequest() {
        val ctx = RouterContext(ConversationType.CHARACTER, characterName = "Ксюша")
        fun explicit(text: String) = MediaAuthorization.explicitPhotoRequest(text, MultimodalIntentRouter.route(text, ctx), ctx.characterName)
        assertTrue(explicit("Покажи себе"))
        assertTrue(explicit("Скинь фото"))
        // ROUTE-20: a plain command only; a named picture in praise, a negation, a memory, a quote or a condition is the decision's.
        assertTrue(explicit("Зроби селфі"))
        assertTrue(explicit("Ксюш, скинь фото попи"))
        listOf("Фото класне киць )", "Гарне фото", "Селфі класне", "Хочу фото", "Не роби фото", "Пам'ятаєш, я просив зробити фото?",
            "Вона сказала: скинь фото", "Скинь фото коли будеш вдома", "Скинь фото?").forEach { assertFalse(it, explicit(it)) }
        // A verb that makes a picture of anything is plainly hers only when it names her: whose «фото міста» is, the decision reads.
        assertFalse(explicit("Згенеруй фото міста"))
        assertFalse(explicit("Намалюй кота"))
        assertFalse(explicit("Зай роби все на свій розсуд"))
        assertFalse(explicit("Ксюш"))
        assertFalse(explicit("Зай що ти зробиш?"))
    }
}
