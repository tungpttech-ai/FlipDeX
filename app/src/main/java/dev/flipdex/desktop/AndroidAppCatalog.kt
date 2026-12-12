package dev.flipdex.desktop

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import dev.flipdex.desktop.core.SearchableApp

data class CatalogApp(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
) {
    fun toSearchable(): SearchableApp = SearchableApp(packageName, label)
}

object AndroidAppCatalog {
    @Volatile
    private var cached: List<CatalogApp> = emptyList()

    private val iconCache = HashMap<String, ImageBitmap?>()

    fun load(context: Context, forceRefresh: Boolean = false): List<CatalogApp> {
        if (!forceRefresh && cached.isNotEmpty()) return cached
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = runCatching {
            pm.queryIntentActivities(intent, 0)
                .distinctBy { it.activityInfo.packageName }
                .filter { it.activityInfo.packageName != context.packageName }
                .map { ri ->
                    val pkg = ri.activityInfo.packageName
                    val label = ri.loadLabel(pm).toString()
                    val icon = iconCache.getOrPut(pkg) {
                        runCatching { ri.loadIcon(pm).toBitmap(96, 96).asImageBitmap() }.getOrNull()
                    }
                    CatalogApp(pkg, label, icon)
                }
                .sortedBy { it.label.lowercase() }
        }.getOrDefault(emptyList())
        cached = list
        return list
    }

    fun iconFor(context: Context, pkg: String): ImageBitmap? {
        synchronized(iconCache) {
            if (iconCache.containsKey(pkg)) return iconCache[pkg]
        }
        val bmp = runCatching {
            context.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap()
        }.getOrNull()
        synchronized(iconCache) {
            iconCache[pkg] = bmp
        }
        return bmp
    }

    fun labelFor(context: Context, pkg: String): String {
        cached.firstOrNull { it.packageName == pkg }?.let { return it.label }
        return runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }

    fun defaultPinnedPackages(context: Context): List<String> {
        val preferred = listOf(
            "com.android.chrome",
            "com.sec.android.app.sbrowser",
            "com.sec.android.app.myfiles",
            "com.google.android.youtube",
            "com.android.settings",
            "com.sec.android.gallery3d",
            "com.samsung.android.app.notes",
        )
        val installed = load(context).map { it.packageName }.toSet()
        val matched = preferred.filter { it in installed }
        return if (matched.size >= 4) matched.take(6)
        else (matched + load(context).map { it.packageName }).distinct().take(6)
    }
}
