package dev.flipdex.desk

import org.junit.Assert.assertEquals
import org.junit.Test

class MouseFramesTest {
    @Test fun finalDeltaIsDeliveredOnceEvenWhenTimerFiresAfterRelease() {
        val frames = MouseFrames()
        val moves = mutableListOf<Pair<Float, Float>>()
        frames.add(5f, -2f)
        frames.add(-1f, 1f)
        frames.flush { x, y -> moves.add(x to y) }
        frames.flush { x, y -> moves.add(x to y) }
        assertEquals(listOf(4f to -1f), moves)
    }

    @Test fun trailingTimerDoesNotRequireAnotherHidReport() {
        val frames = MouseFrames()
        val timers = mutableListOf<() -> Unit>()
        val moves = mutableListOf<Pair<Float, Float>>()
        repeat(4) {
            frames.add(1f, -2f)
            frames.scheduleFlush({ timers.add(it) }) {
                frames.flush { x, y -> moves.add(x to y) }
            }
        }
        timers.single().invoke()
        assertEquals(listOf(4f to -8f), moves)
    }

    @Test fun lockClearsButtonsAndQueuedMotion() {
        val frames = MouseFrames()
        frames.buttons("mouse", 1)
        frames.add(5f, -2f)
        frames.reset()
        assertEquals(0, frames.buttons("pad", 0))
        frames.flush { _, _ -> error("Stale motion") }
    }

    @Test fun secondaryReceiverCannotCancelDrag() {
        val frames = MouseFrames()
        assertEquals(1, frames.buttons("event17", 1))
        assertEquals(1, frames.buttons("event18", 0))
        assertEquals(3, frames.buttons("event18", 2))
        assertEquals(1, frames.buttons("event18", 0))
        assertEquals(0, frames.buttons("event17", 0))
    }

    @Test fun tapDuringPadDragDoesNotReleasePhysicalButton() {
        val frames = MouseFrames()
        frames.buttons("mouse", 1)
        frames.buttons("pad", 1)
        frames.buttons("tap", 1)
        assertEquals(1, frames.buttons("tap", 0))
        assertEquals(1, frames.buttons("pad", 0))
        assertEquals(0, frames.buttons("mouse", 0))
    }
}
