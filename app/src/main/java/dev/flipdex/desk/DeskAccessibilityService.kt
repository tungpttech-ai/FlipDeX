package dev.flipdex.desk

import android.accessibilityservice.AccessibilityService
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

class DeskAccessibilityService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var dm: DisplayManager? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = DeskController.onDisplaysChanged(this@DeskAccessibilityService)
        override fun onDisplayRemoved(displayId: Int) = DeskController.onDisplaysChanged(this@DeskAccessibilityService)
        override fun onDisplayChanged(displayId: Int) = DeskController.onDisplaysChanged(this@DeskAccessibilityService)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        dm = getSystemService(DisplayManager::class.java)
        dm?.registerDisplayListener(displayListener, main)
        DeskController.attachAccessibility(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_HOVER_ENTER -> DeskController.onHover(event)
            AccessibilityEvent.TYPE_VIEW_CLICKED -> DeskController.onClick(event)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> DeskController.onWindowStateChanged(this, event)
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        dm?.unregisterDisplayListener(displayListener)
        DeskController.detachAccessibility()
        super.onDestroy()
    }
}
