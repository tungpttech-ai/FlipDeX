package dev.flipdex.desktop.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

enum class DesktopOsPreset(val id: String, val displayName: String) {
    DEFAULT("DEFAULT", "Mặc định"),
    WINDOWS_11("WINDOWS_11", "Windows 11"),
    MACOS("MACOS", "macOS");

    companion object {
        fun fromId(id: String?): DesktopOsPreset =
            entries.firstOrNull { it.id == id } ?: WINDOWS_11
    }
}

enum class ShellPanel {
    NONE,
    SPOTLIGHT,
    START_MENU,
    MISSION_CONTROL,
    TASK_VIEW,
    SNAP_LAYOUTS,
    QUICK_SETTINGS,
    ALT_TAB_HUD,
    APP_CONTEXT_MENU,
}

enum class HotCornerPosition(val label: String) {
    TOP_LEFT("Góc trên trái"),
    TOP_RIGHT("Góc trên phải"),
    BOTTOM_LEFT("Góc dưới trái"),
    BOTTOM_RIGHT("Góc dưới phải"),
}

enum class HotCornerAction(val label: String) {
    NONE("Tắt"),
    MISSION_CONTROL("Mission Control / Task View"),
    SHOW_DESKTOP("Hiện Desktop"),
    SPOTLIGHT("Spotlight / Tìm kiếm"),
    QUICK_SETTINGS("Control Center / Quick Settings"),
    SNAP_LAYOUTS("Snap Layouts"),
}

data class DesktopTaskItem(
    val taskId: Int,
    val pkg: String,
    val label: String,
    val visible: Boolean,
    val minimized: Boolean = false,
    val starting: Boolean = false,
    val focused: Boolean = false,
    val fullscreen: Boolean = false,
    val bounds: RectPx = RectPx(0, 0, 0, 0),
)

data class AudioOutputDevice(
    val id: Int,
    val type: Int,
    val address: String = "",
    val name: String,
    val subtitle: String = "",
    val isActive: Boolean = false,
)

data class SystemStatusSnapshot(
    val clockText: String = "00:00",
    val dateText: String = "",
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val wifiConnected: Boolean = true,
    val wifiName: String = "Wi-Fi",
    val volumePercent: Int = 60,
    val isMuted: Boolean = false,
    val bluetoothOn: Boolean = false,
    val audioOutputs: List<AudioOutputDevice> = emptyList(),
    val activeAudioOutputName: String = "Loa điện thoại",
)

