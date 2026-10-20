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
        fun explicit(text: String) = MediaAuthorization.explicitPhotoRequest(text, MultimodalIntentRouter.route(text, ctx))
        assertTrue(explicit("Покажи себе"))
        assertTrue(explicit("Скинь фото"))
        assertFalse(explicit("Зай роби все на свій розсуд"))
        assertFalse(explicit("Ксюш"))
        assertFalse(explicit("Зай що ти зробиш?"))
    }
}
