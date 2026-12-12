package dev.flipdex.desktop.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

@Composable
internal fun Modifier.reorderPin(pkg: String, pins: List<String>, callbacks: DesktopShellCallbacks): Modifier {
    val index = pins.indexOf(pkg)
    if (index < 0 || pins.size < 2) return this
    var offset by remember(pkg, pins) { mutableFloatStateOf(0f) }
    return zIndex(if (offset == 0f) 0f else 1f)
        .graphicsLayer { translationX = offset }
        .pointerInput(pkg, pins) {
            detectHorizontalDragGestures(
                onDragCancel = { offset = 0f },
                onDragEnd = {
                    val to = (index + (offset / size.width.coerceAtLeast(1)).roundToInt())
                        .coerceIn(pins.indices)
                    offset = 0f
                    if (index != to) callbacks.onReorderPin(pkg, to)
                }
            ) { change, dx ->
                change.consume()
                offset = (offset + dx).coerceIn(-index * size.width.toFloat(),
                    (pins.lastIndex - index) * size.width.toFloat())
            }
        }
}
