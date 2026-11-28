package dev.flak.ai

import dev.flak.ai.domain.visual.GeneratorEnglish
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** IMG-105: every word a generator gets of her name is in Latin letters; a translator that declines is no English of the request. */
class GeneratorEnglishTest {
    @Test fun herNameInEveryFormTheBriefWritesIsLatin() {
        assertEquals("Subject: Myroslava. 1: Myroslava's face. Only Myroslava is in the photo.",
            GeneratorEnglish.names("Subject: Мирослава. 1: Мирослава's face. Only Мирославу is in the photo.", "Мирослава"))
        // A stem whose last consonant changes, and each word of a two-word name (the verify of 8.4.9).
        assertEquals("a photo of Olha by the window", GeneratorEnglish.names("a photo of Ользі by the window", "Ольга"))
        assertEquals("Anna Mariia smiles; Mariia's hair", GeneratorEnglish.names("Анна Марія smiles; Марії's hair", "Анна Марія"))
        assertEquals("Personazh 1, a woman", GeneratorEnglish.names("Персонаж 1, a woman", "Персонаж 1"))
        assertEquals("Mira by the sea", GeneratorEnglish.names("Mira by the sea", "Mira"))
    }

    @Test fun aTranslatorThatDeclinesGivesNoEnglish() = runBlocking {
        GeneratorEnglish.forget()
        assertNull(GeneratorEnglish.of("Скинь фото з моря") { "I'm sorry, I can't help with that." })
        assertNull(GeneratorEnglish.of("Скинь фото з моря") { "Скинь фото з моря" })
        assertEquals("Send a photo from the sea", GeneratorEnglish.of("Скинь фото з моря") { "Send a photo from the sea" })
        assertFalse(GeneratorEnglish.cyrillic(GeneratorEnglish.of("Скинь фото з моря") { error("kept") }!!))
    }
}
