package dev.flipdex.desk

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IInterface
import android.os.Parcel
import android.os.SystemClock
import java.lang.reflect.Proxy
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Surface
import kotlin.system.exitProcess

/**
 * Shizuku UserService running as com.android.shell.
 * Creates a trusted VirtualDisplay with system decorations so Samsung's DeX SecondaryLauncher
 * boots automatically on it, sets Freeform windowing mode, manages mouse/touchpad/keyboard input,
 * and lists/controls tasks.
 */
class DeskService(context: Context) : IDesk.Stub() {
    private val shell = object : ContextWrapper(context) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = "com.android.shell"
    }

    private var display: VirtualDisplay? = null
    private var mouse: DeskMouse? = null
    private var deskId = -1
    @Volatile private var playOutput = -1
    private val inputDisplay get() = if (playOutput >= 0) playOutput else deskId

    override fun routePlayInput(displayId: Int, width: Int, height: Int): Boolean {
        if (deskId < 0 || mouse == null) return false
        if (displayId != deskId) {
            if (width <= 0 || height <= 0 || mouse?.locked != false) return false
            val top = tasks(displayId).firstOrNull { it.split(' ').getOrNull(2) == "true" }
            if (top?.split(' ')?.getOrNull(1) != "com.android.vending") return false
        }
        playOutput = if (displayId == deskId) -1 else displayId
        mouse?.routeTo(displayId, width, height)
        runCatching { focus(displayId) }
        return true
    }
    private var nativeShellActive = false
    private var keyboard: DeskKeyboard? = null
    private var shapes: SamsungPointer? = null
    private var taskListener: IDeskTaskListener? = null
    private var atmTaskStackProxy: Any? = null
    private var taskNotifyThread: HandlerThread? = null
    private var taskNotifyHandler: Handler? = null
    private val notifyTasksRunnable = Runnable {
        runCatching { taskListener?.onTasksChanged() }
    }

    private val atm by lazy {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
    }

    private val im by lazy {
        runCatching { Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null) }
            .getOrElse { Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null) }!!
    }
    private val inject by lazy {
        im.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }
    private val setKeyDisplay by lazy {
        KeyEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }
    private val keyCharMap by lazy {
        KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
    }

    override fun create(surface: Surface, width: Int, height: Int, dpi: Int): Int {
        return createWithOptions(surface, width, height, dpi, false)
    }

    override fun createWithOptions(
        surface: Surface,
        width: Int,
        height: Int,
        dpi: Int,
        nativeShell: Boolean,
    ): Int {
        release()
        return runCatching {
            val dm = DisplayManager::class.java
                .getDeclaredConstructor(Context::class.java)
                .apply { isAccessible = true }
                .newInstance(shell)
            val flags = if (nativeShell) FLAGS_NATIVE else FLAGS_SYSTEM_DECOR
            display = dm.createVirtualDisplay("FlipDeX", width, height, dpi, surface, flags)
            val id = display!!.display.displayId
            deskId = id
            nativeShellActive = nativeShell
            runCatching {
                Runtime.getRuntime()
                    .exec(arrayOf("cmd", "window", "set-display-windowing-mode", "-d", "$id", "5"))
                    .waitFor()
            }
            runCatching { focus(id) }
            Log.i(TAG, "Created trusted VirtualDisplay id=$id (${width}x$height @ ${dpi}dpi, nativeShell=$nativeShell)")
            id
        }.getOrElse {
            Log.e(TAG, "Failed to create VirtualDisplay", it)
            -1
        }
    }

    override fun launchDesktopHome(displayId: Int, component: String?): Boolean {
        if (displayId < 0 || component.isNullOrBlank()) return false
        val safeComp = component.replace("'", "'\\''")
        // Launch DesktopHomeActivity in fullscreen (windowingMode 1) on the VirtualDisplay
        // so it sits cleanly behind all Freeform (windowingMode 5) app windows.
        val out = execShell("am start --display $displayId --windowingMode 1 -f 0x10000000 '$safeComp'")
        Log.i(TAG, "launchDesktopHome(d=$displayId, $component): $out")
        return !out.startsWith("ERR:") && !out.contains("Error", ignoreCase = true)
    }

    override fun setTaskListener(listener: IDeskTaskListener?) {
        keyboard?.stop()
        keyboard = null
        shapes?.update(emptySet())
        shapes = null
        unregisterAtmTaskStackListener()
        taskListener = listener
        if (listener == null) return
        registerAtmTaskStackListener()
        shapes = SamsungPointer(deskId, listener)
    }

    override fun coverHomeVisible(): Boolean = runCatching {
        val get = atm.javaClass.methods.first { it.name == "getTasks" && it.parameterTypes.size == 4 }
        val top = (get.invoke(atm, 1, false, false, dev.flipdex.COVER_DISPLAY_ID) as List<*>)
            .firstOrNull() as? ActivityManager.RunningTaskInfo
        top?.isVisible == true && top.topActivity?.packageName == "com.android.systemui" &&
            top.topActivity?.className == "com.android.systemui.subscreen.SubHomeActivity"
    }.getOrDefault(false)

    private val wm by lazy {
        Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
    }
    private val keyguard by lazy { wm.javaClass.getMethod("isKeyguardLocked") }

    override fun configureKeyboard(enabled: Boolean, preset: String?) {
        val id = deskId
        val listener = taskListener ?: return
        if (id < 0) return
        if (!enabled) {
            keyboard?.stop()
            keyboard = null
            return
        }
        val route = keyboard ?: DeskKeyboard(id, listener, unlocked = {
            runCatching { keyguard.invoke(wm) == false }.getOrDefault(false)
        }, inject = { event ->
            setKeyDisplay.invoke(event, inputDisplay)
            deskId == id && inject.invoke(im, event, 0) == true
        })
        route.preset = dev.flipdex.desktop.core.DesktopOsPreset.fromId(preset)
        route.locked = mouse?.locked != false
        route.enabled = true
        if (keyboard == null) {
            keyboard = route
            route.start()
        }
    }

    private fun registerAtmTaskStackListener() {
        runCatching {
            val iface = Class.forName(TASK_STACK_LISTENER_DESCRIPTOR)
            val thread = HandlerThread("flipdex-task-events").apply { start() }
            val handler = Handler(thread.looper)
            taskNotifyThread = thread
            taskNotifyHandler = handler

            val binder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == INTERFACE_TRANSACTION) {
                        reply?.writeString(TASK_STACK_LISTENER_DESCRIPTOR)
                        return true
                    }
                    handler.removeCallbacks(notifyTasksRunnable)
                    handler.postDelayed(notifyTasksRunnable, 40L)
                    return true
                }
            }
            val proxy = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, _ ->
                if (method.name == "asBinder") binder else null
            }
            if (proxy is IInterface) {
                binder.attachInterface(proxy, TASK_STACK_LISTENER_DESCRIPTOR)
            }
            atm.javaClass.getMethod("registerTaskStackListener", iface).invoke(atm, proxy)
            atmTaskStackProxy = proxy
            Log.i(TAG, "Registered ATM ITaskStackListener for event-driven task updates")
        }.onFailure {
            Log.w(TAG, "registerTaskStackListener unavailable, falling back to polling", it)
            unregisterAtmTaskStackListener()
        }
    }

    private fun unregisterAtmTaskStackListener() {
        val proxy = atmTaskStackProxy
        atmTaskStackProxy = null
        if (proxy != null) {
            runCatching {
                val iface = Class.forName(TASK_STACK_LISTENER_DESCRIPTOR)
                atm.javaClass.getMethod("unregisterTaskStackListener", iface).invoke(atm, proxy)
            }
        }
        taskNotifyHandler?.removeCallbacksAndMessages(null)
        taskNotifyHandler = null
        taskNotifyThread?.quitSafely()
        taskNotifyThread = null
    }

    override fun updateDensity(displayId: Int, dpi: Int): Boolean {
        val target = display ?: return false
        if (displayId != deskId || displayId <= 0 || dpi !in 120..320) return false
        return runCatching {
            val mode = target.display.mode
            target.resize(mode.physicalWidth, mode.physicalHeight, dpi)
            true
        }.onFailure { Log.w(TAG, "VirtualDisplay.resize failed", it) }.getOrDefault(false)
    }

    private var coverForcedOff = false

    @Synchronized
    override fun setCoverPower(displayId: Int, enabled: Boolean): Boolean {
        if (displayId != deskId || deskId < 0 || (!enabled && mouse?.locked == true)) return false
        val action = if (enabled) "power-reset" else "power-off"
        val result = execShell("cmd display $action ${dev.flipdex.COVER_DISPLAY_ID}")
        if (result.isNotBlank()) return false
        coverForcedOff = !enabled
        return true
    }

    @Synchronized
    private fun restoreCover() {
        if (coverForcedOff) setCoverPower(deskId, true)
    }

    @Synchronized
    override fun release() {
        restoreCover()
        setTaskListener(null)
        stopMouse()
        runCatching { display?.release() }
        display = null
        playOutput = -1
        deskId = -1
        nativeShellActive = false
    }

    override fun startMouse(displayId: Int, width: Int, height: Int, cursor: IDeskCursor): Boolean {
        stopMouse()
        deskId = displayId
        val m = DeskMouse(displayId, width, height, cursor) { runCatching { focus(inputDisplay) } }
        mouse = m
        val foundPhysical = m.start()
        runCatching { focus(displayId) }
        return foundPhysical
    }

    override fun refreshMice(): Boolean = mouse?.refresh() == true

    override fun stopMouse() {
        mouse?.stop()
        mouse = null
    }

    override fun touchpadMove(dx: Float, dy: Float) {
        mouse?.injectMove(dx, dy)
    }

    override fun touchpadButton(buttonBit: Int, down: Boolean) {
        mouse?.injectButton(buttonBit, down)
    }

    override fun touchpadScroll(dy: Float) {
        mouse?.injectScroll(dy)
    }

    override fun touchpadScrollXY(dx: Float, dy: Float) {
        mouse?.injectScrollXY(dx, dy)
    }

    override fun touchpadClick(buttonBit: Int, doubleClick: Boolean) {
        mouse?.injectClick(buttonBit, doubleClick)
    }

    override fun sendKeyEvent(keyCode: Int, metaState: Int) {
        if (inputDisplay < 0) return
        runCatching {
            focus(inputDisplay)
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(
                now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
            )
            val up = KeyEvent(
                now, now + 20, KeyEvent.ACTION_UP, keyCode, 0, metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
            )
            setKeyDisplay.invoke(down, inputDisplay)
            setKeyDisplay.invoke(up, inputDisplay)
            inject.invoke(im, down, 0)
            inject.invoke(im, up, 0)
        }.onFailure { Log.w(TAG, "sendKeyEvent($keyCode) failed", it) }
    }

    override fun sendText(text: String?) {
        if (inputDisplay < 0 || text.isNullOrEmpty()) return
        runCatching {
            focus(inputDisplay)
            val events = keyCharMap.getEvents(text.toCharArray())
            if (events != null) {
                for (ev in events) {
                    setKeyDisplay.invoke(ev, inputDisplay)
                    inject.invoke(im, ev, 0)
                }
            } else {
                // Fallback for non-ASCII / Vietnamese text via shell input
                val escaped = text.replace(" ", "%s")
                Runtime.getRuntime().exec(arrayOf("input", "-d", "$inputDisplay", "text", escaped))
            }
        }.onFailure { Log.w(TAG, "sendText failed", it) }
    }

    override fun execShell(command: String?): String {
        if (command.isNullOrBlank()) return ""
        return runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            val out = p.inputStream.bufferedReader().readText().trim()
            val err = p.errorStream.bufferedReader().readText().trim()
            p.waitFor()
            if (err.isNotEmpty() && out.isNotEmpty()) "$out\n$err" else out.ifEmpty { err }
        }.getOrElse {
            Log.w(TAG, "execShell failed: $command", it)
            "ERR: ${it.message}"
        }
    }

    override fun launchOnDisplay(pkg: String?, component: String?, targetDisplayId: Int, freeform: Boolean) {
        if (pkg.isNullOrBlank() || targetDisplayId < 0) return
        runCatching {
            // Check if this app already has a running task on any display
            val get = atm.javaClass.methods.first { it.name == "getTasks" && it.parameterTypes.size == 4 }
            @Suppress("UNCHECKED_CAST")
            val allTasks = get.invoke(atm, 50, false, false, -1) as List<ActivityManager.RunningTaskInfo>
            val existing = allTasks.firstOrNull { it.baseActivity?.packageName == pkg }
            if (existing != null) {
                val opts = ActivityOptions.makeBasic().setLaunchDisplayId(targetDisplayId).toBundle()
                val moved = runCatching {
                    atm.javaClass.getMethod("startActivityFromRecents", Int::class.javaPrimitiveType, Bundle::class.java)
                        .invoke(atm, existing.taskId, opts)
                    true
                }.getOrDefault(false)
                if (moved) {
                    val existingDisplay = runCatching {
                        existing.javaClass.getField("displayId").getInt(existing)
                    }.getOrDefault(-1)
                    if (existingDisplay == targetDisplayId) {
                        runCatching { focus(targetDisplayId) }
                        return
                    }
                    // Verify if it moved; if still stuck on another display, removeTask & fresh start below
                    runCatching { Thread.sleep(150) }
                    @Suppress("UNCHECKED_CAST")
                    val onTarget = (get.invoke(atm, 20, false, false, targetDisplayId) as List<ActivityManager.RunningTaskInfo>)
                        .any { it.baseActivity?.packageName == pkg }
                    if (onTarget) {
                        runCatching { focus(targetDisplayId) }
                        return
                    }
                }
                // Remove stuck task on old display so fresh launch goes to targetDisplayId
                runCatching {
                    atm.javaClass.getMethod("removeTask", Int::class.javaPrimitiveType).invoke(atm, existing.taskId)
                }
            }

            val wmFlag = if (freeform) " --windowingMode 5" else ""
            val cmd = if (!component.isNullOrBlank()) {
                val safeComp = component.replace("'", "'\\''")
                "am start --display $targetDisplayId$wmFlag -f 0x18000000 '$safeComp'"
            } else {
                val safePkg = pkg.replace("'", "'\\''")
                "COMP=\$(cmd package resolve-activity --brief -c android.intent.category.LAUNCHER '$safePkg' | tail -1); am start --display $targetDisplayId$wmFlag -f 0x18000000 \"\$COMP\""
            }
            val out = execShell(cmd)
            Log.i(TAG, "launchOnDisplay($pkg -> d=$targetDisplayId): $out")
            runCatching { focus(targetDisplayId) }
        }.onFailure {
            Log.w(TAG, "launchOnDisplay($pkg -> d=$targetDisplayId) failed", it)
        }
    }

    override fun tasks(displayId: Int): Array<String> = runCatching {
        val get = atm.javaClass.methods.first { it.name == "getTasks" && it.parameterTypes.size == 4 }
        @Suppress("UNCHECKED_CAST")
        (get.invoke(atm, 50, false, false, displayId) as List<ActivityManager.RunningTaskInfo>)
            .filter { t ->
                val isStandard = runCatching { t.javaClass.getMethod("getActivityType").invoke(t) == 1 }.getOrDefault(true)
                val isDesktopHome = t.baseActivity?.className?.endsWith(".DesktopHomeActivity") == true
                isStandard && !isDesktopHome
            }
            .also { tasks ->
                if (displayId == deskId && mouse?.locked == false) {
                    val visible = tasks.filter { it.isVisible }.mapNotNull { t ->
                        runCatching { t.javaClass.getField("effectiveUid").getInt(t) }.getOrNull()
                    }.filter { it >= 10000 }.toSet()
                    shapes?.update(visible)
                }
            }
            .mapNotNull { t ->
                t.baseActivity?.let {
                    val confirmation = isPlayConfirmation(it.packageName, t.topActivity?.packageName, t.topActivity?.className)
                    "${t.taskId} ${it.packageName} ${t.isVisible} ${isStarting(t)} ${boundsOf(t)} ${windowingModeOf(t)} $confirmation"
                }
            }
            .toTypedArray()
    }.getOrElse {
        Log.w(TAG, "tasks() failed", it)
        emptyArray()
    }

    private fun isStarting(t: ActivityManager.RunningTaskInfo): Boolean = runCatching {
        t.javaClass.getMethod("isVisibleRequested").invoke(t) == true && !t.isVisible
    }.getOrDefault(false)

    private fun boundsOf(t: ActivityManager.RunningTaskInfo): String = runCatching {
        val config = t.javaClass.getField("configuration").get(t) as Configuration
        val wc = config.javaClass.getField("windowConfiguration").get(config)!!
        val r = wc.javaClass.getMethod("getBounds").invoke(wc) as Rect
        "${r.left} ${r.top} ${r.right} ${r.bottom}"
    }.getOrDefault("0 0 0 0")

    private fun windowingModeOf(t: ActivityManager.RunningTaskInfo): Int = runCatching {
        val config = t.javaClass.getField("configuration").get(t) as Configuration
        val wc = config.javaClass.getField("windowConfiguration").get(config)!!
        wc.javaClass.getMethod("getWindowingMode").invoke(wc) as Int
    }.getOrDefault(5)

    override fun showTask(taskId: Int, displayId: Int) {
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
        runCatching {
            atm.javaClass.getMethod(
                "startActivityFromRecents",
                Int::class.javaPrimitiveType,
                Bundle::class.java
            ).invoke(atm, taskId, options)
        }.onFailure { Log.w(TAG, "showTask($taskId) failed", it) }
    }

    override fun closeTask(taskId: Int) {
        runCatching {
            atm.javaClass.getMethod("removeTask", Int::class.javaPrimitiveType).invoke(atm, taskId)
        }.onFailure { Log.w(TAG, "closeTask($taskId) failed", it) }
    }

    override fun resizeTask(taskId: Int, left: Int, top: Int, right: Int, bottom: Int): Boolean {
        if (taskId < 0 || right <= left || bottom <= top) return false
        val rect = Rect(left, top, right, bottom)
        // One UI can retain the previous surface crop if WCT resizes an existing
        // freeform task. Use WCT (with target bounds) only when changing windowing mode,
        // and ATM resizeTask for resizing an already-freeform task.
        if (!applyWindowingModeWct(taskId, 5, rect)) setTaskWindowingMode(taskId, 5)
        return moveFreeformTask(taskId, left, top, right, bottom)
    }

    private fun applyWindowingModeWct(taskId: Int, windowingMode: Int, bounds: Rect? = null): Boolean = runCatching {
        val get = atm.javaClass.methods.first { it.name == "getTasks" && it.parameterCount == 4 }
        val task = (get.invoke(atm, 50, false, false, deskId) as List<*>)
            .filterIsInstance<ActivityManager.RunningTaskInfo>().firstOrNull { it.taskId == taskId }
            ?: return false
        val currentMode = runCatching { task.javaClass.getMethod("getWindowingMode").invoke(task) as Int }.getOrDefault(-1)
        if (currentMode == windowingMode) return true
        val token = task.javaClass.getField("token").get(task)
        val tokenClass = Class.forName("android.window.WindowContainerToken")
        val transaction = Class.forName("android.window.WindowContainerTransaction")
        val organizer = Class.forName("android.window.WindowOrganizer")
        val changes = transaction.getConstructor().newInstance()
        transaction.getMethod("setWindowingMode", tokenClass, Int::class.javaPrimitiveType)
            .invoke(changes, token, windowingMode)
        val targetBounds = if (windowingMode == WINDOWING_MODE_FULLSCREEN) Rect() else bounds
        if (targetBounds != null) {
            transaction.getMethod("setBounds", tokenClass, Rect::class.java)
                .invoke(changes, token, targetBounds)
        }
        // A plain WCT can update task bounds while One UI still crops the surface
        // to the old freeform size. Let WM Shell synchronize the crop and decor.
        val instance = organizer.getConstructor().newInstance()
        val transition = runCatching {
            organizer.getMethod("startNewTransition", Int::class.javaPrimitiveType, transaction)
                .invoke(instance, TRANSIT_CHANGE, changes)
        }.onFailure { Log.w(TAG, "Shell transition unavailable for task $taskId", it) }.getOrNull()
        if (transition == null) {
            organizer.getMethod("applyTransaction", transaction).invoke(instance, changes)
        }
        true
    }.onFailure { Log.w(TAG, "WCT setWindowingMode($taskId, $windowingMode) unavailable", it) }.getOrDefault(false)

    override fun moveFreeformTask(taskId: Int, left: Int, top: Int, right: Int, bottom: Int): Boolean {
        if (taskId < 0 || right <= left || bottom <= top) return false
        val rect = Rect(left, top, right, bottom)
        val reflected = runCatching {
            val m = atm.javaClass.methods.firstOrNull {
                it.name == "resizeTask" && it.parameterTypes.size == 3 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[1] == Rect::class.java
            }
            if (m != null) {
                m.invoke(atm, taskId, rect, 0) != false
            } else {
                false
            }
        }.onFailure { Log.w(TAG, "ATM resizeTask($taskId, $rect) failed", it) }.getOrDefault(false)
        if (reflected) return true

        val out = execShell("am task resize $taskId $left $top $right $bottom")
        return !out.startsWith("ERR:") && !out.contains("Error", ignoreCase = true)
    }

    override fun minimizeTask(taskId: Int, displayId: Int): Boolean {
        if (taskId < 0) return false
        // One UI can minimize a single freeform task without sending the desktop home.
        val minimized = runCatching {
            val cls = Class.forName("com.samsung.android.multiwindow.MultiWindowManager")
            val manager = cls.getMethod("getInstance").invoke(null)
            cls.getMethod("minimizeTaskById", Int::class.javaPrimitiveType).invoke(manager, taskId) == true
        }.getOrDefault(false)
        if (minimized) return true
        // Try ATM moveTaskToBack or Samsung/AOSP minimize helpers while keeping task restorable in Recents
        val moved = runCatching {
            val m = atm.javaClass.methods.firstOrNull {
                it.name == "moveTaskToBack" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            }
            if (m != null) {
                m.invoke(atm, taskId) != false
            } else {
                false
            }
        }.getOrDefault(false)
        if (moved) return true

        // HOME hides every freeform window. Avoid disrupting unrelated work if a
        // vendor build does not provide either single-task minimize API.
        if (displayId >= 0) {
            val visible = tasks(displayId).map { it.split(' ') }.filter { it.getOrNull(2) == "true" }
            if (visible.singleOrNull()?.firstOrNull()?.toIntOrNull() != taskId) return false
            val out = execShell("am start --display $displayId -a android.intent.action.MAIN -c android.intent.category.HOME")
            return !out.startsWith("ERR:") && !out.contains("Error", ignoreCase = true)
        }
        return false
    }

    override fun setTaskWindowingMode(taskId: Int, windowingMode: Int): Boolean {
        if (taskId < 0) return false
        if (applyWindowingModeWct(taskId, windowingMode)) return true
        return runCatching {
            val m = atm.javaClass.methods.firstOrNull {
                it.name == "setTaskWindowingMode" && it.parameterTypes.size >= 2 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[1] == Int::class.javaPrimitiveType
            } ?: return@runCatching false
            when (m.parameterTypes.size) {
                2 -> m.invoke(atm, taskId, windowingMode)
                3 -> m.invoke(atm, taskId, windowingMode, false)
                else -> return@runCatching false
            }
            true
        }.getOrDefault(false)
    }

    override fun setLocked(locked: Boolean) {
        if (locked) shapes?.update(emptySet())
        keyboard?.locked = locked
        mouse?.locked = locked
        if (locked) restoreCover()
        if (!locked && deskId >= 0) runCatching { focus(deskId) }
    }

    override fun focusDisplay(displayId: Int) {
        runCatching { focus(if (displayId == deskId) inputDisplay else displayId) }
    }

    override fun setMediaAudioOutput(deviceType: Int, address: String?): Boolean {
        return runCatching {
            val am = shell.getSystemService(android.media.AudioManager::class.java) ?: return@runCatching false
            val strategy = findMediaAudioStrategy() ?: return@runCatching false
            val adaCls = Class.forName("android.media.AudioDeviceAttributes")
            val roleOutput = adaCls.getField("ROLE_OUTPUT").getInt(null)
            val ada = adaCls.getConstructor(
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java,
            ).newInstance(roleOutput, deviceType, address.orEmpty())
            val setMethod = am.javaClass.getMethod(
                "setPreferredDeviceForStrategy",
                strategy.javaClass,
                adaCls,
            )
            val ok = setMethod.invoke(am, strategy, ada) as? Boolean ?: false
            Log.i(TAG, "setMediaAudioOutput(type=$deviceType, addr='$address') -> $ok")
            ok
        }.onFailure {
            Log.w(TAG, "setMediaAudioOutput(type=$deviceType) failed", it)
        }.getOrDefault(false)
    }

    override fun getPreferredMediaAudioOutput(): String {
        return runCatching {
            val am = shell.getSystemService(android.media.AudioManager::class.java) ?: return@runCatching ""
            val strategy = findMediaAudioStrategy() ?: return@runCatching ""
            val getMethod = am.javaClass.getMethod("getPreferredDeviceForStrategy", strategy.javaClass)
            val ada = getMethod.invoke(am, strategy) ?: return@runCatching ""
            val type = ada.javaClass.getMethod("getType").invoke(ada) as? Int ?: return@runCatching ""
            val addr = ada.javaClass.getMethod("getAddress").invoke(ada) as? String ?: ""
            "$type|$addr"
        }.getOrDefault("")
    }

    private fun findMediaAudioStrategy(): Any? {
        val stratCls = Class.forName("android.media.audiopolicy.AudioProductStrategy")
        @Suppress("UNCHECKED_CAST")
        val strategies = stratCls.getMethod("getAudioProductStrategies").invoke(null) as? List<Any> ?: return null
        val mediaAttr = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val supports = stratCls.getMethod("supportsAudioAttributes", android.media.AudioAttributes::class.java)
        return strategies.firstOrNull { strat ->
            runCatching { supports.invoke(strat, mediaAttr) == true }.getOrDefault(false)
        }
    }

    private fun focus(displayId: Int) {
        atm.javaClass.getMethod("focusTopTask", Int::class.javaPrimitiveType).invoke(atm, displayId)
    }

    override fun destroy() {
        release()
        exitProcess(0)
    }

    private companion object {
        const val TAG = "FlipDeXService"
        const val TRANSIT_CHANGE = 6 // android.view.WindowManager.TRANSIT_CHANGE
        const val TASK_STACK_LISTENER_DESCRIPTOR = "android.app.ITaskStackListener"
        // VIRTUAL_DISPLAY_FLAG_*: public(1) | own_content_only(8) | supports_touch(64) |
        // destroy_content_on_removal(256) | trusted(1024) |
        // own_display_group(2048) | always_unlocked(4096) | own_focus(16384)
        const val FLAGS_NATIVE = 1 or 8 or 64 or 256 or 1024 or 2048 or 4096 or 16384
        // Adds VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS (512) for stock Samsung DeX base
        const val FLAGS_SYSTEM_DECOR = FLAGS_NATIVE or 512
    }
}
