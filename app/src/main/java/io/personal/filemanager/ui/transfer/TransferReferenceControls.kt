package io.personal.filemanager.ui.transfer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// Exact v2 handheld palette in dark mode; respect the system/owner's light theme.
internal val transferPanelFill: Color @Composable get() = if (MaterialTheme.colorScheme.surface.luminance() < .35f) Color(0xFF1A3B43) else MaterialTheme.colorScheme.surfaceContainerLow
internal val transferTileFill: Color @Composable get() = if (MaterialTheme.colorScheme.surface.luminance() < .35f) Color(0xFF22464F) else MaterialTheme.colorScheme.surfaceContainerHigh
internal val transferHairline: Color @Composable get() = if (MaterialTheme.colorScheme.surface.luminance() < .35f) Color(0xFF3B5960) else MaterialTheme.colorScheme.outlineVariant
internal val transferAccent: Color @Composable get() = if (MaterialTheme.colorScheme.surface.luminance() < .35f) Color(0xFFB4D7EB) else MaterialTheme.colorScheme.primaryContainer
internal val transferAccentInk: Color @Composable get() = if (MaterialTheme.colorScheme.surface.luminance() < .35f) Color(0xFF142F36) else MaterialTheme.colorScheme.onPrimaryContainer

@Composable internal fun Modifier.transferPlate(tile: Boolean = false, radius: Int = 20): Modifier {
    val shape = RoundedCornerShape(radius.dp)
    return clip(shape).background(if (tile) transferTileFill else transferPanelFill)
        .border(1.dp, transferHairline, shape)
}

@Composable internal fun TransferMatteAction(
    label: String, icon: ImageVector, modifier: Modifier = Modifier,
    tag: String, available: Boolean = true, primary: Boolean = false, onlyIcon: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(if (primary) 18.dp else 15.dp)
    val color = if (primary) transferAccentInk else MaterialTheme.colorScheme.onSurface
    val narrow = LocalConfiguration.current.screenWidthDp < 365
    Row(modifier.heightIn(min = if (primary) 54.dp else 48.dp)
        .clip(shape).background(if (primary) transferAccent else transferTileFill)
        .border(1.dp, if (primary) transferAccent else transferHairline, shape)
        .testTag(tag).clickable(enabled = available, role = Role.Button, onClick = onClick)
        .padding(horizontal = if (onlyIcon) 0.dp else if (primary) 18.dp else if (narrow) 3.dp else 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (onlyIcon) Arrangement.Center else if (primary) Arrangement.Start else Arrangement.spacedBy(if (narrow) 4.dp else 8.dp, Alignment.CenterHorizontally)) {
        Icon(icon, if (onlyIcon) label else null, Modifier.size(if (primary) 24.dp else if (narrow) 16.dp else 20.dp),
            tint = color.copy(alpha = if (available) 1f else .5f))
        if (primary) Spacer(Modifier.weight(1f))
        if (!onlyIcon) Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = color.copy(alpha = if (available) 1f else .5f),
            style = if (primary) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold)
        if (primary) { Spacer(Modifier.weight(1f)); Spacer(Modifier.width(24.dp)) }
    }
}

@Composable internal fun ReferenceLocalStatus(ready: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        val tint = if (ready) Color(0xFF84D5AE) else MaterialTheme.colorScheme.onSurfaceVariant
        Box(Modifier.size(7.dp).background(tint, CircleShape))
        Text(if (ready) "В сети" else "Нет подключения", color = tint,
            maxLines = 1, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable internal fun RowScope.ReferencePeerLine(name: String, status: String, tint: Color) {
    // Display heuristic only. Never used to join records or infer reachability/trust.
    val glyph = when {
        name.contains("TV", true) -> Icons.Outlined.Tv
        name.contains("Vivo", true) || name.contains("Phone", true) -> Icons.Outlined.Smartphone
        else -> Icons.Outlined.Devices
    }
    Icon(glyph, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    Box(Modifier.size(6.dp).background(tint, CircleShape))
    Text(status, maxLines = 1, color = tint, style = MaterialTheme.typography.labelMedium)
}
