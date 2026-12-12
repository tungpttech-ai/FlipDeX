package dev.flipdex.desktop.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptionVisibilityTest {
    private val chrome = DesktopTaskItem(1, "chrome", "Chrome", true, bounds = RectPx(0, 0, 2160, 1385))
    private val video = DesktopTaskItem(2, "video", "Video", true, bounds = RectPx(72, 52, 2160, 1385))
    private fun ids(vararg tasks: DesktopTaskItem) =
        visibleCaptionTasks(tasks.toList(), 32, false, 0).map { it.taskId }

    @Test fun backgroundBarCannotCoverForegroundContent() {
        assertEquals(listOf(1), ids(chrome, video))
        assertEquals(listOf(2, 1), ids(video, chrome))
        assertEquals(listOf(2), ids(chrome.copy(minimized = true), video))
    }

    @Test fun adjacentWindowsKeepBothBarsButPartialOverlapHidesRearBar() {
        val left = chrome.copy(bounds = RectPx(0, 0, 1080, 1385))
        val right = video.copy(bounds = RectPx(1080, 0, 2160, 1385))
        assertEquals(listOf(1, 2), ids(left, right))
        assertEquals(listOf(1), ids(left, right.copy(bounds = right.bounds.copy(left = 1079))))
        assertEquals(listOf(2), ids(right, left.copy(bounds = left.bounds.copy(right = 1081))))
    }

    @Test fun evenWindowsWithoutCaptionsBlockBackgroundControls() {
        assertEquals(emptyList<Int>(), ids(chrome.copy(fullscreen = true), video))
        assertEquals(emptyList<Int>(), ids(chrome.copy(bounds = RectPx(0, 0, 200, 400)), video))
    }
}
