package dev.flipdex.desktop.core

/**
 * Pure pixel rectangle (Android-independent so geometry can be unit-tested on JVM).
 */
data class RectPx(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val isEmpty: Boolean get() = width <= 0 || height <= 0
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2

    fun contains(x: Float, y: Float): Boolean =
        x >= left && x <= right && y >= top && y <= bottom
}

enum class SnapLayout(val label: String) {
    LEFT("Nửa trái"),
    RIGHT("Nửa phải"),
    TOP_LEFT("Góc trên trái"),
    TOP_RIGHT("Góc trên phải"),
    BOTTOM_LEFT("Góc dưới trái"),
    BOTTOM_RIGHT("Góc dưới phải"),
    LEFT_TWO_THIRDS("Trái 2/3"),
    RIGHT_ONE_THIRD("Phải 1/3"),
    LEFT_ONE_THIRD("Trái 1/3"),
    RIGHT_TWO_THIRDS("Phải 2/3"),
    MAXIMIZE("Toàn màn hình"),
    CENTER("Giữa màn hình"),
    CASCADE("Xếp tầng"),
}

enum class ArrowDirection { LEFT, RIGHT, UP, DOWN }

sealed interface WinArrowResult {
    data class Snap(val layout: SnapLayout, val bounds: RectPx) : WinArrowResult
    data class Restore(val bounds: RectPx) : WinArrowResult
    data object Minimize : WinArrowResult
}

data class WorkAreaInsets(
    val top: Int = 0,
    val bottom: Int = 0,
    val left: Int = 0,
    val right: Int = 0,
)

/**
 * Deterministic desktop window geometry engine supporting macOS Sequoia & Windows 11 Snap Layouts.
 */
object WindowSnapper {
    const val DEFAULT_GAP_PX = 8
    const val DEFAULT_MIN_WIDTH_PX = 360
    const val DEFAULT_MIN_HEIGHT_PX = 240
    const val CASCADE_STEP_PX = 44

    fun computeWorkArea(
        displayWidth: Int,
        displayHeight: Int,
        insets: WorkAreaInsets,
    ): RectPx {
        val l = insets.left.coerceIn(0, displayWidth)
        val t = insets.top.coerceIn(0, displayHeight)
        val r = (displayWidth - insets.right).coerceIn(l, displayWidth)
        val b = (displayHeight - insets.bottom).coerceIn(t, displayHeight)
        return RectPx(l, t, r, b)
    }

    fun computeBounds(
        layout: SnapLayout,
        workArea: RectPx,
        gapPx: Int = DEFAULT_GAP_PX,
        minWidthPx: Int = DEFAULT_MIN_WIDTH_PX,
        minHeightPx: Int = DEFAULT_MIN_HEIGHT_PX,
        currentBounds: RectPx? = null,
        cascadeIndex: Int = 0,
    ): RectPx {
        if (workArea.isEmpty) return workArea
        val g = gapPx.coerceAtLeast(0).coerceAtMost(minOf(workArea.width, workArea.height) / 8)
        val innerL = workArea.left + g
        val innerT = workArea.top + g
        val innerR = workArea.right - g
        val innerB = workArea.bottom - g
        val innerW = (innerR - innerL).coerceAtLeast(1)
        val innerH = (innerB - innerT).coerceAtLeast(1)

        val halfW = (innerW - g) / 2
        val halfH = (innerH - g) / 2
        val rightColL = innerL + halfW + g
        val bottomRowT = innerT + halfH + g

        val twoThirdsW = ((innerW - g) * 2) / 3
        val oneThirdW = (innerW - g) - twoThirdsW

        val raw = when (layout) {
            SnapLayout.MAXIMIZE -> RectPx(innerL, innerT, innerR, innerB)
            SnapLayout.LEFT -> RectPx(innerL, innerT, innerL + halfW, innerB)
            SnapLayout.RIGHT -> RectPx(rightColL, innerT, innerR, innerB)
            SnapLayout.TOP_LEFT -> RectPx(innerL, innerT, innerL + halfW, innerT + halfH)
            SnapLayout.TOP_RIGHT -> RectPx(rightColL, innerT, innerR, innerT + halfH)
            SnapLayout.BOTTOM_LEFT -> RectPx(innerL, bottomRowT, innerL + halfW, innerB)
            SnapLayout.BOTTOM_RIGHT -> RectPx(rightColL, bottomRowT, innerR, innerB)
            SnapLayout.LEFT_TWO_THIRDS -> RectPx(innerL, innerT, innerL + twoThirdsW, innerB)
            SnapLayout.RIGHT_ONE_THIRD -> RectPx(innerL + twoThirdsW + g, innerT, innerR, innerB)
            SnapLayout.LEFT_ONE_THIRD -> RectPx(innerL, innerT, innerL + oneThirdW, innerB)
            SnapLayout.RIGHT_TWO_THIRDS -> RectPx(innerL + oneThirdW + g, innerT, innerR, innerB)
            SnapLayout.CENTER -> {
                val prefW = currentBounds?.takeIf { !it.isEmpty && it.width < innerW }?.width
                    ?: (innerW * 72 / 100)
                val prefH = currentBounds?.takeIf { !it.isEmpty && it.height < innerH }?.height
                    ?: (innerH * 78 / 100)
                val w = prefW.coerceIn(minOf(minWidthPx, innerW), innerW)
                val h = prefH.coerceIn(minOf(minHeightPx, innerH), innerH)
                val l = innerL + (innerW - w) / 2
                val t = innerT + (innerH - h) / 2
                RectPx(l, t, l + w, t + h)
            }
            SnapLayout.CASCADE -> {
                val w = (innerW * 64 / 100).coerceIn(minOf(minWidthPx, innerW), innerW)
                val h = (innerH * 72 / 100).coerceIn(minOf(minHeightPx, innerH), innerH)
                val maxShiftX = (innerW - w).coerceAtLeast(1)
                val maxShiftY = (innerH - h).coerceAtLeast(1)
                val steps = minOf(maxShiftX / CASCADE_STEP_PX, maxShiftY / CASCADE_STEP_PX).coerceAtLeast(1)
                val idx = ((cascadeIndex % (steps + 1)) + (steps + 1)) % (steps + 1)
                val l = innerL + idx * CASCADE_STEP_PX
                val t = innerT + idx * CASCADE_STEP_PX
                RectPx(l, t, (l + w).coerceAtMost(innerR), (t + h).coerceAtMost(innerB))
            }
        }
        return clampToWorkArea(raw, workArea, minWidthPx, minHeightPx)
    }

