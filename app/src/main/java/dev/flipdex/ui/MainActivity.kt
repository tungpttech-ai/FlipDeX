package dev.flipdex.ui

import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.LifecycleOwner
import dev.flipdex.BuildConfig
import dev.flipdex.reports.Reports
import dev.flipdex.R
import dev.flipdex.desk.DeskController
import dev.flipdex.desk.DeskOverlayService
import dev.flipdex.desk.DeskPrefs
import dev.flipdex.desk.CoverMode
import dev.flipdex.desk.DesktopDensity
import dev.flipdex.desk.DeskState
import dev.flipdex.desk.RecoveryFailureReason
import dev.flipdex.desk.ResolutionPreset
import dev.flipdex.desktop.core.DesktopOsPreset
import dev.flipdex.desktop.core.ShellPanel
import dev.flipdex.shizuku.ShizukuShell
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = DeskPrefs(this)

        setContent {
            MaterialTheme(colorScheme = AuraColors) {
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

    private val monitors = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refreshDesktop()
        override fun onDisplayRemoved(displayId: Int) = refreshDesktop()
        override fun onDisplayChanged(displayId: Int) = Unit
    }

    override fun onResume() {
        super.onResume()
        getSystemService(DisplayManager::class.java).registerDisplayListener(monitors, null)
        refreshDesktop()
    }

    override fun onPause() {
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(monitors)
        super.onPause()
    }

    private fun refreshDesktop() {
        DeskController.refreshState(this)
        if (DeskController.shouldLaunchOverlay(this)) DeskOverlayService.launch(this, manual = false)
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
    val shellState by DeskController.shellState.collectAsState()
    var feedback by remember { mutableStateOf<String?>(null) }

    var osPreset by remember { mutableStateOf(prefs.osPreset) }
    var naturalScroll by remember { mutableStateOf(prefs.naturalScroll) }
    var hotCorners by remember { mutableStateOf(prefs.hotCornersEnabled) }
    var routeKeyboard by remember { mutableStateOf(prefs.routeKeyboard) }
    var autoStart by remember { mutableStateOf(prefs.autoStart) }
    var resolution by remember { mutableStateOf(prefs.resolution) }
    var dpi by remember { mutableIntStateOf(prefs.dpi) }
    val width = resolution.width.takeIf { it > 0 } ?: state.monitorWidth
    val height = resolution.height.takeIf { it > 0 } ?: state.monitorHeight
    val nextDpi = DesktopDensity.resolve(dpi, width, height)
    val nextAuto = DesktopDensity.resolve(DesktopDensity.AUTO, width, height)
    val dpiLabel = if (dpi == DesktopDensity.AUTO) "Tự động ($nextDpi DPI)" else "$dpi DPI"
    var forceDesktop by remember { mutableStateOf(prefs.forceDesktop) }
    var matchInnerDpi by remember { mutableStateOf(prefs.matchInnerDpi) }
    var showTaskbar by remember { mutableStateOf(prefs.showTaskbarOverlay) }
    var nativeDesktopShell by remember { mutableStateOf(prefs.nativeDesktopShell) }
    var showWindowCaption by remember { mutableStateOf(prefs.showWindowCaptionOverlay) }
    var coverMode by remember { mutableStateOf(prefs.coverMode) }

    DisposableEffect(Unit) {
        ShizukuShell.listen { onRefresh() }
        onRefresh()
        onDispose { ShizukuShell.unlisten() }
    }

    var page by rememberSaveable { mutableStateOf(Page.Home) }
    var reportStateTick by remember { mutableIntStateOf(0) }
    var showReportDisclosure by remember { mutableStateOf(Reports.needsDisclosure) }
    BackHandler(page != Page.Home) { page = Page.Home }
    val ready = isReadinessSatisfied(state)
    val showReadinessAtTop = (!ready && !state.running) || (!state.running && resolveRecoveryGuidance(state)?.isError == true)
    val onOpenOverlay = {
        ctx.startActivity(
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:${ctx.packageName}")
            )
        )
    }
    val onRetryRecovery = {
        val started = DeskController.retrySessionRecovery(ctx) { updated ->
            DeskController.refreshState(ctx)
            if (!updated.hasPendingRecovery && updated.failureReason == RecoveryFailureReason.NONE) {
                feedback = "Đã khôi phục thiết lập hệ thống"
            }
        }
        if (started) {
            feedback = "Đang thử khôi phục thiết lập hệ thống…"
        } else {
            DeskController.refreshState(ctx)
        }
    }
    LaunchedEffect(feedback, state.running) {
        delay(3500)
        feedback = null
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 18.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (page != Page.Home) {
                IconButton(onClick = { page = Page.Home }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Trở về")
                }
            }
            Text(page.title, fontWeight = FontWeight.Bold, fontSize = 26.sp, modifier = Modifier.weight(1f))
            if (page != Page.Settings) {
                IconButton(onClick = { page = Page.Settings },
                    modifier = Modifier.background(Panel, CircleShape)) {
                    Icon(Icons.Outlined.Settings, "Cài đặt")
                }
            }
        }
        val scroll = rememberScrollState()
        LaunchedEffect(page) { scroll.scrollTo(0) }
        Column(Modifier.weight(1f).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (page == Page.Home) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                        .background(Brush.radialGradient(listOf(Color(0xFF514991), Color(0xFF1D1D39))))
                        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        StatusPill(state.running, when {
                            state.running -> "Đang chạy"
                            ready -> "Sẵn sàng"
                            else -> "Chưa sẵn sàng"
                        })
                        Text("Samsung DeX", color = Muted, fontSize = 12.sp)
                    }
                    Image(painterResource(R.drawable.aura_devices), null,
                        Modifier.fillMaxWidth().height(146.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(state.monitorName ?: "Màn hình ngoài", fontSize = 18.sp,
                                fontWeight = FontWeight.Bold, maxLines = 2)
                            Text(if (state.virtualDisplayId >= 0)
                                "${state.deskWidth} × ${state.deskHeight}  ·  ${state.deskDpi} DPI"
                                else if (state.monitorId >= 0)
                                "${state.monitorWidth} × ${state.monitorHeight}  ·  $dpiLabel"
                                else "Kết nối qua HDMI hoặc USB-C", color = Muted, fontSize = 13.sp)
                        }
                        IconButton(onClick = {
                            feedback = if (state.running) {
                                DeskController.stop()
                                "Đã tắt FlipDeX"
                            } else DeskController.start(ctx)
                        }, enabled = state.running || ready,
                            modifier = Modifier.background(KeySurface, CircleShape)) {
                            Icon(Icons.Outlined.PowerSettingsNew, if (state.running) "Tắt DeX" else "Bật DeX",
                                tint = if (state.running || ready) Lavender else Muted.copy(alpha = .4f))
                        }
                    }
                    Text(feedback ?: state.statusMessage, color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
                }
                if (showReadinessAtTop) {
                    ReadinessCard(
                        state = state,
                        onRequestShizuku = onRequestShizuku,
                        onOpenOverlay = onOpenOverlay,
                        onOpenAccessibility = onOpenAccessibility,
                        onRefresh = onRefresh,
                        onRetryRecovery = onRetryRecovery,
                        lifecycleOwner = ctx as? LifecycleOwner,
                    )
                }
                Button(onClick = onOpenTouchpadDeck, enabled = state.running,
                    shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().height(56.dp)) {
                    Icon(Icons.Outlined.TouchApp, null)
                    Text("Mở Deck", Modifier.weight(1f).padding(start = 12.dp), fontSize = 16.sp)
                    Icon(Icons.Outlined.NorthEast, null)
                }
                shellState.focusedTask?.takeIf { it.pkg == "com.android.vending" && state.running }?.let { play ->
                    OutlinedButton(onClick = {
                        DeskController.openPlayHdmi(play.taskId) { feedback = "Không chuyển được CH Play sang HDMI" }
                    }, modifier = Modifier.fillMaxWidth()) { Text("CH Play trực tiếp trên HDMI") }
                }
                Text("Không gian làm việc", fontWeight = FontWeight.SemiBold)
                Column(Modifier.clip(RoundedCornerShape(22.dp)).background(Panel)) {
                    WorkspaceRow(Icons.Outlined.Apps, "Mở trên 3 màn hình", "Chọn ứng dụng và màn hình đích",
                        state.shizukuAllowed, onOpenMultiScreenApps)
                    if (state.virtualDisplayId >= 0 && !state.accessibilityReady && remember(ctx) {
                            ctx.packageManager.getLaunchIntentForPackage("com.android.chrome") != null
                        }) {
                        WorkspaceRow(Icons.Outlined.Memory, "EasyEDA Pro · Chrome", "Mở trình chỉnh sửa trên DeX") {
                            DeskController.openEasyEda(chrome = true)
                        }
                    }
                    if (state.virtualDisplayId >= 0 && remember(ctx) {
                            ctx.packageManager.getLaunchIntentForPackage("com.sec.android.app.sbrowser") != null
                        }) {
                        WorkspaceRow(Icons.Outlined.Memory, "EasyEDA Pro · Samsung Internet", "Mở trình chỉnh sửa trên DeX") {
                            DeskController.openEasyEda(chrome = false)
                        }
                    }
                    WorkspaceRow(Icons.Outlined.Monitor, "Màn hình", "${resolution.label} · $dpiLabel") { page = Page.Display }
                    WorkspaceRow(Icons.Outlined.Palette, "Giao diện", when (osPreset) {
                        DesktopOsPreset.DEFAULT -> "Samsung DeX"
                        DesktopOsPreset.WINDOWS_11 -> "Windows 11"
                        DesktopOsPreset.MACOS -> "macOS"
                    }) { page = Page.Style }
                }
                if (state.running) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { DeskController.openSearchOrStart() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                if (shellState.osPreset == DesktopOsPreset.MACOS) "Spotlight" else "Start Menu",
                                fontSize = 12.sp
                            )
                        }
                        OutlinedButton(
                            onClick = { DeskController.openOverview() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                if (shellState.osPreset == DesktopOsPreset.MACOS) "Mission Control" else "Đa nhiệm",
                                fontSize = 12.sp
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { DeskController.togglePanel(ShellPanel.SNAP_LAYOUTS) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Chia cửa sổ", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { DeskController.tileAllWindows() },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Xếp đều cửa sổ", fontSize = 12.sp)
                        }
                    }
                }
                // Quick Touchpad when running
                if (state.running) {
                    TouchpadCard(
                        sensitivity = prefs.touchpadSensitivity,
                        osPreset = shellState.osPreset,
                        naturalScroll = naturalScroll,
                        onExpand = onOpenTouchpadDeck,
                    )
                }
            }
            if (page == Page.Settings) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.PhoneAndroid, null,
                            Modifier.background(KeySurface, RoundedCornerShape(14.dp)).padding(10.dp),
                            tint = if (state.coverOn) Lavender else Muted)
                        Spacer(Modifier.width(12.dp))
                        CoverPowerRow(state) { DeskController.setCoverPower(ctx, it) }
                    }
                }
                Column(Modifier.clip(RoundedCornerShape(22.dp)).background(Panel)) {
                    WorkspaceRow(Icons.Outlined.Monitor, "Màn hình", "Độ phân giải, DPI và màn hình phụ") { page = Page.Display }
                    WorkspaceRow(Icons.Outlined.Palette, "Giao diện", "Desktop và cử chỉ") { page = Page.Style }
                }
            }
            if (page == Page.Settings || (page == Page.Home && !showReadinessAtTop)) {
                ReadinessCard(
                    state = state,
                    onRequestShizuku = onRequestShizuku,
                    onOpenOverlay = onOpenOverlay,
                    onOpenAccessibility = onOpenAccessibility,
                    onRefresh = onRefresh,
                    onRetryRecovery = onRetryRecovery,
                    lifecycleOwner = ctx as? LifecycleOwner,
                )
            }
            if (page == Page.Style) {
                // Desktop OS Mode Card (Mặc định / Windows 11 / macOS) — strictly in Settings
                Card(
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Giao diện & Thanh trên ứng dụng", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color.White)
                        Text(
                            "Chọn kiểu giao diện Desktop & thanh trên: Mặc định (Samsung DeX gốc), Windows 11, hoặc macOS.",
                            fontSize = 12.sp,
                            color = Muted
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            DesktopOsPreset.entries.forEach { preset ->
                                val selected = osPreset == preset
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        osPreset = preset
                                        DeskController.setOsPreset(ctx, preset)
                                    },
                                    label = {
                                        Text(
                                            when (preset) {
                                                DesktopOsPreset.DEFAULT -> "Mặc định"
                                                DesktopOsPreset.WINDOWS_11 -> "Win 11"
                                                DesktopOsPreset.MACOS -> "macOS"
                                            },
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = Ink,
                                        selectedLabelColor = Color.White,
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        ToggleRow(
                            title = "Cuộn tự nhiên (Natural Scroll)",
                            subtitle = "Cuộn 2 ngón có quán tính (mặc định bật trên macOS)",
                            checked = naturalScroll,
                            onCheckedChange = {
                                naturalScroll = it
                                prefs.naturalScroll = it
                            }
                        )
                        ToggleRow(
                            title = "Góc nóng (Hot Corners)",
                            subtitle = "Đưa chuột vào 4 góc màn hình để mở Mission Control, Quick Settings, Spotlight, Desktop",
                            checked = hotCorners,
                            onCheckedChange = {
                                hotCorners = it
                                prefs.hotCornersEnabled = it
                                DeskController.initShellState(ctx)
                            }
                        )
                    }
                }
            }
            if (page == Page.Display) {
                // Display & Resolution Settings
                Card(
                    colors = CardDefaults.cardColors(containerColor = Panel),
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
                                        selectedContainerColor = Ink,
                                        selectedLabelColor = Color.White
                                    )
                                )
                            }
                        }

                        Text("Tỷ lệ ứng dụng trên DeX", fontWeight = FontWeight.SemiBold)
                        Text("DPI thấp hơn giúp hiển thị nhiều nội dung hơn. Tự động chọn $nextAuto DPI theo độ phân giải.",
                            fontSize = 12.sp, color = Muted)
                        if (state.virtualDisplayId >= 0) {
                            Text("Đang dùng ${state.deskWidth} × ${state.deskHeight} · ${state.deskDpi} DPI",
                                fontSize = 13.sp, color = Lavender)
                            if (state.deskDpi != nextDpi || width != state.deskWidth || height != state.deskHeight) {
                                Text("Độ phân giải mới và các thay đổi chưa áp dụng sẽ có hiệu lực khi mở lại DeX.",
                                    fontSize = 12.sp, color = Muted)
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DesktopDensity.choices.forEach { value ->
                                FilterChip(
                                    selected = dpi == value,
                                    onClick = {
                                        dpi = value
                                        DeskController.setDesktopDensity(ctx, value)
                                    },
                                    label = { Text(if (value == DesktopDensity.AUTO) "Tự động" else "$value") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = Ink,
                                        selectedLabelColor = Color.White
                                    )
                                )
                            }
                        }
                    }
                }
            }
            if (page == Page.Display) {
                // 3-Screen Mode & Cover Launcher Card
                Card(
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Màn hình phụ", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color.White)
                        CoverPowerRow(state) { DeskController.setCoverPower(ctx, it) }
                        ToggleRow(
                            title = "Dùng trang chủ Samsung",
                            subtitle = "Tắt giao diện tự mở của FlipDeX. Trong Cài đặt Samsung → Màn hình ngoài → Tiện ích, chọn FlipDeX nếu có trong danh sách.",
                            checked = coverMode == CoverMode.OFF,
                            onCheckedChange = {
                                coverMode = if (it) CoverMode.OFF else CoverMode.CLOCK
                                DeskController.setCoverMode(ctx, coverMode)
                            }
                        )
                        ToggleRow(
                            title = "Đồng hồ và ứng dụng FlipDeX",
                            subtitle = "Khi khóa hiện đồng hồ. Mở khóa hiện DeX, Touchpad và lưới ứng dụng toàn màn hình.",
                            checked = coverMode == CoverMode.CLOCK,
                            onCheckedChange = {
                                coverMode = if (it) CoverMode.CLOCK else CoverMode.OFF
                                DeskController.setCoverMode(ctx, coverMode)
                            }
                        )
                        ToggleRow(
                            title = "Widget nổi FlipDeX",
                            subtitle = "Hiện trên màn hình chính Samsung khi mở khóa. Kéo biểu tượng để di chuyển, chạm để thu gọn.",
                            checked = coverMode == CoverMode.FLOATING,
                            onCheckedChange = {
                                coverMode = if (it) CoverMode.FLOATING else CoverMode.OFF
                                DeskController.setCoverMode(ctx, coverMode)
                            }
                        )
                        ToggleRow(
                            title = "Tự mở launcher toàn màn hình",
                            subtitle = "Mở danh sách ứng dụng thay cho widget nổi khi về màn hình chính.",
                            checked = coverMode == CoverMode.LAUNCHER,
                            onCheckedChange = {
                                coverMode = if (it) CoverMode.LAUNCHER else CoverMode.OFF
                                DeskController.setCoverMode(ctx, coverMode)
                            }
                        )
                        ToggleRow(
                            title = "Bật song song 3 màn hình (Chính + Phụ + DeX)",
                            subtitle = if (state.threeScreenActive)
                                "Đang kích hoạt đồng thời cả 3 màn hình (CONCURRENT_INNER_DEFAULT)"
                            else
                                "Giữ sáng cả màn trong & màn phụ cùng lúc với màn hình ngoài DeX",
                            checked = state.threeScreenEnabled,
                            enabled = !state.coverBusy,
                            onCheckedChange = { enabled ->
                                DeskController.setThreeScreenMode(ctx, enabled)
                            }
                        )
                        OutlinedButton(
                            enabled = state.coverOn && !state.coverBusy,
                            onClick = { DeskController.openCoverLauncher(ctx) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Mở Launcher trên Màn hình phụ ngay", fontSize = 13.sp)
                        }
                    }
                }
            }
            if (page == Page.Settings) {
                // Behavior Settings
                SupportTicketCard()
                Card(
                    colors = CardDefaults.cardColors(containerColor = Panel),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Tùy chọn", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color.White)
                        if (Reports.available) {
                            ReportingToggle(refreshKey = reportStateTick)
                        }

                        ToggleRow(
                            title = "Bàn phím ngoài cho DeX",
                            subtitle = "Chuyển bàn phím USB/Bluetooth sang DeX và bật phím tắt cửa sổ. Trả về điện thoại khi khóa máy hoặc dừng DeX.",
                            checked = routeKeyboard,
                            onCheckedChange = {
                                routeKeyboard = it
                                prefs.routeKeyboard = it
                                DeskController.configureKeyboard(ctx)
                            }
                        )
                        ToggleRow(
                            title = "Tự động bật khi cắm HDMI / USB-C",
                            subtitle = "Tự mở Samsung DeX ngay khi phát hiện màn hình ngoài",
                            checked = autoStart,
                            onCheckedChange = {
                                autoStart = it
                                prefs.autoStart = it
                                if (!state.running && !state.accessibilityReady) {
                                    if (prefs.keepService && state.overlayAllowed) DeskOverlayService.launch(ctx, manual = false)
                                    else ctx.stopService(Intent(ctx, DeskOverlayService::class.java))
                                }
                            }
                        )

                        ToggleRow(
                            title = "Ép chế độ cửa sổ Freeform cho mọi app",
                            subtitle = "Mở khóa freeform, non-resizable & desktop mode cho toàn bộ ứng dụng",
                            checked = forceDesktop,
                            onCheckedChange = { forceDesktop = it; prefs.forceDesktop = it }
                        )

                        ToggleRow(
                            title = "Chế độ Desktop Native (ẩn nền Samsung cũ)",
                            subtitle = "Tắt SecondaryLauncher & Taskbar cũ của Samsung, chạy DesktopHomeActivity riêng cho Windows 11 / macOS (áp dụng khi khởi chạy DeX)",
                            checked = nativeDesktopShell,
                            onCheckedChange = { nativeDesktopShell = it; prefs.nativeDesktopShell = it }
                        )

                        ToggleRow(
                            title = "Thanh tiêu đề cửa sổ Windows / macOS",
                            subtitle = "Hiển thị thanh kéo & nút Thu nhỏ / Phóng to / Đóng theo giao diện đã chọn (tắt nếu muốn dùng thanh gốc One UI)",
                            checked = showWindowCaption,
                            onCheckedChange = {
                                showWindowCaption = it
                                DeskController.setShowWindowCaptionOverlay(ctx, it)
                            }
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
            }
            Spacer(Modifier.height(6.dp))
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)
            .clip(RoundedCornerShape(20.dp)).background(Panel).padding(4.dp)) {
            AuraTab(Icons.Outlined.Home, "Tổng quan", page == Page.Home) { page = Page.Home }
            AuraTab(Icons.Outlined.Apps, "Ứng dụng", false, state.shizukuAllowed, onOpenMultiScreenApps)
            AuraTab(Icons.Outlined.Tune, "Cài đặt", page != Page.Home) { page = Page.Settings }
        }
    }
    if (showReportDisclosure && Reports.available) {
        ReportDisclosureDialog(
            onResolved = {
                showReportDisclosure = Reports.needsDisclosure
                reportStateTick++
            }
        )
    }
}

