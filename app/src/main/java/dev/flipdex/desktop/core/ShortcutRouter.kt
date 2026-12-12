package dev.flipdex.desktop.core

/**
 * Platform-independent key codes matching Android KeyEvent constants
 * so ShortcutRouter can be unit-tested cleanly on JVM.
 */
object DeskKeyCodes {
    const val KEYCODE_TAB = 61
    const val KEYCODE_SPACE = 62
    const val KEYCODE_ENTER = 66
    const val KEYCODE_ESCAPE = 111
    const val KEYCODE_DPAD_UP = 19
    const val KEYCODE_DPAD_DOWN = 20
    const val KEYCODE_DPAD_LEFT = 21
    const val KEYCODE_DPAD_RIGHT = 22
    const val KEYCODE_A = 29
    const val KEYCODE_D = 32
    const val KEYCODE_H = 36
    const val KEYCODE_M = 41
    const val KEYCODE_Q = 45
    const val KEYCODE_S = 47
    const val KEYCODE_W = 51
    const val KEYCODE_Z = 54
    const val KEYCODE_F4 = 134
    const val KEYCODE_F11 = 141
    const val KEYCODE_META_LEFT = 117
    const val KEYCODE_META_RIGHT = 118
    const val KEYCODE_ALT_LEFT = 57
    const val KEYCODE_ALT_RIGHT = 58
}

data class KeyChord(
    val keyCode: Int,
    val isDown: Boolean,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val shift: Boolean = false,
    val meta: Boolean = false,
)

sealed interface ShortcutCommand {
    data object ToggleSpotlight : ShortcutCommand
    data object ToggleStartMenu : ShortcutCommand
    data object ToggleMissionControl : ShortcutCommand
    data object ToggleTaskView : ShortcutCommand
    data object ToggleShowDesktop : ShortcutCommand
    data object ToggleQuickSettings : ShortcutCommand
    data object ToggleSnapLayouts : ShortcutCommand
    data class WinArrow(val direction: ArrowDirection) : ShortcutCommand
    data class CycleSwitcher(val reverse: Boolean) : ShortcutCommand
    data object CommitSwitcher : ShortcutCommand
    data object CancelSwitcher : ShortcutCommand
    data object CloseFocusedWindow : ShortcutCommand
    data object MinimizeFocusedWindow : ShortcutCommand
    data object ToggleFullscreenFocusedWindow : ShortcutCommand
}

/**
 * Translates physical keyboard & Deck keyboard chords into macOS or Windows 11 desktop commands.
 * Returns null for unmatched keys so normal typing and app shortcuts pass through untouched.
 */
