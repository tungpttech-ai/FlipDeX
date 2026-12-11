package dev.flipdex.ui

import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flipdex.desk.DeskController
import dev.flipdex.desk.DeskPrefs
import kotlin.math.abs
import kotlin.math.hypot

class TouchpadDeckActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = DeskPrefs(this)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF4DA3FF),
                    background = Color(0xFF0A0D12),
                    surface = Color(0xFF141923),
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LaptopTouchpadScreen(prefs = prefs, onClose = { finish() })
                }
            }
        }
    }
}

@Composable
private fun LaptopTouchpadScreen(prefs: DeskPrefs, onClose: () -> Unit) {
    var sensitivity by remember { mutableFloatStateOf(prefs.touchpadSensitivity) }
    var showKeyboard by remember { mutableStateOf(false) }
    var showTextBar by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var textInput by remember { mutableStateOf("") }

    var activePoints by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var isTapDragging by remember { mutableStateOf(false) }
    var leftPressed by remember { mutableStateOf(false) }
    var rightPressed by remember { mutableStateOf(false) }
    var gestureHint by remember { mutableStateOf("Touchpad Laptop • 1 ngón di/chạm • 2 ngón phải/cuộn • 3 ngón đa nhiệm") }

    // Sticky PC modifiers for Deck keyboard
    var ctrlOn by remember { mutableStateOf(false) }
    var altOn by remember { mutableStateOf(false) }
    var shiftOn by remember { mutableStateOf(false) }
    var metaOn by remember { mutableStateOf(false) }

    fun currentMeta(): Int {
        var m = 0
        if (ctrlOn) m = m or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        if (altOn) m = m or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        if (shiftOn) m = m or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        if (metaOn) m = m or KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
        return m
    }

    fun sendDeckKey(keyCode: Int, extraMeta: Int = 0) {
        DeskController.sendKeyEvent(keyCode, currentMeta() or extraMeta)
        ctrlOn = false
        altOn = false
        shiftOn = false
        metaOn = false
    }

    DisposableEffect(Unit) {
        onDispose {
            if (isTapDragging || leftPressed) {
                DeskController.touchpadButton(MotionEvent.BUTTON_PRIMARY, false)
            }
            if (rightPressed) {
                DeskController.touchpadButton(MotionEvent.BUTTON_SECONDARY, false)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Slim top toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MiniChip("✕", Color(0xFF4A2024)) { onClose() }
            MiniChip("◀ Back") { DeskController.sendKeyEvent(KeyEvent.KEYCODE_BACK) }
            MiniChip("● Home") { DeskController.sendKeyEvent(KeyEvent.KEYCODE_HOME) }
            MiniChip("▢ Đa nhiệm") { DeskController.openRecents() }
            MiniChip("⊞ Apps") { DeskController.openAppDrawer() }
            MiniChip(
                label = if (showKeyboard) "⌨ Ẩn Deck" else "⌨ Phím Deck",
                bg = if (showKeyboard) Color(0xFF28559A) else Color(0xFF1C2331)
            ) { showKeyboard = !showKeyboard }
            MiniChip(
                label = "Aa Gõ TV",
                bg = if (showTextBar) Color(0xFF28559A) else Color(0xFF1C2331)
            ) { showTextBar = !showTextBar }
            MiniChip(
                label = "⚙ ${String.format("%.1f", sensitivity)}×",
                bg = if (showSettings) Color(0xFF28559A) else Color(0xFF1C2331)
            ) { showSettings = !showSettings }
        }

        if (showSettings) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF141923))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Tốc độ chuột ${String.format("%.1f", sensitivity)}×", color = Color(0xFFA0AEC0), fontSize = 12.sp)
                Spacer(Modifier.width(10.dp))
                Slider(
                    value = sensitivity,
                    onValueChange = { sensitivity = it; prefs.touchpadSensitivity = it },
                    valueRange = 0.8f..3.5f,
                    modifier = Modifier.weight(1f).height(28.dp)
                )
            }
        }

        if (showTextBar) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = textInput,
                    onValueChange = { textInput = it },
                    singleLine = true,
                    placeholder = { Text("Nhập tiếng Việt / văn bản gửi sang DeX...", fontSize = 13.sp, color = Color(0xFF8B95A8)) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF4DA3FF),
                        unfocusedBorderColor = Color(0xFF2C364A),
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        if (textInput.isNotEmpty()) {
                            DeskController.sendText(textInput)
                            textInput = ""
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Text("Gửi", fontSize = 13.sp)
                }
            }
        }

        // Laptop Clickpad Surface (1/2/3/4-finger Precision gestures + integrated clickpad buttons)
        LaptopTouchpadSurface(
            sensitivity = sensitivity,
            compact = false,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )

        // Optional collapsible Deck Keyboard Panel
        if (showKeyboard) {
            DeckKeyboardPanel(
                ctrlOn = ctrlOn,
                altOn = altOn,
                shiftOn = shiftOn,
                metaOn = metaOn,
                onToggleCtrl = { ctrlOn = !ctrlOn },
                onToggleAlt = { altOn = !altOn },
                onToggleShift = { shiftOn = !shiftOn },
                onToggleMeta = { metaOn = !metaOn },
                onKey = { code, extra -> sendDeckKey(code, extra) }
            )
        }
    }
}

