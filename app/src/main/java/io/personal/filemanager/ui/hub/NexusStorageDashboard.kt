package io.personal.filemanager.ui.hub

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.ui.theme.NexusLayer
import io.personal.filemanager.ui.theme.nexusMaterial
import kotlin.math.roundToInt

@Composable
internal fun StorageDashboard(
    television: Boolean,
    storage: Pair<Long, Long>?,
    receivedLabel: String,
    onFiles: () -> Unit,
    onSend: () -> Unit,
    onStartReceive: () -> Unit,
    onReceive: () -> Unit,
    onCloud: () -> Unit,
    onSearch: () -> Unit,
    onRecent: () -> Unit,
    recentControls: @Composable () -> Unit = {},
    recent: @Composable ColumnScope.(Boolean) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().then(if (television) Modifier else Modifier.statusBarsPadding()),
        contentAlignment = Alignment.TopCenter) {
        val scale = LocalDensity.current.fontScale
        val largeDevice = television || androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp >= 600
        val wide = maxWidth >= 640.dp && scale < 1.4f
        val landscapeBand = wide && (television || (maxWidth >= 720.dp && maxWidth >= maxHeight))
        // Use the actually available dp constraints; never infer a device class from pixels/dpi.
        val compactBento = landscapeBand && !television
        val compactPreview = !television && scale < 1.4f && (wide || maxWidth >= maxHeight)
        val paired = maxWidth >= 335.dp && scale < 1.4f
        val gap = if (compactBento) 10.dp else if (wide) 12.dp else 9.dp
        // Wide screens have a readable content measure, not a row stretched to the bezel.
        val inset = if (television) 24.dp else if (wide) 22.dp else 14.dp
        val hero = when {
            compactBento -> (maxWidth * .145f).coerceIn(138.dp, 162.dp)
            wide -> (maxWidth * .17f).coerceIn(152.dp, 192.dp)
            else -> 136.dp
        }
        Column(Modifier.widthIn(max = if (television) 1180.dp else 1140.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(horizontal = inset, vertical = if (compactBento) 8.dp else if (wide) 10.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(gap)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Хранилище", modifier = Modifier.weight(1f), color = AppColors.TextPrimary,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = if (television) 32.sp else if (wide) 30.sp else 28.sp,
                        letterSpacing = (-.8).sp), fontWeight = FontWeight.Bold)
                var findFocused by remember { mutableStateOf(false) }
                IconButton(onClick = onSearch, modifier = Modifier
                    .testTag("nexus-storage-search").onFocusChanged { findFocused = it.isFocused }
                    .clip(CircleShape).background(AppColors.Surface)
                    .then(if (findFocused) Modifier.border(3.dp, AppColors.ActionStart, CircleShape) else Modifier)) {
                    Icon(Icons.Outlined.Search, contentDescription = "Поиск локальных файлов", tint = AppColors.Accent)
                }
            }
            if (largeDevice && wide) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    Column(Modifier.weight(1.12f), verticalArrangement = Arrangement.spacedBy(gap)) {
                        MemoryPanel(storage, onFiles, Modifier.fillMaxWidth(), true, television, hero, dense = compactBento)
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            ActionPanel("Полученные файлы", receivedLabel, Icons.Outlined.Folder,
                                Modifier.weight(1f).fillMaxHeight().testTag("nexus-storage-received"), onReceive, true,
                                compactRow = true, dense = true)
                            ActionPanel("Личное облако", "Google Диск", Icons.Outlined.Cloud,
                                Modifier.weight(1f).fillMaxHeight().testTag("nexus-storage-cloud"), onCloud, true,
                                compactRow = true, dense = true)
                        }
                    }
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                        TransferActionPanel(onStartReceive, receiving = true, Modifier.weight(1f).fillMaxWidth(), 56.dp)
                        TransferActionPanel(onSend, receiving = false, Modifier.weight(1f).fillMaxWidth(), 56.dp)
                        TransferActionPanel(onRecent, receiving = null, Modifier.weight(1f).fillMaxWidth(), 56.dp)
                    }
                }
            } else if (wide) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    MemoryPanel(storage, onFiles, Modifier.weight(1.63f).fillMaxHeight(), true, television, hero, dense = compactBento)
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                        TransferActionPanel(onStartReceive, receiving = true, Modifier.weight(1f).fillMaxWidth(), 56.dp)
                        TransferActionPanel(onSend, receiving = false, Modifier.weight(1f).fillMaxWidth(), 56.dp)
                    }
                }
                run {
                    // A long recent filename must not stretch two unrelated shortcuts.
                    // Portrait tablets place the feed below, so filenames retain their measure.
                    val shortcuts: @Composable (Modifier) -> Unit = { m ->
                        Row(m.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            ActionPanel("Полученные файлы", receivedLabel, Icons.Outlined.Folder,
                                Modifier.weight(1f).fillMaxHeight().testTag("nexus-storage-received"), onReceive, true, dense = compactBento)
                            ActionPanel("Личное облако", "Google Диск", Icons.Outlined.Cloud,
                                Modifier.weight(1f).fillMaxHeight().testTag("nexus-storage-cloud"), onCloud, true, dense = compactBento)
                        }
                    }
                    if (landscapeBand) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.Top) {
                            if (compactBento) {
                                // With the extra Home previews removed, stack the two
                                // compact shortcuts in this lane. Keep independent
                                // content heights; never stretch them to the feed.
                                Column(Modifier.weight(1.63f), verticalArrangement = Arrangement.spacedBy(gap)) {
                                    ActionPanel("Полученные файлы", receivedLabel, Icons.Outlined.Folder,
                                        Modifier.fillMaxWidth().testTag("nexus-storage-received"), onReceive, true,
                                        compactRow = true, dense = true)
                                    ActionPanel("Личное облако", "Google Диск", Icons.Outlined.Cloud,
                                        Modifier.fillMaxWidth().testTag("nexus-storage-cloud"), onCloud, true,
                                        compactRow = true, dense = true)
                                }
                            } else {
                                shortcuts(Modifier.weight(1.63f))
                            }
                            RecentPanel(Modifier.weight(1f), recent, true, compactPreview, recentControls)
                        }
                    } else {
                        shortcuts(Modifier.fillMaxWidth())
                        RecentPanel(Modifier.fillMaxWidth(), recent, true, compactPreview, recentControls)
                    }
                }
            } else {
                MemoryPanel(storage, onFiles, Modifier.fillMaxWidth(), false, television, hero)
                if (!largeDevice) {
                    EqualPhoneStorageActions(paired, gap, receivedLabel, onStartReceive, onSend, onReceive, onCloud)
                } else {
                if (paired) {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        TransferActionPanel(onStartReceive, receiving = true, Modifier.weight(1f).fillMaxHeight(), 56.dp)
                        TransferActionPanel(onSend, receiving = false, Modifier.weight(1f).fillMaxHeight(), 56.dp)
                    }
                } else {
                    TransferActionPanel(onStartReceive, receiving = true, Modifier.fillMaxWidth(), 56.dp)
                    TransferActionPanel(onSend, receiving = false, Modifier.fillMaxWidth(), 56.dp)
                }
                if (paired) {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        ActionPanel("Полученные файлы", receivedLabel, Icons.Outlined.Folder,
                            Modifier.weight(1f).fillMaxHeight().testTag("nexus-storage-received"), onReceive, false)
                        ActionPanel("Личное облако", "Google Диск", Icons.Outlined.Cloud,
                            Modifier.weight(1f).fillMaxHeight().testTag("nexus-storage-cloud"), onCloud, false)
                    }
                } else {
                    ActionPanel("Полученные файлы", receivedLabel, Icons.Outlined.Folder,
                        Modifier.fillMaxWidth().testTag("nexus-storage-received"), onReceive, false, compactRow = true)
                    ActionPanel("Личное облако", "Google Диск", Icons.Outlined.Cloud,
                        Modifier.fillMaxWidth().testTag("nexus-storage-cloud"), onCloud, false, compactRow = true)
                }
                }
                if (largeDevice) TransferActionPanel(onRecent, receiving = null, Modifier.fillMaxWidth(), 56.dp)
                else RecentPanel(Modifier.fillMaxWidth(), recent, false, compactPreview, recentControls)
            }
        }
    }
}

