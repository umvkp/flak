package dev.flak.ai.domain.launch

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build

/**
 * LAUNCH-01: what FlaK is opened for from outside its own screens — the home screen widget, a launcher shortcut, or another
 * app's «Поділитися». The one reader of such an intent ([parse]); the shell opens the chat and the composer does the rest
 * through the chat's own launchers (camera, gallery, files, dictation) and its own draft and attachments. Never a second path.
 */
sealed interface Launch {
    /** A new main chat ready for [action]; [TEMPORARY][Action.TEMPORARY] opens a new temporary chat instead. */
    data class Open(val action: Action) : Launch

    /** The character's latest chat (as the character list's chat button, CHAT-03). */
    data class Character(val id: String) : Launch

    /** What another app shared: its text goes into a new main chat's draft, its files are attached. Nothing is sent. */
    data class Shared(val text: String, val uris: List<Uri>) : Launch

    enum class Action(val key: String) {
        ASK("ask"), TEMPORARY("temporary"), VOICE("voice"), CAMERA("camera"), GALLERY("gallery"), FILE("file");

        companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } }
    }
}

/** What the composer of the chat just opened does for a [Launch] (consumed once by the chat screen). */
sealed interface ComposerLaunch {
    data class Act(val action: Launch.Action) : ComposerLaunch
    data class Fill(val text: String, val uris: List<Uri>) : ComposerLaunch
}

object Launches {
    const val ACTION = "dev.flak.ai.action.LAUNCH"
    const val EXTRA_WHAT = "dev.flak.ai.extra.WHAT"
    const val EXTRA_CHARACTER = "dev.flak.ai.extra.CHARACTER"

    /** At most as many files as a message takes; the rest of a share is not read. */
    const val MAX_SHARED = 10

    /** How much shared text reaches the draft. */
    const val MAX_SHARED_TEXT = 100_000

    private const val ACTIVITY = "dev.flak.ai.MainActivity"

    /** An explicit intent of FlaK's own activity for [action] (widget buttons, static shortcuts use the same action and extra). */
    fun intent(context: Context, action: Launch.Action): Intent =
        Intent(ACTION).setComponent(ComponentName(context.packageName, ACTIVITY)).putExtra(EXTRA_WHAT, action.key)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    fun characterIntent(context: Context, id: String): Intent =
        Intent(ACTION).setComponent(ComponentName(context.packageName, ACTIVITY)).putExtra(EXTRA_CHARACTER, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    /** The launch [intent] asks for, or null when it is no launch (the launcher's own, a notification's). */
    fun parse(intent: Intent?, ownPackage: String): Launch? = when (intent?.action) {
        ACTION -> intent.getStringExtra(EXTRA_CHARACTER)?.takeIf { it.isNotBlank() }?.let { Launch.Character(it) }
            ?: Launch.Action.of(intent.getStringExtra(EXTRA_WHAT))?.let { Launch.Open(it) }
        Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> shared(intent, ownPackage)
        else -> null
    }

    private fun shared(intent: Intent, ownPackage: String): Launch? {
        val text = listOfNotNull(
            intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.takeIf { it.isNotEmpty() },
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() },
        ).distinct().let { parts ->
            // A subject that only repeats the start of the text (a page title before its link, say) is said once.
            if (parts.size == 2 && parts[1].startsWith(parts[0])) listOf(parts[1]) else parts
        }.joinToString("\n\n").take(MAX_SHARED_TEXT)
        val streams = buildList {
            streamExtra(intent)?.let(::addAll)
            intent.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(::add) }
        }
        val uris = streams.distinct().filter { accepts(it, ownPackage) }.take(MAX_SHARED)
        return if (text.isEmpty() && uris.isEmpty()) null else Launch.Shared(text, uris)
    }

    @Suppress("DEPRECATION")
    private fun streamExtra(intent: Intent): List<Uri>? =
        if (intent.action == Intent.ACTION_SEND_MULTIPLE)
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
        else (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM))?.let(::listOf)

    /**
     * A shared file is read only as another app's content address. A `file:` path or FlaK's own provider would let any app
     * have FlaK attach — and send to a model — FlaK's private files (its database, backups, keys): never.
     */
    fun accepts(uri: Uri, ownPackage: String): Boolean {
        if (uri.scheme != "content") return false
        val rawAuthority = uri.authority ?: return false
        if ('@' in rawAuthority) return false
        val own = ownPackage.lowercase()
        return rawAuthority.lowercase().split(';').none { seg ->
            val host = seg.substringAfterLast('@')
            host == own || host.startsWith("$own.")
        }
    }
}
