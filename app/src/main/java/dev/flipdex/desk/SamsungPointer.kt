package dev.flipdex.desk

import android.os.Build
import android.view.PointerIcon

/**
 * One UI rejects setPointerIcon for injected device -1. Observe only its fixed
 * pointer-type diagnostics, restricted to visible desktop UIDs. Never persist lines.
 */
internal class SamsungPointer(private val display: Int, private val listener: IDeskTaskListener) {
    private var current = ""
    private var reader: Process? = null

    @Synchronized fun update(uids: Set<Int>) {
        if (!Build.MANUFACTURER.equals("samsung", true)) return
        val ids = uids.sorted().joinToString(",")
        if (current == ids) return
        current = ids
        reader?.destroy()
        reader = null
        if (ids.isEmpty()) {
            runCatching { listener.pointerIcon(display, PointerIcon.TYPE_ARROW) }
            return
        }
        val filter = "^updatePointerIcon : PointerIcon\\{type=[A-Z_]+, hotspotX=[0-9.]+, hotspotY=[0-9.]+\\}$"
        val process = runCatching {
            ProcessBuilder("/system/bin/logcat", "-b", "main", "-T", "1", "--uid=$ids",
                "-v", "brief", "-e", filter, "*:I").start()
        }.getOrNull() ?: return
        reader = process
        Thread({
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (!line.startsWith("I/VRI[")) continue
                        val type = when (line.substringAfter("type=").substringBefore(',')) {
                            "TEXT", "VERTICAL_TEXT" -> PointerIcon.TYPE_TEXT
                            "HAND" -> PointerIcon.TYPE_HAND
                            "CROSSHAIR" -> PointerIcon.TYPE_CROSSHAIR
                            else -> PointerIcon.TYPE_ARROW
                        }
                        synchronized(this) {
                            if (reader !== process) return@Thread
                            listener.pointerIcon(display, type)
                        }
                    }
                }
            } catch (_: Exception) {
                // Service stopped or diagnostics unavailable.
            } finally {
                process.destroy()
            }
        }, "flipdex-pointer-shapes").start()
    }
}
