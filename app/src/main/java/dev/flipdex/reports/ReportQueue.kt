package dev.flipdex.reports

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class Failure { CRASH, OVERLAY, SHIZUKU_BIND, VIRTUAL_DISPLAY, COVER_WIDGET, DISPLAY_CHECK, MANUAL, DESKTOP_HOME, HELPER_LOST }

internal class ReportQueue(
    private val dir: File,
    private val endpoint: String,
    freshInstall: Boolean,
) {
    // An empty endpoint records an explicit off state separately from a first run.
    private val preference = File(dir, "endpoint-v2")
    private val disclosure = File(dir, "disclosure-v3")
    @Volatile var enabled = false
        private set
    @Volatile var disclosed = false
        private set

    val needsDisclosure get() = enabled && !disclosed
    val canSend get() = enabled && disclosed

    init {
        val saved = preference.takeIf { it.isFile }?.readText()
        val savedDisclosure = disclosure.takeIf { it.isFile }?.readText()
        when {
            endpoint.isNotEmpty() && saved == endpoint -> {
                enabled = true
                disclosed = savedDisclosure == endpoint
            }
            freshInstall && !dir.exists() && endpoint.isNotEmpty() -> {
                dir.mkdirs()
                preference.writeText(endpoint)
                enabled = true
                disclosed = false
            }
            else -> setEnabled(false)
        }
    }

    @Synchronized
    fun setEnabled(value: Boolean) {
        val next = value && endpoint.isNotEmpty()
        dir.mkdirs()
        if (next) {
            preference.writeText(endpoint)
            disclosure.writeText(endpoint)
            enabled = true
            disclosed = true
        } else {
            enabled = false
            disclosed = false
            if (!preference.isFile || preference.length() != 0L) preference.writeText("")
            dir.listFiles().orEmpty().filter { it != preference }.forEach { check(it.deleteRecursively()) }
        }
    }

    @Synchronized
    fun acknowledgeDisclosure(keepEnabled: Boolean) {
        setEnabled(keepEnabled)
    }

    @Synchronized
    fun pending(): List<File> = if (!enabled) emptyList() else
        dir.listFiles().orEmpty().filter { it.extension == "json" }.sortedBy { it.lastModified() }

    @Synchronized
    fun save(kind: Failure, error: Throwable?, version: Int, sdk: Int, diagnostics: JSONObject? = null): File? {
        if (!canSend) return null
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
