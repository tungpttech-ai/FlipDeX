package dev.flipdex.ui

import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.collectAsState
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flipdex.desk.DeskController
import dev.flipdex.desktop.core.DesktopOsPreset
import dev.flipdex.desktop.core.GestureOutput
import dev.flipdex.desktop.core.GestureStateMachine
import dev.flipdex.desktop.core.ShellPanel
import dev.flipdex.desktop.core.TouchPoint
import dev.flipdex.desktop.core.TouchpadConfig
import androidx.compose.runtime.withFrameMillis

/**
 * Full Laptop Precision Touchpad (macOS Force Touch / Windows Precision style) powered by [GestureStateMachine]:
 * - 1 finger: Accelerated glide, Tap (Left Click), Double-Tap, Explicit drag
 * - 2 fingers: Tap (Right Click), Smooth V+H Scroll with Inertia/Momentum (Natural or Classic), Pinch-to-Zoom, Fast Back/Forward
 * - 3 fingers: Tap (Spotlight / Start Menu), Swipe Up (Mission Control / Task View), Swipe Down (Show Desktop), Swipe Left/Right (Switch Window)
 * - 4 fingers: Tap (Control Center / Quick Settings), Swipe Left/Right/Up/Down (Snap Left / Right / Maximize / Minimize)
 * - Integrated bottom Left / Right clickpad buttons with press-and-hold support
 */
@Composable
fun LaptopTouchpadSurface(
    sensitivity: Float,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    osPreset: DesktopOsPreset = DesktopOsPreset.WINDOWS_11,
    naturalScroll: Boolean = osPreset == DesktopOsPreset.MACOS,
    showClickpadButtons: Boolean = !compact,
    buttonHeight: Dp = if (compact) 36.dp else 52.dp,
    cornerRadius: Dp = if (compact) 14.dp else 22.dp,
    allowTextInput: Boolean = false,
    onPointerActiveChange: (Boolean) -> Unit = {},
    onOutput: (GestureOutput) -> Unit = ::dispatchDefaultGestureOutput,
) {
    val window = LocalActivity.current?.window
    val desktop by DeskController.state.collectAsState()
    val keepDesktopFocus = desktop.virtualDisplayId >= 0 && !allowTextInput
    DisposableEffect(window, keepDesktopFocus) {
        // A focusable phone window makes Chrome dismiss its menu on the next ACTION_DOWN.
        val flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val changed = keepDesktopFocus && window != null && window.attributes.flags and flag == 0
        if (changed) window?.addFlags(flag)
        onDispose { if (changed) window?.clearFlags(flag) }
    }

    val slopScale = if (compact) 0.72f else 1.0f
    val engine = remember {
        GestureStateMachine(TouchpadConfig(osPreset, sensitivity, naturalScroll, slopScale))
    }
    LaunchedEffect(osPreset, sensitivity, naturalScroll, slopScale) {
        engine.config = TouchpadConfig(osPreset, sensitivity, naturalScroll, slopScale)
    }

    var activePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var dragArmed by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var leftPressed by remember { mutableStateOf(false) }
    var rightPressed by remember { mutableStateOf(false) }
    var gestureHint by remember(osPreset, compact) {
        mutableStateOf("Kéo để di chuột · Chạm để nhấp · Cuộn bằng hai ngón")
    }

    // Run inertia only after release and follow the actual display refresh rate.
    LaunchedEffect(engine, activePoints.isEmpty()) {
        if (activePoints.isNotEmpty() || !engine.hasMomentum) return@LaunchedEffect
        var previous = withFrameMillis { it }
        while (engine.hasMomentum && activePoints.isEmpty()) {
            val now = withFrameMillis { it }
            if (activePoints.isEmpty()) engine.stepMomentum((now - previous).coerceIn(1L, 40L))?.let(onOutput)
            previous = now
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            onPointerActiveChange(false)
            engine.reset().forEach { onOutput(it) }
            if (leftPressed) onOutput(GestureOutput.SetLeftButton(false))
            if (rightPressed) DeskController.touchpadButton(MotionEvent.BUTTON_SECONDARY, false)
        }
    }

    // Unified full-surface gesture box: dragging from anywhere moves seamlessly across the ENTIRE area
    // without accidentally triggering clickpad buttons.
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(Panel)
            .border(
                width = if (dragging) 2.dp else 1.dp,
                color = if (dragging) Lavender else KeySurface,
                shape = RoundedCornerShape(cornerRadius),
            )
            .testTag("laptop_touchpad_surface"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .pointerInput(engine) {
                        awaitPointerEventScope {
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val pressed = ev.changes.filter { it.pressed }
                                if (pressed.isNotEmpty()) dragArmed = false
                                activePoints = pressed.map { it.position }
                                onPointerActiveChange(pressed.isNotEmpty())
                                val touchPoints = pressed.map {
                                    TouchPoint(it.id.value, it.position.x, it.position.y)
                                }
                                val time = ev.changes.first().uptimeMillis
                                // A short swipe may have its only displacement in ACTION_UP.
                                val up = ev.changes.singleOrNull()
                                val outputs = if (up != null && up.previousPressed && !up.pressed &&
                                    up.position != up.previousPosition) {
                                    val end = TouchPoint(up.id.value, up.position.x, up.position.y)
                                    engine.onPointerFrame(listOf(end), time) + engine.onPointerFrame(emptyList(), time)
                                } else engine.onPointerFrame(touchPoints, time)
                                outputs.forEach { out ->
                                    when (out) {
                                        is GestureOutput.Hint -> gestureHint = out.text
                                        is GestureOutput.SetLeftButton -> {
                                            dragging = out.down
                                            onOutput(out)
                                        }
                                        else -> onOutput(out)
                                    }
                                }
                                ev.changes.forEach { it.consume() }
                            }
                        }
                    },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val step = 15.dp.toPx()
                    var x = size.width / 2 % step
                    while (x < size.width) {
                        var y = size.height / 2 % step
                        while (y < size.height) {
                            drawCircle(Color(0x1EB7AFFF), .9.dp.toPx(), Offset(x, y))
                            y += step
                        }
                        x += step
                    }
                }
                Canvas(Modifier.fillMaxSize()) {
                    activePoints.forEach { pt ->
                        drawCircle(color = Color(0x30B7AFFF), radius = if (compact) 30f else 44f, center = pt)
                        drawCircle(color = Color(0x99B7AFFF), radius = if (compact) 9f else 12f, center = pt)
                    }
                }

                Text(
                    text = if (dragArmed) "Rê để kéo · Nhấc tay để thả" else gestureHint,
                    color = Muted,
                    fontSize = if (compact) 10.sp else 11.sp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = if (compact) 6.dp else 12.dp, start = 8.dp, end = 8.dp)
                        .testTag("touchpad_gesture_hint"),
                )
            }

            if (showClickpadButtons) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(KeySurface))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(buttonHeight),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(if (leftPressed) Ink else KeySurface)
                            .pointerInput(activePoints.isNotEmpty()) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitFirstDown(requireUnconsumed = true)
                                        if (activePoints.isNotEmpty()) continue
                                        leftPressed = true
                                        onOutput(GestureOutput.SetLeftButton(true))
                                        waitForUpOrCancellation()
                                        onOutput(GestureOutput.SetLeftButton(false))
                                        leftPressed = false
                                    }
                                }
                            }
                            .testTag("touchpad_left_button"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (compact) "Trái" else "Chuột trái",
                            color = if (leftPressed) Lavender else Muted,
                            fontSize = if (compact) 11.sp else 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    Box(Modifier.width(1.dp).fillMaxHeight().background(KeySurface))

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(if (rightPressed) Ink else KeySurface)
                            .pointerInput(activePoints.isNotEmpty()) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitFirstDown(requireUnconsumed = true)
                                        if (activePoints.isNotEmpty()) continue
                                        rightPressed = true
                                        DeskController.touchpadButton(MotionEvent.BUTTON_SECONDARY, true)
                                        waitForUpOrCancellation()
                                        DeskController.touchpadButton(MotionEvent.BUTTON_SECONDARY, false)
                                        rightPressed = false
                                    }
                                }
                            }
                            .testTag("touchpad_right_button"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (compact) "Phải" else "Chuột phải",
                            color = if (rightPressed) Lavender else Muted,
                            fontSize = if (compact) 11.sp else 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
        IconToggleButton(
            checked = dragArmed || dragging,
            enabled = activePoints.isEmpty(),
            onCheckedChange = { enabled ->
                engine.requestDrag(enabled)
                dragArmed = enabled
            },
            modifier = Modifier.align(Alignment.TopStart).displayCutoutPadding().padding(4.dp)
                .testTag("touchpad_drag"),
        ) {
            val selected = dragArmed || dragging
            Icon(
                Icons.Outlined.OpenWith,
                contentDescription = if (selected) "Hủy kéo thả" else "Kéo thả",
                modifier = Modifier.size(34.dp)
                    .background(if (selected) Lavender else Color(0xAA30354A), CircleShape).padding(7.dp),
                tint = if (selected) Ink else Lavender,
            )
        }
    }
}

