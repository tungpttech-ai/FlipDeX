package dev.flipdex.desk

import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import dev.flipdex.desktop.core.*
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Session-only router. Only recognized desktop commands cross the app binder. */
internal class DeskKeyboard(
    private val display: Int,
    private val listener: IDeskTaskListener,
    private val unlocked: () -> Boolean,
    private val inject: (KeyEvent) -> Boolean,
) {
    @Volatile var preset = DesktopOsPreset.WINDOWS_11
    @Volatile var enabled = false
    @Volatile var locked = true
    @Volatile private var running = true
    private val readers = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val layout = mutableMapOf<Int, Int>()
    @Volatile private var rescan = false
    private val worker = Thread(::watch, "flipdex-keyboards")
    fun start() = worker.start()
    fun stop() {
        running = false
        worker.interrupt()
    }

    private fun active() = running && enabled && !locked && listener.asBinder().isBinderAlive

    private fun watch() {
        try {
            File("/system/usr/keylayout/Generic.kl").forEachLine { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 3 && parts[0] == "key") {
                    val scan = parts[1].toIntOrNull() ?: return@forEachLine
                    val code = KeyEvent.keyCodeFromString("KEYCODE_" + parts[2])
                    if (code != KeyEvent.KEYCODE_UNKNOWN) layout[scan] = code
                }
            }
            if (layout[30] != KeyEvent.KEYCODE_A) return
            var known = emptyMap<String, Long>()
            while (running) {
                if (active() && unlocked()) {
                    val nodes = File("/dev/input").listFiles().orEmpty().filter { it.name.startsWith("event") }
                        .mapNotNull { runCatching { it.path to Os.stat(it.path).st_ino }.getOrNull() }.toMap()
                    if (nodes != known || rescan) {
                        rescan = false
                        known = nodes
                        val proc = ProcessBuilder("/system/bin/getevent", "-ilp").redirectErrorStream(true).start()
                        val info = proc.inputStream.bufferedReader().use { it.readText() }
                        proc.waitFor()
                        for (path in KeyboardNodes.external(info)) {
                            val inode = nodes[path] ?: continue
                            if (!active() || !readers.add(path)) continue
                            Thread({
                                try {
                                    FileInputStream(path).use { stream ->
                                        if (Os.fstat(stream.fd).st_ino == inode && active() && unlocked()) read(stream)
                                    }
                                } catch (_: Exception) {
                                    if (active()) Log.w(TAG, "Keyboard unavailable, released to Android")
                                } finally {
                                    readers.remove(path)
                                    rescan = true
                                }
                            }, "flipdex-external-keyboard").start()
                        }
                    }
                } else known = emptyMap()
                Thread.sleep(700)
            }
        } catch (_: InterruptedException) {
            // Session ended.
        } catch (_: Exception) {
            running = false
            Log.w(TAG, "External keyboard unavailable")
        }
    }

    private fun read(stream: FileInputStream) {
        val os = Class.forName("libcore.io.Libcore").getField("os").get(null)!!
        val poll = arrayOf(StructPollfd().apply { fd = stream.fd; events = OsConstants.POLLIN.toShort() })
        val buffer = ByteArray(24 * 32)
        val data = ByteBuffer.wrap(buffer).order(ByteOrder.nativeOrder())
        val keys = Keys()
        os.javaClass.getMethod("ioctlInt", java.io.FileDescriptor::class.java, Int::class.javaPrimitiveType)
            .invoke(os, stream.fd, 0x40044590) // EVIOCGRAB, released by close, including process death
        Log.i(TAG, "External keyboard routed to display $display")
        try {
            while (active()) {
                if (Os.poll(poll, 80) == 0) continue
                if (!active() || !unlocked() || poll[0].revents.toInt() != OsConstants.POLLIN) break
                val count = stream.read(buffer)
                if (count <= 0 || count % 24 != 0) break
                for (i in 0 until count step 24) {
                    val type = data.getShort(i + 16).toInt()
                    val scan = data.getShort(i + 18).toInt()
                    if (type == 0 && scan == 3) return // SYN_DROPPED
                    if (type == 1 && active()) keys.accept(scan, data.getInt(i + 20))
                }
            }
        } finally {
            keys.cancel()
            Log.i(TAG, "External keyboard released")
        }
    }

    private inner class Keys {
        private val held = mutableMapOf<Int, Long>()
        private val consumed = mutableSetOf<Int>()
        private var toggles = 0
        private var cycling = false
        private var repeats = 0
        private var metaSoloPending = false

        fun cancel() {
            if (cycling) runCatching { listener.shortcut(display, KeyEvent.KEYCODE_ESCAPE, true, 0, true) }
            for ((scan, time) in held) if (scan !in consumed) {
                runCatching { send(scan, time, false, 0, KeyEvent.FLAG_CANCELED) }
            }
        }

        fun accept(scan: Int, value: Int) {
            val key = layout[scan] ?: return
            if (value !in 0..2 || (value != 1 && scan !in held)) return
            val down = value != 0
            val now = SystemClock.uptimeMillis()
            val time = if (down) held.getOrPut(scan) { now } else held.remove(scan) ?: return
            if (value == 1) toggles = toggles xor when (key) {
                KeyEvent.KEYCODE_CAPS_LOCK -> KeyEvent.META_CAPS_LOCK_ON
                KeyEvent.KEYCODE_NUM_LOCK -> KeyEvent.META_NUM_LOCK_ON
                KeyEvent.KEYCODE_SCROLL_LOCK -> KeyEvent.META_SCROLL_LOCK_ON
                else -> 0
            }
            val meta = KeyEvent.normalizeMetaState(held.keys.fold(toggles) { mask, s -> mask or modifier(layout[s]) })
            val isMetaKey = key == KeyEvent.KEYCODE_META_LEFT || key == KeyEvent.KEYCODE_META_RIGHT
            if (isMetaKey && value != 2) {
                val otherMods = meta and (KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON or KeyEvent.META_SHIFT_ON) != 0
                if (down && !otherMods) {
                    metaSoloPending = true
                    runCatching { listener.shortcut(display, key, true, meta, cycling) }
                } else if (!down && metaSoloPending) {
                    metaSoloPending = false
                    if (!cycling) {
                        runCatching { listener.shortcut(display, key, false, meta, false) }
                    }
                }
            } else if (down) {
                metaSoloPending = false
            }
            val chord = KeyChord(key, down, meta and KeyEvent.META_CTRL_ON != 0,
                meta and KeyEvent.META_ALT_ON != 0, meta and KeyEvent.META_SHIFT_ON != 0,
                meta and KeyEvent.META_META_ON != 0)
            val command = ShortcutRouter.route(chord, preset, cycling)
            if (command != null && value != 2) {
                listener.shortcut(display, key, down, meta, cycling)
                cycling = command is ShortcutCommand.CycleSwitcher
                if (down) consumed.add(scan)
            }
            // Android handles Meta/Alt alone globally. Retain their flags on ordinary app keys.
            if (key in systemModifiers || (if (down) scan in consumed else consumed.remove(scan))) return
            repeats = if (value == 2) repeats + 1 else 0
            check(send(scan, time, down, meta, 0))
        }

        private fun send(scan: Int, time: Long, down: Boolean, meta: Int, flags: Int) =
            inject(KeyEvent(time, SystemClock.uptimeMillis(), if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
                layout.getValue(scan), if (down) repeats else 0, meta, -1, scan, flags, InputDevice.SOURCE_KEYBOARD))
    }

    private companion object {
        const val TAG = "FlipDeXKeyboard"
        val systemModifiers = setOf(KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT,
            KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT)
        fun modifier(key: Int?) = when (key) {
            KeyEvent.KEYCODE_SHIFT_LEFT -> KeyEvent.META_SHIFT_LEFT_ON
            KeyEvent.KEYCODE_SHIFT_RIGHT -> KeyEvent.META_SHIFT_RIGHT_ON
            KeyEvent.KEYCODE_CTRL_LEFT -> KeyEvent.META_CTRL_LEFT_ON
            KeyEvent.KEYCODE_CTRL_RIGHT -> KeyEvent.META_CTRL_RIGHT_ON
            KeyEvent.KEYCODE_META_LEFT -> KeyEvent.META_META_LEFT_ON
            KeyEvent.KEYCODE_META_RIGHT -> KeyEvent.META_META_RIGHT_ON
            KeyEvent.KEYCODE_ALT_LEFT -> KeyEvent.META_ALT_LEFT_ON
            KeyEvent.KEYCODE_ALT_RIGHT -> KeyEvent.META_ALT_RIGHT_ON
            else -> 0
        }
    }
}
