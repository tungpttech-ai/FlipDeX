package dev.flipdex.desk

import dev.flipdex.desktop.core.RectPx
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopFullscreenTest {
    private val screen = RectPx(0, 0, 2160, 1440)
    private val maximized = screen.copy(bottom = 1385)

    @Test fun systemFullscreenIsProtectedEvenBeforeBoundsUpdate() {
        assertTrue(isDesktopFullscreen(1, maximized, 2160, 1440, false))
        assertTrue(isDesktopFullscreen(1, screen, 2160, 1440, false))
    }

    @Test fun freeformFallbackEndsWhenResizedOrRestored() {
        assertTrue(isDesktopFullscreen(5, screen, 2160, 1440, true))
        assertFalse(isDesktopFullscreen(5, maximized, 2160, 1440, true))
        assertFalse(isDesktopFullscreen(5, screen, 2160, 1440, false))
        assertFalse(isDesktopFullscreen(5, RectPx(0, 0, 0, 0), 0, 0, true))
    }
}
