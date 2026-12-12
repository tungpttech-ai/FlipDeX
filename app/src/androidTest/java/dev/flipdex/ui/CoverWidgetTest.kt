package dev.flipdex.ui

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.pm.PackageManager
import android.content.ComponentName
import android.widget.GridView
import dev.flipdex.R
import android.appwidget.AppWidgetHostView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CoverWidgetTest {
    @get:Rule val rule = createAndroidComposeRule<CoverLauncherActivity>()

    @Test fun coverProviderDeclaresSamsungSubScreenAndKeyguard() {
        val ctx = rule.activity
        val receiver = ctx.packageManager.getReceiverInfo(
            ComponentName(ctx, CoverWidget::class.java), PackageManager.GET_META_DATA)
        receiver.loadXmlMetaData(ctx.packageManager, "com.samsung.android.appwidget.provider")!!.use {
            while (it.next() != org.xmlpull.v1.XmlPullParser.START_TAG) {
                check(it.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT)
            }
            assertEquals("samsung-appwidget-provider", it.name)
            assertEquals("sub_screen", it.getAttributeValue(null, "display"))
        }
        receiver.loadXmlMetaData(ctx.packageManager, AppWidgetManager.META_DATA_APPWIDGET_PROVIDER)!!.use {
            while (it.next() != org.xmlpull.v1.XmlPullParser.START_TAG) {
                check(it.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT)
            }
            assertEquals(AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD,
                it.getAttributeIntValue("http://schemas.android.com/apk/res/android", "widgetCategory", -1))
        }
    }

    @Test fun lockShortcutIsTransparentAndClickable() {
        val ctx = rule.activity
        val views = LockAppsWidget().views(ctx)
        rule.runOnIdle {
            val shortcut = views.apply(ctx, AppWidgetHostView(ctx))
            assertEquals(R.id.lock_apps, shortcut.id)
            assertEquals(0, shortcut.background.alpha)
            assertTrue(shortcut.hasOnClickListeners())
        }
    }

    @Test fun nativeGridShowsInstalledApps() {
        val ctx = rule.activity
        val views = CoverWidget().views(ctx)
        rule.runOnIdle {
            val widget = views.apply(ctx, AppWidgetHostView(ctx))
            val grid = widget.findViewById<GridView>(R.id.cover_grid)
            assertTrue(grid.adapter.count > 0)
            assertEquals(0, widget.background.alpha)
        }
    }

    @Test fun coverLauncherRoutesToEachPage() {
        val ctx = rule.activity
        val original = ctx.intent
        fun tap(page: CoverPage) {
            rule.runOnIdle { ctx.startActivity(page.intent(ctx)) }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
        try {
            tap(CoverPage.DEX)
            rule.waitUntil(5000) { CoverPage.from(ctx.intent) == CoverPage.DEX }
            rule.onNodeWithText("App DeX").assertIsDisplayed()
            tap(CoverPage.TOUCHPAD)
            rule.waitUntil(5000) { CoverPage.from(ctx.intent) == CoverPage.TOUCHPAD }
            rule.onNodeWithTag("laptop_touchpad_surface").assertIsDisplayed()
            val bounds = ctx.windowManager.currentWindowMetrics.bounds
            val pad = rule.onNodeWithTag("laptop_touchpad_surface").fetchSemanticsNode()
            assertEquals(bounds.width(), pad.size.width)
            assertEquals(bounds.height(), pad.size.height)
            rule.onNodeWithContentDescription("Thu nhỏ").performClick()
            rule.onNodeWithContentDescription("Toàn màn hình").performClick()
            rule.onNodeWithContentDescription("Thu nhỏ").assertIsDisplayed()
            tap(CoverPage.APPS)
            rule.waitUntil(5000) { CoverPage.from(ctx.intent) == CoverPage.APPS }
            rule.onNodeWithTag("cover_apps").assertIsDisplayed()
            if (dev.flipdex.desk.DeskController.state.value.virtualDisplayId < 0) {
                rule.onNodeWithTag("cover_widget").assertDoesNotExist()
                rule.onNodeWithText("Tìm app", substring = true).assertDoesNotExist()
                rule.onNodeWithText("Touchpad").assertDoesNotExist()
            } else {
                rule.onNodeWithTag("cover_widget").assertIsDisplayed()
            }
        } finally {
            // ActivityScenario tracks the launch intent when waiting for destruction.
            rule.runOnIdle { ctx.intent = original }
        }
    }
}
