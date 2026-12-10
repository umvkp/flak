package dev.flak.ai

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PRIV-01: RELEASE_NOTES.md goes whole into every APK (Settings → «Усі зміни»), so it never holds a home path, an e-mail
 * address or a device serial; until 8.2.9 every published APK carried them. `bundleReleaseNotes` checks the same and,
 * with the developer's own list outside the repository, the names it guards.
 */
class ReleaseNotesPrivacyTest {
    @Test fun theNotesEveryApkCarriesHoldNoPrivateData() {
        // ARC-02: the notes in English and Russian go into every APK too.
        val notes = listOf("RELEASE_NOTES.md", "RELEASE_NOTES.en.md", "RELEASE_NOTES.ru.md").flatMap { java.io.File("../$it").readLines() }
        val leaks = listOf(
            Regex("""(?:/Users|/home)/[A-Za-z]"""),
            Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}"""),
            Regex("""(?:ANDROID_SERIAL=|adb -s )(?!\$)\S"""),
        )
        val found = notes.withIndex().filter { (_, line) -> leaks.any { it.containsMatchIn(line) } }.map { it.index + 1 }
        assertTrue("RELEASE_NOTES.md lines with private data: $found", found.isEmpty())
    }
}
