package dev.flipdex.desk

import android.app.KeyguardManager
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import kotlinx.coroutines.*

/** Reparent the existing Play task. Protected pixels stay on Android's physical display. */
internal class PlayHdmiSession(
    private val root: View,
    private val desk: Int,
    private val monitor: Display,
    private val remote: IDesk,
) {
    private val ctx = root.context
    private val guard = ctx.getSystemService(KeyguardManager::class.java)
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val lp = root.layoutParams as WindowManager.LayoutParams
    private val originalFlags = lp.flags
    private var job: Job? = null
    private var chip: Button? = null
    private var hidden = false
    private var returning = false

    private fun valid() = root.isAttachedToWindow && desk == DeskController.virtualDisplayId &&
        monitor.isValid && monitor.displayId == DeskController.monitorId &&
        monitor.state == Display.STATE_ON && monitor.flags and Display.FLAG_SECURE != 0 &&
        !guard.isKeyguardLocked

    private fun revealMonitor() {
        // Keep the surface alive so the virtual desktop and all its other tasks survive.
        lp.alpha = 0f
        lp.flags = originalFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        hidden = true
        wm.updateViewLayout(root, lp)
        val button = Button(ctx).apply {
            text = "‹  Về DeX"
            isAllCaps = false
            textSize = 13f
            setTextColor(android.graphics.Color.WHITE)
            background = GradientDrawable().apply {
                setColor(0xED293348.toInt())
                cornerRadius = 24f
            }
            setOnClickListener { returning = true }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            lp.type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply {
            title = "FlipDeX Return"
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 6
        }
        wm.addView(button, params)
        chip = button
    }

    private fun restore() {
        chip?.let { runCatching { wm.removeViewImmediate(it) } }
        chip = null
        if (!hidden) return
        hidden = false
        lp.alpha = 1f
        lp.flags = originalFlags
        if (root.isAttachedToWindow) runCatching { wm.updateViewLayout(root, lp) }
    }

    fun stop() {
        job?.cancel()
        restore()
    }

    fun start(task: DeskWindow, done: (Boolean) -> Unit) {
        job = CoroutineScope(Dispatchers.Main).launch {
            val id = task.task
            val hdmi = monitor.displayId
            var moved = false
            var shown = false
            try {
                if (!valid()) return@launch
                val bounds = wm.currentWindowMetrics.bounds
                withContext(Dispatchers.IO) {
                    if (remote.tasks(desk).none { it.startsWith("$id com.android.vending true ") }) return@withContext
                    remote.execShell("am display move-stack $id $hdmi")
                    moved = true
                    for (attempt in 1..8) {
                        if (remote.routePlayInput(hdmi, bounds.width(), bounds.height())) return@withContext
                        delay(80)
                    }
                    error("Play Store did not move to HDMI")
                }
                if (!moved || !valid()) return@launch
                revealMonitor()
                shown = true
                while (valid() && !returning) {
                    delay(300)
                    val top = withContext(Dispatchers.IO) {
                        remote.tasks(hdmi).firstOrNull { it.split(' ').getOrNull(2) == "true" }
                    }
                    if (!shouldStayOnHdmi(id, task.playConfirmation, top)) break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("FlipDeX", "Play HDMI unavailable", e)
            } finally {
                restore()
                if (moved) withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { remote.routePlayInput(desk, 0, 0) }
                    runCatching {
                        if (DeskController.virtualDisplayId == desk &&
                            remote.tasks(hdmi).any { it.startsWith("$id com.android.vending ") }) {
                            remote.execShell("am display move-stack $id $desk")
                            if (!task.bounds.isEmpty && task.windowingMode == 5) {
                                val b = task.bounds
                                remote.moveFreeformTask(id, b.left, b.top, b.right, b.bottom)
                            }
                        }
                    }.onFailure { Log.w("FlipDeX", "Cannot return Play task", it) }
                }
                done(shown)
            }
        }
    }
}
