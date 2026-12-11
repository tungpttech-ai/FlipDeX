package dev.flipdex.desk

import android.content.Context

enum class ResolutionPreset(val id: String, val label: String, val width: Int, val height: Int) {
    NATIVE("NATIVE", "Mặc định màn hình", 0, 0),
    FHD("1920x1080", "Full HD (1920×1080)", 1920, 1080),
    QHD("2560x1440", "QHD (2560×1440)", 2560, 1440),
    HD_PLUS("1600x900", "HD+ (1600×900)", 1600, 900),
    HD("1280x720", "HD (1280×720)", 1280, 720);

    companion object {
        fun fromId(id: String?): ResolutionPreset = entries.firstOrNull { it.id == id } ?: NATIVE
    }
}

class DeskPrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("flipdex_prefs", Context.MODE_PRIVATE)

    var autoStart: Boolean
        get() = sp.getBoolean("auto_start", true)
        set(v) = sp.edit().putBoolean("auto_start", v).apply()

    var resolution: ResolutionPreset
        get() = ResolutionPreset.fromId(sp.getString("resolution", ResolutionPreset.NATIVE.id))
        set(v) = sp.edit().putString("resolution", v.id).apply()

    var dpi: Int
        get() = sp.getInt("dpi", 160)
        set(v) = sp.edit().putInt("dpi", v).apply()

    var forceDesktop: Boolean
        get() = sp.getBoolean("force_desktop", true)
        set(v) = sp.edit().putBoolean("force_desktop", v).apply()

    var matchInnerDpi: Boolean
        get() = sp.getBoolean("match_inner_dpi", false)
        set(v) = sp.edit().putBoolean("match_inner_dpi", v).apply()

    var showTaskbarOverlay: Boolean
        get() = sp.getBoolean("show_taskbar", true)
        set(v) = sp.edit().putBoolean("show_taskbar", v).apply()

    var threeScreenMode: Boolean
        get() = sp.getBoolean("three_screen_mode", false)
        set(v) = sp.edit().putBoolean("three_screen_mode", v).apply()

    var touchpadSensitivity: Float
        get() = sp.getFloat("touchpad_sensitivity", 1.8f)
        set(v) = sp.edit().putFloat("touchpad_sensitivity", v).apply()

    var coverLauncherEnabled: Boolean
        get() = sp.getBoolean("cover_launcher_enabled", true)
        set(v) = sp.edit().putBoolean("cover_launcher_enabled", v).apply()
}
