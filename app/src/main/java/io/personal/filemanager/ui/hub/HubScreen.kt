package io.personal.filemanager.ui.hub

import androidx.compose.material.icons.outlined.SwapHoriz

import androidx.compose.material.icons.outlined.Storage

import androidx.compose.material.icons.outlined.Settings

import androidx.compose.material.icons.outlined.Link

import io.personal.filemanager.ui.components.tvFocusOutline
import io.personal.filemanager.ui.components.tvRemoteFocus

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.personal.filemanager.ui.components.MediaThumb
import io.personal.filemanager.ui.components.KindBadge
import androidx.compose.ui.layout.ContentScale
import io.personal.filemanager.data.MediaCategory
import io.personal.filemanager.data.MediaSort
import io.personal.filemanager.core.FileKind
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import io.personal.filemanager.ui.personal.SiteIcon
import io.personal.filemanager.ui.personal.openUrl
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.filemanager.BuildConfig
import io.personal.filemanager.core.SectionId
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.FileEntry
import io.personal.filemanager.ui.*
import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.ui.theme.NexusLayer
import io.personal.filemanager.ui.theme.nexusMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val Blue = Color(0xFF4D9DFF)
private val Panel = Color(0xFF242D3D)

internal enum class HubTab(val label: String, val icon: ImageVector, val route: String) {
    STORAGE("Хранилище", Icons.Outlined.Storage, Routes.HOME),
    TRANSFER("Передача", Icons.Outlined.SwapHoriz, Routes.section(SectionId.TRANSFER)),
    LINKS("Ссылки", Icons.Outlined.Link, Routes.section(SectionId.LINKS)),
    SETTINGS("Настройки", Icons.Outlined.Settings, Routes.HUB_SETTINGS),
}

/** One four-stop dock. Wide windows move it above content instead of stealing a left column. */
@Composable
internal fun HubNavigation(current: HubTab?, top: Boolean, onSelect: (HubTab) -> Unit) {
    val tv = isTelevisionUi()
    val shell = RoundedCornerShape(if (top) 24.dp else 25.dp)
    val shellInsets = if (top) Modifier.statusBarsPadding() else Modifier.navigationBarsPadding()
    val fontScale = LocalConfiguration.current.fontScale.coerceAtLeast(1f)
    Box(
        Modifier.fillMaxWidth().then(shellInsets).padding(
            horizontal = if (top) 16.dp else 10.dp,
            vertical = if (tv) 7.dp else 5.dp
        ), contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints(Modifier.widthIn(max = if (tv) 754.dp else if (top) 654.dp else 440.dp).fillMaxWidth()) {
            val inline = top && maxWidth >= 500.dp * fontScale
            Row(
                Modifier.fillMaxWidth().clip(shell)
                    .background(Brush.verticalGradient(listOf(AppColors.CardTop, AppColors.Navigation)))
                    .border(1.dp, AppColors.Accent.copy(alpha = .16f), shell)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HubTab.entries.forEach { tab ->
                    HubNavItem(tab, current == tab, inline, tv, Modifier.weight(1f), onSelect)
                }
            }
        }
    }
}

