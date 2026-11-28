package dev.flak.ai.domain.character

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import dev.flak.ai.data.uid
import dev.flak.ai.domain.readBounded
import dev.flak.ai.network.ImageInput
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Presentation-only avatar bytes. Character identity references are never modified here. */
object CharacterAvatarStore {
    private const val PREFIX = "avatar:"
    private const val MAX_BYTES = 8 * 1024 * 1024

    fun path(value: String): String? = value.takeIf { it.startsWith(PREFIX) }
        ?.removePrefix(PREFIX)?.takeIf { File(it).isFile }

    suspend fun prepare(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBounded(MAX_BYTES) }
            ?: throw IllegalArgumentException("Не вдалося прочитати фото")
        prepareBytes(context, bytes)
    }

    suspend fun prepareReference(context: Context, source: File): String = withContext(Dispatchers.IO) {
        if (!source.isFile || source.length() !in 1..MAX_BYTES.toLong()) throw IllegalArgumentException("Референс недоступний або завеликий")
        prepareBytes(context, source.readBytes())
    }

    private fun prepareBytes(context: Context, bytes: ByteArray): String {
        val mime = ImageInput.sniff(bytes.copyOf(minOf(16, bytes.size)))
        if (mime !in CharacterReferenceStore.IMAGE_TYPES) throw IllegalArgumentException("Потрібне фото JPG, PNG або WEBP")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) throw IllegalArgumentException("Фото має непідтримуваний розмір")
        val ext = when (mime) { "image/jpeg" -> "jpg"; "image/webp" -> "webp"; else -> "png" }
        val file = File(context.cacheDir, "avatar-${uid()}.$ext")
        file.writeBytes(bytes)
        return PREFIX + file.absolutePath
    }

    suspend fun persist(context: Context, value: String): String = withContext(Dispatchers.IO) {
        val source = path(value) ?: return@withContext value
        val file = File(source)
        if (!file.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator)) return@withContext value
        val dir = File(context.filesDir, "character-avatars").apply { mkdirs() }
        val destination = File(dir, "${uid()}.${file.extension}")
        file.copyTo(destination)
        runCatching { file.delete() }
        PREFIX + destination.absolutePath
    }
}
