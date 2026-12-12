package dev.flipdex.desktop.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

data class TouchPoint(val id: Long, val x: Float, val y: Float)

data class TouchpadConfig(
    val osPreset: DesktopOsPreset = DesktopOsPreset.WINDOWS_11,
    val sensitivity: Float = 1.8f,
    val naturalScroll: Boolean = false,
    val swipeSlopScale: Float = 1.0f,
)

sealed interface GestureOutput {
    data class MoveCursor(val dx: Float, val dy: Float) : GestureOutput
    data class LeftClick(val doubleClick: Boolean = false) : GestureOutput
    data object RightClick : GestureOutput
    data class SetLeftButton(val down: Boolean) : GestureOutput
    data class Scroll(val dx: Float, val dy: Float) : GestureOutput
    data class Zoom(val zoomIn: Boolean) : GestureOutput
    data object BrowserBack : GestureOutput
    data object BrowserForward : GestureOutput
    data object OpenOverview : GestureOutput      // Mission Control (macOS) / Task View (Win11)
    data object ShowDesktop : GestureOutput       // Show Desktop (Win+D / Expose)
    data object OpenSearch : GestureOutput        // Spotlight (macOS) / Start Menu (Win11)
    data object OpenQuickSettings : GestureOutput // Control Center / Quick Settings
    data class SwitchApp(val reverse: Boolean) : GestureOutput
    data class SnapWindow(val layout: SnapLayout) : GestureOutput
    data object MinimizeWindow : GestureOutput
    data class Hint(val text: String) : GestureOutput
}

/**
 * Pure Kotlin Precision Touchpad gesture state machine with:
 * - Nonlinear pointer acceleration
 * - Tap, double-tap, and explicitly armed drag
 * - 2-finger Right-click, Natural/Classic V+H Scroll with Momentum/Inertia, Pinch-to-Zoom, Fast Back/Forward
 * - 3-finger Mission Control / Task View, Show Desktop, App Switching, Spotlight / Start Menu
 * - 4-finger Window Snap Left/Right/Maximize/Minimize & Quick Settings
 */
class GestureStateMachine(var config: TouchpadConfig = TouchpadConfig()) {
    private enum class Mode {
        IDLE,
        TAP_PENDING,
        ONE_FINGER,
        TWO_FINGER_UNDECIDED,
        TWO_FINGER_SCROLL,
        TWO_FINGER_PINCH,
        THREE_FINGER,
        FOUR_FINGER,
    }

    private var mode = Mode.IDLE
    private var maxFingers = 0
    private var lastFingerCount = 0
    private var downTimeMs = 0L
    private var lastEventTimeMs = 0L
    private var totalMove = 0f
    private var lastCentroidX = 0f
    private var lastCentroidY = 0f
    private var startCentroidX = 0f
    private var startCentroidY = 0f
    private var lastSpread = 0f
    private var pinchAccum = 0f
    private var multiGestureFired = false
    private var dragging = false
    private var dragRequested = false

    /** Only the dedicated drag control can turn a stroke into a button hold. */
    fun requestDrag(enabled: Boolean) {
        if (mode != Mode.IDLE) return
        dragRequested = enabled
        lastSingleTapUpMs = null
    }
    private var lastSingleTapUpMs: Long? = null
    private var secondTap = false

    // Momentum / Inertia state (units: scroll units per second)
    var momentumVx: Float = 0f
        private set
    var momentumVy: Float = 0f
        private set
    val hasMomentum: Boolean
        get() = abs(momentumVx) > MOMENTUM_STOP || abs(momentumVy) > MOMENTUM_STOP

    fun cancelMomentum() {
        momentumVx = 0f
        momentumVy = 0f
    }

    fun reset(): List<GestureOutput> {
        cancelMomentum()
        lastSingleTapUpMs = null
        secondTap = false
        dragRequested = false
        val out = mutableListOf<GestureOutput>()
        if (dragging) {
            dragging = false
            out += GestureOutput.SetLeftButton(false)
        }
        mode = Mode.IDLE
        maxFingers = 0
        multiGestureFired = false
        return out
    }

