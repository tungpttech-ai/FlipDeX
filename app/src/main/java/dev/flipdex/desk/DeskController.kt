package dev.flipdex.desk

import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.ImageView
import dev.flipdex.BuildConfig
import dev.flipdex.COVER_DISPLAY_ID
import dev.flipdex.shizuku.ShizukuShell
import dev.flipdex.ui.CoverLauncherActivity
import dev.flipdex.ui.DeskAppDrawerActivity
import dev.flipdex.ui.DeskRecentsActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

data class DeskWindow(
    val task: Int,
    val pkg: String,
    val visible: Boolean,
    val starting: Boolean = false,
    val bounds: Rect = Rect(),
)

data class DeskState(
    val running: Boolean = false,
    val statusMessage: String = "Sẵn sàng",
    val monitorId: Int = -1,
    val monitorName: String? = null,
    val monitorWidth: Int = 0,
    val monitorHeight: Int = 0,
    val virtualDisplayId: Int = -1,
    val deskWidth: Int = 0,
    val deskHeight: Int = 0,
    val deskDpi: Int = 160,
    val physicalMouseFound: Boolean = false,
    val threeScreenActive: Boolean = false,
    val accessibilityReady: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuAllowed: Boolean = false,
)

object DeskController {
    private const val TAG = "FlipDeX"
    private const val HELPER_VERSION = 5
    private val FORCE_KEYS = listOf(
        "enable_freeform_support",
        "force_resizable_activities",
        "force_desktop_mode_on_external_displays",
        "enable_non_resizable_multi_window"
    )

    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(DeskState())
    val state: StateFlow<DeskState> = _state.asStateFlow()

    private var service: AccessibilityService? = null
    private var helper: IDesk? = null
    private var pending: (() -> Unit)? = null

    private var rootView: View? = null
    private var surfaceView: SurfaceView? = null
    private var cursorView: ImageView? = null
    private var pointer: DeskPointer? = null
    private var taskbar: DeskTaskbar? = null

    var virtualDisplayId: Int = -1
        private set
    var monitorId: Int = -1
        private set

    private var deskW = 1920
    private var deskH = 1080
    private var monW = 1920
    private var monH = 1080
    private var locked = false
    private var innerDpiChanged = false
    private var forcedDesktopSet = false