@Composable
private fun HubNavItem(
    tab: HubTab, selected: Boolean, horizontal: Boolean, tv: Boolean,
    modifier: Modifier, onSelect: (HubTab) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(if (horizontal) 18.dp else 20.dp)
    val fg = if (selected) AppColors.Card else if (focused) AppColors.TextPrimary else AppColors.TextSecondary
    val navInteraction = remember { MutableInteractionSource() }
    val font = when {
        tv -> MaterialTheme.typography.titleMedium
        horizontal -> MaterialTheme.typography.labelLarge
        else -> MaterialTheme.typography.labelMedium
    }
    val surface = when {
        selected -> Modifier.nexusMaterial(shape, NexusLayer.Ice)
        focused -> Modifier.clip(shape).background(AppColors.AccentContainer)
        else -> Modifier.clip(shape)
    }
    Box(
        modifier.heightIn(min = if (tv) 52.dp else 48.dp)
            .testTag("hub-tab-${tab.name}").onFocusChanged { focused = it.isFocused }
            .then(surface)
            .tvFocusOutline(focused, shape, if (selected) AppColors.Card else AppColors.ActionStart)
            .clickable(interactionSource = navInteraction, indication = if (tv) null else LocalIndication.current, role = Role.Tab) { onSelect(tab) }
            .semantics { this.selected = selected }
            .padding(horizontal = 3.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        if (horizontal) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(tab.icon, null, tint = if (selected) fg else AppColors.Accent, modifier = Modifier.size(if (tv) 23.dp else 20.dp))
            Text(tab.label, color = fg, style = font, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Icon(tab.icon, null, tint = if (selected) fg else AppColors.Accent, modifier = Modifier.size(20.dp))
            Text(tab.label, color = fg, style = font, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun HubHome() {
    val container = appContainer()
    val nav = LocalNavigator.current
    val fileOps = io.personal.filemanager.ui.ops.LocalFileOps.current
    val context = LocalContext.current
    val television = isTelevisionUi()
    val iconsOn by container.settings.linkIcons.collectAsStateWithLifecycle(initialValue = true)
    val links by container.personal.links.collectAsStateWithLifecycle(initialValue = null)
    val transfer by container.transfer.state.collectAsStateWithLifecycle()
    val opsVersion by container.operations.version.collectAsStateWithLifecycle()
    var revision by remember { mutableIntStateOf(0) }
    val mediaChanges = remember(container) { container.media.changes() }
    io.personal.filemanager.ui.components.RefreshWhileVisible(mediaChanges) { revision++ }
    val storagePath = container.storage.rootPath
    val storageStats by produceState<Pair<Long, Long>?>(null, storagePath, revision, opsVersion) {
        value = withContext(Dispatchers.IO) {
            // Report the same Android internal volume as HomeViewModel / device settings.
            // Transfer capacity is separate and still uses the actual receive directory.
            runCatching { container.storage.internalStorage().let { it.totalBytes to it.freeBytes } }.getOrNull()
        }
    }
    val receivedSummary by produceState<Pair<Int, Long>?>(null, transfer.message, opsVersion, revision) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val dir = container.transfer.receivedDirectory
                val files = when {
                    dir.isDirectory -> dir.listFiles()?.filterNot { it.name.startsWith(".") }
                    dir.exists() -> null
                    dir.parentFile?.canRead() == true -> emptyList()
                    else -> null
                }
                files?.let { it.size to it.sumOf { f -> if (f.isFile) f.length() else 0L } }
            }.getOrNull()
        }
    }
    val receivedLabel = receivedSummary?.let { if (it.first == 0) "Пока нет полученных файлов" else "${it.first} · ${formatSize(it.second)}" }
        ?: "Открыть папку приёма"
    val scope = rememberCoroutineScope()
    val openReceived: () -> Unit = {
        scope.launch {
            val path = withContext(Dispatchers.IO) {
                try {
                    val dir = container.transfer.receivedDirectory
                    if (dir.isDirectory || dir.mkdirs()) dir.absolutePath else null
                } catch (_: SecurityException) { null }
            }
            if (path != null) nav.open(Routes.browser(path))
            else container.operations.notify("Не удалось открыть папку полученных файлов")
        }
    }
    val recentFeed by produceState(HubRecentFeed(), revision, opsVersion) {
        value = withContext(Dispatchers.IO) {
            if (!container.storage.hasAllFilesAccess()) HubRecentFeed(message = "Нет доступа к файлам устройства")
            else try {
                HubRecentFeed(container.media.listCancellable(MediaCategory.RECENT, MediaSort.ADDED, limit = 16),
                    message = "Недавних файлов пока нет")
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
              catch (_: Exception) { HubRecentFeed(message = "Не удалось прочитать список файлов") }
        }
    }
    StorageDashboard(
        television = television, storage = storageStats, receivedLabel = receivedLabel,
        onFiles = { nav.open(Routes.LOCAL_FILES) },
        onSend = { nav.openSection(SectionId.TRANSFER) },
        onReceive = openReceived,
        onCloud = { nav.open(Routes.CLOUD) },
        onSearch = { nav.openSearch() },
        recent = {
            HubRecentItems(entries = recentFeed.entries, emptyLabel = recentFeed.message, tv = television,
                onOpen = { e -> if (e.isDirectory) nav.open(Routes.browser(e.path)) else nav.openFile(e, recentFeed.entries) },
                onShowAll = { nav.openSection(SectionId.RECENT) }, onDelete = { e -> fileOps.delete(listOf(e)) })
        },
        extra = { wide ->
            RemovableStorageCards()
            if (wide && !television && !links.isNullOrEmpty()) {
                Text("Сохранённые ссылки", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                links.orEmpty().take(4).chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { link ->
                            val shape = RoundedCornerShape(14.dp)
                            Row(Modifier.weight(1f).clip(shape).background(AppColors.MatteCard)
                                .border(1.dp, AppColors.CardBorder, shape).tvRemoteFocus(shape)
                                .clickable(role = Role.Button) { openUrl(context, link.url) }
                                .heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SiteIcon(link.url, iconsOn, true)
                                Text(link.title.ifBlank { link.url }, color = AppColors.TextPrimary, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    )
}

private data class HubRecentFeed(val entries: List<FileEntry> = emptyList(), val message: String = "Читаем список…")

@Composable
private fun HubRecentItems(
    entries: List<FileEntry>,
    emptyLabel: String,
    tv: Boolean,
    onOpen: (FileEntry) -> Unit,
    onShowAll: () -> Unit,
    onDelete: (FileEntry) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (entries.isEmpty()) {
        Text(emptyLabel, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    entries.take(4).forEach { entry ->
        key(entry.path) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val shape = RoundedCornerShape(12.dp)
                var focused by remember { mutableStateOf(false) }
                Row(Modifier.weight(1f).onFocusChanged { focused = it.isFocused }
                    .clip(shape).tvFocusOutline(focused, shape, colors.primary)
                    .clickable(role = Role.Button) { onOpen(entry) }.heightIn(min = 48.dp)
                    .padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(colors.surface),
                        contentAlignment = Alignment.Center) {
                        KindBadge(entry.kind, 30.dp)
                        if (entry.kind == FileKind.IMAGE || entry.kind == FileKind.VIDEO)
                            AsyncImage(model = MediaThumb.of(entry), contentDescription = null, contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize())
                        if (entry.kind == FileKind.VIDEO)
                            Icon(Icons.Filled.PlayCircle, null, tint = Color.White, modifier = Modifier.size(19.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(entry.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, color = colors.onSurface)
                        Text(if (entry.isDirectory) "Папка" else formatSize(entry.size),
                            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                }
                if (tv) HubDeleteButton(entry.name) { onDelete(entry) }
            }
        }
    }
    TextButton(onClick = onShowAll, modifier = Modifier.tvRemoteFocus()) { Text("Все недавние файлы") }
}

@Composable
private fun HubCard(title: String, subtitle: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) =
    HubCard(title, subtitle, icon, modifier, false, onClick)

@Composable
private fun HubCard(title: String, subtitle: String, icon: ImageVector, modifier: Modifier, compact: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    Row(modifier.onFocusChanged { focused = it.isFocused }.clip(shape)
        .background(AppColors.MatteCard)
        .border(1.dp, AppColors.CardBorder, shape).tvFocusOutline(focused, shape, AppColors.Accent)
        .clickable(role = Role.Button, onClick = onClick).heightIn(min = if (compact) 58.dp else 88.dp)
        .padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, tint = Blue, modifier = Modifier.size(if (compact) 26.dp else 34.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = AppColors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Filled.ChevronRight, null, tint = AppColors.TextSecondary)
    }
}

@Composable
internal fun HubSettings() {
    io.personal.filemanager.ui.settings.AppSettingsScreen(showBack = false)
}

@Composable
private fun HubDeleteButton(name:String,onClick:()->Unit) {
    var focused by remember { mutableStateOf(false) }
    IconButton(onClick=onClick,modifier=Modifier.onFocusChanged { focused=it.isFocused }
        .tvFocusOutline(focused, RoundedCornerShape(10.dp), Blue)) {
        Icon(Icons.Filled.Delete,"Удалить «$name»", tint = AppColors.Accent)
    }
}

@Composable
private fun RemovableStorageCards() {
    val context = LocalContext.current
    val storage = appContainer().storage
    val nav = LocalNavigator.current
    var revision by remember { mutableIntStateOf(0) }
    io.personal.filemanager.ui.components.RefreshWhileVisible(null) { revision++ }
    DisposableEffect(context) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) { revision++ }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_MEDIA_MOUNTED)
            addAction(android.content.Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(android.content.Intent.ACTION_MEDIA_REMOVED)
            addAction(android.content.Intent.ACTION_MEDIA_EJECT)
            addAction(android.content.Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        val registered = runCatching { androidx.core.content.ContextCompat.registerReceiver(context, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_EXPORTED) }.isSuccess
        onDispose { if (registered) context.unregisterReceiver(receiver) }
    }
    val volumes by produceState<List<io.personal.filemanager.data.RemovableVolume>>(emptyList(), revision) {
        value = withContext(Dispatchers.IO) { storage.removableVolumes() }
    }
    volumes.forEach { volume ->
        HubCard(volume.title, if(volume.readOnly) "Только чтение" else "Внешний накопитель",
            Icons.Filled.Storage, Modifier.fillMaxWidth(), compact = true) { nav.open(Routes.browser(volume.path)) }
    }
}
