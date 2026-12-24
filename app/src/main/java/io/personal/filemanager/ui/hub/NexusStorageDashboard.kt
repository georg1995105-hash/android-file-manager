package io.personal.filemanager.ui.hub

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.core.formatSize
import kotlin.math.roundToInt

// The shell owns system bars and the navigation pane; width here is the usable content width.
@Composable
internal fun StorageDashboard(
    television: Boolean,
    storage: Pair<Long, Long>?,
    receivedLabel: String,
    onFiles: () -> Unit,
    onSend: () -> Unit,
    onReceive: () -> Unit,
    onCloud: () -> Unit,
    onSearch: () -> Unit,
    recent: @Composable ColumnScope.(Boolean) -> Unit,
    extra: @Composable ColumnScope.(Boolean) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize().then(if (television) Modifier else Modifier.statusBarsPadding())) {
        val wide = maxWidth >= 680.dp
        val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.4f
        val spread = wide && !largeText
        val pairShortcuts = maxWidth >= 335.dp && !largeText
        val gap = if (wide) 12.dp else 8.dp
        val inset = if (television) 20.dp else if (wide) 18.dp else 12.dp
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = inset, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(gap)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Хранилище", modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = onSearch, modifier = Modifier.homeOutline().testTag("nexus-storage-search")) {
                    Icon(Icons.Outlined.Search, contentDescription = "Поиск локальных файлов")
                }
            }
            if (spread) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    HomeMemoryCard(storage, onFiles, Modifier.weight(1.65f), television, true)
                    HomeSendCard(onSend, Modifier.weight(1f), true)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    HomeAction("Полученные файлы", receivedLabel, Icons.Outlined.Folder, Modifier.weight(1f), onReceive)
                    HomeAction("Личное облако", "Google Диск", Icons.Outlined.Cloud, Modifier.weight(.9f), onCloud)
                    HomeRecent(Modifier.weight(1.55f), recent, true)
                }
            } else {
                HomeMemoryCard(storage, onFiles, Modifier.fillMaxWidth(), television, false)
                HomeSendCard(onSend, Modifier.fillMaxWidth(), false)
                if (pairShortcuts) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        HomeAction("Полученные файлы", receivedLabel, Icons.Outlined.Folder, Modifier.weight(1f), onReceive)
                        HomeAction("Личное облако", "Google Диск", Icons.Outlined.Cloud, Modifier.weight(1f), onCloud)
                    }
                } else {
                    HomeAction("Полученные файлы", receivedLabel, Icons.Outlined.Folder, Modifier.fillMaxWidth(), onReceive)
                    HomeAction("Личное облако", "Google Диск", Icons.Outlined.Cloud, Modifier.fillMaxWidth(), onCloud)
                }
                HomeRecent(Modifier.fillMaxWidth(), recent, false)
            }
            extra(spread)
        }
    }
}

private val homeShape = RoundedCornerShape(20.dp)

@Composable
private fun Modifier.homeOutline(): Modifier {
    var focus by remember { mutableStateOf(false) }
    return this.onFocusChanged { focus = it.hasFocus }
        .then(if (focus) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, homeShape) else Modifier)
}

@Composable
private fun Modifier.homeSurface(action: (() -> Unit)? = null, bright: Boolean = false): Modifier {
    val colors = MaterialTheme.colorScheme
    val gradient = if (bright) AppColors.IceAction else AppColors.MatteCard
    var focused by remember { mutableStateOf(false) }
    return this.onFocusChanged { focused = it.isFocused }
        .clip(homeShape).background(gradient)
        .border(if (focused) 3.dp else 1.dp, if (focused && bright) AppColors.Background
            else if (focused) colors.primary else AppColors.CardBorder, homeShape)
        .then(if (action != null) Modifier.clickable(role = Role.Button, onClick = action) else Modifier)
}

@Composable
private fun HomeMemoryCard(storage: Pair<Long,Long>?, onFiles: () -> Unit, modifier: Modifier, tv: Boolean, wide: Boolean) {
    val total = storage?.first?.takeIf { it > 0L }
    val free = if (total != null) storage?.second?.coerceIn(0L, total) else null
    val used = if (total != null && free != null) total - free else null
    val fraction = if (total != null && used != null) (used.toDouble() / total).toFloat() else null
    val colors = MaterialTheme.colorScheme
    Row(modifier.testTag("nexus-storage-memory").homeSurface(onFiles).heightIn(min = if (wide) 122.dp else 106.dp)
        .padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Внутренняя память", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            Text(if (used != null) "Занято ${formatSize(used)}" else "Объём недоступен",
                style = if (tv) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = colors.onSurface)
            if (free != null && total != null) Text("Свободно ${formatSize(free)} из ${formatSize(total)}",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (tv) Text("Файлы устройства", style = MaterialTheme.typography.labelLarge, color = colors.primary)
        }
        if (fraction != null) {
            val label = "${(fraction * 100).roundToInt()}%"
            Box(Modifier.size(if (wide) 68.dp else 56.dp).clearAndSetSemantics { contentDescription = "Заполнено: $label" },
                contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 4.dp.toPx()
                    val bounds = Size(size.width - stroke, size.height - stroke)
                    val top = Offset(stroke / 2f, stroke / 2f)
                    drawArc(colors.outlineVariant, -90f, 360f, false, top, bounds, style = Stroke(stroke))
                    if (fraction > 0f) drawArc(colors.primary, -90f, 360f * fraction, false, top, bounds,
                        style = Stroke(stroke, cap = StrokeCap.Round))
                }
                Text(label, style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
            }
        }
    }
}

@Composable
private fun HomeSendCard(onSend: () -> Unit, modifier: Modifier, wide: Boolean) {
    val ink = AppColors.Background
    Row(modifier.testTag("nexus-storage-send").homeSurface(onSend, bright = true).heightIn(min = if (wide) 122.dp else 54.dp)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
        Icon(Icons.Outlined.Send, contentDescription = null, tint = ink, modifier = Modifier.size(26.dp))
        Text("Отправить файлы", style = MaterialTheme.typography.titleMedium, color = ink, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun HomeAction(title: String, subtitle: String, icon: ImageVector, modifier: Modifier, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.homeSurface(action).heightIn(min = 114.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(26.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface, fontWeight = FontWeight.SemiBold)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun HomeRecent(modifier: Modifier, content: @Composable ColumnScope.(Boolean) -> Unit, wide: Boolean) {
    Column(modifier.homeSurface().heightIn(min = 114.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Недавние файлы", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
        content(wide)
    }
}
