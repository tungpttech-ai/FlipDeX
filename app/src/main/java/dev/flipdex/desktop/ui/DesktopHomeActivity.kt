package dev.flipdex.desktop.ui

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import dev.flipdex.reports.Diagnostics
import dev.flipdex.reports.Step
import dev.flipdex.desk.DeskController
import dev.flipdex.desktop.AndroidAppCatalog
import dev.flipdex.desktop.core.DesktopOsPreset
import dev.flipdex.desktop.core.DesktopShellState
import dev.flipdex.desktop.core.ShellPanel
import kotlin.math.roundToInt

/**
 * Native desktop home screen hosted directly on FlipDeX's VirtualDisplay (windowingMode=1)
 * behind all Freeform app windows. Replaces Samsung's SecondaryLauncher so Windows 11 and macOS
 * presets have a genuine native wallpaper, desktop icon grid, and right-click context menu.
 */
class DesktopHomeActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        Diagnostics.record(Step.HOME_RESUMED, display?.displayId ?: -1, DeskController.virtualDisplayId)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (DeskController.shellState.value.activePanel != ShellPanel.NONE) {
                    DeskController.closePanels()
                }
            }
        })

        setContent {
            val state by DeskController.shellState.collectAsState()
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF4CC2FF),
                    background = Color(0xFF0A0E17),
                    surface = Color(0xFF151B26),
                )
            ) {
                NativeDesktopSurface(
                    state = state,
                    onLaunchApp = { pkg -> DeskController.launchApp(this@DesktopHomeActivity, pkg) },
                    onOpenSearchOrStart = { DeskController.openSearchOrStart() },
                    onOpenOverview = { DeskController.openOverview() },
                    onOpenQuickSettings = { DeskController.togglePanel(ShellPanel.QUICK_SETTINGS) },
                    onOpenSnapLayouts = { DeskController.togglePanel(ShellPanel.SNAP_LAYOUTS) },
                    onSwitchPreset = { preset -> DeskController.setOsPreset(this@DesktopHomeActivity, preset) },
                    onTileAll = { DeskController.tileAllWindows() },
                    onCascadeAll = { DeskController.cascadeAllWindows() },
                    onOpenAppContextMenu = { pkg -> DeskController.openAppContextMenu(pkg, null) },
                    onEmptyClick = { DeskController.closePanels() },
                )
            }
        }
        window.decorView.post { hideSystemBars() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (DeskController.onHardwareKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.insetsController?.let { controller ->
                    controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NativeDesktopSurface(
    state: DesktopShellState,
    onLaunchApp: (String) -> Unit,
    onOpenSearchOrStart: () -> Unit,
    onOpenOverview: () -> Unit,
    onOpenQuickSettings: () -> Unit,
    onOpenSnapLayouts: () -> Unit,
    onSwitchPreset: (DesktopOsPreset) -> Unit,
    onTileAll: () -> Unit,
    onCascadeAll: () -> Unit,
    onOpenAppContextMenu: (String) -> Unit,
    onEmptyClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    var contextMenuPos by remember { mutableStateOf<Offset?>(null) }

    val topPadding = if (state.osPreset == DesktopOsPreset.MACOS) 36.dp else 18.dp
    val bottomPadding = if (state.osPreset == DesktopOsPreset.MACOS) 72.dp else 58.dp
    val iconAlignment = if (state.osPreset == DesktopOsPreset.MACOS) Alignment.TopEnd else Alignment.TopStart

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press) {
                            val change = event.changes.firstOrNull()
                            if (event.buttons.isSecondaryPressed && change != null) {
                                contextMenuPos = change.position
                            } else if (contextMenuPos != null) {
                                contextMenuPos = null
                            }
                        }
                    }
                }
            }
            .combinedClickable(
                onClick = {
                    contextMenuPos = null
                    onEmptyClick()
                },
                onLongClick = {
                    contextMenuPos = Offset(240f, 180f)
                },
            )
    ) {
        DesktopWallpaper(preset = state.osPreset)

        // Desktop icon columns: left-aligned on Windows 11, right-aligned on macOS
        val desktopPkgs = remember(state.pinnedPackages) { state.pinnedPackages.take(12) }
        val columns = remember(desktopPkgs) { desktopPkgs.chunked(6) }

        Row(
            modifier = Modifier
                .align(iconAlignment)
                .padding(top = topPadding, bottom = bottomPadding, start = 18.dp, end = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val orderedColumns = if (state.osPreset == DesktopOsPreset.MACOS) columns.reversed() else columns
            orderedColumns.forEachIndexed { colIdx, colPkgs ->
                Column(
                    modifier = Modifier.fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (colIdx == 0) {
                        DesktopShortcutTile(
                            label = if (state.osPreset == DesktopOsPreset.MACOS) "Launchpad" else "Tất cả ứng dụng",
                            badge = if (state.osPreset == DesktopOsPreset.MACOS) "⌘" else "⊞",
                            accent = if (state.osPreset == DesktopOsPreset.MACOS) Color(0xFF38BDF8) else Color(0xFF4CC2FF),
                            onClick = {
                                contextMenuPos = null
                                onOpenSearchOrStart()
                            },
                        )
                    }
                    colPkgs.forEach { pkg ->
                        val icon = remember(pkg) { AndroidAppCatalog.iconFor(ctx, pkg) }
                        val label = remember(pkg) { AndroidAppCatalog.labelFor(ctx, pkg) }
                        DesktopAppIconTile(
                            label = label,
                            icon = icon,
                            onClick = {
                                contextMenuPos = null
                                onLaunchApp(pkg)
                            },
                            onSecondaryClick = {
                                contextMenuPos = null
                                onOpenAppContextMenu(pkg)
                            },
                        )
                    }
                }
            }
        }

        // Subtle OS watermark in the opposite corner (only visible on empty desktop)
        Column(
            modifier = Modifier
                .align(if (state.osPreset == DesktopOsPreset.MACOS) Alignment.BottomStart else Alignment.BottomEnd)
                .padding(bottom = bottomPadding + 8.dp, start = 20.dp, end = 20.dp),
            horizontalAlignment = if (state.osPreset == DesktopOsPreset.MACOS) Alignment.Start else Alignment.End,
        ) {
            Text(
                text = when (state.osPreset) {
                    DesktopOsPreset.WINDOWS_11 -> "FlipDeX • Windows 11 Native"
                    DesktopOsPreset.MACOS -> "FlipDeX • macOS Native"
                    DesktopOsPreset.DEFAULT -> "FlipDeX Desktop"
                },
                color = Color.White.copy(alpha = 0.28f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        // Native right-click / long-press desktop context menu
        val menuPos = contextMenuPos
        if (menuPos != null) {
            val density = LocalDensity.current
            val menuWidthPx = with(density) { 228.dp.toPx() }
            val menuHeightPx = with(density) { 296.dp.toPx() }
            DesktopContextMenu(
                preset = state.osPreset,
                modifier = Modifier
                    .offset {
                        val x = menuPos.x.coerceAtLeast(12f).roundToInt()
                        val y = menuPos.y.coerceAtLeast(12f).roundToInt()
                        IntOffset(
                            x = x.coerceAtMost((1920f - menuWidthPx).coerceAtLeast(12f).roundToInt()),
                            y = y.coerceAtMost((1080f - menuHeightPx).coerceAtLeast(12f).roundToInt()),
                        )
                    },
                onDismiss = { contextMenuPos = null },
                onSwitchPreset = { preset ->
                    contextMenuPos = null
                    onSwitchPreset(preset)
                },
                onOpenSearchOrStart = {
                    contextMenuPos = null
                    onOpenSearchOrStart()
                },
                onOpenOverview = {
                    contextMenuPos = null
                    onOpenOverview()
                },
                onOpenSnapLayouts = {
                    contextMenuPos = null
                    onOpenSnapLayouts()
                },
                onTileAll = {
                    contextMenuPos = null
                    onTileAll()
                },
                onCascadeAll = {
                    contextMenuPos = null
                    onCascadeAll()
                },
                onOpenQuickSettings = {
                    contextMenuPos = null
                    onOpenQuickSettings()
                },
            )
        }
    }
}

@Composable
private fun DesktopWallpaper(preset: DesktopOsPreset) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        when (preset) {
            DesktopOsPreset.WINDOWS_11 -> {
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF060B1A), Color(0xFF0A1936), Color(0xFF081024)),
                        start = Offset(0f, 0f),
                        end = Offset(w, h),
                    )
                )
                // Windows 11 Bloom-inspired layered luminous curves
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x8838BDF8), Color(0x441D4ED8), Color.Transparent),
                        center = Offset(w * 0.56f, h * 0.44f),
                        radius = maxOf(w, h) * 0.48f,
                    ),
                    radius = maxOf(w, h) * 0.48f,
                    center = Offset(w * 0.56f, h * 0.44f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x776366F1), Color(0x332563EB), Color.Transparent),
                        center = Offset(w * 0.42f, h * 0.56f),
                        radius = maxOf(w, h) * 0.42f,
                    ),
                    radius = maxOf(w, h) * 0.42f,
                    center = Offset(w * 0.42f, h * 0.56f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x550EA5E9), Color.Transparent),
                        center = Offset(w * 0.68f, h * 0.62f),
                        radius = maxOf(w, h) * 0.32f,
                    ),
                    radius = maxOf(w, h) * 0.32f,
                    center = Offset(w * 0.68f, h * 0.62f),
                )
            }
            DesktopOsPreset.MACOS -> {
                // macOS Sequoia / Sonoma twilight aurora gradient
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF0B132B),
                            Color(0xFF1C2541),
                            Color(0xFF2B2D5C),
                            Color(0xFF182A3E),
                            Color(0xFF0D1B2A),
                        )
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x66EC4899), Color(0x337C3AED), Color.Transparent),
                        center = Offset(w * 0.28f, h * 0.36f),
                        radius = maxOf(w, h) * 0.50f,
                    ),
                    radius = maxOf(w, h) * 0.50f,
                    center = Offset(w * 0.28f, h * 0.36f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x662DD4BF), Color(0x220284C7), Color.Transparent),
                        center = Offset(w * 0.74f, h * 0.64f),
                        radius = maxOf(w, h) * 0.48f,
                    ),
                    radius = maxOf(w, h) * 0.48f,
                    center = Offset(w * 0.74f, h * 0.64f),
                )
            }
            DesktopOsPreset.DEFAULT -> {
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF0C1018), Color(0xFF141B29)),
                        start = Offset(0f, 0f),
                        end = Offset(w, h),
                    )
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DesktopAppIconTile(
    label: String,
    icon: androidx.compose.ui.graphics.ImageBitmap?,
    onClick: () -> Unit,
    onSecondaryClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(82.dp)
            .clip(RoundedCornerShape(10.dp))
            .pointerInput(label) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                            onSecondaryClick()
                        }
                    }
                }
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onSecondaryClick,
            )
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = label,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(11.dp)),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(Color(0x33FFFFFF)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label.take(1).uppercase(),
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = TextStyle(
                shadow = Shadow(
                    color = Color(0xCC000000),
                    offset = Offset(0f, 1.5f),
                    blurRadius = 4f,
                )
            ),
        )
    }
}

