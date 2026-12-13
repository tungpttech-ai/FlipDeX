package dev.flipdex.desk

import dev.flipdex.reports.Diagnostics
import dev.flipdex.reports.Step
import dev.flipdex.reports.Failure
import dev.flipdex.reports.Reports
import android.app.Service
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
import android.view.KeyEvent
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
import dev.flipdex.desktop.AndroidAppCatalog
import dev.flipdex.desktop.CatalogApp
import dev.flipdex.desktop.ShellStatusRepository
import dev.flipdex.desktop.core.ArrowDirection
import dev.flipdex.desktop.core.AudioOutputDevice
import dev.flipdex.desktop.core.DesktopOsPreset
import dev.flipdex.desktop.core.DesktopShellReducer
import dev.flipdex.desktop.core.DesktopShellState
import dev.flipdex.desktop.core.DesktopTaskItem
import dev.flipdex.desktop.core.HotCornerAction
import dev.flipdex.desktop.core.KeyChord
import dev.flipdex.desktop.core.RectPx
import dev.flipdex.desktop.core.ShellAction
import dev.flipdex.desktop.core.ShellPanel
import dev.flipdex.desktop.core.ShortcutCommand
import dev.flipdex.desktop.core.ShortcutRouter
import dev.flipdex.desktop.core.SnapLayout
import dev.flipdex.desktop.core.SystemStatusSnapshot
import dev.flipdex.desktop.core.WinArrowResult
import dev.flipdex.desktop.core.WindowSnapper
import dev.flipdex.desktop.core.WorkAreaInsets
import dev.flipdex.desktop.ui.DesktopHomeActivity
import dev.flipdex.desktop.ui.DesktopOverlayHost
import dev.flipdex.desktop.ui.DesktopShellCallbacks
import dev.flipdex.shizuku.ShizukuShell
import dev.flipdex.ui.CoverLauncherActivity
import dev.flipdex.ui.CoverPage
import dev.flipdex.ui.DeskAppDrawerActivity
import dev.flipdex.ui.DeskRecentsActivity
import dev.flipdex.ui.TouchpadDeckActivity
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
    val windowingMode: Int = 5,
    val playConfirmation: Boolean = false,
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
    val threeScreenEnabled: Boolean = false,
    val coverOn: Boolean = false,
    val coverAvailable: Boolean = false,
    val coverBusy: Boolean = false,
    val coverError: String? = null,
    val accessibilityReady: Boolean = false,
    val overlayAllowed: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuAllowed: Boolean = false,
    val recovery: SessionRecoveryState = SessionRecoveryState(),
)

object DeskController {
    private const val TAG = "FlipDeX"
    private const val HELPER_VERSION = 28

