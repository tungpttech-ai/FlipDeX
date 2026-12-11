package dev.flipdex.shizuku

import android.content.Context
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

object ShizukuShell {
    private const val TIMEOUT_SECONDS = 20L

    fun installed(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun running(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Exception) {
        false
    }

    fun allowed(): Boolean = try {
        running() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) {
        false
    }

    fun request(code: Int = 1001) {
        try {
            if (running() && !allowed()) {
                Shizuku.requestPermission(code)
            }
        } catch (_: Exception) {
        }
    }

    private var listeners: Triple<
        Shizuku.OnBinderReceivedListener,
        Shizuku.OnBinderDeadListener,
        Shizuku.OnRequestPermissionResultListener
    >? = null

    fun listen(onChange: () -> Unit) {
        unlisten()
        val l = Triple(
            Shizuku.OnBinderReceivedListener { onChange() },
            Shizuku.OnBinderDeadListener { onChange() },
            Shizuku.OnRequestPermissionResultListener { _, _ -> onChange() },
        )
        Shizuku.addBinderReceivedListenerSticky(l.first)
        Shizuku.addBinderDeadListener(l.second)
        Shizuku.addRequestPermissionResultListener(l.third)
        listeners = l
    }

    fun unlisten() {
        listeners?.let {
            Shizuku.removeBinderReceivedListener(it.first)
            Shizuku.removeBinderDeadListener(it.second)
            Shizuku.removeRequestPermissionResultListener(it.third)
        }
        listeners = null
    }

    private val newProcess by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        ).apply { isAccessible = true }
    }

    data class Result(val exit: Int, val out: String)

    private fun exec(cmd: Array<out String>): Result? {
        return try {
            val process = if (allowed()) {
                newProcess.invoke(null, arrayOf(*cmd), null, null) as Process
            } else {
                Runtime.getRuntime().exec(cmd)
            }
            val stdout = ByteArrayOutputStream()
            val stderr = ByteArrayOutputStream()
            val tOut = Thread { runCatching { process.inputStream.copyTo(stdout) } }.apply { start() }
            val tErr = Thread { runCatching { process.errorStream.copyTo(stderr) } }.apply { start() }
            val finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return null
            }
            tOut.join(1_000)
            tErr.join(1_000)
            val combined = buildString {
                val o = stdout.toString(Charsets.UTF_8.name()).trim()
                val e = stderr.toString(Charsets.UTF_8.name()).trim()
                if (o.isNotEmpty()) append(o)
                if (e.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    append(e)
                }
            }
            Result(process.exitValue(), combined)
        } catch (_: Exception) {
            null
        }
    }

    fun output(vararg cmd: String): String? = exec(cmd)?.out
    fun run(vararg cmd: String): Boolean = exec(cmd)?.exit == 0
}
