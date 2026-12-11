package dev.flipdex.ui

import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flipdex.desk.DeskController
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Full Laptop Precision Touchpad (Windows Precision / macOS style):
 * - 1 finger: Glide (accelerated), Tap (Left Click), Double-Tap (Double Click), Double-Tap & Drag (Drag windows)
 * - 2 fingers: Tap (Right Click), Swipe Vertical (V-Scroll), Swipe Horizontal (H-Scroll), Pinch In/Out (Ctrl - / Ctrl +)
 * - 3 fingers: Tap (App Drawer), Swipe Up (Recents), Swipe Down (Desktop/Home), Swipe Left/Right (Alt+Tab / Alt+Shift+Tab)
 * - 4 fingers: Tap (Back), Swipe Left/Right (Browser Back / Forward)
 * - Integrated bottom Left / Right clickpad zones supporting real press-and-hold
 */
@Composable
fun LaptopTouchpadSurface(
    sensitivity: Float,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    buttonHeight: Dp = if (compact) 42.dp else 60.dp,
    cornerRadius: Dp = if (compact) 14.dp else 22.dp,
) {
    var activePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var isTapDragging by remember { mutableStateOf(false) }
    var leftPressed by remember { mutableStateOf(false) }
    var rightPressed by remember { mutableStateOf(false) }
    var gestureHint by remember {
        mutableStateOf(
            if (compact) "1n: Di/Chạm • 2n: Phải/Cuộn/Zoom • 3n: Đa nhiệm/Chuyển app"
            else "Touchpad Laptop • 2 ngón: Cuộn dọc/ngang & Zoom • 3 ngón: ↑Đa nhiệm ↓Home ↔Alt+Tab"
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            if (isTapDragging || leftPressed) {
                DeskController.touchpadButton(MotionEvent.BUTTON_PRIMARY, false)
            }
            if (rightPressed) {
                DeskController.touchpadButton(MotionEvent.BUTTON_SECONDARY, false)
            }
        }
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(Color(0xFF151B26))
            .border(
                width = if (isTapDragging) 2.dp else 1.dp,
                color = if (isTapDragging) Color(0xFF4DA3FF) else Color(0xFF2B3548),
                shape = RoundedCornerShape(cornerRadius)
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .pointerInput(sensitivity) {
                    var lastSingleTapUpTime = 0L
                    awaitPointerEventScope {
                        while (true) {
                            val first = awaitPointerEvent()
                            val activeDown = first.changes.filter { it.pressed }
                            if (activeDown.isEmpty()) continue

                            val downTime = SystemClock.uptimeMillis()
                            var maxFingers = activeDown.size
                            var totalMove = 0f

                            // 2-finger scroll, quick back/forward flick & pinch tracking
                            var scrollAccumX = 0f
                            var scrollAccumY = 0f
                            var twoFingerStartTime = 0L
                            var twoFingerNetX = 0f
                            var twoFingerNetY = 0f
                            var twoFingerNavFired = false
                            var prevSpread = spreadOf(activeDown.map { it.position })
                            var pinchAccum = 0f

                            // 3-finger & 4-finger swipe tracking
                            var multiDx = 0f
                            var multiDy = 0f
                            var multiSwipeFired = false

                            var prevCenterX = activeDown.map { it.position.x }.average().toFloat()
                            var prevCenterY = activeDown.map { it.position.y }.average().toFloat()
                            var prevFingerCount = activeDown.size

                            var tapDragActive = false
                            val isPotentialTapDrag = (activeDown.size == 1 && (downTime - lastSingleTapUpTime) < 230L)
                            activePoints = activeDown.map { it.position }

                            while (true) {
                                val ev = awaitPointerEvent()
                                val pressed = ev.changes.filter { it.pressed }
                                activePoints = pressed.map { it.position }
                                if (pressed.size > maxFingers) maxFingers = pressed.size

                                if (pressed.isEmpty()) {
                                    val elapsed = SystemClock.uptimeMillis() - downTime
                                    if (tapDragActive) {
                                        DeskController.touchpadButton(MotionEvent.BUTTON_PRIMARY, false)
                                        isTapDragging = false
                                        gestureHint = "Đã thả kéo"
                                        lastSingleTapUpTime = 0L
                                    } else if (!multiSwipeFired && totalMove < 24f && elapsed < 280L) {
                                        when {
                                            maxFingers >= 4 -> {
                                                DeskController.sendKeyEvent(KeyEvent.KEYCODE_BACK)
                                                gestureHint = "4 ngón chạm • Back"
                                                lastSingleTapUpTime = 0L
                                            }
                                            maxFingers == 3 -> {
                                                DeskController.openAppDrawer()
                                                gestureHint = "3 ngón chạm • App Drawer"
                                                lastSingleTapUpTime = 0L
                                            }
                                            maxFingers == 2 -> {
                                                DeskController.touchpadClick(MotionEvent.BUTTON_SECONDARY, false)
                                                gestureHint = "2 ngón chạm • Chuột phải"
                                                lastSingleTapUpTime = 0L
                                            }
                                            else -> {
                                                val now = SystemClock.uptimeMillis()
                                                if (isPotentialTapDrag) {
                                                    DeskController.touchpadClick(MotionEvent.BUTTON_PRIMARY, true)
                                                    gestureHint = "Chạm đúp • Double-click"
                                                    lastSingleTapUpTime = 0L
                                                } else {
                                                    DeskController.touchpadClick(MotionEvent.BUTTON_PRIMARY, false)
                                                    gestureHint = "Chạm • Chuột trái"
                                                    lastSingleTapUpTime = now
                                                }
                                            }
                                        }
                                    }
                                    break
                                }

                                val pts = pressed.map { it.position }
                                val cx = pts.map { it.x }.average().toFloat()
                                val cy = pts.map { it.y }.average().toFloat()

                                // Reset delta baseline when finger count changes to avoid pointer jumps
                                if (pressed.size != prevFingerCount) {
                                    prevCenterX = cx
                                    prevCenterY = cy
                                    prevSpread = spreadOf(pts)
                                    prevFingerCount = pressed.size
                                    if (pressed.size == 2 && twoFingerStartTime == 0L) {
                                        twoFingerStartTime = SystemClock.uptimeMillis()
                                    }
                                    ev.changes.forEach { it.consume() }
                                    continue
                                }

                                val dx = cx - prevCenterX
                                val dy = cy - prevCenterY
                                prevCenterX = cx
                                prevCenterY = cy

                                when {
                                    // 1-FINGER: Move / Tap-and-Drag
                                    pressed.size == 1 && maxFingers == 1 -> {
                                        val dist = hypot(dx, dy)
                                        totalMove += dist

                                        if (isPotentialTapDrag && !tapDragActive && totalMove > 10f) {
                                            tapDragActive = true
                                            isTapDragging = true
                                            gestureHint = "Đang kéo thả (Tap & Drag)..."
                                            DeskController.touchpadButton(MotionEvent.BUTTON_PRIMARY, true)
                                        }

                                        if (dx != 0f || dy != 0f) {
                                            val accel = (1f + (dist / 28f).coerceAtMost(1.35f)) * sensitivity
                                            DeskController.touchpadMove(dx * accel, dy * accel)
                                        }
                                    }

                                    // 2-FINGER: Quick Horizontal Flick (Back/Forward), Vertical/Horizontal Scroll, Pinch Zoom
                                    pressed.size == 2 && maxFingers == 2 -> {
                                        if (twoFingerStartTime == 0L) twoFingerStartTime = SystemClock.uptimeMillis()
                                        val spread = spreadOf(pts)
                                        val dSpread = spread - prevSpread
                                        prevSpread = spread
                                        totalMove += hypot(dx, dy) + abs(dSpread) * 0.5f

                                        if (twoFingerNavFired) {
                                            ev.changes.forEach { it.consume() }
                                            continue
                                        }

                                        twoFingerNetX += dx
                                        twoFingerNetY += dy
                                        val twoFingerElapsed = SystemClock.uptimeMillis() - twoFingerStartTime
                                        val flickThreshold = if (compact) 70f else 100f

                                        // Quick 2-finger horizontal flick -> Back (right) / Forward (left)
                                        if (twoFingerElapsed < 280L &&
                                            abs(twoFingerNetX) >= flickThreshold &&
                                            abs(twoFingerNetX) > abs(twoFingerNetY) * 1.6f
                                        ) {
                                            twoFingerNavFired = true
                                            multiSwipeFired = true
                                            if (twoFingerNetX > 0f) {
                                                DeskController.sendKeyEvent(KeyEvent.KEYCODE_BACK)
                                                gestureHint = "2 ngón → • Trở về (Back)"
                                            } else {
                                                DeskController.sendKeyEvent(KeyEvent.KEYCODE_FORWARD)
                                                gestureHint = "2 ngón ← • Tiến lên (Forward)"
                                            }
                                        } else if (abs(dSpread) > hypot(dx, dy) * 1.35f && abs(dSpread) > 3f) {
                                            pinchAccum += dSpread
                                            if (abs(pinchAccum) >= 55f) {
                                                val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                                                if (pinchAccum > 0f) {
                                                    DeskController.sendKeyEvent(KeyEvent.KEYCODE_EQUALS, ctrl)
                                                    gestureHint = "2 ngón tách • Phóng to (Ctrl+)"
                                                } else {
                                                    DeskController.sendKeyEvent(KeyEvent.KEYCODE_MINUS, ctrl)
                                                    gestureHint = "2 ngón chụm • Thu nhỏ (Ctrl-)"
                                                }
                                                pinchAccum = 0f
                                                scrollAccumX = 0f
                                                scrollAccumY = 0f
                                            }
                                        } else {
                                            scrollAccumX += dx
                                            scrollAccumY += dy
                                            val stepPx = 18f
                                            if (abs(scrollAccumY) >= stepPx && abs(scrollAccumY) >= abs(scrollAccumX)) {
                                                val vStep = (-scrollAccumY / stepPx).coerceIn(-3.5f, 3.5f)
                                                DeskController.touchpadScrollXY(0f, vStep)
                                                gestureHint = if (scrollAccumY > 0) "2 ngón • Cuộn xuống" else "2 ngón • Cuộn lên"
                                                scrollAccumY = 0f
                                                scrollAccumX *= 0.3f
                                            } else if (twoFingerElapsed >= 240L &&
                                                abs(scrollAccumX) >= stepPx &&
                                                abs(scrollAccumX) > abs(scrollAccumY)
                                            ) {
                                                val hStep = (-scrollAccumX / stepPx).coerceIn(-3.5f, 3.5f)
                                                DeskController.touchpadScrollXY(hStep, 0f)
                                                gestureHint = if (scrollAccumX > 0) "2 ngón • Cuộn ngang →" else "2 ngón • Cuộn ngang ←"
                                                scrollAccumX = 0f
                                                scrollAccumY *= 0.3f
                                            }
                                        }
                                    }

                                    // 3-FINGER: Up=Recents, Down=Home/Desktop, Left/Right=Alt+Tab
                                    pressed.size == 3 && !multiSwipeFired -> {
                                        multiDx += dx
                                        multiDy += dy
                                        totalMove += hypot(dx, dy)
                                        val threshold = if (compact) 48f else 75f
                                        when {
                                            multiDy < -threshold && abs(multiDy) > abs(multiDx) -> {
                                                multiSwipeFired = true
                                                DeskController.openRecents()
                                                gestureHint = "3 ngón ↑ • Đa nhiệm (Recents)"
                                            }
                                            multiDy > threshold && abs(multiDy) > abs(multiDx) -> {
                                                multiSwipeFired = true
                                                DeskController.sendKeyEvent(KeyEvent.KEYCODE_HOME)
                                                gestureHint = "3 ngón ↓ • Về Desktop / Home"
                                            }
                                            multiDx > threshold && abs(multiDx) > abs(multiDy) -> {
                                                multiSwipeFired = true
                                                DeskController.sendKeyEvent(
                                                    KeyEvent.KEYCODE_TAB,
                                                    KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
                                                )
                                                gestureHint = "3 ngón → • Chuyển app (Alt+Tab)"
                                            }
                                            multiDx < -threshold && abs(multiDx) > abs(multiDy) -> {
                                                multiSwipeFired = true
                                                DeskController.sendKeyEvent(
                                                    KeyEvent.KEYCODE_TAB,
                                                    KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON or
                                                        KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                                                )
                                                gestureHint = "3 ngón ← • App trước (Alt+Shift+Tab)"
                                            }
                                        }
                                    }

                                    // 4-FINGER: Left/Right = Back / Forward
                                    pressed.size >= 4 && !multiSwipeFired -> {
                                        multiDx += dx
                                        multiDy += dy
                                        totalMove += hypot(dx, dy)
                                        val threshold = if (compact) 48f else 75f
                                        when {
                                            multiDx < -threshold && abs(multiDx) > abs(multiDy) -> {
                                                multiSwipeFired = true
                                                DeskController.sendKeyEvent(
                                                    KeyEvent.KEYCODE_DPAD_LEFT,
                                                    KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
                                                )
                                                gestureHint = "4 ngón ← • Quay lại (Alt+←)"
                                            }
                                            multiDx > threshold && abs(multiDx) > abs(multiDy) -> {
                                                multiSwipeFired = true
                                                DeskController.sendKeyEvent(
                                                    KeyEvent.KEYCODE_DPAD_RIGHT,
                                                    KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
                                                )
                                                gestureHint = "4 ngón → • Tiến tới (Alt+→)"
                                            }
                                        }
                                    }
                                }
                                ev.changes.forEach { it.consume() }
                            }
                        }
                    }
                }
        ) {
            // Finger glow indicators
            Canvas(Modifier.fillMaxSize()) {
                activePoints.forEach { pt ->
                    drawCircle(color = Color(0x304DA3FF), radius = if (compact) 30f else 44f, center = pt)
                    drawCircle(color = Color(0x994DA3FF), radius = if (compact) 9f else 12f, center = pt)
                }
            }

            // Live gesture HUD pill
            Text(
                text = gestureHint,
                color = Color(0xFF7B8BA6),
                fontSize = if (compact) 10.sp else 11.sp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = if (compact) 6.dp else 12.dp, start = 8.dp, end = 8.dp)
            )
        }

        // Divider above clickpad buttons
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF263042)))

        // Integrated Laptop Left / Right Clickpad Buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(buttonHeight)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (leftPressed) Color(0xFF25344E) else Color(0xFF121721))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitFirstDown(requireUnconsumed = false)
                                leftPressed = true
                                DeskController.touchpadButton(MotionEvent.BUTTON_PRIMARY, true)
                                waitForUpOrCancellation()
                                DeskController.touchpadButton(MotionEvent.BUTTON_PRIMARY, false)
                                leftPressed = false
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (compact) "Trái" else "Chuột trái",
                    color = if (leftPressed) Color(0xFF4DA3FF) else Color(0xFF7B879D),
                    fontSize = if (compact) 11.sp else 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Box(Modifier.width(1.dp).fillMaxHeight().background(Color(0xFF263042)))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (rightPressed) Color(0xFF25344E) else Color(0xFF121721))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitFirstDown(requireUnconsumed = false)
                                rightPressed = true
                                DeskController.touchpadButton(MotionEvent.BUTTON_SECONDARY, true)
                                waitForUpOrCancellation()
                                DeskController.touchpadButton(MotionEvent.BUTTON_SECONDARY, false)
                                rightPressed = false
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (compact) "Phải" else "Chuột phải",
                    color = if (rightPressed) Color(0xFF4DA3FF) else Color(0xFF7B879D),
                    fontSize = if (compact) 11.sp else 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

private fun spreadOf(points: List<Offset>): Float {
    if (points.size < 2) return 0f
    return hypot(points[0].x - points[1].x, points[0].y - points[1].y)
}
