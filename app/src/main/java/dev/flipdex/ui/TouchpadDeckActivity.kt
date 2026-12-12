package dev.flipdex.ui

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.AlignHorizontalLeft
import androidx.compose.material.icons.automirrored.outlined.AlignHorizontalRight
import androidx.compose.material.icons.automirrored.outlined.ViewQuilt
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flipdex.desk.DeskController
import dev.flipdex.desk.DeskPrefs
import dev.flipdex.desktop.core.KeyChord
import dev.flipdex.desktop.core.ShellPanel
import dev.flipdex.desktop.core.ShortcutRouter
import dev.flipdex.desktop.core.SnapLayout

class TouchpadDeckActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = DeskPrefs(this)
        setContent {
            MaterialTheme(colorScheme = AuraColors) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LaptopTouchpadScreen(prefs = prefs, onClose = { finish() })
                }
            }
        }
    }
}

@Composable
private fun LaptopTouchpadScreen(prefs: DeskPrefs, onClose: () -> Unit) {
    val shellState by DeskController.shellState.collectAsState()
    var sensitivity by remember { mutableFloatStateOf(prefs.touchpadSensitivity) }
    val naturalScroll = remember { prefs.naturalScroll }
    var fullScreenPad by rememberSaveable { mutableStateOf(false) }
    var isTouchingPad by remember { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(DeckMode.Shortcuts) }
    var showTextBar by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var textInput by rememberSaveable { mutableStateOf("") }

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
        val totalMeta = currentMeta() or extraMeta
        val chord = KeyChord(
            keyCode = keyCode,
            isDown = true,
            ctrl = (totalMeta and KeyEvent.META_CTRL_ON) != 0,
            alt = (totalMeta and KeyEvent.META_ALT_ON) != 0,
            shift = (totalMeta and KeyEvent.META_SHIFT_ON) != 0,
            meta = (totalMeta and KeyEvent.META_META_ON) != 0,
        )
        val routed = ShortcutRouter.route(
            chord = chord,
            preset = shellState.osPreset,
            switcherActive = shellState.activePanel == ShellPanel.ALT_TAB_HUD,
        )
        if (routed != null) {
            DeskController.executeShortcutCommand(routed)
            if (routed is dev.flipdex.desktop.core.ShortcutCommand.CycleSwitcher) {
                DeskController.commitAltTab()
            }
        } else {
            DeskController.sendKeyEvent(keyCode, totalMeta)
        }
        ctrlOn = false
        altOn = false
        shiftOn = false
        metaOn = false
    }

    if (fullScreenPad) {
        FullscreenTouchpad(sensitivity, naturalScroll, shellState.osPreset, compact = false) {
            fullScreenPad = false
        }
        return
    }
    BackHandler(showTextBar || showSettings) {
        showTextBar = false
        showSettings = false
    }
    BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding().imePadding()
        .padding(horizontal = 12.dp, vertical = 6.dp)) {
        val availableHeight = maxHeight
        val short = availableHeight < 560.dp
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose, enabled = !isTouchingPad) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Trở về")
                }
                Text("Deck", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton({ showTextBar = !showTextBar; showSettings = false }, enabled = !isTouchingPad) {
                    Icon(Icons.Outlined.Translate, "Gõ tiếng Việt", tint = if (showTextBar) Lavender else Muted)
                }
                IconButton({ showSettings = !showSettings; showTextBar = false }, enabled = !isTouchingPad) {
                    Icon(Icons.Outlined.Tune, "Tốc độ chuột", tint = if (showSettings) Lavender else Muted)
                }
                IconButton({
                    fullScreenPad = true
                    showTextBar = false
                    showSettings = false
                }, enabled = !isTouchingPad) {
                    Icon(Icons.Outlined.Fullscreen, "Toàn màn hình")
                }
            }
            if (showSettings) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Panel)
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
                            focusedBorderColor = Lavender,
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

            if (!showTextBar && mode == DeckMode.Shortcuts) {
                val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                val keys = listOf(
                    Action(Icons.Outlined.Search, "Tìm kiếm") { DeskController.openSearchOrStart() },
                    Action(Icons.Outlined.Dashboard, "Đa nhiệm") { DeskController.openOverview() },
                    Action(Icons.Outlined.Monitor, "Desktop") { DeskController.toggleShowDesktop() },
                    Action(Icons.AutoMirrored.Outlined.AlignHorizontalLeft, "Nửa trái") { DeskController.snapFocused(SnapLayout.LEFT) },
                    Action(Icons.Outlined.CropFree, "Phóng to") { DeskController.snapFocused(SnapLayout.MAXIMIZE) },
                    Action(Icons.AutoMirrored.Outlined.AlignHorizontalRight, "Nửa phải") { DeskController.snapFocused(SnapLayout.RIGHT) },
                    Action(Icons.Outlined.ContentCopy, "Sao chép") { sendDeckKey(KeyEvent.KEYCODE_C, ctrl) },
                    Action(Icons.Outlined.ContentPaste, "Dán") { sendDeckKey(KeyEvent.KEYCODE_V, ctrl) },
                    Action(Icons.AutoMirrored.Outlined.Undo, "Hoàn tác") { sendDeckKey(KeyEvent.KEYCODE_Z, ctrl) }
                )
                if (short) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        keys.forEachIndexed { i, key -> Tile(key, Modifier.width(98.dp), i == 0, !isTouchingPad) }
                    }
                } else {
                    keys.chunked(3).forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            line.forEach { key ->
                                Tile(key, Modifier.weight(1f).heightIn(min = if (availableHeight < 700.dp) 64.dp else 84.dp),
                                    key == keys.first(), !isTouchingPad)
                            }
                        }
                    }
                }
            }
            if (!showTextBar && mode == DeckMode.Pad) {
                OutlinedButton(onClick = { DeskController.togglePanel(ShellPanel.SNAP_LAYOUTS) },
                    enabled = !isTouchingPad, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.AutoMirrored.Outlined.ViewQuilt, null)
                    Text("Chia cửa sổ", Modifier.padding(start = 8.dp))
                }
            }
            // Laptop Clickpad Surface (1/2/3/4-finger Precision gestures + inertia)
            LaptopTouchpadSurface(
                sensitivity = sensitivity,
                compact = false,
                osPreset = shellState.osPreset,
                naturalScroll = naturalScroll,
                showClickpadButtons = mode != DeckMode.Keyboard && !short,
                allowTextInput = showTextBar,
                onPointerActiveChange = { isTouchingPad = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )

            // Optional collapsible Deck Keyboard Panel
            if (mode == DeckMode.Keyboard && !showTextBar) {
                Column(Modifier.heightIn(max = (availableHeight - (if (showSettings) 215.dp else 165.dp)).coerceAtLeast(80.dp)).verticalScroll(rememberScrollState())) {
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
            if (!showTextBar) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Panel).padding(4.dp)) {
                    AuraTab(Icons.Outlined.TouchApp, "Touchpad", mode == DeckMode.Pad, !isTouchingPad) { mode = DeckMode.Pad }
                    AuraTab(Icons.Outlined.Keyboard, "Bàn phím", mode == DeckMode.Keyboard, !isTouchingPad) { mode = DeckMode.Keyboard }
                    AuraTab(Icons.Outlined.GridView, "Phím tắt", mode == DeckMode.Shortcuts, !isTouchingPad) { mode = DeckMode.Shortcuts }
                }
            }
        }
    }
}

private enum class DeckMode { Pad, Keyboard, Shortcuts }

private class Action(val icon: ImageVector, val label: String, val run: () -> Unit)

@Composable
private fun Tile(action: Action, modifier: Modifier, primary: Boolean, enabled: Boolean) {
    Column(
        modifier.clip(RoundedCornerShape(15.dp)).background(if (primary) Lavender else Panel)
            .clickable(enabled = enabled, onClick = action.run).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)
    ) {
        Icon(action.icon, null, tint = if (primary) Ink else Lavender)
        Text(action.label, color = if (primary) Ink else Color.White,
            fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold)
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
            .background(Panel)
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
            .height(39.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) Lavender else KeySurface)
            .clickable { onClick() }
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (active) Ink else Color.White,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}