private val homeShape = RoundedCornerShape(20.dp)
private val tileShape = RoundedCornerShape(17.dp)

@Composable
private fun Modifier.homeAction(layer: NexusLayer, action: () -> Unit): Modifier {
    var focus by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = if (layer == NexusLayer.Tile) tileShape else homeShape
    val ring = if (layer == NexusLayer.Ice) AppColors.Background else AppColors.ActionStart
    return onFocusChanged { focus = it.isFocused }.nexusMaterial(shape, layer)
        .then(if (focus) Modifier.border(3.dp, ring, shape) else Modifier)
        .then(if (pressed) Modifier.background(ring.copy(alpha = .09f), shape) else Modifier)
        .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = action)
}

@Composable
private fun MemoryPanel(storage: Pair<Long,Long>?, open: () -> Unit, modifier: Modifier, wide: Boolean, tv: Boolean, minHeight: Dp, dense: Boolean = false) {
    val total = storage?.first?.takeIf { it > 0L }
    val free = if (total != null) storage?.second?.coerceIn(0L, total) else null
    val used = if (free != null && total != null) total - free else null
    val ratio = if (used != null && total != null) used.toDouble().div(total).toFloat().coerceIn(0f,1f) else null
    val pad = if (wide && !dense) 21.dp else 16.dp
    Row(modifier.testTag("nexus-storage-memory").homeAction(NexusLayer.Instrument, open)
        .heightIn(min = minHeight).padding(pad),
        horizontalArrangement = Arrangement.spacedBy(if (wide) 18.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (dense) 2.dp else 3.dp)) {
            Text("Внутренняя память", style = MaterialTheme.typography.labelLarge,
                color = AppColors.TextSecondary)
            if (used == null || free == null || total == null) {
                Text("Объём недоступен", color = AppColors.TextPrimary, style = MaterialTheme.typography.titleLarge)
            } else {
                val formatted = formatSize(used)
                val cut = formatted.indexOfLast { it.isWhitespace() || it == '\u00a0' }
                val numeric = if (cut < 1) formatted else formatted.substring(0, cut)
                val unit = if (cut < 1) "" else formatted.substring(cut + 1)
                val big = if (dense) 38.sp else if (wide) 42.sp else 34.sp
                val metric = buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.Medium, letterSpacing = (-1.6).sp)) { append(numeric) }
                    if (unit.isNotEmpty()) withStyle(SpanStyle(fontSize = if (wide) 19.sp else 16.sp,
                        fontWeight = FontWeight.Medium, letterSpacing = 0.sp)) { append(" "); append(unit) }
                }
                Text(metric, fontSize = big, lineHeight = if (dense) 42.sp else if (wide) 46.sp else 38.sp,
                    color = AppColors.TextPrimary)
                Text("из ${formatSize(total)}", color = AppColors.TextSecondary,
                    style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(if (wide && !dense) 5.dp else 2.dp))
                Text("Свободно ${formatSize(free)}", color = AppColors.Accent,
                    style = MaterialTheme.typography.labelLarge)
            }
            if (tv) Text("Файлы устройства", style = MaterialTheme.typography.labelMedium, color = AppColors.TextSecondary)
        }
        if (ratio != null) Meter(ratio, if (dense) 76.dp else if (wide) 88.dp else 62.dp, wide)
    }
}

