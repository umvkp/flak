package dev.flak.ai

import dev.flak.ai.domain.Mention
import dev.flak.ai.domain.Mentions
import dev.flak.ai.domain.Mentions.Candidate
import org.junit.Assert.*
import org.junit.Test

class MentionsTest {
    private val yu = Candidate(Mention.CHARACTER, "c1", "Марина")
    private val yuK = Candidate(Mention.CHARACTER, "c2", "Марина Ковальчук")
    private val res = Candidate(Mention.AGENT, "a1", "Researcher")
    private val all = listOf(yu, yuK, res)

    @Test fun findsAWholeNameCaseInsensitivelyAndPrefersTheLongest() {
        assertEquals("a1", Mentions.find("@researcher знайди квитки", all)!!.id)
        assertEquals("c2", Mentions.find("Що каже @Марина Ковальчук про це?", all)!!.id)
        assertEquals("c1", Mentions.find("(@Марина, як справи)", all)!!.id)
        assertEquals("c1", Mentions.find("@Марина", all)!!.id)
    }

    @Test fun anEmailOrALongerWordIsNotAMention() {
        assertNull(Mentions.find("пиши на a@researcher.com", all))
        assertNull(Mentions.find("@Маринам привіт", all))
        assertNull(Mentions.find("@Researchers", all))
        assertNull(Mentions.find("без згадок", all))
    }

    @Test fun theFirstMentionWins() {
        assertEquals("a1", Mentions.find("@Researcher спитай у @Марина", all)!!.id)
    }

    @Test fun suggestionsCompleteWhatIsBeingTyped() {
        assertEquals(listOf("Марина", "Марина Ковальчук"), Mentions.suggestions("Привіт @мар", all).map { it.name })
        assertEquals(all.size, Mentions.suggestions("@", all).size)
        assertTrue("an e-mail is not a mention", Mentions.suggestions("a@re", all).isEmpty())
        assertTrue("a finished name stops suggesting", Mentions.suggestions("@Researcher ", all).isEmpty())
        // BACKLOG: the space inside a name of two words keeps the list open.
        assertEquals(listOf("Марина Ковальчук"), Mentions.suggestions("Привіт @Марина ", all).map { it.name })
        assertTrue(Mentions.suggestions("@Марина  ", all).isEmpty())
        assertTrue(Mentions.suggestions("рядок\n", all).isEmpty())
        assertEquals("Привіт @Марина Ковальчук ", Mentions.complete("Привіт @мар", "Марина Ковальчук"))
    }

    @Test fun theStoredMentionRoundTrips() {
        val m = Mention(Mention.AGENT, "a1", "Researcher")
        assertEquals(m, Mention.of(org.json.JSONObject().put(Mention.KEY, m.toJson()).toString()))
        assertNull(Mention.of("{}"))
        assertNull(Mention.of("not json"))
        assertNull(Mention.of("""{"mention":{"type":"OTHER","id":"x"}}"""))
    }
}
