package dev.flak.ai.domain.launch

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.widget.RemoteViews
import dev.flak.ai.R

/**
 * LAUNCH-01: the home screen widget — «Запитати FlaK» and, as its size allows, dictation, camera, gallery, a file and a temporary chat. It
 * shows nothing of the user's (no chat, name or text), so it stays the same with the app lock on; every part opens FlaK through
 * [Launches], and the app lock still asks first.
 */
class FlakWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { manager.updateAppWidget(it, views(context)) }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        manager.updateAppWidget(id, views(context))
    }

    companion object {
        /** Each layout and the buttons it has. */
        private val BUTTONS = mapOf(
            R.layout.widget_flak_small to listOf(R.id.widget_ask to Launch.Action.ASK, R.id.widget_voice to Launch.Action.VOICE),
            R.layout.widget_flak to listOf(R.id.widget_ask to Launch.Action.ASK, R.id.widget_voice to Launch.Action.VOICE,
                R.id.widget_camera to Launch.Action.CAMERA, R.id.widget_gallery to Launch.Action.GALLERY),
            R.layout.widget_flak_tall to listOf(R.id.widget_ask to Launch.Action.ASK, R.id.widget_voice to Launch.Action.VOICE,
                R.id.widget_camera to Launch.Action.CAMERA, R.id.widget_gallery to Launch.Action.GALLERY,
                R.id.widget_file to Launch.Action.FILE, R.id.widget_temporary to Launch.Action.TEMPORARY),
        )

        fun buttons(layout: Int): List<Pair<Int, Launch.Action>> = BUTTONS.getValue(layout)

        fun views(context: Context): RemoteViews {
            if (Build.VERSION.SDK_INT < 31) return layout(context, R.layout.widget_flak)
            // Android 12+: the launcher shows the largest layout that fits the widget's size (dp).
            return RemoteViews(mapOf(
                SizeF(110f, 40f) to layout(context, R.layout.widget_flak_small),
                SizeF(320f, 40f) to layout(context, R.layout.widget_flak),
                SizeF(260f, 100f) to layout(context, R.layout.widget_flak_tall),
            ))
        }

        fun layout(context: Context, id: Int) = RemoteViews(context.packageName, id).apply {
            buttons(id).forEach { (view, action) ->
                setOnClickPendingIntent(view, PendingIntent.getActivity(context, action.ordinal, Launches.intent(context, action),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
        }
    }
}
