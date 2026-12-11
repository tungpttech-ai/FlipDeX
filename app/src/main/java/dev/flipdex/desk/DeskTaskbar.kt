package dev.flipdex.desk

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Overlay bar placed on the DeX VirtualDisplay taskbar area:
 * - App Drawer launcher button
 * - Recents switcher button
 * - Running/minimized app windows on the DeX display (click to restore/bring to front)
 */
class DeskTaskbar(private val appCtx: Context, private val displayId: Int) {
    private val display = appCtx.getSystemService(DisplayManager::class.java).getDisplay(displayId)
    private val wctx = display?.let {
        appCtx.createDisplayContext(it)
            .createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
    }
    private val wm = wctx?.getSystemService(WindowManager::class.java)
    private val row = wctx?.let { LinearLayout(it).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL } }
    private val appsContainer = wctx?.let { LinearLayout(it).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL } }

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("flipdex-taskbar").apply { start() }
    private val bg = Handler(thread.looper)

    private var shown = emptyList<DeskWindow>()
    private var added = false

    fun start() {
        val ctx = wctx ?: return
        val root = row ?: return
        val appsRow = appsContainer ?: return

        root.removeAllViews()
        root.addView(makeActionButton(ctx, "⊞", "Ứng dụng") { DeskController.openAppDrawer() })
        root.addView(makeActionButton(ctx, "▢", "Đa nhiệm") { DeskController.openRecents() })
        root.addView(View(ctx).apply {
            setBackgroundColor(0x44FFFFFF)
        }, LinearLayout.LayoutParams(1, 26).apply { marginStart = 6; marginEnd = 6 })
        root.addView(appsRow)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            BAR_PX,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            x = START_PX
        }
        added = runCatching { wm?.addView(root, lp); true }.getOrDefault(false)
        bg.post(poll)
    }

    fun stop() {
        bg.removeCallbacksAndMessages(null)
        thread.quitSafely()
        main.post {
            if (added && row != null) runCatching { wm?.removeView(row) }
            added = false
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            val ctx = wctx ?: return
            val locked = ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked
            DeskController.onLockChanged(locked)
            val all = if (locked) emptyList() else DeskController.windows().filter { it.pkg != ctx.packageName }
            DeskController.onWindowsChanged(all)
            val now = all.map { it.copy(starting = false, bounds = Rect()) }.sortedBy { it.task }
            if (now != shown) main.post { renderApps(now) }
            bg.postDelayed(this, 300)
        }
    }

    private fun makeActionButton(ctx: Context, symbol: String, desc: String, onClick: () -> Unit): View {
        return FrameLayout(ctx).apply {
            contentDescription = desc
            background = GradientDrawable().apply {
                cornerRadius = 10f
                setColor(0x33FFFFFF)
            }
            addView(TextView(ctx).apply {
                text = symbol
                textSize = 18f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            setOnClickListener { onClick() }
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(42, 40).apply {
                marginStart = 4
                marginEnd = 4
            }
        }
    }

    private fun renderApps(windows: List<DeskWindow>) {
        val ctx = wctx ?: return
        val container = appsContainer ?: return
        shown = windows
        container.removeAllViews()
        val pm = ctx.packageManager
        windows.forEach { w ->
            container.addView(FrameLayout(ctx).apply {
                addView(ImageView(ctx).apply {
                    runCatching { setImageDrawable(pm.getApplicationIcon(w.pkg)) }
                    contentDescription = runCatching {
                        pm.getApplicationLabel(pm.getApplicationInfo(w.pkg, 0))
                    }.getOrNull()
                }, FrameLayout.LayoutParams(ICON_PX, ICON_PX, Gravity.CENTER))
                addView(View(ctx).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = 2f
                        setColor(if (w.visible) Color.WHITE else Color.GRAY)
                    }
                }, FrameLayout.LayoutParams(if (w.visible) 18 else 7, 3, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    bottomMargin = 4
                })
                setOnClickListener { DeskController.showTask(w.task) }
            }, LinearLayout.LayoutParams(CELL_PX, BAR_PX))
        }
    }

    private companion object {
        const val BAR_PX = 56
        const val CELL_PX = 50
        const val ICON_PX = 34
        const val START_PX = 200
    }
}
