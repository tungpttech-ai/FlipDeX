package dev.flipdex.ui

import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.flipdex.desktop.core.DesktopOsPreset

@Composable
internal fun FullscreenTouchpad(
    sensitivity: Float,
    naturalScroll: Boolean,
    osPreset: DesktopOsPreset,
    compact: Boolean,
    onExit: () -> Unit,
) {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        if (window == null) return@DisposableEffect onDispose {}
        val decor = window.decorView
        val controller = window.insetsController ?: return@DisposableEffect onDispose {}
        val originalInsets = decor.rootWindowInsets
        val originalBehavior = controller.systemBarsBehavior
        val originalCutout = window.attributes.layoutInDisplayCutoutMode
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        window.setDecorFitsSystemWindows(false)
        controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsets.Type.ime() or WindowInsets.Type.systemBars())
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) controller.hide(WindowInsets.Type.systemBars())
        }
        decor.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        onDispose {
            decor.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            controller.systemBarsBehavior = originalBehavior
            window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = originalCutout }
            window.setDecorFitsSystemWindows(true)
            for (type in listOf(WindowInsets.Type.statusBars(), WindowInsets.Type.navigationBars())) {
                if (originalInsets?.isVisible(type) != false) controller.show(type)
            }
        }
    }

    BackHandler(onBack = onExit)
    var touching by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        LaptopTouchpadSurface(
            sensitivity = sensitivity,
            naturalScroll = naturalScroll,
            osPreset = osPreset,
            compact = compact,
            showClickpadButtons = false,
            cornerRadius = 0.dp,
            onPointerActiveChange = { touching = it },
            modifier = Modifier.fillMaxSize(),
        )
        // Keep only the exit control clear of the camera, not the entire gesture surface.
        IconButton(
            onClick = onExit,
            enabled = !touching,
            modifier = Modifier.align(Alignment.TopEnd).displayCutoutPadding().padding(4.dp),
        ) {
            Icon(
                Icons.Outlined.FullscreenExit, "Thu nhỏ",
                modifier = Modifier.size(34.dp).background(Color(0xAA30354A), CircleShape).padding(7.dp),
                tint = Lavender,
            )
        }
    }
}