private enum class Page(val title: String) {
    Home("FlipDeX"), Settings("Cài đặt"), Display("Màn hình"), Style("Giao diện")
}

@Composable
private fun WorkspaceRow(icon: ImageVector, title: String, detail: String,
    enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().alpha(if (enabled) 1f else .55f)
        .clickable(enabled = enabled, onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.background(KeySurface, RoundedCornerShape(14.dp)).padding(10.dp), tint = Lavender)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(detail, color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = Muted)
    }
}

@Composable
private fun TouchpadCard(
    sensitivity: Float,
    osPreset: DesktopOsPreset,
    naturalScroll: Boolean,
    onExpand: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Panel),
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
                    "Mở Deck ↗",
                    color = Lavender,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { onExpand() }.padding(4.dp)
                )
            }
            LaptopTouchpadSurface(
                sensitivity = sensitivity,
                compact = true,
                osPreset = osPreset,
                naturalScroll = naturalScroll,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
            )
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
                .background(if (active) Color(0xFF22C55E) else Muted)
        )
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun CoverPowerRow(state: DeskState, onChange: (Boolean) -> Unit) {
    ToggleRow(
        title = "Màn hình Cover",
        subtitle = when {
            state.virtualDisplayId < 0 -> "Khởi động DeX để điều khiển màn hình phụ"
            !state.shizukuAllowed -> "Cần kết nối Shizuku"
            !state.coverAvailable -> "Mở điện thoại để điều khiển màn hình phụ"
            state.coverBusy -> "Đang chuyển trạng thái…"
            state.coverError != null -> state.coverError
            state.coverOn -> "Đang bật · Tắt riêng màn hình phụ trong phiên DeX"
            else -> "Đang tắt · Màn hình chính và DeX vẫn hoạt động"
        },
        checked = state.coverOn,
        enabled = state.virtualDisplayId >= 0 && state.shizukuAllowed && state.coverAvailable && !state.coverBusy,
        onCheckedChange = onChange
    )
}

