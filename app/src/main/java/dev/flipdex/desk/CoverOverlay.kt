package dev.flipdex.desk

import dev.flipdex.reports.Failure
import dev.flipdex.reports.Reports
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Service
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import dev.flipdex.COVER_DISPLAY_ID
import dev.flipdex.R
import dev.flipdex.ui.CoverPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class CoverAction { HIDE, SHOW, LAUNCH, CLOCK }

internal fun coverAction(mode: CoverMode, unlocked: Boolean, home: Boolean, wasHome: Boolean): CoverAction =
    when {
        !home -> CoverAction.HIDE
        mode == CoverMode.CLOCK && !unlocked -> CoverAction.CLOCK
        !unlocked -> CoverAction.HIDE
        mode == CoverMode.CLOCK && !wasHome -> CoverAction.LAUNCH
        mode == CoverMode.FLOATING -> CoverAction.SHOW
        mode == CoverMode.LAUNCHER && !wasHome -> CoverAction.LAUNCH
        else -> CoverAction.HIDE
    }

/** Lives with the phone service, independently of the HDMI virtual display. */
internal class CoverOverlay(private val host: Service) {
    private val displays = host.getSystemService(DisplayManager::class.java)
    private val keyguard = host.getSystemService(KeyguardManager::class.java)
    private val prefs = DeskPrefs(host)
    private var poll: Job? = null
    private var window: Pair<WindowManager, View>? = null
    private var expanded = true
    private var position = .76f

    private fun available() = displays.getDisplay(COVER_DISPLAY_ID)?.state == Display.STATE_ON &&
        prefs.coverMode != CoverMode.OFF

    fun refresh() {
        if (!available()) {
            stop()
            return
        }
        if (poll?.isActive == true) return
        poll = CoroutineScope(Dispatchers.Main.immediate).launch {
            var wasHome = false
            var clockShown = false
            while (isActive && available()) {
                val mode = prefs.coverMode
                val locked = keyguard.isKeyguardLocked
                if (!locked) clockShown = false
                val remote = if (!locked || (mode == CoverMode.CLOCK && !clockShown))
                    DeskController.coverHelper() else null
                val home = remote != null && withContext(Dispatchers.IO) {
                    runCatching { remote.coverHomeVisible() }.getOrDefault(false)
                } && available()
                val unlocked = !keyguard.isKeyguardLocked
                when (coverAction(mode, unlocked, home, wasHome)) {
                    CoverAction.CLOCK -> {
                        hide()
                        clockShown = true
                        DeskController.openCoverClock()
                    }
                    CoverAction.SHOW -> if (window == null) show()
                    CoverAction.HIDE -> hide()
                    CoverAction.LAUNCH -> {
                        hide()
                        if (mode == CoverMode.CLOCK) DeskController.openCoverPage(CoverPage.APPS)
                        else DeskController.openCoverLauncher(host)
                    }
                }
                wasHome = home && unlocked
                delay(if (remote == null && !clockShown) 1000L else 350L)
            }
            hide()
        }
    }

    fun stop() {
        poll?.cancel()
        poll = null
        hide()
    }

    private fun hide() {
        val (manager, view) = window ?: return
        window = null
        runCatching { manager.removeViewImmediate(view) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun show() {
        val display = displays.getDisplay(COVER_DISPLAY_ID) ?: return
        runCatching {
            val type = deskOverlayType(host)
            val ctx = host.createDisplayContext(display).createWindowContext(type, null)
            val wm = ctx.getSystemService(WindowManager::class.java)
            val view = LayoutInflater.from(ctx).inflate(R.layout.cover_overlay, null)
            val handle = view.findViewById<View>(R.id.cover_handle)
            val actions = view.findViewById<View>(R.id.cover_actions)
            val metrics = ctx.resources.displayMetrics
            val travel = (metrics.heightPixels - (84 * metrics.density).roundToInt()).coerceAtLeast(1)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT,
            ).apply {
                title = "FlipDeX Cover"
                gravity = Gravity.TOP or Gravity.END
                setFitInsetsTypes(0)
                x = (10 * metrics.density).roundToInt()
                y = (travel * position).roundToInt()
            }
            fun updateActions() {
                actions.visibility = if (expanded) View.VISIBLE else View.GONE
                handle.contentDescription = if (expanded) "Thu gọn FlipDeX" else "Mở rộng FlipDeX"
            }
            updateActions()
            handle.setOnClickListener {
                expanded = !expanded
                updateActions()
            }
            val slop = ViewConfiguration.get(ctx).scaledTouchSlop
            var start = 0f
            var origin = 0
            var moving = false
            handle.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        start = event.rawY
                        origin = params.y
                        moving = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = event.rawY - start
                        if (abs(dy) > slop) moving = true
                        if (moving && view.isAttachedToWindow) {
                            params.y = (origin + dy.roundToInt()).coerceIn(0, travel)
                            position = params.y.toFloat() / travel
                            wm.updateViewLayout(view, params)
                        }
                    }
                    MotionEvent.ACTION_UP -> if (!moving) v.performClick()
                }
                true
            }
            for (page in CoverPage.entries) {
                view.findViewById<View>(page.viewId).setOnClickListener {
                    hide()
                    if (available() && !keyguard.isKeyguardLocked) DeskController.openCoverPage(page)
                }
            }
            wm.addView(view, params)
            window = wm to view
        }.onFailure {
            Reports.capture(Failure.COVER_WIDGET, it)
            Log.w("FlipDeX", "Cannot attach cover widget", it)
        }
    }
}
