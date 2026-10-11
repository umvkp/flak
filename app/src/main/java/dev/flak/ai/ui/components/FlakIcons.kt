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
        /** An open elliptic arc from (x1, y1) to (x2, y2). */
        fun arc(x1: Float, y1: Float, x2: Float, y2: Float, rx: Float, ry: Float, sweep: Boolean = true) {
            b.moveTo(x1, y1); b.arcTo(rx, ry, 0f, false, sweep, x2, y2)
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

    // ── FlaK glyphs: settings and its sub-screens (FlaK 4.0) ───────────────
    val palette by lazy { glyph("Palette") { arc(12f, 21f, 12f, 3f, 9f, 9f); b.arcTo(9f, 9f, 0f, false, true, 21f, 12f); b.quadTo(21f, 15f, 18f, 15f); line(18f, 15f, 16f, 15f); b.quadTo(14f, 15f, 14f, 17f); b.quadTo(14f, 18.5f, 15f, 19.2f); b.quadTo(15.6f, 21f, 12f, 21f); circle(7.5f, 12f, 1.1f); circle(9.5f, 7.5f, 1.1f); circle(14.5f, 7.5f, 1.1f) } }
    val modules by lazy { glyph("Modules") { box(3.5f, 3.5f, 7f, 7f, 1.6f); box(13.5f, 3.5f, 7f, 7f, 1.6f); box(3.5f, 13.5f, 7f, 7f, 1.6f); line(17f, 14f, 17f, 20f); line(14f, 17f, 20f, 17f) } }
    val connectors by lazy { glyph("Connectors") { circle(6f, 12f, 2.5f); circle(18f, 6f, 2.5f); circle(18f, 18f, 2.5f); line(8.3f, 11f, 15.7f, 7f); line(8.3f, 13f, 15.7f, 17f) } }
    val storage by lazy { glyph("Storage") { arc(5f, 6f, 19f, 6f, 7f, 2.6f); arc(19f, 6f, 5f, 6f, 7f, 2.6f); line(5f, 6f, 5f, 18f); line(19f, 6f, 19f, 18f); arc(5f, 12f, 19f, 12f, 7f, 2.6f, sweep = false); arc(5f, 18f, 19f, 18f, 7f, 2.6f, sweep = false) } }
    val shield by lazy { glyph("Shield") { line(12f, 3f, 19.5f, 6f, 19.5f, 11f); b.quadTo(19.5f, 17.5f, 12f, 21f); b.quadTo(4.5f, 17.5f, 4.5f, 11f); line(4.5f, 11f, 4.5f, 6f, 12f, 3f); line(9f, 12f, 11.2f, 14.2f, 15.2f, 10f) } }
    val trash by lazy { glyph("Trash") { line(4f, 7f, 20f, 7f); line(9f, 7f, 9f, 4f, 15f, 4f, 15f, 7f); closed(6f, 7f, 7f, 20f, 17f, 20f, 18f, 7f); line(10f, 11f, 10f, 16f); line(14f, 11f, 14f, 16f) } }
    val flask by lazy { glyph("Flask") { line(9f, 3f, 15f, 3f); closed(10f, 3f, 10f, 9.5f, 4.5f, 19.5f, 19.5f, 19.5f, 14f, 9.5f, 14f, 3f); line(7.2f, 14.5f, 16.8f, 14.5f) } }
    val phone by lazy { glyph("Phone") { box(6.5f, 2.5f, 11f, 19f, 2.5f); line(10.5f, 18.5f, 13.5f, 18.5f) } }
    val code by lazy { glyph("Code") { line(8f, 7f, 3f, 12f, 8f, 17f); line(16f, 7f, 21f, 12f, 16f, 17f); line(13.8f, 5f, 10.2f, 19f) } }
    val about by lazy { glyph("About") { circle(12f, 12f, 9f); line(12f, 11f, 12f, 16.5f); circle(12f, 7.8f, 0.4f) } }
    val upload by lazy { glyph("Upload") { line(12f, 15f, 12f, 4f); line(7.5f, 8.5f, 12f, 4f, 16.5f, 8.5f); line(4f, 15f, 4f, 19f, 20f, 19f, 20f, 15f) } }
    val download by lazy { glyph("Download") { line(12f, 4f, 12f, 15f); line(7.5f, 10.5f, 12f, 15f, 16.5f, 10.5f); line(4f, 15f, 4f, 19f, 20f, 19f, 20f, 15f) } }
    val copyGlyph by lazy { glyph("Copy") { box(8f, 8f, 12f, 12f, 2f); line(16f, 8f, 16f, 5.5f); b.quadTo(16f, 4f, 14.5f, 4f); line(14.5f, 4f, 5.5f, 4f); b.quadTo(4f, 4f, 4f, 5.5f); line(4f, 5.5f, 4f, 14.5f); b.quadTo(4f, 16f, 5.5f, 16f); line(5.5f, 16f, 8f, 16f) } }
    val refreshGlyph by lazy { glyph("Refresh") { arc(19.5f, 12f, 6.4f, 17.5f, 7.5f, 7.5f); arc(4.5f, 12f, 17.6f, 6.5f, 7.5f, 7.5f); line(17.6f, 3f, 17.6f, 6.5f, 14f, 6.5f); line(6.4f, 21f, 6.4f, 17.5f, 10f, 17.5f) } }
    val shareGlyph by lazy { glyph("Share") { circle(18f, 5.5f, 2.5f); circle(6f, 12f, 2.5f); circle(18f, 18.5f, 2.5f); line(8.2f, 10.8f, 15.8f, 6.7f); line(8.2f, 13.2f, 15.8f, 17.3f) } }
    val history by lazy { glyph("History") { circle(12f, 12f, 9f); line(12f, 7f, 12f, 12f, 15.5f, 14f) } }
    val add by lazy { glyph("Add") { circle(12f, 12f, 9f); line(12f, 8f, 12f, 16f); line(8f, 12f, 16f, 12f) } }
    val link by lazy { glyph("Link") { line(10f, 14f, 14f, 10f); line(11f, 7f, 13f, 5f); b.quadTo(16f, 2f, 19f, 5f); b.quadTo(22f, 8f, 19f, 11f); line(19f, 11f, 17f, 13f); line(13f, 17f, 11f, 19f); b.quadTo(8f, 22f, 5f, 19f); b.quadTo(2f, 16f, 5f, 13f); line(5f, 13f, 7f, 11f) } }
    val unlink by lazy { glyph("Unlink") { line(11f, 7f, 13f, 5f); b.quadTo(16f, 2f, 19f, 5f); b.quadTo(22f, 8f, 19f, 11f); line(19f, 11f, 17f, 13f); line(13f, 17f, 11f, 19f); b.quadTo(8f, 22f, 5f, 19f); b.quadTo(2f, 16f, 5f, 13f); line(5f, 13f, 7f, 11f); line(4f, 4f, 20f, 20f) } }
    val person by lazy { glyph("Person") { circle(12f, 8f, 3.8f); line(5f, 20f); b.quadTo(5f, 13.5f, 12f, 13.5f); b.quadTo(19f, 13.5f, 19f, 20f) } }
    val document by lazy { glyph("Document") { closed(6f, 3f, 14f, 3f, 18f, 7f, 18f, 21f, 6f, 21f); line(14f, 3f, 14f, 7f, 18f, 7f); line(9f, 12f, 15f, 12f); line(9f, 16f, 15f, 16f) } }
    val table by lazy { glyph("Table") { box(3.5f, 4.5f, 17f, 15f, 2f); line(3.5f, 9.5f, 20.5f, 9.5f); line(3.5f, 14.5f, 20.5f, 14.5f); line(10f, 9.5f, 10f, 19.5f) } }
    val folder by lazy { glyph("Folder") { closed(3f, 6f, 3f, 5f, 9f, 5f, 11f, 7f, 21f, 7f, 21f, 19f, 3f, 19f) } }
    val memory by lazy { glyph("Memory") { arc(12f, 5f, 12f, 19f, 7f, 7f, sweep = false); arc(12f, 5f, 12f, 19f, 7f, 7f); line(12f, 5f, 12f, 19f); line(8f, 10f, 10f, 10f); line(14f, 14f, 16f, 14f) } }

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
            "palette" to palette, "modules" to modules, "connectors" to connectors, "storage" to storage, "shield" to shield,
            "trash" to trash, "flask" to flask, "phone" to phone, "code" to code, "about" to about, "upload" to upload,
            "download" to download, "copy" to copyGlyph, "refresh" to refreshGlyph, "share" to shareGlyph, "history" to history,
            "add" to add, "link" to link, "unlink" to unlink, "person" to person, "document" to document, "table" to table,
            "folder" to folder, "memory" to memory,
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
