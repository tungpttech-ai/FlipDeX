package dev.flipdex.desk

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.SystemClock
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
        release()
        return runCatching {
            val dm = DisplayManager::class.java
                .getDeclaredConstructor(Context::class.java)
                .apply { isAccessible = true }
                .newInstance(shell)
            display = dm.createVirtualDisplay("FlipDeX", width, height, dpi, surface, FLAGS)
            val id = display!!.display.displayId
            deskId = id
            runCatching {
                Runtime.getRuntime()
                    .exec(arrayOf("cmd", "window", "set-display-windowing-mode", "-d", "$id", "5"))
                    .waitFor()
            }
            runCatching { focus(id) }
            Log.i(TAG, "Created trusted VirtualDisplay id=$id (${width}x$height @ ${dpi}dpi)")
            id
        }.getOrElse {
            Log.e(TAG, "Failed to create VirtualDisplay", it)
            -1
        }
    }

    override fun release() {
        stopMouse()
        runCatching { display?.release() }
        display = null
        deskId = -1
    }

    override fun startMouse(displayId: Int, width: Int, height: Int, cursor: IDeskCursor): Boolean {
        stopMouse()
        deskId = displayId
        val m = DeskMouse(displayId, width, height, cursor) { runCatching { focus(displayId) } }
        mouse = m
        val foundPhysical = m.start()
        runCatching { focus(displayId) }
        return foundPhysical
    }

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
        if (deskId < 0) return
        runCatching {
            focus(deskId)
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(
                now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
            )
            val up = KeyEvent(
                now, now + 20, KeyEvent.ACTION_UP, keyCode, 0, metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
            )
            setKeyDisplay.invoke(down, deskId)
            setKeyDisplay.invoke(up, deskId)
            inject.invoke(im, down, 0)
            inject.invoke(im, up, 0)
        }.onFailure { Log.w(TAG, "sendKeyEvent($keyCode) failed", it) }
    }

    override fun sendText(text: String?) {
        if (deskId < 0 || text.isNullOrEmpty()) return
        runCatching {
            focus(deskId)
            val events = keyCharMap.getEvents(text.toCharArray())
            if (events != null) {
                for (ev in events) {
                    setKeyDisplay.invoke(ev, deskId)
                    inject.invoke(im, ev, 0)
                }
            } else {
                // Fallback for non-ASCII / Vietnamese text via shell input
                val escaped = text.replace(" ", "%s")
                Runtime.getRuntime().exec(arrayOf("input", "-d", "$deskId", "text", escaped))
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
                runCatching { t.javaClass.getMethod("getActivityType").invoke(t) == 1 }.getOrDefault(true)
            }
            .mapNotNull { t ->
                t.baseActivity?.let {
                    "${t.taskId} ${it.packageName} ${t.isVisible} ${isStarting(t)} ${boundsOf(t)}"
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

    override fun setLocked(locked: Boolean) {
        mouse?.locked = locked
        if (!locked && deskId >= 0) runCatching { focus(deskId) }
    }

    override fun focusDisplay(displayId: Int) {
        runCatching { focus(displayId) }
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
        // VIRTUAL_DISPLAY_FLAG_*: public(1) | own_content_only(8) | supports_touch(64) |
        // destroy_content_on_removal(256) | should_show_system_decorations(512) | trusted(1024) |
        // own_display_group(2048) | always_unlocked(4096) | own_focus(16384)
        const val FLAGS = 1 or 8 or 64 or 256 or 512 or 1024 or 2048 or 4096 or 16384
    }
}