data class DesktopShellState(
    val osPreset: DesktopOsPreset = DesktopOsPreset.WINDOWS_11,
    val activePanel: ShellPanel = ShellPanel.NONE,
    val tasks: List<DesktopTaskItem> = emptyList(),
    val mruTaskIds: List<Int> = emptyList(),
    val focusedTaskId: Int? = null,
    val pinnedPackages: List<String> = emptyList(),
    val restoreBoundsByTask: Map<Int, RectPx> = emptyMap(),
    val beforeFullscreenByTask: Map<Int, RectPx> = emptyMap(),
    val showDesktopActive: Boolean = false,
    val showDesktopSavedTaskIds: List<Int> = emptyList(),
    val altTabSelectedIndex: Int = 0,
    val altTabSnapshotIds: List<Int> = emptyList(),
    val overviewSelectedIndex: Int = 0,
    val contextMenuPkg: String? = null,
    val contextMenuTaskId: Int? = null,
    val hoveredSnapLayout: SnapLayout? = null,
    val hotCornersEnabled: Boolean = true,
    val hotCornerMap: Map<HotCornerPosition, HotCornerAction> = defaultHotCorners(),
    val armedHotCorner: HotCornerPosition? = null,
    val activeHotCornerTriggered: HotCornerPosition? = null,
    val hotCornerEnteredAtMs: Long = 0L,
    val status: SystemStatusSnapshot = SystemStatusSnapshot(),
    val searchQuery: String = "",
    val toastMessage: String? = null,
) {
    // Keep user preferences, never the previous display's tasks, menus or selection.
    fun forNewDisplay() = DesktopShellState(
        osPreset = osPreset,
        pinnedPackages = pinnedPackages,
        hotCornersEnabled = hotCornersEnabled,
        hotCornerMap = hotCornerMap,
        status = status,
    )

    fun restoreWindowBounds(taskId: Int, workArea: RectPx): RectPx =
        restoreBoundsByTask[taskId]?.takeUnless {
            it.isEmpty || WindowSnapper.detectCurrentSnap(it, workArea) == SnapLayout.MAXIMIZE
        } ?: WindowSnapper.computeBounds(SnapLayout.CENTER, workArea)

    val focusedTask: DesktopTaskItem?
        get() = tasks.firstOrNull { it.taskId == focusedTaskId }
            ?: tasks.firstOrNull { it.focused }
            ?: tasks.firstOrNull { it.visible && !it.minimized }

    fun orderedMruTasks(): List<DesktopTaskItem> {
        val byId = tasks.associateBy { it.taskId }
        val ordered = mruTaskIds.mapNotNull { byId[it] }
        val remaining = tasks.filter { it.taskId !in mruTaskIds }
        return ordered + remaining
    }

    fun sequentialTasks(): List<DesktopTaskItem> = tasks.sortedBy { it.taskId }

    fun selectedOverviewTask(): DesktopTaskItem? {
        val list = sequentialTasks()
        if (list.isEmpty()) return null
        return list[overviewSelectedIndex.coerceIn(0, list.lastIndex)]
    }

    /**
     * Stable sequential task order (by taskId) so 3-finger swipe cycles through ALL open windows
     * in order (1 -> 2 -> 3 -> 1) instead of ping-ponging between the top 2 MRU windows.
     */
    fun nextSequentialTask(reverse: Boolean = false): DesktopTaskItem? {
        val ordered = sequentialTasks()
        if (ordered.isEmpty()) return null
        if (ordered.size == 1) return ordered.first()
        val currentIdx = ordered.indexOfFirst { it.taskId == focusedTaskId }
        val nextIdx = if (currentIdx < 0) {
            if (reverse) ordered.lastIndex else 0
        } else {
            val step = if (reverse) -1 else 1
            ((currentIdx + step) % ordered.size + ordered.size) % ordered.size
        }
        return ordered[nextIdx]
    }

    companion object {
        fun defaultHotCorners(): Map<HotCornerPosition, HotCornerAction> = mapOf(
            HotCornerPosition.TOP_LEFT to HotCornerAction.MISSION_CONTROL,
            HotCornerPosition.TOP_RIGHT to HotCornerAction.QUICK_SETTINGS,
            HotCornerPosition.BOTTOM_LEFT to HotCornerAction.SPOTLIGHT,
            HotCornerPosition.BOTTOM_RIGHT to HotCornerAction.SHOW_DESKTOP,
        )
    }
}

sealed interface ShellAction {
    data class SetOsPreset(val preset: DesktopOsPreset) : ShellAction
    data class TogglePanel(val panel: ShellPanel) : ShellAction
    data class OpenPanel(val panel: ShellPanel) : ShellAction
    data object ClosePanels : ShellAction
    data class TasksUpdated(val tasks: List<DesktopTaskItem>) : ShellAction
    data class TaskFocused(val taskId: Int) : ShellAction
    data class RememberBeforeFullscreen(val taskId: Int, val bounds: RectPx) : ShellAction
    data class RememberRestoreBounds(val taskId: Int, val bounds: RectPx) : ShellAction
    data class TogglePin(val pkg: String) : ShellAction
    data class SetPinnedPackages(val packages: List<String>) : ShellAction
    data class UpdateStatus(val status: SystemStatusSnapshot) : ShellAction
    data class UpdateSearchQuery(val query: String) : ShellAction
    data class HoverSnapLayout(val layout: SnapLayout?) : ShellAction
    data object ToggleShowDesktop : ShellAction
    data class StartOrCycleAltTab(val reverse: Boolean = false) : ShellAction
    data object CommitAltTab : ShellAction
    data object CancelAltTab : ShellAction
    data class MoveOverviewSelection(val reverse: Boolean = false) : ShellAction
    data class SelectOverviewIndex(val index: Int) : ShellAction
    data object CommitOverviewSelection : ShellAction
    data class OpenAppContextMenu(val pkg: String, val taskId: Int?) : ShellAction
    data class SetHotCornersEnabled(val enabled: Boolean) : ShellAction
    data class PointerMoved(
        val x: Float,
        val y: Float,
        val displayWidth: Int,
        val displayHeight: Int,
        val nowMs: Long,
    ) : ShellAction
    data class ShowToast(val message: String?) : ShellAction
}

