package dev.flipdex.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val Lavender = Color(0xFFB7AFFF)
internal val Ink = Color(0xFF201951)
internal val Panel = Color(0xFF191C2D)
internal val KeySurface = Color(0xFF292D45)
internal val Muted = Color(0xFFADB3CF)
internal val AuraColors = darkColorScheme(
    primary = Lavender, onPrimary = Ink, secondary = Lavender,
    background = Color(0xFF0C0E19), surface = Panel,
    surfaceVariant = KeySurface, onSurfaceVariant = Muted,
    outline = Color(0xFF464B68)
)

@Composable
internal fun RowScope.AuraTab(
    icon: ImageVector, label: String, selected: Boolean,
    enabled: Boolean = true, onClick: () -> Unit
) {
    val tint = if (selected) Ink else if (enabled) Muted else Muted.copy(alpha = .5f)
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
            .background(if (selected) Lavender else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick).padding(vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(21.dp))
        Text(label, fontSize = 12.sp, lineHeight = 17.sp, color = tint, fontWeight = FontWeight.Medium)
    }
}
