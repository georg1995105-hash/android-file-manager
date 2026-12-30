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
import io.personal.filemanager.ui.components.DateShown
import io.personal.filemanager.ui.components.FileRow
import io.personal.filemanager.ui.components.GridCell
import io.personal.filemanager.ui.components.SelectionState
import io.personal.filemanager.ui.components.FileActionsSheet
import io.personal.filemanager.ui.components.FileDetailsSheet
import io.personal.filemanager.ui.components.rememberFileView
import io.personal.filemanager.ui.components.StorageRecentLayoutSwitch
import io.personal.filemanager.data.settings.FileViewMode
import androidx.activity.compose.BackHandler
import io.personal.filemanager.ui.components.MediaThumb
import io.personal.filemanager.ui.components.KindBadge
import androidx.compose.ui.layout.ContentScale
import io.personal.filemanager.data.MediaCategory
import io.personal.filemanager.data.MediaSort
import io.personal.filemanager.core.FileKind
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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

/** Only TV changes visual order. Keep the existing Home/back stack and the TV Links preference. */
internal fun hubTabsForDevice(tv: Boolean, showLinks: Boolean): List<HubTab> {
    if (!tv) return HubTab.entries
    return listOf(HubTab.TRANSFER, HubTab.STORAGE) +
        HubTab.entries.filter { it != HubTab.STORAGE && it != HubTab.TRANSFER && (showLinks || it != HubTab.LINKS) }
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
    val television = isTelevisionUi()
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
    // A compact phone card keeps the count and size visible even at zero.
    // Unknown/unavailable media is not mislabeled as empty.
    val phoneSummary = !television && LocalConfiguration.current.smallestScreenWidthDp < 600
    val receivedLabel = receivedSummary?.takeIf { it.first > 0 || phoneSummary }
        ?.let { "${it.first} · ${formatSize(it.second)}" } ?: if (phoneSummary) "…" else ""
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
    val largeDevice = television || androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp >= 600
    val recentFeed by produceState(HubRecentFeed(), revision, opsVersion, largeDevice) {
        if (largeDevice) return@produceState
        value = withContext(Dispatchers.IO) {
            if (!container.storage.hasAllFilesAccess()) HubRecentFeed(message = "Нет доступа к файлам устройства")
            else try {
                HubRecentFeed(container.media.listCancellable(MediaCategory.RECENT, MediaSort.MODIFIED, limit = 16),
                    message = "Недавних файлов пока нет")
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
              catch (_: Exception) { HubRecentFeed(message = "Не удалось прочитать список файлов") }
        }
    }
    val recentView = rememberFileView(MediaCategory.RECENT.name)
    StorageDashboard(
        television = television, storage = storageStats, receivedLabel = receivedLabel,
        onFiles = { nav.open(Routes.LOCAL_FILES) },
        onSend = { nav.open(Routes.transfer(receive = false)) },
        onStartReceive = { nav.open(Routes.transfer(receive = true)) },
        onReceive = openReceived,
        onCloud = { nav.open(Routes.CLOUD) },
        onSearch = { nav.openSearch() },
        onRecent = { nav.openSection(SectionId.RECENT) },
        recentControls = { StorageRecentLayoutSwitch(recentView, "home-recent-layout") },
        recent = { compactPreview ->
            HubRecentItems(entries = recentFeed.entries, emptyLabel = recentFeed.message, tv = television, compactPreview = compactPreview,
                onOpen = { e -> if (e.isDirectory) nav.open(Routes.browser(e.path)) else nav.openFile(e, recentFeed.entries) },
                onShowAll = { nav.openSection(SectionId.RECENT) }, onDelete = fileOps::delete,
                grid = recentView.mode == FileViewMode.GRID, columns = recentView.columns)
        },

    )
}

private data class HubRecentFeed(val entries: List<FileEntry> = emptyList(), val message: String = "Читаем список…")

@Composable
internal fun HubRecentItems(
    entries: List<FileEntry>,
    emptyLabel: String,
    tv: Boolean,
    compactPreview: Boolean,
    onOpen: (FileEntry) -> Unit,
    onShowAll: () -> Unit,
    onDelete: (List<FileEntry>) -> Unit,
    grid: Boolean,
    columns: Int,
) {
    // Home is inside a scrolling dashboard: lay out its small preview directly,
    // using the same real row/grid, selection policy and file operations as full RECENT.
    val visible = remember(entries, compactPreview) { entries.distinctBy { it.path }.take(if (compactPreview) 3 else 4) }
    val paths = remember(visible) { visible.map { it.path } }
    val selection = remember { SelectionState() }
    var menu by remember { mutableStateOf<FileEntry?>(null) }
    var details by remember { mutableStateOf<FileEntry?>(null) }
    LaunchedEffect(paths) { selection.reconcile(paths) }
    BackHandler(enabled = selection.active) { selection.clear() }
    if (selection.active) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Выбрано: ${selection.paths.size}", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = { onDelete(visible.filter { it.path in selection.paths }) }) { Text("Удалить") }
            TextButton(onClick = selection::clear) { Text("Отмена") }
        }
    }
    if (visible.isEmpty()) Text(emptyLabel, style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    val span = if (grid) columns.coerceAtLeast(1) else 1
    visible.chunked(span).forEach { group ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            group.forEach { entry ->
                key(entry.path) {
                    val open: () -> Unit = { if (!selection.tap(entry.path, paths)) onOpen(entry) }
                    val hold: () -> Unit = { selection.begin(entry.path, paths) }
                    val cell = Modifier.weight(1f).testTag("home-recent-file-${entry.path}")
                    if (grid) GridCell(entry, entry.path in selection.paths, selection.active,
                        DateShown.RECENT, open, hold, cell)
                    else FileRow(entry, DateShown.RECENT, entry.path in selection.paths, selection.active,
                        open, hold, { menu = entry }, modifier = cell, largeTvRow = tv)
                }
            }
            repeat(span - group.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    TextButton(onClick = onShowAll, modifier = Modifier.tvRemoteFocus()) { Text("Все недавние файлы") }
    menu?.let { e -> FileActionsSheet(e, { menu = null }, { onOpen(e) },
        { selection.begin(e.path, paths) }, { details = e }) }
    details?.let { FileDetailsSheet(it) { details = null } }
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