    /**
     * Windows 11 Aero Snap state machine for Win + Arrow keys.
     */
    fun nextForWinArrow(
        direction: ArrowDirection,
        currentBounds: RectPx,
        workArea: RectPx,
        restoreBounds: RectPx?,
        gapPx: Int = DEFAULT_GAP_PX,
    ): WinArrowResult {
        val detected = detectCurrentSnap(currentBounds, workArea, gapPx)
        return when (direction) {
            ArrowDirection.LEFT -> when (detected) {
                SnapLayout.RIGHT, SnapLayout.TOP_RIGHT, SnapLayout.BOTTOM_RIGHT ->
                    restoreBounds?.takeIf { !it.isEmpty }
                        ?.let { WinArrowResult.Restore(clampToWorkArea(it, workArea)) }
                        ?: WinArrowResult.Snap(SnapLayout.CENTER, computeBounds(SnapLayout.CENTER, workArea, gapPx))
                else -> WinArrowResult.Snap(SnapLayout.LEFT, computeBounds(SnapLayout.LEFT, workArea, gapPx))
            }
            ArrowDirection.RIGHT -> when (detected) {
                SnapLayout.LEFT, SnapLayout.TOP_LEFT, SnapLayout.BOTTOM_LEFT ->
                    restoreBounds?.takeIf { !it.isEmpty }
                        ?.let { WinArrowResult.Restore(clampToWorkArea(it, workArea)) }
                        ?: WinArrowResult.Snap(SnapLayout.CENTER, computeBounds(SnapLayout.CENTER, workArea, gapPx))
                else -> WinArrowResult.Snap(SnapLayout.RIGHT, computeBounds(SnapLayout.RIGHT, workArea, gapPx))
            }
            ArrowDirection.UP -> when (detected) {
                SnapLayout.LEFT -> WinArrowResult.Snap(SnapLayout.TOP_LEFT, computeBounds(SnapLayout.TOP_LEFT, workArea, gapPx))
                SnapLayout.RIGHT -> WinArrowResult.Snap(SnapLayout.TOP_RIGHT, computeBounds(SnapLayout.TOP_RIGHT, workArea, gapPx))
                SnapLayout.BOTTOM_LEFT -> WinArrowResult.Snap(SnapLayout.LEFT, computeBounds(SnapLayout.LEFT, workArea, gapPx))
                SnapLayout.BOTTOM_RIGHT -> WinArrowResult.Snap(SnapLayout.RIGHT, computeBounds(SnapLayout.RIGHT, workArea, gapPx))
                else -> WinArrowResult.Snap(SnapLayout.MAXIMIZE, computeBounds(SnapLayout.MAXIMIZE, workArea, gapPx))
            }
            ArrowDirection.DOWN -> when (detected) {
                SnapLayout.MAXIMIZE ->
                    restoreBounds?.takeIf { !it.isEmpty }
                        ?.let { WinArrowResult.Restore(clampToWorkArea(it, workArea)) }
                        ?: WinArrowResult.Snap(SnapLayout.CENTER, computeBounds(SnapLayout.CENTER, workArea, gapPx))
                SnapLayout.LEFT -> WinArrowResult.Snap(SnapLayout.BOTTOM_LEFT, computeBounds(SnapLayout.BOTTOM_LEFT, workArea, gapPx))
                SnapLayout.RIGHT -> WinArrowResult.Snap(SnapLayout.BOTTOM_RIGHT, computeBounds(SnapLayout.BOTTOM_RIGHT, workArea, gapPx))
                SnapLayout.TOP_LEFT -> WinArrowResult.Snap(SnapLayout.LEFT, computeBounds(SnapLayout.LEFT, workArea, gapPx))
                SnapLayout.TOP_RIGHT -> WinArrowResult.Snap(SnapLayout.RIGHT, computeBounds(SnapLayout.RIGHT, workArea, gapPx))
                else -> WinArrowResult.Minimize
            }
        }
    }

