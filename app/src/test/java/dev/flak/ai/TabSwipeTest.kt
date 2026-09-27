package dev.flak.ai

import dev.flak.ai.ui.components.TabSwipe
import org.junit.Assert.assertEquals
import org.junit.Test

class TabSwipeTest {
    @Test fun adjacentTabsAndEdges() {
        assertEquals(1, TabSwipe.target(0, 3, -90f, 0f, 64f))
        assertEquals(0, TabSwipe.target(1, 3, 90f, 0f, 64f))
        assertEquals(0, TabSwipe.target(0, 3, 90f, 0f, 64f))
        assertEquals(2, TabSwipe.target(2, 3, -90f, 0f, 64f))
    }

    @Test fun verticalDiagonalAndShortGesturesStayInTheirTab() {
        assertEquals(1, TabSwipe.target(1, 3, -90f, 120f, 64f))
        assertEquals(1, TabSwipe.target(1, 3, -70f, 60f, 64f))
        assertEquals(1, TabSwipe.target(1, 3, -40f, 0f, 64f))
        assertEquals(1, TabSwipe.target(1, 1, -120f, 0f, 64f))
    }
}
