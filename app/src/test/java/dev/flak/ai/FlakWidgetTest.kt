package dev.flak.ai

import android.content.Intent
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.launch.FlakWidget
import dev.flak.ai.domain.launch.Launch
import dev.flak.ai.domain.launch.Launches
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/** LAUNCH-01: every widget button and every static shortcut opens FlaK for its own action, through the one reader. */
@RunWith(RobolectricTestRunner::class)
// Each layout on its own (Android 12+ hands the launcher all three). One SDK with the rest of the suite: a second one in the same JVM broke Robolectric's native SQLite for the classes after it.
@Config(sdk = [36])
class FlakWidgetTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun opened(view: android.view.View): Launch? {
        // RemoteViews keep the click as a tag Robolectric reads back as the PendingIntent's own intent.
        view.performClick()
        val started = shadowOf(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedActivity ?: return null
        return Launches.parse(started, context.packageName)
    }

    @Test fun everyButtonOfEveryLayoutOpensItsAction() {
        listOf(R.layout.widget_flak_small, R.layout.widget_flak, R.layout.widget_flak_tall).forEach { layout ->
            val shown = FlakWidget.layout(context, layout).apply(context, FrameLayout(context))
            val buttons = FlakWidget.buttons(layout)
            buttons.forEach { (id, action) ->
                assertEquals(context.resources.getResourceEntryName(id), Launch.Open(action), opened(shown.findViewById(id)!!))
            }
            // Every button the layout has is wired.
            fun walk(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { walk(g.getChildAt(it)) } } ?: emptyList())
            assertEquals(walk(shown).filter { it.id != android.view.View.NO_ID && it.id != android.R.id.background }.map { it.id }.toSet(), buttons.map { it.first }.toSet())
        }
        // The tall layout has every action.
        assertEquals(Launch.Action.entries.toSet(), FlakWidget.buttons(R.layout.widget_flak_tall).map { it.second }.toSet())
    }

    @Test fun theWidgetNamesEveryButtonAndShowsNothingOfTheUsers() {
        listOf(R.layout.widget_flak, R.layout.widget_flak_small, R.layout.widget_flak_tall).forEach { layout ->
            val view = android.view.LayoutInflater.from(context).inflate(layout, FrameLayout(context), false) as android.view.ViewGroup
            fun walk(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { walk(g.getChildAt(it)) } } ?: emptyList())
            val clickable = walk(view).filter { it.id != android.view.View.NO_ID && it.id != android.R.id.background }
            assertTrue(clickable.isNotEmpty())
            clickable.forEach { assertFalse(context.resources.getResourceEntryName(it.id), it.contentDescription.isNullOrBlank()) }
            val texts = walk(view).filterIsInstance<android.widget.TextView>().map { it.text.toString() }
            assertEquals(listOf(context.getString(R.string.widget_ask)), texts)
        }
    }

    @Test fun everyStaticShortcutOpensItsAction() {
        val parser = context.resources.getXml(R.xml.shortcuts)
        val found = mutableListOf<Launch?>()
        var intent: Intent? = null
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            val android = "http://schemas.android.com/apk/res/android"
            when (parser.name) {
                "intent" -> {
                    assertEquals(context.packageName, parser.getAttributeValue(android, "targetPackage"))
                    assertEquals(MainActivity::class.java.name, parser.getAttributeValue(android, "targetClass"))
                    intent = Intent(parser.getAttributeValue(android, "action"))
                }
                "extra" -> {
                    intent!!.putExtra(parser.getAttributeValue(android, "name"), parser.getAttributeValue(android, "value"))
                    found += Launches.parse(intent, context.packageName)
                }
            }
        }
        assertEquals(listOf(Launch.Action.ASK, Launch.Action.TEMPORARY, Launch.Action.VOICE, Launch.Action.CAMERA).map { Launch.Open(it) }, found)
    }
}
