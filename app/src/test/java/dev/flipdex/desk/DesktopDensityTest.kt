package dev.flipdex.desk

import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopDensityTest {
    @Test fun automaticUsesSelectedDesktopPixels() {
        assertEquals(120, DesktopDensity.resolve(0, 1280, 720))
        assertEquals(160, DesktopDensity.resolve(0, 1920, 1080))
        assertEquals(213, DesktopDensity.resolve(0, 2560, 1440))
        assertEquals(320, DesktopDensity.resolve(0, 3840, 2160))
    }

    @Test fun manualAndUnknownModes() {
        assertEquals(140, DesktopDensity.resolve(140, 1920, 1080))
        assertEquals(160, DesktopDensity.resolve(0, 0, 0))
        assertEquals(160, DesktopDensity.resolve(480, 1920, 1080))
    }
}
