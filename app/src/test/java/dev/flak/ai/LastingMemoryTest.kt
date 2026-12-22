package dev.flak.ai

import dev.flak.ai.data.MemoryRecord
import dev.flak.ai.domain.character.MemoryRanker
import dev.flak.ai.domain.character.EmotionalEpisode
import dev.flak.ai.domain.character.MemoryUpdates
import org.junit.Assert.*
import org.junit.Test

class LastingMemoryTest {
    private fun fact(i: Int) = MemoryRecord(id = "m$i", ownerType = "CHARACTER", ownerId = "a",
        sourceConversationId = "old", content = "topic$i", updated = i.toLong())
    private val other = (1..100).map(::fact)

    @Test fun aSharedDetailSurvivesLongPausesWithoutLeakingOrRestoringOldScenes() {
        val memory = EmotionalEpisode(id = "1", kind = "TENDERNESS", topic = "концерт", summary = "концерт біля маяка",
            updated = 5000, conversationId = "ours")
        fun recall(query: String, episode: EmotionalEpisode = memory, clear: Long = 0L, history: Long = 6000L) =
            MemoryRanker.sharedMoment(listOf(episode), "ours", query, 120L * 86_400_000, clear, history, "Марина")
        val key = "Пам’ятаєш концерт біля маяка?"
        assertEquals(memory, recall(key))
        assertNull(recall("Марина, концерт?"))
        assertNull(recall("концерт концерти"))
        assertNull(recall("Пам’ятаєш концерт біля вокзалу?"))
        assertNull(recall(key, clear = 5000))
        assertNull(recall(key, history = 4000))
        assertNull(recall(key, memory.copy(conversationId = "other")))
        assertNull(recall(key, memory.copy(heightened = true)))
        assertNull(recall(key, memory.copy(kind = "RUPTURE")))
    }

    @Test fun correctionFindsAnOldFactOutsideTheFirstFortyAndPreservesLabels() {
        val old = fact(0).copy(content = "Люблю фісташкове морозиво")
        val all = other + old
        fun pick(rows: List<MemoryRecord>) = MemoryRanker.forCorrection(rows, "new", "Більше не люблю фісташкове морозиво", 500)
        val selected = pick(all)
        assertEquals(40, selected.distinctBy { it.id }.size)
        assertEquals(selected, pick(all.reversed()))
        assertEquals(listOf(old.id), MemoryUpdates.targets(listOf("M1"), selected))
        assertTrue(selected.contains(other.last()))
    }

    @Test fun anotherChatsSceneOrRetiredFactCannotReturnThroughCorrection() {
        val rows = listOf(fact(1).copy(type = "EVENT"), fact(2).copy(certainty = "FICTIONAL"),
            fact(3).copy(status = "SUPERSEDED"), fact(4).copy(type = "EVENT", sourceConversationId = "new"))
        assertEquals(listOf(rows.last()), MemoryRanker.forCorrection(rows, "new", "", 500))
    }

    @Test fun userWordsCarryTranslatedFactsThroughCrowdedRanking() {
        val old = fact(0).copy(content = "Restores antique furniture", importance = 1)
        val result = MemoryRanker.rank(other + old, "реставрація меблів", 30_000_000_000L,
            limit = 1, sourceTerms = mapOf(old.id to listOf("реставрація", "меблів")))
        assertEquals(listOf(old), result)
    }
}
