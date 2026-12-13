package dev.flipdex

import android.app.Application

const val COVER_DISPLAY_ID = 1

class FlipDeXApp : Application() {
    override fun onCreate() {
        super.onCreate()
        dev.flipdex.reports.Reports.install(this)
    }
}