@Composable
private fun Meter(value: Float, diameter: Dp, wide: Boolean) {
    val label = "${(value * 100).roundToInt()}%"
    Box(Modifier.size(diameter).clearAndSetSemantics { contentDescription = "Заполнено: $label" },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = (if (wide) 6.dp else 4.dp).toPx()
            val bounds = Size(size.width - stroke, size.height - stroke)
            val origin = Offset(stroke / 2f, stroke / 2f)
            drawArc(AppColors.Accent.copy(alpha=.17f), -90f, 360f, false, origin, bounds, style = Stroke(stroke))
            if (value > 0f) drawArc(AppColors.Accent, -90f, value * 360f, false, origin, bounds,
                style = Stroke(stroke, cap=StrokeCap.Round))
        }
        Text(label, color=AppColors.TextPrimary, style=if(wide) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun TransferArrow(receiving: Boolean, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val ink = AppColors.BackgroundTop
        val start = if (receiving) Offset(w*.83f,h*.17f) else Offset(w*.17f,h*.83f)
        val end = if (receiving) Offset(w*.19f,h*.81f) else Offset(w*.81f,h*.19f)
        val s = (w*.075f).coerceAtLeast(1f)
        drawLine(ink,start,end,s,cap=StrokeCap.Round)
        drawLine(ink,Offset(w*(if (receiving) .65f else .35f),end.y),end,s,cap=StrokeCap.Round)
        drawLine(ink,end,Offset(end.x,h*(if (receiving) .35f else .65f)),s,cap=StrokeCap.Round)
    }
}

/** Measure all four phone actions in one intrinsic layout, not as two independently sized
 * rows. Equal weights use the tallest natural label/subtitle, including large system fonts.
 * The compact typography removes the obsolete tall-card reservation and preserves all actions. */
@Composable
private fun EqualPhoneStorageActions(paired: Boolean, gap: Dp, receivedLabel: String,
    onStartReceive: () -> Unit, onSend: () -> Unit, onReceive: () -> Unit, onCloud: () -> Unit) {
    val receive: @Composable (Modifier) -> Unit = { m ->
        EqualPhoneStorageAction("Принять файлы", "", "nexus-storage-receive", m, onStartReceive) {
            TransferArrow(true, Modifier.size(24.dp))
        }
    }
    val send: @Composable (Modifier) -> Unit = { m ->
        EqualPhoneStorageAction("Отправить файлы", "", "nexus-storage-send", m, onSend) {
            TransferArrow(false, Modifier.size(24.dp))
        }
    }
    val received: @Composable (Modifier) -> Unit = { m ->
        EqualPhoneStorageAction("Полученные файлы", receivedLabel, "nexus-storage-received", m, onReceive) {
            Icon(Icons.Outlined.Folder, null, tint = AppColors.Background, modifier = Modifier.size(24.dp))
        }
    }
    val cloud: @Composable (Modifier) -> Unit = { m ->
        EqualPhoneStorageAction("Личное облако", "Google Диск", "nexus-storage-cloud", m, onCloud) {
            Icon(Icons.Outlined.Cloud, null, tint = AppColors.Background, modifier = Modifier.size(24.dp))
        }
    }
    if (paired) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                receive(Modifier.weight(1f).fillMaxWidth())
                received(Modifier.weight(1f).fillMaxWidth())
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                send(Modifier.weight(1f).fillMaxWidth())
                cloud(Modifier.weight(1f).fillMaxWidth())
            }
        }
    } else {
        Column(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalArrangement = Arrangement.spacedBy(gap)) {
            listOf(receive, send, received, cloud).forEach { card ->
                card(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun EqualPhoneStorageAction(title: String, subtitle: String, tag: String, modifier: Modifier,
    open: () -> Unit, icon: @Composable () -> Unit) {
    Row(modifier.testTag(tag).homeAction(NexusLayer.Ice, open).heightIn(min = 56.dp)
        .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = AppColors.Background,
                style = MaterialTheme.typography.titleMedium.copy(lineHeight = 20.sp), fontWeight = FontWeight.Bold)
            if (subtitle.isNotBlank()) Text(subtitle, color = AppColors.Background,
                style = MaterialTheme.typography.labelSmall.copy(lineHeight = 14.sp))
        }
        icon()
    }
}

/** Equal accent actions; labels wrap naturally rather than clipping on a narrow phone. */
@Composable
private fun TransferActionPanel(
    action: () -> Unit, receiving: Boolean?, modifier: Modifier, minHeight: Dp,
) {
    val label = when (receiving) { true -> "Принять файлы"; false -> "Отправить файлы"; null -> "Недавние файлы" }
    val tag = when (receiving) { true -> "nexus-storage-receive"; false -> "nexus-storage-send"; null -> "nexus-storage-recent" }
    val surface = modifier.testTag(tag).homeAction(NexusLayer.Ice, action).heightIn(min = minHeight)
    Row(surface.padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(label, color=AppColors.Background, style=MaterialTheme.typography.titleMedium,
            fontWeight=FontWeight.Bold, modifier=Modifier.weight(1f))
        if (receiving != null) TransferArrow(receiving, Modifier.size(24.dp))
        else Icon(Icons.Outlined.Schedule, null, tint = AppColors.Background, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun ActionPanel(title:String, subtitle:String, icon:ImageVector, modifier:Modifier, open:()->Unit,
                        wide:Boolean, compactRow:Boolean=false, dense:Boolean=false) {
    // Match the receive/send pair on phones. Natural row height lets the feed move up;
    // use a minimum only, so large text and the real received count can still wrap.
    if (!io.personal.filemanager.ui.isTelevisionUi() &&
        androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp < 600) {
        Row(modifier.homeAction(NexusLayer.Ice, open).heightIn(min = 56.dp)
            .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title, color = AppColors.Background, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
                if (subtitle.isNotBlank()) Text(subtitle, color = AppColors.Background,
                    style = MaterialTheme.typography.labelSmall)
            }
            Icon(icon, null, tint = AppColors.Background, modifier = Modifier.size(24.dp))
        }
        return
    }
    val area = modifier.homeAction(NexusLayer.Tile, open)
    val label: @Composable ()->Unit = {
        Text(title, color=AppColors.TextPrimary, style=if (wide) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
            fontWeight=FontWeight.SemiBold)
        if (subtitle.isNotBlank()) {
            Text(subtitle, color=AppColors.TextSecondary, style=MaterialTheme.typography.bodyMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (compactRow) {
        Row(area.heightIn(min=56.dp).padding(horizontal=12.dp,vertical=8.dp),
            horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
            Icon(icon,null,tint=AppColors.Accent,modifier=Modifier.size(24.dp));Column(Modifier.weight(1f)){label()}
        }
    } else {
        Column(area.heightIn(min = if (dense) 84.dp else if (wide) 100.dp else 88.dp)
            .padding(horizontal=if (dense) 12.dp else 14.dp,vertical=10.dp)) {
            Icon(icon,null,tint=AppColors.Accent,modifier=Modifier.size(if (wide && !dense) 30.dp else 24.dp))
            Spacer(Modifier.height(if (wide && !dense) 8.dp else 5.dp));label()
        }
    }
}

@Composable
private fun RecentPanel(modifier: Modifier, content:@Composable ColumnScope.(Boolean)->Unit, wide:Boolean, compactPreview:Boolean, controls:@Composable ()->Unit) {
    val area = if (wide) modifier.nexusMaterial(tileShape,NexusLayer.Recess).padding(if (compactPreview) 12.dp else 15.dp)
        else modifier.padding(horizontal=3.dp,vertical=4.dp)
    Column(area,verticalArrangement=Arrangement.spacedBy(if (compactPreview) 4.dp else 6.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            if (wide) Icon(Icons.Outlined.Schedule,null,tint=AppColors.Accent,modifier=Modifier.size(22.dp))
            Text("Недавние файлы", modifier=Modifier.weight(1f), color=AppColors.TextPrimary, style=MaterialTheme.typography.titleMedium,
                fontWeight=FontWeight.SemiBold)
            controls()
        }
        content(compactPreview)
    }
}
