package dev.flipdex.desktop.ui

import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalDensity
import dev.flipdex.desk.DeskController
import dev.flipdex.desktop.core.DesktopTaskItem
import dev.flipdex.desktop.core.WindowDrag
import dev.flipdex.desktop.core.WindowSnapper
import kotlin.math.hypot

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Modifier.captionGesture(task: DesktopTaskItem, callbacks: DesktopShellCallbacks): Modifier {
    val density = LocalDensity.current.density
    val gesture = remember(task.taskId, density) { CaptionGesture(task.taskId, density, callbacks) }
    DisposableEffect(gesture) { onDispose { gesture.cancel() } }
    return pointerInteropFilter { gesture.event(it, task) }
}

private class CaptionGesture(
    val id: Int, val density: Float, val callbacks: DesktopShellCallbacks
) {
    private var startX = 0f
    private var startY = 0f
    private var tapX = 0f
    private var tapY = 0f
    private var lastTap = -1L
    private var drag: WindowDrag? = null
    private var moving = false

    fun cancel() {
        val original = drag?.original
        drag = null
        if (moving && original != null) DeskController.finishDrag(id, original, null)
        moving = false
    }

    fun event(e: MotionEvent, task: DesktopTaskItem): Boolean {
        val x = e.rawX
        val y = e.rawY
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (e.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) {
                    callbacks.onOpenAppContextMenu(task.pkg, id)
                    return true
                }
                val work = DeskController.workArea()
                if (work.isEmpty || task.bounds.isEmpty) return false
                startX = x
                startY = y
                moving = false
                drag = WindowDrag(task.bounds, work, DeskController.shellState.value.restoreBoundsByTask[id],
                    x, y, (density * 10).toInt())
            }
            MotionEvent.ACTION_CANCEL -> cancel()
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val session = drag ?: return true
                if (hypot(x - startX, y - startY) > 4 * density) moving = true
                val up = e.actionMasked == MotionEvent.ACTION_UP
                if (moving) {
                    lastTap = -1
                    val bounds = session.move(x, y)
                    val snap = session.snap(x, y)
                    if (up) {
                        drag = null
                        moving = false
                        DeskController.finishDrag(id, bounds, snap)
                    } else {
                        val preview = snap?.let { WindowSnapper.computeBounds(it, DeskController.workArea()) }
                        DeskController.moveDrag(id, bounds, preview)
                    }
                } else if (up) {
                    drag = null
                    if (lastTap >= 0 && e.eventTime - lastTap <= ViewConfiguration.getDoubleTapTimeout() &&
                        hypot(x - tapX, y - tapY) < 12 * density) {
                        lastTap = -1
                        callbacks.onToggleMaximizeTask(id)
                    } else {
                        lastTap = e.eventTime
                        tapX = x
                        tapY = y
                    }
                }
            }
        }
        return true
    }
}
