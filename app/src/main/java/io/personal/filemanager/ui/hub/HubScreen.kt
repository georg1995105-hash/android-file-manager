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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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

/** One dock. TV can hide Links; touch devices retain four equally available destinations. */
@Composable
internal fun HubNavigation(
    current: HubTab?, top: Boolean, onSelect: (HubTab) -> Unit,
    tabs: List<HubTab> = HubTab.entries,
    restoreStorageFocus: Boolean = false,
    onStorageFocusRestored: () -> Unit = {},
) {
    val tv = isTelevisionUi()
    val storageFocus = remember { FocusRequester() }
    // A selected Settings switch keeps its focus when the middle Links tab is
    // inserted/removed. Only the fallback from an active hidden link restores
    // focus to Storage, not ordinary root navigation.
    LaunchedEffect(tv, restoreStorageFocus) {
        if (tv && restoreStorageFocus) {
            withFrameNanos { }
            runCatching { storageFocus.requestFocus() }
            onStorageFocusRestored()
        }
    }
    val shell = RoundedCornerShape(if (top) 24.dp else 25.dp)
    val shellInsets = if (top) Modifier.statusBarsPadding() else Modifier.navigationBarsPadding()
    val fontScale = LocalConfiguration.current.fontScale.coerceAtLeast(1f)
    Box(
        Modifier.fillMaxWidth().then(shellInsets).padding(
            horizontal = if (top) 16.dp else 10.dp,
            vertical = if (tv) 7.dp else 5.dp
        ), contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints(Modifier.widthIn(max = if (tv && tabs.size == 3) 570.dp else if (tv) 754.dp else if (top) 654.dp else 440.dp).fillMaxWidth()) {
            val inline = top && maxWidth >= 500.dp * fontScale
            Row(
                Modifier.fillMaxWidth().clip(shell)
                    .background(Brush.verticalGradient(listOf(AppColors.CardTop, AppColors.Navigation)))
                    .border(1.dp, AppColors.Accent.copy(alpha = .16f), shell)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEach { tab ->
                    // Keep the focus/interaction identity of Settings when Links
                    // appears or disappears before it in the dock.
                    key(tab) {
                        val target = Modifier.weight(1f).then(
                            if (tv && tab == HubTab.STORAGE) Modifier.focusRequester(storageFocus) else Modifier
                        )
                        HubNavItem(tab, current == tab, inline, tv, target, onSelect)
                    }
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
                HubRecentFeed(container.media.listCancellable(MediaCategory.RECENT, MediaSort.MODIFIED, limit = 16),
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
        recent = { compactPreview ->
            HubRecentItems(entries = recentFeed.entries, emptyLabel = recentFeed.message, tv = television, compactPreview = compactPreview,
                onOpen = { e -> if (e.isDirectory) nav.open(Routes.browser(e.path)) else nav.openFile(e, recentFeed.entries) },
                onShowAll = { nav.openSection(SectionId.RECENT) }, onDelete = { e -> fileOps.delete(listOf(e)) })
        },
        extra = { wide ->
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Local lane width, not physical display density; keep this preview compact in a Bento lane.
                val dense = wide && !television && maxWidth < 740.dp
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (dense) 8.dp else 12.dp)) {
                    RemovableStorageCards(dense = dense)
                    if (wide && !television && !links.isNullOrEmpty()) {
                        Text("Сохранённые ссылки", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                        // Identical visible link records shouldn't repeat in a dashboard preview.
                        // The stored collection is untouched and full list remains in the Links tab.
                        links.orEmpty().distinctBy { it.url.trim() to it.title.ifBlank { it.url }.trim() }
                            .take(if (dense) 2 else 4).chunked(2).forEach { pair ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    pair.forEach { link ->
                                        val shape = RoundedCornerShape(14.dp)
                                        val title = link.title.ifBlank { link.url }
                                        Row(Modifier.weight(1f).nexusMaterial(shape, NexusLayer.Tile).tvRemoteFocus(shape)
                                            .clickable(role = Role.Button) { openUrl(context, link.url) }
                                            .heightIn(min = 48.dp)
                                            .padding(horizontal = 10.dp, vertical = if (dense) 4.dp else 6.dp),
                                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            SiteIcon(link.url, iconsOn, large = !dense)
                                            Text(title, color = AppColors.TextPrimary, maxLines = if (dense) 1 else 2,
                                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                    if (pair.size == 1 && !dense) Spacer(Modifier.weight(1f))
                                }
                            }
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
    compactPreview: Boolean,
    onOpen: (FileEntry) -> Unit,
    onShowAll: () -> Unit,
    onDelete: (FileEntry) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (entries.isEmpty()) {
        Text(emptyLabel, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    entries.take(if (compactPreview) 3 else 4).forEach { entry ->
        key(entry.path) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val shape = RoundedCornerShape(12.dp)
                var focused by remember { mutableStateOf(false) }
                Row(Modifier.weight(1f).onFocusChanged { focused = it.isFocused }
                    .clip(shape).tvFocusOutline(focused, shape, colors.primary)
                    .clickable(role = Role.Button) { onOpen(entry) }.heightIn(min = 48.dp)
                    .padding(horizontal = 4.dp, vertical = if (compactPreview) 2.dp else 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(if (compactPreview) 30.dp else 36.dp).clip(RoundedCornerShape(8.dp)).background(colors.surface),
                        contentAlignment = Alignment.Center) {
                        KindBadge(entry.kind, if (compactPreview) 24.dp else 30.dp)
                        if (entry.kind == FileKind.IMAGE || entry.kind == FileKind.VIDEO)
                            AsyncImage(model = MediaThumb.of(entry), contentDescription = null, contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize())
                        if (entry.kind == FileKind.VIDEO)
                            Icon(Icons.Filled.PlayCircle, null, tint = Color.White, modifier = Modifier.size(19.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        // Pass the full original name to Text/semantics; only its drawing is ellipsized.
                        Text(entry.name, style = MaterialTheme.typography.bodyMedium, maxLines = if (compactPreview) 1 else 2,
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
    HubCard(title, subtitle, icon, modifier, false, onClick = onClick)

@Composable
private fun HubCard(title: String, subtitle: String, icon: ImageVector, modifier: Modifier, compact: Boolean, dense: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    val surface = if (dense) Modifier.nexusMaterial(shape, NexusLayer.Tile)
        else Modifier.clip(shape).background(AppColors.MatteCard).border(1.dp, AppColors.CardBorder, shape)
    Row(modifier.onFocusChanged { focused = it.isFocused }.then(surface)
        .tvFocusOutline(focused, shape, AppColors.Accent)
        .clickable(role = Role.Button, onClick = onClick).heightIn(min = if (compact) 58.dp else 88.dp)
        .padding(horizontal = if (dense) 12.dp else 16.dp, vertical = if (dense) 8.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (dense) 10.dp else 14.dp)) {
        Icon(icon, null, tint = if (dense) AppColors.Accent else Blue, modifier = Modifier.size(if (compact) 26.dp else 34.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (dense) 2.dp else 4.dp)) {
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
private fun RemovableStorageCards(dense: Boolean = false) {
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
            Icons.Filled.Storage, Modifier.fillMaxWidth(), compact = true, dense = dense) { nav.open(Routes.browser(volume.path)) }
    }
}