@Composable
private fun DeckKeyboardPanel(
    ctrlOn: Boolean,
    altOn: Boolean,
    shiftOn: Boolean,
    metaOn: Boolean,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onToggleShift: () -> Unit,
    onToggleMeta: () -> Unit,
    onKey: (Int, Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF141923))
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            DeckKey("Esc", onClick = { onKey(KeyEvent.KEYCODE_ESCAPE, 0) })
            DeckKey("Tab", onClick = { onKey(KeyEvent.KEYCODE_TAB, 0) })
            DeckKey("Ctrl", active = ctrlOn, onClick = onToggleCtrl)
            DeckKey("Alt", active = altOn, onClick = onToggleAlt)
            DeckKey("Win", active = metaOn, onClick = onToggleMeta)
            DeckKey("Alt+Tab", onClick = { onKey(KeyEvent.KEYCODE_TAB, KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON) })
            DeckKey("Ctrl+C", onClick = { onKey(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON) })
            DeckKey("Ctrl+V", onClick = { onKey(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON) })
            DeckKey("Ctrl+Z", onClick = { onKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON) })
            DeckKey("Del", onClick = { onKey(KeyEvent.KEYCODE_FORWARD_DEL, 0) })
            DeckKey("←", onClick = { onKey(KeyEvent.KEYCODE_DPAD_LEFT, 0) })
            DeckKey("↑", onClick = { onKey(KeyEvent.KEYCODE_DPAD_UP, 0) })
            DeckKey("↓", onClick = { onKey(KeyEvent.KEYCODE_DPAD_DOWN, 0) })
            DeckKey("→", onClick = { onKey(KeyEvent.KEYCODE_DPAD_RIGHT, 0) })
        }

        KeyRow(
            keys = listOf(
                "1" to KeyEvent.KEYCODE_1, "2" to KeyEvent.KEYCODE_2, "3" to KeyEvent.KEYCODE_3,
                "4" to KeyEvent.KEYCODE_4, "5" to KeyEvent.KEYCODE_5, "6" to KeyEvent.KEYCODE_6,
                "7" to KeyEvent.KEYCODE_7, "8" to KeyEvent.KEYCODE_8, "9" to KeyEvent.KEYCODE_9,
                "0" to KeyEvent.KEYCODE_0
            ),
            onKey = { onKey(it, 0) }
        )

        KeyRow(
            keys = listOf(
                "Q" to KeyEvent.KEYCODE_Q, "W" to KeyEvent.KEYCODE_W, "E" to KeyEvent.KEYCODE_E,
                "R" to KeyEvent.KEYCODE_R, "T" to KeyEvent.KEYCODE_T, "Y" to KeyEvent.KEYCODE_Y,
                "U" to KeyEvent.KEYCODE_U, "I" to KeyEvent.KEYCODE_I, "O" to KeyEvent.KEYCODE_O,
                "P" to KeyEvent.KEYCODE_P
            ),
            onKey = { onKey(it, 0) }
        )

        KeyRow(
            keys = listOf(
                "A" to KeyEvent.KEYCODE_A, "S" to KeyEvent.KEYCODE_S, "D" to KeyEvent.KEYCODE_D,
                "F" to KeyEvent.KEYCODE_F, "G" to KeyEvent.KEYCODE_G, "H" to KeyEvent.KEYCODE_H,
                "J" to KeyEvent.KEYCODE_J, "K" to KeyEvent.KEYCODE_K, "L" to KeyEvent.KEYCODE_L
            ),
            onKey = { onKey(it, 0) }
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DeckKey("⇧", active = shiftOn, modifier = Modifier.weight(1.4f), onClick = onToggleShift)
            listOf(
                "Z" to KeyEvent.KEYCODE_Z, "X" to KeyEvent.KEYCODE_X, "C" to KeyEvent.KEYCODE_C,
                "V" to KeyEvent.KEYCODE_V, "B" to KeyEvent.KEYCODE_B, "N" to KeyEvent.KEYCODE_N,
                "M" to KeyEvent.KEYCODE_M
            ).forEach { (lbl, code) ->
                DeckKey(lbl, modifier = Modifier.weight(1f), onClick = { onKey(code, 0) })
            }
            DeckKey("⌫", modifier = Modifier.weight(1.4f), onClick = { onKey(KeyEvent.KEYCODE_DEL, 0) })
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DeckKey("/", modifier = Modifier.weight(0.9f), onClick = { onKey(KeyEvent.KEYCODE_SLASH, 0) })
            DeckKey("-", modifier = Modifier.weight(0.9f), onClick = { onKey(KeyEvent.KEYCODE_MINUS, 0) })
            DeckKey("Space", modifier = Modifier.weight(3.8f), onClick = { onKey(KeyEvent.KEYCODE_SPACE, 0) })
            DeckKey(".", modifier = Modifier.weight(0.9f), onClick = { onKey(KeyEvent.KEYCODE_PERIOD, 0) })
            DeckKey("Enter ↵", active = true, modifier = Modifier.weight(1.8f), onClick = { onKey(KeyEvent.KEYCODE_ENTER, 0) })
        }
    }
}

@Composable
private fun KeyRow(keys: List<Pair<String, Int>>, onKey: (Int) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        keys.forEach { (label, code) ->
            DeckKey(label, modifier = Modifier.weight(1f), onClick = { onKey(code) })
        }
    }
}

@Composable
private fun DeckKey(
    label: String,
    active: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(35.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) Color(0xFF3A8BFF) else Color(0xFF222A3A))
            .clickable { onClick() }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun MiniChip(label: String, bg: Color = Color(0xFF1C2331), onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}
