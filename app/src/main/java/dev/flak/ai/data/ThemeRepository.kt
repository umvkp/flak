package dev.flak.ai.data

import android.content.Context
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.domain.theme.ThemeFormatException
import dev.flak.ai.domain.theme.ThemePackage
import dev.flak.ai.domain.theme.ThemeSpec
import java.io.File
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface ThemeImportResult {
    data class Installed(val theme: ThemeSpec, val updated: Boolean) : ThemeImportResult
    data class Duplicate(val existing: ThemeSpec, val candidate: ThemeSpec) : ThemeImportResult
    data class Unchanged(val theme: ThemeSpec) : ThemeImportResult
}

/** The normalized, validated document is the registry and the installed asset in one atomic file. */
class ThemeStore(private val directory: File, private val stagingDirectory: File) {
    private val current = MutableStateFlow(load())
    val themes: StateFlow<Map<String, ThemeSpec>> = current

    fun get(id: String): ThemeSpec? = current.value[id]

    @Synchronized
    fun import(source: InputStream, displayName: String, replace: Boolean = false, now: Long = System.currentTimeMillis()): ThemeImportResult {
        stagingDirectory.mkdirs()
        val stage = File.createTempFile("theme-", ".flaktheme", stagingDirectory)
        try {
            stage.outputStream().use { output ->
                source.use { input ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > ThemePackage.MAX_PACKAGE_BYTES) throw ThemeFormatException(dev.flak.ai.R.string.theme_err_too_large)
                        output.write(buffer, 0, n)
                    }
                }
            }
            val candidate = ThemePackage.parse(stage, displayName)
            val existing = current.value[candidate.id]
            if (existing != null) {
                if (existing.version == candidate.version && existing.contentHash == candidate.contentHash) return ThemeImportResult.Unchanged(existing)
                if (!replace) return ThemeImportResult.Duplicate(existing, candidate)
            } else if (current.value.size >= ThemePackage.MAX_THEMES) throw ThemeFormatException(dev.flak.ai.R.string.theme_err_limit)
            val installed = candidate.copy(importedAt = now)
            directory.mkdirs()
            val atomic = AtomicFile(fileFor(installed.id))
            val bytes = ThemePackage.storedBytes(installed)
            var stream: java.io.FileOutputStream? = null
            try {
                stream = atomic.startWrite()
                stream.write(bytes)
                atomic.finishWrite(stream)
            } catch (e: Exception) {
                stream?.let(atomic::failWrite)
                throw e
            }
            current.value = current.value + (installed.id to installed)
            return ThemeImportResult.Installed(installed, existing != null)
        } finally {
            stage.delete()
        }
    }

    @Synchronized
    fun delete(id: String): Boolean {
        if (dev.flak.ai.domain.theme.BuiltinThemes.isBuiltin(id) || id !in current.value) return false
        AtomicFile(fileFor(id)).delete()
        if (fileFor(id).exists()) throw java.io.IOException("Не вдалося видалити тему")
        current.value = current.value - id
        return true
    }

    /** Read only normalized bounded records; never re-open imported ZIPs during UI rendering. */
    private fun load(): Map<String, ThemeSpec> {
        if (!directory.isDirectory) return emptyMap()
        return directory.listFiles().orEmpty().asSequence()
            .filter { (it.name.endsWith(".json") || it.name.endsWith(".json.bak")) && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .map { File(directory, it.name.removeSuffix(".bak")) }
            .distinctBy { it.name }
            .filter { !java.nio.file.Files.isSymbolicLink(it.toPath()) && !java.nio.file.Files.isSymbolicLink(File("${it.path}.bak").toPath()) }
            .mapNotNull { file ->
                runCatching {
                    val backup = File("${file.path}.bak")
                    val candidate = if (backup.exists()) backup else file
                    if (candidate.length() !in 1..ThemePackage.MAX_TOTAL_BYTES.toLong()) return@runCatching null
                    val bytes = AtomicFile(file).readFully() // AtomicFile restores a valid .bak after interrupted update.
                    if (bytes.size !in 1..ThemePackage.MAX_TOTAL_BYTES) return@runCatching null
                    ThemePackage.readStored(bytes).takeIf { file.name == "${it.id}.json" }
                }.getOrNull()
            }
            .take(ThemePackage.MAX_THEMES)
            .associateBy { it.id }
    }

    private fun fileFor(id: String): File = File(directory, "$id.json")
}

@Singleton
class ThemeRepository @Inject constructor(@ApplicationContext context: Context, private val prefs: Preferences) {
    private val store = ThemeStore(File(context.filesDir, "themes-v1"), File(context.cacheDir, "theme-staging"))
    private val selectionMutex = Mutex()
    val themes: StateFlow<Map<String, ThemeSpec>> = store.themes

    fun get(id: String): ThemeSpec? = store.get(id)
    fun available(id: String): Boolean = dev.flak.ai.domain.theme.BuiltinThemes.isBuiltin(id) || store.get(id) != null

    suspend fun import(source: InputStream, displayName: String, replace: Boolean = false): ThemeImportResult =
        withContext(Dispatchers.IO) { store.import(source, displayName, replace) }

    suspend fun select(id: String): Boolean = selectionMutex.withLock {
        if (!available(id)) return@withLock false
        prefs.set("palette", id)
        true
    }

    suspend fun recoverSelection(id: String): String = selectionMutex.withLock {
        if (available(id)) return@withLock id
        prefs.set("palette", "Default")
        "Default"
    }

    suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        selectionMutex.withLock {
            if (dev.flak.ai.domain.theme.BuiltinThemes.isBuiltin(id) || store.get(id) == null) return@withLock false
            if (prefs.values.first()["palette"] == id) prefs.set("palette", "Default")
            store.delete(id)
        }
    }
}
