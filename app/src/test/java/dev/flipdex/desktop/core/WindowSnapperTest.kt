package dev.flipdex.desktop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowSnapperTest {
    private val fhdWin11 = WindowSnapper.computeWorkArea(1920, 1080, WorkAreaInsets(top = 0, bottom = 56))
    private val fhdMac = WindowSnapper.computeWorkArea(1920, 1080, WorkAreaInsets(top = 34, bottom = 74))

    @Test
    fun leftAndRightHalvesDoNotOverlapAndRespectGaps() {
        val left = WindowSnapper.computeBounds(SnapLayout.LEFT, fhdWin11)
        val right = WindowSnapper.computeBounds(SnapLayout.RIGHT, fhdWin11)
        assertTrue(left.right < right.left)
        assertEquals(WindowSnapper.DEFAULT_GAP_PX, right.left - left.right)
        assertEquals(fhdWin11.top + WindowSnapper.DEFAULT_GAP_PX, left.top)
        assertEquals(fhdWin11.bottom - WindowSnapper.DEFAULT_GAP_PX, left.bottom)
        assertEquals(fhdWin11.right - WindowSnapper.DEFAULT_GAP_PX, right.right)
    }

    @Test
    fun oddPixelDisplaySplitsCleanlyWithoutOverlap() {
        val odd = RectPx(0, 0, 1367, 769)
        val tl = WindowSnapper.computeBounds(SnapLayout.TOP_LEFT, odd)
        val tr = WindowSnapper.computeBounds(SnapLayout.TOP_RIGHT, odd)
        val bl = WindowSnapper.computeBounds(SnapLayout.BOTTOM_LEFT, odd)
        val br = WindowSnapper.computeBounds(SnapLayout.BOTTOM_RIGHT, odd)
        assertTrue(tl.right < tr.left)
        assertTrue(tl.bottom < bl.top)
        assertEquals(tr.right, br.right)
        assertEquals(bl.bottom, br.bottom)
    }

    @Test
    fun macOsWorkAreaRespectsTopMenuBarAndBottomDock() {
        val max = WindowSnapper.computeBounds(SnapLayout.MAXIMIZE, fhdMac)
        assertEquals(34 + WindowSnapper.DEFAULT_GAP_PX, max.top)
        assertEquals(1080 - 74 - WindowSnapper.DEFAULT_GAP_PX, max.bottom)
    }

    @Test
    fun winArrowStateMachineTransitionsAccurately() {
        val floating = RectPx(200, 150, 1100, 800)
        // Floating + Win+Left -> Snap Left
        val r1 = WindowSnapper.nextForWinArrow(ArrowDirection.LEFT, floating, fhdWin11, restoreBounds = floating)
        assertTrue(r1 is WinArrowResult.Snap && r1.layout == SnapLayout.LEFT)
        val leftBounds = (r1 as WinArrowResult.Snap).bounds

        // Left + Win+Up -> TopLeft quarter
        val r2 = WindowSnapper.nextForWinArrow(ArrowDirection.UP, leftBounds, fhdWin11, restoreBounds = floating)
        assertTrue(r2 is WinArrowResult.Snap && r2.layout == SnapLayout.TOP_LEFT)

        // Left + Win+Right -> Restore original floating bounds
        val r3 = WindowSnapper.nextForWinArrow(ArrowDirection.RIGHT, leftBounds, fhdWin11, restoreBounds = floating)
        assertTrue(r3 is WinArrowResult.Restore && r3.bounds == floating)

        // Maximized + Win+Down -> Restore; Floating + Win+Down -> Minimize
        val maxBounds = WindowSnapper.computeBounds(SnapLayout.MAXIMIZE, fhdWin11)
        val r4 = WindowSnapper.nextForWinArrow(ArrowDirection.DOWN, maxBounds, fhdWin11, restoreBounds = floating)
        assertTrue(r4 is WinArrowResult.Restore && r4.bounds == floating)
        val r5 = WindowSnapper.nextForWinArrow(ArrowDirection.DOWN, floating, fhdWin11, restoreBounds = floating)
        assertEquals(WinArrowResult.Minimize, r5)
    }

    @Test
    fun tileAllProducesExactCountsAndValidRects() {
        for (n in 1..5) {
            val rects = WindowSnapper.computeTileAll(n, fhdWin11)
            assertEquals(n, rects.size)
            rects.forEach { r ->
                assertTrue(r.left >= fhdWin11.left)
                assertTrue(r.top >= fhdWin11.top)
                assertTrue(r.right <= fhdWin11.right)
                assertTrue(r.bottom <= fhdWin11.bottom)
                assertTrue(r.width > 0 && r.height > 0)
            }
        }
    }

    @Test
    fun cascadeWrapsDeterministicWithinWorkArea() {
        val c0 = WindowSnapper.computeBounds(SnapLayout.CASCADE, fhdWin11, cascadeIndex = 0)
        val c1 = WindowSnapper.computeBounds(SnapLayout.CASCADE, fhdWin11, cascadeIndex = 1)
        assertEquals(WindowSnapper.CASCADE_STEP_PX, c1.left - c0.left)
        assertEquals(WindowSnapper.CASCADE_STEP_PX, c1.top - c0.top)
    }

    @Test
    fun clampWindowIfIntrudingKeepsWindowsAboveTaskbarAndBelowMenuBar() {
        // Window extending underneath Windows 11 taskbar (bottom = 1080 > workArea.bottom = 1024)
        val intrudingBottom = RectPx(100, 100, 1000, 1080)
        val clampedWin = WindowSnapper.clampWindowIfIntruding(intrudingBottom, fhdWin11)!!
        assertTrue(clampedWin.bottom <= fhdWin11.bottom)
        assertTrue(clampedWin.top >= fhdWin11.top)

        // Window already safely inside workArea returns null (no resize needed)
        val safe = RectPx(100, 100, 1000, 900)
        assertEquals(null, WindowSnapper.clampWindowIfIntruding(safe, fhdWin11))

        // Window intruding into macOS top menu bar and bottom dock
        val intrudingMac = RectPx(50, 0, 1200, 1080)
        val clampedMac = WindowSnapper.clampWindowIfIntruding(intrudingMac, fhdMac)!!
        assertTrue(clampedMac.top >= fhdMac.top)
        assertTrue(clampedMac.bottom <= fhdMac.bottom)
    }
}
