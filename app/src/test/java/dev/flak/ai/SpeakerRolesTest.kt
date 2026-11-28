package dev.flak.ai

import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.domain.visual.Speakers
import dev.flak.ai.domain.visual.TurnConstraints
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Who a line is about (CHR-09, docs/CHARACTER_ENGINE.md § 4.8). The word rules that read places and garments into her scene
 * read every line as hers: the user's «я на кухні» became her kitchen and her «ти на балконі?» his balcony.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SpeakerRolesTest {
    private fun hers(text: String) = TurnConstraints.aboutCharacter(text).scene(VisualScene())

    @Test fun theUsersWordsAboutThemselvesAreNotHerScene() {
        assertEquals("", hers("Я на кухні варю каву").location)
        assertEquals("", hers("я в червоній сорочці на балконі").location)
        assertTrue(hers("я в червоній сорочці на балконі").clothing.isBlank())
        assertEquals("", hers("Це я йду на службу, а я в офісі буду до вечора").location)
    }

    @Test fun whatTheUserAsksOfHerOrSaysAboutHerStays() {
        assertEquals("balcony", hers("Скинь фото в червоній сукні на балконі").location)
        assertTrue(hers("Скинь фото в червоній сукні на балконі").clothing.contains("dress"))
        assertTrue("«тебе» is her", hers("я хочу тебе в червоній сукні").clothing.contains("dress"))
        assertEquals("«ти» is her", "home kitchen", hers("ти ж на кухні зараз?").location)
        assertEquals("her part of a mixed line", "beach", hers("Я на кухні. Скинь фото з пляжу").location)
        assertEquals("a contrast keeps hers", "balcony", hers("я на кухні, а ти на балконі").location)
    }

    @Test fun herWordsAboutTheUserAreNotHerScene() {
        val exchange = listOf(Speakers.Speaker.CHARACTER to "Ти вже на кухні?", Speakers.Speaker.CHARACTER to "А я ще в спальні, в піжамі")
        val scene = TurnConstraints.aboutCharacter(exchange).scene(VisualScene())
        assertEquals("bedroom", scene.location)
        assertTrue(scene.clothing.contains("pajamas"))
        assertTrue("she wears his t-shirt: a possessive is no subject",
            TurnConstraints.aboutCharacter(listOf(Speakers.Speaker.CHARACTER to "натягую твою футболку")).scene(VisualScene()).clothing.contains("t-shirt"))
    }

    @Test fun everyReaderOfTheDialogueGetsTheSameLegend() {
        val legend = Speakers.legend("Character 1")
        assertTrue(legend.contains("Who is who"))
        assertTrue(legend.contains("Character 1"))
    }

    /**
     * The extraction and the summary read possessives too (Pixel 10, 6.0.0-rc.1, Character 2: «Твоя мама» in the user's line became
     * «Олегова мама», his correction «у Олега і Character 2 спільна мама»). The photo brief's legend stays as frozen (docs/PHOTO_FREEZE.md).
     */
    @Test fun theTranscriptReadersAreToldWhosePossessivesAre() {
        val forHelpers = dev.flak.ai.domain.character.speakerPronouns("Character 2")
        assertTrue(forHelpers.contains("«твоя»") && forHelpers.contains("are Character 2's"))
        assertTrue("never shared unless both say so", forHelpers.contains("never as shared"))
        assertFalse("the frozen photo legend is unchanged", Speakers.legend("Character 2").contains("Possessives"))
    }

    @Test fun whatIsKeptStaysExactlyAsTyped() {
        assertEquals("скинь, бля, охуенне фото, сука", Speakers.aboutCharacter("скинь, бля, охуенне фото, сука", Speakers.Speaker.USER))
        assertEquals("Скинь фото, як ти лежиш у ліжку", Speakers.aboutCharacter("Я зараз на кухні в червоній сорочці. Скинь фото, як ти лежиш у ліжку", Speakers.Speaker.USER))
    }

    @Test fun anAddressToHerIsNoClauseAboutTheUser() {
        // IMG-117: the address and the words after it are the request; the generator got «Покажи …» and «Хочу бачити попу» alone.
        val undress = "Моя зайка. Ррздягнися трошки). Покажи кдасну фоточку щоб я вже не міг дочекатися вечора)"
        assertEquals(undress, Speakers.aboutCharacter(undress, Speakers.Speaker.USER))
        val view = "Моя) а вигляд ззаду? Хочу бачити попу"
        assertEquals(view, Speakers.aboutCharacter(view, Speakers.Speaker.USER))
        // The user's own clause with a possessive stays theirs.
        assertEquals("Скинь фото в ліжку", Speakers.aboutCharacter("Мій одяг ще на стільці. Скинь фото в ліжку", Speakers.Speaker.USER))
        assertEquals("Скинь фото", Speakers.aboutCharacter("Я на кухні, мій кіт поруч. Скинь фото", Speakers.Speaker.USER))
        // A possessive and a place or garment is the user's own, not an address (the independent verify).
        assertEquals("Скинь фото", Speakers.aboutCharacter("Моя кухня. Скинь фото", Speakers.Speaker.USER))
        // A verb said to her keeps the line, as «ти» does: folder 1's _019.
        assertEquals("Я повністю голу попку скинеш?)", Speakers.aboutCharacter("Я повністю голу попку скинеш?)", Speakers.Speaker.USER))
        assertEquals("ти покажешь?", Speakers.aboutCharacter("Я в ванной, а ти покажешь?", Speakers.Speaker.USER).trim())
        assertEquals("Скинь фото", Speakers.aboutCharacter("Я на роботі. Скинь фото", Speakers.Speaker.USER))
        // His own clause that also asks her: his kitchen is his, her bed hers (iteration 1's verify).
        assertEquals("коли скинеш фото з ліжка", Speakers.aboutCharacter("Я на кухні чекаю коли скинеш фото з ліжка", Speakers.Speaker.USER))
        assertEquals("коли ти скинеш фото з ліжка", Speakers.aboutCharacter("Я на кухні чекаю коли ти скинеш фото з ліжка", Speakers.Speaker.USER))
        // Any other verb of hers keeps nothing of his own clause.
        assertEquals("", Speakers.aboutCharacter("Я на кухні бачиш", Speakers.Speaker.USER))
        assertEquals("", Speakers.aboutCharacter("Я в червоній сорочці уявляєш", Speakers.Speaker.USER))
        // A request keeps his words with it.
        assertEquals("Покажи фото коли я прийду", Speakers.aboutCharacter("Покажи фото коли я прийду", Speakers.Speaker.USER))
    }
}
