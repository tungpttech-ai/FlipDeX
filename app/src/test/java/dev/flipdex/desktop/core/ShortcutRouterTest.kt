package dev.flipdex.desktop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortcutRouterTest {
    @Test
    fun macOsShortcutsRouteCorrectly() {
        assertEquals(
            ShortcutCommand.ToggleSpotlight,
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_SPACE, isDown = true, meta = true), DesktopOsPreset.MACOS, false),
        )
        assertEquals(
            ShortcutCommand.ToggleMissionControl,
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_DPAD_UP, isDown = true, ctrl = true), DesktopOsPreset.MACOS, false),
        )
        assertEquals(
            ShortcutCommand.CloseFocusedWindow,
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_Q, isDown = true, meta = true), DesktopOsPreset.MACOS, false),
        )
        assertEquals(
            ShortcutCommand.WinArrow(ArrowDirection.LEFT),
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_DPAD_LEFT, isDown = true, ctrl = true, alt = true), DesktopOsPreset.MACOS, false),
        )
    }

    @Test
    fun windows11ShortcutsRouteCorrectly() {
        assertEquals(
            ShortcutCommand.WinArrow(ArrowDirection.RIGHT),
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_DPAD_RIGHT, isDown = true, meta = true), DesktopOsPreset.WINDOWS_11, false),
        )
        assertEquals(
            ShortcutCommand.ToggleSnapLayouts,
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_Z, isDown = true, meta = true), DesktopOsPreset.WINDOWS_11, false),
        )
        assertEquals(
            ShortcutCommand.ToggleTaskView,
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_TAB, isDown = true, meta = true), DesktopOsPreset.WINDOWS_11, false),
        )
        assertEquals(
            ShortcutCommand.ToggleShowDesktop,
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_D, isDown = true, meta = true), DesktopOsPreset.WINDOWS_11, false),
        )
        assertEquals(
            ShortcutCommand.ToggleQuickSettings,
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_A, isDown = true, meta = true), DesktopOsPreset.WINDOWS_11, false),
        )
        assertEquals(
            ShortcutCommand.CloseFocusedWindow,
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_F4, isDown = true, alt = true), DesktopOsPreset.WINDOWS_11, false),
        )
    }

    @Test
    fun switcherCommitsOnModifierReleaseAndCancelsOnEscape() {
        assertEquals(
            ShortcutCommand.CycleSwitcher(reverse = false),
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_TAB, isDown = true, alt = true), DesktopOsPreset.WINDOWS_11, false),
        )
        assertEquals(
            ShortcutCommand.CommitSwitcher,
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_ALT_LEFT, isDown = false), DesktopOsPreset.WINDOWS_11, true),
        )
        assertEquals(
            ShortcutCommand.CancelSwitcher,
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_ESCAPE, isDown = true), DesktopOsPreset.WINDOWS_11, true),
        )
    }

    @Test
    fun unmatchedNormalTypingPassesThrough() {
        assertNull(
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_A, isDown = true), DesktopOsPreset.WINDOWS_11, false),
        )
        assertNull(
            ShortcutRouter.route(KeyChord(DeskKeyCodes.KEYCODE_SPACE, isDown = true), DesktopOsPreset.MACOS, false),
        )
    }
}
