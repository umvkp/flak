package dev.flak.ai.domain

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.BuildConfig
import dev.flak.ai.data.Preferences
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * What this APK is. Every value comes from the Android build configuration generated from
 * `version.properties` (versionName, versionCode, release status) and the build itself (commit,
 * build type, date) — nothing is written into the UI by hand.
 */
data class BuildInfo(
    val appName: String,
    val versionName: String,
    val versionCode: Int,
    val status: String,
    val commit: String,
    val buildType: String,
    val buildDate: String,
    val android: String,
    val device: String,
) {
    /** "0.9.0-dev.8 (11)" */
    val version get() = "$versionName ($versionCode)"

    /** "FlaK 0.9.0-dev.8 (11)" — what "Копіювати версію" puts on the clipboard. */
    val short get() = "$appName $version"

    /**
     * Text for a bug report. Only build and device facts plus the optional [extra] lines the caller
     * adds (provider names, chosen models) — never API keys, headers or conversation content.
     */
    fun diagnostics(extra: List<String> = emptyList()) =
        buildString {
            appendLine(short)
            appendLine("Version: $versionName")
            appendLine("Build: $versionCode")
            appendLine("Commit: $commit")
            appendLine("Build type: $buildType")
            appendLine("Build date: $buildDate")
            appendLine("Status: $status")
            appendLine("Android: $android")
            appendLine("Device: $device")
            extra.forEach { appendLine(it) }
        }.trimEnd()

    companion object {
        fun current(): BuildInfo =
            BuildInfo(
                appName = BuildConfig.APP_NAME,
                versionName = BuildConfig.VERSION_NAME,
                versionCode = BuildConfig.VERSION_CODE,
                status = BuildConfig.RELEASE_STATUS,
                commit = BuildConfig.GIT_SHA,
                buildType = BuildConfig.BUILD_TYPE.replaceFirstChar { it.uppercase() },
                buildDate = BuildConfig.BUILD_DATE,
                android = "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
                device =
                    listOf(android.os.Build.MANUFACTURER.orEmpty(), android.os.Build.MODEL.orEmpty())
                        .filter { it.isNotBlank() }
                        .let { parts -> if (parts.size == 2 && parts[1].startsWith(parts[0], ignoreCase = true)) listOf(parts[1]) else parts }
                        .joinToString(" ")
                        .ifBlank { "unknown" },
            )
    }
}

/** One version's notes from RELEASE_NOTES.md (`# FlaK 0.9.0 Dev 8` followed by lines). */
data class ReleaseNote(val title: String, val lines: List<String>, val rawLines: List<String> = lines) {
    val items get() = lines.filter { it.startsWith("- ") }.map { it.removePrefix("- ").trim() }
}

object ReleaseNotes {
    /** RELEASE_NOTES.md is bundled into the APK assets under this name at build time. */
    const val ASSET = "release_notes.md"

    fun parse(markdown: String): List<ReleaseNote> {
        val out = mutableListOf<ReleaseNote>()
        var title: String? = null
        val lines = mutableListOf<String>()
        val rawLines = mutableListOf<String>()
        fun flush() {
            title?.let {
                val startDrop = lines.indexOfFirst { l -> l.isNotBlank() }.let { i -> if (i < 0) lines.size else i }
                val endDrop = (lines.size - 1 - lines.indexOfLast { l -> l.isNotBlank() }).let { d -> if (startDrop == lines.size) 0 else d }
                val cleanPlain = lines.subList(startDrop, lines.size - endDrop).toList()
                val cleanRaw = rawLines.subList(startDrop, rawLines.size - endDrop).toList()
                out += ReleaseNote(it, cleanPlain, cleanRaw)
            }
            lines.clear()
            rawLines.clear()
        }
        markdown.lineSequence().forEach { raw ->
            val line = raw.trimEnd()
            when {
                line.startsWith("# ") -> {
                    flush()
                    title = line.removePrefix("# ").trim()
                }
                // A rule between versions («---») separates them; it is no line of either.
                THEMATIC_BREAK.matches(line) -> Unit
                title != null -> {
                    rawLines += line
                    lines += plain(line)
                }
            }
        }
        flush()
        return out
    }

