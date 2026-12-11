package dev.flipdex.ui

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import dev.flipdex.COVER_DISPLAY_ID
import dev.flipdex.desk.DeskController
import dev.flipdex.desk.DeskPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot

private data class CoverAppItem(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
)

/**
 * Full-featured Cover Screen Launcher for Galaxy Z Flip 5 (748x720 displayId=1):
 * - Tab 0: All installed apps (tap to launch on Cover Screen or send to DeX)
 * - Tab 1: Mini Laptop Touchpad for controlling External DeX even while folded
 * - Tab 2: Quick DeX & 3-Screen controls
 */
class CoverLauncherActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF4DA3FF),
                    background = Color(0xFF0A0D12),
                    surface = Color(0xFF151B26),
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    CoverLauncherScreen()
                }
            }
        }
    }
}

@Composable
private fun CoverLauncherScreen() {
    val ctx = LocalContext.current
    val state by DeskController.state.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var launchToDex by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<CoverAppItem>>(emptyList()) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(intent, 0)
                .distinctBy { it.activityInfo.packageName }
                .filter { it.activityInfo.packageName != ctx.packageName }
                .map { ri ->
                    val pkg = ri.activityInfo.packageName
                    val lbl = ri.loadLabel(pm).toString()
                    val bmp = runCatching { ri.loadIcon(pm).toBitmap(80, 80).asImageBitmap() }.getOrNull()
                    CoverAppItem(pkg, lbl, bmp)
                }
                .sortedBy { it.label.lowercase() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Compact Top Tab Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CoverTab("⊞ Apps", selected = tab == 0, modifier = Modifier.weight(1f)) { tab = 0 }
            CoverTab("🖱 Touchpad", selected = tab == 1, modifier = Modifier.weight(1f)) { tab = 1 }
            CoverTab("⚙ DeX", selected = tab == 2, modifier = Modifier.weight(1f)) { tab = 2 }
        }

        when (tab) {
            0 -> {
                // Search + Target toggle (Cover vs DeX)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text("Tìm app (${apps.size})...", fontSize = 11.sp, color = Color(0xFF8B95A8)) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF4DA3FF),
                            unfocusedBorderColor = Color(0xFF2B3548),
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).height(46.dp)
                    )
                    if (state.virtualDisplayId >= 0) {
                        Box(
                            modifier = Modifier
                                .height(46.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (launchToDex) Color(0xFF28559A) else Color(0xFF245746))
                                .clickable { launchToDex = !launchToDex }
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (launchToDex) "→ DeX" else "→ Phụ",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                val filtered = remember(apps, query) {
                    if (query.isBlank()) apps
                    else apps.filter {
                        it.label.contains(query, ignoreCase = true) ||
                            it.packageName.contains(query, ignoreCase = true)
                    }
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    contentPadding = PaddingValues(bottom = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(filtered, key = { it.packageName }) { app ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    if (launchToDex && state.virtualDisplayId >= 0) {
                                        DeskController.launchAppOnDisplay(ctx, app.packageName, state.virtualDisplayId, freeform = true)
                                    } else {
                                        DeskController.launchAppOnDisplay(ctx, app.packageName, COVER_DISPLAY_ID, freeform = false)
                                    }
                                }
                                .padding(4.dp)
                        ) {
                            if (app.icon != null) {
                                Image(bitmap = app.icon, contentDescription = app.label, modifier = Modifier.size(38.dp))
                            } else {
                                Box(Modifier.size(38.dp).background(Color(0x33FFFFFF), RoundedCornerShape(10.dp)))
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = app.label,
                                color = Color.White,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }

            1 -> {
                LaptopTouchpadSurface(
                    sensitivity = DeskPrefs(ctx).touchpadSensitivity,
                    compact = true,
                    modifier = Modifier.fillMaxSize()
                )
            }

            2 -> {
                Column(
                    modifier = Modifier.fillMaxSize().padding(4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = state.statusMessage,
                        color = Color(0xFFB7C2D4),
                        fontSize = 12.sp,
                        maxLines = 2
                    )
                    Button(
                        onClick = {
                            if (state.running) DeskController.stop() else DeskController.start()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (state.running) Color(0xFFE05252) else Color(0xFF3A8BFF)
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(42.dp)
                    ) {
                        Text(
                            if (state.running) "Tắt Samsung DeX" else "Bật Samsung DeX",
                            fontSize = 13.sp,
                            color = Color.White
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = {
                                val next = !DeskPrefs(ctx).threeScreenMode
                                DeskController.setThreeScreenMode(ctx, next)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (state.threeScreenActive) Color(0xFF245746) else Color(0xFF232C3D)
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).height(40.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text(
                                if (state.threeScreenActive) "3 Màn: BẬT" else "3 Màn: TẮT",
                                fontSize = 12.sp,
                                color = Color.White
                            )
                        }
                        OutlinedButton(
                            onClick = { DeskController.openAppDrawer() },
                            enabled = state.running,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).height(40.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("App DeX", fontSize = 12.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = { DeskController.openRecents() },
                            enabled = state.running,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).height(38.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("Đa nhiệm DeX", fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                DeskController.sendKeyEvent(KeyEvent.KEYCODE_BACK)
                            },
                            enabled = state.running,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).height(38.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("◀ Back DeX", fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverMiniTouchpad() {
    var leftDown by remember { mutableStateOf(false) }
    var rightDown by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF151B26))
            .border(1.dp, Color(0xFF2B3548), RoundedCornerShape(14.dp))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .pointerInput(Unit) {
                    var lastTap = 0L
                    awaitPointerEventScope {
                        while (true) {
                            val first = awaitPointerEvent()
                            val down = first.changes.filter { it.pressed }
                            if (down.isEmpty()) continue
                            val start = SystemClock.uptimeMillis()
                            var maxF = down.size
                            var move = 0f
                            var scroll = 0f
                            var px = down.map { it.position.x }.average().toFloat()
                            var py = down.map { it.position.y }.average().toFloat()
                            while (true) {
                                val ev = awaitPointerEvent()
                                val p = ev.changes.filter { it.pressed }
                                if (p.size > maxF) maxF = p.size
                                if (p.isEmpty()) {
                                    if (move < 18f && SystemClock.uptimeMillis() - start < 260L) {
                                        if (maxF >= 2) {
                                            DeskController.touchpadClick(MotionEvent.BUTTON_SECONDARY, false)
                                        } else {
                                            val now = SystemClock.uptimeMillis()
                                            if (now - lastTap < 260L) {
                                                DeskController.touchpadClick(MotionEvent.BUTTON_PRIMARY, true)
                                                lastTap = 0L
                                            } else {
                                                DeskController.touchpadClick(MotionEvent.BUTTON_PRIMARY, false)
                                                lastTap = now
                                            }
                                        }
                                    }
                                    break
                                }
                                val cx = p.map { it.position.x }.average().toFloat()
                                val cy = p.map { it.position.y }.average().toFloat()
                                val dx = cx - px; val dy = cy - py
                                px = cx; py = cy
                                if (p.size == 1 && maxF == 1) {
                                    val d = hypot(dx, dy)
                                    move += d
                                    DeskController.touchpadMove(dx * 2.2f, dy * 2.2f)
                                } else if (p.size >= 2) {
                                    move += abs(dx) + abs(dy)
                                    scroll += dy
                                    if (abs(scroll) >= 20f) {
                                        DeskController.touchpadScroll((-scroll / 20f).coerceIn(-3f, 3f))
                                        scroll = 0f
                                    }
                                }
                                ev.changes.forEach { it.consume() }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Text("Vuốt di chuột • Chạm/Đúp • 2 ngón Phải/Cuộn", color = Color(0xFF5A667E), fontSize = 10.sp)
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF263042)))

        Row(Modifier.fillMaxWidth().height(42.dp)) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (leftDown) Color(0xFF25344E) else Color(0xFF111620))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitFirstDown(requireUnconsumed = false)
                                leftDown = true
                                DeskController.touchpadButton(MotionEvent.BUTTON_PRIMARY, true)
                                waitForUpOrCancellation()
                                DeskController.touchpadButton(MotionEvent.BUTTON_PRIMARY, false)
                                leftDown = false
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) { Text("Trái", color = Color(0xFF8B95A8), fontSize = 11.sp) }

            Box(Modifier.width(1.dp).fillMaxHeight().background(Color(0xFF263042)))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (rightDown) Color(0xFF25344E) else Color(0xFF111620))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitFirstDown(requireUnconsumed = false)
                                rightDown = true
                                DeskController.touchpadButton(MotionEvent.BUTTON_SECONDARY, true)
                                waitForUpOrCancellation()
                                DeskController.touchpadButton(MotionEvent.BUTTON_SECONDARY, false)
                                rightDown = false
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) { Text("Phải", color = Color(0xFF8B95A8), fontSize = 11.sp) }
        }
    }
}

@Composable
private fun CoverTab(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color(0xFF28559A) else Color(0xFF1A2130))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}
