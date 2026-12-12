package dev.flipdex.desktop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WindowDragTest {
    private val work = RectPx(0, 34, 1920, 1006)
    private val original = RectPx(100, 80, 900, 580)
    private val drag = WindowDrag(original, work, null, 300f, 90f, 12)

    @Test fun movingOverlayDoesNotAccumulateDrift() {
        repeat(100) { assertEquals(RectPx(140, 120, 940, 620), drag.move(340f, 130f)) }
        assertEquals(original, drag.move(300f, 90f))
    }

    @Test fun clampsToMenuAndDock() {
        assertEquals(RectPx(0, 34, 800, 534), drag.move(-10f, 0f))
        assertEquals(RectPx(1120, 506, 1920, 1006), drag.move(1919f, 1079f))
    }

    @Test fun cornersTakePriorityOverEdges() {
        assertEquals(SnapLayout.TOP_LEFT, drag.snap(1f, 0f))
        assertEquals(SnapLayout.TOP_RIGHT, drag.snap(1919f, 40f))
        assertEquals(SnapLayout.BOTTOM_LEFT, drag.snap(0f, 1079f))
        assertEquals(SnapLayout.BOTTOM_RIGHT, drag.snap(1919f, 1079f))
        assertEquals(SnapLayout.MAXIMIZE, drag.snap(960f, 36f))
        assertEquals(SnapLayout.LEFT, drag.snap(2f, 520f))
        assertEquals(SnapLayout.RIGHT, drag.snap(1919f, 520f))
        assertNull(drag.snap(960f, 520f))
    }

    @Test fun pullingMaximizedWindowRestoresSizeUnderPointer() {
        val max = WindowSnapper.computeBounds(SnapLayout.MAXIMIZE, work)
        val session = WindowDrag(max, work, original, 960f, max.top + 10f, 12)
        assertEquals(RectPx(400, 190, 1200, 690), session.move(800f, 200f))
    }
}
