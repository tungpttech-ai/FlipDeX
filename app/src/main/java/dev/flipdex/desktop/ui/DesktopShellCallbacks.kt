package dev.flipdex.desktop.ui

import androidx.compose.ui.graphics.ImageBitmap
import dev.flipdex.desktop.CatalogApp
import dev.flipdex.desktop.core.AudioOutputDevice
import dev.flipdex.desktop.core.DesktopOsPreset
import dev.flipdex.desktop.core.ShellPanel
import dev.flipdex.desktop.core.SnapLayout

interface DesktopShellCallbacks {
    fun onSwitchOsPreset(preset: DesktopOsPreset)
    fun onTogglePanel(panel: ShellPanel)
    fun onClosePanels()
    fun onSearchQueryChange(query: String)
    fun onLaunchApp(pkg: String)
    fun onLaunchNewWindow(pkg: String)
    fun onShowTask(taskId: Int)
    fun onMinimizeTask(taskId: Int)
    fun onToggleMaximizeTask(taskId: Int)
    fun onToggleFullscreenTask(taskId: Int) {}
    fun onCloseTask(taskId: Int)
    fun onSelectOverviewIndex(index: Int)
    fun onConfirmOverviewSelection()
    fun onOpenAppContextMenu(pkg: String, taskId: Int?)
    fun onSnapTask(taskId: Int, layout: SnapLayout)
    fun onSnapFocused(layout: SnapLayout)
    fun onTileAllWindows()
    fun onCascadeAllWindows()
    fun onToggleShowDesktop()
    fun onReorderPin(pkg: String, index: Int) {}
    fun onTogglePin(pkg: String)
    fun onExecuteCommand(commandId: String)
    fun onVolumeChange(percent: Int)
    fun onToggleMute()
    fun onSelectAudioOutput(device: AudioOutputDevice) {}
    fun onToggleWifi() {}
    fun onToggleBluetooth() {}
    fun onOpenWifiSettings()
    fun onOpenBluetoothSettings() {}
    fun onToggleNaturalScroll(enabled: Boolean)
    fun onToggleHotCorners(enabled: Boolean)
    fun onToggleThreeScreen(enabled: Boolean)
    fun onOpenTouchpadDeck()
    fun onStopDesk()
    fun appCatalog(): List<CatalogApp>
    fun iconFor(pkg: String): ImageBitmap?
    fun labelFor(pkg: String): String
    fun naturalScrollEnabled(): Boolean
    fun threeScreenEnabled(): Boolean
}
