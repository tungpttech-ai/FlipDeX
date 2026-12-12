package dev.flipdex.desktop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotlightSearchEngineTest {
    private val sampleApps = listOf(
        SearchableApp("com.android.settings", "Cài Đặt"),
        SearchableApp("com.android.chrome", "Chrome"),
        SearchableApp("com.samsung.android.dialer", "Điện Thoại"),
        SearchableApp("com.google.android.youtube", "YouTube"),
    )

    private val openTasks = listOf(
        DesktopTaskItem(taskId = 42, pkg = "com.android.chrome", label = "Chrome", visible = true, focused = true),
    )

    @Test
    fun vietnameseAccentFoldingMatchesCleanly() {
        assertEquals("cai dat", SpotlightSearchEngine.normalize("Cài Đặt"))
        assertEquals("dien thoai", SpotlightSearchEngine.normalize("Điện Thoại"))

        val results = SpotlightSearchEngine.search("cai dat", sampleApps, openTasks)
        assertTrue(results.any { it.packageName == "com.android.settings" })

        val phoneResults = SpotlightSearchEngine.search("dien thoai", sampleApps, openTasks)
        assertTrue(phoneResults.any { it.packageName == "com.samsung.android.dialer" })
    }

    @Test
    fun openWindowsRankAboveUnopenedAppWithSameName() {
        val results = SpotlightSearchEngine.search("chrome", sampleApps, openTasks)
        assertEquals(SearchResultKind.OPEN_WINDOW, results.first().kind)
        assertEquals(42, results.first().taskId)
    }

    @Test
    fun builtInDesktopCommandsAreSearchable() {
        val results = SpotlightSearchEngine.search("macos", sampleApps, openTasks)
        assertTrue(results.any { it.kind == SearchResultKind.COMMAND && it.commandId == "mode_macos" })
    }

    @Test
    fun calculatorEvaluatesSafeExpressionsAndRejectsInvalidOnes() {
        assertEquals(960.0, SpotlightSearchEngine.evaluateMathExpression("1920/2")!!, 0.0001)
        assertEquals(100.0, SpotlightSearchEngine.evaluateMathExpression("(12 + 8) * 5")!!, 0.0001)
        assertNull(SpotlightSearchEngine.evaluateMathExpression("10/0"))
        assertNull(SpotlightSearchEngine.evaluateMathExpression("42"))

        val results = SpotlightSearchEngine.search("1920/2", sampleApps, openTasks)
        assertEquals(SearchResultKind.CALCULATOR, results.first().kind)
        assertEquals("= 960", results.first().title)
    }

    @Test
    fun deeplyNestedParenthesesDoNotThrowStackOverflow() {
        val evil = "(".repeat(2000) + "1+1" + ")".repeat(2000)
        assertNull(SpotlightSearchEngine.evaluateMathExpression(evil))
    }
}
