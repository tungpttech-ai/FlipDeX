package dev.flipdex.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DeckNavigationTest {
    @get:Rule val rule = createAndroidComposeRule<TouchpadDeckActivity>()

    @Test
    fun switchModesAndRestoreKeyboardAfterFullscreen() {
        rule.onNodeWithText("Tìm kiếm").assertIsDisplayed()
        rule.onNodeWithText("Touchpad").performClick()
        rule.onNodeWithText("Chia cửa sổ").assertIsDisplayed()
        rule.onNodeWithTag("laptop_touchpad_surface").assertIsDisplayed()
        rule.onNodeWithText("Bàn phím").performClick()
        rule.onNodeWithText("Ctrl").assertIsDisplayed()
        rule.onNodeWithContentDescription("Toàn màn hình").performClick()
        rule.onNodeWithText("Ctrl").assertDoesNotExist()
        rule.onNodeWithText("Deck").assertDoesNotExist()
        val bounds = rule.activity.windowManager.currentWindowMetrics.bounds
        val pad = rule.onNodeWithTag("laptop_touchpad_surface").fetchSemanticsNode()
        assertEquals(bounds.width(), pad.size.width)
        assertEquals(bounds.height(), pad.size.height)
        rule.onNodeWithContentDescription("Thu nhỏ").performClick()
        rule.onNodeWithText("Ctrl").assertIsDisplayed()
        rule.onNodeWithText("Phím tắt").performClick()
        rule.onNodeWithText("Tìm kiếm").assertIsDisplayed()
    }
}
