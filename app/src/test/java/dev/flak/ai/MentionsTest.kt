package dev.flak.ai

import dev.flak.ai.domain.Mention
import dev.flak.ai.domain.Mentions
import dev.flak.ai.domain.Mentions.Candidate
import org.junit.Assert.*
import org.junit.Test

class MentionsTest {
    private val yu = Candidate(Mention.CHARACTER, "c1", "Character 2")
    private val yuK = Candidate(Mention.CHARACTER, "c2", "Character 2 Ковальчук")
    private val res = Candidate(Mention.AGENT, "a1", "Researcher")
    private val all = listOf(yu, yuK, res)

    @Test fun findsAWholeNameCaseInsensitivelyAndPrefersTheLongest() {
        assertEquals("a1", Mentions.find("@researcher знайди квитки", all)!!.id)
        assertEquals("c2", Mentions.find("Що каже @Character 2 Ковальчук про це?", all)!!.id)
        assertEquals("c1", Mentions.find("(@Character 2, як справи)", all)!!.id)
        assertEquals("c1", Mentions.find("@Character 2", all)!!.id)
    }

    @Test fun anEmailOrALongerWordIsNotAMention() {
        assertNull(Mentions.find("пиши на a@researcher.com", all))
        assertNull(Mentions.find("@Character 2 привіт", all))
        assertNull(Mentions.find("@Researchers", all))
        assertNull(Mentions.find("без згадок", all))
    }

    @Test fun theFirstMentionWins() {
        assertEquals("a1", Mentions.find("@Researcher спитай у @Character 2", all)!!.id)
    }

    @Test fun suggestionsCompleteWhatIsBeingTyped() {
        assertEquals(listOf("Character 2", "Character 2 Ковальчук"), Mentions.suggestions("Привіт @гал", all).map { it.name })
        assertEquals(all.size, Mentions.suggestions("@", all).size)
        assertTrue("an e-mail is not a mention", Mentions.suggestions("a@re", all).isEmpty())
        assertTrue("a finished name stops suggesting", Mentions.suggestions("@Researcher ", all).isEmpty())
        assertTrue(Mentions.suggestions("рядок\n", all).isEmpty())
        assertEquals("Привіт @Character 2 Ковальчук ", Mentions.complete("Привіт @гал", "Character 2 Ковальчук"))
    }

    @Test fun theStoredMentionRoundTrips() {
        val m = Mention(Mention.AGENT, "a1", "Researcher")
        assertEquals(m, Mention.of(org.json.JSONObject().put(Mention.KEY, m.toJson()).toString()))
        assertNull(Mention.of("{}"))
        assertNull(Mention.of("not json"))
        assertNull(Mention.of("""{"mention":{"type":"OTHER","id":"x"}}"""))
    }
}
