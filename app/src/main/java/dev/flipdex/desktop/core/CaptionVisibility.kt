package dev.flipdex.desktop.core

// Overlay windows always sit above every app. Use Android's front-to-back task
// order so a background caption cannot draw or intercept clicks over another app.
internal fun visibleCaptionTasks(
    tasks: List<DesktopTaskItem>,
    height: Int,
    fullscreenPeek: Boolean,
    fullscreenTop: Int,
): List<DesktopTaskItem> {
    val windows = tasks.filter { it.visible && !it.minimized && !it.bounds.isEmpty }
    return windows.filterIndexed { index, task ->
        if (task.bounds.width < 260 || (task.fullscreen && !fullscreenPeek)) return@filterIndexed false
        val top = if (task.fullscreen) fullscreenTop else task.bounds.top
        (0 until index).none { i ->
            val front = windows[i].bounds
            front.left < task.bounds.right && front.right > task.bounds.left &&
                front.top < top + height && front.bottom > top
        }
    }.take(6)
}
