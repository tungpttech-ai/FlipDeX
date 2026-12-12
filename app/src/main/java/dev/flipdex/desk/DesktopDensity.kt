package dev.flipdex.desk

/** Keep a Full HD desktop near 1920 × 1080 logical pixels, independent of phone DPI. */
internal object DesktopDensity {
    const val AUTO = 0
    val choices = listOf(AUTO, 120, 140, 160, 180, 200, 240)

    fun resolve(choice: Int, width: Int, height: Int): Int {
        if (choice != AUTO && choice in choices) return choice
        val shortSide = minOf(width, height)
        if (shortSide <= 0) return 160
        return ((shortSide * 160 + 540) / 1080).coerceIn(120, 320)
    }
}
