package dev.flipdex.desktop.core

import kotlin.math.roundToInt

/** All positions are absolute pixels on the virtual display, including during overlay moves. */
internal class WindowDrag(
    val original: RectPx,
    private val work: RectPx,
    restore: RectPx?,
    private val startX: Float,
    private val startY: Float,
    private val edge: Int,
) {
    private val size = if (WindowSnapper.detectCurrentSnap(original, work) != null) {
        restore?.takeUnless { it.isEmpty } ?: WindowSnapper.computeBounds(SnapLayout.CENTER, work)
    } else original
    private val width = size.width.coerceIn(1, work.width)
    private val height = size.height.coerceIn(1, work.height)
    private val grabX = (startX - original.left) / original.width * width
    private val grabY = startY - original.top

    fun move(x: Float, y: Float): RectPx {
        val l = (x - grabX).roundToInt().coerceIn(work.left, work.right - width)
        val t = (y - grabY).roundToInt().coerceIn(work.top, work.bottom - height)
        return RectPx(l, t, l + width, t + height)
    }

    fun snap(x: Float, y: Float): SnapLayout? {
        val left = x <= work.left + edge
        val right = x >= work.right - edge
        val top = y <= work.top + edge
        val bottom = y >= work.bottom - edge
        return when {
            left && top -> SnapLayout.TOP_LEFT
            right && top -> SnapLayout.TOP_RIGHT
            left && bottom -> SnapLayout.BOTTOM_LEFT
            right && bottom -> SnapLayout.BOTTOM_RIGHT
            left -> SnapLayout.LEFT
            right -> SnapLayout.RIGHT
            top -> SnapLayout.MAXIMIZE
            else -> null
        }
    }
}
