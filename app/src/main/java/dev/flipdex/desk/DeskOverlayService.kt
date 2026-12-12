package dev.flipdex.desk

import android.accessibilityservice.AccessibilityService
import android.app.*
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.WindowManager
import dev.flipdex.ui.MainActivity
import rikka.shizuku.Shizuku

internal fun deskOverlayType(host: Context) = if (host is AccessibilityService)
    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

/** Keeps the external desktop alive without activating Chrome's accessibility hover handler. */
class DeskOverlayService : Service() {
    private val devices = DeskDevices(this)
    private val connected = Shizuku.OnBinderReceivedListener { DeskController.onDisplaysChanged(this) }
    private val permission = Shizuku.OnRequestPermissionResultListener { _, _ -> DeskController.onDisplaysChanged(this) }

    override fun onBind(intent: Intent?) = null

    private var connectedMode: CoverMode? = null
    private var connectedMonitor: Boolean? = null

    fun showConnection(present: Boolean) {
        val mode = DeskPrefs(this).coverMode
        if (connectedMonitor == present && connectedMode == mode) return
        connectedMonitor = present
        connectedMode = mode
        val channel = "desktop"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "FlipDeX", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(41, Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("FlipDeX")
            .setContentText(when {
                present -> "Chạm để quản lý phiên DeX"
                mode == CoverMode.FLOATING -> "Widget màn hình phụ"
                mode == CoverMode.CLOCK -> "Đồng hồ và ứng dụng màn hình phụ"
                mode == CoverMode.LAUNCHER -> "Launcher màn hình phụ"
                else -> "Đang chờ kết nối HDMI / USB-C"
            })
            .setContentIntent(open).setOngoing(true).build())
    }

    override fun onCreate() {
        super.onCreate()
        showConnection(DeskController.findExternalMonitor(this) != null)
        if (!Settings.canDrawOverlays(this) || DeskController.state.value.accessibilityReady) {
            stopSelf()
            return
        }
        devices.attach()
        Shizuku.addBinderReceivedListenerSticky(connected)
        Shizuku.addRequestPermissionResultListener(permission)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra("manual", false) == true) DeskController.start()
        if (!DeskController.isRunning && !DeskPrefs(this).keepService) stopSelf()
        return if (DeskPrefs(this).keepService) START_STICKY else START_NOT_STICKY
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(connected)
        Shizuku.removeRequestPermissionResultListener(permission)
        devices.detach()
        super.onDestroy()
    }

    companion object {
        fun launch(ctx: Context, manual: Boolean) {
            ctx.startForegroundService(Intent(ctx, DeskOverlayService::class.java).putExtra("manual", manual))
        }
    }
}


// Android can restart the HDMI listener after reboot, before Shizuku becomes available.
class DeskBootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED) || !DeskPrefs(context).keepService ||
            !Settings.canDrawOverlays(context)) return
        runCatching { DeskOverlayService.launch(context, manual = false) }
            .onFailure { android.util.Log.w("FlipDeX", "Android blocked automatic startup", it) }
    }
}
