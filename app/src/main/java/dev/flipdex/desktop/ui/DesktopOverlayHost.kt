package dev.flipdex.desktop.ui

import android.app.KeyguardManager
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.graphics.drawable.GradientDrawable
import dev.flipdex.desktop.core.RectPx
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.flipdex.desk.DeskController
import dev.flipdex.desk.DeskWindow
import dev.flipdex.desktop.ShellStatusRepository
import dev.flipdex.desktop.core.DesktopOsPreset
import dev.flipdex.desktop.core.DesktopShellState
import dev.flipdex.desktop.core.ShellPanel
import dev.flipdex.desktop.core.visibleCaptionTasks
import kotlinx.coroutines.flow.StateFlow

/**
 * Unified desktop shell root composable (used both in UI tests and in full-screen previews).
 */
@Composable
fun DesktopShellRoot(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF4CC2FF),
            background = Color(0xFF0E1117),
            surface = Color(0xFF171C26),
        )
    ) {
        Box(modifier = modifier.fillMaxSize()) {
            if (state.osPreset == DesktopOsPreset.MACOS) {
                MacMenuBar(
                    state = state,
                    callbacks = callbacks,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }

            if (state.activePanel != ShellPanel.NONE) {
                DesktopPanelOverlay(
                    state = state,
                    callbacks = callbacks,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            when (state.osPreset) {
                DesktopOsPreset.MACOS -> MacFloatingDock(
                    state = state,
                    callbacks = callbacks,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
                DesktopOsPreset.WINDOWS_11 -> WindowsTaskbar(
                    state = state,
                    callbacks = callbacks,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
                DesktopOsPreset.DEFAULT -> Unit
            }
        }
    }
}

/**
 * Hosts FlipDeX's macOS / Windows 11 Compose shell directly on the DeX VirtualDisplay
 * using bounded non-focusable overlays for the Menu Bar & Dock/Taskbar,
 * plus an on-demand panel overlay for Spotlight, Start Menu, Mission Control, Snap Layouts, and Quick Settings.
 */
class DesktopOverlayHost(
    private val appCtx: Context,
    private val displayId: Int,
    private val stateFlow: StateFlow<DesktopShellState>,
    private val callbacks: DesktopShellCallbacks,
    private val statusRepo: ShellStatusRepository,
    private val showBars: Boolean = true,
    @Volatile private var showCaptionOverlay: Boolean = true,
) {
    private val display = appCtx.getSystemService(DisplayManager::class.java).getDisplay(displayId)
    private val wctx = display?.let {
        appCtx.createDisplayContext(it)
            .createWindowContext(dev.flipdex.desk.deskOverlayType(appCtx), null)
    }
    private val wm = wctx?.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("flipdex-shell-poll").apply { start() }
    private val bg = Handler(thread.looper)

    private data class CaptionEntry(
        val view: ComposeView,
        var boundsKey: String,
    )

    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var topBarView: ComposeView? = null
    private var bottomBarView: ComposeView? = null
    private val captionEntries = LinkedHashMap<Int, CaptionEntry>()
    private var panelView: ComposeView? = null
    private var currentPanel: ShellPanel = ShellPanel.NONE
    private var currentPreset: DesktopOsPreset = stateFlow.value.osPreset
    private var barsHiddenForFullscreen: Boolean = false
    private var fullscreenPeekActive: Boolean = false
    private val hidePeekRunnable = Runnable {
        fullscreenPeekActive = false
        onStateChanged(stateFlow.value)
    }
    @Volatile private var started = false
    // An empty desktop is a real snapshot, including on the first poll after reconnect.
    private var lastWindows: List<DeskWindow>? = null
    private val refreshRequested = java.util.concurrent.atomic.AtomicBoolean(false)
    private var tickCount = 0

    fun start() {
        val ctx = wctx ?: return
        if (started) return
        started = true
        main.post {
            val owner = OverlayLifecycleOwner().also {
                it.create()
                it.resume()
            }
            lifecycleOwner = owner
            syncBarsForPreset(ctx, owner, stateFlow.value.osPreset)
            syncPanelWindow(stateFlow.value.activePanel)
        }
        bg.post(poll)
    }

    fun setShowCaptionOverlay(enabled: Boolean) {
        showCaptionOverlay = enabled
        onStateChanged(stateFlow.value)
    }

    fun setFullscreenPeek(active: Boolean) {
        main.removeCallbacks(hidePeekRunnable)
        if (fullscreenPeekActive == active) return
        fullscreenPeekActive = active
        onStateChanged(stateFlow.value)
    }

    fun scheduleFullscreenHide() {
        if (!fullscreenPeekActive) return
        main.removeCallbacks(hidePeekRunnable)
        main.postDelayed(hidePeekRunnable, 1200L)
    }

    fun triggerImmediateRefresh(force: Boolean = false) {
        if (!started) return
        if (force) refreshRequested.set(true)
        bg.removeCallbacks(immediatePoll)
        bg.post(immediatePoll)
    }

    fun onStateChanged(state: DesktopShellState) {
        if (!started) return
        main.post {
            if (!started) return@post
            val ctx = wctx ?: return@post
            val owner = lifecycleOwner ?: return@post
            val focusedFullscreen = state.focusedTask?.fullscreen == true
            if (!focusedFullscreen && fullscreenPeekActive) {
                main.removeCallbacks(hidePeekRunnable)
                fullscreenPeekActive = false
            }
            val shouldHideBars = focusedFullscreen && state.activePanel == ShellPanel.NONE && !fullscreenPeekActive
            if (state.osPreset != currentPreset || shouldHideBars != barsHiddenForFullscreen) {
                currentPreset = state.osPreset
                barsHiddenForFullscreen = shouldHideBars
                syncBarsForPreset(ctx, owner, currentPreset, hidden = shouldHideBars)
            }
            if (state.activePanel != currentPanel) {
                syncPanelWindow(state.activePanel)
            }
            syncCaptionOverlay(ctx, owner, state, hideForFullscreen = shouldHideBars)
        }
    }

    private fun syncCaptionOverlay(
        ctx: Context,
        owner: OverlayLifecycleOwner,
        state: DesktopShellState,
        hideForFullscreen: Boolean = false,
    ) {
        val density = ctx.resources.displayMetrics.density
        val capHeightPx = (24f * density).toInt()
        val fullscreenTop = if (state.osPreset == DesktopOsPreset.MACOS) (26f * density).toInt() else 0
        val visibleTasks = if (
            showBars &&
            showCaptionOverlay &&
            !hideForFullscreen &&
            state.osPreset != DesktopOsPreset.DEFAULT &&
            state.activePanel == ShellPanel.NONE
        ) {
            visibleCaptionTasks(state.tasks, capHeightPx, fullscreenPeekActive, fullscreenTop)
        } else {
            emptyList()
        }

        if (visibleTasks.isEmpty()) {
            detachCaption()
            return
        }

        val activeIds = visibleTasks.map { it.taskId }.toSet()
        val staleIds = captionEntries.keys.filter { it !in activeIds }
        staleIds.forEach { id ->
            captionEntries.remove(id)?.let { entry ->
                runCatching { wm?.removeView(entry.view) }
            }
        }

        visibleTasks.forEach { task ->
            if (DeskController.isDragging(task.taskId)) return@forEach
            val yOffset = if (task.fullscreen) fullscreenTop else task.bounds.top
            val key = "${state.osPreset}:${task.taskId}:${task.bounds.left}:$yOffset:${task.bounds.width}:$capHeightPx:${task.fullscreen}"
            val existing = captionEntries[task.taskId]
            if (existing != null && existing.boundsKey == key) return@forEach

            val lp = WindowManager.LayoutParams(
                task.bounds.width,
                capHeightPx,
                dev.flipdex.desk.deskOverlayType(appCtx),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                setFitInsetsTypes(0)
                x = task.bounds.left
                y = yOffset
            }

            if (existing != null) {
                existing.boundsKey = key
                runCatching { wm?.updateViewLayout(existing.view, lp) }
            } else {
                val targetTaskId = task.taskId
                val view = makeComposeView(ctx, owner) {
                    val liveState by stateFlow.collectAsState()
                    val liveTask = liveState.tasks.firstOrNull { it.taskId == targetTaskId }
                    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF4CC2FF))) {
                        if (liveTask != null && liveState.osPreset != DesktopOsPreset.DEFAULT) {
                            WindowCaptionBar(
                                preset = liveState.osPreset,
                                task = liveTask,
                                callbacks = callbacks,
                            )
                        }
                    }
                }
                runCatching {
                    wm?.addView(view, lp)
                    captionEntries[targetTaskId] = CaptionEntry(view, key)
                }.onFailure { Log.w(TAG, "attachCaption($targetTaskId) failed", it) }
            }
        }
    }

    private fun syncBarsForPreset(
        ctx: Context,
        owner: OverlayLifecycleOwner,
        preset: DesktopOsPreset,
        hidden: Boolean = false,
    ) {
        if (!showBars || hidden || preset == DesktopOsPreset.DEFAULT) {
            detachTopBar()
            detachBottomBar()
            return
        }
        if (bottomBarView == null) attachBottomBar(ctx, owner)
        if (preset == DesktopOsPreset.MACOS) {
            if (topBarView == null) attachTopBar(ctx, owner)
        } else {
            detachTopBar()
        }
    }

    fun stop() {
        started = false
        main.removeCallbacks(hidePeekRunnable)
        fullscreenPeekActive = false
        barsHiddenForFullscreen = false
        bg.removeCallbacksAndMessages(null)
        thread.quitSafely()
        main.post {
            detachPlayNotice()
            detachPanel()
            detachCaption()
            detachTopBar()
            detachBottomBar()
            lifecycleOwner?.destroy()
            lifecycleOwner = null
        }
    }

    private fun attachTopBar(ctx: Context, owner: OverlayLifecycleOwner) {
        val view = makeComposeView(ctx, owner) {
            val state by stateFlow.collectAsState()
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF4CC2FF))) {
                if (state.osPreset == DesktopOsPreset.MACOS) {
                    MacMenuBar(state = state, callbacks = callbacks)
                }
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            dev.flipdex.desk.deskOverlayType(appCtx),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        runCatching {
            wm?.addView(view, lp)
            topBarView = view
        }.onFailure { Log.w(TAG, "attachTopBar failed", it) }
    }

    private fun attachBottomBar(ctx: Context, owner: OverlayLifecycleOwner) {
        val view = makeComposeView(ctx, owner) {
            val state by stateFlow.collectAsState()
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF4CC2FF))) {
                when (state.osPreset) {
                    DesktopOsPreset.MACOS -> MacFloatingDock(state = state, callbacks = callbacks)
                    DesktopOsPreset.WINDOWS_11 -> WindowsTaskbar(state = state, callbacks = callbacks)
                    DesktopOsPreset.DEFAULT -> Unit
                }
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            dev.flipdex.desk.deskOverlayType(appCtx),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
        }
        runCatching {
            wm?.addView(view, lp)
            bottomBarView = view
        }.onFailure { Log.w(TAG, "attachBottomBar failed", it) }
    }

    private fun syncPanelWindow(panel: ShellPanel) {
        currentPanel = panel
        if (panel == ShellPanel.NONE) {
            detachPanel()
            return
        }
        val ctx = wctx ?: return
        val owner = lifecycleOwner ?: return
        val needsInputFocus = panel == ShellPanel.SPOTLIGHT || panel == ShellPanel.START_MENU
        detachPanel()

        val view = makeComposeView(ctx, owner) {
            val state by stateFlow.collectAsState()
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF4CC2FF))) {
                DesktopPanelOverlay(state = state, callbacks = callbacks)
            }
        }
        val flags = if (needsInputFocus) {
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            dev.flipdex.desk.deskOverlayType(appCtx),
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        runCatching {
            if (needsInputFocus) {
                view.isFocusable = true
                view.isFocusableInTouchMode = true
            }
            wm?.addView(view, lp)
            panelView = view
            if (needsInputFocus) {
                view.post {
                    view.requestFocus()
                    DeskController.focusVirtualDisplay()
                }
            }
        }.onFailure { Log.w(TAG, "attachPanel($panel) failed", it) }
    }

    private fun detachTopBar() {
        topBarView?.let { runCatching { wm?.removeView(it) } }
        topBarView = null
    }

    private fun detachBottomBar() {
        bottomBarView?.let { runCatching { wm?.removeView(it) } }
        bottomBarView = null
    }

    private fun detachPanel() {
        panelView?.let { runCatching { wm?.removeView(it) } }
        panelView = null
    }

    private var playNotice: Pair<DeskWindow, ComposeView>? = null

    private fun detachPlayNotice() {
        playNotice?.let { runCatching { wm?.removeView(it.second) } }
        playNotice = null
    }

    private fun syncPlayNotice(task: DeskWindow?) {
        if (playNotice?.first == task) return
        detachPlayNotice()
        val ctx = wctx ?: return
        val owner = lifecycleOwner ?: return
        if (task == null) return
        val manager = wm ?: return
        val error = mutableStateOf<String?>(null)
        fun handle(move: Boolean) {
            DeskController.handlePlayConfirmation(task.task, displayId, move) {
                error.value = if (move) "Hãy mở máy, mở khóa rồi thử lại." else "Hãy thử chuyển CH Play sang điện thoại."
            }
        }
        val view = makeComposeView(ctx, owner) {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(shape = RoundedCornerShape(18.dp), color = Color(0xFF202634)) {
                    Column(Modifier.widthIn(max = 380.dp).padding(20.dp)) {
                        Text("Xác nhận trên CH Play", style = MaterialTheme.typography.titleLarge)
                        Text(error.value ?: "Dùng HDMI để xác nhận ngay trên màn hình ngoài. Bạn có thể chọn điện thoại nếu HDMI không hỗ trợ.",
                            Modifier.padding(vertical = 12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { handle(false) }) { Text("Quay lại") }
                            TextButton(onClick = { handle(true) }) { Text("Điện thoại") }
                            Button(onClick = {
                                DeskController.openPlayHdmi(task.task) {
                                    error.value = "HDMI chưa sẵn sàng. Hãy chọn điện thoại hoặc quay lại."
                                }
                            }) { Text("Dùng HDMI") }
                        }
                    }
                }
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            dev.flipdex.desk.deskOverlayType(appCtx), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            title = "FlipDeX Play confirmation"
            gravity = Gravity.CENTER
            if (!task.bounds.isEmpty) {
                x = task.bounds.centerX() - ctx.resources.displayMetrics.widthPixels / 2
                y = task.bounds.centerY() - ctx.resources.displayMetrics.heightPixels / 2
            }
        }
        runCatching {
            manager.addView(view, lp)
            playNotice = task to view
        }.onFailure { Log.w(TAG, "Cannot show Play notice", it) }
    }

    private var preview: View? = null
    private var previewBounds: RectPx? = null

    fun showSnapPreview(bounds: RectPx?) {
        if (bounds == previewBounds) return
        preview?.let { runCatching { wm?.removeView(it) } }
        preview = null
        previewBounds = null
        val ctx = wctx ?: return
        if (bounds == null || !started) return
        val lp = WindowManager.LayoutParams(bounds.width, bounds.height,
            dev.flipdex.desk.deskOverlayType(appCtx),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = bounds.left
            y = bounds.top
            setFitInsetsTypes(0)
        }
        val view = View(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = 18f
                setColor(0x334DA3FF)
                setStroke(3, 0xCC96CCFF.toInt())
            }
        }
        runCatching {
            wm?.addView(view, lp)
            preview = view
            previewBounds = bounds
        }.onFailure { Log.w(TAG, "Snap preview failed", it) }
    }

    fun moveCaption(taskId: Int, bounds: RectPx) {
        val entry = captionEntries[taskId] ?: return
        val lp = entry.view.layoutParams as WindowManager.LayoutParams
        lp.x = bounds.left
        lp.y = bounds.top
        lp.width = bounds.width
        runCatching { wm?.updateViewLayout(entry.view, lp) }
    }

    private fun detachCaption() {
        showSnapPreview(null)
        captionEntries.values.forEach { entry ->
            runCatching { wm?.removeView(entry.view) }
        }
        captionEntries.clear()
    }

    private fun makeComposeView(
        ctx: Context,
        owner: OverlayLifecycleOwner,
        content: @Composable () -> Unit,
    ): ComposeView {
        return ComposeView(ctx).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setContent(content)
        }
    }

    private val immediatePoll = Runnable {
        pollOnce()
    }

    private fun pollOnce() {
        if (!started) return
        val ctx = wctx ?: return
        val locked = ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        DeskController.onLockChanged(locked)
        val all = if (locked) emptyList() else DeskController.windows().filter { it.pkg != ctx.packageName }
        val normalized = all.map { it.copy(bounds = Rect(it.bounds)) }
        if (refreshRequested.getAndSet(false) || normalized != lastWindows) {
            lastWindows = normalized
            // A Binder read can complete after this display has been replaced.
            main.post {
                if (!started || displayId != DeskController.virtualDisplayId) return@post
                syncPlayNotice(all.firstOrNull { it.visible }?.takeIf { it.playConfirmation })
                DeskController.onWindowsChanged(all)
                DeskController.syncShellTasks(ctx, all)
            }
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!started) return
            pollOnce()
            if (tickCount % 4 == 0) {
                DeskController.updateShellStatus(statusRepo.snapshot())
            }
            tickCount++
            bg.postDelayed(this, 600)
        }
    }

    private class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        private val store = ViewModelStore()

        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
        override val viewModelStore: ViewModelStore get() = store

        fun create() {
            savedStateController.performAttach()
            savedStateController.performRestore(null)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }

        fun resume() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun destroy() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            store.clear()
        }
    }

    private companion object {
        const val TAG = "FlipDeXOverlayHost"
    }
}