object ShortcutRouter {
    fun route(
        chord: KeyChord,
        preset: DesktopOsPreset,
        switcherActive: Boolean,
    ): ShortcutCommand? {
        // Modifier release commits Alt+Tab / Cmd+Tab switcher
        if (!chord.isDown) {
            if (switcherActive && (
                    chord.keyCode == DeskKeyCodes.KEYCODE_ALT_LEFT ||
                        chord.keyCode == DeskKeyCodes.KEYCODE_ALT_RIGHT ||
                        chord.keyCode == DeskKeyCodes.KEYCODE_META_LEFT ||
                        chord.keyCode == DeskKeyCodes.KEYCODE_META_RIGHT
                    )
            ) {
                return ShortcutCommand.CommitSwitcher
            }
            return null
        }

        // Escape cancels active switcher
        if (switcherActive && chord.keyCode == DeskKeyCodes.KEYCODE_ESCAPE) {
            return ShortcutCommand.CancelSwitcher
        }

        // Universal Alt+Tab / Cmd+Tab switcher
        if (chord.keyCode == DeskKeyCodes.KEYCODE_TAB && (chord.alt || (preset == DesktopOsPreset.MACOS && chord.meta))) {
            return ShortcutCommand.CycleSwitcher(reverse = chord.shift)
        }

        // Universal Alt+F4 close window
        if (chord.keyCode == DeskKeyCodes.KEYCODE_F4 && chord.alt && !chord.ctrl && !chord.meta) {
            return ShortcutCommand.CloseFocusedWindow
        }

        // Universal F11 true fullscreen toggle
        if (chord.keyCode == DeskKeyCodes.KEYCODE_F11 && !chord.ctrl && !chord.alt && !chord.meta) {
            return ShortcutCommand.ToggleFullscreenFocusedWindow
        }

        // macOS-specific chords
        if (preset == DesktopOsPreset.MACOS) {
            if (chord.meta && !chord.ctrl && !chord.alt) {
                return when (chord.keyCode) {
                    DeskKeyCodes.KEYCODE_SPACE -> ShortcutCommand.ToggleSpotlight
                    DeskKeyCodes.KEYCODE_Q, DeskKeyCodes.KEYCODE_W -> ShortcutCommand.CloseFocusedWindow
                    DeskKeyCodes.KEYCODE_M, DeskKeyCodes.KEYCODE_H -> ShortcutCommand.MinimizeFocusedWindow
                    else -> null
                }
            }
            if (chord.ctrl && !chord.alt && !chord.meta) {
                return when (chord.keyCode) {
                    DeskKeyCodes.KEYCODE_DPAD_UP -> ShortcutCommand.ToggleMissionControl
                    DeskKeyCodes.KEYCODE_DPAD_DOWN -> ShortcutCommand.ToggleShowDesktop
                    else -> null
                }
            }
            // macOS Sequoia / Rectangle style tiling: Ctrl + Option(Alt) + Arrows / Enter
            if (chord.ctrl && chord.alt && !chord.meta) {
                return when (chord.keyCode) {
                    DeskKeyCodes.KEYCODE_DPAD_LEFT -> ShortcutCommand.WinArrow(ArrowDirection.LEFT)
                    DeskKeyCodes.KEYCODE_DPAD_RIGHT -> ShortcutCommand.WinArrow(ArrowDirection.RIGHT)
                    DeskKeyCodes.KEYCODE_DPAD_UP, DeskKeyCodes.KEYCODE_ENTER -> ShortcutCommand.WinArrow(ArrowDirection.UP)
                    DeskKeyCodes.KEYCODE_DPAD_DOWN -> ShortcutCommand.WinArrow(ArrowDirection.DOWN)
                    else -> null
                }
            }
        }

        // Windows 11 chords (also work with Meta key for familiarity)
        if (chord.meta && !chord.ctrl && !chord.alt) {
            return when (chord.keyCode) {
                DeskKeyCodes.KEYCODE_SPACE -> if (preset == DesktopOsPreset.MACOS) ShortcutCommand.ToggleSpotlight else ShortcutCommand.ToggleStartMenu
                DeskKeyCodes.KEYCODE_S -> ShortcutCommand.ToggleStartMenu
                DeskKeyCodes.KEYCODE_TAB -> if (preset == DesktopOsPreset.MACOS) ShortcutCommand.ToggleMissionControl else ShortcutCommand.ToggleTaskView
                DeskKeyCodes.KEYCODE_D -> ShortcutCommand.ToggleShowDesktop
                DeskKeyCodes.KEYCODE_Z -> ShortcutCommand.ToggleSnapLayouts
                DeskKeyCodes.KEYCODE_A -> ShortcutCommand.ToggleQuickSettings
                DeskKeyCodes.KEYCODE_DPAD_LEFT -> ShortcutCommand.WinArrow(ArrowDirection.LEFT)
                DeskKeyCodes.KEYCODE_DPAD_RIGHT -> ShortcutCommand.WinArrow(ArrowDirection.RIGHT)
                DeskKeyCodes.KEYCODE_DPAD_UP -> ShortcutCommand.WinArrow(ArrowDirection.UP)
                DeskKeyCodes.KEYCODE_DPAD_DOWN -> ShortcutCommand.WinArrow(ArrowDirection.DOWN)
                else -> null
            }
        }

        // Ctrl+Esc = Start Menu / Spotlight
        if (chord.ctrl && !chord.alt && !chord.meta && chord.keyCode == DeskKeyCodes.KEYCODE_ESCAPE) {
            return if (preset == DesktopOsPreset.MACOS) ShortcutCommand.ToggleSpotlight else ShortcutCommand.ToggleStartMenu
        }

        return null
    }
}
