package dev.flipdex.reports

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class Failure { CRASH, OVERLAY, SHIZUKU_BIND, VIRTUAL_DISPLAY, COVER_WIDGET, DISPLAY_CHECK, MANUAL, DESKTOP_HOME, HELPER_LOST }

internal class ReportQueue(private val dir: File, private val endpoint: String) {
    private val consent = File(dir, "endpoint-v2")
    @Volatile var enabled = endpoint.isNotEmpty() && consent.isFile && consent.readText() == endpoint
        private set

    init {
        if (!enabled && dir.exists()) setEnabled(false)
    }

    @Synchronized
    fun setEnabled(value: Boolean) {
        if (value && endpoint.isNotEmpty()) {
            dir.mkdirs()
            consent.writeText(endpoint)
            enabled = true
        } else {
            enabled = false
            check(!consent.exists() || consent.delete())
            check(dir.deleteRecursively())
        }
    }

    @Synchronized
    fun pending(): List<File> = if (!enabled) emptyList() else
        dir.listFiles().orEmpty().filter { it.extension == "json" }.sortedBy { it.lastModified() }

    @Synchronized
    fun save(kind: Failure, error: Throwable?, version: Int, sdk: Int, diagnostics: JSONObject? = null): File? {
        if (!enabled) return null
        val id = UUID.randomUUID().toString()
        // Never serialize messages, file names, thread names or arbitrary Logcat output.
        val cause = generateSequence(error) { it.cause }.take(6).lastOrNull()
        val frames = cause?.stackTrace.orEmpty().asSequence()
            .filter { it.className.startsWith("dev.flipdex.") }
            .map { "${it.className}.${it.methodName}:${it.lineNumber}" }
            .filter { FRAME.matches(it) }.take(16).toList()
        val data = JSONObject()
            .put("id", id).put("kind", kind.name).put("time", System.currentTimeMillis())
            .put("version", version).put("sdk", sdk)
            .put("exception", cause?.javaClass?.name?.takeIf(TYPE::matches) ?: "Unknown")
            .put("frames", JSONArray(frames))
        if (diagnostics != null) data.put("diagnostics", diagnostics)
        val tmp = File(dir, "writing.tmp")
        tmp.writeText(data.toString())
        val report = File(dir, "$id.json")
        pending().dropLast(19).forEach { check(it.delete()) }
        check(tmp.renameTo(report))
        return report
    }

    private companion object {
        val TYPE = Regex("[a-zA-Z0-9_.$]{1,180}")
        val FRAME = Regex("[a-zA-Z0-9_.$<>:-]{1,240}")
    }
}
