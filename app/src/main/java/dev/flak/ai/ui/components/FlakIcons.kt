package dev.flak.ai.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * FlaK's icon registry (FlaK 3.0 E11): one line family for the whole app — a 24-unit grid, a
 * 1.8-unit round-capped outline, no fills. Key surfaces (drawer, composer, Tools) use FlaK's own
 * glyphs below; everything else goes through the Material Outlined aliases at the bottom, so a
 * screen never mixes Filled, Default and Outlined families.
 */
object FlakIcons {
    private val ink = SolidColor(Color.Black)

    private class Glyph(val b: PathBuilder) {
        fun line(vararg xy: Float) {
            b.moveTo(xy[0], xy[1])
            for (i in 2 until xy.size step 2) b.lineTo(xy[i], xy[i + 1])
        }
        fun closed(vararg xy: Float) { line(*xy); b.close() }
        fun circle(x: Float, y: Float, r: Float) {
            b.moveTo(x - r, y)
            b.arcToRelative(r, r, 0f, true, true, 2 * r, 0f)
            b.arcToRelative(r, r, 0f, true, true, -2 * r, 0f)
            b.close()
        }
        fun box(x: Float, y: Float, w: Float, h: Float, r: Float = 2f) {
            b.moveTo(x + r, y)
            b.lineTo(x + w - r, y); b.arcToRelative(r, r, 0f, false, true, r, r)
            b.lineTo(x + w, y + h - r); b.arcToRelative(r, r, 0f, false, true, -r, r)
            b.lineTo(x + r, y + h); b.arcToRelative(r, r, 0f, false, true, -r, -r)
            b.lineTo(x, y + r); b.arcToRelative(r, r, 0f, false, true, r, -r)
            b.close()
        }
    }

