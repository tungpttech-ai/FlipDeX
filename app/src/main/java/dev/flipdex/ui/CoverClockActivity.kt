package dev.flipdex.ui

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle
import android.view.Display
import android.view.View
import android.view.WindowInsets
import dev.flipdex.COVER_DISPLAY_ID
import dev.flipdex.R
import dev.flipdex.desk.CoverMode
import dev.flipdex.desk.DeskPrefs

/** Only the clock can appear above keyguard. All controls live in the normal launcher task. */
class CoverClockActivity : Activity() {
    private val guard by lazy { getSystemService(KeyguardManager::class.java) }
    private val prefs by lazy { DeskPrefs(this) }

    private fun allowed() = display?.displayId == COVER_DISPLAY_ID &&
        display?.state == Display.STATE_ON && prefs.coverMode == CoverMode.CLOCK && guard.isKeyguardLocked

    private val checkLock = object : Runnable {
        override fun run() {
            if (!allowed()) finishAndRemoveTask()
            else window.decorView.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!allowed()) {
            finishAndRemoveTask()
            return
        }
        setShowWhenLocked(true)
        setContentView(R.layout.cover_clock)
        window.insetsController?.hide(WindowInsets.Type.systemBars())
        findViewById<View>(R.id.cover_unlock).setOnClickListener {
            guard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = finishAndRemoveTask()
                override fun onDismissError() = finishAndRemoveTask()
            })
        }
        window.decorView.post(checkLock)
    }

    override fun onDestroy() {
        window.decorView.removeCallbacks(checkLock)
        super.onDestroy()
    }
}