@Composable
private fun DesktopShortcutTile(
    label: String,
    badge: String,
    accent: Color,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(82.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(accent.copy(alpha = 0.24f))
                .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = badge,
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = TextStyle(
                shadow = Shadow(
                    color = Color(0xCC000000),
                    offset = Offset(0f, 1.5f),
                    blurRadius = 4f,
                )
            ),
        )
    }
}

@Composable
private fun DesktopContextMenu(
    preset: DesktopOsPreset,
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit,
    onSwitchPreset: (DesktopOsPreset) -> Unit,
    onOpenSearchOrStart: () -> Unit,
    onOpenOverview: () -> Unit,
    onOpenSnapLayouts: () -> Unit,
    onTileAll: () -> Unit,
    onCascadeAll: () -> Unit,
    onOpenQuickSettings: () -> Unit,
) {
    val shape = RoundedCornerShape(if (preset == DesktopOsPreset.MACOS) 12.dp else 10.dp)
    val bg = if (preset == DesktopOsPreset.MACOS) Color(0xEB1E2230) else Color(0xEE1A1F2B)
    Column(
        modifier = modifier
            .width(228.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, Color(0x33FFFFFF), shape)
            .padding(vertical = 6.dp),
    ) {
        ContextMenuItem(
            title = if (preset == DesktopOsPreset.MACOS) "Mở Spotlight" else "Mở Start Menu",
            onClick = onOpenSearchOrStart,
        )
        ContextMenuItem(
            title = if (preset == DesktopOsPreset.MACOS) "Mission Control" else "Task View (Đa nhiệm)",
            onClick = onOpenOverview,
        )
        ContextMenuItem(
            title = "Snap Layouts",
            onClick = onOpenSnapLayouts,
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = Color(0x22FFFFFF))
        ContextMenuItem(title = "Xếp cửa sổ dạng lưới (Tile)", onClick = onTileAll)
        ContextMenuItem(title = "Xếp cửa sổ bậc thang (Cascade)", onClick = onCascadeAll)
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = Color(0x22FFFFFF))
        if (preset != DesktopOsPreset.WINDOWS_11) {
            ContextMenuItem(title = "Chuyển sang Windows 11", onClick = { onSwitchPreset(DesktopOsPreset.WINDOWS_11) })
        }
        if (preset != DesktopOsPreset.MACOS) {
            ContextMenuItem(title = "Chuyển sang macOS", onClick = { onSwitchPreset(DesktopOsPreset.MACOS) })
        }
        ContextMenuItem(
            title = if (preset == DesktopOsPreset.MACOS) "Control Center" else "Cài đặt nhanh",
            onClick = onOpenQuickSettings,
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = Color(0x22FFFFFF))
        ContextMenuItem(title = "Đóng menu", onClick = onDismiss)
    }
}

@Composable
private fun ContextMenuItem(title: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = Color(0xFFF3F6FC),
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