    private fun glyph(name: String, draw: Glyph.() -> Unit): ImageVector =
        ImageVector.Builder("Flak.$name", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = null, stroke = ink, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) { Glyph(this).draw() }
        }.build()

    // ── FlaK glyphs: Tools and attachments ─────────────────────────────────
    val camera by lazy { glyph("Camera") { box(3f, 7f, 18f, 13f, 2.5f); line(7f, 7f, 9f, 4f, 15f, 4f, 17f, 7f); circle(12f, 13.5f, 3.2f) } }
    val gallery by lazy { glyph("Gallery") { box(3f, 4f, 18f, 16f, 2.5f); circle(8.5f, 9f, 1.5f); line(4f, 17f, 9f, 12f, 12.5f, 15.5f, 16f, 11f, 20f, 15f) } }
    val files by lazy { glyph("Files") { closed(5f, 3f, 14f, 3f, 19f, 8f, 19f, 21f, 5f, 21f); line(14f, 3f, 14f, 8f, 19f, 8f); line(8f, 12f, 16f, 12f); line(8f, 16f, 15f, 16f) } }
    val clipboard by lazy { glyph("Clipboard") { box(5f, 5f, 14f, 16f, 2f); box(9f, 3f, 6f, 4f, 1f); line(8f, 12f, 16f, 12f); line(8f, 16f, 15f, 16f) } }
    val research by lazy { glyph("Research") { line(12f, 6f, 9f, 4f, 4f, 4f, 4f, 18f, 9f, 18f, 12f, 20f); line(12f, 6f, 15f, 4f, 20f, 4f, 20f, 11f); line(12f, 6f, 12f, 20f); circle(17f, 16f, 2.8f); line(19f, 18f, 21f, 20f) } }
    val image by lazy { glyph("Image") { box(3f, 3f, 18f, 18f, 2.5f); circle(8.5f, 8.5f, 1.5f); line(4f, 18f, 9f, 13f, 12f, 16f, 16f, 11f, 20f, 15f) } }
    val video by lazy { glyph("Video") { box(3f, 6f, 14f, 12f, 2.5f); line(17f, 9f, 21f, 7f, 21f, 17f, 17f, 15f) } }
    val web by lazy { glyph("Web") { circle(12f, 12f, 9f); line(3f, 12f, 21f, 12f); line(12f, 3f, 9f, 7f, 8f, 12f, 9f, 17f, 12f, 21f); line(12f, 3f, 15f, 7f, 16f, 12f, 15f, 17f, 12f, 21f) } }
    val reasoning by lazy { glyph("Reasoning") { circle(7f, 7f, 2f); circle(17f, 7f, 2f); circle(12f, 17f, 2f); line(8.8f, 8f, 11f, 15f); line(15.2f, 8f, 13f, 15f); line(9f, 7f, 15f, 7f) } }
    val model by lazy { glyph("Model") { box(4f, 4f, 16f, 16f, 3f); box(8f, 8f, 8f, 8f, 1.5f); line(8f, 1.5f, 8f, 4f); line(16f, 1.5f, 16f, 4f); line(8f, 20f, 8f, 22.5f); line(16f, 20f, 16f, 22.5f) } }
    val audio by lazy { glyph("Audio") { closed(4f, 9f, 8f, 9f, 13f, 5f, 13f, 19f, 8f, 15f, 4f, 15f); line(16f, 9.5f, 17f, 11f, 17f, 13f, 16f, 14.5f); line(18.5f, 7f, 20.5f, 10f, 20.5f, 14f, 18.5f, 17f) } }

    // ── FlaK glyphs: navigation and chat ───────────────────────────────────
    val chat by lazy { glyph("Chat") { closed(4f, 5f, 20f, 5f, 20f, 16f, 10f, 16f, 6f, 20f, 6f, 16f, 4f, 16f) } }
    val newChat by lazy { glyph("NewChat") { line(11f, 4f, 6f, 4f); b.quadTo(4f, 4f, 4f, 6f); line(4f, 6f, 4f, 18f); b.quadTo(4f, 20f, 6f, 20f); line(6f, 20f, 18f, 20f); b.quadTo(20f, 20f, 20f, 18f); line(20f, 18f, 20f, 13f); closed(17.5f, 3.5f, 20.5f, 6.5f, 12f, 15f, 8.5f, 15.5f, 9f, 12f) } }
    val search by lazy { glyph("Search") { circle(10.5f, 10.5f, 6.5f); line(15.5f, 15.5f, 20.5f, 20.5f) } }
    val projects by lazy { glyph("Projects") { closed(3f, 7f, 3f, 5f, 9f, 5f, 11f, 7f, 21f, 7f, 21f, 19f, 3f, 19f); line(3f, 10f, 21f, 10f) } }
    val characters by lazy { glyph("Characters") { circle(12f, 12f, 9f); circle(9f, 10f, 0.4f); circle(15f, 10f, 0.4f); line(8.5f, 14.5f); b.quadTo(12f, 17.5f, 15.5f, 14.5f) } }
    val agents by lazy { glyph("Agents") { box(4f, 7f, 16f, 12f, 3f); line(12f, 7f, 12f, 3.5f); circle(12f, 3f, 0.6f); circle(9f, 12.5f, 1f); circle(15f, 12.5f, 1f); line(9.5f, 16f, 14.5f, 16f); line(2f, 12f, 2f, 15f); line(22f, 12f, 22f, 15f) } }
    val settings by lazy { glyph("Settings") { circle(12f, 12f, 3f); circle(12f, 12f, 7.5f); line(12f, 1.8f, 12f, 4.5f); line(12f, 19.5f, 12f, 22.2f); line(1.8f, 12f, 4.5f, 12f); line(19.5f, 12f, 22.2f, 12f); line(4.8f, 4.8f, 6.7f, 6.7f); line(17.3f, 17.3f, 19.2f, 19.2f); line(4.8f, 19.2f, 6.7f, 17.3f); line(17.3f, 6.7f, 19.2f, 4.8f) } }
    val usage by lazy { glyph("Usage") { line(4f, 20f, 20f, 20f); line(7f, 16f, 7f, 11f); line(12f, 16f, 12f, 6f); line(17f, 16f, 17f, 9f) } }
    val library by lazy { glyph("Library") { box(3.5f, 4f, 4.5f, 16f, 1.2f); box(10f, 4f, 4.5f, 16f, 1.2f); closed(16.2f, 4.8f, 18.6f, 4.3f, 21.5f, 18.9f, 19.1f, 19.4f) } }
    val attach by lazy { glyph("Attach") { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) } }
    val tools by lazy { glyph("Tools") { line(4f, 7f, 14f, 7f); line(18f, 7f, 20f, 7f); circle(16f, 7f, 2f); line(4f, 17f, 6f, 17f); line(10f, 17f, 20f, 17f); circle(8f, 17f, 2f) } }
    val send by lazy { glyph("Send") { line(12f, 19f, 12f, 5f); line(6f, 11f, 12f, 5f, 18f, 11f) } }
    val stop by lazy { glyph("Stop") { box(7f, 7f, 10f, 10f, 1.5f) } }
    val pin by lazy { glyph("Pin") { closed(9f, 3f, 15f, 3f, 14f, 9f, 18f, 13f, 6f, 13f, 10f, 9f); line(12f, 13f, 12f, 21f) } }
    val key by lazy { glyph("Key") { circle(8f, 15f, 4f); line(11f, 12f, 20f, 3f); line(17f, 6f, 20f, 9f); line(15f, 8f, 17f, 10f) } }
    val menu by lazy { glyph("Menu") { line(4f, 7f, 20f, 7f); line(4f, 12f, 20f, 12f); line(4f, 17f, 20f, 17f) } }

    // ── Everything else: Material Outlined only, through the registry ─────
    val back get() = Icons.AutoMirrored.Outlined.ArrowBack
    val close get() = Icons.Outlined.Close
    val check get() = Icons.Outlined.Check
    val copy get() = Icons.Outlined.ContentCopy
    val delete get() = Icons.Outlined.Delete
    val edit get() = Icons.Outlined.Edit
    val info get() = Icons.Outlined.Info
    val more get() = Icons.Outlined.MoreVert
    val refresh get() = Icons.Outlined.Refresh
    val share get() = Icons.Outlined.Share

    /** FlaK's own glyphs, by name, for tests and previews. */
    val glyphs: Map<String, ImageVector> by lazy {
        mapOf(
            "camera" to camera, "gallery" to gallery, "files" to files, "clipboard" to clipboard, "research" to research,
            "image" to image, "video" to video, "web" to web, "reasoning" to reasoning, "model" to model, "audio" to audio,
            "chat" to chat, "newChat" to newChat, "search" to search, "projects" to projects, "characters" to characters,
            "agents" to agents, "settings" to settings, "usage" to usage, "library" to library, "attach" to attach,
            "tools" to tools, "send" to send, "stop" to stop, "pin" to pin, "key" to key, "menu" to menu,
        )
    }

    fun of(glyph: ToolGlyph): ImageVector = when (glyph) {
        ToolGlyph.CAMERA -> camera
        ToolGlyph.GALLERY -> gallery
        ToolGlyph.FILES -> files
        ToolGlyph.CLIPBOARD -> clipboard
        ToolGlyph.RESEARCH -> research
        ToolGlyph.IMAGE -> image
        ToolGlyph.VIDEO -> video
        ToolGlyph.WEB -> web
        ToolGlyph.REASONING -> reasoning
        ToolGlyph.MODEL -> model
        ToolGlyph.AUDIO -> audio
    }
}
