package dev.flipdex.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DashboardCustomize
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.vector.ImageVector
import dev.flipdex.desktop.core.AudioOutputDevice
import dev.flipdex.desktop.core.DesktopOsPreset
import dev.flipdex.desktop.core.DesktopShellState
import dev.flipdex.desktop.core.SearchResultKind
import dev.flipdex.desktop.core.ShellPanel
import dev.flipdex.desktop.core.SnapLayout
import dev.flipdex.desktop.core.SpotlightSearchEngine

/**
 * Renders the currently active desktop panel (Spotlight, Start Menu, Mission Control / Task View,
 * Snap Layouts, Quick Settings / Control Center, or Alt+Tab Switcher HUD).
 */
@Composable
fun DesktopPanelOverlay(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val none = remember { MutableInteractionSource() }
    val backdropColor = when (state.activePanel) {
        ShellPanel.MISSION_CONTROL, ShellPanel.TASK_VIEW -> Color(0xBB080B10)
        ShellPanel.ALT_TAB_HUD -> Color(0x55000000)
        else -> Color(0x44000000)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(backdropColor)
            .clickable(none, null) { callbacks.onClosePanels() }
            .padding(
                top = if (state.osPreset == DesktopOsPreset.MACOS) 38.dp else 16.dp,
                bottom = if (state.osPreset == DesktopOsPreset.MACOS) 74.dp else 62.dp,
                start = 20.dp,
                end = 20.dp,
            ),
    ) {
        when (state.activePanel) {
            ShellPanel.SPOTLIGHT -> SpotlightPanel(
                state = state,
                callbacks = callbacks,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 48.dp),
            )
            ShellPanel.START_MENU -> WindowsStartMenuPanel(
                state = state,
                callbacks = callbacks,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
            ShellPanel.MISSION_CONTROL, ShellPanel.TASK_VIEW -> OverviewPanel(
                state = state,
                callbacks = callbacks,
                modifier = Modifier.align(Alignment.Center),
            )
            ShellPanel.SNAP_LAYOUTS -> SnapLayoutsPanel(
                state = state,
                callbacks = callbacks,
                modifier = Modifier.align(
                    if (state.osPreset == DesktopOsPreset.MACOS) Alignment.TopCenter else Alignment.BottomCenter
                ),
            )
            ShellPanel.QUICK_SETTINGS -> QuickSettingsPanel(
                state = state,
                callbacks = callbacks,
                modifier = Modifier.align(
                    if (state.osPreset == DesktopOsPreset.MACOS) Alignment.TopEnd else Alignment.BottomEnd
                ),
            )
            ShellPanel.ALT_TAB_HUD -> AltTabHudPanel(
                state = state,
                callbacks = callbacks,
                modifier = Modifier.align(Alignment.Center),
            )
            ShellPanel.APP_CONTEXT_MENU -> AppContextMenuPanel(
                state = state,
                callbacks = callbacks,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
            ShellPanel.NONE -> Unit
        }
    }
}

@Composable
fun SpotlightPanel(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val none = remember { MutableInteractionSource() }
    val focusRequester = remember { FocusRequester() }
    val apps = remember { callbacks.appCatalog() }
    val results = remember(state.searchQuery, apps, state.tasks) {
        SpotlightSearchEngine.search(
            query = state.searchQuery,
            apps = apps.map { it.toSearchable() },
            openTasks = state.tasks,
            maxResults = 16,
        )
    }

    LaunchedEffect(Unit) {
        delay(60)
        runCatching { focusRequester.requestFocus() }
    }

    fun launchTopResult() {
        val top = results.firstOrNull() ?: return
        when (top.kind) {
            SearchResultKind.OPEN_WINDOW -> {
                callbacks.onClosePanels()
                top.taskId?.let { callbacks.onShowTask(it) }
            }
            SearchResultKind.APP -> {
                callbacks.onClosePanels()
                top.packageName?.let { callbacks.onLaunchApp(it) }
            }
            SearchResultKind.COMMAND -> {
                callbacks.onClosePanels()
                top.commandId?.let { callbacks.onExecuteCommand(it) }
            }
            SearchResultKind.CALCULATOR -> Unit
        }
    }

    Column(
        modifier = modifier
            .widthIn(min = 420.dp, max = 640.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xEE181D27))
            .border(1.dp, Color(0x40FFFFFF), RoundedCornerShape(20.dp))
            .clickable(none, null) {}
            .padding(16.dp)
            .testTag("panel_spotlight"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = { callbacks.onSearchQueryChange(it) },
            singleLine = true,
            placeholder = {
                Text(
                    text = if (state.osPreset == DesktopOsPreset.MACOS)
                        "Spotlight • Tìm app, cửa sổ, lệnh hoặc tính toán (vd: 1920/2)..."
                    else "Tìm kiếm ứng dụng, cửa sổ, lệnh hoặc tính toán...",
                    color = Color(0xFF9AA8BC),
                    fontSize = 14.sp,
                )
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = Color(0xFF4CC2FF),
                unfocusedBorderColor = Color(0x38FFFFFF),
                focusedContainerColor = Color(0x28FFFFFF),
                unfocusedContainerColor = Color(0x1CFFFFFF),
            ),
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { launchTopResult() }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type == KeyEventType.KeyDown) {
                        when (keyEvent.key) {
                            Key.Enter, Key.NumPadEnter -> {
                                launchTopResult()
                                true
                            }
                            Key.Escape -> {
                                callbacks.onClosePanels()
                                true
                            }
                            else -> false
                        }
                    } else false
                }
                .testTag("spotlight_input"),
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(results, key = { it.id }) { item ->
                val icon = item.packageName?.let { callbacks.iconFor(it) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (item.kind == SearchResultKind.CALCULATOR) Color(0x332B8EE8)
                            else Color(0x14FFFFFF)
                        )
                        .clickable {
                            when (item.kind) {
                                SearchResultKind.OPEN_WINDOW -> {
                                    callbacks.onClosePanels()
                                    item.taskId?.let { callbacks.onShowTask(it) }
                                }
                                SearchResultKind.APP -> {
                                    callbacks.onClosePanels()
                                    item.packageName?.let { callbacks.onLaunchApp(it) }
                                }
                                SearchResultKind.COMMAND -> {
                                    callbacks.onClosePanels()
                                    item.commandId?.let { callbacks.onExecuteCommand(it) }
                                }
                                SearchResultKind.CALCULATOR -> Unit
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(Color(0x28FFFFFF)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (icon != null) {
                            Image(bitmap = icon, contentDescription = item.title, modifier = Modifier.size(30.dp))
                        } else {
                            val badge = when (item.kind) {
                                SearchResultKind.CALCULATOR -> "="
                                SearchResultKind.OPEN_WINDOW -> "⧉"
                                SearchResultKind.COMMAND -> "⌘"
                                SearchResultKind.APP -> "⊞"
                            }
                            Text(badge, color = Color(0xFF4CC2FF), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = item.subtitle,
                            color = Color(0xFF9EAAC0),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val kindTag = when (item.kind) {
                        SearchResultKind.CALCULATOR -> "Máy tính"
                        SearchResultKind.OPEN_WINDOW -> "Đang mở"
                        SearchResultKind.COMMAND -> "Lệnh"
                        SearchResultKind.APP -> "App"
                    }
                    Text(kindTag, color = Color(0xFF7B93B2), fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
fun WindowsStartMenuPanel(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val none = remember { MutableInteractionSource() }
    val focusRequester = remember { FocusRequester() }
    val allApps = remember { callbacks.appCatalog() }
    var showAllApps by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(60)
        runCatching { focusRequester.requestFocus() }
    }

    val displayedApps = remember(allApps, state.pinnedPackages, state.searchQuery, showAllApps) {
        val base = if (showAllApps || state.searchQuery.isNotBlank()) allApps
        else {
            val pinned = state.pinnedPackages.mapNotNull { pkg -> allApps.firstOrNull { it.packageName == pkg } }
            (pinned + allApps).distinctBy { it.packageName }.take(18)
        }
        if (state.searchQuery.isBlank()) base
        else {
            val q = SpotlightSearchEngine.normalize(state.searchQuery)
            base.filter {
                SpotlightSearchEngine.normalize(it.label).contains(q) ||
                    it.packageName.contains(q, ignoreCase = true)
            }
        }
    }

    Column(
        modifier = modifier
            .widthIn(min = 520.dp, max = 660.dp)
            .heightIn(max = 560.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(
                Brush.verticalGradient(listOf(Color(0xF01C222E), Color(0xF5131822)))
            )
            .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(18.dp))
            .clickable(none, null) {}
            .padding(18.dp)
            .testTag("panel_start_menu"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = { callbacks.onSearchQueryChange(it) },
            singleLine = true,
            placeholder = { Text("Tìm ứng dụng, cài đặt, tài liệu...", color = Color(0xFF9EAAC0), fontSize = 13.sp) },
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = Color(0xFF4CC2FF),
                unfocusedBorderColor = Color(0x33FFFFFF),
                focusedContainerColor = Color(0x26FFFFFF),
                unfocusedContainerColor = Color(0x18FFFFFF),
            ),
            shape = RoundedCornerShape(20.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                displayedApps.firstOrNull()?.let { app ->
                    callbacks.onClosePanels()
                    callbacks.onLaunchApp(app.packageName)
                }
            }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type == KeyEventType.KeyDown) {
                        when (keyEvent.key) {
                            Key.Enter, Key.NumPadEnter -> {
                                displayedApps.firstOrNull()?.let { app ->
                                    callbacks.onClosePanels()
                                    callbacks.onLaunchApp(app.packageName)
                                }
                                true
                            }
                            Key.Escape -> {
                                callbacks.onClosePanels()
                                true
                            }
                            else -> false
                        }
                    } else false
                }
                .testTag("start_menu_search"),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (showAllApps) "Tất cả ứng dụng" else "Đã ghim",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color(0x22FFFFFF))
                    .clickable { showAllApps = !showAllApps }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = if (showAllApps) "◀ Đã ghim" else "Tất cả ứng dụng ▸",
                    color = Color(0xFFD6E2F5),
                    fontSize = 11.sp,
                )
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(6),
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            items(displayedApps, key = { it.packageName }) { app ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            callbacks.onLaunchApp(app.packageName)
                            callbacks.onClosePanels()
                        }
                        .padding(6.dp),
                ) {
                    if (app.icon != null) {
                        Image(bitmap = app.icon, contentDescription = app.label, modifier = Modifier.size(38.dp))
                    } else {
                        Box(
                            modifier = Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF2C3648)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(app.label.take(2).uppercase(), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = app.label,
                        color = Color(0xFFE6EDF7),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // Bottom Start Menu Footer
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0x22000000))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("FlipDeX • Windows 11", color = Color(0xFFD0DCF0), fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FooterPill("⊞ Xếp cửa sổ") { callbacks.onTileAllWindows(); callbacks.onClosePanels() }
                FooterPill("⏻ Tắt DeX", Color(0x66E05252)) { callbacks.onStopDesk() }
            }
        }
    }
}

@Composable
fun OverviewPanel(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val none = remember { MutableInteractionSource() }
    val title = if (state.osPreset == DesktopOsPreset.MACOS) "Mission Control" else "Task View"

    Column(
        modifier = modifier
            .widthIn(min = 540.dp, max = 980.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xE8141922))
            .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(22.dp))
            .clickable(none, null) {}
            .padding(20.dp)
            .testTag("panel_overview"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "${state.tasks.size} cửa sổ • Vuốt 3 ngón ←/→ chọn • Bấm đúp để mở",
                    color = Color(0xFF9EAAC0),
                    fontSize = 12.sp,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FooterPill("Xếp đều") { callbacks.onTileAllWindows(); callbacks.onClosePanels() }
                FooterPill("Xếp tầng") { callbacks.onCascadeAllWindows(); callbacks.onClosePanels() }
                FooterPill("Desktop") { callbacks.onToggleShowDesktop() }
            }
        }

        val orderedTasks = state.sequentialTasks()
        if (orderedTasks.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().height(160.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Chưa có cửa sổ nào đang mở trên màn hình DeX", color = Color(0xFF9EAAC0), fontSize = 14.sp)
            }
        } else {
            val selectedIdx = state.overviewSelectedIndex.coerceIn(0, orderedTasks.lastIndex)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                orderedTasks.forEachIndexed { idx, task ->
                    val icon = callbacks.iconFor(task.pkg)
                    val isSelected = idx == selectedIdx
                    Column(
                        modifier = Modifier
                            .width(220.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (isSelected) Color(0xFF253247) else Color(0xFF1D2330))
                            .border(
                                width = if (isSelected) 2.5.dp else 1.dp,
                                color = if (isSelected) Color(0xFF4CC2FF) else Color(0x30FFFFFF),
                                shape = RoundedCornerShape(16.dp),
                            )
                            .clickable {
                                if (isSelected) {
                                    callbacks.onConfirmOverviewSelection()
                                } else {
                                    callbacks.onSelectOverviewIndex(idx)
                                }
                            }
                            .padding(12.dp)
                            .testTag("overview_card_${task.taskId}"),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                if (icon != null) {
                                    Image(bitmap = icon, contentDescription = task.label, modifier = Modifier.size(26.dp))
                                }
                                Text(
                                    text = task.label,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = "✕",
                                color = Color(0xFFFF7B7B),
                                fontSize = 14.sp,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(Color(0x28FF5555))
                                    .clickable { callbacks.onCloseTask(task.taskId) }
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }

                        Text(
                            text = if (isSelected) "Đang chọn • Bấm đúp để mở"
                            else if (task.minimized) "Đang thu nhỏ"
                            else if (!task.bounds.isEmpty) "${task.bounds.width}×${task.bounds.height}px"
                            else "Cửa sổ Freeform",
                            color = if (isSelected) Color(0xFF70D6FF) else Color(0xFF9EAAC0),
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        )

                        // Quick per-window Snap controls
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            MiniWindowBtn("Trái") { callbacks.onSnapTask(task.taskId, SnapLayout.LEFT); callbacks.onClosePanels() }
                            MiniWindowBtn("Phải") { callbacks.onSnapTask(task.taskId, SnapLayout.RIGHT); callbacks.onClosePanels() }
                            MiniWindowBtn("Đầy") { callbacks.onToggleMaximizeTask(task.taskId); callbacks.onClosePanels() }
                            MiniWindowBtn("Ẩn") { callbacks.onMinimizeTask(task.taskId) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SnapLayoutsPanel(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val none = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .widthIn(min = 400.dp, max = 500.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xF0181E29))
            .border(1.dp, Color(0x40FFFFFF), RoundedCornerShape(18.dp))
            .clickable(none, null) {}
            .padding(16.dp)
            .testTag("panel_snap_layouts"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Snap Layouts • ${state.focusedTask?.label ?: "Cửa sổ hiện tại"}",
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 50 / 50
            SnapGroupCard(modifier = Modifier.weight(1f)) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SnapZoneBox("Trái", Modifier.weight(1f).fillMaxHeight()) {
                        callbacks.onSnapFocused(SnapLayout.LEFT); callbacks.onClosePanels()
                    }
                    SnapZoneBox("Phải", Modifier.weight(1f).fillMaxHeight()) {
                        callbacks.onSnapFocused(SnapLayout.RIGHT); callbacks.onClosePanels()
                    }
                }
            }
            // 66 / 33
            SnapGroupCard(modifier = Modifier.weight(1f)) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SnapZoneBox("2/3", Modifier.weight(2f).fillMaxHeight()) {
                        callbacks.onSnapFocused(SnapLayout.LEFT_TWO_THIRDS); callbacks.onClosePanels()
                    }
                    SnapZoneBox("1/3", Modifier.weight(1f).fillMaxHeight()) {
                        callbacks.onSnapFocused(SnapLayout.RIGHT_ONE_THIRD); callbacks.onClosePanels()
                    }
                }
            }
            // 4 Quarters
            SnapGroupCard(modifier = Modifier.weight(1f)) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SnapZoneBox("TL", Modifier.weight(1f).fillMaxHeight()) {
                            callbacks.onSnapFocused(SnapLayout.TOP_LEFT); callbacks.onClosePanels()
                        }
                        SnapZoneBox("TR", Modifier.weight(1f).fillMaxHeight()) {
                            callbacks.onSnapFocused(SnapLayout.TOP_RIGHT); callbacks.onClosePanels()
                        }
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SnapZoneBox("BL", Modifier.weight(1f).fillMaxHeight()) {
                            callbacks.onSnapFocused(SnapLayout.BOTTOM_LEFT); callbacks.onClosePanels()
                        }
                        SnapZoneBox("BR", Modifier.weight(1f).fillMaxHeight()) {
                            callbacks.onSnapFocused(SnapLayout.BOTTOM_RIGHT); callbacks.onClosePanels()
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FooterPill("⬜ Toàn màn hình", Color(0xFF28559A)) {
                callbacks.onSnapFocused(SnapLayout.MAXIMIZE); callbacks.onClosePanels()
            }
            FooterPill("◎ Căn giữa") {
                callbacks.onSnapFocused(SnapLayout.CENTER); callbacks.onClosePanels()
            }
            FooterPill("⊞ Xếp đều") {
                callbacks.onTileAllWindows(); callbacks.onClosePanels()
            }
            FooterPill("⧉ Xếp tầng") {
                callbacks.onCascadeAllWindows(); callbacks.onClosePanels()
            }
        }
    }
}

