package dev.flipdex.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flipdex.R
import dev.flipdex.desktop.core.DesktopShellState
import dev.flipdex.desktop.core.ShellPanel

/**
 * Authentic Windows 11 Acrylic Centered Taskbar with Fluent Vector Icons
 * and Right-Click / Long-Press Jump List context menus on app icons.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WindowsTaskbar(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val runningByPkg = state.tasks.groupBy { it.pkg }
    val taskbarPackages = (state.pinnedPackages + state.tasks.map { it.pkg }).distinct()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xEB1C222D), Color(0xF512161E))
                )
            )
            .border(width = 0.75.dp, color = Color(0x2EFFFFFF))
            .padding(horizontal = 6.dp)
            .testTag("win11_taskbar"),
    ) {
        // Center: Start, Search, Task View, Snap Layouts, Pinned & Running Apps
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            // Windows 11 Fluent Start Button
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (state.activePanel == ShellPanel.START_MENU) Color(0x35FFFFFF) else Color.Transparent)
                    .clickable { callbacks.onTogglePanel(ShellPanel.START_MENU) }
                    .testTag("win11_start_button"),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_win11_start),
                    contentDescription = "Start",
                    modifier = Modifier.size(18.dp),
                )
            }

            // Search Pill
            Row(
                modifier = Modifier
                    .height(26.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(Color(0x24FFFFFF))
                    .border(0.5.dp, Color(0x33FFFFFF), RoundedCornerShape(13.dp))
                    .clickable { callbacks.onTogglePanel(ShellPanel.SPOTLIGHT) }
                    .padding(horizontal = 9.dp)
                    .testTag("win11_search_pill"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_desk_search),
                    contentDescription = "Tìm kiếm",
                    tint = Color(0xFFD6E0F0),
                    modifier = Modifier.size(12.dp),
                )
                Text("Tìm kiếm", fontSize = 10.sp, color = Color(0xFFD0D9E8))
            }

            // Task View
            WinTaskbarVectorButton(
                resId = R.drawable.ic_win11_task_view,
                desc = "Task View",
                active = state.activePanel == ShellPanel.TASK_VIEW,
                tag = "win11_task_view",
                onClick = { callbacks.onTogglePanel(ShellPanel.TASK_VIEW) },
            )

            // Snap Layouts
            WinTaskbarVectorButton(
                resId = R.drawable.ic_win11_snap_layouts,
                desc = "Snap Layouts",
                active = state.activePanel == ShellPanel.SNAP_LAYOUTS,
                tag = "win11_snap_layouts",
                onClick = { callbacks.onTogglePanel(ShellPanel.SNAP_LAYOUTS) },
            )

            Spacer(Modifier.width(2.dp))

            taskbarPackages.forEach { pkg ->
                val matching = runningByPkg[pkg].orEmpty()
                val isRunning = matching.isNotEmpty()
                val isFocused = matching.any { it.visible && !it.minimized && it.taskId == state.focusedTaskId }
                val icon = callbacks.iconFor(pkg)
                val label = callbacks.labelFor(pkg)
                val primaryTaskId = matching.firstOrNull { it.taskId == state.focusedTaskId }?.taskId
                    ?: matching.firstOrNull()?.taskId

                Box(
                    modifier = Modifier
                        .reorderPin(pkg, state.pinnedPackages, callbacks)
                        .size(width = 34.dp, height = 32.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isFocused) Color(0x30FFFFFF) else Color.Transparent)
                        .pointerInput(pkg, primaryTaskId) {
                            awaitPointerEventScope {
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    if (ev.type == PointerEventType.Press && ev.buttons.isSecondaryPressed) {
                                        callbacks.onOpenAppContextMenu(pkg, primaryTaskId)
                                        ev.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        }
                        .combinedClickable(
                            onClick = {
                                when {
                                    primaryTaskId == null -> callbacks.onLaunchApp(pkg)
                                    matching.size > 1 -> callbacks.onOpenAppContextMenu(pkg, primaryTaskId)
                                    isFocused -> callbacks.onMinimizeTask(primaryTaskId)
                                    else -> callbacks.onShowTask(primaryTaskId)
                                }
                            },
                            onLongClick = {
                                callbacks.onOpenAppContextMenu(pkg, primaryTaskId)
                            },
                        )
                        .testTag("win11_app_$pkg"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (icon != null) {
                        Image(bitmap = icon, contentDescription = label, modifier = Modifier.size(21.dp))
                    } else {
                        Text(label.take(2).uppercase(), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    if (isRunning) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 1.dp)
                                .width(if (isFocused) 14.dp else 6.dp)
                                .height(2.5.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(if (isFocused) Color(0xFF4CC2FF) else Color(0xFF9AA5B8))
                        )
                    }
                }
            }
        }

        // Right: System Tray + Live Clock + Show Desktop sliver
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (state.activePanel == ShellPanel.QUICK_SETTINGS) Color(0x33FFFFFF)
                        else Color.Transparent
                    )
                    .clickable { callbacks.onTogglePanel(ShellPanel.QUICK_SETTINGS) }
                    .padding(horizontal = 7.dp, vertical = 5.dp)
                    .testTag("win11_quick_settings_tray"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    painter = painterResource(
                        if (state.status.wifiConnected) R.drawable.ic_desk_wifi else R.drawable.ic_desk_wifi_off
                    ),
                    contentDescription = "Wi-Fi",
                    tint = Color(0xFFE8EEF7),
                    modifier = Modifier.size(13.dp),
                )
                Icon(
                    painter = painterResource(
                        if (state.status.isMuted) R.drawable.ic_desk_volume_mute else R.drawable.ic_desk_volume
                    ),
                    contentDescription = "Âm lượng",
                    tint = Color(0xFFE8EEF7),
                    modifier = Modifier.size(13.dp),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_desk_battery),
                        contentDescription = "Pin",
                        tint = if (state.status.batteryPercent <= 15) Color(0xFFFF6B6B) else Color(0xFFE8EEF7),
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "${state.status.batteryPercent}%",
                        color = Color(0xFFE8EEF7),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.End,
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .clickable { callbacks.onTogglePanel(ShellPanel.QUICK_SETTINGS) }
                    .padding(horizontal = 5.dp, vertical = 1.dp)
                    .testTag("win11_clock"),
            ) {
                Text(state.status.clockText, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, lineHeight = 11.sp)
                Text(state.status.dateText, color = Color(0xFFAAB6C8), fontSize = 9.sp, lineHeight = 10.sp)
            }

            // Windows 11 far-right Show Desktop sliver
            Box(
                modifier = Modifier
                    .width(6.dp)
                    .fillMaxHeight()
                    .padding(vertical = 6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (state.showDesktopActive) Color(0xFF4CC2FF) else Color(0x33FFFFFF))
                    .clickable { callbacks.onToggleShowDesktop() }
                    .testTag("win11_show_desktop"),
            )
        }
    }
}

@Composable
private fun WinTaskbarVectorButton(
    resId: Int,
    desc: String,
    active: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) Color(0x33FFFFFF) else Color.Transparent)
            .clickable { onClick() }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(resId),
            contentDescription = desc,
            tint = if (active) Color(0xFF4CC2FF) else Color(0xFFE6EDF7),
            modifier = Modifier.size(16.dp),
        )
    }
}
