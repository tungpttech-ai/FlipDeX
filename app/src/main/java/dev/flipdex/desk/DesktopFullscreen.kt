package dev.flipdex.desk

import dev.flipdex.desktop.core.RectPx

internal const val WINDOWING_MODE_FULLSCREEN = 1

// Android can change modes outside FlipDeX. Only a simulated fullscreen window
// needs a local flag, and only while it still covers the entire display.
internal fun isDesktopFullscreen(
    mode: Int,
    bounds: RectPx,
    width: Int,
    height: Int,
    fallbackRequested: Boolean,
): Boolean = mode == WINDOWING_MODE_FULLSCREEN ||
    (mode == 5 && fallbackRequested && !bounds.isEmpty && bounds == RectPx(0, 0, width, height))