@Composable
fun QuickSettingsPanel(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    if (state.osPreset == DesktopOsPreset.MACOS) {
        MacControlCenterPanel(state = state, callbacks = callbacks, modifier = modifier)
    } else {
        WindowsQuickSettingsPanel(state = state, callbacks = callbacks, modifier = modifier)
    }
}

@Composable
private fun WindowsQuickSettingsPanel(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val none = remember { MutableInteractionSource() }
    var naturalScroll by remember { mutableStateOf(callbacks.naturalScrollEnabled()) }
    var threeScreen by remember { mutableStateOf(callbacks.threeScreenEnabled()) }
    var volume by remember(state.status.volumePercent) { mutableStateOf(state.status.volumePercent.toFloat()) }
    var showAudioPicker by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .width(368.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xF51D222C))
            .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(14.dp))
            .clickable(none, null) {}
            .testTag("panel_quick_settings"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (showAudioPicker) {
                // Windows 11 Sound Output sub-view
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { showAudioPicker = false }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        Text("←", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Chọn đầu ra âm thanh",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "${state.status.audioOutputs.size} thiết bị",
                        color = Color(0xFF93A1B8),
                        fontSize = 11.sp,
                    )
                }

                AudioOutputDeviceList(
                    outputs = state.status.audioOutputs,
                    isMacOs = false,
                    onSelect = { dev -> callbacks.onSelectAudioOutput(dev) },
                )
            } else {
                // Row 1 of 2x3 Windows 11 Quick Action Tiles
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WinQuickTile(
                        icon = if (state.status.wifiConnected) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
                        label = state.status.wifiName,
                        active = state.status.wifiConnected,
                        modifier = Modifier.weight(1f),
                        onClick = { callbacks.onToggleWifi() },
                        onArrowClick = { callbacks.onOpenWifiSettings() },
                    )
                    WinQuickTile(
                        icon = Icons.Rounded.Bluetooth,
                        label = "Bluetooth",
                        active = state.status.bluetoothOn,
                        modifier = Modifier.weight(1f),
                        onClick = { callbacks.onToggleBluetooth() },
                        onArrowClick = { callbacks.onOpenBluetoothSettings() },
                    )
                    WinQuickTile(
                        icon = Icons.Rounded.Devices,
                        label = "3 Màn hình",
                        active = threeScreen,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            threeScreen = !threeScreen
                            callbacks.onToggleThreeScreen(threeScreen)
                        },
                    )
                }

                // Row 2 of 2x3 Windows 11 Quick Action Tiles
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WinQuickTile(
                        icon = Icons.Rounded.DashboardCustomize,
                        label = "Góc nóng",
                        active = state.hotCornersEnabled,
                        modifier = Modifier.weight(1f),
                        onClick = { callbacks.onToggleHotCorners(!state.hotCornersEnabled) },
                    )
                    WinQuickTile(
                        icon = Icons.Rounded.SwapVert,
                        label = "Cuộn tự nhiên",
                        active = naturalScroll,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            naturalScroll = !naturalScroll
                            callbacks.onToggleNaturalScroll(naturalScroll)
                        },
                    )
                    WinQuickTile(
                        icon = Icons.Rounded.Mouse,
                        label = "Touchpad",
                        active = false,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            callbacks.onOpenTouchpadDeck()
                            callbacks.onClosePanels()
                        },
                    )
                }
            }

            HorizontalDivider(color = Color(0x18FFFFFF))

            // Windows 11 Volume Slider + Audio Output chevron button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x18FFFFFF))
                        .clickable { callbacks.onToggleMute() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (state.status.isMuted || volume <= 0f) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                        contentDescription = "Âm lượng",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Slider(
                    value = volume,
                    onValueChange = {
                        volume = it
                        callbacks.onVolumeChange(it.toInt())
                    },
                    valueRange = 0f..100f,
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFF4CC2FF),
                        activeTrackColor = Color(0xFF4CC2FF),
                        inactiveTrackColor = Color(0x38FFFFFF),
                    ),
                    modifier = Modifier.weight(1f).height(28.dp),
                )
                Text(
                    text = "${volume.toInt()}%",
                    color = Color(0xFFD5DFEE),
                    fontSize = 11.sp,
                    modifier = Modifier.width(30.dp),
                    textAlign = TextAlign.End,
                )
                // Audio output switcher button (Windows 11 style)
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (showAudioPicker) Color(0xFF4CC2FF) else Color(0x18FFFFFF))
                        .clickable { showAudioPicker = !showAudioPicker },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (showAudioPicker) Icons.Rounded.ExpandLess else Icons.Rounded.ChevronRight,
                        contentDescription = "Đầu ra âm thanh",
                        tint = if (showAudioPicker) Color(0xFF0A1420) else Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // Windows 11 Footer strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF141922))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (state.status.isCharging) "Pin ${state.status.batteryPercent}% • Đang sạc"
                else "Pin ${state.status.batteryPercent}%",
                color = Color(0xFFC2CEE0),
                fontSize = 11.sp,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0x1EFFFFFF))
                        .clickable { callbacks.onSwitchOsPreset(DesktopOsPreset.MACOS) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("macOS", color = Color(0xFFD5E1F2), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0x22FF5F56))
                        .clickable {
                            callbacks.onClosePanels()
                            callbacks.onStopDesk()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PowerSettingsNew,
                        contentDescription = "Tắt DeX",
                        tint = Color(0xFFFF8A80),
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun WinQuickTile(
    icon: ImageVector,
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onArrowClick: (() -> Unit)? = null,
) {
    val bg = if (active) Color(0xFF4CC2FF) else Color(0xFF282F3D)
    val fg = if (active) Color(0xFF0A1420) else Color(0xFFEBF1FA)
    val dividerColor = if (active) Color(0x330A1420) else Color(0x28FFFFFF)
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(bg)
                .border(0.5.dp, if (active) Color.Transparent else Color(0x24FFFFFF), RoundedCornerShape(8.dp)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(imageVector = icon, contentDescription = label, tint = fg, modifier = Modifier.size(18.dp))
            }
            if (onArrowClick != null) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(22.dp)
                        .background(dividerColor),
                )
                Box(
                    modifier = Modifier
                        .width(32.dp)
                        .fillMaxHeight()
                        .clickable(onClick = onArrowClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = "Cài đặt $label",
                        tint = fg.copy(alpha = 0.8f),
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
        Text(
            text = label,
            color = Color(0xFFD5DFEE),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun MacControlCenterPanel(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val none = remember { MutableInteractionSource() }
    var naturalScroll by remember { mutableStateOf(callbacks.naturalScrollEnabled()) }
    var threeScreen by remember { mutableStateOf(callbacks.threeScreenEnabled()) }
    var volume by remember(state.status.volumePercent) { mutableStateOf(state.status.volumePercent.toFloat()) }
    var expandAudio by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .width(344.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xDE1B202C))
            .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(22.dp))
            .clickable(none, null) {}
            .padding(12.dp)
            .testTag("panel_quick_settings"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Top Bento Row: Connectivity glass card + 2 stacked mini-tiles
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Left: Connectivity Bento Card
            Column(
                modifier = Modifier
                    .weight(1.12f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x22FFFFFF))
                    .border(0.5.dp, Color(0x28FFFFFF), RoundedCornerShape(16.dp))
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MacBentoConnectivityRow(
                    icon = if (state.status.wifiConnected) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
                    title = "Wi-Fi",
                    subtitle = state.status.wifiName,
                    active = state.status.wifiConnected,
                    onToggle = { callbacks.onToggleWifi() },
                    onOpenSettings = { callbacks.onOpenWifiSettings() },
                )
                MacBentoConnectivityRow(
                    icon = Icons.Rounded.Bluetooth,
                    title = "Bluetooth",
                    subtitle = if (state.status.bluetoothOn) "Đang bật" else "Đã tắt",
                    active = state.status.bluetoothOn,
                    onToggle = { callbacks.onToggleBluetooth() },
                    onOpenSettings = { callbacks.onOpenBluetoothSettings() },
                )
                MacBentoConnectivityRow(
                    icon = Icons.Rounded.Devices,
                    title = "3 Màn hình",
                    subtitle = if (threeScreen) "Đang bật" else "Tắt",
                    active = threeScreen,
                    onToggle = {
                        threeScreen = !threeScreen
                        callbacks.onToggleThreeScreen(threeScreen)
                    },
                )
            }

            // Right: Two stacked Bento mini-modules
            Column(
                modifier = Modifier.weight(0.92f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MacBentoToggleCard(
                    icon = Icons.Rounded.DashboardCustomize,
                    title = "Góc nóng",
                    subtitle = if (state.hotCornersEnabled) "Bật" else "Tắt",
                    active = state.hotCornersEnabled,
                    onClick = { callbacks.onToggleHotCorners(!state.hotCornersEnabled) },
                )
                MacBentoToggleCard(
                    icon = Icons.Rounded.SwapVert,
                    title = "Cuộn tự nhiên",
                    subtitle = if (naturalScroll) "macOS" else "Chuẩn",
                    active = naturalScroll,
                    onClick = {
                        naturalScroll = !naturalScroll
                        callbacks.onToggleNaturalScroll(naturalScroll)
                    },
                )
                MacBentoToggleCard(
                    icon = Icons.Rounded.Mouse,
                    title = "Touchpad",
                    subtitle = "Mở Deck",
                    active = false,
                    onClick = {
                        callbacks.onOpenTouchpadDeck()
                        callbacks.onClosePanels()
                    },
                )
            }
        }

        // Middle Glass Module: Sound + Output Switcher (macOS Sonoma/Sequoia style)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0x22FFFFFF))
                .border(0.5.dp, Color(0x28FFFFFF), RoundedCornerShape(16.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expandAudio = !expandAudio },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Âm thanh",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = state.status.activeAudioOutputName,
                        color = Color(0xFFAAB7CC),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("${volume.toInt()}%", color = Color(0xFFD0DCEB), fontSize = 11.sp)
                    Icon(
                        imageVector = if (expandAudio) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = "Đầu ra âm thanh",
                        tint = Color(0xFFD0DCEB),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // macOS-style wide white capsule slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(if (state.status.isMuted || volume <= 0f) Color(0x28FFFFFF) else Color(0xFF0A84FF))
                        .clickable { callbacks.onToggleMute() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (state.status.isMuted || volume <= 0f) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                        contentDescription = "Tắt tiếng",
                        tint = Color.White,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Slider(
                    value = volume,
                    onValueChange = {
                        volume = it
                        callbacks.onVolumeChange(it.toInt())
                    },
                    valueRange = 0f..100f,
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color.White,
                        inactiveTrackColor = Color(0x36FFFFFF),
                    ),
                    modifier = Modifier.weight(1f).height(26.dp),
                )
            }

            if (expandAudio) {
                HorizontalDivider(color = Color(0x1EFFFFFF))
                Text(
                    text = "Đầu ra",
                    color = Color(0xFF9EAAC0),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
                AudioOutputDeviceList(
                    outputs = state.status.audioOutputs,
                    isMacOs = true,
                    onSelect = { dev -> callbacks.onSelectAudioOutput(dev) },
                )
            }
        }

        // Bottom Bento Row: OS Switcher + Battery / Stop
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0x22FFFFFF))
                    .border(0.5.dp, Color(0x28FFFFFF), RoundedCornerShape(14.dp))
                    .clickable { callbacks.onSwitchOsPreset(DesktopOsPreset.WINDOWS_11) }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Computer,
                    contentDescription = null,
                    tint = Color(0xFF64D2FF),
                    modifier = Modifier.size(16.dp),
                )
                Text("Windows 11", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0x22FFFFFF))
                    .border(0.5.dp, Color(0x28FFFFFF), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Pin ${state.status.batteryPercent}%",
                    color = Color(0xFFD5DFEE),
                    fontSize = 12.sp,
                )
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color(0x33FF453A))
                        .clickable {
                            callbacks.onClosePanels()
                            callbacks.onStopDesk()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PowerSettingsNew,
                        contentDescription = "Tắt DeX",
                        tint = Color(0xFFFF6961),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MacBentoConnectivityRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    active: Boolean,
    onToggle: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clickable(onClick = onToggle),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(if (active) Color(0xFF0A84FF) else Color(0x28FFFFFF)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(imageVector = icon, contentDescription = title, tint = Color.White, modifier = Modifier.size(16.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(
                    subtitle,
                    color = Color(0xFFA2B0C6),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onOpenSettings != null) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Color(0x16FFFFFF))
                    .clickable(onClick = onOpenSettings),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "Cài đặt $title",
                    tint = Color(0xFFD0DCEB),
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun MacBentoToggleCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x22FFFFFF))
            .border(0.5.dp, Color(0x28FFFFFF), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(if (active) Color(0xFF0A84FF) else Color(0x28FFFFFF)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = title, tint = Color.White, modifier = Modifier.size(14.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(subtitle, color = Color(0xFFA2B0C6), fontSize = 10.sp, maxLines = 1)
        }
    }
}

@Composable
private fun AudioOutputDeviceList(
    outputs: List<AudioOutputDevice>,
    isMacOs: Boolean,
    onSelect: (AudioOutputDevice) -> Unit,
) {
    if (outputs.isEmpty()) {
        Text(
            text = "Không tìm thấy thiết bị đầu ra âm thanh",
            color = Color(0xFF9AA8BC),
            fontSize = 12.sp,
            modifier = Modifier.padding(vertical = 6.dp),
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        outputs.forEach { dev ->
            val accent = if (isMacOs) Color(0xFF0A84FF) else Color(0xFF4CC2FF)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (dev.isActive) accent.copy(alpha = 0.22f) else Color(0x14FFFFFF))
                    .border(
                        width = if (dev.isActive) 1.dp else 0.dp,
                        color = if (dev.isActive) accent.copy(alpha = 0.65f) else Color.Transparent,
                        shape = RoundedCornerShape(10.dp),
                    )
                    .clickable { onSelect(dev) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(if (dev.isActive) accent else Color(0x26FFFFFF)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = audioDeviceIcon(dev.type),
                        contentDescription = dev.name,
                        tint = if (dev.isActive && !isMacOs) Color(0xFF0A1420) else Color.White,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = dev.name,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = if (dev.isActive) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (dev.subtitle.isNotEmpty()) {
                        Text(
                            text = dev.subtitle,
                            color = Color(0xFF9EABC0),
                            fontSize = 10.sp,
                            maxLines = 1,
                        )
                    }
                }
                if (dev.isActive) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Đang chọn",
                        tint = accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

private fun audioDeviceIcon(deviceType: Int?): ImageVector = when (deviceType) {
    android.media.AudioDeviceInfo.TYPE_HDMI,
    android.media.AudioDeviceInfo.TYPE_HDMI_ARC,
    android.media.AudioDeviceInfo.TYPE_HDMI_EARC -> Icons.Rounded.Tv
    android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
    android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER,
    android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
    android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    android.media.AudioDeviceInfo.TYPE_USB_HEADSET -> Icons.Rounded.Headphones
    else -> Icons.Rounded.Speaker
}

@Composable
fun AltTabHudPanel(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val byId = state.tasks.associateBy { it.taskId }
    val items = state.altTabSnapshotIds.mapNotNull { byId[it] }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xEA171C26))
            .border(1.dp, Color(0x44FFFFFF), RoundedCornerShape(22.dp))
            .padding(horizontal = 18.dp, vertical = 14.dp)
            .testTag("panel_alt_tab_hud"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEachIndexed { idx, task ->
            val selected = idx == state.altTabSelectedIndex
            val icon = callbacks.iconFor(task.pkg)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(96.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (selected) Color(0x3D4CC2FF) else Color.Transparent)
                    .border(
                        width = if (selected) 2.dp else 0.dp,
                        color = if (selected) Color(0xFF4CC2FF) else Color.Transparent,
                        shape = RoundedCornerShape(14.dp),
                    )
                    .clickable {
                        callbacks.onShowTask(task.taskId)
                        callbacks.onClosePanels()
                    }
                    .padding(10.dp),
            ) {
                if (icon != null) {
                    Image(bitmap = icon, contentDescription = task.label, modifier = Modifier.size(44.dp))
                } else {
                    Box(
                        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF2B3446)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(task.label.take(2).uppercase(), color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = task.label,
                    color = Color.White,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
fun AppContextMenuPanel(
    state: DesktopShellState,
    callbacks: DesktopShellCallbacks,
    modifier: Modifier = Modifier,
) {
    val pkg = state.contextMenuPkg ?: return
    val taskId = state.contextMenuTaskId
    val label = callbacks.labelFor(pkg)
    val icon = callbacks.iconFor(pkg)
    val isPinned = pkg in state.pinnedPackages
    val none = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .width(260.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xF51B212D))
            .border(1.dp, Color(0x3DFFFFFF), RoundedCornerShape(14.dp))
            .clickable(none, null) {}
            .padding(8.dp)
            .testTag("panel_app_context_menu")
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (icon != null) {
                Image(bitmap = icon, contentDescription = label, modifier = Modifier.size(22.dp))
            }
            Text(
                text = label,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x26FFFFFF)))

        val windows = state.tasks.filter { it.pkg == pkg }
        if (windows.size > 1) {
            windows.forEach { task ->
                val status = when {
                    !task.visible || task.minimized -> "Đang ẩn"
                    task.taskId == state.focusedTaskId -> "Đang chọn"
                    else -> "${task.bounds.width} × ${task.bounds.height}"
                }
                ContextMenuItem("Cửa sổ #${task.taskId}  ·  $status") {
                    callbacks.onClosePanels()
                    callbacks.onShowTask(task.taskId)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x26FFFFFF)))
        }
        ContextMenuItem("Cửa sổ mới (New window)") {
            callbacks.onClosePanels()
            callbacks.onLaunchNewWindow(pkg)
        }
        ContextMenuItem(if (isPinned) "Bỏ ghim khỏi thanh tác vụ" else "Ghim vào thanh tác vụ") {
            callbacks.onTogglePin(pkg)
            callbacks.onClosePanels()
        }

        if (taskId != null) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x26FFFFFF)))
            ContextMenuItem("Ghép nửa trái") {
                callbacks.onClosePanels()
                callbacks.onSnapTask(taskId, SnapLayout.LEFT)
            }
            ContextMenuItem("Ghép nửa phải") {
                callbacks.onClosePanels()
                callbacks.onSnapTask(taskId, SnapLayout.RIGHT)
            }
            ContextMenuItem("Phóng to / Khôi phục") {
                callbacks.onClosePanels()
                callbacks.onToggleMaximizeTask(taskId)
            }
            ContextMenuItem("Thu nhỏ (Minimize)") {
                callbacks.onClosePanels()
                callbacks.onMinimizeTask(taskId)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x26FFFFFF)))
            ContextMenuItem("Đóng cửa sổ (Close)", danger = true) {
                callbacks.onClosePanels()
                callbacks.onCloseTask(taskId)
            }
        }
    }
}

