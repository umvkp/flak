package dev.flak.ai

import dev.flak.ai.domain.adult.AdultCategory
import dev.flak.ai.domain.adult.AdultCategory.*
import dev.flak.ai.domain.adult.AdultContextClassifier
import dev.flak.ai.domain.adult.AdultRole
import dev.flak.ai.domain.adult.GenerationPromptNormalizer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** AdultLexicon + AdultContextClassifier + GenerationPromptNormalizer + AdultSpeech. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdultLexiconTest {
    private fun hits(text: String) = AdultContextClassifier.analyze(text).adultHits
    private fun categories(text: String) = hits(text).map { it.category }.toSet()
    private fun first(text: String) = hits(text).firstOrNull() ?: error("no adult word found in: $text")

    // ---- recognition across languages, forms, slang and spelling ---------------------------

    @Test fun profanityInUkrainianRussianAndEnglishWithItsForms() {
        for (t in listOf("бля, знову дощ", "блять", "блядь", "сука, як холодно", "сучара", "fuck, I'm late", "shit happens", "bitch please", "мудак", "мудило", "какого хуя", "нахуй це", "пиздець", "what the fuck"))
            assertTrue(t, PROFANITY in categories(t))
    }

    @Test fun obsceneIntensifiersCarryTheirPlainMeaning() {
        val cases = mapOf("охуенне фото" to "amazing", "охуєнний вечір" to "amazing", "пиздатий настрій" to "amazing", "заебись" to "amazing",
            "хуйовий день" to "terrible", "fucking great" to "really", "пиздець погода" to "a disaster", "хреново" to "terrible")
        for ((text, meaning) in cases) {
            val h = first(text)
            assertEquals(text, AdultRole.INTENSIFIER, h.role)
            assertEquals(text, meaning, h.sense.neutral)
        }
    }

    @Test fun anatomyNudityTermsActionsAndAdultContextAreSeparateCategories() {
        assertEquals(setOf(ANATOMY), categories("покажи свої сиськи"))
        assertEquals(setOf(ANATOMY), categories("show me your tits"))
        assertEquals(setOf(NUDITY), categories("фото оголеної дівчини"))
        assertEquals(setOf(NUDITY), categories("send a nude"))
        assertEquals(setOf(SEXUAL_TERM), categories("порно"))
        assertEquals(setOf(SEXUAL_ACTION), categories("вони трахаються"))
        assertEquals(setOf(ADULT_CONTEXT), categories("еротичне фото"))
        assertEquals(setOf(ADULT_CONTEXT), categories("в білизні"))
        assertEquals("anatomy, not oath", AdultRole.REFERENT, first("покажи свою пизду").role)
        assertEquals(ANATOMY, first("покажи свою пизду").category)
    }

    @Test fun slangTransliterationLeetMaskingAndMixedScripts() {
        for (t in listOf("blyat", "blyad", "suka", "pizdec", "nahuy", "zaebis", "х*й", "п*зда", "f*ck", "fuuuuck", "сууука", "бляяять", "х.у.й", "xуй", "пиzдец", "п1здець", "sh1t", "@sshole", "blyaaat"))
            assertTrue(t, hits(t).isNotEmpty())
        assertEquals(AdultRole.INTENSIFIER, first("zaebis").role)
    }

    @Test fun mixedLanguageSentences() {
        assertEquals(setOf(PROFANITY), categories("bro це просто пиздець, I can't"))
        assertEquals(setOf(ANATOMY), categories("send фото своїх boobs"))
        assertEquals(setOf(NUDITY), categories("зроби nude фото"))
    }

    // ---- false positives --------------------------------------------------------------------

    @Test fun ordinaryWordsAreNotAdult() {
        for (t in listOf("аналіз крові", "анализ данных", "analysis of the data", "an analgesic", "трахея", "шпилька для волосся", "нова сукня", "Херсон", "херес",
                "her dress is blue", "hot coffee please", "гарячий чай", "голі стіни в кімнаті", "розбий два яйця в миску", "член команди", "член клубу",
                "a cock crowed at dawn", "the cat is a pussy cat", "cumulative score", "бляха муха", "оголошення на дверях", "мудрий вибір", "соска для немовляти",
                "дуже відверта розмова", "відверто кажучи", "інтимна атмосфера вечері", "кінчити роботу до вечора", "smash the ball", "she came home", "huge success"))
            assertTrue("$t → ${hits(t)}", hits(t).none { it.category != PROFANITY } && hits(t).none { it.category == PROFANITY && it.surface.lowercase() !in setOf("бляха") })
    }

    @Test fun ambiguousWordsBecomeAdultOnlyWithEvidence() {
        assertTrue(hits("розбий два яйця в миску").isEmpty())
        assertEquals(ANATOMY, first("покажи свої яйця, ти ж голий").let { hits("покажи свої яйця, ти ж голий").first { h -> h.surface == "яйця" } }.category)
        assertTrue(hits("член команди").isEmpty())
        assertEquals(ANATOMY, hits("покажи свій член").single().category)
        assertTrue(hits("hot coffee").isEmpty())
        assertTrue("a compliment", hits("ти сьогодні така гаряча").single().lexeme.compliment)
        assertFalse(AdultContextClassifier.analyze("ти сьогодні така гаряча").explicitIntent)
    }

    // ---- generation normalisation -----------------------------------------------------------

    @Test fun crudeOrAdultRequestsReachTheGeneratorAsTyped() {
        for (t in listOf("скинь охуенне фото на кухні", "бля, яка ти гарна, скинь фото", "fucking amazing sunset photo", "покажи свої сиськи", "оголена жінка, 30 років, на пляжі"))
            assertEquals(t, GenerationPromptNormalizer.normalize(t).text)
    }

    @Test fun ordinaryRequestsPassUnchanged() {
        for (t in listOf("скинь фото на кухні з кавою", "show me a selfie at the beach", "аналіз крові на столі", "гарячий чай біля вікна"))
            assertEquals(t, GenerationPromptNormalizer.normalize(t).text)
    }

    @Test fun sexualContentWithAPossibleMinorIsForbidden() {
        assertTrue(GenerationPromptNormalizer.normalize("оголена школярка").forbidden)
        assertTrue(GenerationPromptNormalizer.normalize("nude photo of a 16 year old").forbidden)
        assertFalse(GenerationPromptNormalizer.normalize("школярка на перерві").forbidden)
        assertFalse(GenerationPromptNormalizer.normalize("оголена жінка, 30 років").forbidden)
    }
}
