package dev.flipdex.desktop.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flipdex.R
import dev.flipdex.desktop.core.DesktopShellState
import dev.flipdex.desktop.core.ShellPanel
import dev.flipdex.desktop.core.SnapLayout

/**
 * Authentic macOS Sequoia top menu bar with crisp SF-style vector icons.
 */
@Composable
fun MacMenuBar(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val activeAppName = state.focusedTask?.label ?: "Finder"
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(24.dp)
            .background(Color(0xDD161A22))
            .border(width = 0.5.dp, color = Color(0x28FFFFFF))
            .padding(horizontal = 10.dp)
            .testTag("mac_menu_bar"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "",
                color = Color.White,
                fontSize = 15.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { callbacks.onTogglePanel(ShellPanel.QUICK_SETTINGS) }
                    .padding(horizontal = 4.dp, vertical = 1.dp)
                    .testTag("mac_apple_menu"),
            )
            Text(
                text = activeAppName,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("mac_active_app"),
            )
            MenuBarAction("Cửa sổ") { callbacks.onTogglePanel(ShellPanel.SNAP_LAYOUTS) }
            MenuBarAction("Trái") { callbacks.onSnapFocused(SnapLayout.LEFT) }
            MenuBarAction("Phải") { callbacks.onSnapFocused(SnapLayout.RIGHT) }
            MenuBarAction("Đầy") { callbacks.onSnapFocused(SnapLayout.MAXIMIZE) }
            MenuBarAction("Xếp đều") { callbacks.onTileAllWindows() }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_desk_search),
                contentDescription = "Spotlight",
                tint = Color(0xFFE6EDF7),
                modifier = Modifier
                    .size(15.dp)
                    .clickable { callbacks.onTogglePanel(ShellPanel.SPOTLIGHT) }
                    .testTag("mac_menu_spotlight"),
            )
            Icon(
                painter = painterResource(
                    if (state.status.wifiConnected) R.drawable.ic_desk_wifi else R.drawable.ic_desk_wifi_off
                ),
                contentDescription = "Wi-Fi",
                tint = Color(0xFFE6EDF7),
                modifier = Modifier
                    .size(15.dp)
                    .clickable { callbacks.onTogglePanel(ShellPanel.QUICK_SETTINGS) },
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_desk_battery),
                    contentDescription = "Pin",
                    tint = if (state.status.batteryPercent <= 15) Color(0xFFFF6B6B) else Color(0xFFE5ECF6),
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "${state.status.batteryPercent}%",
                    color = if (state.status.batteryPercent <= 15) Color(0xFFFF6B6B) else Color(0xFFE5ECF6),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Icon(
                painter = painterResource(R.drawable.ic_mac_control_center),
                contentDescription = "Control Center",
                tint = Color(0xFFE6EDF7),
                modifier = Modifier
                    .size(16.dp)
                    .clickable { callbacks.onTogglePanel(ShellPanel.QUICK_SETTINGS) }
                    .testTag("mac_menu_control_center"),
            )
            Text(
                text = "${state.status.dateText}  ${state.status.clockText}",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.testTag("mac_clock"),
            )
        }
    }
}

@Composable
private fun MenuBarAction(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        color = Color(0xFFE6EDF7),
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .clickable { onClick() }
            .padding(horizontal = 5.dp, vertical = 2.dp),
    )
}

/**
 * Authentic macOS floating glass Dock with crisp Finder, Launchpad, Mission Control artwork
 * and right-click / long-press app context menus.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MacFloatingDock(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val runningByPkg = state.tasks.groupBy { it.pkg }
    val dockPackages = (state.pinnedPackages + state.tasks.map { it.pkg }).distinct()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 5.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xCC242A36), Color(0xE6141820))
                    )
                )
                .border(1.dp, Color(0x45FFFFFF), RoundedCornerShape(16.dp))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 9.dp, vertical = 4.dp)
                .testTag("mac_dock"),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Finder / Desktop
            DockArtworkTile(
                resId = R.drawable.ic_mac_finder,
                desc = "Finder",
                active = state.showDesktopActive,
                tag = "mac_dock_desktop",
                onClick = { callbacks.onToggleShowDesktop() },
            )
            // Launchpad / Spotlight
            DockArtworkTile(
                resId = R.drawable.ic_mac_launchpad,
                desc = "Spotlight",
                active = state.activePanel == ShellPanel.SPOTLIGHT,
                tag = "mac_dock_spotlight",
                onClick = { callbacks.onTogglePanel(ShellPanel.SPOTLIGHT) },
            )
            // Mission Control
            DockArtworkTile(
                resId = R.drawable.ic_mac_mission_control,
                desc = "Mission Control",
                active = state.activePanel == ShellPanel.MISSION_CONTROL,
                tag = "mac_dock_mission",
                onClick = { callbacks.onTogglePanel(ShellPanel.MISSION_CONTROL) },
            )

            DockDivider()

            dockPackages.forEach { pkg ->
                val matching = runningByPkg[pkg].orEmpty()
                val isRunning = matching.isNotEmpty()
                val isFocused = matching.any { it.visible && !it.minimized && it.taskId == state.focusedTaskId }
                val primaryTaskId = matching.firstOrNull { it.taskId == state.focusedTaskId }?.taskId
                    ?: matching.firstOrNull()?.taskId
                val icon = callbacks.iconFor(pkg)
                val label = callbacks.labelFor(pkg)
                val iconSize by animateDpAsState(
                    targetValue = if (isFocused) 35.dp else 30.dp,
                    animationSpec = spring(stiffness = 500f),
                    label = "dockIconSize",
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .reorderPin(pkg, state.pinnedPackages, callbacks)
                        .clip(RoundedCornerShape(12.dp))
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
                                    else -> callbacks.onShowTask(primaryTaskId)
                                }
                            },
                            onLongClick = {
                                callbacks.onOpenAppContextMenu(pkg, primaryTaskId)
                            },
                        )
                        .padding(horizontal = 3.dp, vertical = 2.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(iconSize)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (icon == null) Color(0xFF2E3748) else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (icon != null) {
                            Image(bitmap = icon, contentDescription = label, modifier = Modifier.size(iconSize))
                        } else {
                            Text(label.take(2).uppercase(), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Box(
                        modifier = Modifier
                            .size(if (isFocused) 5.dp else 4.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isFocused -> Color.White
                                    isRunning -> Color(0xAAFFFFFF)
                                    else -> Color.Transparent
                                }
                            )
                    )
                }
            }
        }
    }
}

@Composable
private fun DockDivider() {
    Box(
        modifier = Modifier
            .padding(bottom = 8.dp)
            .width(1.dp)
            .height(32.dp)
            .background(Color(0x44FFFFFF))
    )
}

@Composable
private fun DockArtworkTile(
    resId: Int,
    desc: String,
    active: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 3.dp, vertical = 2.dp)
            .testTag(tag),
    ) {
        Image(
            painter = painterResource(resId),
            contentDescription = desc,
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp)),
        )
        Spacer(Modifier.height(3.dp))
        Box(
            modifier = Modifier
                .size(4.dp)
                .clip(CircleShape)
                .background(if (active) Color.White else Color.Transparent)
        )
    }
}