    private val main = Handler(Looper.getMainLooper())
    private val shellLock = Any()
    private val windowExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "flipdex-wm")
    }
    private val pendingBoundsByTask = java.util.concurrent.ConcurrentHashMap<Int, RectPx>()
    private val lastClampedAtByTask = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private val minimizedForFullscreen = java.util.concurrent.ConcurrentHashMap<Int, List<Int>>()
    private val fullscreenFallbackIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    private val consumedHardwareKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    @Volatile private var metaSoloPending = false
    private val _state = MutableStateFlow(DeskState())
    val state: StateFlow<DeskState> = _state.asStateFlow()

    private val _recoveryState = MutableStateFlow(SessionRecoveryState())
    val recoveryState: StateFlow<SessionRecoveryState> = _recoveryState.asStateFlow()

    private val _shellState = MutableStateFlow(DesktopShellState())
    val shellState: StateFlow<DesktopShellState> = _shellState.asStateFlow()

    private val recoveryLock = Any()
    @Volatile private var recoveryCoordinator: DeskRecoveryCoordinator? = null
    private val pendingBindFailures = ArrayDeque<() -> Unit>()

    private var service: Service? = null
    private var helper: IDesk? = null
    private val pending = ArrayDeque<() -> Unit>()
    private var stoppedMonitor = -1

    private var rootView: View? = null
    private var surfaceView: SurfaceView? = null
    private var cursorView: ImageView? = null
    private var pointer: DeskPointer? = null
    private var coverOverlay: CoverOverlay? = null
    private var playSession: PlayHdmiSession? = null
    private var overlayHost: DesktopOverlayHost? = null
    private var statusRepo: ShellStatusRepository? = null
    @Volatile private var nativeShellRunning = false

    private val taskListener = object : IDeskTaskListener.Stub() {
        override fun shortcut(displayId: Int, code: Int, down: Boolean, metaState: Int, cycling: Boolean) {
            main.post {
                if (displayId != virtualDisplayId || locked || !isRunning) return@post
                val ctrl = metaState and KeyEvent.META_CTRL_ON != 0
                val alt = metaState and KeyEvent.META_ALT_ON != 0
                val shift = metaState and KeyEvent.META_SHIFT_ON != 0
                val meta = metaState and KeyEvent.META_META_ON != 0
                val isMetaKey = code == KeyEvent.KEYCODE_META_LEFT || code == KeyEvent.KEYCODE_META_RIGHT
                if (isMetaKey) {
                    if (down) {
                        if (!ctrl && !alt && !shift) metaSoloPending = true
                    } else if (metaSoloPending) {
                        metaSoloPending = false
                        if (!cycling && _shellState.value.activePanel != ShellPanel.ALT_TAB_HUD) {
                            openSearchOrStart()
                            return@post
                        }
                    }
                } else if (down) {
                    metaSoloPending = false
                }
                val chord = KeyChord(code, down, ctrl, alt, shift, meta)
                ShortcutRouter.route(chord, _shellState.value.osPreset, cycling)?.let { executeShortcutCommand(it) }
            }
        }

        override fun pointerIcon(displayId: Int, iconType: Int) {
            main.post {
                if (displayId == virtualDisplayId && !locked) pointer?.systemIcon = iconType
            }
        }

        override fun onTasksChanged() {
            overlayHost?.triggerImmediateRefresh()
        }
    }

    private fun desktopHomeComponent(ctx: Context): String =
        ComponentName(ctx.packageName, DesktopHomeActivity::class.java.name).flattenToShortString()

    @Volatile var virtualDisplayId: Int = -1
        private set
    @Volatile var monitorId: Int = -1
        private set

    private var deskW = 1920
    private var deskH = 1080
    private var monW = 1920
    private var monH = 1080
    @Volatile private var locked = false

    private val cursorListener = object : IDeskCursor.Stub() {
        override fun moved(x: Float, y: Float, down: Boolean) {
            main.post {
                val sx = if (deskW > 0) x * monW / deskW else x
                val sy = if (deskH > 0) y * monH / deskH else y
                pointer?.moved(sx, sy, down, virtualX = x, virtualY = y)
                if (playSession == null && !locked && !down && deskW > 0 && deskH > 0) {
                    if (_shellState.value.focusedTask?.fullscreen == true) {
                        if (y >= deskH - 4f || y <= 4f) {
                            overlayHost?.setFullscreenPeek(true)
                        } else if (y > 88f && y < deskH - 88f) {
                            overlayHost?.scheduleFullscreenHide()
                        }
                    }
                    val res = dispatchShell(
                        ShellAction.PointerMoved(
                            x = x,
                            y = y,
                            displayWidth = deskW,
                            displayHeight = deskH,
                            nowMs = android.os.SystemClock.uptimeMillis(),
                        )
                    )
                    res.triggeredHotCornerAction?.let { handleHotCorner(it) }
                }
            }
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
            Diagnostics.record(Step.BOUND)
            helper = IDesk.Stub.asInterface(binder)
            pendingBindFailures.clear()
            val queued = pending.toList()
            pending.clear()
            queued.forEach { it() }
            val coord = recoveryCoordinator
            val svc = service
            if (queued.isEmpty() && !isRunning && coord != null && coord.state.value.hasPendingRecovery) {
                val unbindAfter = svc == null || shouldUnbindWhenIdle(svc)
                coord.recoverPendingIfIdle(unbindAfter = unbindAfter)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Diagnostics.record(Step.DISCONNECTED)
            if (isRunning) Reports.capture(Failure.HELPER_LOST)
            helper = null
            recoveryCoordinator?.onHelperDisconnected()
        }
    }

    val isRunning: Boolean
        get() = surfaceView != null

    private fun ensureRecovery(ctx: Context): DeskRecoveryCoordinator {
        recoveryCoordinator?.let { return it }
        return synchronized(recoveryLock) {
            recoveryCoordinator ?: DeskRecoveryCoordinator(
                store = FileSessionRecoveryStore(java.io.File(ctx.applicationContext.noBackupFilesDir, "session_recovery")),
                shell = ::execRecoveryShell,
                mainScheduler = AndroidRecoveryMainScheduler(main),
                onUnbindHelper = ::unbindHelperImmediate,
                onStateChanged = ::onRecoveryStateChanged,
            ).also { recoveryCoordinator = it }
        }
    }

    private fun onRecoveryStateChanged(newState: SessionRecoveryState) {
        _recoveryState.value = newState
        main.post {
            _state.value = _state.value.copy(recovery = newState)
        }
    }

    private fun shouldUnbindWhenIdle(ctx: Context): Boolean =
        coverOverlay == null || DeskPrefs(ctx).coverMode == CoverMode.OFF

    private fun execRecoveryShell(command: String): ShellExecResult {
        if (!ShizukuShell.allowed()) return ShellExecResult.PermissionDenied
        val remote = helper ?: return ShellExecResult.Unavailable
        if (!remote.asBinder().isBinderAlive) return ShellExecResult.Unavailable
        return try {
            ShellExecResult.Output(remote.execShell(command))
        } catch (_: android.os.DeadObjectException) {
            ShellExecResult.Unavailable
        } catch (_: android.os.RemoteException) {
            ShellExecResult.Unavailable
        } catch (_: SecurityException) {
            ShellExecResult.PermissionDenied
        } catch (_: Throwable) {
            ShellExecResult.Error
        }
    }

    fun retrySessionRecovery(
        ctx: Context? = null,
        onComplete: ((SessionRecoveryState) -> Unit)? = null,
    ): Boolean {
        if (isRunning) return false
        val appCtx = (ctx ?: service)?.applicationContext
        val coord = appCtx?.let { ensureRecovery(it) } ?: recoveryCoordinator ?: return false
        val inspected = coord.refreshFromStore()
        if (!inspected.hasPendingRecovery || !inspected.canRetry) {
            onComplete?.invoke(inspected)
            return false
        }
        if (!ShizukuShell.allowed()) {
            coord.onPermissionLost()
            onComplete?.invoke(coord.state.value)
            return false
        }
        val unbindAfter = appCtx == null || shouldUnbindWhenIdle(appCtx)
        val alive = helper?.takeIf { it.asBinder().isBinderAlive }
        if (alive != null) {
            return coord.recoverPendingIfIdle(unbindAfter = unbindAfter, onComplete = onComplete)
        }
        helper = null
        pendingBindFailures.addLast {
            coord.onHelperDisconnected()
            onComplete?.invoke(coord.state.value)
        }
        withHelper {
            coord.recoverPendingIfIdle(unbindAfter = unbindAfter, onComplete = onComplete)
        }
        return true
    }

    fun attach(svc: Service) {
        if (service !== svc) {
            (service as? DeskOverlayService)?.stopSelf()
            stop(manual = false)
        }
        service = svc
        coverOverlay?.stop()
        coverOverlay = CoverOverlay(svc)
        val coord = ensureRecovery(svc)
        val recovery = coord.refreshFromStore()
        refreshState(svc)
        onDisplaysChanged(svc)
        if (!isRunning && recovery.hasPendingRecovery && recovery.canRetry && ShizukuShell.allowed()) {
            val unbindAfter = shouldUnbindWhenIdle(svc)
            withHelper {
                if (!isRunning) coord.recoverPendingIfIdle(unbindAfter = unbindAfter)
            }
        }
    }

    fun detach(svc: Service) {
        if (service !== svc) return
        coverOverlay?.stop()
        coverOverlay = null
        if (isRunning) {
            stopInternal(manual = false, forceUnbind = true)
        } else {
            val coord = recoveryCoordinator
            if (coord != null) {
                coord.detachAndUnbind()
            } else {
                unbindHelperImmediate()
            }
        }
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

    // Updated only by the main-thread surface callbacks. Workers never touch a View.
    @Volatile private var windowDisplay = -1
    @Volatile private var surfaceWidth = 0
    @Volatile private var surfaceHeight = 0
    @Volatile private var validSurface = false

    internal fun diagnosticRoute(ctx: Context): org.json.JSONObject {
        val current = state.value
        return org.json.JSONObject()
            .put("selected", findExternalMonitor(ctx)?.displayId ?: -1)
            .put("monitor", monitorId).put("virtual", virtualDisplayId).put("window", windowDisplay)
            .put("surfaceWidth", surfaceWidth).put("surfaceHeight", surfaceHeight)
            .put("surfaceValid", validSurface).put("helper", helper != null)
            .put("width", current.deskWidth).put("height", current.deskHeight).put("dpi", current.deskDpi)
            .put("overlayAllowed", current.overlayAllowed).put("accessibility", current.accessibilityReady)
            .put("shizukuRunning", current.shizukuRunning).put("shizukuAllowed", current.shizukuAllowed)
            .put("running", current.running).put("nativeRunning", nativeShellRunning)
            .put("threeScreenActive", current.threeScreenActive)
    }

    fun refreshState(ctx: Context) {
        val mon = findExternalMonitor(ctx)
        if (mon == null) stoppedMonitor = -1
        val mode = mon?.mode
        val dm = ctx.getSystemService(DisplayManager::class.java)
        val cover = dm.getDisplay(COVER_DISPLAY_ID)
        val coverActive = cover?.state == Display.STATE_ON
        val innerActive = dm.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON
        val coord = ensureRecovery(ctx)
        val recovery = if (!coord.isSessionActive && !coord.isBusy) coord.refreshFromStore() else coord.state.value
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
            threeScreenEnabled = DeskPrefs(ctx).threeScreenMode,
            coverOn = coverActive,
            coverAvailable = cover != null && innerActive,
            accessibilityReady = service is AccessibilityService,
            overlayAllowed = android.provider.Settings.canDrawOverlays(ctx),
            shizukuRunning = ShizukuShell.running(),
            shizukuAllowed = ShizukuShell.allowed(),
            recovery = recovery,
        )
    }

    fun shouldLaunchOverlay(ctx: Context): Boolean {
        val state = _state.value
        return service == null && state.overlayAllowed &&
            (DeskPrefs(ctx).coverMode != CoverMode.OFF ||
                ((state.monitorId < 0 || state.monitorId != stoppedMonitor) && DeskPrefs(ctx).autoStart))
    }

    fun onDisplaysChanged(svc: Service) {
        if (service !== svc) return
        coverOverlay?.refresh()
        val mon = findExternalMonitor(svc)
        if (isRunning && (mon == null || mon.displayId != monitorId)) {
            stop(manual = false)
        }
        if (svc is DeskOverlayService) {
            if (mon == null && !DeskPrefs(svc).keepService) svc.stopSelf()
            else svc.showConnection(mon != null)
        }
        if (mon?.displayId != stoppedMonitor) stoppedMonitor = -1
        val prefs = DeskPrefs(svc)
        if (!isRunning && mon != null && mon.displayId != stoppedMonitor && prefs.autoStart && ShizukuShell.allowed()) {
            Log.i(TAG, "Auto-starting FlipDeX on monitor ${mon.displayId}")
            Diagnostics.record(Step.AUTO, mon.displayId)
            start(svc)
        } else {
            refreshState(svc)
        }
    }

    fun start(ctx: Context? = null): String {
        Diagnostics.record(Step.START)
        Diagnostics.checkSoon()
        val svc = service ?: return if (ctx != null && android.provider.Settings.canDrawOverlays(ctx)) {
            DeskOverlayService.launch(ctx, manual = true)
            "Đang mở FlipDeX"
        } else "Cần cho phép hiển thị trên ứng dụng khác"
        if (isRunning) return "FlipDeX đang chạy trên màn hình $monitorId"
        if (!ShizukuShell.allowed()) {
            Diagnostics.record(Step.NO_PERMISSION)
            return "Cần khởi chạy và cấp quyền Shizuku trước"
        }
        val monitor = findExternalMonitor(svc) ?: run {
            Diagnostics.record(Step.NO_DISPLAY)
            return "Không tìm thấy màn hình ngoài (HDMI / USB-C)"
        }
        Diagnostics.record(Step.SELECTED, monitor.displayId, monitor.state)

        val prefs = DeskPrefs(svc)
        stoppedMonitor = -1
        val mode = monitor.mode
        monW = maxOf(mode.physicalWidth, mode.physicalHeight)
        monH = minOf(mode.physicalWidth, mode.physicalHeight)

        val preset = prefs.resolution
        deskW = if (preset == ResolutionPreset.NATIVE) monW else preset.width
        deskH = if (preset == ResolutionPreset.NATIVE) monH else preset.height
        val dpi = DesktopDensity.resolve(prefs.dpi, deskW, deskH)

        val wctx = svc.createDisplayContext(monitor)
            .createWindowContext(deskOverlayType(svc), null)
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
                if (surfaceView !== sv) return
                windowDisplay = sv.display?.displayId ?: -1
                validSurface = holder.surface.isValid
                Diagnostics.record(Step.SURFACE, windowDisplay, monitor.displayId)
                Diagnostics.checkSoon()
                withHelper {
                    if (surfaceView === sv && holder.surface.isValid) {
                        createVirtualDesk(svc, holder.surface, deskW, deskH, DesktopDensity.resolve(prefs.dpi, deskW, deskH))
                    }
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (surfaceView !== sv) return
                surfaceWidth = width
                surfaceHeight = height
                validSurface = holder.surface.isValid
                windowDisplay = sv.display?.displayId ?: -1
                Diagnostics.record(Step.RESIZED, width, height)
                // The compositor scales the virtual display to the actual SurfaceView.
                // Physical panel modes can differ from the logical output resolution.
                if (width > 0 && height > 0) {
                    monW = width
                    monH = height
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (surfaceView !== sv) return
                Diagnostics.record(Step.DESTROYED, windowDisplay, virtualDisplayId)
                validSurface = false
                Diagnostics.checkSoon()
                resetDesktopWindows()
                runCatching { helper?.release() }
                virtualDisplayId = -1
            }
        })

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            deskOverlayType(svc),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.OPAQUE
        ).apply { setFitInsetsTypes(0) }

        return runCatching {
            val wm = wctx.getSystemService(WindowManager::class.java)
            wm.addView(frame, lp)
            Diagnostics.record(Step.ATTACHED, monitor.displayId)
            surfaceView = sv
            rootView = frame
            ensureRecovery(svc).advanceGeneration()

            val arrow = ImageView(wctx)
            val cursorLp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                deskOverlayType(svc),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                setFitInsetsTypes(0)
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
            Reports.capture(Failure.OVERLAY, it)
            Log.e(TAG, "Failed to attach overlay to monitor", it)
            "Lỗi hiển thị lên màn hình ngoài: ${it.message}"
        }
    }

    private fun withHelper(block: () -> Unit) {
        recoveryCoordinator?.advanceGeneration()
        val alive = helper?.takeIf { it.asBinder().isBinderAlive }
        if (alive != null) {
            block()
            return
        }
        helper = null
        pending.addLast(block)
        if (pending.size > 1) return
        runCatching { Shizuku.bindUserService(userServiceArgs, connection) }
            .onFailure {
                pending.clear()
                val failures = pendingBindFailures.toList()
                pendingBindFailures.clear()
                failures.forEach { cb -> cb() }
                Reports.capture(Failure.SHIZUKU_BIND, it)
                Log.e(TAG, "Failed to bind DeskService", it)
                _state.value = _state.value.copy(statusMessage = "Lỗi kết nối Shizuku UserService: ${it.message}")
            }
    }

    private fun createVirtualDesk(ctx: Context, surface: Surface, w: Int, h: Int, dpi: Int) {
        resetDesktopWindows()
        val prefs = DeskPrefs(ctx)
        ensureRecovery(ctx).startSession(
            forceDesktop = prefs.forceDesktop,
            matchInnerDpi = prefs.matchInnerDpi,
            innerDpi = dpi,
        )

        val useNativeShell = prefs.nativeDesktopShell && prefs.osPreset != DesktopOsPreset.DEFAULT
        val creation = runCatching {
            helper?.createWithOptions(surface, w, h, dpi, useNativeShell)
        }
        val id = creation.getOrNull() ?: -1
        if (id < 0) Reports.capture(Failure.VIRTUAL_DISPLAY, creation.exceptionOrNull())
        virtualDisplayId = id
        Diagnostics.record(Step.VIRTUAL, id, dpi)
        nativeShellRunning = id >= 0 && useNativeShell
        Log.i(TAG, "Virtual DeX display id=$id (${w}x$h @ ${dpi}dpi, nativeShell=$useNativeShell)")

        if (id >= 0) {
            if (useNativeShell) {
                val launched = runCatching { helper?.launchDesktopHome(id, desktopHomeComponent(ctx)) == true }
                val ok = launched.getOrDefault(false)
                Diagnostics.record(Step.HOME_REQUEST, id, if (ok) 1 else 0)
                if (!ok) Reports.capture(Failure.DESKTOP_HOME, launched.exceptionOrNull())
            }
            val foundMouse = runCatching { helper?.startMouse(id, w, h, cursorListener) == true }.getOrDefault(false)
            initShellState(ctx)
            val repo = ShellStatusRepository(ctx, ::queryPreferredAudioOutput).also { statusRepo = it }
            overlayHost = DesktopOverlayHost(
                appCtx = ctx,
                displayId = id,
                stateFlow = shellState,
                callbacks = makeShellCallbacks(ctx),
                statusRepo = repo,
                showBars = prefs.showTaskbarOverlay,
                showCaptionOverlay = prefs.showWindowCaptionOverlay,
            ).also { it.start() }
            runCatching { helper?.setTaskListener(taskListener) }
            configureKeyboard(ctx)
            if (prefs.threeScreenMode) {
                setThreeScreenMode(ctx, true)
            }
            val modeTag = if (useNativeShell) "Native" else "DeX"
            _state.value = _state.value.copy(
                running = true,
                virtualDisplayId = id,
                deskDpi = dpi,
                physicalMouseFound = foundMouse,
                statusMessage = "${prefs.osPreset.displayName} $modeTag đang chạy (Display #$id • ${w}×${h} @ ${dpi}dpi)"
            )
        } else {
            _state.value = _state.value.copy(
                statusMessage = "Không thể tạo VirtualDisplay DeX (kiểm tra Shizuku)"
            )
        }
    }

    private fun actualDensity(ctx: Context, id: Int): Int? {
        val display = ctx.getSystemService(DisplayManager::class.java).getDisplay(id) ?: return null
        return ctx.createDisplayContext(display).resources.displayMetrics.densityDpi
    }

    fun setDesktopDensity(ctx: Context, choice: Int) {
        if (choice !in DesktopDensity.choices) return
        val prefs = DeskPrefs(ctx)
        prefs.dpi = choice
        val id = virtualDisplayId
        if (id < 0) return
        val target = DesktopDensity.resolve(choice, deskW, deskH)
        val previous = _state.value.deskDpi
        val maximized = _shellState.value.tasks.filter {
            it.visible && WindowSnapper.detectCurrentSnap(it.bounds, workArea()) == SnapLayout.MAXIMIZE
        }.map { it.taskId }
        val app = ctx.applicationContext
        windowExecutor.execute {
            if (id != virtualDisplayId) return@execute
            val accepted = runCatching { helper?.updateDensity(id, target) == true }.getOrDefault(false)
            main.post {
                fun verify(attempts: Int) {
                    if (id != virtualDisplayId || prefs.dpi != choice) return
                    val applied = actualDensity(app, id) ?: previous
                    if (accepted && applied != target && attempts > 0) {
                        main.postDelayed({ verify(attempts - 1) }, 150)
                        return
                    }
                    val message = if (applied == target) "DeX · ${deskW} × ${deskH} · $applied DPI"
                        else "Đang dùng $applied DPI. Mức $target DPI sẽ áp dụng khi mở lại DeX."
                    _state.value = _state.value.copy(deskDpi = applied, statusMessage = message)
                    if (previous != applied) {
                        pointer?.updateDensity(applied)
                        overlayHost?.onStateChanged(_shellState.value)
                        val b = WindowSnapper.computeBounds(SnapLayout.MAXIMIZE, workArea())
                        maximized.forEach { taskId ->
                            windowExecutor.execute {
                                if (id == virtualDisplayId && _shellState.value.tasks.any { it.taskId == taskId && it.visible }) {
                                    runCatching { helper?.moveFreeformTask(taskId, b.left, b.top, b.right, b.bottom) }
                                }
                            }
                        }
                    }
                }
                verify(10)
            }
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

    /**
     * Enables/disables true 3-Screen Mode on Galaxy Z Flip 5 using Android DeviceState 4 (CONCURRENT_INNER_DEFAULT),
     * keeping Inner Screen (display 0) + Cover Screen (display 1) + External DeX Monitor all active simultaneously.
     * Also attaches a lightweight shell watcher so hinge movement doesn't drop state 4.
     */
    fun setThreeScreenMode(ctx: Context, enabled: Boolean) {
        DeskPrefs(ctx).threeScreenMode = enabled
        _state.value = _state.value.copy(threeScreenEnabled = enabled, coverError = null)
        val stopWatch = "pkill -f '[f]lipdex-3screen-watch' 2>/dev/null || true"
        val startWatch = "nohup sh -c 'logcat -T 1 -v brief DeviceStateManagerService:D \"*:S\" | while read -r l; do " +
            "case \"\$l\" in *\"Committing state\"*\"identifier=0\"*|*\"Committing state\"*\"identifier=3\"*) cmd device_state state 4;; esac; done' " +
            "flipdex-3screen-watch >/dev/null 2>&1 &"
        val cmd = if (enabled) {
            "$stopWatch; $startWatch cmd device_state state 4"
        } else {
            "$stopWatch; cmd display power-reset $COVER_DISPLAY_ID; cmd device_state state reset"
        }
        runShellAsync(cmd) {
            main.postDelayed({
                refreshState(ctx)
                coverOverlay?.refresh()
            }, 500)
        }
    }

    /** A session power override leaves the three-screen preference and cover apps intact. */
    fun setCoverPower(ctx: Context, enabled: Boolean) {
        val id = virtualDisplayId
        val remote = helper ?: return
        val state = _state.value
        if (id < 0 || locked || state.coverBusy || !state.coverAvailable) return
        val app = ctx.applicationContext
        _state.value = state.copy(coverBusy = true, coverError = null)
        windowExecutor.execute {
            val ok = runCatching { remote.setCoverPower(id, enabled) }.getOrDefault(false)
            main.postDelayed({
                if (virtualDisplayId != id) return@postDelayed
                refreshState(app)
                val actual = _state.value
                coverOverlay?.refresh()
                _state.value = actual.copy(coverBusy = false, coverError = when {
                    actual.coverOn == enabled -> null
                    !ok -> "Không đổi được nguồn màn hình. Kiểm tra Shizuku."
                    enabled && !actual.threeScreenEnabled -> "Hãy bật chế độ 3 màn hình trong mục Màn hình."
                    else -> "Màn hình chưa đổi trạng thái. Hãy mở máy và thử lại."
                })
            }, if (enabled) 1200L else 650L)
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

    private fun resetDesktopWindows() {
        playSession?.stop()
        playSession = null
        overlayHost?.stop()
        overlayHost = null
        draggingTask = -1
        dragBounds = null
        pendingBoundsByTask.clear()
        lastClampedAtByTask.clear()
        minimizedForFullscreen.clear()
        fullscreenFallbackIds.clear()
        pointer?.windows = emptyList()
        synchronized(shellLock) {
            _shellState.value = _shellState.value.forNewDisplay()
        }
    }

    fun stop(manual: Boolean = true) {
        stopInternal(manual = manual, forceUnbind = false)
    }

    private fun stopInternal(manual: Boolean, forceUnbind: Boolean) {
        val sv = surfaceView
        if (sv == null) {
            if (forceUnbind) {
                recoveryCoordinator?.detachAndUnbind() ?: unbindHelperImmediate()
            }
            return
        }
        Diagnostics.record(if (manual) Step.STOP else Step.STOP_AUTO, monitorId, virtualDisplayId)
        if (manual) stoppedMonitor = monitorId
        pending.clear()
        val ctx = sv.context
        val appCtx = ctx.applicationContext
        val prefs = DeskPrefs(ctx)
        val shouldUnbind = forceUnbind || shouldUnbindWhenIdle(ctx)
        if (prefs.threeScreenMode) {
            runCatching { helper?.execShell("pkill -f '[f]lipdex-3screen-watch' 2>/dev/null; cmd device_state state reset") }
        }

        resetDesktopWindows()
        nativeShellRunning = false
        runCatching { helper?.setTaskListener(null) }
        runCatching { helper?.release() }
        runCatching { ctx.getSystemService(WindowManager::class.java).removeView(rootView ?: sv) }
        cursorView?.let { cv ->
            runCatching { cv.context.getSystemService(WindowManager::class.java).removeView(cv) }
        }

        rootView = null
        surfaceView = null
        windowDisplay = -1
        validSurface = false
        surfaceWidth = 0
        surfaceHeight = 0
        cursorView = null
        pointer = null
        virtualDisplayId = -1
        monitorId = -1
        locked = false

        ensureRecovery(appCtx).stopSession(unbindAfter = shouldUnbind)

        _state.value = _state.value.copy(
            running = false,
            virtualDisplayId = -1,
            physicalMouseFound = false,
            threeScreenActive = false,
            coverBusy = false,
            coverError = null,
            statusMessage = "Đã tắt FlipDeX",
            recovery = _recoveryState.value,
        )
        service?.let { refreshState(it) }
        if (manual && !prefs.keepService) (service as? DeskOverlayService)?.stopSelf()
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
            val f = line.split(' ').takeIf { it.size >= 8 } ?: return@mapNotNull null
            DeskWindow(
                task = f[0].toInt(),
                pkg = f[1],
                visible = f[2].toBoolean(),
                starting = f[3].toBoolean(),
                bounds = Rect(f[4].toInt(), f[5].toInt(), f[6].toInt(), f[7].toInt()),
                windowingMode = f.getOrNull(8)?.toIntOrNull() ?: 5,
                playConfirmation = f.getOrNull(9).toBoolean(),
            )
        }
    }

    internal fun openPlayHdmi(taskId: Int, failed: () -> Unit) {
        if (playSession != null) return
        val root = rootView ?: return failed()
        val monitor = root.display ?: return failed()
        val remote = helper ?: return failed()
        val task = windows().firstOrNull { it.visible } ?: return failed()
        if (locked || task.task != taskId || task.pkg != "com.android.vending") return failed()
        val session = PlayHdmiSession(root, virtualDisplayId, monitor, remote)
        playSession = session
        session.start(task) { shown ->
            if (playSession === session) {
                playSession = null
                if (!shown) failed()
                overlayHost?.triggerImmediateRefresh(force = true)
            }
        }
    }

    internal fun handlePlayConfirmation(taskId: Int, display: Int, moveToPhone: Boolean, failed: () -> Unit) {
        windowExecutor.execute {
            val current = windows().firstOrNull { it.visible }
            if (display != virtualDisplayId || locked || current?.task != taskId || !current.playConfirmation) return@execute
            val remote = helper ?: return@execute
            val ok = runCatching {
                if (moveToPhone) {
                    val dm = service?.getSystemService(DisplayManager::class.java) ?: return@runCatching false
                    val target = listOf(Display.DEFAULT_DISPLAY, COVER_DISPLAY_ID)
                        .firstOrNull { dm.getDisplay(it)?.state == Display.STATE_ON } ?: return@runCatching false
                    remote.showTask(taskId, target)
                } else {
                    remote.sendKeyEvent(KeyEvent.KEYCODE_BACK, 0)
                }
                android.os.SystemClock.sleep(500)
                windows().none { it.task == taskId && it.visible && it.playConfirmation }
            }.getOrDefault(false)
            main.post {
                if (!ok && display == virtualDisplayId && !locked) failed()
                overlayHost?.triggerImmediateRefresh(force = true)
            }
        }
    }

    fun showTask(taskId: Int) {
        if (virtualDisplayId >= 0) runCatching { helper?.showTask(taskId, virtualDisplayId) }
    }

    fun closeTask(taskId: Int) {
        if (virtualDisplayId < 0) return
        runCatching { helper?.closeTask(taskId) }
        overlayHost?.triggerImmediateRefresh(force = true)
    }

    fun launchApp(ctx: Context, packageName: String) {
        if (virtualDisplayId >= 0) {
            launchAppOnDisplay(ctx, packageName, virtualDisplayId, freeform = true)
        }
    }

    fun resetInnerDpi(ctx: Context? = null) {
        val appCtx = (ctx ?: service)?.applicationContext
        val coord = appCtx?.let { ensureRecovery(it) } ?: recoveryCoordinator ?: return
        val alive = helper?.takeIf { it.asBinder().isBinderAlive }
        if (alive != null || !ShizukuShell.allowed()) {
            coord.resetInnerDpi()
        } else {
            withHelper { coord.resetInnerDpi() }
        }
    }

    fun launchAppOnDisplay(ctx: Context, packageName: String, targetDisplayId: Int, freeform: Boolean = false) {
        val component = ctx.packageManager.getLaunchIntentForPackage(packageName)?.component?.flattenToShortString().orEmpty()
        withHelper {
            Thread {
                runCatching { helper?.launchOnDisplay(packageName, component, targetDisplayId, freeform) }
            }.start()
        }
    }

    fun openEasyEda(chrome: Boolean) {
        val browser = if (chrome) "com.android.chrome" else "com.sec.android.app.sbrowser"
        val id = virtualDisplayId
        if (id < 0) return
        runShellAsync("am start --display $id --windowingMode 5 -a android.intent.action.VIEW " +
            "-d https://pro.easyeda.com/editor -p $browser") { result ->
            if (result.contains("Error", ignoreCase = true)) main.post {
                service?.let { android.widget.Toast.makeText(it, "Không mở được EasyEDA Pro",
                    android.widget.Toast.LENGTH_SHORT).show() }
            }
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

    private fun disconnectHelper() {
        val coord = recoveryCoordinator
        if (coord != null) {
            coord.detachAndUnbind()
        } else {
            unbindHelperImmediate()
        }
    }

    private fun unbindHelperImmediate() {
        val bound = helper != null || pending.isNotEmpty()
        pending.clear()
        pendingBindFailures.clear()
        if (bound) runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
        helper = null
    }

    internal fun coverHelper(): IDesk? {
        helper?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        helper = null
        if (pending.isEmpty() && ShizukuShell.allowed()) withHelper {}
        return helper
    }

    internal fun openCoverClock() {
        runShellAsync("am start --display $COVER_DISPLAY_ID -n dev.flipdex/.ui.CoverClockActivity")
    }

    internal fun openCoverPage(page: CoverPage) {
        val context = service ?: return
        val action = page.intent(context).action ?: return
        runShellAsync("am start --display $COVER_DISPLAY_ID -a $action -n dev.flipdex/.ui.CoverLauncherActivity")
    }

    fun setCoverMode(ctx: Context, mode: CoverMode) {
        val prefs = DeskPrefs(ctx)
        prefs.coverMode = mode
        (service as? DeskOverlayService)?.showConnection(findExternalMonitor(ctx) != null)
        if (mode == CoverMode.OFF && !isRunning) disconnectHelper()
        coverOverlay?.stop()
        coverOverlay?.refresh()
        if (service == null && mode != CoverMode.OFF && android.provider.Settings.canDrawOverlays(ctx)) {
            DeskOverlayService.launch(ctx, manual = false)
        } else if (!isRunning && !prefs.keepService) {
            (service as? DeskOverlayService)?.stopSelf()
        }
    }

    // =========================================================================
    // macOS & Windows 11 Desktop Shell + Window Management Engine
    // =========================================================================

    fun initShellState(ctx: Context) {
        val prefs = DeskPrefs(ctx)
        val pins = prefs.pinnedPackages.ifEmpty {
            AndroidAppCatalog.defaultPinnedPackages(ctx).also { prefs.pinnedPackages = it }
        }
        val repo = statusRepo ?: ShellStatusRepository(ctx, ::queryPreferredAudioOutput).also { statusRepo = it }
        dispatchShell(ShellAction.SetOsPreset(prefs.osPreset))
        dispatchShell(ShellAction.SetHotCornersEnabled(prefs.hotCornersEnabled))
        dispatchShell(ShellAction.SetPinnedPackages(pins))
        dispatchShell(ShellAction.UpdateStatus(repo.snapshot()))
    }

    private fun dispatchShell(action: ShellAction): dev.flipdex.desktop.core.ShellReduceResult {
        val result = synchronized(shellLock) {
            val r = DesktopShellReducer.reduce(_shellState.value, action)
            _shellState.value = r.state
            r
        }
        if (action !is ShellAction.PointerMoved) overlayHost?.onStateChanged(result.state)
        return result
    }

    fun configureKeyboard(ctx: Context) {
        val prefs = DeskPrefs(ctx)
        runCatching { helper?.configureKeyboard(service is DeskOverlayService && prefs.routeKeyboard, prefs.osPreset.id) }
    }

    fun setOsPreset(ctx: Context, preset: DesktopOsPreset) {
        val prefs = DeskPrefs(ctx)
        prefs.osPreset = preset
        configureKeyboard(ctx)
        dispatchShell(ShellAction.SetOsPreset(preset))
        if (isRunning) {
            val modeTag = if (nativeShellRunning) "Native" else "DeX"
            _state.value = _state.value.copy(
                statusMessage = "${preset.displayName} $modeTag đang chạy (Display #$virtualDisplayId • ${deskW}×${deskH})"
            )
        }
    }

    fun setShowWindowCaptionOverlay(ctx: Context, enabled: Boolean) {
        DeskPrefs(ctx).showWindowCaptionOverlay = enabled
        overlayHost?.setShowCaptionOverlay(enabled)
    }

    fun focusVirtualDisplay() {
        val id = virtualDisplayId
        if (id >= 0) {
            windowExecutor.execute { runCatching { helper?.focusDisplay(id) } }
        }
    }

    private fun queryPreferredAudioOutput(): Pair<Int, String>? {
        val raw = runCatching { helper?.getPreferredMediaAudioOutput() }.getOrNull().orEmpty()
        val sep = raw.indexOf('|')
        if (sep <= 0) return null
        val type = raw.substring(0, sep).toIntOrNull() ?: return null
        val addr = raw.substring(sep + 1)
        return type to addr
    }

    fun selectAudioOutput(device: AudioOutputDevice) {
        windowExecutor.execute {
            runCatching { helper?.setMediaAudioOutput(device.type, device.address) }
            statusRepo?.let { repo ->
                updateShellStatus(repo.snapshot())
            }
        }
    }

    fun toggleWifi() {
        val currentOn = _shellState.value.status.wifiConnected
        val targetOn = !currentOn
        updateShellStatus(_shellState.value.status.copy(wifiConnected = targetOn, wifiName = if (targetOn) "Wi-Fi" else "Đã tắt"))
        windowExecutor.execute {
            runCatching { helper?.execShell(if (targetOn) "svc wifi enable" else "svc wifi disable") }
            runCatching { Thread.sleep(450) }
            statusRepo?.let { updateShellStatus(it.snapshot()) }
        }
    }

    fun toggleBluetooth() {
        val currentOn = _shellState.value.status.bluetoothOn
        val targetOn = !currentOn
        updateShellStatus(_shellState.value.status.copy(bluetoothOn = targetOn))
        windowExecutor.execute {
            runCatching { helper?.execShell(if (targetOn) "svc bluetooth enable" else "svc bluetooth disable") }
            runCatching { Thread.sleep(450) }
            statusRepo?.let { updateShellStatus(it.snapshot()) }
        }
    }

    fun openSettingsOnDesk(action: String, fallback: () -> Unit) {
        closePanels()
        val id = virtualDisplayId
        if (id < 0) {
            fallback()
            return
        }
        windowExecutor.execute {
            val out = runCatching {
                helper?.execShell("am start --display $id --windowingMode 5 -f 0x10000000 -a '$action'")
            }.getOrNull().orEmpty()
            if (out.isBlank() || out.startsWith("ERR:") || out.contains("Error", ignoreCase = true)) {
                main.post { fallback() }
            } else {
                runCatching { helper?.focusDisplay(id) }
            }
        }
    }

    fun syncShellTasks(ctx: Context, windows: List<DeskWindow>) {
        val activeIds = windows.map { it.task }.toSet()
        fullscreenFallbackIds.retainAll(activeIds)
        val items = windows.mapIndexed { idx, w ->
            val bounds = RectPx(w.bounds.left, w.bounds.top, w.bounds.right, w.bounds.bottom)
            val isFullscreen = isDesktopFullscreen(
                w.windowingMode, bounds, deskW, deskH, w.task in fullscreenFallbackIds
            )
            if (w.windowingMode == WINDOWING_MODE_FULLSCREEN) fullscreenFallbackIds.remove(w.task)
            DesktopTaskItem(
                taskId = w.task,
                pkg = w.pkg,
                label = AndroidAppCatalog.labelFor(ctx, w.pkg),
                visible = w.visible,
                minimized = !w.visible,
                starting = w.starting,
                focused = idx == 0 && w.visible,
                fullscreen = isFullscreen,
                bounds = bounds,
            )
        }
        items.forEach { pendingBoundsByTask.remove(it.taskId, it.bounds) }
        dispatchShell(ShellAction.TasksUpdated(items))
        if (!locked && minimizedForFullscreen.isNotEmpty()) {
            val display = virtualDisplayId
            minimizedForFullscreen.forEach { (owner, siblings) ->
                val task = items.firstOrNull { it.taskId == owner }
                if (task?.fullscreen != true && minimizedForFullscreen.remove(owner, siblings)) {
                    windowExecutor.execute {
                        if (display < 0 || virtualDisplayId != display) return@execute
                        // Restore the previous stacking order, leaving the exiting app in front.
                        val hidden = windows().filter { !it.visible }.map { it.task }.toSet()
                        val restore = siblings.asReversed().filter { it in hidden }
                        restore.forEach { id -> runCatching { helper?.showTask(id, display) } }
                        if (restore.isNotEmpty() && task?.visible == true) {
                            runCatching { helper?.showTask(owner, display) }
                        }
                    }
                }
            }
        }

        // Enforce work area: keep visible freeform windows strictly above the taskbar/dock & below macOS menu bar
        // Never clamp true fullscreen apps (e.g., video playback, games, windowingMode=1)
        if (_shellState.value.osPreset != DesktopOsPreset.DEFAULT && virtualDisplayId >= 0) {
            val wa = workArea()
            val now = android.os.SystemClock.uptimeMillis()
            items.filter { it.visible && !it.minimized && !it.fullscreen && !it.bounds.isEmpty && !isDragging(it.taskId) }.forEach { task ->
                val clamped = WindowSnapper.clampWindowIfIntruding(task.bounds, wa)
                if (clamped != null) {
                    val last = lastClampedAtByTask[task.taskId] ?: 0L
                    if (now - last > 1200L) {
                        lastClampedAtByTask[task.taskId] = now
                        resizeTask(task.taskId, clamped)
                    }
                }
            }
        }
    }

    fun updateShellStatus(status: SystemStatusSnapshot) {
        dispatchShell(ShellAction.UpdateStatus(status))
    }

    fun togglePanel(panel: ShellPanel) {
        dispatchShell(ShellAction.TogglePanel(panel))
    }

    fun closePanels() {
        dispatchShell(ShellAction.ClosePanels)
    }

    fun openOverview() {
        val panel = if (_shellState.value.osPreset == DesktopOsPreset.MACOS) {
            ShellPanel.MISSION_CONTROL
        } else {
            ShellPanel.TASK_VIEW
        }
        dispatchShell(ShellAction.TogglePanel(panel))
    }

    fun openSearchOrStart() {
        val panel = if (_shellState.value.osPreset == DesktopOsPreset.MACOS) {
            ShellPanel.SPOTLIGHT
        } else {
            ShellPanel.START_MENU
        }
        dispatchShell(ShellAction.TogglePanel(panel))
    }

    fun workArea(): RectPx {
        val densityScale = (_state.value.deskDpi.coerceAtLeast(120) / 160f)
        val insets = if (_shellState.value.osPreset == DesktopOsPreset.MACOS) {
            WorkAreaInsets(
                top = (26 * densityScale).toInt(),
                bottom = (50 * densityScale).toInt(),
            )
        } else {
            WorkAreaInsets(
                top = 0,
                bottom = (42 * densityScale).toInt(),
            )
        }
        return WindowSnapper.computeWorkArea(deskW, deskH, insets)
    }

    /**
     * Called automatically by DeskAccessibilityService when a physical USB/Bluetooth mouse or keyboard
     * is connected. Immediately focuses the DeX VirtualDisplay and binds the physical mouse.
     */
    fun onExternalInputConnected(deviceName: String, hasMouse: Boolean, hasKeyboard: Boolean) {
        val id = virtualDisplayId
        if (!isRunning || id < 0) return
        Log.i(TAG, "External input connected: '$deviceName' (mouse=$hasMouse, keyboard=$hasKeyboard) -> routing to DeX #$id")
        windowExecutor.execute {
            runCatching { helper?.focusDisplay(id) }
            if (hasMouse) {
                val found = runCatching {
                    helper?.refreshMice() == true
                }.getOrDefault(false)
                main.post {
                    _state.value = _state.value.copy(
                        physicalMouseFound = found || _state.value.physicalMouseFound,
                        statusMessage = "Đã tự động chuyển $deviceName sang DeX (Display #$id)",
                    )
                }
            } else if (hasKeyboard && (service is AccessibilityService || service?.let { DeskPrefs(it).routeKeyboard } == true)) {
                main.post {
                    _state.value = _state.value.copy(
                        statusMessage = "Đã tự động chuyển bàn phím $deviceName sang DeX (Display #$id)",
                    )
                }
            }
        }
    }

    @Volatile private var draggingTask = -1
    private var dragBounds: RectPx? = null
    private var dragInFlight = false

    fun isDragging(taskId: Int) = draggingTask == taskId

    // Keep only the latest position while a Binder call is in flight. Reopening the
    // task from Recents on every move would steal focus and cancel the pointer stream.
    fun moveDrag(taskId: Int, bounds: RectPx, preview: RectPx?) {
        if (!isRunning || locked) return
        draggingTask = taskId
        overlayHost?.showSnapPreview(preview)
        overlayHost?.moveCaption(taskId, bounds)
        dragBounds = bounds
        pumpDrag()
    }

    private fun pumpDrag() {
        if (dragInFlight) return
        val b = dragBounds ?: return
        val id = draggingTask
        val display = virtualDisplayId
        dragBounds = null
        dragInFlight = true
        windowExecutor.execute {
            if (display >= 0 && virtualDisplayId == display && draggingTask == id) {
                runCatching { helper?.moveFreeformTask(id, b.left, b.top, b.right, b.bottom) }
                    .onFailure { Log.w(TAG, "Moving window $id failed", it) }
            }
            main.postDelayed({
                dragInFlight = false
                pumpDrag()
            }, 16L)
        }
    }

    fun finishDrag(taskId: Int, bounds: RectPx, snap: SnapLayout?) {
        if (draggingTask != -1 && draggingTask != taskId) return
        dragBounds = null
        draggingTask = -1
        overlayHost?.showSnapPreview(null)
        if (!isRunning || locked || _shellState.value.focusedTask?.taskId != taskId) return
        val target = if (snap == null) bounds else {
            dispatchShell(ShellAction.RememberRestoreBounds(taskId, bounds))
            WindowSnapper.computeBounds(snap, workArea())
        }
        overlayHost?.moveCaption(taskId, target)
        resizeTask(taskId, target)
    }

    fun resizeTask(taskId: Int, bounds: RectPx) {
        if (virtualDisplayId < 0 || taskId < 0 || bounds.isEmpty) return
        pendingBoundsByTask[taskId] = bounds
        val targetDisplay = virtualDisplayId
        windowExecutor.execute {
            runCatching {
                if (targetDisplay == virtualDisplayId) {
                    helper?.resizeTask(taskId, bounds.left, bounds.top, bounds.right, bounds.bottom)
                }
            }
        }
    }

    fun snapTask(taskId: Int, layout: SnapLayout) {
        val task = _shellState.value.tasks.firstOrNull { it.taskId == taskId }
        val currentBounds = pendingBoundsByTask[taskId] ?: task?.bounds
        val wa = workArea()
        if (task?.fullscreen != true && currentBounds != null && !currentBounds.isEmpty && WindowSnapper.detectCurrentSnap(currentBounds, wa) == null) {
            dispatchShell(ShellAction.RememberRestoreBounds(taskId, currentBounds))
        }
        val target = WindowSnapper.computeBounds(layout, wa, currentBounds = currentBounds)
        resizeTask(taskId, target)
    }

    fun snapFocused(layout: SnapLayout) {
        val focused = _shellState.value.focusedTask ?: return
        snapTask(focused.taskId, layout)
    }

    fun handleWinArrow(direction: ArrowDirection) {
        val focused = _shellState.value.focusedTask ?: return
        val currentBounds = pendingBoundsByTask[focused.taskId] ?: focused.bounds
        val wa = workArea()
        val restore = _shellState.value.restoreBoundsByTask[focused.taskId]
        if (!focused.fullscreen && !currentBounds.isEmpty && WindowSnapper.detectCurrentSnap(currentBounds, wa) == null) {
            dispatchShell(ShellAction.RememberRestoreBounds(focused.taskId, currentBounds))
        }
        when (val res = WindowSnapper.nextForWinArrow(direction, currentBounds, wa, restore)) {
            is WinArrowResult.Snap -> resizeTask(focused.taskId, res.bounds)
            is WinArrowResult.Restore -> resizeTask(focused.taskId, res.bounds)
            WinArrowResult.Minimize -> minimizeTask(focused.taskId)
        }
    }

    fun tileAllWindows() {
        val visible = _shellState.value.tasks.filter { !it.minimized }
        if (visible.isEmpty()) return
        val rects = WindowSnapper.computeTileAll(visible.size, workArea())
        val targetDisplay = virtualDisplayId
        visible.forEachIndexed { idx, t -> pendingBoundsByTask[t.taskId] = rects[idx] }
        windowExecutor.execute {
            visible.forEachIndexed { idx, t ->
                val r = rects[idx]
                runCatching {
                    helper?.resizeTask(t.taskId, r.left, r.top, r.right, r.bottom)
                    helper?.showTask(t.taskId, targetDisplay)
                }
            }
        }
    }

    fun cascadeAllWindows() {
        val visible = _shellState.value.tasks.filter { !it.minimized }
        if (visible.isEmpty()) return
        val wa = workArea()
        val targetDisplay = virtualDisplayId
        val rects = visible.indices.map { idx -> WindowSnapper.computeBounds(SnapLayout.CASCADE, wa, cascadeIndex = idx) }
        visible.forEachIndexed { idx, t -> pendingBoundsByTask[t.taskId] = rects[idx] }
        windowExecutor.execute {
            visible.forEachIndexed { idx, t ->
                val r = rects[idx]
                runCatching {
                    helper?.resizeTask(t.taskId, r.left, r.top, r.right, r.bottom)
                    helper?.showTask(t.taskId, targetDisplay)
                }
            }
        }
    }

    fun minimizeTask(taskId: Int) {
        if (virtualDisplayId < 0 || taskId < 0) return
        val targetDisplay = virtualDisplayId
        windowExecutor.execute {
            val ok = runCatching { helper?.minimizeTask(taskId, targetDisplay) }.getOrNull()
            if (ok != true) main.post {
                service?.let {
                    android.widget.Toast.makeText(it, "Thiết bị không hỗ trợ thu nhỏ riêng cửa sổ này",
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun minimizeFocusedWindow() {
        val focused = _shellState.value.focusedTask ?: return
        minimizeTask(focused.taskId)
    }

    fun closeFocusedWindow() {
        val focused = _shellState.value.focusedTask ?: return
        closeTask(focused.taskId)
    }

    fun toggleShowDesktop() {
        val wasActive = _shellState.value.showDesktopActive
        val savedIds = _shellState.value.showDesktopSavedTaskIds
        val visibleNow = _shellState.value.tasks.filter { it.visible && !it.minimized }.map { it.taskId }
        val targetDisplay = virtualDisplayId
        dispatchShell(ShellAction.ToggleShowDesktop)
        if (targetDisplay < 0) return
        windowExecutor.execute {
            if (!wasActive) {
                visibleNow.forEach { id -> runCatching { helper?.minimizeTask(id, targetDisplay) } }
                if (nativeShellRunning) {
                    val comp = service?.let { desktopHomeComponent(it) }
                    if (comp != null) {
                        runCatching { helper?.launchDesktopHome(targetDisplay, comp) }
                    }
                } else {
                    runCatching {
                        helper?.execShell("am start --display $targetDisplay -a android.intent.action.MAIN -c android.intent.category.HOME")
                    }
                }
            } else {
                savedIds.forEach { id -> runCatching { helper?.showTask(id, targetDisplay) } }
            }
        }
    }

    fun toggleMaximizeTask(taskId: Int) {
        val task = _shellState.value.tasks.firstOrNull { it.taskId == taskId } ?: return
        if (task.fullscreen) {
            toggleFullscreenTask(taskId)
            return
        }
        val currentBounds = pendingBoundsByTask[taskId] ?: task.bounds
        val wa = workArea()
        val isMax = WindowSnapper.detectCurrentSnap(currentBounds, wa) == SnapLayout.MAXIMIZE
        if (isMax) {
            resizeTask(taskId, _shellState.value.restoreWindowBounds(taskId, wa))
        } else {
            if (!currentBounds.isEmpty) {
                dispatchShell(ShellAction.RememberRestoreBounds(taskId, currentBounds))
            }
            snapTask(taskId, SnapLayout.MAXIMIZE)
        }
    }

    fun toggleFullscreenTask(taskId: Int) {
        val task = _shellState.value.tasks.firstOrNull { it.taskId == taskId } ?: return
        val wa = workArea()
        if (task.fullscreen) {
            fullscreenFallbackIds.remove(taskId)
            val restore = _shellState.value.beforeFullscreenByTask[taskId]
                ?: WindowSnapper.computeBounds(SnapLayout.CENTER, wa)
            overlayHost?.setFullscreenPeek(false)
            overlayHost?.triggerImmediateRefresh(force = true)
            resizeTask(taskId, restore)
            windowExecutor.execute {
                runCatching { Thread.sleep(120) }
                overlayHost?.triggerImmediateRefresh(force = true)
            }
        } else {
            val currentBounds = pendingBoundsByTask[taskId] ?: task.bounds
            if (!currentBounds.isEmpty) {
                dispatchShell(ShellAction.RememberBeforeFullscreen(taskId, currentBounds))
            }
            val targetDisplay = virtualDisplayId
            pendingBoundsByTask.remove(taskId)
            overlayHost?.setFullscreenPeek(false)
            overlayHost?.triggerImmediateRefresh(force = true)
            windowExecutor.execute {
                if (targetDisplay < 0 || targetDisplay != virtualDisplayId) return@execute
                val ok = runCatching {
                    helper?.setTaskWindowingMode(taskId, WINDOWING_MODE_FULLSCREEN) == true
                }.getOrDefault(false)
                if (ok) {
                    // Samsung keeps freeform tasks above even a focused fullscreen app.
                    // Only restore windows we actually minimized for this transition.
                    val current = windows()
                    if (current.any { it.task == taskId && it.windowingMode == WINDOWING_MODE_FULLSCREEN }) {
                        val hidden = current.filter { it.visible && it.windowingMode == 5 && it.task != taskId }
                            .map { it.task }.filter { id ->
                                runCatching { helper?.minimizeTask(id, targetDisplay) == true }.getOrDefault(false)
                            }
                        if (hidden.isNotEmpty()) minimizedForFullscreen[taskId] = hidden
                    }
                } else if (deskW > 0 && deskH > 0) {
                    fullscreenFallbackIds.add(taskId)
                    val moved = runCatching {
                        helper?.moveFreeformTask(taskId, 0, 0, deskW, deskH) == true
                    }.getOrDefault(false)
                    if (!moved) fullscreenFallbackIds.remove(taskId)
                }
                runCatching { Thread.sleep(120) }
                overlayHost?.triggerImmediateRefresh(force = true)
            }
        }
    }

    fun toggleFullscreenFocusedWindow() {
        val focused = _shellState.value.focusedTask ?: return
        toggleFullscreenTask(focused.taskId)
    }

    fun launchNewWindow(ctx: Context, packageName: String) {
        if (virtualDisplayId < 0) return
        val targetDisplay = virtualDisplayId
        val component = ctx.packageManager.getLaunchIntentForPackage(packageName)?.component?.flattenToShortString().orEmpty()
        windowExecutor.execute {
            val cmd = if (component.isNotBlank()) {
                val safeComp = component.replace("'", "'\\''")
                // 0x18080000 = FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_MULTIPLE_TASK | FLAG_ACTIVITY_LAUNCH_ADJACENT
                "am start --display $targetDisplay --windowingMode 5 -f 0x18080000 '$safeComp'"
            } else {
                val safePkg = packageName.replace("'", "'\\''")
                "COMP=\$(cmd package resolve-activity --brief -c android.intent.category.LAUNCHER '$safePkg' | tail -1); am start --display $targetDisplay --windowingMode 5 -f 0x18080000 \"\$COMP\""
            }
            runCatching { helper?.execShell(cmd) }
        }
    }

    fun selectOverviewIndex(index: Int) {
        dispatchShell(ShellAction.SelectOverviewIndex(index))
    }

    fun confirmOverviewSelection() {
        val res = dispatchShell(ShellAction.CommitOverviewSelection)
        val taskId = res.committedOverviewTaskId ?: return
        val targetDisplay = virtualDisplayId
        if (targetDisplay < 0) return
        windowExecutor.execute {
            runCatching {
                helper?.showTask(taskId, targetDisplay)
                helper?.focusDisplay(targetDisplay)
            }
        }
    }

    fun openAppContextMenu(pkg: String, taskId: Int?) {
        dispatchShell(ShellAction.OpenAppContextMenu(pkg, taskId))
    }

    /**
     * In Task View / Mission Control: 3-finger swipe moves the selection highlight sequentially.
     * On desktop: cycles sequentially through all running windows (1 -> 2 -> 3 -> 1).
     */
    fun switchWindow(reverse: Boolean = false) {
        val panel = _shellState.value.activePanel
        if (panel == ShellPanel.MISSION_CONTROL || panel == ShellPanel.TASK_VIEW) {
            dispatchShell(ShellAction.MoveOverviewSelection(reverse))
            return
        }
        val targetDisplay = virtualDisplayId
        if (targetDisplay < 0) return
        val target = _shellState.value.nextSequentialTask(reverse) ?: return
        Log.i(TAG, "switchWindow(reverse=$reverse) -> task=${target.taskId} (${target.pkg})")
        dispatchShell(ShellAction.TaskFocused(target.taskId))
        windowExecutor.execute {
            runCatching {
                helper?.showTask(target.taskId, targetDisplay)
                helper?.focusDisplay(targetDisplay)
            }
        }
    }

    fun cycleAltTab(reverse: Boolean = false) {
        dispatchShell(ShellAction.StartOrCycleAltTab(reverse))
    }

    fun commitAltTab() {
        val res = dispatchShell(ShellAction.CommitAltTab)
        res.committedAltTabTaskId?.let { showTask(it) }
    }

    fun cancelAltTab() {
        dispatchShell(ShellAction.CancelAltTab)
    }

    fun onHardwareKeyEvent(event: KeyEvent): Boolean {
        if (!isRunning || locked) return false
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val isUp = event.action == KeyEvent.ACTION_UP
        if (!isDown && !isUp) return false
        // If user types on a physical external keyboard while DeX is active, ensure DeX display is focused
        val dev = event.device
        val isExternalKeyboard = dev != null && !dev.isVirtual && dev.isExternal &&
            (dev.sources and android.view.InputDevice.SOURCE_KEYBOARD) == android.view.InputDevice.SOURCE_KEYBOARD
        if (isDown && isExternalKeyboard) {
            focusDesk()
        }
        // Scope interception to external/virtual DeX displays when displayId is populated
        val evDisplayId = runCatching {
            KeyEvent::class.java.getMethod("getDisplayId").invoke(event) as Int
        }.getOrDefault(-1)
        if (!isExternalKeyboard && evDisplayId >= 0 && evDisplayId != virtualDisplayId && evDisplayId != monitorId) {
            return false
        }
        val isMetaKey = event.keyCode == KeyEvent.KEYCODE_META_LEFT || event.keyCode == KeyEvent.KEYCODE_META_RIGHT
        if (isMetaKey) {
            if (isDown) {
                if (event.repeatCount == 0 && !event.isCtrlPressed && !event.isAltPressed && !event.isShiftPressed) {
                    metaSoloPending = true
                }
                // Let Switcher commit/cancel still see release, and don't swallow combos
                return false
            } else if (isUp && metaSoloPending) {
                metaSoloPending = false
                if (_shellState.value.activePanel != ShellPanel.ALT_TAB_HUD) {
                    openSearchOrStart()
                    return true
                }
            }
        } else if (isDown) {
            metaSoloPending = false
        }
        val chord = KeyChord(
            keyCode = event.keyCode,
            isDown = isDown,
            ctrl = event.isCtrlPressed,
            alt = event.isAltPressed,
            shift = event.isShiftPressed,
            meta = event.isMetaPressed,
        )
        val cmd = ShortcutRouter.route(
            chord = chord,
            preset = _shellState.value.osPreset,
            switcherActive = _shellState.value.activePanel == ShellPanel.ALT_TAB_HUD,
        )
        if (cmd != null) {
            if (isDown) consumedHardwareKeys.add(event.keyCode)
            executeShortcutCommand(cmd)
            return true
        }
        if (isUp && consumedHardwareKeys.remove(event.keyCode)) {
            return true
        }
        return false
    }

    fun executeShortcutCommand(cmd: ShortcutCommand) {
        when (cmd) {
            ShortcutCommand.ToggleSpotlight -> dispatchShell(ShellAction.TogglePanel(ShellPanel.SPOTLIGHT))
            ShortcutCommand.ToggleStartMenu -> dispatchShell(ShellAction.TogglePanel(ShellPanel.START_MENU))
            ShortcutCommand.ToggleMissionControl -> dispatchShell(ShellAction.TogglePanel(ShellPanel.MISSION_CONTROL))
            ShortcutCommand.ToggleTaskView -> dispatchShell(ShellAction.TogglePanel(ShellPanel.TASK_VIEW))
            ShortcutCommand.ToggleShowDesktop -> toggleShowDesktop()
            ShortcutCommand.ToggleQuickSettings -> dispatchShell(ShellAction.TogglePanel(ShellPanel.QUICK_SETTINGS))
            ShortcutCommand.ToggleSnapLayouts -> dispatchShell(ShellAction.TogglePanel(ShellPanel.SNAP_LAYOUTS))
            is ShortcutCommand.WinArrow -> handleWinArrow(cmd.direction)
            is ShortcutCommand.CycleSwitcher -> cycleAltTab(cmd.reverse)
            ShortcutCommand.CommitSwitcher -> commitAltTab()
            ShortcutCommand.CancelSwitcher -> cancelAltTab()
            ShortcutCommand.CloseFocusedWindow -> closeFocusedWindow()
            ShortcutCommand.MinimizeFocusedWindow -> minimizeFocusedWindow()
            ShortcutCommand.ToggleFullscreenFocusedWindow -> toggleFullscreenFocusedWindow()
        }
    }

    private fun handleHotCorner(action: HotCornerAction) {
        when (action) {
            HotCornerAction.NONE -> Unit
            HotCornerAction.MISSION_CONTROL -> openOverview()
            HotCornerAction.SHOW_DESKTOP -> toggleShowDesktop()
            HotCornerAction.SPOTLIGHT -> openSearchOrStart()
            HotCornerAction.QUICK_SETTINGS -> togglePanel(ShellPanel.QUICK_SETTINGS)
            HotCornerAction.SNAP_LAYOUTS -> togglePanel(ShellPanel.SNAP_LAYOUTS)
        }
    }

    fun executeShellCommand(ctx: Context, commandId: String) {
        when (commandId) {
            "mode_macos" -> setOsPreset(ctx, DesktopOsPreset.MACOS)
            "mode_win11" -> setOsPreset(ctx, DesktopOsPreset.WINDOWS_11)
            "snap_left" -> snapFocused(SnapLayout.LEFT)
            "snap_right" -> snapFocused(SnapLayout.RIGHT)
            "snap_max" -> snapFocused(SnapLayout.MAXIMIZE)
            "snap_center" -> snapFocused(SnapLayout.CENTER)
            "tile_all" -> tileAllWindows()
            "cascade_all" -> cascadeAllWindows()
            "show_desktop" -> toggleShowDesktop()
            "mission_control" -> openOverview()
            "snap_layouts" -> togglePanel(ShellPanel.SNAP_LAYOUTS)
            "quick_settings" -> togglePanel(ShellPanel.QUICK_SETTINGS)
        }
    }

    private fun makeShellCallbacks(ctx: Context): DesktopShellCallbacks {
        val prefs = DeskPrefs(ctx)
        val repo = statusRepo ?: ShellStatusRepository(ctx, ::queryPreferredAudioOutput).also { statusRepo = it }
        return object : DesktopShellCallbacks {
            override fun onSwitchOsPreset(preset: DesktopOsPreset) = setOsPreset(ctx, preset)
            override fun onTogglePanel(panel: ShellPanel) = togglePanel(panel)
            override fun onClosePanels() = closePanels()
            override fun onSearchQueryChange(query: String) { dispatchShell(ShellAction.UpdateSearchQuery(query)) }
            override fun onLaunchApp(pkg: String) = launchApp(ctx, pkg)
            override fun onLaunchNewWindow(pkg: String) = launchNewWindow(ctx, pkg)
            override fun onShowTask(taskId: Int) {
                dispatchShell(ShellAction.TaskFocused(taskId))
                showTask(taskId)
            }
            override fun onMinimizeTask(taskId: Int) = minimizeTask(taskId)
            override fun onToggleMaximizeTask(taskId: Int) = toggleMaximizeTask(taskId)
            override fun onToggleFullscreenTask(taskId: Int) = toggleFullscreenTask(taskId)
            override fun onCloseTask(taskId: Int) = closeTask(taskId)
            override fun onSelectOverviewIndex(index: Int) = selectOverviewIndex(index)
            override fun onConfirmOverviewSelection() = confirmOverviewSelection()
            override fun onOpenAppContextMenu(pkg: String, taskId: Int?) = openAppContextMenu(pkg, taskId)
            override fun onSnapTask(taskId: Int, layout: SnapLayout) = snapTask(taskId, layout)
            override fun onSnapFocused(layout: SnapLayout) = snapFocused(layout)
            override fun onTileAllWindows() = tileAllWindows()
            override fun onCascadeAllWindows() = cascadeAllWindows()
            override fun onToggleShowDesktop() = toggleShowDesktop()
            override fun onReorderPin(pkg: String, index: Int) {
                val pins = _shellState.value.pinnedPackages.toMutableList()
                if (index !in pins.indices || !pins.remove(pkg)) return
                pins.add(index, pkg)
                prefs.pinnedPackages = pins
                dispatchShell(ShellAction.SetPinnedPackages(pins))
            }
            override fun onTogglePin(pkg: String) {
                val res = dispatchShell(ShellAction.TogglePin(pkg))
                prefs.pinnedPackages = res.state.pinnedPackages
            }
            override fun onExecuteCommand(commandId: String) = executeShellCommand(ctx, commandId)
            override fun onVolumeChange(percent: Int) {
                repo.setVolumePercent(percent)
                updateShellStatus(repo.snapshot())
            }
            override fun onToggleMute() {
                repo.toggleMute()
                updateShellStatus(repo.snapshot())
            }
            override fun onSelectAudioOutput(device: AudioOutputDevice) = selectAudioOutput(device)
            override fun onToggleWifi() = toggleWifi()
            override fun onToggleBluetooth() = toggleBluetooth()
            override fun onOpenWifiSettings() = openSettingsOnDesk(android.provider.Settings.ACTION_WIFI_SETTINGS) {
                repo.openWifiSettings()
            }
            override fun onOpenBluetoothSettings() = openSettingsOnDesk(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS) {
                repo.openBluetoothSettings()
            }
            override fun onToggleNaturalScroll(enabled: Boolean) { prefs.naturalScroll = enabled }
            override fun onToggleHotCorners(enabled: Boolean) {
                prefs.hotCornersEnabled = enabled
                dispatchShell(ShellAction.SetHotCornersEnabled(enabled))
            }
            override fun onToggleThreeScreen(enabled: Boolean) = setThreeScreenMode(ctx, enabled)
            override fun onOpenTouchpadDeck() {
                runCatching {
                    ctx.startActivity(
                        Intent(ctx, TouchpadDeckActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
            override fun onStopDesk() = stop()
            override fun appCatalog(): List<CatalogApp> = AndroidAppCatalog.load(ctx)
            override fun iconFor(pkg: String) = AndroidAppCatalog.iconFor(ctx, pkg)
            override fun labelFor(pkg: String) = AndroidAppCatalog.labelFor(ctx, pkg)
            override fun naturalScrollEnabled(): Boolean = prefs.naturalScroll
            override fun threeScreenEnabled(): Boolean = prefs.threeScreenMode
        }
    }
}
