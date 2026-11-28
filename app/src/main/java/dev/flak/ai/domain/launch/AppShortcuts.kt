package dev.flak.ai.domain.launch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import dev.flak.ai.data.Character

/**
 * LAUNCH-01: the characters on the launcher icon's long press. The fixed actions (new chat, temporary chat, dictation, camera) are
 * `res/xml/shortcuts.xml`; a character is added when the user opens her chat, the most recent first, and goes when she is deleted.
 * With the app lock on, no name or face of a character is shown outside FlaK: none is added and those there go (as notifications
 * are secret then).
 */
object AppShortcuts {
    private const val PREFIX = "character:"

    fun id(characterId: String) = PREFIX + characterId

    fun used(context: Context, character: Character, locked: Boolean) {
        if (locked) return removeAllCharacters(context)
        runCatching {
            val info = ShortcutInfoCompat.Builder(context, id(character.id))
                .setShortLabel(character.name.ifBlank { "FlaK" }.take(SHORT_LABEL))
                .setLongLabel(character.name.ifBlank { "FlaK" }.take(LONG_LABEL))
                .setIcon(IconCompat.createWithAdaptiveBitmap(icon(character)))
                .setIntent(Launches.characterIntent(context, character.id))
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(context, info)
        }
    }

    fun removeCharacter(context: Context, characterId: String) {
        runCatching { ShortcutManagerCompat.removeLongLivedShortcuts(context, listOf(id(characterId))) }
        runCatching { ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(id(characterId))) }
    }

    fun removeAllCharacters(context: Context) {
        val ids = runCatching { ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }.filter { it.startsWith(PREFIX) } }.getOrDefault(emptyList())
        if (ids.isEmpty()) return
        runCatching { ShortcutManagerCompat.removeLongLivedShortcuts(context, ids) }
        runCatching { ShortcutManagerCompat.removeDynamicShortcuts(context, ids) }
    }

    private const val SHORT_LABEL = 10
    private const val LONG_LABEL = 25

    /** An adaptive icon (108 dp, the face in its middle 72): her photo when she has one, else her glyph or initial. */
    private fun icon(character: Character): Bitmap {
        val size = 216
        val out = androidx.core.graphics.createBitmap(size, size)
        val canvas = Canvas(out)
        val photo = character.avatar.takeIf { it.startsWith("avatar:") }?.removePrefix("avatar:")
            ?.let { path -> runCatching { BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 4 }) }.getOrNull() }
        if (photo != null) {
            val side = minOf(photo.width, photo.height)
            val src = Rect((photo.width - side) / 2, (photo.height - side) / 2, (photo.width + side) / 2, (photo.height + side) / 2)
            canvas.drawBitmap(photo, src, RectF(0f, 0f, size.toFloat(), size.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
            photo.recycle()
            return out
        }
        canvas.drawColor(BACKGROUND)
        val glyph = character.avatar.takeIf { it.isNotBlank() && !it.startsWith("avatar:") } ?: character.name.take(1).uppercase().ifBlank { "F" }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; textAlign = Paint.Align.CENTER; textSize = size * 0.34f }
        val y = size / 2f - (paint.descent() + paint.ascent()) / 2
        canvas.drawText(glyph, size / 2f, y, paint)
        return out
    }

    // FlaK's brand pair (colors.xml): the mark's ink on paper.
    private const val BACKGROUND = 0xFFFFFFFF.toInt()
    private const val INK = 0xFF0A0A0A.toInt()
}