    fun onPointerFrame(points: List<TouchPoint>, timeMs: Long): List<GestureOutput> {
        val out = mutableListOf<GestureOutput>()
        val count = points.size

        // Any finger contact immediately stops previous scroll inertia
        if (count > 0 && hasMomentum) {
            cancelMomentum()
        }

        if (count == 0) {
            if (mode == Mode.IDLE) return out
            val elapsed = timeMs - downTimeMs

            if (dragRequested) {
                dragRequested = false
                out += GestureOutput.Hint("Đã hủy kéo thả")
            } else if (dragging) {
                dragging = false
                out += GestureOutput.SetLeftButton(false)
                out += GestureOutput.Hint("Đã thả kéo cửa sổ")
            } else if (mode == Mode.TAP_PENDING && elapsed < TAP_MAX_MS) {
                if (!secondTap) lastSingleTapUpMs = timeMs
                out += GestureOutput.LeftClick(doubleClick = secondTap)
                out += GestureOutput.Hint(if (secondTap) "Double-click" else "Chuột trái")
            } else if (maxFingers == 2 && totalMove < MULTI_TAP_SLOP && elapsed < MULTI_TAP_MAX_MS && !multiGestureFired) {
                out += GestureOutput.RightClick
                out += GestureOutput.Hint("2 ngón chạm • Chuột phải")
            } else if (maxFingers == 2 && !multiGestureFired && elapsed < FAST_SWIPE_MAX_MS) {
                val dx = lastCentroidX - startCentroidX
                val dy = lastCentroidY - startCentroidY
                val navSlop = TWO_FINGER_NAV_SLOP * config.swipeSlopScale
                if (abs(dx) > navSlop && abs(dx) > abs(dy) * 1.5f) {
                    if (dx > 0f) {
                        out += GestureOutput.BrowserBack
                        out += GestureOutput.Hint("2 ngón → • Trở về")
                    } else {
                        out += GestureOutput.BrowserForward
                        out += GestureOutput.Hint("2 ngón ← • Tiến tới")
                    }
                    cancelMomentum()
                }
            } else if (maxFingers == 3 && totalMove < MULTI_TAP_SLOP && elapsed < MULTI_TAP_MAX_MS && !multiGestureFired) {
                out += GestureOutput.OpenSearch
                out += GestureOutput.Hint(
                    if (config.osPreset == DesktopOsPreset.MACOS) "3 ngón chạm • Spotlight"
                    else "3 ngón chạm • Start Menu"
                )
            } else if (maxFingers == 4 && totalMove < MULTI_TAP_SLOP && elapsed < MULTI_TAP_MAX_MS && !multiGestureFired) {
                out += GestureOutput.OpenQuickSettings
                out += GestureOutput.Hint(
                    if (config.osPreset == DesktopOsPreset.MACOS) "4 ngón chạm • Control Center"
                    else "4 ngón chạm • Quick Settings"
                )
            }

            mode = Mode.IDLE
            maxFingers = 0
            lastFingerCount = 0
            multiGestureFired = false
            return out
        }

        val cx = points.sumOf { it.x.toDouble() }.toFloat() / count
        val cy = points.sumOf { it.y.toDouble() }.toFloat() / count

        // First touch down
        if (mode == Mode.IDLE) {
            downTimeMs = timeMs
            lastEventTimeMs = timeMs
            if (count > 1) dragRequested = false
            maxFingers = count
            lastFingerCount = count
            totalMove = 0f
            // A quick re-touch may just be repositioning the finger. Never press on down.
            val previousTap = lastSingleTapUpMs
            secondTap = count == 1 && previousTap != null &&
                timeMs - previousTap in 0L until DOUBLE_TAP_MS &&
                hypot(cx - lastCentroidX, cy - lastCentroidY) <= DOUBLE_TAP_RADIUS
            lastSingleTapUpMs = null
            startCentroidX = cx
            startCentroidY = cy
            lastCentroidX = cx
            lastCentroidY = cy
            lastSpread = spreadOf(points)
            pinchAccum = 0f
            multiGestureFired = false

            mode = when (count) {
                1 -> Mode.TAP_PENDING
                2 -> Mode.TWO_FINGER_UNDECIDED
                3 -> Mode.THREE_FINGER
                else -> Mode.FOUR_FINGER
            }
            return out
        }

        // Finger count escalated -> reset baselines to avoid jump artifacts
        if (count > maxFingers) {
            if (dragging) {
                dragging = false
                out += GestureOutput.SetLeftButton(false)
            }
            if (count > 1) dragRequested = false
            maxFingers = count
            lastFingerCount = count
            startCentroidX = cx
            startCentroidY = cy
            lastCentroidX = cx
            lastCentroidY = cy
            lastSpread = spreadOf(points)
            pinchAccum = 0f
            mode = when (count) {
                2 -> Mode.TWO_FINGER_UNDECIDED
                3 -> Mode.THREE_FINGER
                else -> Mode.FOUR_FINGER
            }
            lastEventTimeMs = timeMs
            return out
        }

        // Finger count decreased (staggered lift-off) -> ignore centroid jump so 2/3/4-finger taps don't vanish or false-swipe
        if (count < lastFingerCount) {
            lastFingerCount = count
            lastEventTimeMs = timeMs
            return out
        }
        lastFingerCount = count

        if (mode == Mode.TAP_PENDING) {
            // Keep the initial position until motion wins. A stroke can never also be a tap.
            if (hypot(cx - startCentroidX, cy - startCentroidY) < TAP_SLOP) return out
            mode = Mode.ONE_FINGER
            if (dragRequested) {
                dragRequested = false
                dragging = true
                out += GestureOutput.SetLeftButton(true)
                out += GestureOutput.Hint("Giữ & kéo cửa sổ")
            } else {
                out += GestureOutput.Hint("Di chuyển con trỏ")
            }
        }

        val dx = cx - lastCentroidX
        val dy = cy - lastCentroidY
        val dtMs = (timeMs - lastEventTimeMs).coerceIn(1L, 120L)
        lastCentroidX = cx
        lastCentroidY = cy
        lastEventTimeMs = timeMs
        totalMove += hypot(dx, dy)

        when {
            maxFingers == 1 && count == 1 -> {
                val dist = hypot(dx, dy)
                if (dist > 0.01f) {
                    val accel = (1f + (dist / 16f).pow(0.75f)).coerceAtMost(3.4f)
                    val scale = config.sensitivity * accel
                    out += GestureOutput.MoveCursor(dx * scale, dy * scale)
                }
            }

            maxFingers == 2 && count >= 2 -> {
                val spread = spreadOf(points)
                val dSpread = spread - lastSpread
                lastSpread = spread

                if (mode == Mode.TWO_FINGER_UNDECIDED) {
                    pinchAccum += dSpread
                    val totalDx = cx - startCentroidX
                    val totalDy = cy - startCentroidY
                    val centroidTravel = hypot(totalDx, totalDy)
                    if (abs(pinchAccum) > PINCH_LOCK_SLOP && abs(pinchAccum) > centroidTravel * 1.15f) {
                        mode = Mode.TWO_FINGER_PINCH
                        multiGestureFired = true
                    } else if (centroidTravel > SCROLL_LOCK_SLOP) {
                        mode = Mode.TWO_FINGER_SCROLL
                    }
                }

                when (mode) {
                    Mode.TWO_FINGER_PINCH -> {
                        pinchAccum += dSpread
                        if (abs(pinchAccum) > PINCH_STEP_SLOP) {
                            val zoomIn = pinchAccum > 0f
                            out += GestureOutput.Zoom(zoomIn)
                            out += GestureOutput.Hint(if (zoomIn) "2 ngón tách • Phóng to" else "2 ngón chụm • Thu nhỏ")
                            pinchAccum = 0f
                        }
                    }
                    Mode.TWO_FINGER_SCROLL -> {
                        val sign = if (config.naturalScroll) 1f else -1f
                        val sx = (dx / SCROLL_DIVISOR) * sign
                        val sy = (dy / SCROLL_DIVISOR) * sign
                        if (abs(sx) > 0.005f || abs(sy) > 0.005f) {
                            out += GestureOutput.Scroll(sx, sy)
                            // Exponential moving average for smooth momentum velocity (units/sec)
                            val vx = sx * (1000f / dtMs)
                            val vy = sy * (1000f / dtMs)
                            momentumVx = momentumVx * 0.55f + vx * 0.45f
                            momentumVy = momentumVy * 0.55f + vy * 0.45f
                        }
                    }
                    else -> Unit
                }
            }

            maxFingers == 3 && !multiGestureFired -> {
                val totalDx = cx - startCentroidX
                val totalDy = cy - startCentroidY
                if (hypot(totalDx, totalDy) > THREE_FINGER_SLOP * config.swipeSlopScale) {
                    multiGestureFired = true
                    if (abs(totalDy) > abs(totalDx)) {
                        if (totalDy < 0f) {
                            out += GestureOutput.OpenOverview
                            out += GestureOutput.Hint(
                                if (config.osPreset == DesktopOsPreset.MACOS) "3 ngón ↑ • Mission Control"
                                else "3 ngón ↑ • Task View"
                            )
                        } else {
                            out += GestureOutput.ShowDesktop
                            out += GestureOutput.Hint("3 ngón ↓ • Hiện Desktop")
                        }
                    } else {
                        val reverse = totalDx < 0f
                        out += GestureOutput.SwitchApp(reverse = reverse)
                        out += GestureOutput.Hint(if (reverse) "3 ngón ← • Cửa sổ trước" else "3 ngón → • Chuyển cửa sổ")
                    }
                }
            }

            maxFingers >= 4 && !multiGestureFired -> {
                val totalDx = cx - startCentroidX
                val totalDy = cy - startCentroidY
                if (hypot(totalDx, totalDy) > FOUR_FINGER_SLOP * config.swipeSlopScale) {
                    multiGestureFired = true
                    if (abs(totalDx) >= abs(totalDy)) {
                        val layout = if (totalDx < 0f) SnapLayout.LEFT else SnapLayout.RIGHT
                        out += GestureOutput.SnapWindow(layout)
                        out += GestureOutput.Hint(if (totalDx < 0f) "4 ngón ← • Ghép cửa sổ trái" else "4 ngón → • Ghép cửa sổ phải")
                    } else if (totalDy < 0f) {
                        out += GestureOutput.SnapWindow(SnapLayout.MAXIMIZE)
                        out += GestureOutput.Hint("4 ngón ↑ • Phóng to cửa sổ")
                    } else {
                        out += GestureOutput.MinimizeWindow
                        out += GestureOutput.Hint("4 ngón ↓ • Thu nhỏ cửa sổ")
                    }
                }
            }
        }

        return out
    }

