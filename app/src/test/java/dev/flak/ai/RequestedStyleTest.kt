package dev.flak.ai

import dev.flak.ai.domain.visual.RequestedStyle
import org.junit.Assert.*
import org.junit.Test

/** The style the user names, in their own words; nothing invented when nothing is named. */
class RequestedStyleTest {
    @Test
    fun aNamedStyleIsKeptInTheUsersOwnWords() {
        assertEquals("AS_REQUESTED:аніме", RequestedStyle.of("Намалюй свій портрет у стилі аніме"))
        assertEquals("AS_REQUESTED:студійну, фотосесію, чорно-білому", RequestedStyle.of("Зроби студійну фотосесію в чорно-білому"))
        assertEquals("AS_REQUESTED:watercolor", RequestedStyle.of("A watercolor portrait of you by the sea"))
        assertEquals("AS_REQUESTED:3D", RequestedStyle.of("Покажи себе як 3D персонажа"))
        assertEquals("AS_REQUESTED:акварельному", RequestedStyle.of("Нарисуй себя в акварельному стиле"))
    }

    @Test
    fun theDecisionsOwnClassesStay() {
        assertEquals("CINEMATIC", RequestedStyle.of("кінематографічний кадр на даху"))
        assertEquals("EDITORIAL", RequestedStyle.of("an editorial shot for a magazine cover"))
    }

    @Test
    fun nothingNamedOrANegatedStyleAddsNothing() {
        assertNull(RequestedStyle.of("скинь своє селфі"))
        assertNull(RequestedStyle.of("покажи себе зараз на кухні"))
        assertNull(RequestedStyle.of("звичайне фото, не аніме"))
        assertNull(RequestedStyle.of("photo without a vintage filter"))
        // RTE-10 (audit 9.5.0): words that only begin like a style are no style.
        listOf("Скинь фото біля мангалу", "Фото в живописному місці", "Скинь фото, як їси хліб з маслом", "Фото біля журнального столика")
            .forEach { assertNull(it, RequestedStyle.of(it)) }
        assertEquals("AS_REQUESTED:манга", RequestedStyle.of("Намалюй себе як манга"))
        assertEquals("AS_REQUESTED:маслом", RequestedStyle.of("Намалюй свій портрет маслом"))
    }

    @Test
    fun aNamedStyleCarriesOnToTheNextFrame() {
        assertTrue(RequestedStyle.isKnown("AS_REQUESTED:аніме"))
        assertTrue(RequestedStyle.isKnown("RAW_PHONE"))
        assertFalse(RequestedStyle.isKnown("something else"))
        assertEquals("аніме", RequestedStyle.words("AS_REQUESTED:аніме"))
        assertNull(RequestedStyle.words("CINEMATIC"))
    }
}

/** A follow-up's change is the user's instruction: kept whole, the model budget decides later. */
class ImageFollowUpChangeTest {
    @Test
    fun aLongFollowUpInstructionIsNeverCutAt200Characters() {
        val change = "make the sky a deep violet dusk, add three paper lanterns above the river, keep the bridge, " +
            "turn the boat towards the viewer, add warm reflections of the lanterns on the water and a light mist " +
            "over the far bank, and put a small black cat sitting on the bridge railing looking at the lanterns"
        assertTrue(change.length > 250)
        val prompt = dev.flak.ai.domain.visual.ImagePromptCompiler.compile(
            dev.flak.ai.domain.visual.VisualContext(subject = "a river at dusk with a bridge and a boat"),
            dev.flak.ai.domain.visual.ImageIntent.CONTINUE_IMAGE, change)
        assertTrue(prompt, prompt.contains("small black cat sitting on the bridge railing looking at the lanterns"))
    }
}
