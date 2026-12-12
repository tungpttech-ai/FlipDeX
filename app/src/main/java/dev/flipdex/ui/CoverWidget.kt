package dev.flipdex.ui

import android.app.ActivityOptions
import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle
import androidx.core.graphics.drawable.toBitmap
import dev.flipdex.desk.DeskController
import dev.flipdex.shizuku.ShizukuShell
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import dev.flipdex.COVER_DISPLAY_ID
import dev.flipdex.R

internal enum class CoverPage(val viewId: Int) {
    APPS(R.id.widget_apps), TOUCHPAD(R.id.widget_touchpad), DEX(R.id.widget_dex);

    fun intent(context: Context) = Intent(context, CoverLauncherActivity::class.java)
        .setAction("dev.flipdex.cover.$name")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    companion object {
        fun from(intent: Intent) = entries.firstOrNull { intent.action == "dev.flipdex.cover.${it.name}" }
    }
}

class CoverWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        kotlin.concurrent.thread(name = "CoverGrid") {
            try {
                manager.updateAppWidget(ids, views(context))
            } catch (error: Exception) {
                android.util.Log.e("FlipDeX", "Cannot refresh cover grid", error)
            } finally {
                pending?.finish()
            }
        }
    }

    internal fun views(context: Context) = RemoteViews(context.packageName, R.layout.cover_native).apply {
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.exported && it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { it to it.loadLabel(pm).toString() }
            .sortedBy { it.second.lowercase() }
        // Keep the icon payload under the widget host's bitmap memory limit.
        val size = kotlin.math.sqrt(1_800_000.0 / (4 * apps.size.coerceAtLeast(1))).toInt().coerceIn(16, 80)
        val items = RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(1)
        apps.forEachIndexed { index, (app, label) ->
            val cell = RemoteViews(context.packageName, R.layout.cover_app_cell)
            val icon = runCatching { app.loadIcon(pm).toBitmap(size, size) }.getOrNull()
            if (icon != null) cell.setImageViewBitmap(R.id.cover_icon, icon)
            else cell.setImageViewResource(R.id.cover_icon, android.R.drawable.sym_def_app_icon)
            cell.setTextViewText(R.id.cover_label, label)
            cell.setOnClickFillInIntent(R.id.cover_cell, Intent().putExtra("app", app.activityInfo.packageName))
            items.addItem(index.toLong(), cell)
        }
        val open = PendingIntent.getActivity(context, R.id.cover_grid,
            Intent(context, CoverAppLaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            ActivityOptions.makeBasic().setLaunchDisplayId(COVER_DISPLAY_ID).toBundle())
        setPendingIntentTemplate(R.id.cover_grid, open)
        setEmptyView(R.id.cover_grid, R.id.cover_empty)
        setRemoteAdapter(R.id.cover_grid, items.build())
    }
}

/** Resolve only an installed launchable package. Never forward a fill-in intent to another app. */
class CoverAppLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val pkg = intent.getStringExtra("app") ?: return
            if (pkg == packageName || getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
            val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return
            if (launch.component?.packageName != pkg) return
            if (ShizukuShell.allowed()) {
                DeskController.launchAppOnDisplay(this, pkg, COVER_DISPLAY_ID)
            } else {
                startActivity(launch, ActivityOptions.makeBasic().setLaunchDisplayId(COVER_DISPLAY_ID).toBundle())
            }
        } catch (error: Exception) {
            android.util.Log.w("FlipDeX", "Cannot open cover app", error)
        } finally {
            finish()
        }
    }
}
