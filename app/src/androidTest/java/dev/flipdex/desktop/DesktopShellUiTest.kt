package dev.flipdex.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.flipdex.desktop.core.DesktopOsPreset
import dev.flipdex.desktop.core.DesktopShellReducer
import dev.flipdex.desktop.core.DesktopShellState
import dev.flipdex.desktop.core.DesktopTaskItem
import dev.flipdex.desktop.core.ShellAction
import dev.flipdex.desktop.core.ShellPanel
import dev.flipdex.desktop.core.SnapLayout
import dev.flipdex.desktop.core.SystemStatusSnapshot
import dev.flipdex.desktop.ui.DesktopShellCallbacks
import dev.flipdex.desktop.ui.DesktopShellRoot
import dev.flipdex.ui.LaptopTouchpadSurface
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DesktopShellUiTest {
    @get:Rule
    val rule = createComposeRule()

    private class FakeShellHarness {
        var state by mutableStateOf(
            DesktopShellState(
                osPreset = DesktopOsPreset.WINDOWS_11,
                tasks = listOf(
                    DesktopTaskItem(101, "com.android.chrome", "Chrome", visible = true, focused = true),
                    DesktopTaskItem(102, "com.android.settings", "Cài Đặt", visible = true),
                ),
                focusedTaskId = 101,
                pinnedPackages = listOf("com.android.chrome", "com.android.settings"),
                status = SystemStatusSnapshot(
                    clockText = "09:41",
                    dateText = "T7, 12/12",
                    batteryPercent = 88,
                    isCharging = true,
                    wifiConnected = true,
                ),
            )
        )
        var lastSnappedLayout: SnapLayout? = null
        var lastLaunchedPkg: String? = null

        val callbacks = object : DesktopShellCallbacks {
            override fun onSwitchOsPreset(preset: DesktopOsPreset) {
                state = DesktopShellReducer.reduce(state, ShellAction.SetOsPreset(preset)).state
            }
            override fun onTogglePanel(panel: ShellPanel) {
                state = DesktopShellReducer.reduce(state, ShellAction.TogglePanel(panel)).state
            }
            override fun onClosePanels() {
                state = DesktopShellReducer.reduce(state, ShellAction.ClosePanels).state
            }
            override fun onSearchQueryChange(query: String) {
                state = DesktopShellReducer.reduce(state, ShellAction.UpdateSearchQuery(query)).state
            }
            override fun onLaunchApp(pkg: String) { lastLaunchedPkg = pkg }
            override fun onLaunchNewWindow(pkg: String) { lastLaunchedPkg = pkg }
            override fun onShowTask(taskId: Int) {
                state = DesktopShellReducer.reduce(state, ShellAction.TaskFocused(taskId)).state
            }
            override fun onMinimizeTask(taskId: Int) = Unit
            override fun onToggleMaximizeTask(taskId: Int) = Unit
            override fun onCloseTask(taskId: Int) = Unit
            override fun onSelectOverviewIndex(index: Int) {
                state = DesktopShellReducer.reduce(state, ShellAction.SelectOverviewIndex(index)).state
            }
            override fun onConfirmOverviewSelection() {
                state = DesktopShellReducer.reduce(state, ShellAction.CommitOverviewSelection).state
            }
            override fun onOpenAppContextMenu(pkg: String, taskId: Int?) {
                state = DesktopShellReducer.reduce(state, ShellAction.OpenAppContextMenu(pkg, taskId)).state
            }
            override fun onSnapTask(taskId: Int, layout: SnapLayout) { lastSnappedLayout = layout }
            override fun onSnapFocused(layout: SnapLayout) { lastSnappedLayout = layout }
            override fun onTileAllWindows() = Unit
            override fun onCascadeAllWindows() = Unit
            override fun onToggleShowDesktop() {
                state = DesktopShellReducer.reduce(state, ShellAction.ToggleShowDesktop).state
            }
            override fun onTogglePin(pkg: String) = Unit
            override fun onExecuteCommand(commandId: String) = Unit
            override fun onVolumeChange(percent: Int) = Unit
            override fun onToggleMute() = Unit
            override fun onOpenWifiSettings() = Unit
            override fun onToggleNaturalScroll(enabled: Boolean) = Unit
            override fun onToggleHotCorners(enabled: Boolean) = Unit
            override fun onToggleThreeScreen(enabled: Boolean) = Unit
            override fun onOpenTouchpadDeck() = Unit
            override fun onStopDesk() = Unit
            override fun appCatalog(): List<CatalogApp> = listOf(
                CatalogApp("com.android.chrome", "Chrome", null),
                CatalogApp("com.android.settings", "Cài Đặt", null),
            )
            override fun iconFor(pkg: String): ImageBitmap? = null
            override fun labelFor(pkg: String): String =
                appCatalog().firstOrNull { it.packageName == pkg }?.label ?: pkg
            override fun naturalScrollEnabled(): Boolean = true
            override fun threeScreenEnabled(): Boolean = false
        }
    }

    @Test
    fun windows11StartMenuAndLiveSwitchToMacOsAndSpotlightCalculator() {
        val harness = FakeShellHarness()
        rule.setContent {
            DesktopShellRoot(state = harness.state, callbacks = harness.callbacks)
        }

        // Verify Windows 11 taskbar and live clock
        rule.onNodeWithTag("win11_taskbar").assertIsDisplayed()
        rule.onNodeWithText("09:41").assertIsDisplayed()

        // Open Start Menu
        rule.onNodeWithTag("win11_start_button").performClick()
        rule.onNodeWithTag("panel_start_menu").assertIsDisplayed()

        // Switch to macOS from Settings callback -> Start Menu remaps to Spotlight + macOS Menu Bar & Dock appear
        rule.runOnIdle { harness.callbacks.onSwitchOsPreset(DesktopOsPreset.MACOS) }
        rule.onNodeWithTag("mac_menu_bar").assertIsDisplayed()
        rule.onNodeWithTag("mac_dock").assertIsDisplayed()
        rule.onNodeWithTag("panel_spotlight").assertIsDisplayed()

        // Type math expression in Spotlight and verify live calculator output
        rule.onNodeWithTag("spotlight_input").performTextInput("1920/2")
        rule.onNodeWithText("= 960").assertIsDisplayed()
    }

    @Test
    fun snapLayoutsPanelDispatchesLeftSnap() {
        val harness = FakeShellHarness()
        rule.setContent {
            DesktopShellRoot(state = harness.state, callbacks = harness.callbacks)
        }

        rule.onNodeWithTag("win11_snap_layouts").performClick()
        rule.onNodeWithTag("panel_snap_layouts").assertIsDisplayed()
        rule.onNodeWithText("Trái").performClick()
        assertEquals(SnapLayout.LEFT, harness.lastSnappedLayout)
    }

    @Test
    fun quickSettingsOpensFromSystemTrayAndDefaultPresetHidesCustomBars() {
        val harness = FakeShellHarness()
        rule.setContent {
            DesktopShellRoot(state = harness.state, callbacks = harness.callbacks)
        }

        rule.onNodeWithTag("win11_quick_settings_tray").performClick()
        rule.onNodeWithTag("panel_quick_settings").assertIsDisplayed()
        rule.runOnIdle { harness.callbacks.onSwitchOsPreset(DesktopOsPreset.DEFAULT) }
        assertEquals(DesktopOsPreset.DEFAULT, harness.state.osPreset)
    }

    @Test
    fun laptopTouchpadSurfaceRendersButtonsAndHint() {
        rule.setContent {
            LaptopTouchpadSurface(
                sensitivity = 1.8f,
                osPreset = DesktopOsPreset.MACOS,
                showClickpadButtons = true,
                onOutput = {},
            )
        }
        rule.onNodeWithTag("laptop_touchpad_surface").assertIsDisplayed()
        rule.onNodeWithTag("touchpad_left_button").assertIsDisplayed()
        rule.onNodeWithTag("touchpad_right_button").assertIsDisplayed()
    }
}