    private val cursorListener = object : IDeskCursor.Stub() {
        override fun moved(x: Float, y: Float, down: Boolean) {
            val sx = if (deskW > 0) x * monW / deskW else x
            val sy = if (deskH > 0) y * monH / deskH else y
            main.post { pointer?.moved(sx, sy, down) }
        }
    }

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, DeskService::class.java.name))
            .daemon(false)
            .processNameSuffix("desk")
            .debuggable(BuildConfig.DEBUG)
            .version(HELPER_VERSION)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            helper = IDesk.Stub.asInterface(binder)
            pending?.invoke()
            pending = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            helper = null
        }
    }

    val isRunning: Boolean
        get() = surfaceView != null

    fun attachAccessibility(svc: AccessibilityService) {
        service = svc
        refreshState(svc)
        onDisplaysChanged(svc)
    }

    fun detachAccessibility() {
        stop()
        service = null
        _state.value = _state.value.copy(accessibilityReady = false)
    }

    fun findExternalMonitor(ctx: Context): Display? {
        val dm = ctx.getSystemService(DisplayManager::class.java)
        val presentation = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .firstOrNull {
                it.displayId != Display.DEFAULT_DISPLAY &&
                    it.displayId != COVER_DISPLAY_ID &&
                    it.displayId != virtualDisplayId &&
                    it.name != "FlipDeX"
            }
        if (presentation != null) return presentation
        return dm.displays.firstOrNull {
            it.displayId != Display.DEFAULT_DISPLAY &&
                it.displayId != COVER_DISPLAY_ID &&
                it.displayId != virtualDisplayId &&
                it.name != "FlipDeX" &&
                it.state != Display.STATE_OFF
        }
    }

    fun refreshState(ctx: Context) {
        val mon = findExternalMonitor(ctx)
        val mode = mon?.mode
        val dm = ctx.getSystemService(DisplayManager::class.java)
        val coverActive = dm.getDisplay(COVER_DISPLAY_ID)?.state == Display.STATE_ON
        val innerActive = dm.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON
        _state.value = _state.value.copy(
            running = isRunning,
            monitorId = mon?.displayId ?: -1,
            monitorName = mon?.name,
            monitorWidth = mode?.let { maxOf(it.physicalWidth, it.physicalHeight) } ?: 0,
            monitorHeight = mode?.let { minOf(it.physicalWidth, it.physicalHeight) } ?: 0,
            virtualDisplayId = virtualDisplayId,
            deskWidth = deskW,
            deskHeight = deskH,
            threeScreenActive = innerActive && coverActive,
            accessibilityReady = service != null,
            shizukuRunning = ShizukuShell.running(),
            shizukuAllowed = ShizukuShell.allowed(),
        )
    }

    fun onDisplaysChanged(svc: AccessibilityService) {
        val mon = findExternalMonitor(svc)
        if (isRunning && (mon == null || mon.displayId != monitorId)) {
            stop()
        }
        val prefs = DeskPrefs(svc)
        if (!isRunning && mon != null && prefs.autoStart && ShizukuShell.allowed()) {
            Log.i(TAG, "Auto-starting FlipDeX on monitor ${mon.displayId}")
            start(svc)
        } else {
            refreshState(svc)
        }
    }

    fun start(ctx: Context? = null): String {
        val svc = service ?: return "Cần bật Dịch vụ trợ năng (Accessibility) cho FlipDeX trước"
        if (isRunning) return "FlipDeX đang chạy trên màn hình $monitorId"
        if (!ShizukuShell.allowed()) return "Cần khởi chạy và cấp quyền Shizuku trước"
        val monitor = findExternalMonitor(svc) ?: return "Không tìm thấy màn hình ngoài (HDMI / USB-C)"

        val prefs = DeskPrefs(svc)
        val mode = monitor.mode
        monW = maxOf(mode.physicalWidth, mode.physicalHeight)
        monH = minOf(mode.physicalWidth, mode.physicalHeight)

        val preset = prefs.resolution
        deskW = if (preset == ResolutionPreset.NATIVE) monW else preset.width
        deskH = if (preset == ResolutionPreset.NATIVE) monH else preset.height
        val dpi = prefs.dpi

        val wctx = svc.createDisplayContext(monitor)
            .createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
        val sv = SurfaceView(wctx)
        val frame = FrameLayout(wctx).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(
                sv,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }

        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                withHelper { createVirtualDesk(svc, holder.surface, deskW, deskH, dpi) }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                runCatching { helper?.release() }
                virtualDisplayId = -1
            }
        })

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.OPAQUE
        )

        return runCatching {
            val wm = wctx.getSystemService(WindowManager::class.java)
            wm.addView(frame, lp)
            surfaceView = sv
            rootView = frame

            val arrow = ImageView(wctx)
            val cursorLp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = monW / 2
                y = monH / 2
            }
            wm.addView(arrow, cursorLp)
            cursorView = arrow

            val iconCtx = wctx.createConfigurationContext(Configuration().apply { densityDpi = dpi })
            pointer = DeskPointer(arrow, iconCtx)
            monitorId = monitor.displayId

            _state.value = _state.value.copy(
                running = true,
                statusMessage = "Đang khởi tạo Samsung DeX (${deskW}×${deskH} @ ${dpi}dpi)...",
                monitorId = monitor.displayId,
                monitorName = monitor.name,
                monitorWidth = monW,
                monitorHeight = monH,
                deskWidth = deskW,
                deskHeight = deskH,
                deskDpi = dpi,
            )
            "Đang bật FlipDeX trên ${monitor.name}"
        }.getOrElse {
            Log.e(TAG, "Failed to attach overlay to monitor", it)
            "Lỗi hiển thị lên màn hình ngoài: ${it.message}"
        }
    }

    private fun withHelper(block: () -> Unit) {
        if (helper != null) {
            block()
            return
        }
        pending = block
        runCatching { Shizuku.bindUserService(userServiceArgs, connection) }
            .onFailure {
                Log.e(TAG, "Failed to bind DeskService", it)
                _state.value = _state.value.copy(statusMessage = "Lỗi kết nối Shizuku UserService: ${it.message}")
            }
    }

    private fun createVirtualDesk(ctx: Context, surface: Surface, w: Int, h: Int, dpi: Int) {
        val prefs = DeskPrefs(ctx)
        applyDesktopSession(prefs, dpi, on = true)

        val id = runCatching { helper?.create(surface, w, h, dpi) }.getOrNull() ?: -1
        virtualDisplayId = id
        Log.i(TAG, "Virtual DeX display id=$id (${w}x$h @ ${dpi}dpi)")

        if (id >= 0) {
            val foundMouse = runCatching { helper?.startMouse(id, w, h, cursorListener) == true }.getOrDefault(false)
            taskbar?.stop()
            if (prefs.showTaskbarOverlay) {
                taskbar = DeskTaskbar(ctx, id).also { it.start() }
            }
            if (prefs.threeScreenMode) {
                setThreeScreenMode(ctx, true)
            }
            _state.value = _state.value.copy(
                running = true,
                virtualDisplayId = id,
                physicalMouseFound = foundMouse,
                statusMessage = "Samsung DeX đang chạy (Display #$id • ${w}×${h} @ ${dpi}dpi)"
            )
        } else {
            _state.value = _state.value.copy(
                statusMessage = "Không thể tạo VirtualDisplay DeX (kiểm tra Shizuku)"
            )
        }
    }

    private fun runShellAsync(command: String, onDone: ((String) -> Unit)? = null) {
        withHelper {
            Thread {
                val out = runCatching { helper?.execShell(command) }.getOrNull().orEmpty()
                Log.i(TAG, "shell[$command] -> $out")
                onDone?.invoke(out)
            }.start()
        }
    }

    private fun applyDesktopSession(prefs: DeskPrefs, dpi: Int, on: Boolean) {
        if (on) {
            if (prefs.forceDesktop) {
                val cmd = FORCE_KEYS.joinToString("; ") { "settings put global $it 1" }
                runShellAsync(cmd)
                forcedDesktopSet = true
            }
            if (prefs.matchInnerDpi) {
                runShellAsync("wm density $dpi -d ${Display.DEFAULT_DISPLAY}")
                innerDpiChanged = true
            }
        } else {
            if (innerDpiChanged) {
                runShellAsync("wm density reset -d ${Display.DEFAULT_DISPLAY}")
                innerDpiChanged = false
            }
            if (forcedDesktopSet) {
                val cmd = FORCE_KEYS.joinToString("; ") { "settings delete global $it" }
                runShellAsync(cmd)
                forcedDesktopSet = false
            }
        }
    }

    /**
     * Enables/disables true 3-Screen Mode on Galaxy Z Flip 5 using Android DeviceState 4 (CONCURRENT_INNER_DEFAULT),
     * keeping Inner Screen (display 0) + Cover Screen (display 1) + External DeX Monitor all active simultaneously.
     * Also attaches a lightweight shell watcher so hinge movement doesn't drop state 4.
     */
    fun setThreeScreenMode(ctx: Context, enabled: Boolean) {
        DeskPrefs(ctx).threeScreenMode = enabled
        val stopWatch = "pkill -f '[f]lipdex-3screen-watch' 2>/dev/null || true"
        val startWatch = "nohup sh -c 'logcat -T 1 -v brief DeviceStateManagerService:D \"*:S\" | while read -r l; do " +
            "case \"\$l\" in *\"Committing state\"*\"identifier=0\"*|*\"Committing state\"*\"identifier=3\"*) cmd device_state state 4;; esac; done' " +
            "flipdex-3screen-watch >/dev/null 2>&1 &"
        val cmd = if (enabled) {
            "$stopWatch; $startWatch cmd device_state state 4"
        } else {
            "$stopWatch; cmd device_state state reset"
        }
        runShellAsync(cmd) {
            main.postDelayed({
                refreshState(ctx)
                if (enabled && DeskPrefs(ctx).coverLauncherEnabled) {
                    openCoverLauncher(ctx)
                }
            }, 500)
        }
    }

    fun openCoverLauncher(ctx: Context) {
        val svc = service ?: ctx
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(COVER_DISPLAY_ID)
        runCatching {
            svc.startActivity(
                Intent(svc, CoverLauncherActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                options.toBundle()
            )
        }.onFailure {
            // Fallback via shell am start on display 1
            runShellAsync("am start --display $COVER_DISPLAY_ID -n dev.flipdex/.ui.CoverLauncherActivity")
        }
    }

    fun stop() {
        val sv = surfaceView ?: return
        val ctx = sv.context
        val prefs = DeskPrefs(ctx)
        applyDesktopSession(prefs, prefs.dpi, on = false)
        if (prefs.threeScreenMode) {
            runCatching { helper?.execShell("pkill -f '[f]lipdex-3screen-watch' 2>/dev/null; cmd device_state state reset") }
        }

        taskbar?.stop()
        taskbar = null

        runCatching { helper?.release() }
        runCatching { ctx.getSystemService(WindowManager::class.java).removeView(rootView ?: sv) }
        cursorView?.let { cv ->
            runCatching { cv.context.getSystemService(WindowManager::class.java).removeView(cv) }
        }

        rootView = null
        surfaceView = null
        cursorView = null
        pointer = null
        virtualDisplayId = -1
        monitorId = -1
        locked = false

        runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
        helper = null

        _state.value = _state.value.copy(
            running = false,
            virtualDisplayId = -1,
            physicalMouseFound = false,
            threeScreenActive = false,
            statusMessage = "Đã tắt FlipDeX"
        )
        service?.let { refreshState(it) }
    }

    fun focusDesk() {
        if (virtualDisplayId >= 0) {
            runCatching { helper?.focusDisplay(virtualDisplayId) }
        }
    }

    fun touchpadMove(dx: Float, dy: Float) {
        if (virtualDisplayId >= 0) runCatching { helper?.touchpadMove(dx, dy) }
    }

    fun touchpadButton(buttonBit: Int, down: Boolean) {
        if (virtualDisplayId >= 0) runCatching { helper?.touchpadButton(buttonBit, down) }
    }

    fun touchpadClick(buttonBit: Int, doubleClick: Boolean = false) {
        if (virtualDisplayId >= 0) runCatching { helper?.touchpadClick(buttonBit, doubleClick) }
    }

    fun touchpadScroll(dy: Float) {
        if (virtualDisplayId >= 0) runCatching { helper?.touchpadScroll(dy) }
    }

    fun touchpadScrollXY(dx: Float, dy: Float) {
        if (virtualDisplayId >= 0) runCatching { helper?.touchpadScrollXY(dx, dy) }
    }

    fun sendKeyEvent(keyCode: Int, metaState: Int = 0) {
        if (virtualDisplayId >= 0) runCatching { helper?.sendKeyEvent(keyCode, metaState) }
    }

    fun sendText(text: String) {
        if (virtualDisplayId >= 0 && text.isNotEmpty()) runCatching { helper?.sendText(text) }
    }

    fun windows(): List<DeskWindow> {
        if (virtualDisplayId < 0) return emptyList()
        return runCatching { helper?.tasks(virtualDisplayId) }.getOrNull().orEmpty().mapNotNull { line ->
            val f = line.split(' ').takeIf { it.size == 8 } ?: return@mapNotNull null
            DeskWindow(
                task = f[0].toInt(),
                pkg = f[1],
                visible = f[2].toBoolean(),
                starting = f[3].toBoolean(),
                bounds = Rect(f[4].toInt(), f[5].toInt(), f[6].toInt(), f[7].toInt())
            )
        }
    }

    fun showTask(taskId: Int) {
        if (virtualDisplayId >= 0) runCatching { helper?.showTask(taskId, virtualDisplayId) }
    }

    fun closeTask(taskId: Int) {
        runCatching { helper?.closeTask(taskId) }
    }

    fun launchApp(ctx: Context, packageName: String) {
        if (virtualDisplayId >= 0) {
            launchAppOnDisplay(ctx, packageName, virtualDisplayId, freeform = true)
        }
    }

    fun resetInnerDpi() {
        runShellAsync("wm density reset -d ${Display.DEFAULT_DISPLAY}")
        innerDpiChanged = false
    }

    fun launchAppOnDisplay(ctx: Context, packageName: String, targetDisplayId: Int, freeform: Boolean = false) {
        val component = ctx.packageManager.getLaunchIntentForPackage(packageName)?.component?.flattenToShortString().orEmpty()
        withHelper {
            Thread {
                runCatching { helper?.launchOnDisplay(packageName, component, targetDisplayId, freeform) }
            }.start()
        }
    }

    fun openAppDrawer() {
        val svc = service ?: return
        val id = virtualDisplayId
        if (id < 0) return
        val options = ActivityOptions.makeBasic()
            .setLaunchDisplayId(id)
            .setLaunchBounds(Rect(0, 0, deskW, deskH))
        runCatching {
            svc.startActivity(
                Intent(svc, DeskAppDrawerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                options.toBundle()
            )
        }.onFailure { Log.w(TAG, "openAppDrawer failed", it) }
    }

    fun openRecents() {
        val svc = service ?: return
        val id = virtualDisplayId
        if (id < 0) return
        val options = ActivityOptions.makeBasic()
            .setLaunchDisplayId(id)
            .setLaunchBounds(Rect(0, 0, deskW, deskH))
        runCatching {
            svc.startActivity(
                Intent(svc, DeskRecentsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                options.toBundle()
            )
        }.onFailure { Log.w(TAG, "openRecents failed", it) }
    }

    fun onLockChanged(now: Boolean) {
        if (now == locked) return
        locked = now
        runCatching { helper?.setLocked(now) }
        main.post {
            cursorView?.visibility = if (now) View.GONE else View.VISIBLE
        }
    }

    fun onWindowsChanged(windows: List<DeskWindow>) {
        pointer?.windows = windows
    }

    fun onHover(event: AccessibilityEvent) {
        if (virtualDisplayId < 0 || event.displayId != virtualDisplayId) return
        val cls = event.className?.toString().orEmpty()
        pointer?.overText = cls.endsWith("EditText") || cls.endsWith("AutoCompleteTextView")
    }

    fun onClick(event: AccessibilityEvent) {
        if (virtualDisplayId < 0 || event.displayId != virtualDisplayId) return
        if (event.packageName != "com.sec.android.app.launcher") return
        val desc = event.contentDescription?.toString().orEmpty()
        if (desc.equals("Recents", ignoreCase = true) || desc.contains("Gần đây", ignoreCase = true)) {
            openRecents()
        }
    }

    private var lastCoverLaunchAt = 0L

    fun onWindowStateChanged(svc: AccessibilityService, event: AccessibilityEvent) {
        if (event.displayId != COVER_DISPLAY_ID) return
        if (!DeskPrefs(svc).coverLauncherEnabled) return
        val cls = event.className?.toString().orEmpty()
        if (cls == "com.android.systemui.subscreen.SubHomeActivity") {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastCoverLaunchAt < 600L) return
            lastCoverLaunchAt = now
            openCoverLauncher(svc)
        }
    }
}
