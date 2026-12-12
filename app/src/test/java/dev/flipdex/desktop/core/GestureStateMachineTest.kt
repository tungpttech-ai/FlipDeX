package dev.flipdex.desktop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureStateMachineTest {
    @Test
    fun singleTapAndDoubleTapEmitLeftClicks() {
        val sm = GestureStateMachine()
        sm.onPointerFrame(listOf(TouchPoint(1, 100f, 100f)), 1000L)
        val up1 = sm.onPointerFrame(emptyList(), 1080L)
        assertTrue(up1.any { it == GestureOutput.LeftClick(doubleClick = false) })

        assertTrue(sm.onPointerFrame(listOf(TouchPoint(2, 102f, 101f)), 1200L).isEmpty())
        val up2 = sm.onPointerFrame(emptyList(), 1260L)
        assertEquals(listOf(GestureOutput.LeftClick(true)), up2.filterIsInstance<GestureOutput.LeftClick>())
        assertFalse(up2.any { it is GestureOutput.SetLeftButton })
    }

    private fun finger(x: Float) = listOf(TouchPoint(1, x, 100f))

    @Test fun shortStrokeAndImmediateRetouchOnlyMove() {
        val sm = GestureStateMachine()
        for (time in listOf(0L, 1000L, 1120L, 1250L)) {
            val out = sm.onPointerFrame(finger(100f), time) +
                sm.onPointerFrame(finger(102f), time + 10) +
                sm.onPointerFrame(finger(109f), time + 20) +
                sm.onPointerFrame(finger(100f), time + 31) +
                sm.onPointerFrame(emptyList(), time + 45)
            assertTrue(out.any { it is GestureOutput.MoveCursor })
            assertFalse(out.any { it is GestureOutput.LeftClick || it is GestureOutput.SetLeftButton })
        }
    }

    @Test fun tapThenGlideDoesNotPressOrDragEvenWhenGlideContinues() {
        val sm = GestureStateMachine()
        sm.onPointerFrame(finger(100f), 1000)
        assertTrue(sm.onPointerFrame(finger(102f), 1010).isEmpty())
        assertTrue(sm.onPointerFrame(emptyList(), 1030).contains(GestureOutput.LeftClick()))
        val out = sm.onPointerFrame(finger(101f), 1080) +
            sm.onPointerFrame(finger(109f), 1100) +
            sm.onPointerFrame(finger(150f), 1400) +
            sm.onPointerFrame(emptyList(), 1410)
        assertEquals(2, out.filterIsInstance<GestureOutput.MoveCursor>().size)
        assertFalse(out.any { it is GestureOutput.LeftClick || it is GestureOutput.SetLeftButton })
    }

    @Test fun explicitDragPressesOnceAndReleases() {
        val sm = GestureStateMachine()
        sm.onPointerFrame(finger(100f), 1000)
        sm.onPointerFrame(emptyList(), 1040)
        sm.requestDrag(true)
        assertTrue(sm.onPointerFrame(finger(103f), 1100).isEmpty())
        val start = sm.onPointerFrame(finger(123f), 1300)
        assertEquals(GestureOutput.SetLeftButton(true), start.first())
        assertTrue(start.last() is GestureOutput.MoveCursor)
        val end = sm.onPointerFrame(emptyList(), 1500)
        assertEquals(GestureOutput.SetLeftButton(false), end.first())
        assertFalse(end.any { it is GestureOutput.LeftClick })
    }

    @Test fun searchClickThenPauseAndGlideNeverHoldsLeftButton() {
        for (pause in listOf(0L, 180L, 300L, 700L, 2000L)) {
            val sm = GestureStateMachine()
            sm.onPointerFrame(finger(100f), 1000)
            assertTrue(sm.onPointerFrame(emptyList(), 1050).contains(GestureOutput.LeftClick()))
            val glide = sm.onPointerFrame(finger(100f), 1150) +
                sm.onPointerFrame(finger(102f), 1150 + pause) +
                sm.onPointerFrame(finger(115f), 1160 + pause) +
                sm.onPointerFrame(emptyList(), 1210 + pause)
            assertTrue(glide.any { it is GestureOutput.MoveCursor })
            assertFalse(glide.any { it is GestureOutput.SetLeftButton || it is GestureOutput.LeftClick })
            sm.onPointerFrame(finger(115f), 1300 + pause)
            assertTrue(sm.onPointerFrame(emptyList(), 1340 + pause).contains(GestureOutput.LeftClick()))
        }
    }

    @Test fun cancelledOrUnusedDragCannotAffectNextStroke() {
        for (cancel in listOf("toggle", "reset", "tap", "multi")) {
            val sm = GestureStateMachine()
            sm.requestDrag(true)
            when (cancel) {
                "toggle" -> sm.requestDrag(false)
                "reset" -> sm.reset()
                "tap" -> {
                    sm.onPointerFrame(finger(100f), 1000)
                    assertFalse(sm.onPointerFrame(emptyList(), 1050).any { it is GestureOutput.LeftClick })
                }
                "multi" -> {
                    sm.onPointerFrame(finger(100f) + TouchPoint(2, 200f, 100f), 1000)
                    sm.onPointerFrame(emptyList(), 1050)
                }
            }
            sm.onPointerFrame(finger(100f), 1100)
            assertFalse(sm.onPointerFrame(finger(150f), 1400).any { it is GestureOutput.SetLeftButton })
        }
    }

    @Test fun movingFromAnotherLocationOrAfterResetCannotDrag() {
        for (reset in listOf(false, true)) {
            val sm = GestureStateMachine()
            sm.onPointerFrame(finger(100f), 1000)
            sm.onPointerFrame(emptyList(), 1030)
            if (reset) sm.reset()
            val x = if (reset) 100f else 400f
            val out = sm.onPointerFrame(finger(x), 1100) +
                sm.onPointerFrame(finger(x + 15f), 1350)
            assertFalse(out.any { it is GestureOutput.SetLeftButton })
        }
    }

    @Test
    fun twoFingerTapEmitsRightClick() {
        val sm = GestureStateMachine()
        sm.onPointerFrame(listOf(TouchPoint(1, 100f, 100f), TouchPoint(2, 180f, 100f)), 2000L)
        val up = sm.onPointerFrame(emptyList(), 2090L)
        assertTrue(up.any { it == GestureOutput.RightClick })
    }

    @Test
    fun naturalScrollReversesDirectionAndProducesCancellableMomentum() {
        val mac = GestureStateMachine(TouchpadConfig(DesktopOsPreset.MACOS, naturalScroll = true))
        val win = GestureStateMachine(TouchpadConfig(DesktopOsPreset.WINDOWS_11, naturalScroll = false))

        mac.onPointerFrame(listOf(TouchPoint(1, 100f, 100f), TouchPoint(2, 180f, 100f)), 0L)
        mac.onPointerFrame(listOf(TouchPoint(1, 100f, 130f), TouchPoint(2, 180f, 130f)), 16L)
        val macScroll = mac.onPointerFrame(listOf(TouchPoint(1, 100f, 190f), TouchPoint(2, 180f, 190f)), 32L)
            .filterIsInstance<GestureOutput.Scroll>().first()

        win.onPointerFrame(listOf(TouchPoint(1, 100f, 100f), TouchPoint(2, 180f, 100f)), 0L)
        win.onPointerFrame(listOf(TouchPoint(1, 100f, 130f), TouchPoint(2, 180f, 130f)), 16L)
        val winScroll = win.onPointerFrame(listOf(TouchPoint(1, 100f, 190f), TouchPoint(2, 180f, 190f)), 32L)
            .filterIsInstance<GestureOutput.Scroll>().first()

        assertTrue(macScroll.dy > 0f)
        assertTrue(winScroll.dy < 0f)

        // Release and verify inertia ticks forward then cancels immediately on new contact
        mac.onPointerFrame(emptyList(), 48L)
        assertTrue(mac.hasMomentum)
        assertNotNull(mac.stepMomentum(16L))
        mac.onPointerFrame(listOf(TouchPoint(3, 50f, 50f)), 80L)
        assertFalse(mac.hasMomentum)
    }

    @Test
    fun threeFingerSwipesOpenOverviewDesktopAndSwitchApp() {
        val sm = GestureStateMachine(TouchpadConfig(DesktopOsPreset.MACOS))
        // Swipe Up -> Mission Control
        sm.onPointerFrame(listOf(TouchPoint(1, 100f, 300f), TouchPoint(2, 160f, 300f), TouchPoint(3, 220f, 300f)), 0L)
        val upOut = sm.onPointerFrame(listOf(TouchPoint(1, 100f, 180f), TouchPoint(2, 160f, 180f), TouchPoint(3, 220f, 180f)), 40L)
        assertTrue(upOut.any { it == GestureOutput.OpenOverview })
        sm.onPointerFrame(emptyList(), 60L)

        // Swipe Down -> Show Desktop
        sm.onPointerFrame(listOf(TouchPoint(1, 100f, 100f), TouchPoint(2, 160f, 100f), TouchPoint(3, 220f, 100f)), 100L)
        val downOut = sm.onPointerFrame(listOf(TouchPoint(1, 100f, 220f), TouchPoint(2, 160f, 220f), TouchPoint(3, 220f, 220f)), 140L)
        assertTrue(downOut.any { it == GestureOutput.ShowDesktop })
        sm.onPointerFrame(emptyList(), 160L)

        // 3-finger Tap -> Spotlight / Start Menu
        sm.onPointerFrame(listOf(TouchPoint(1, 100f, 100f), TouchPoint(2, 160f, 100f), TouchPoint(3, 220f, 100f)), 300L)
        val tapOut = sm.onPointerFrame(emptyList(), 380L)
        assertTrue(tapOut.any { it == GestureOutput.OpenSearch })
    }

    @Test
    fun fourFingerSwipesSnapAndMinimizeWindows() {
        val sm = GestureStateMachine()
        val start = listOf(TouchPoint(1, 300f, 300f), TouchPoint(2, 340f, 300f), TouchPoint(3, 380f, 300f), TouchPoint(4, 420f, 300f))
        sm.onPointerFrame(start, 0L)
        val snapLeft = sm.onPointerFrame(start.map { it.copy(x = it.x - 120f) }, 50L)
        assertEquals(SnapLayout.LEFT, snapLeft.filterIsInstance<GestureOutput.SnapWindow>().first().layout)
        sm.onPointerFrame(emptyList(), 80L)

        sm.onPointerFrame(start, 200L)
        val minimize = sm.onPointerFrame(start.map { it.copy(y = it.y + 120f) }, 250L)
        assertTrue(minimize.any { it == GestureOutput.MinimizeWindow })
    }

    @Test
    fun staggeredWideTwoFingerTapEmitsRightClickAndNeverFalseNavigates() {
        val sm = GestureStateMachine()
        // Two wide stationary fingers (300px apart), one lifts 10ms before the other
        sm.onPointerFrame(listOf(TouchPoint(1, 100f, 100f), TouchPoint(2, 400f, 100f)), 3000L)
        sm.onPointerFrame(listOf(TouchPoint(1, 100f, 100f)), 3050L)
        val release = sm.onPointerFrame(emptyList(), 3060L)
        assertTrue(release.any { it == GestureOutput.RightClick })
        assertFalse(release.any { it == GestureOutput.BrowserBack || it == GestureOutput.BrowserForward })
    }
}
