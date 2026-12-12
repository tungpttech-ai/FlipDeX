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
import java.util.concurrent.TimeUnit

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
        set(value) {
            synchronized(lock) {
                if (value && !field) {
                    frames.reset()
                    padButtons = 0
                    if (buttons != 0) applyButtons(0)
                }
                field = value
            }
        }

    private val lock = Any()
    private var target = displayId
    private var scaleX = 1f
    private var scaleY = 1f

    fun routeTo(id: Int, width: Int, height: Int) = synchronized(lock) {
        if (buttons != 0) applyButtons(0)
        frames.reset()
        padButtons = 0
        target = id
        scaleX = if (id == displayId) 1f else width.toFloat() / w
        scaleY = if (id == displayId) 1f else height.toFloat() / h
    }
    private val clickExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "flipdex-click") }
    private val activeStreams = java.util.concurrent.ConcurrentHashMap<String, FileInputStream>()
    private var x = w / 2f
    private var y = h / 2f
    private var buttons = 0
    private var downAt = 0L
    private var hoverStartAt = 0L
    private val frames = MouseFrames()
    private var padButtons = 0
    private val motionTimer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "flipdex-motion") }
    private var lastMoveEmitMs = 0L
    @Volatile private var mouseDeviceId: Int = resolveMouseDeviceId()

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
        val initial = findAllMice()
        runCatching { cursor.moved(x, y, false) }
        initial.forEach { startReaderIfNeeded(it) }
        Thread({
            while (running) {
                runCatching { Thread.sleep(1_200) }
                if (!running) break
                findAllMice().forEach { startReaderIfNeeded(it) }
            }
        }, "flipdex-mouse-watch").start()
        return initial.isNotEmpty()
    }

    fun refresh(): Boolean {
        val paths = findAllMice()
        paths.forEach { startReaderIfNeeded(it) }
        return paths.isNotEmpty()
    }

    private fun startReaderIfNeeded(path: String) {
        if (!running || activeStreams.containsKey(path)) return
        Thread({ runDevice(path) }, "flipdex-mouse-${path.substringAfterLast('/')}").start()
    }

    fun stop() {
        synchronized(lock) {
            running = false
            if (buttons != 0) applyButtons(0)
            motionTimer.shutdownNow()
        }
        clickExecutor.shutdownNow()
        activeStreams.values.forEach { runCatching { it.close() } }
        activeStreams.clear()
    }

    // Accumulate high-rate HID reports, but always deliver the final sub-frame movement
    // even when the device stops reporting. Flush before every button or wheel transition.
    private fun flushMotion() = frames.flush { dx, dy ->
        lastMoveEmitMs = SystemClock.uptimeMillis()
        val oldX = x
        val oldY = y
        x = (x + dx).coerceIn(0f, w - 1f)
        y = (y + dy).coerceIn(0f, h - 1f)
        send(if (buttons != 0) MotionEvent.ACTION_MOVE else MotionEvent.ACTION_HOVER_MOVE,
            relativeX = x - oldX, relativeY = y - oldY)
        runCatching { cursor.moved(x, y, buttons != 0) }
    }

    private fun report(source: String, dx: Int, dy: Int, mask: Int, wheel: Float, horizontal: Float) {
        synchronized(lock) {
            if (!running || locked) return
            val next = frames.buttons(source, mask)
            frames.add(dx.toFloat(), dy.toFloat())
            val delay = MOVE_COALESCE_MS - (SystemClock.uptimeMillis() - lastMoveEmitMs)
            if (next != buttons || wheel != 0f || horizontal != 0f || delay <= 0) {
                flushMotion()
                applyButtons(next)
                if (wheel != 0f || horizontal != 0f) send(MotionEvent.ACTION_SCROLL, scrollX = horizontal, scrollY = wheel)
            } else {
                frames.scheduleFlush(schedule = { fire ->
                    motionTimer.schedule({
                        synchronized(lock) { fire() }
                    }, delay, TimeUnit.MILLISECONDS)
                }) {
                    if (running && !locked) flushMotion()
                }
            }
        }
    }

    fun injectMove(dx: Float, dy: Float) {
        synchronized(lock) {
            if (!running || locked) return
            frames.add(dx, dy)
            flushMotion()
        }
    }

    private fun supportedButton(bit: Int) = bit == MotionEvent.BUTTON_PRIMARY ||
        bit == MotionEvent.BUTTON_SECONDARY || bit == MotionEvent.BUTTON_TERTIARY

    fun injectButton(buttonBit: Int, down: Boolean) {
        if (!supportedButton(buttonBit)) return
        synchronized(lock) {
            if (!running || locked) return
            flushMotion()
            padButtons = if (down) padButtons or buttonBit else padButtons and buttonBit.inv()
            applyButtons(frames.buttons("pad", padButtons))
        }
    }

    fun injectClick(buttonBit: Int, doubleClick: Boolean) {
        if (!running || locked || !supportedButton(buttonBit)) return
        // Finish a tap before a subsequent Binder move can turn it into a drag.
        performSingleClick(buttonBit)
        if (doubleClick) clickExecutor.execute {
            runCatching { Thread.sleep(75) }
            performSingleClick(buttonBit)
        }
    }

    private fun performSingleClick(buttonBit: Int) {
        synchronized(lock) {
            if (!running || locked) return
            flushMotion()
            applyButtons(frames.buttons("tap", buttonBit))
            applyButtons(frames.buttons("tap", 0))
        }
    }

    fun injectScroll(dy: Float) {
        injectScrollXY(0f, dy)
    }

    fun injectScrollXY(dx: Float, dy: Float) {
        synchronized(lock) {
            if (!running || locked || (dx == 0f && dy == 0f)) return
            flushMotion()
            send(MotionEvent.ACTION_SCROLL, scrollX = dx, scrollY = dy)
        }
    }

    private fun runDevice(path: String) {
        val input = runCatching { FileInputStream(path) }.getOrElse {
            Log.w(TAG, "Cannot open $path", it)
            return
        }
        if (activeStreams.putIfAbsent(path, input) != null) {
            runCatching { input.close() }
            return
        }
        synchronized(lock) {
            if (!running) {
                activeStreams.remove(path, input)
                input.close()
                return
            }
            grab(input)
            if (buttons == 0) mouseDeviceId = resolveMouseDeviceId()
            Log.i(TAG, "Mouse reader $path (deviceId=$mouseDeviceId)")
            runCatching { cursor.moved(x, y, buttons != 0) }
            if (buttons == 0) send(MotionEvent.ACTION_HOVER_MOVE)
        }

        val buf = ByteArray(EVENT_SIZE)
        var dx = 0
        var dy = 0
        var wheel = 0f
        var horizontal = 0f
        var pressed = 0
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
                    REL_HWHEEL -> horizontal += value
                }
                EV_KEY -> {
                    val bit = buttonBit(code)
                    if (bit != 0) {
                        pressed = if (value != 0) pressed or bit else pressed and bit.inv()
                    }
                }
                EV_SYN -> if (code == SYN_DROPPED) {
                    pressed = 0
                    dx = 0
                    dy = 0
                    horizontal = 0f
                    wheel = 0f
                    report(path, 0, 0, 0, 0f, 0f)
                } else if (code == SYN_REPORT) {
                    report(path, dx, dy, pressed, wheel, horizontal)
                    dx = 0
                    dy = 0
                    wheel = 0f
                    horizontal = 0f
                }
            }
        }
        report(path, 0, 0, 0, 0f, 0f)
        runCatching { input.close() }
        activeStreams.remove(path, input)
    }

    private fun applyButtons(pressed: Int) {
        val was = buttons
        if (pressed == was) return
        if (was == 0) send(MotionEvent.ACTION_HOVER_MOVE)
        buttons = pressed
        runCatching { cursor.moved(x, y, pressed != 0) }
        if (was == 0) {
            onPress()
            downAt = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN)
        }
        var changed = was xor pressed
        while (changed != 0) {
            val bit = Integer.lowestOneBit(changed)
            send(if (pressed and bit != 0) MotionEvent.ACTION_BUTTON_PRESS else MotionEvent.ACTION_BUTTON_RELEASE, bit)
            changed = changed xor bit
        }
        if (pressed == 0) {
            send(MotionEvent.ACTION_UP)
            // Immediately re-enter hover at current cursor tip so web CAD apps (EasyEDA/Chrome)
            // track pointermove/mousemove continuously right after clicking a pad!
            hoverStartAt = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_HOVER_MOVE)
        }
    }

    private fun send(action: Int, actionButton: Int = 0, scrollX: Float = 0f, scrollY: Float = 0f,
                     relativeX: Float = 0f, relativeY: Float = 0f) {
        val now = SystemClock.uptimeMillis()
        if (hoverStartAt == 0L) hoverStartAt = now
        val props = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = this@DeskMouse.x * scaleX
            this.y = this@DeskMouse.y * scaleY
            pressure = if (buttons != 0) 1f else 0f
            if (relativeX != 0f) setAxisValue(MotionEvent.AXIS_RELATIVE_X, relativeX)
            if (relativeY != 0f) setAxisValue(MotionEvent.AXIS_RELATIVE_Y, relativeY)
            if (scrollX != 0f) setAxisValue(MotionEvent.AXIS_HSCROLL, scrollX)
            if (scrollY != 0f) setAxisValue(MotionEvent.AXIS_VSCROLL, scrollY)
        }
        val down = when (action) {
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_EXIT -> hoverStartAt
            MotionEvent.ACTION_SCROLL -> now
            else -> downAt
        }
        val ev = MotionEvent.obtain(
            down, now, action, 1,
            arrayOf(props), arrayOf(coords),
            0, buttons, 1f, 1f, mouseDeviceId, 0,
            InputDevice.SOURCE_MOUSE, 0
        )
        if (actionButton != 0) {
            runCatching {
                MotionEvent::class.java.getMethod("setActionButton", Int::class.javaPrimitiveType)
                    .invoke(ev, actionButton)
            }
        }
        runCatching {
            setDisplay.invoke(ev, target)
            if (inject.invoke(im, ev, 0) == false) Log.w(TAG, "Rejected mouse action=$action display=$displayId")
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
        const val MOVE_COALESCE_MS = 8L // ~120Hz smooth hover/move without saturating InputDispatcher
        const val EVENT_SIZE = 24
        const val EV_SYN = 0
        const val EV_KEY = 1
        const val EV_REL = 2
        const val REL_X = 0
        const val REL_Y = 1
        const val SYN_REPORT = 0
        const val SYN_DROPPED = 3
        const val REL_HWHEEL = 6
        const val REL_WHEEL = 8
        const val BTN_LEFT = 0x110
        const val BTN_RIGHT = 0x111
        const val BTN_MIDDLE = 0x112
        const val EVIOCGRAB = 0x40044590

        fun resolveMouseDeviceId(): Int = runCatching {
            InputDevice.getDeviceIds().firstOrNull { id ->
                val d = InputDevice.getDevice(id)
                d != null && (d.sources and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
            } ?: 1
        }.getOrDefault(1)

        // Some virtual and Bluetooth input nodes expose the evdev capability
        // bitmap but Android does not publish their sysfs attributes to shell.
        private val capabilityCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()

        private fun hasMouseAxes(node: String): Boolean = runCatching {
            val inode = android.system.Os.stat(node).st_ino
            capabilityCache[node]?.takeIf { it.first == inode }?.let { return it.second }
            val process = ProcessBuilder("/system/bin/getevent", "-lp", node)
                .redirectErrorStream(true).start()
            val info = process.inputStream.bufferedReader().use { it.readText() }
            val mouse = process.waitFor() == 0 && "BTN_MOUSE" in info &&
                "REL_X" in info && "REL_Y" in info
            capabilityCache[node] = inode to mouse
            mouse
        }.getOrDefault(false)

        fun findAllMice(): List<String> = File("/sys/class/input")
            .listFiles { f -> f.name.startsWith("event") }
            ?.sortedBy { it.name.removePrefix("event").toIntOrNull() ?: Int.MAX_VALUE }
            ?.filter { ev ->
                val rel = runCatching {
                    File(ev, "device/capabilities/rel").readText().trim().split(' ').last().toLong(16)
                }.getOrNull()
                if (rel == null) hasMouseAxes("/dev/input/${ev.name}") else rel and 3L == 3L
            }
            ?.map { "/dev/input/${it.name}" }
            .orEmpty()
    }
}
