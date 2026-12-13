package dev.flipdex.desk

import dev.flipdex.reports.Diagnostics
import dev.flipdex.reports.Step

import android.accessibilityservice.AccessibilityService
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

class DeskAccessibilityService : AccessibilityService() {
    private val devices = DeskDevices(this)

    override fun onServiceConnected() {
        super.onServiceConnected()
        devices.attach()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_HOVER_ENTER -> DeskController.onHover(event)
            AccessibilityEvent.TYPE_VIEW_CLICKED -> DeskController.onClick(event)
        }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        return DeskController.onHardwareKeyEvent(event)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        devices.detach()
        super.onDestroy()
    }
}

internal class DeskDevices(private val host: android.app.Service) {
    private val main = Handler(Looper.getMainLooper())
    private var dm: DisplayManager? = null
    private var im: InputManager? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            Diagnostics.record(Step.ADDED, displayId, dm?.getDisplay(displayId)?.state ?: -1)
            Diagnostics.checkSoon()
            DeskController.onDisplaysChanged(host)
        }
        override fun onDisplayRemoved(displayId: Int) {
            Diagnostics.record(Step.REMOVED, displayId, dm?.getDisplay(displayId)?.state ?: -1)
            Diagnostics.checkSoon()
            DeskController.onDisplaysChanged(host)
        }
        override fun onDisplayChanged(displayId: Int) {
            Diagnostics.record(Step.CHANGED, displayId, dm?.getDisplay(displayId)?.state ?: -1)
            DeskController.onDisplaysChanged(host)
        }
    }

    private val inputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = handleInputDevice(deviceId)
        override fun onInputDeviceChanged(deviceId: Int) = handleInputDevice(deviceId)
        override fun onInputDeviceRemoved(deviceId: Int) {}
    }

    private fun handleInputDevice(deviceId: Int) {
        val dev = InputDevice.getDevice(deviceId) ?: return
        if (dev.isVirtual || !dev.isExternal) return
        val src = dev.sources
        val hasMouse = (src and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
            (src and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
        val hasKeyboard = (src and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD &&
            dev.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
        if (hasMouse || hasKeyboard) {
            DeskController.onExternalInputConnected(dev.name.orEmpty().ifBlank { "Thiết bị ngoài" }, hasMouse, hasKeyboard)
        }
    }

    fun attach() {
        dm = host.getSystemService(DisplayManager::class.java)
        dm?.registerDisplayListener(displayListener, main)
        im = host.getSystemService(InputManager::class.java)
        im?.registerInputDeviceListener(inputListener, main)
        DeskController.attach(host)
    }

    fun detach() {
        dm?.unregisterDisplayListener(displayListener)
        im?.unregisterInputDeviceListener(inputListener)
        DeskController.detach(host)
    }
}
