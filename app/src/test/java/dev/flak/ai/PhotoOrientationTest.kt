package dev.flak.ai

import dev.flak.ai.domain.character.CharacterImagePromptCompiler
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * IMG-162 (the user, 2026-11-24: «Портретна — основна за замовчуванням, альбомна — виняткова: лише коли цього вимагає композиція,
 * сюжет або прямий запит користувача … без автоматичного переходу в альбомний формат без причини»). Backup 2026-11-24: four of nine
 * photos came 4:3 because she was lying down — a close chest-up portrait (21:31), a selfie (06:20) and two close views from behind.
 */
class PhotoOrientationTest {
    private fun ratio(type: String, composition: String = "", posture: String = "", userText: String = "Фото", others: String = "", hint: String = "") =
        CharacterImagePromptCompiler.resolveAspectRatio(type, userText = userText, composition = composition, posture = posture, others = others, orientationHint = hint)

    @Test fun aCloseFrameLyingDownIsPortrait() {
        assertEquals("21:31", "3:4", ratio("PORTRAIT", "close chest-up portrait, camera close and slightly above her at a natural angle, her face and bare shoulders filling most of the frame, the pillow and rumpled sheets behind her",
            "lying back against the pillow, her head turned toward the camera"))
        assertEquals("06:20", "3:4", ratio("SELFIE", "the camera held down near her hip at an angle along her body, a front-facing close view of her lower body",
            "settled on her back against the pillows, one leg drawn up"))
        assertEquals("21:33", "3:4", ratio("PORTRAIT", "a close, three-quarter view from behind at bed level, the camera close to her hips, her face glancing back over her shoulder",
            "turned onto her side and slightly onto her front"))
        assertEquals("06:21", "3:4", ratio("PORTRAIT", "medium three-quarter shot from behind and slightly above at hip height, the camera close enough that she fills most of the frame",
            "lying face down on her stomach"))
        assertEquals("a request only to lie down", "3:4", ratio("PORTRAIT", userText = "Зроби фото як ти лежиш на животі на ліжку з котиком"))
    }

    @Test fun landscapeOnlyForARequestAGroupAPlaceOrHerWholeLengthLyingDown() {
        assertEquals("asked", "4:3", ratio("SELFIE", userText = "Зроби альбомне фото"))
        assertEquals("a group", "4:3", ratio("PORTRAIT", others = "her friend beside her"))
        assertEquals("a place, no person", "4:3", ratio("ENVIRONMENT", userText = "Що там за вікном"))
        assertEquals("the view she was asked for", "4:3", ratio("PORTRAIT", userText = "Покажи вид з вікна у твоїй кімнаті"))
        assertEquals("her whole length lying down", "4:3", ratio("PORTRAIT", "full-length shot of her lying across the bed, the camera at the foot of the bed", "lying on her side"))
        assertEquals("the brief composes a horizontal frame", "4:3", ratio("PORTRAIT", "horizontal three-quarter view on the bed", "lying on her stomach on the bed"))
        assertEquals("a brief's hint alone is no reason", "3:4", ratio("PORTRAIT", "close portrait at eye level", hint = "landscape"))
        assertEquals("a window behind her is no reason", "3:4", ratio("PORTRAIT", "medium shot, the window behind her with city lights", "standing at the counter"))
    }
}
