package dev.flipdex.reports

import android.content.Context
import android.os.Build
import androidx.work.*
import dev.flipdex.BuildConfig
import java.io.File
import java.net.URL
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

object Reports {
    private const val TAG = "flipdex-reports"
    private val writer = Executors.newSingleThreadExecutor()
    private var queue: ReportQueue? = null
    private lateinit var app: Context
    private lateinit var work: WorkManager
    val enabled get() = queue?.enabled == true
    val needsDisclosure get() = available && queue?.needsDisclosure == true
    val canUpload get() = available && queue?.canSend == true
    val available get() = queue != null && BuildConfig.REPORT_URL.isNotEmpty()

    fun install(context: Context) {
        val store = runCatching {
            app = context.applicationContext
            work = WorkManager.getInstance(context)
            val info = context.packageManager.getPackageInfo(
                context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0L)
            )
            // Older builds removed the entire queue on opt-out, so absence on upgrade is ambiguous.
            ReportQueue(
                File(context.noBackupFilesDir, "reports"), BuildConfig.REPORT_URL,
                freshInstall = info.firstInstallTime == info.lastUpdateTime
            )
        }.getOrNull() ?: return
        queue = store
        if (!available) return
        val previous = Thread.getDefaultUncaughtExceptionHandler() ?: return
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                // Android may kill the process immediately. Schedule on next launch.
                runCatching { save(Failure.CRASH, error) }
            } finally {
                previous.uncaughtException(thread, error)
            }
        }
        if (canUpload) {
            writer.execute { runCatching { store.pending().forEach(::schedule) } }
        }
    }

    fun setEnabled(value: Boolean): Boolean = runCatching {
        val store = queue ?: return false
        store.setEnabled(value)
        if (!value) {
            Diagnostics.clear()
            work.cancelAllWorkByTag(TAG)
        } else if (canUpload) {
            writer.execute { runCatching { store.pending().forEach(::schedule) } }
        }
        enabled == value
    }.getOrDefault(false)

    fun acknowledgeDisclosure(keepEnabled: Boolean): Boolean = setEnabled(keepEnabled)

    fun pendingCount(): Int = runCatching { queue?.pending()?.size ?: 0 }.getOrDefault(0)

    private fun save(kind: Failure, error: Throwable?): File? {
        if (!canUpload) return null
        val details = runCatching { Diagnostics.snapshot(app) }.getOrNull()
        if (kind == Failure.MANUAL && details == null) return null
        return queue?.save(kind, error, BuildConfig.VERSION_CODE, Build.VERSION.SDK_INT, details)
    }

    fun manual(): String? = runCatching {
        if (!canUpload) return null
        Diagnostics.record(Step.MANUAL)
        save(Failure.MANUAL, null)?.also(::schedule)?.nameWithoutExtension?.take(8)
    }.getOrNull()

    fun capture(kind: Failure, error: Throwable? = null) {
        if (canUpload) writer.execute { runCatching { save(kind, error)?.let(::schedule) } }
    }

    private fun schedule(file: File) {
        val request = OneTimeWorkRequestBuilder<ReportWorker>()
            .addTag(TAG)
            .setInputData(workDataOf("file" to file.name))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniqueWork("$TAG-${file.name}", ExistingWorkPolicy.KEEP, request)
    }

    internal fun pending(name: String) = if (!canUpload) null else queue?.pending()?.find { it.name == name }
}

class ReportWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        if (!Reports.canUpload) return Result.success()
        val file = Reports.pending(inputData.getString("file") ?: return Result.failure())
            ?: return Result.success()
        val status = runCatching {
            val bytes = file.readBytes()
            val connection = URL(BuildConfig.REPORT_URL).openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                if (isStopped || !Reports.canUpload || !file.exists()) return Result.success()
                connection.outputStream.use { it.write(bytes) }
                connection.responseCode
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(-1)
        if (status == -1 || status == 408 || status == 429 || status >= 500) return Result.retry()
        file.delete()
        return if (status in 200..299) Result.success() else Result.failure()
    }
}
