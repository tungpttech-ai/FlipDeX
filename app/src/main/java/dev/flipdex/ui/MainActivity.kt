package dev.flipdex.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flipdex.desk.DeskController
import dev.flipdex.desk.DeskPrefs
import dev.flipdex.desk.ResolutionPreset
import dev.flipdex.shizuku.ShizukuShell

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = DeskPrefs(this)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF4DA3FF),
                    secondary = Color(0xFF70D6FF),
                    background = Color(0xFF0E1117),
                    surface = Color(0xFF171C26),
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    FlipDeXScreen(
                        prefs = prefs,
                        onOpenAccessibility = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onRequestShizuku = {
                            ShizukuShell.request()
                        },
                        onOpenTouchpadDeck = {
                            startActivity(Intent(this, TouchpadDeckActivity::class.java))
                        },
                        onOpenMultiScreenApps = {
                            startActivity(Intent(this, MultiScreenAppsActivity::class.java))
                        },
                        onRefresh = {
                            DeskController.refreshState(this)
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        DeskController.refreshState(this)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlipDeXScreen(
    prefs: DeskPrefs,
    onOpenAccessibility: () -> Unit,
    onRequestShizuku: () -> Unit,
    onOpenTouchpadDeck: () -> Unit,
    onOpenMultiScreenApps: () -> Unit,
    onRefresh: () -> Unit,
) {
    val ctx = LocalContext.current
    val state by DeskController.state.collectAsState()
    var feedback by remember { mutableStateOf<String?>(null) }

    var autoStart by remember { mutableStateOf(prefs.autoStart) }
    var resolution by remember { mutableStateOf(prefs.resolution) }
    var dpi by remember { mutableIntStateOf(prefs.dpi) }
    var forceDesktop by remember { mutableStateOf(prefs.forceDesktop) }
    var matchInnerDpi by remember { mutableStateOf(prefs.matchInnerDpi) }
    var showTaskbar by remember { mutableStateOf(prefs.showTaskbarOverlay) }
    var threeScreen by remember { mutableStateOf(prefs.threeScreenMode) }
    var coverLauncher by remember { mutableStateOf(prefs.coverLauncherEnabled) }

    DisposableEffect(Unit) {
        ShizukuShell.listen { onRefresh() }
        onRefresh()
        onDispose { ShizukuShell.unlisten() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("FlipDeX", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(
                    "Samsung DeX & 3 Màn hình cho Galaxy Z Flip 5",
                    fontSize = 13.sp,
                    color = Color(0xFF9EA7B8)
                )
            }
            StatusPill(
                active = state.running,
                label = if (state.running) "Đang chạy" else "Đã tắt"
            )
        }

        // Main Action Card
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = feedback ?: state.statusMessage,
                    color = Color(0xFFD6DEEB),
                    fontSize = 14.sp
                )
                val ready = state.shizukuAllowed && state.accessibilityReady && state.monitorId >= 0
                Button(
                    onClick = {
                        feedback = if (state.running) {
                            DeskController.stop()
                            "Đã tắt FlipDeX"
                        } else {
                            DeskController.start()
                        }
                    },
                    enabled = state.running || ready,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.running) Color(0xFFE05252) else Color(0xFF3A8BFF)
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Text(
                        text = if (state.running) "Tắt Samsung DeX" else "Bật Samsung DeX trên màn ngoài",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                }

                // Quick Launchers for Laptop Touchpad+Deck Keyboard & 3-Screen All-Apps
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onOpenTouchpadDeck,
                        enabled = state.running,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF28559A)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Touchpad Laptop + Deck", fontSize = 12.sp, color = Color.White)
                    }
                    Button(
                        onClick = onOpenMultiScreenApps,
                        enabled = state.shizukuAllowed,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF245746)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Mở App (3 Màn hình)", fontSize = 12.sp, color = Color.White)
                    }
                }

                if (state.running) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { DeskController.openAppDrawer() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("App Drawer DeX", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { DeskController.openRecents() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Đa nhiệm DeX", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Quick Touchpad when running
        if (state.running) {
            TouchpadCard(onExpand = onOpenTouchpadDeck)
        }

        // 3-Screen Mode & Cover Launcher Card
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Màn hình phụ & Chế độ 3 Màn hình", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color.White)
                ToggleRow(
                    title = "Bật Launcher Màn hình phụ (Full Apps)",
                    subtitle = "Hiện toàn bộ ứng dụng, Touchpad mini & nút DeX trên màn hình phụ ngoài",
                    checked = coverLauncher,
                    onCheckedChange = { enabled ->
                        coverLauncher = enabled
                        prefs.coverLauncherEnabled = enabled
                        if (enabled) DeskController.openCoverLauncher(ctx)
                    }
                )
                ToggleRow(
                    title = "Bật song song 3 màn hình (Chính + Phụ + DeX)",
                    subtitle = if (state.threeScreenActive)
                        "Đang kích hoạt đồng thời cả 3 màn hình (CONCURRENT_INNER_DEFAULT)"
                    else
                        "Giữ sáng cả màn trong & màn phụ cùng lúc với màn hình ngoài DeX",
                    checked = threeScreen,
                    onCheckedChange = { enabled ->
                        threeScreen = enabled
                        DeskController.setThreeScreenMode(ctx, enabled)
                    }
                )
                OutlinedButton(
                    onClick = { DeskController.openCoverLauncher(ctx) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Mở Launcher trên Màn hình phụ ngay", fontSize = 13.sp)
                }
            }
        }

        // Readiness Checklist
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Trạng thái hệ thống", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color.White)

                CheckRow(
                    title = "Shizuku",
                    subtitle = when {
                        state.shizukuAllowed -> "Đã kết nối & được cấp quyền"
                        state.shizukuRunning -> "Đang chạy — cần cấp quyền cho FlipDeX"
                        else -> "Chưa chạy — khởi động qua ADB / Wireless Debugging"
                    },
                    ok = state.shizukuAllowed,
                    actionLabel = if (state.shizukuRunning && !state.shizukuAllowed) "Cấp quyền" else null,
                    onAction = onRequestShizuku
                )

                CheckRow(
                    title = "Dịch vụ Trợ năng (Accessibility)",
                    subtitle = if (state.accessibilityReady) "Đang bật" else "Cần bật để hiển thị DeX & con trỏ lên màn ngoài",
                    ok = state.accessibilityReady,
                    actionLabel = if (!state.accessibilityReady) "Mở cài đặt" else null,
                    onAction = onOpenAccessibility
                )

                CheckRow(
                    title = "Màn hình ngoài (HDMI / USB-C)",
                    subtitle = if (state.monitorId >= 0) {
                        "${state.monitorName ?: "External"} • ${state.monitorWidth}×${state.monitorHeight} (Display #${state.monitorId})"
                    } else {
                        "Chưa phát hiện màn hình ngoài"
                    },
                    ok = state.monitorId >= 0,
                    actionLabel = "Quét lại",
                    onAction = onRefresh
                )
            }
        }

        // Display & Resolution Settings
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Độ phân giải & DPI", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color.White)

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ResolutionPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = resolution == preset,
                            onClick = {
                                resolution = preset
                                prefs.resolution = preset
                            },
                            label = { Text(preset.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF28559A),
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }

                Text("Mật độ hiển thị (DPI)", fontSize = 13.sp, color = Color(0xFF9EA7B8))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(120, 160, 200, 240).forEach { value ->
                        FilterChip(
                            selected = dpi == value,
                            onClick = {
                                dpi = value
                                prefs.dpi = value
                            },
                            label = { Text("$value") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF28559A),
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }
            }
        }

        // Behavior Settings
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Tùy chọn", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color.White)

                ToggleRow(
                    title = "Tự động bật khi cắm HDMI / USB-C",
                    subtitle = "Tự mở Samsung DeX ngay khi phát hiện màn hình ngoài",
                    checked = autoStart,
                    onCheckedChange = { autoStart = it; prefs.autoStart = it }
                )

                ToggleRow(
                    title = "Ép chế độ cửa sổ Freeform cho mọi app",
                    subtitle = "Mở khóa freeform, non-resizable & desktop mode cho toàn bộ ứng dụng",
                    checked = forceDesktop,
                    onCheckedChange = { forceDesktop = it; prefs.forceDesktop = it }
                )

                ToggleRow(
                    title = "Hiện thanh ứng dụng FlipDeX trên Taskbar",
                    subtitle = "Hiển thị App Drawer, Đa nhiệm và các cửa sổ đang mở trên DeX",
                    checked = showTaskbar,
                    onCheckedChange = { showTaskbar = it; prefs.showTaskbarOverlay = it }
                )

                ToggleRow(
                    title = "Đồng bộ DPI màn hình chính (chỉ dùng khi gập máy)",
                    subtitle = "Thu nhỏ màn trong xuống bằng DPI DeX; tắt sẽ khôi phục 480 DPI ngay",
                    checked = matchInnerDpi,
                    onCheckedChange = {
                        matchInnerDpi = it
                        prefs.matchInnerDpi = it
                        if (!it) DeskController.resetInnerDpi()
                    }
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun TouchpadCard(onExpand: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF171C26)),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Touchpad nhanh", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Color.White)
                Text(
                    "Mở Touchpad Laptop ↗",
                    color = Color(0xFF4DA3FF),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { onExpand() }.padding(4.dp)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(145.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF10141D))
                    .border(1.dp, Color(0xFF2B3548), RoundedCornerShape(14.dp))
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            DeskController.touchpadMove(dragAmount.x * 1.8f, dragAmount.y * 1.8f)
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { DeskController.touchpadClick(MotionEvent.BUTTON_PRIMARY, false) },
                            onDoubleTap = { DeskController.touchpadClick(MotionEvent.BUTTON_PRIMARY, true) }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Text("Vuốt di chuyển • Chạm = Trái • Chạm 2 lần = Đúp", color = Color(0xFF6B778D), fontSize = 12.sp)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = { DeskController.touchpadClick(MotionEvent.BUTTON_PRIMARY, false) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Trái", fontSize = 12.sp) }

                OutlinedButton(
                    onClick = { DeskController.touchpadClick(MotionEvent.BUTTON_PRIMARY, true) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Đúp 2×", fontSize = 12.sp) }

                OutlinedButton(
                    onClick = { DeskController.touchpadClick(MotionEvent.BUTTON_SECONDARY, false) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Phải", fontSize = 12.sp) }

                OutlinedButton(
                    onClick = { DeskController.touchpadScroll(2f) },
                    shape = RoundedCornerShape(10.dp)
                ) { Text("▲", fontSize = 12.sp) }

                OutlinedButton(
                    onClick = { DeskController.touchpadScroll(-2f) },
                    shape = RoundedCornerShape(10.dp)
                ) { Text("▼", fontSize = 12.sp) }
            }
        }
    }
}

@Composable
private fun StatusPill(active: Boolean, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) Color(0x3322C55E) else Color(0x339EA7B8))
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (active) Color(0xFF22C55E) else Color(0xFF9EA7B8))
        )
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun CheckRow(
    title: String,
    subtitle: String,
    ok: Boolean,
    actionLabel: String?,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (ok) Color(0xFF22C55E) else Color(0xFFF59E0B))
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, color = Color(0xFF9EA7B8), fontSize = 12.sp)
            }
        }
        if (actionLabel != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = actionLabel,
                color = Color(0xFF4DA3FF),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onAction() }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = Color(0xFF9EA7B8), fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
