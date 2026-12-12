package dev.flipdex.ui

import android.app.PendingIntent
import android.app.ActivityOptions
import dev.flipdex.COVER_DISPLAY_ID
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.widget.RemoteViews
import dev.flipdex.R

/** One UI handles keyguard. Only the regular launcher opens on the cover display. */
class LockAppsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, views(context))
    }

    internal fun views(context: Context) = RemoteViews(context.packageName, R.layout.lock_apps_widget).apply {
        val open = PendingIntent.getActivity(
            context, R.id.lock_apps, CoverPage.APPS.intent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ActivityOptions.makeBasic().setLaunchDisplayId(COVER_DISPLAY_ID).toBundle(),
        )
        setOnClickPendingIntent(R.id.lock_apps, open)
    }
}