data class ShellReduceResult(
    val state: DesktopShellState,
    val triggeredHotCornerAction: HotCornerAction? = null,
    val committedAltTabTaskId: Int? = null,
    val committedOverviewTaskId: Int? = null,
)

object DesktopShellReducer {
    const val HOT_CORNER_RADIUS_PX = 18f
    const val HOT_CORNER_DWELL_MS = 280L

    fun reduce(state: DesktopShellState, action: ShellAction): ShellReduceResult {
        return when (action) {
            is ShellAction.SetOsPreset -> {
                val remappedPanel = when (state.activePanel) {
                    ShellPanel.START_MENU -> if (action.preset == DesktopOsPreset.MACOS) ShellPanel.SPOTLIGHT else ShellPanel.START_MENU
                    ShellPanel.SPOTLIGHT -> if (action.preset == DesktopOsPreset.WINDOWS_11) ShellPanel.START_MENU else ShellPanel.SPOTLIGHT
                    ShellPanel.MISSION_CONTROL -> if (action.preset == DesktopOsPreset.WINDOWS_11) ShellPanel.TASK_VIEW else ShellPanel.MISSION_CONTROL
                    ShellPanel.TASK_VIEW -> if (action.preset == DesktopOsPreset.MACOS) ShellPanel.MISSION_CONTROL else ShellPanel.TASK_VIEW
                    else -> state.activePanel
                }
                ShellReduceResult(state.copy(osPreset = action.preset, activePanel = remappedPanel))
            }

            is ShellAction.TogglePanel -> {
                val next = if (state.activePanel == action.panel) ShellPanel.NONE else action.panel
                val query = if (next == ShellPanel.NONE) "" else state.searchQuery
                val initialOverviewIdx = if (next == ShellPanel.MISSION_CONTROL || next == ShellPanel.TASK_VIEW) {
                    val seq = state.sequentialTasks()
                    seq.indexOfFirst { it.taskId == state.focusedTaskId }.coerceAtLeast(0)
                } else {
                    state.overviewSelectedIndex
                }
                ShellReduceResult(
                    state.copy(
                        activePanel = next,
                        searchQuery = query,
                        hoveredSnapLayout = null,
                        overviewSelectedIndex = initialOverviewIdx,
                        contextMenuPkg = if (next == ShellPanel.APP_CONTEXT_MENU) state.contextMenuPkg else null,
                        contextMenuTaskId = if (next == ShellPanel.APP_CONTEXT_MENU) state.contextMenuTaskId else null,
                    )
                )
            }

            is ShellAction.OpenPanel -> {
                val initialOverviewIdx = if (action.panel == ShellPanel.MISSION_CONTROL || action.panel == ShellPanel.TASK_VIEW) {
                    val seq = state.sequentialTasks()
                    seq.indexOfFirst { it.taskId == state.focusedTaskId }.coerceAtLeast(0)
                } else {
                    state.overviewSelectedIndex
                }
                ShellReduceResult(
                    state.copy(
                        activePanel = action.panel,
                        hoveredSnapLayout = null,
                        overviewSelectedIndex = initialOverviewIdx,
                    )
                )
            }

            ShellAction.ClosePanels -> {
                ShellReduceResult(
                    state.copy(
                        activePanel = ShellPanel.NONE,
                        searchQuery = "",
                        hoveredSnapLayout = null,
                        altTabSnapshotIds = emptyList(),
                        altTabSelectedIndex = 0,
                        contextMenuPkg = null,
                        contextMenuTaskId = null,
                    )
                )
            }

            is ShellAction.TasksUpdated -> {
                val validIds = action.tasks.map { it.taskId }.toSet()
                val existingMru = state.mruTaskIds.filter { it in validIds }
                val focused = action.tasks.firstOrNull { it.focused && it.visible && !it.minimized }?.taskId
                    ?: action.tasks.firstOrNull { it.visible && !it.minimized }?.taskId
                val newIds = action.tasks.map { it.taskId }.filter { it !in existingMru }
                val updatedMru = buildList {
                    if (focused != null && focused in validIds) add(focused)
                    existingMru.forEach { if (it != focused) add(it) }
                    newIds.forEach { if (it != focused) add(it) }
                }
                val cleanedRestore = state.restoreBoundsByTask.filterKeys { it in validIds }
                val anyVisible = action.tasks.any { it.visible && !it.minimized }
                ShellReduceResult(
                    state.copy(
                        tasks = action.tasks,
                        mruTaskIds = updatedMru,
                        focusedTaskId = focused,
                        restoreBoundsByTask = cleanedRestore,
                        beforeFullscreenByTask = state.beforeFullscreenByTask.filterKeys { it in validIds },
                        showDesktopActive = if (anyVisible) false else state.showDesktopActive,
                    )
                )
            }

            is ShellAction.TaskFocused -> {
                val mru = listOf(action.taskId) + state.mruTaskIds.filter { it != action.taskId }
                ShellReduceResult(state.copy(focusedTaskId = action.taskId, mruTaskIds = mru))
            }

            is ShellAction.RememberBeforeFullscreen -> ShellReduceResult(
                state.copy(beforeFullscreenByTask = state.beforeFullscreenByTask + (action.taskId to action.bounds))
            )

            is ShellAction.RememberRestoreBounds -> {
                ShellReduceResult(
                    state.copy(restoreBoundsByTask = state.restoreBoundsByTask + (action.taskId to action.bounds))
                )
            }

            is ShellAction.TogglePin -> {
                val next = if (action.pkg in state.pinnedPackages) {
                    state.pinnedPackages - action.pkg
                } else {
                    state.pinnedPackages + action.pkg
                }
                ShellReduceResult(state.copy(pinnedPackages = next))
            }

            is ShellAction.SetPinnedPackages -> {
                ShellReduceResult(state.copy(pinnedPackages = action.packages.distinct()))
            }

            is ShellAction.UpdateStatus -> {
                ShellReduceResult(state.copy(status = action.status))
            }

            is ShellAction.UpdateSearchQuery -> {
                ShellReduceResult(state.copy(searchQuery = action.query))
            }

            is ShellAction.HoverSnapLayout -> {
                ShellReduceResult(state.copy(hoveredSnapLayout = action.layout))
            }

            ShellAction.ToggleShowDesktop -> {
                if (!state.showDesktopActive) {
                    val visibleIds = state.tasks.filter { it.visible && !it.minimized }.map { it.taskId }
                    ShellReduceResult(
                        state.copy(
                            showDesktopActive = true,
                            showDesktopSavedTaskIds = visibleIds,
                            activePanel = ShellPanel.NONE,
                        )
                    )
                } else {
                    ShellReduceResult(
                        state.copy(
                            showDesktopActive = false,
                            showDesktopSavedTaskIds = emptyList(),
                        )
                    )
                }
            }

            is ShellAction.StartOrCycleAltTab -> {
                val snapshot = if (state.activePanel == ShellPanel.ALT_TAB_HUD && state.altTabSnapshotIds.isNotEmpty()) {
                    state.altTabSnapshotIds
                } else {
                    state.orderedMruTasks().map { it.taskId }
                }
                if (snapshot.isEmpty()) return ShellReduceResult(state)
                val step = if (action.reverse) -1 else 1
                val startIndex = if (state.activePanel == ShellPanel.ALT_TAB_HUD) {
                    state.altTabSelectedIndex
                } else {
                    0
                }
                val nextIndex = ((startIndex + step) % snapshot.size + snapshot.size) % snapshot.size
                ShellReduceResult(
                    state.copy(
                        activePanel = ShellPanel.ALT_TAB_HUD,
                        altTabSnapshotIds = snapshot,
                        altTabSelectedIndex = nextIndex,
                    )
                )
            }

            ShellAction.CommitAltTab -> {
                val targetId = state.altTabSnapshotIds.getOrNull(state.altTabSelectedIndex)
                val mru = if (targetId != null) {
                    listOf(targetId) + state.mruTaskIds.filter { it != targetId }
                } else {
                    state.mruTaskIds
                }
                ShellReduceResult(
                    state = state.copy(
                        activePanel = ShellPanel.NONE,
                        altTabSnapshotIds = emptyList(),
                        altTabSelectedIndex = 0,
                        focusedTaskId = targetId ?: state.focusedTaskId,
                        mruTaskIds = mru,
                    ),
                    committedAltTabTaskId = targetId,
                )
            }

            ShellAction.CancelAltTab -> {
                ShellReduceResult(
                    state.copy(
                        activePanel = ShellPanel.NONE,
                        altTabSnapshotIds = emptyList(),
                        altTabSelectedIndex = 0,
                    )
                )
            }

            is ShellAction.MoveOverviewSelection -> {
                val list = state.sequentialTasks()
                if (list.isEmpty()) return ShellReduceResult(state)
                val cur = state.overviewSelectedIndex.coerceIn(0, list.lastIndex)
                val step = if (action.reverse) -1 else 1
                val next = ((cur + step) % list.size + list.size) % list.size
                ShellReduceResult(state.copy(overviewSelectedIndex = next))
            }

            is ShellAction.SelectOverviewIndex -> {
                val list = state.sequentialTasks()
                val clamped = if (list.isEmpty()) 0 else action.index.coerceIn(0, list.lastIndex)
                ShellReduceResult(state.copy(overviewSelectedIndex = clamped))
            }

            ShellAction.CommitOverviewSelection -> {
                val target = state.selectedOverviewTask()
                val mru = if (target != null) {
                    listOf(target.taskId) + state.mruTaskIds.filter { it != target.taskId }
                } else {
                    state.mruTaskIds
                }
                ShellReduceResult(
                    state = state.copy(
                        activePanel = ShellPanel.NONE,
                        focusedTaskId = target?.taskId ?: state.focusedTaskId,
                        mruTaskIds = mru,
                    ),
                    committedOverviewTaskId = target?.taskId,
                )
            }

            is ShellAction.OpenAppContextMenu -> {
                ShellReduceResult(
                    state.copy(
                        activePanel = ShellPanel.APP_CONTEXT_MENU,
                        contextMenuPkg = action.pkg,
                        contextMenuTaskId = action.taskId,
                    )
                )
            }

            is ShellAction.SetHotCornersEnabled -> {
                ShellReduceResult(
                    state.copy(
                        hotCornersEnabled = action.enabled,
                        armedHotCorner = null,
                        activeHotCornerTriggered = null,
                    )
                )
            }

            is ShellAction.PointerMoved -> {
                if (!state.hotCornersEnabled || action.displayWidth <= 0 || action.displayHeight <= 0) {
                    return ShellReduceResult(state)
                }
                val corner = detectCorner(action.x, action.y, action.displayWidth, action.displayHeight)
                if (corner == null) {
                    return ShellReduceResult(
                        state.copy(
                            armedHotCorner = null,
                            activeHotCornerTriggered = null,
                            hotCornerEnteredAtMs = 0L,
                        )
                    )
                }
                if (corner == state.activeHotCornerTriggered) {
                    return ShellReduceResult(state)
                }
                if (corner != state.armedHotCorner) {
                    return ShellReduceResult(
                        state.copy(
                            armedHotCorner = corner,
                            hotCornerEnteredAtMs = action.nowMs,
                        )
                    )
                }
                val dwell = action.nowMs - state.hotCornerEnteredAtMs
                if (dwell >= HOT_CORNER_DWELL_MS) {
                    val cornerAction = state.hotCornerMap[corner] ?: HotCornerAction.NONE
                    return ShellReduceResult(
                        state = state.copy(activeHotCornerTriggered = corner),
                        triggeredHotCornerAction = cornerAction.takeIf { it != HotCornerAction.NONE },
                    )
                }
                ShellReduceResult(state)
            }

            is ShellAction.ShowToast -> {
                ShellReduceResult(state.copy(toastMessage = action.message))
            }
        }
    }

    private fun detectCorner(x: Float, y: Float, w: Int, h: Int): HotCornerPosition? {
        val r = HOT_CORNER_RADIUS_PX
        return when {
            x <= r && y <= r -> HotCornerPosition.TOP_LEFT
            x >= w - r && y <= r -> HotCornerPosition.TOP_RIGHT
            x <= r && y >= h - r -> HotCornerPosition.BOTTOM_LEFT
            x >= w - r && y >= h - r -> HotCornerPosition.BOTTOM_RIGHT
            else -> null
        }
    }
}
