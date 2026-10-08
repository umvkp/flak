package dev.flak.ai.ui.components

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.mutableStateMapOf
import dev.flak.ai.R
import dev.flak.ai.data.AppLanguageSettings
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where a saved original goes: the gallery's video collection or the audio one. */
enum class SavedMedia(val collection: Uri, val folder: String) {
    VIDEO(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MOVIES + "/FlaK"),
    AUDIO(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MUSIC + "/FlaK"),
}

/**
 * Saves the ORIGINAL file (never re-encoded) through MediaStore: pending insert → copy with progress
 * → finalize, so other apps see it only when it is complete. One save per file at a time: the card
 * and the full-screen player share [progress], and a second tap while it runs does nothing.
 */
object MediaSaver {
    /** Path → copied fraction (0..1) while a save runs. */
    val progress = mutableStateMapOf<String, Float>()

    sealed interface Result {
        data class Saved(val uri: Uri) : Result
        data object AlreadyRunning : Result
        data class Failed(val error: Throwable) : Result
    }

    /** [open] replaces the gallery's output stream (tests: a failing or blocking write). */
    suspend fun save(context: Context, file: File, mime: String, kind: SavedMedia, name: String = file.name,
        open: ((Uri) -> java.io.OutputStream?)? = null): Result {
        val key = file.absolutePath
        synchronized(progress) {
            if (key in progress) return Result.AlreadyRunning
            progress[key] = 0f
        }
        return try {
            Result.Saved(copy(context, file, mime, kind, name, open) { fraction -> progress[key] = fraction })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Failed(e)
        } finally {
            synchronized(progress) { progress.remove(key) }
        }
    }

    private suspend fun copy(context: Context, file: File, mime: String, kind: SavedMedia, name: String,
        open: ((Uri) -> java.io.OutputStream?)?, onProgress: (Float) -> Unit): Uri =
        withContext(Dispatchers.IO) {
            require(file.isFile && file.length() > 0) { AppLanguageSettings.text(context, R.string.common_media_file_missing) }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, kind.folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            // The application's resolver: a save outlives the screen that started it.
            val resolver = context.applicationContext.contentResolver
            val uri = resolver.insert(kind.collection, values) ?: error(AppLanguageSettings.text(context, R.string.common_mediastore_unavailable))
            try {
                val total = file.length()
                var written = 0L
                ((if (open != null) open(uri) else resolver.openOutputStream(uri)) ?: error(AppLanguageSettings.text(context, R.string.common_gallery_open_failed))).use { out ->
                    file.inputStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            written += n
                            onProgress((written.toDouble() / total).toFloat().coerceIn(0f, 1f))
                        }
                    }
                }
                require(written == total) { AppLanguageSettings.text(context, R.string.common_write_incomplete) }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                require(resolver.update(uri, values, null, null) == 1) { AppLanguageSettings.text(context, R.string.common_mediastore_incomplete) }
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            uri
        }
}
