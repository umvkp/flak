package dev.flak.ai

import dev.flak.ai.domain.visual.ExplicitAttributes
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * IMG-60 (the user, 2026-10-22: «Залиш окрему логіку для селфі в дзеркалі»; then «Важливо перевірити, щоб виправлення не порушило
 * звичайні селфі та не сприймало будь-яку згадку дзеркала як команду створити дзеркальне фото»). The words make a mirror shot only
 * when the photo is taken in the mirror; a mirror mentioned beside a selfie leaves it her front camera's.
 */
class MirrorShotWordsTest {
    private fun framing(text: String) = ExplicitAttributes.extract(text).framing

    @Test fun aPhotoTakenInTheMirrorIsAMirrorShot() {
        listOf(
            "А тепер селфі в дзеркалі 🪞", "Скинь селфі в дзеркалі", "Сфоткайся в дзеркало", "Зроби фото у дзеркалі у ванній",
            "Скинь дзеркальне селфі", "В дзеркалі сфоткайся для мене", "Сделай селфи в зеркале", "take a selfie in the mirror", "mirror selfie please",
        ).forEach { assertEquals(it, "mirror selfie", framing(it)) }
    }

    @Test fun aMirrorOnlyMentionedLeavesTheSelfieHerFrontCamera() {
        listOf(
            "Скинь своє селфі зараз 😘", "Скинь селфі", "Ти казала, що розбила дзеркало. Скинь селфі", "Скинь селфі біля дзеркала",
            "Скинь селфі, тільки не в дзеркалі", "Я в дзеркало дивлюсь, а ти скинь селфі", "зроби селфі, дзеркало в тебе брудне?",
        ).forEach { assertEquals(it, "selfie", framing(it)) }
        listOf("Купила нове дзеркало, скинь фото", "Ти біля дзеркала? Покажи себе", "Чи є в тебе вдома велике дзеркало?")
            .forEach { assertEquals(it, "", framing(it)) }
    }
}
