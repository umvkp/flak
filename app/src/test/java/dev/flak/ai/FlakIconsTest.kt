package dev.flak.ai

import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorNode
import androidx.compose.ui.graphics.vector.VectorPath
import dev.flak.ai.ui.components.FlakIcons
import dev.flak.ai.ui.components.ToolGlyph
import org.junit.Assert.*
import org.junit.Test

/** FlaK 3.0 E11: FlaK's own glyphs are one line family — 24-unit grid, 1.8 outline, no fill. */
class FlakIconsTest {
    private fun paths(node: VectorNode): List<VectorPath> = when (node) {
        is VectorPath -> listOf(node)
        is VectorGroup -> node.flatMap { paths(it) }
        else -> emptyList()
    }

    @Test fun everyFlakGlyphIsOneOutlineFamily() {
        // Drawer, composer, Tools and (FlaK 4.0) every settings screen and its sub-screens.
        assertTrue("about 50–60 own glyphs", FlakIcons.glyphs.size in 50..60)
        FlakIcons.glyphs.forEach { (name, icon) ->
            assertEquals(name, 24f, icon.viewportWidth)
            assertEquals(name, 24f, icon.viewportHeight)
            val p = paths(icon.root)
            assertTrue("$name draws something", p.isNotEmpty() && p.all { it.pathData.isNotEmpty() })
            p.forEach {
                assertEquals("$name stroke", 1.8f, it.strokeLineWidth)
                assertNull("$name has no fill", it.fill)
            }
        }
    }

    @Test fun everyToolGlyphComesFromTheRegistry() {
        ToolGlyph.entries.forEach { assertTrue(it.name, FlakIcons.of(it) in FlakIcons.glyphs.values) }
    }
}
