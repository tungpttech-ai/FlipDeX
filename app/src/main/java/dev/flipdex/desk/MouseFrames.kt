package dev.flipdex.desk

/** Serialized by DeskMouse.lock. A report from one receiver must never release another's button. */
internal class MouseFrames {
    private var timerPending = false

    /** Called under the same lock by the input readers and timer. */
    fun scheduleFlush(schedule: (() -> Unit) -> Unit, emit: () -> Unit) {
        if (timerPending || (dx == 0f && dy == 0f)) return
        timerPending = true
        schedule {
            timerPending = false
            emit()
        }
    }

    private val pressed = mutableMapOf<String, Int>()
    var dx = 0f
        private set
    var dy = 0f
        private set

    fun buttons(source: String, mask: Int): Int {
        if (mask == 0) pressed.remove(source) else pressed[source] = mask
        return pressed.values.fold(0) { a, b -> a or b }
    }

    fun reset() {
        pressed.clear()
        dx = 0f
        dy = 0f
    }

    fun add(x: Float, y: Float) {
        dx += x
        dy += y
    }

    fun flush(emit: (Float, Float) -> Unit) {
        val x = dx
        val y = dy
        dx = 0f
        dy = 0f
        if (x != 0f || y != 0f) emit(x, y)
    }
}
