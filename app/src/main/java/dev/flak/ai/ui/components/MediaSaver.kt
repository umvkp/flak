package dev.flak.ai.ui.components

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.Snapshot
import dev.flak.ai.R
import dev.flak.ai.data.AppLanguageSettings
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Where a saved original goes: the gallery's video collection or the audio one. */
enum class SavedMedia(val collection: Uri, val folder: String) {
    VIDEO(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MOVIES + "/FlaK"),
    AUDIO(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MUSIC + "/FlaK"),
}

/**
 * Saves the file (never re-encoded; its metadata cleaned through ExportGate) through MediaStore: pending insert → copy with progress
 * → finalize, so other apps see it only when it is complete. One save per file at a time: the card
 * and the full-screen player share [progress], and a second tap while it runs does nothing.
 */
object MediaSaver {
    /** Path → copied fraction (0..1) while a save runs. Serialized in a mutable snapshot so SnapshotState stays consistent off-Main without blocking on the Main looper. */
    val progress = mutableStateMapOf<String, Float>()
    private val activeKeys = ConcurrentHashMap.newKeySet<String>()

    private fun updateProgress(key: String, fraction: Float?) {
        synchronized(progress) {
            Snapshot.withMutableSnapshot {
                if (fraction == null) progress.remove(key) else progress[key] = fraction
            }
        }
    }

    sealed interface Result {
        data class Saved(val uri: Uri) : Result
        data object AlreadyRunning : Result
        /** A file that could not be cleaned of its metadata, and the user chose not to save it as it is. */
        data object Declined : Result
        data class Failed(val error: Throwable) : Result
    }

    /** [open] replaces the gallery's output stream (tests: a failing or blocking write). */
    suspend fun save(context: Context, file: File, mime: String, kind: SavedMedia, name: String = file.name,
        open: ((Uri) -> java.io.OutputStream?)? = null): Result {
        val key = file.absolutePath
        if (!activeKeys.add(key)) return Result.AlreadyRunning
        updateProgress(key, 0f)
        return try {
            // The user, 2026-11-11: «метадані мають чиститися і при отриманні і збереженні»: the gallery gets a cleaned copy.
            val source = dev.flak.ai.domain.privacy.ExportGate.prepare(context, file, name, save = true) ?: return Result.Declined
            try {
                Result.Saved(copy(context, source, mime, kind, name, open) { fraction ->
                    updateProgress(key, fraction)
                })
            } finally {
                if (source != file) runCatching { source.parentFile?.deleteRecursively() }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Failed(e)
        } finally {
            activeKeys.remove(key)
            updateProgress(key, null)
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
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            written += n
                            onProgress((written.toDouble() / total).toFloat().coerceIn(0f, 1f))
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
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