@Composable
private fun ReportDisclosureDialog(onResolved: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var pendingCount by remember { mutableIntStateOf(0) }
    val host = remember { runCatching { java.net.URI(BuildConfig.REPORT_URL).host }.getOrNull().orEmpty() }
    LaunchedEffect(Unit) {
        pendingCount = withContext(Dispatchers.IO) { Reports.pendingCount() }
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        containerColor = Panel,
        titleContentColor = Color.White,
        textContentColor = Muted,
        title = {
            Text(
                "Thông báo gửi báo cáo chẩn đoán",
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Bản FlipDeX ${BuildConfig.VERSION_NAME} được cấu hình sẵn tính năng tự động gửi báo cáo lỗi và chẩn đoán màn hình tới $host. Ứng dụng chưa gửi bất kỳ chẩn đoán mới nào cho tới khi bạn chọn bên dưới.",
                    color = Color.White,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
                Text(
                    "Dữ liệu thực tế gửi đi: loại lỗi, dấu vết hàm nội bộ dev.flipdex.*, phiên bản ứng dụng và Android, mẫu máy, cấu hình FlipDeX, thông số màn hình và diễn biến kết nối màn hình trong tối đa 10 phút gần nhất (kể cả khi DeX không bị văng). Không gửi nội dung màn hình, phím gõ hay Logcat tùy ý.",
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Text(
                    "Lưu trữ trên máy: giữ tối đa 20 báo cáo ngoại tuyến chờ có mạng, tự xóa khỏi máy ngay sau khi gửi xong. Nếu bạn tắt, toàn bộ báo cáo chưa gửi sẽ bị xóa ngay lập tức. Bạn có thể thay đổi bất cứ lúc nào trong Cài đặt.",
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                if (pendingCount > 0) {
                    Text(
                        "Hiện có $pendingCount báo cáo ngoại tuyến đang chờ trên máy từ trước.",
                        color = Lavender,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !saving,
                onClick = {
                    saving = true
                    scope.launch {
                        val saved = withContext(Dispatchers.IO) { Reports.acknowledgeDisclosure(true) }
                        saving = false
                        if (saved) {
                            onResolved()
                        } else {
                            android.widget.Toast.makeText(
                                context,
                                "Không thể lưu tùy chọn báo cáo lỗi",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            ) {
                Text("Tiếp tục bật")
            }
        },
        dismissButton = {
            OutlinedButton(
                enabled = !saving,
                onClick = {
                    saving = true
                    scope.launch {
                        val saved = withContext(Dispatchers.IO) { Reports.acknowledgeDisclosure(false) }
                        saving = false
                        if (saved) {
                            onResolved()
                        } else {
                            android.widget.Toast.makeText(
                                context,
                                "Không thể lưu tùy chọn báo cáo lỗi",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            ) {
                Text("Tắt báo cáo")
            }
        }
    )
}

@Composable
private fun ReportingToggle(refreshKey: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reporting by remember { mutableStateOf(Reports.enabled) }
    var needsDisclosure by remember { mutableStateOf(Reports.needsDisclosure) }
    var pendingCount by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    val host = remember { runCatching { java.net.URI(BuildConfig.REPORT_URL).host }.getOrNull().orEmpty() }
    LaunchedEffect(refreshKey) {
        reporting = Reports.enabled
        needsDisclosure = Reports.needsDisclosure
        pendingCount = withContext(Dispatchers.IO) { Reports.pendingCount() }
    }
    val statusText = when {
        needsDisclosure -> "Trạng thái chẩn đoán: Tạm dừng chờ xác nhận thông báo (chưa gửi)."
        reporting -> "Trạng thái chẩn đoán: Đang bật · Tự động gửi tới $host."
        else -> "Trạng thái chẩn đoán: Đã tắt · Không thu thập hoặc gửi báo cáo."
    }
    val pendingText = when {
        pendingCount > 0 && needsDisclosure -> "Hàng đợi ngoại tuyến: $pendingCount báo cáo đang giữ trên máy (chưa gửi cho đến khi xác nhận)."
        pendingCount > 0 -> "Hàng đợi ngoại tuyến: $pendingCount báo cáo chưa gửi (tối đa 20, tự gửi khi có mạng)."
        else -> "Hàng đợi ngoại tuyến: 0 báo cáo chưa gửi."
    }
    ToggleRow(
        title = "Tự động gửi báo cáo lỗi",
        subtitle = "Gửi loại lỗi, dấu vết hàm dev.flipdex.*, cấu hình FlipDeX, mẫu máy, phiên bản Android, thông số và diễn biến kết nối màn hình (tối đa 10 phút gần nhất) tới $host kể cả khi DeX không bị văng. Không gửi nội dung màn hình, phím gõ hay Logcat tùy ý. Lưu ngoại tuyến tối đa 20 báo cáo trên máy, tự xóa sau khi gửi xong; tắt sẽ xóa ngay báo cáo chưa gửi.",
        checked = reporting,
        enabled = !saving,
        onCheckedChange = { value ->
            saving = true
            scope.launch {
                val saved = withContext(Dispatchers.IO) { Reports.setEnabled(value) }
                reporting = Reports.enabled
                needsDisclosure = Reports.needsDisclosure
                pendingCount = withContext(Dispatchers.IO) { Reports.pendingCount() }
                saving = false
                if (!saved) {
                    android.widget.Toast.makeText(context, "Không thể lưu tùy chọn báo cáo lỗi", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    )
    Text(statusText, color = Color.White, fontSize = 12.sp)
    Text(pendingText, color = Muted, fontSize = 12.sp)
    if (reporting && !needsDisclosure) {
        var result by remember { mutableStateOf("") }
        OutlinedButton(enabled = !saving, onClick = {
            saving = true
            scope.launch {
                val code = withContext(Dispatchers.IO) { Reports.manual() }
                pendingCount = withContext(Dispatchers.IO) { Reports.pendingCount() }
                result = if (code != null) "Đã xếp hàng gửi. Mã báo cáo $code" else "Không thể lưu báo cáo"
                saving = false
            }
        }) { Text("Gửi chẩn đoán màn hình") }
        if (result.isNotEmpty()) Text(result, color = Color.White, fontSize = 13.sp)
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = Muted, fontSize = 12.sp)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}
