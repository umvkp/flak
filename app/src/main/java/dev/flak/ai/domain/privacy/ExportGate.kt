package dev.flak.ai.domain.privacy

import android.content.Context
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The user chose not to hand on a file that could not be cleaned: nothing left FlaK, nothing to report. */
class ExportDeclined : Exception()

/**
 * Every file that leaves FlaK (the share sheet, «Зберегти як…», the gallery) passes here: with «Очищати експортовані файли» on it
 * leaves as a cleaned copy in the cache, never FlaK's own file. A file that cannot be cleaned is not handed on by itself: the user
 * is asked ([asks], drawn by the shell) in the words of what they did — share or save ([Ask.save]) — and only their «…без очищення»
 * hands on the original.
 */
object ExportGate {
    class Ask(val name: String, val reason: MetadataNotRemoved.Reason, internal val answer: CompletableDeferred<Boolean>, val save: Boolean = false) {
        fun share() = answer.complete(true)
        fun cancel() = answer.complete(false)
    }

    private val _asks = MutableStateFlow<Ask?>(null)
    val asks: StateFlow<Ask?> = _asks.asStateFlow()

    private val _results = MutableSharedFlow<MetadataReport>(extraBufferCapacity = 4)

    /** Reports to show when «Показувати результат очищення» is on. */
    val results: SharedFlow<MetadataReport> = _results.asSharedFlow()

    private val one = Mutex()

    /** The file to hand on, or null when the user chose not to share or save it ([save]: the file goes to the gallery or a place they picked). */
    suspend fun prepare(context: Context, file: File, name: String = file.name, save: Boolean = false): File? {
        if (!file.isFile) return file
        val cleanName = dev.flak.ai.domain.files.FileNames.clean(File(name).name).ifBlank { "export" }
        val kind = withContext(Dispatchers.IO) { MetadataSanitizer.kind(file, cleanName) }
        if (!MetadataPolicy.forExport(kind)) return file
        val dir = File(context.cacheDir, "exports/clean/${java.util.UUID.randomUUID()}")
        val target = File(dir, cleanName)
        require(target.canonicalFile.parentFile == dir.canonicalFile) { "Invalid export name" }
        return try {
            val report = withContext(Dispatchers.IO) { MetadataSanitizer.cleanFile(file, target, cleanName) }
            if (MetadataPolicy.showResult) _results.tryEmit(report)
            target
        } catch (e: MetadataNotRemoved) {
            if (ask(cleanName, e.reason, save)) file else null
        }
    }

    /** FlaK's own rendered bytes on their way to a place the user picked; bytes that cannot be cleaned are asked about too. */
    suspend fun prepare(bytes: ByteArray, name: String): ByteArray? {
        val kind = MetadataSanitizer.detect(bytes.copyOfRange(0, minOf(bytes.size, 4096)), name).kind
        if (!MetadataPolicy.forExport(kind)) return bytes
        return try {
            val cleaned = withContext(Dispatchers.Default) { MetadataSanitizer.cleanBytes(bytes, name) }
            if (MetadataPolicy.showResult) _results.tryEmit(cleaned.report)
            cleaned.bytes
        } catch (e: MetadataNotRemoved) {
            if (ask(name, e.reason, save = true)) bytes else null
        }
    }

    private suspend fun ask(name: String, reason: MetadataNotRemoved.Reason, save: Boolean): Boolean = one.withLock {
        val ask = Ask(name, reason, CompletableDeferred(), save)
        _asks.value = ask
        try { ask.answer.await() } finally { _asks.value = null }
    }
}