    /**
     * Advances scroll inertia by [dtMs] milliseconds. Call on a ~16ms frame loop while [hasMomentum] is true.
     */
    fun stepMomentum(dtMs: Long): GestureOutput.Scroll? {
        if (!hasMomentum || dtMs <= 0L) return null
        val dtSec = (dtMs / 1000f).coerceAtMost(0.05f)
        val sx = momentumVx * dtSec
        val sy = momentumVy * dtSec
        val decay = 0.90f.pow(dtMs / 16f)
        momentumVx *= decay
        momentumVy *= decay
        if (!hasMomentum) cancelMomentum()
        return if (abs(sx) > 0.002f || abs(sy) > 0.002f) GestureOutput.Scroll(sx, sy) else null
    }

    private fun spreadOf(points: List<TouchPoint>): Float {
        if (points.size < 2) return 0f
        return hypot(points[0].x - points[1].x, points[0].y - points[1].y)
    }

    companion object {
        const val TAP_SLOP = 5f
        const val DOUBLE_TAP_RADIUS = 56f
        const val MULTI_TAP_SLOP = 34f
        const val TAP_MAX_MS = 230L
        const val MULTI_TAP_MAX_MS = 280L
        const val DOUBLE_TAP_MS = 290L
        const val FAST_SWIPE_MAX_MS = 380L
        const val TWO_FINGER_NAV_SLOP = 90f
        const val SCROLL_LOCK_SLOP = 14f
        const val PINCH_LOCK_SLOP = 30f
        const val PINCH_STEP_SLOP = 50f
        const val THREE_FINGER_SLOP = 56f
        const val FOUR_FINGER_SLOP = 60f
        const val SCROLL_DIVISOR = 16f
        const val MOMENTUM_STOP = 0.35f
    }
}
