package dev.flipdex.desk

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/**
 * Runs inside [DeskService] (shell user via Shizuku).
 * Grabs any attached USB/Bluetooth mouse (/dev/input/eventN) and routes its events as mouse MotionEvents
 * onto the DeX VirtualDisplay, and also accepts relative move/click/double-click/scroll from FlipDeX's touchpad.
 */
class DeskMouse(
    private val displayId: Int,
    private val w: Int,
    private val h: Int,
    private val cursor: IDeskCursor,
    private val onPress: () -> Unit = {},
) {
    @Volatile private var running = true
    @Volatile var locked = false

    private val lock = Any()
    private val clickExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "flipdex-click") }
    private var stream: FileInputStream? = null
    private var x = w / 2f
    private var y = h / 2f
    private var buttons = 0
    private var downAt = 0L

    private val im by lazy {
        runCatching { Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null) }
            .getOrElse { Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null) }!!
    }
    private val inject by lazy {
        im.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }
    private val setDisplay by lazy {
        MotionEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    fun start(): Boolean {
        val found = findMouse()
        runCatching { cursor.moved(x, y, false) }
        Thread({
            var path: String? = found
            while (running) {
                if (path != null) {
                    runDevice(path)
                }
                if (running) {
                    runCatching { Thread.sleep(1_200) }
                    path = findMouse()
                }
            }
        }, "flipdex-mouse").start()
        return found != null
    }

    fun stop() {
        running = false
        clickExecutor.shutdownNow()
        runCatching { stream?.close() }
    }

    fun injectMove(dx: Float, dy: Float) {
        synchronized(lock) {
            if (dx == 0f && dy == 0f) return
            x = (x + dx).coerceIn(0f, w - 1f)
            y = (y + dy).coerceIn(0f, h - 1f)
            runCatching { cursor.moved(x, y, buttons != 0) }
            send(if (buttons != 0) MotionEvent.ACTION_MOVE else MotionEvent.ACTION_HOVER_MOVE)
        }
    }

    fun injectButton(buttonBit: Int, down: Boolean) {
        synchronized(lock) {
            if (locked) return
            val next = if (down) buttons or buttonBit else buttons and buttonBit.inv()
            applyButtons(next)
        }
    }

    fun injectClick(buttonBit: Int, doubleClick: Boolean) {
        if (locked) return
        clickExecutor.execute {
            performSingleClick(buttonBit)
            if (doubleClick) {
                runCatching { Thread.sleep(75) }
                performSingleClick(buttonBit)
            }
        }
    }

    private fun performSingleClick(buttonBit: Int) {
        synchronized(lock) {
            if (locked) return
            onPress()
            // Ensure target window receives hover at exact cursor location before press
            send(MotionEvent.ACTION_HOVER_MOVE)
            applyButtons(buttons or buttonBit)
        }
        runCatching { Thread.sleep(45) }
        synchronized(lock) {
            applyButtons(buttons and buttonBit.inv())
        }
    }

    fun injectScroll(dy: Float) {
        injectScrollXY(0f, dy)
    }

    fun injectScrollXY(dx: Float, dy: Float) {
        synchronized(lock) {
            if (locked || (dx == 0f && dy == 0f)) return
            send(MotionEvent.ACTION_SCROLL, scrollX = dx, scrollY = dy)
        }
    }

    private fun runDevice(path: String) {
        val input = runCatching { FileInputStream(path) }.getOrElse {
            Log.w(TAG, "Cannot open $path", it)
            return
        }
        stream = input
        grab(input)
        Log.i(TAG, "Grabbed mouse $path")
        runCatching { cursor.moved(x, y, false) }

        val buf = ByteArray(EVENT_SIZE)
        var dx = 0
        var dy = 0
        var wheel = 0f
        var pressed = buttons
        while (running) {
            if (runCatching { readFully(input, buf) }.getOrDefault(false) != true) break
            val e = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
            val type = e.getShort(16).toInt()
            val code = e.getShort(18).toInt()
            val value = e.getInt(20)
            when (type) {
                EV_REL -> when (code) {
                    REL_X -> dx += value
                    REL_Y -> dy += value
                    REL_WHEEL -> wheel += value
                }
                EV_KEY -> {
                    val bit = buttonBit(code)
                    if (bit != 0) {
                        pressed = if (value != 0) pressed or bit else pressed and bit.inv()
                    }
                }
                EV_SYN -> {
                    synchronized(lock) {
                        if (dx != 0 || dy != 0) {
                            x = (x + dx).coerceIn(0f, w - 1f)
                            y = (y + dy).coerceIn(0f, h - 1f)
                            runCatching { cursor.moved(x, y, buttons != 0) }
                            send(if (buttons != 0) MotionEvent.ACTION_MOVE else MotionEvent.ACTION_HOVER_MOVE)
                        }
                        if (!locked) {
                            if (pressed != buttons) applyButtons(pressed)
                            if (wheel != 0f) send(MotionEvent.ACTION_SCROLL, scrollY = wheel)
                        }
                    }
                    dx = 0
                    dy = 0
                    wheel = 0f
                }
            }
        }
        runCatching { input.close() }
        stream = null
    }

    private fun applyButtons(pressed: Int) {
        val was = buttons
        if (pressed == was) return
        buttons = pressed
        runCatching { cursor.moved(x, y, pressed != 0) }
        if (was == 0) {
            onPress()
            downAt = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN)
        }
        (pressed and was.inv()).takeIf { it != 0 }?.let { send(MotionEvent.ACTION_BUTTON_PRESS, it) }
        (was and pressed.inv()).takeIf { it != 0 }?.let { send(MotionEvent.ACTION_BUTTON_RELEASE, it) }
        if (pressed == 0) send(MotionEvent.ACTION_UP)
    }

    private fun send(action: Int, actionButton: Int = 0, scrollX: Float = 0f, scrollY: Float = 0f) {
        val now = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = this@DeskMouse.x
            this.y = this@DeskMouse.y
            pressure = if (buttons != 0) 1f else 0f
            if (scrollX != 0f) setAxisValue(MotionEvent.AXIS_HSCROLL, scrollX)
            if (scrollY != 0f) setAxisValue(MotionEvent.AXIS_VSCROLL, scrollY)
        }
        val down = if (action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_SCROLL) now else downAt
        val ev = MotionEvent.obtain(
            down, now, action, 1,
            arrayOf(props), arrayOf(coords),
            0, buttons, 1f, 1f, 0, 0,
            InputDevice.SOURCE_MOUSE, 0
        )
        if (actionButton != 0) {
            runCatching {
                MotionEvent::class.java.getMethod("setActionButton", Int::class.javaPrimitiveType)
                    .invoke(ev, actionButton)
            }
        }
        runCatching {
            setDisplay.invoke(ev, displayId)
            inject.invoke(im, ev, 0)
        }.onFailure { Log.w(TAG, "inject failed", it) }
        ev.recycle()
    }

    private fun readFully(input: FileInputStream, buf: ByteArray): Boolean {
        var n = 0
        while (n < buf.size) {
            val r = input.read(buf, n, buf.size - n)
            if (r < 0) return false
            n += r
        }
        return true
    }

    private fun grab(input: FileInputStream) = runCatching {
        val os = Class.forName("libcore.io.Libcore").getField("os").get(null)!!
        os.javaClass.getMethod("ioctlInt", java.io.FileDescriptor::class.java, Int::class.javaPrimitiveType)
            .invoke(os, input.fd, EVIOCGRAB)
    }.onFailure { Log.w(TAG, "EVIOCGRAB failed; system may also see mouse", it) }

    private fun buttonBit(code: Int) = when (code) {
        BTN_LEFT -> MotionEvent.BUTTON_PRIMARY
        BTN_RIGHT -> MotionEvent.BUTTON_SECONDARY
        BTN_MIDDLE -> MotionEvent.BUTTON_TERTIARY
        else -> 0
    }

    private companion object {
        const val TAG = "FlipDeXMouse"
        const val EVENT_SIZE = 24
        const val EV_SYN = 0
        const val EV_KEY = 1
        const val EV_REL = 2
        const val REL_X = 0
        const val REL_Y = 1
        const val REL_WHEEL = 8
        const val BTN_LEFT = 0x110
        const val BTN_RIGHT = 0x111
        const val BTN_MIDDLE = 0x112
        const val EVIOCGRAB = 0x40044590

        fun findMouse(): String? = File("/sys/class/input")
            .listFiles { f -> f.name.startsWith("event") }
            ?.sortedBy { it.name.removePrefix("event").toIntOrNull() ?: Int.MAX_VALUE }
            ?.firstOrNull { ev ->
                val rel = runCatching {
                    File(ev, "device/capabilities/rel").readText().trim().split(' ').last().toLong(16)
                }.getOrDefault(0L)
                rel and 3L == 3L
            }
            ?.let { "/dev/input/${it.name}" }
    }
}
