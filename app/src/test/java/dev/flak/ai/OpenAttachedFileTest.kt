package dev.flak.ai

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.chat.FileRef
import dev.flak.ai.ui.chat.openAttachedFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File

/** A file the user attached opens in an app on the phone: the original document, else the text FlaK read (MC-FILE-01). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenAttachedFileTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val docx = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    private fun media(name: String, body: String) = File(app.filesDir, "media/$name").apply { parentFile!!.mkdirs(); writeText(body) }

    private fun opened(): Intent? = shadowOf(app).nextStartedActivity?.let { chooser ->
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION") chooser.getParcelableExtra(Intent.EXTRA_INTENT)
    }

    /** One test: FileProvider keeps its roots from the first call, and Robolectric gives every test its own data directory. */
    @Test fun anAttachedFileOpensAsTheOriginalElseItsTextElseSaysItIsGone() {
        val original = media("a1b2.docx", "DOCX")
        val text = media("c3d4.txt", "Квартальний звіт")
        openAttachedFile(app, FileRef("Звіт.docx", docx, 4, text.path, original.path), "Відкрити за допомогою", "Файл недоступний", "Немає застосунку")
        val view = opened()!!
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals(docx, view.type)
        assertTrue("the app reads it", view.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals("content", view.data!!.scheme)
        assertTrue("named as the user's file: ${view.data}", view.data!!.lastPathSegment == "Звіт.docx")

        // An older message without the original: the text FlaK read.
        val older = media("e5f6.txt", "Текст документа")
        openAttachedFile(app, FileRef("Старий.docx", docx, 4, older.path, ""), "Відкрити за допомогою", "Файл недоступний", "Немає застосунку")
        val fallback = opened() ?: error("nothing opened; toast: " + ShadowToast.getTextOfLatestToast())
        assertEquals("text/plain", fallback.type)
        assertEquals("Старий.txt", fallback.data!!.lastPathSegment)

        // Both gone: it says so and opens nothing.
        openAttachedFile(app, FileRef("Нема.docx", docx, 4, "/nowhere/x.txt", "/nowhere/x.docx"), "Відкрити за допомогою", "Файл недоступний", "Немає застосунку")
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals("Файл недоступний", ShadowToast.getTextOfLatestToast())
    }
}
