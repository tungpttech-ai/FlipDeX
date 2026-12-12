package dev.flipdex.desk

import android.content.Context
import dev.flipdex.desktop.core.DesktopOsPreset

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

enum class CoverMode { OFF, FLOATING, LAUNCHER, CLOCK }

class DeskPrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("flipdex_prefs", Context.MODE_PRIVATE)

    var routeKeyboard: Boolean
        get() = sp.getBoolean("route_keyboard", false)
        set(v) = sp.edit().putBoolean("route_keyboard", v).apply()

    var autoStart: Boolean
        get() = sp.getBoolean("auto_start", true)
        set(v) = sp.edit().putBoolean("auto_start", v).apply()

    var resolution: ResolutionPreset
        get() = ResolutionPreset.fromId(sp.getString("resolution", ResolutionPreset.NATIVE.id))
        set(v) = sp.edit().putString("resolution", v.id).apply()

    var dpi: Int
        get() = sp.getInt("dpi", DesktopDensity.AUTO)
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

    var coverMode: CoverMode
        get() = sp.getString("cover_mode", null)?.let { name -> CoverMode.entries.firstOrNull { it.name == name } }
            ?: CoverMode.OFF
        set(v) = sp.edit().putString("cover_mode", v.name).apply()

    val keepService: Boolean
        get() = autoStart || coverMode != CoverMode.OFF

    var osPreset: DesktopOsPreset
        get() = DesktopOsPreset.fromId(sp.getString("os_preset", DesktopOsPreset.WINDOWS_11.id))
        set(v) = sp.edit().putString("os_preset", v.id).apply()

    var naturalScroll: Boolean
        get() = sp.getBoolean("natural_scroll", osPreset == DesktopOsPreset.MACOS)
        set(v) = sp.edit().putBoolean("natural_scroll", v).apply()

    var hotCornersEnabled: Boolean
        get() = sp.getBoolean("hot_corners_enabled", true)
        set(v) = sp.edit().putBoolean("hot_corners_enabled", v).apply()

    var showMenuBar: Boolean
        get() = sp.getBoolean("show_menu_bar", true)
        set(v) = sp.edit().putBoolean("show_menu_bar", v).apply()

    /**
     * When true (and preset is Windows 11 / macOS), creates the VirtualDisplay without
     * VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS so Samsung's SecondaryLauncher
     * and old Taskbar/NavBar do not render underneath, hosting FlipDeX's DesktopHomeActivity instead.
     */
    var nativeDesktopShell: Boolean
        get() = sp.getBoolean("native_desktop_shell", true)
        set(v) = sp.edit().putBoolean("native_desktop_shell", v).apply()

    /**
     * When true, draws FlipDeX's Windows 11 / macOS titlebar caption over the focused freeform window.
     */
    var showWindowCaptionOverlay: Boolean
        get() = sp.getBoolean("show_window_caption_overlay", true)
        set(v) = sp.edit().putBoolean("show_window_caption_overlay", v).apply()

    var pinnedPackages: List<String>
        get() = sp.getString("pinned_packages", "")
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        set(v) = sp.edit().putString("pinned_packages", v.distinct().joinToString(",")).apply()
}