    private val THEMATIC_BREAK = Regex("""^ {0,3}(?:(?:-[ \t]*){3,}|(?:\*[ \t]*){3,}|(?:_[ \t]*){3,})$""")

    /** Notes are shown as plain text: Markdown emphasis and code marks are dropped. */
    fun plain(line: String) = line.replace("**", "").replace("`", "")

    /** The section whose heading is the app's display name ("FlaK 0.9.0 Dev 8"). */
    fun forVersion(notes: List<ReleaseNote>, displayName: String) = notes.firstOrNull { it.title.equals(displayName, ignoreCase = true) }

    /** The notes in the app's language ([ASSET] with `.<lang>` before `.md`), each version missing there in Ukrainian (ARC-02). */
    fun asset(language: String) = if (language == "uk") ASSET else ASSET.removeSuffix(".md") + ".$language.md"

    fun merged(own: List<ReleaseNote>, ukrainian: List<ReleaseNote>): List<ReleaseNote> {
        if (own.isEmpty()) return ukrainian
        val titles = own.map { it.title.lowercase() }.toSet()
        return own + ukrainian.filter { it.title.lowercase() !in titles }
    }

    /**
     * ARC-03 (audit 9.5.0): every version since the one whose notes were last seen ([seen] is its versionName), newest first, at most
     * [MAX_UNSEEN]; only the installed one when the seen one is not in the file. Updated from 9.3.28 to 9.5.0, the user was shown 9.5.0 alone.
     */
    fun since(notes: List<ReleaseNote>, current: ReleaseNote, seen: String?): List<ReleaseNote> {
        val from = notes.indexOf(current).takeIf { it >= 0 } ?: return listOf(current)
        fun key(v: String) = v.lowercase().removePrefix("flak").replace(Regex("[^a-z0-9]"), "")
        val until = seen?.takeIf { it.isNotBlank() }?.let { s -> notes.indexOfFirst { key(it.title) == key(s) } }?.takeIf { it > from } ?: return listOf(current)
        return notes.subList(from, until).take(MAX_UNSEEN)
    }

    const val MAX_UNSEEN = 5
}

@Singleton
class AppInfo @Inject constructor(@ApplicationContext private val context: Context, private val prefs: Preferences) {
    val build: BuildInfo = BuildInfo.current()

    val notes: List<ReleaseNote> by lazy {
        fun read(name: String) = runCatching { context.assets.open(name).bufferedReader().use { it.readText() } }.map(ReleaseNotes::parse).getOrDefault(emptyList())
        val language = dev.flak.ai.data.AppLanguageSettings.resolved(context).language
        val ukrainian = read(ReleaseNotes.ASSET)
        if (language == "uk") ukrainian else ReleaseNotes.merged(read(ReleaseNotes.asset(language)), ukrainian)
    }

    /** Notes of the installed version, or null when the build has none. */
    val currentNotes: ReleaseNote? get() = ReleaseNotes.forVersion(notes, BuildConfig.DISPLAY_NAME)

    /**
     * The installed version's notes, and those of the versions skipped since the last seen ones (ARC-03), if the user has not
     * seen them since an update; null on a fresh install (nothing "new" there) and once they were shown.
     */
    suspend fun unseenNotes(): List<ReleaseNote>? {
        val seen = prefs.values.first()[SEEN_KEY]
        if (seen == build.versionName) return null
        val updated = !seen.isNullOrBlank() || runCatching { context.packageManager.getPackageInfo(context.packageName, 0).let { it.lastUpdateTime > it.firstInstallTime } }.getOrDefault(false)
        val current = currentNotes
        if (!updated || current == null) {
            markSeen()
            return null
        }
        return ReleaseNotes.since(notes, current, seen)
    }

    suspend fun markSeen() = prefs.set(SEEN_KEY, build.versionName)

    companion object {
        /** versionName whose "Що нового" the user has already seen. */
        const val SEEN_KEY = "whatsNewSeen"
    }
}
