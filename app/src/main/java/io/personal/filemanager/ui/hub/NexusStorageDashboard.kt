package io.personal.filemanager.ui.hub

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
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
        // Fit the two Bento bands to usable wide-screen height, not device pixels.
        // On touch phones keep compact minimums; long content can grow and scroll.
        val heroHeight = if (spread) (maxHeight * .26f).coerceIn(156.dp, 218.dp) else 106.dp
        val tilesHeight = if (spread) (maxHeight * .235f).coerceIn(136.dp, 192.dp) else 114.dp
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
                    Icon(Icons.Outlined.Search, contentDescription = "Поиск локальных файлов", tint = AppColors.Accent)
                }
            }
            if (spread) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    HomeMemoryCard(storage, onFiles, Modifier.weight(1.65f).fillMaxHeight(), television, true, heroHeight)
                    HomeSendCard(onSend, Modifier.weight(1f).fillMaxHeight(), true, heroHeight)
                }
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    HomeAction("Полученные файлы", receivedLabel, Icons.Outlined.Folder,
                        Modifier.weight(1f).fillMaxHeight().testTag("nexus-storage-received"), onReceive, tilesHeight, true)
                    HomeAction("Личное облако", "Google Диск", Icons.Outlined.Cloud,
                        Modifier.weight(.9f).fillMaxHeight().testTag("nexus-storage-cloud"), onCloud, tilesHeight, true)
                    HomeRecent(Modifier.weight(1.55f).fillMaxHeight(), recent, true, tilesHeight)
                }
            } else {
                HomeMemoryCard(storage, onFiles, Modifier.fillMaxWidth(), television, false, 106.dp)
                HomeSendCard(onSend, Modifier.fillMaxWidth(), false, 54.dp)
                if (pairShortcuts) {
                    // These two simple icon/text columns support intrinsic height.
                    // Use the taller title/subtitle at this width, without truncating either card.
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        HomeAction("Полученные файлы", receivedLabel, Icons.Outlined.Folder,
                            Modifier.weight(1f).fillMaxHeight().testTag("nexus-storage-received"), onReceive)
                        HomeAction("Личное облако", "Google Диск", Icons.Outlined.Cloud,
                            Modifier.weight(1f).fillMaxHeight().testTag("nexus-storage-cloud"), onCloud)
                    }
                } else {
                    HomeAction("Полученные файлы", receivedLabel, Icons.Outlined.Folder,
                        Modifier.fillMaxWidth().testTag("nexus-storage-received"), onReceive)
                    HomeAction("Личное облако", "Google Диск", Icons.Outlined.Cloud,
                        Modifier.fillMaxWidth().testTag("nexus-storage-cloud"), onCloud)
                }
                HomeRecent(Modifier.fillMaxWidth(), recent, false, 114.dp)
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
    var focused by remember { mutableStateOf(false) }
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    // Material's default focused-state overlay washed out white text on TV.
    // Keep press feedback and a distinct contrasting focus ring with this card's own colors.
    val gradient = when {
        bright && pressed -> SolidColor(AppColors.ActionEnd)
        bright -> AppColors.IceAction
        focused || pressed -> SolidColor(AppColors.AccentContainer)
        else -> AppColors.MatteCard
    }
    return this.onFocusChanged { focused = it.isFocused }
        .clip(homeShape).background(gradient)
        .border(if (focused) 3.dp else 1.dp, if (focused && bright) AppColors.Background
            else if (focused) colors.primary else AppColors.CardBorder.copy(alpha = .58f), homeShape)
        .then(if (action != null) Modifier.clickable(interactionSource = interactions, indication = null,
            role = Role.Button, onClick = action) else Modifier)
}

@Composable
private fun HomeMemoryCard(storage: Pair<Long,Long>?, onFiles: () -> Unit, modifier: Modifier, tv: Boolean, wide: Boolean, minHeight: Dp) {
    val total = storage?.first?.takeIf { it > 0L }
    val free = if (total != null) storage?.second?.coerceIn(0L, total) else null
    val used = if (total != null && free != null) total - free else null
    val fraction = if (total != null && used != null) (used.toDouble() / total).toFloat() else null
    val colors = MaterialTheme.colorScheme
    Row(modifier.testTag("nexus-storage-memory").homeSurface(onFiles).heightIn(min = minHeight)
        .padding(if (wide) 20.dp else 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Внутренняя память", style = if (wide) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            Text(if (used != null) "Занято ${formatSize(used)}" else "Объём недоступен",
                style = if (wide) MaterialTheme.typography.headlineSmall else if (tv) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = colors.onSurface)
            if (free != null && total != null) Text("Свободно ${formatSize(free)} из ${formatSize(total)}",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (tv) Text("Файлы устройства", style = MaterialTheme.typography.labelLarge, color = colors.primary)
        }
        if (fraction != null) {
            val label = "${(fraction * 100).roundToInt()}%"
            Box(Modifier.size(if (wide) 96.dp else 56.dp).clearAndSetSemantics { contentDescription = "Заполнено: $label" },
                contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = (if (wide) 6.dp else 4.dp).toPx()
                    val bounds = Size(size.width - stroke, size.height - stroke)
                    val top = Offset(stroke / 2f, stroke / 2f)
                    drawArc(colors.outlineVariant, -90f, 360f, false, top, bounds, style = Stroke(stroke))
                    if (fraction > 0f) drawArc(colors.primary, -90f, 360f * fraction, false, top, bounds,
                        style = Stroke(stroke, cap = StrokeCap.Round))
                }
                Text(label, style = if (wide) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge, color = colors.onSurface)
            }
        }
    }
}

@Composable
private fun HomeSendCard(onSend: () -> Unit, modifier: Modifier, wide: Boolean, minHeight: Dp) {
    val ink = AppColors.Background
    Row(modifier.testTag("nexus-storage-send").homeSurface(onSend, bright = true).heightIn(min = minHeight)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
        Icon(Icons.Outlined.Send, contentDescription = null, tint = ink, modifier = Modifier.size(if (wide) 32.dp else 26.dp))
        Text("Отправить файлы", style = if (wide) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium, color = ink, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun HomeAction(
    title: String, subtitle: String, icon: ImageVector, modifier: Modifier, action: () -> Unit,
    minHeight: Dp = 114.dp, wide: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.homeSurface(action).heightIn(min = minHeight).padding(if (wide) 18.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(if (wide) 9.dp else 5.dp)) {
        Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(if (wide) 32.dp else 26.dp))
        Text(title, style = if (wide) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            color = colors.onSurface, fontWeight = FontWeight.SemiBold)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun HomeRecent(modifier: Modifier, content: @Composable ColumnScope.(Boolean) -> Unit, wide: Boolean, minHeight: Dp) {
    Column(modifier.homeSurface().heightIn(min = minHeight).padding(if (wide) 18.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Недавние файлы", style = if (wide) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
        content(wide)
    }
}
