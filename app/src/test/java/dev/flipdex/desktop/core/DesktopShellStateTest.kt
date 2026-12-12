package dev.flipdex.desktop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopShellStateTest {
    private val tasks = listOf(
        DesktopTaskItem(1, "com.android.chrome", "Chrome", visible = true, focused = true),
        DesktopTaskItem(2, "com.google.android.youtube", "YouTube", visible = true, focused = false),
        DesktopTaskItem(3, "com.android.settings", "Settings", visible = false, minimized = true),
    )

    @Test
    fun livePresetSwitchRemapsActivePanels() {
        var s = DesktopShellState(osPreset = DesktopOsPreset.WINDOWS_11, activePanel = ShellPanel.START_MENU)
        s = DesktopShellReducer.reduce(s, ShellAction.SetOsPreset(DesktopOsPreset.MACOS)).state
        assertEquals(DesktopOsPreset.MACOS, s.osPreset)
        assertEquals(ShellPanel.SPOTLIGHT, s.activePanel)

        s = DesktopShellReducer.reduce(s, ShellAction.OpenPanel(ShellPanel.MISSION_CONTROL)).state
        s = DesktopShellReducer.reduce(s, ShellAction.SetOsPreset(DesktopOsPreset.WINDOWS_11)).state
        assertEquals(ShellPanel.TASK_VIEW, s.activePanel)
    }

    @Test
    fun altTabCyclesFreezesSnapshotAndCommitsFocusedTask() {
        var s = DesktopShellReducer.reduce(DesktopShellState(), ShellAction.TasksUpdated(tasks)).state
        val r1 = DesktopShellReducer.reduce(s, ShellAction.StartOrCycleAltTab(reverse = false))
        s = r1.state
        assertEquals(ShellPanel.ALT_TAB_HUD, s.activePanel)
        assertEquals(1, s.altTabSelectedIndex)

        val r2 = DesktopShellReducer.reduce(s, ShellAction.CommitAltTab)
        assertEquals(2, r2.committedAltTabTaskId)
        assertEquals(ShellPanel.NONE, r2.state.activePanel)
        assertEquals(2, r2.state.focusedTaskId)
        assertEquals(2, r2.state.mruTaskIds.first())
    }

    @Test
    fun hotCornerFiresOnceAfterDwellAndRearmsOnExit() {
        var s = DesktopShellState(hotCornersEnabled = true)
        // Enter top-left at t=1000
        val r1 = DesktopShellReducer.reduce(s, ShellAction.PointerMoved(5f, 5f, 1920, 1080, 1000L))
        s = r1.state
        assertNull(r1.triggeredHotCornerAction)

        // Still before dwell threshold at t=1150
        val r2 = DesktopShellReducer.reduce(s, ShellAction.PointerMoved(4f, 4f, 1920, 1080, 1150L))
        s = r2.state
        assertNull(r2.triggeredHotCornerAction)

        // Dwell threshold passed at t=1320 -> triggers MISSION_CONTROL once
        val r3 = DesktopShellReducer.reduce(s, ShellAction.PointerMoved(3f, 3f, 1920, 1080, 1320L))
        s = r3.state
        assertEquals(HotCornerAction.MISSION_CONTROL, r3.triggeredHotCornerAction)

        // Staying in corner does NOT re-fire
        val r4 = DesktopShellReducer.reduce(s, ShellAction.PointerMoved(2f, 2f, 1920, 1080, 1800L))
        s = r4.state
        assertNull(r4.triggeredHotCornerAction)

        // Exit corner, re-enter, dwell -> triggers again
        s = DesktopShellReducer.reduce(s, ShellAction.PointerMoved(500f, 500f, 1920, 1080, 1900L)).state
        s = DesktopShellReducer.reduce(s, ShellAction.PointerMoved(2f, 2f, 1920, 1080, 2000L)).state
        val r5 = DesktopShellReducer.reduce(s, ShellAction.PointerMoved(2f, 2f, 1920, 1080, 2350L))
        assertEquals(HotCornerAction.MISSION_CONTROL, r5.triggeredHotCornerAction)
    }

    @Test
    fun showDesktopSavesVisibleTasksAndTogglesBack() {
        var s = DesktopShellReducer.reduce(DesktopShellState(), ShellAction.TasksUpdated(tasks)).state
        s = DesktopShellReducer.reduce(s, ShellAction.ToggleShowDesktop).state
        assertTrue(s.showDesktopActive)
        assertEquals(listOf(1, 2), s.showDesktopSavedTaskIds)

        s = DesktopShellReducer.reduce(s, ShellAction.ToggleShowDesktop).state
        assertEquals(false, s.showDesktopActive)
    }

    @Test
    fun sequentialWindowSwitchCyclesAllWindowsInOrderWithoutPingPong() {
        var s = DesktopShellReducer.reduce(DesktopShellState(), ShellAction.TasksUpdated(tasks)).state
        assertEquals(1, s.focusedTaskId)

        // Forward: 1 -> 2 -> 3 -> 1
        val n1 = s.nextSequentialTask(reverse = false)!!
        assertEquals(2, n1.taskId)
        s = DesktopShellReducer.reduce(s, ShellAction.TaskFocused(n1.taskId)).state

        val n2 = s.nextSequentialTask(reverse = false)!!
        assertEquals(3, n2.taskId)
        s = DesktopShellReducer.reduce(s, ShellAction.TaskFocused(n2.taskId)).state

        val n3 = s.nextSequentialTask(reverse = false)!!
        assertEquals(1, n3.taskId)
        s = DesktopShellReducer.reduce(s, ShellAction.TaskFocused(n3.taskId)).state

        // Reverse: 1 -> 3 -> 2
        val p1 = s.nextSequentialTask(reverse = true)!!
        assertEquals(3, p1.taskId)
    }

    @Test
    fun taskViewMovesSelectionWithThreeFingerSwipeAndOpensOnCommit() {
        var s = DesktopShellReducer.reduce(DesktopShellState(), ShellAction.TasksUpdated(tasks)).state
        s = DesktopShellReducer.reduce(s, ShellAction.OpenPanel(ShellPanel.TASK_VIEW)).state
        assertEquals(0, s.overviewSelectedIndex)

        s = DesktopShellReducer.reduce(s, ShellAction.MoveOverviewSelection(reverse = false)).state
        assertEquals(1, s.overviewSelectedIndex)
        assertEquals(2, s.selectedOverviewTask()?.taskId)

        val commit = DesktopShellReducer.reduce(s, ShellAction.CommitOverviewSelection)
        assertEquals(2, commit.committedOverviewTaskId)
        assertEquals(ShellPanel.NONE, commit.state.activePanel)
        assertEquals(2, commit.state.focusedTaskId)
    }

    @Test
    fun appContextMenuOpensAndClosesCleanly() {
        var s = DesktopShellState()
        s = DesktopShellReducer.reduce(s, ShellAction.OpenAppContextMenu("com.android.chrome", 1)).state
        assertEquals(ShellPanel.APP_CONTEXT_MENU, s.activePanel)
        assertEquals("com.android.chrome", s.contextMenuPkg)
        assertEquals(1, s.contextMenuTaskId)

        s = DesktopShellReducer.reduce(s, ShellAction.ClosePanels).state
        assertEquals(ShellPanel.NONE, s.activePanel)
        assertNull(s.contextMenuPkg)
    }

    @Test fun fullscreenFromMaximizedPreservesOriginalWindow() {
        val area = RectPx(0, 0, 2160, 1385)
        val original = RectPx(220, 90, 1380, 900)
        var state = DesktopShellState(tasks = tasks)
        fun apply(action: ShellAction) {
            state = DesktopShellReducer.reduce(state, action).state
        }
        apply(ShellAction.RememberRestoreBounds(1, original))
        repeat(2) {
            apply(ShellAction.RememberBeforeFullscreen(1, area))
            apply(ShellAction.TasksUpdated(listOf(tasks.first().copy(fullscreen = true))))
            assertEquals(area, state.beforeFullscreenByTask[1])
            apply(ShellAction.TasksUpdated(listOf(tasks.first().copy(bounds = area))))
            assertEquals(original, state.restoreWindowBounds(1, area))
        }
        apply(ShellAction.TasksUpdated(emptyList()))
        assertTrue(state.beforeFullscreenByTask.isEmpty())
        assertTrue(state.restoreBoundsByTask.isEmpty())
    }

    @Test fun restoreWithoutSmallerBoundsUsesCenteredWindow() {
        val area = RectPx(0, 0, 2160, 1385)
        val state = DesktopShellState(restoreBoundsByTask = mapOf(1 to area))
        val centered = WindowSnapper.computeBounds(SnapLayout.CENTER, area)
        assertEquals(centered, state.restoreWindowBounds(1, area))
        assertEquals(centered, state.restoreWindowBounds(2, area))
    }

    @Test fun reconnectForgetsOldTaskIdsAndPreservesPins() {
        val previous = DesktopShellState(
            tasks = tasks, focusedTaskId = 1, mruTaskIds = listOf(1, 2),
            pinnedPackages = listOf("com.android.chrome"),
            activePanel = ShellPanel.APP_CONTEXT_MENU, contextMenuTaskId = 2,
            showDesktopSavedTaskIds = listOf(1, 2), altTabSnapshotIds = listOf(2, 1),
            beforeFullscreenByTask = mapOf(1 to RectPx(0, 0, 1200, 900)),
        )
        assertEquals(DesktopShellState(pinnedPackages = previous.pinnedPackages), previous.forNewDisplay())
    }

    @Test fun minimizingAndClosingLastTaskClearsFocus() {
        val original = DesktopShellState(tasks = tasks.take(1), focusedTaskId = 1)
        val hidden = tasks.first().copy(visible = false, minimized = true, focused = false, fullscreen = true)
        val minimized = DesktopShellReducer.reduce(original, ShellAction.TasksUpdated(listOf(hidden))).state
        assertNull(minimized.focusedTask)
        val closed = DesktopShellReducer.reduce(minimized, ShellAction.TasksUpdated(emptyList())).state
        assertTrue(closed.tasks.isEmpty())
        assertTrue(closed.mruTaskIds.isEmpty())
        assertNull(closed.focusedTaskId)
    }
}
