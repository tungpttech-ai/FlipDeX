package dev.flipdex.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import dev.flipdex.desktop.core.DesktopOsPreset
import dev.flipdex.desktop.core.DesktopTaskItem
import dev.flipdex.desktop.core.ShellPanel

/**
 * Authentic per-window titlebar chrome floating over the focused freeform window's caption bar:
 * - macOS: Left-aligned Traffic Lights (Red Close, Yellow Minimize, Green Maximize/Restore) + centered title
 * - Windows 11: Left-aligned icon & title + right-aligned Minimize (—), Maximize (▢, right-click for Snap Layouts), Close (✕)
 */
@Composable
fun WindowCaptionBar(
    preset: DesktopOsPreset,
    task: DesktopTaskItem,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    if (preset == DesktopOsPreset.DEFAULT) return
    val icon = callbacks.iconFor(task.pkg)

    if (preset == DesktopOsPreset.MACOS) {
        val barBg = if (task.focused) Color(0xF2242A36) else Color(0xD81A1F28)
        val borderCol = if (task.focused) Color(0x38FFFFFF) else Color(0x1CFFFFFF)
        val titleCol = if (task.focused) Color(0xFFE6EDF7) else Color(0x99B8C4D8)
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(24.dp)
                .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                .background(barBg)
                .border(0.5.dp, borderCol, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                .padding(horizontal = 8.dp)
                .testTag("window_caption_macos"),
        ) {
            Box(Modifier.fillMaxSize().captionGesture(task, callbacks))
            // Left: macOS Traffic Lights (muted when unfocused like real macOS)
            Row(
                modifier = Modifier.align(Alignment.CenterStart),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrafficLightDot(
                    if (task.focused) Color(0xFFFF5F56) else Color(0xFF5A6270),
                    "×",
                    "caption_close",
                ) {
                    callbacks.onCloseTask(task.taskId)
                }
                TrafficLightDot(
                    if (task.focused) Color(0xFFFFBD2E) else Color(0xFF5A6270),
                    "−",
                    "caption_minimize",
                ) {
                    callbacks.onMinimizeTask(task.taskId)
                }
                TrafficLightDot(
                    if (task.focused) Color(0xFF27C93F) else Color(0xFF5A6270),
                    "+",
                    "caption_maximize",
                ) {
                    callbacks.onToggleFullscreenTask(task.taskId)
                }
            }

            // Center: App icon + title
            Row(
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 60.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (icon != null) {
                    Image(bitmap = icon, contentDescription = task.label, modifier = Modifier.size(13.dp))
                }
                Text(
                    text = task.label,
                    color = titleCol,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        // Windows 11 Caption Bar (exact 24dp matching Android freeform captionBar inset)
        val barBg = if (task.focused) Color(0xF51E2532) else Color(0xDC161B24)
        val borderCol = if (task.focused) Color(0x3DFFFFFF) else Color(0x1EFFFFFF)
        Row(
            modifier = modifier
                .fillMaxWidth()
                .height(24.dp)
                .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                .background(barBg)
                .border(0.5.dp, borderCol, RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                .padding(start = 8.dp)
                .testTag("window_caption_win11"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f).height(24.dp).captionGesture(task, callbacks),
            ) {
                if (icon != null) {
                    Image(bitmap = icon, contentDescription = task.label, modifier = Modifier.size(13.dp))
                }
                Text(
                    text = task.label,
                    color = Color(0xFFE8EEF7),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(width = 32.dp, height = 24.dp)
                        .clickable { callbacks.onToggleFullscreenTask(task.taskId) }
                        .testTag("caption_fullscreen"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (task.fullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                        contentDescription = if (task.fullscreen) "Thoát toàn màn hình" else "Toàn màn hình",
                        tint = Color(0xFFE8EEF7),
                        modifier = Modifier.size(14.dp),
                    )
                }
                WinCaptionIconBtn(R.drawable.ic_desk_minimize, "Thu nhỏ", Color.Transparent, "caption_minimize") {
                    callbacks.onMinimizeTask(task.taskId)
                }
                Box(
                    modifier = Modifier
                        .size(width = 34.dp, height = 24.dp)
                        .pointerInput(task.taskId) {
                            awaitPointerEventScope {
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    if (ev.type == PointerEventType.Press && ev.buttons.isSecondaryPressed) {
                                        callbacks.onTogglePanel(ShellPanel.SNAP_LAYOUTS)
                                        ev.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        }
                        .clickable { callbacks.onToggleMaximizeTask(task.taskId) }
                        .testTag("caption_maximize"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_desk_maximize),
                        contentDescription = "Phóng to",
                        tint = Color(0xFFE8EEF7),
                        modifier = Modifier.size(11.dp),
                    )
                }
                WinCaptionIconBtn(R.drawable.ic_desk_close, "Đóng", Color(0xCCC42B1C), "caption_close") {
                    callbacks.onCloseTask(task.taskId)
                }
            }
        }
    }
}

@Composable
private fun TrafficLightDot(
    color: Color,
    glyph: String,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(12.dp)
            .clip(CircleShape)
            .background(color)
            .border(0.5.dp, Color(0x33000000), CircleShape)
            .clickable { onClick() }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            color = Color(0xBB000000),
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 8.sp,
        )
    }
}

@Composable
private fun WinCaptionIconBtn(
    resId: Int,
    desc: String,
    bg: Color,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(width = 34.dp, height = 24.dp)
            .background(bg)
            .clickable { onClick() }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(resId),
            contentDescription = desc,
            tint = Color.White,
            modifier = Modifier.size(11.dp),
        )
    }
}