private fun dispatchDefaultGestureOutput(output: GestureOutput) {
    if (output !is GestureOutput.MoveCursor && output !is GestureOutput.Scroll && output !is GestureOutput.Hint) {
        Log.i("FlipDeXGesture", "Dispatching gesture: $output")
    }
    when (output) {
        is GestureOutput.MoveCursor -> DeskController.touchpadMove(output.dx, output.dy)
        is GestureOutput.LeftClick -> {
            val activePanel = DeskController.shellState.value.activePanel
            if (output.doubleClick && (activePanel == ShellPanel.MISSION_CONTROL || activePanel == ShellPanel.TASK_VIEW)) {
                DeskController.confirmOverviewSelection()
            } else {
                // The first tap was already delivered. Android combines two single clicks.
                DeskController.touchpadClick(MotionEvent.BUTTON_PRIMARY, false)
            }
        }
        GestureOutput.RightClick -> DeskController.touchpadClick(MotionEvent.BUTTON_SECONDARY, false)
        is GestureOutput.SetLeftButton -> DeskController.touchpadButton(MotionEvent.BUTTON_PRIMARY, output.down)
        is GestureOutput.Scroll -> DeskController.touchpadScrollXY(output.dx, output.dy)
        is GestureOutput.Zoom -> {
            val key = if (output.zoomIn) KeyEvent.KEYCODE_EQUALS else KeyEvent.KEYCODE_MINUS
            DeskController.sendKeyEvent(key, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        }
        GestureOutput.BrowserBack ->
            DeskController.sendKeyEvent(KeyEvent.KEYCODE_BACK)
        GestureOutput.BrowserForward ->
            DeskController.sendKeyEvent(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON)
        GestureOutput.OpenOverview -> DeskController.openOverview()
        GestureOutput.ShowDesktop -> DeskController.toggleShowDesktop()
        GestureOutput.OpenSearch -> DeskController.openSearchOrStart()
        GestureOutput.OpenQuickSettings -> DeskController.togglePanel(ShellPanel.QUICK_SETTINGS)
        is GestureOutput.SwitchApp -> DeskController.switchWindow(output.reverse)
        is GestureOutput.SnapWindow -> DeskController.snapFocused(output.layout)
        GestureOutput.MinimizeWindow -> DeskController.minimizeFocusedWindow()
        is GestureOutput.Hint -> Unit
    }
}