@Composable
private fun ContextMenuItem(
    title: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = if (danger) Color(0xFFFF7B7B) else Color(0xFFE8EEF7),
            fontSize = 12.sp,
            fontWeight = if (danger) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

@Composable
private fun SnapGroupCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier = modifier
            .height(74.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0x1CFFFFFF))
            .border(0.75.dp, Color(0x2EFFFFFF), RoundedCornerShape(10.dp))
            .padding(5.dp),
    ) {
        content()
    }
}

@Composable
private fun SnapZoneBox(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0x384CC2FF))
            .border(0.75.dp, Color(0x664CC2FF), RoundedCornerShape(6.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MiniWindowBtn(symbol: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(Color(0x24FFFFFF))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, color = Color.White, fontSize = 12.sp)
    }
}

@Composable
private fun FooterPill(
    label: String,
    bg: Color = Color(0x28FFFFFF),
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun PresetPill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFF2D7FF9) else Color(0x22FFFFFF))
            .border(
                width = 1.dp,
                color = if (selected) Color(0xFF70C5FF) else Color(0x28FFFFFF),
                shape = RoundedCornerShape(10.dp),
            )
            .clickable { onClick() }
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun QuickToggleRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, color = Color(0xFFE0E8F5), fontSize = 12.sp)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
