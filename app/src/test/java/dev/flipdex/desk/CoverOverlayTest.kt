package dev.flipdex.desk

import org.junit.Assert.assertEquals
import org.junit.Test

class CoverOverlayTest {
    @Test fun clockModeSeparatesLockedAndUnlockedHome() {
        assertEquals(CoverAction.CLOCK, coverAction(CoverMode.CLOCK, false, true, false))
        assertEquals(CoverAction.LAUNCH, coverAction(CoverMode.CLOCK, true, true, false))
        assertEquals(CoverAction.HIDE, coverAction(CoverMode.CLOCK, false, false, false))
    }
    @Test fun lockedOrOtherAppHidesBothModes() {
        for (mode in CoverMode.entries) {
            if (mode != CoverMode.CLOCK) assertEquals(CoverAction.HIDE, coverAction(mode, false, true, false))
            assertEquals(CoverAction.HIDE, coverAction(mode, true, false, true))
        }
    }

    @Test fun floatingStaysOnHomeWithoutLaunching() {
        for (wasHome in listOf(true, false)) {
            assertEquals(CoverAction.SHOW, coverAction(CoverMode.FLOATING, true, true, wasHome))
        }
    }

    @Test fun launcherOnlyOpensOnEntry() {
        assertEquals(CoverAction.LAUNCH, coverAction(CoverMode.LAUNCHER, true, true, false))
        assertEquals(CoverAction.HIDE, coverAction(CoverMode.LAUNCHER, true, true, true))
    }

    @Test fun disabledNeverOpensOnEntry() {
        assertEquals(CoverAction.HIDE, coverAction(CoverMode.OFF, true, true, false))
    }
}