    fun detectCurrentSnap(
        bounds: RectPx,
        workArea: RectPx,
        gapPx: Int = DEFAULT_GAP_PX,
        tolerancePx: Int = 24,
    ): SnapLayout? {
        if (bounds.isEmpty || workArea.isEmpty) return null
        val candidates = listOf(
            SnapLayout.MAXIMIZE,
            SnapLayout.LEFT,
            SnapLayout.RIGHT,
            SnapLayout.TOP_LEFT,
            SnapLayout.TOP_RIGHT,
            SnapLayout.BOTTOM_LEFT,
            SnapLayout.BOTTOM_RIGHT,
        )
        return candidates.firstOrNull { layout ->
            val target = computeBounds(layout, workArea, gapPx)
            kotlin.math.abs(bounds.left - target.left) <= tolerancePx &&
                kotlin.math.abs(bounds.top - target.top) <= tolerancePx &&
                kotlin.math.abs(bounds.right - target.right) <= tolerancePx &&
                kotlin.math.abs(bounds.bottom - target.bottom) <= tolerancePx
        }
    }

    /**
     * Tiles N windows neatly across the work area (1 -> Maximize, 2 -> 50/50, 3 -> Left + 2 Right, 4+ -> 2x2 grid).
     */
    fun computeTileAll(
        count: Int,
        workArea: RectPx,
        gapPx: Int = DEFAULT_GAP_PX,
    ): List<RectPx> {
        if (count <= 0) return emptyList()
        return when (count) {
            1 -> listOf(computeBounds(SnapLayout.MAXIMIZE, workArea, gapPx))
            2 -> listOf(
                computeBounds(SnapLayout.LEFT, workArea, gapPx),
                computeBounds(SnapLayout.RIGHT, workArea, gapPx),
            )
            3 -> listOf(
                computeBounds(SnapLayout.LEFT, workArea, gapPx),
                computeBounds(SnapLayout.TOP_RIGHT, workArea, gapPx),
                computeBounds(SnapLayout.BOTTOM_RIGHT, workArea, gapPx),
            )
            else -> {
                val base = listOf(
                    SnapLayout.TOP_LEFT,
                    SnapLayout.TOP_RIGHT,
                    SnapLayout.BOTTOM_LEFT,
                    SnapLayout.BOTTOM_RIGHT,
                )
                List(count) { idx ->
                    if (idx < base.size) computeBounds(base[idx], workArea, gapPx)
                    else computeBounds(SnapLayout.CASCADE, workArea, gapPx, cascadeIndex = idx - base.size)
                }
            }
        }
    }

    /**
     * Ensures a freeform window never extends underneath the taskbar/dock or macOS menu bar.
     * Returns null if [bounds] is already safely inside [workArea], or the clamped [RectPx] otherwise.
     */
    fun clampWindowIfIntruding(
        bounds: RectPx,
        workArea: RectPx,
        minWidthPx: Int = DEFAULT_MIN_WIDTH_PX,
        minHeightPx: Int = DEFAULT_MIN_HEIGHT_PX,
    ): RectPx? {
        if (bounds.isEmpty || workArea.isEmpty) return null
        val intrudes = bounds.left < workArea.left ||
            bounds.top < workArea.top ||
            bounds.right > workArea.right ||
            bounds.bottom > workArea.bottom
        if (!intrudes) return null
        val clamped = clampToWorkArea(bounds, workArea, minWidthPx, minHeightPx)
        return if (clamped == bounds) null else clamped
    }

    private fun clampToWorkArea(
        rect: RectPx,
        workArea: RectPx,
        minWidthPx: Int = DEFAULT_MIN_WIDTH_PX,
        minHeightPx: Int = DEFAULT_MIN_HEIGHT_PX,
    ): RectPx {
        val effMinW = minOf(minWidthPx, workArea.width)
        val effMinH = minOf(minHeightPx, workArea.height)
        val w = rect.width.coerceIn(effMinW, workArea.width)
        val h = rect.height.coerceIn(effMinH, workArea.height)
        val l = rect.left.coerceIn(workArea.left, (workArea.right - w).coerceAtLeast(workArea.left))
        val t = rect.top.coerceIn(workArea.top, (workArea.bottom - h).coerceAtLeast(workArea.top))
        return RectPx(l, t, l + w, t + h)
    }
}
