package dev.flak.ai

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.launch.Launch
import dev.flak.ai.domain.launch.Launches
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** LAUNCH-01: the one reader of what the widget, a shortcut or another app's «Поділитися» opens FlaK for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LaunchesTest {
    private val own = "dev.flak.ai"
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun theWidgetsAndShortcutsActionsAreRead() {
        Launch.Action.entries.forEach { action ->
            val intent = Launches.intent(context, action)
            assertEquals(Launch.Open(action), Launches.parse(intent, own))
            assertEquals("dev.flak.ai.MainActivity", intent.component?.className)
        }
        assertEquals(Launch.Character("c1"), Launches.parse(Launches.characterIntent(context, "c1"), own))
        // The static shortcuts write the same action and extra by hand.
        assertEquals(Launch.Open(Launch.Action.VOICE), Launches.parse(Intent(Launches.ACTION).putExtra(Launches.EXTRA_WHAT, "voice"), own))
        assertNull(Launches.parse(Intent(Launches.ACTION).putExtra(Launches.EXTRA_WHAT, "unknown"), own))
    }

    @Test fun theLaunchersOwnIntentAndANotificationsAreNoLaunch() {
        assertNull(Launches.parse(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), own))
        assertNull(Launches.parse(Intent(dev.flak.ai.domain.background.Notifications.ACTION_OPEN_CHAT), own))
        assertNull(Launches.parse(null, own))
    }

    @Test fun sharedTextBecomesTheDraftWithItsSubjectOnce() {
        val page = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Стаття про Kotlin").putExtra(Intent.EXTRA_TEXT, "https://example.com/kotlin")
        assertEquals(Launch.Shared("Стаття про Kotlin\n\nhttps://example.com/kotlin", emptyList()), Launches.parse(page, own))
        // A subject that only begins the text is not said twice.
        val repeated = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Нотатка").putExtra(Intent.EXTRA_TEXT, "Нотатка: купити хліб")
        assertEquals(Launch.Shared("Нотатка: купити хліб", emptyList()), Launches.parse(repeated, own))
        // A share with nothing in it opens nothing.
        assertNull(Launches.parse(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "   "), own))
    }

    @Test fun sharedFilesAreAnotherAppsContentAddressesOnly() {
        val photo = Uri.parse("content://com.example.gallery/photos/1")
        val single = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, photo)
        assertEquals(Launch.Shared("", listOf(photo)), Launches.parse(single, own))
        // Any app could name FlaK's own private files: a file: path, FlaK's provider (and its debug suffixes) are never read.
        val planted = listOf(
            Uri.parse("file:///data/data/dev.flak.ai/databases/luma.db"),
            Uri.parse("content://dev.flak.ai.files/media/secret.jpg"),
            Uri.parse("content://0@dev.flak.ai.files/media/secret.jpg"),
            Uri.parse("content://10@dev.flak.ai.files/exports/backup.zip"),
            Uri.parse("content://dev.flak.ai/anything"),
            Uri.parse("content://DEV.FLAK.AI.FILES/media/secret.jpg"),
            Uri.parse("content://com.example;dev.flak.ai.files/x"),
        )
        planted.forEach { assertFalse(it.toString(), Launches.accepts(it, own)) }
        val mixed = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(planted + photo))
        assertEquals(Launch.Shared("", listOf(photo)), Launches.parse(mixed, own))
        // Only planted addresses: nothing to open.
        assertNull(Launches.parse(Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, planted[1]), own))
        // An app named like FlaK but not FlaK is another app.
        assertTrue(Launches.accepts(Uri.parse("content://dev.flak.aimirror/x"), own))
    }

    @Test fun aShareTakesAtMostAMessagesFilesAndItsClipOnce() {
        val many = (1..15).map { Uri.parse("content://com.example.files/$it") }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(many))
        intent.clipData = ClipData.newRawUri("", many[0]).apply { many.drop(1).forEach { addItem(ClipData.Item(it)) } }
        val shared = Launches.parse(intent, own) as Launch.Shared
        assertEquals(many.take(Launches.MAX_SHARED), shared.uris)
    }
}
