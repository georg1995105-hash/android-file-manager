package io.personal.filemanager.ui.transfer

import androidx.compose.material.icons.Icons
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.outlined.*
import androidx.compose.foundation.border
import androidx.compose.ui.text.font.FontWeight

import androidx.compose.material.icons.filled.PlayCircle
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Size
import android.media.MediaMetadataRetriever
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.ui.focus.onFocusChanged
import io.personal.filemanager.ui.components.tvFileRemoteClick
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.withResumed
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.personal.filemanager.core.FileKind
import io.personal.filemanager.core.FileTypes
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.FileEntry
import io.personal.filemanager.data.transfer.TransferHistory
import io.personal.filemanager.ui.FileActions
import io.personal.filemanager.ui.LocalNavigator
import io.personal.filemanager.ui.appContainer
import io.personal.filemanager.ui.isTelevisionUi
import io.personal.filemanager.ui.components.KindBadge
import io.personal.filemanager.ui.components.kindIcon
import io.personal.filemanager.ui.components.MediaThumb
import io.personal.filemanager.ui.components.tvRemoteFocus
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class HistorySource(val file: FileEntry? = null, val uri: Uri? = null)

private fun readableSource(context: Context, record: TransferHistory.Entry): HistorySource? {
    val path = record.sourcePath.ifBlank { if (record.received) record.path else "" }
    if (path.isNotBlank() && (record.sourceUri.isBlank() || record.sourcePath.isNotBlank())) {
        val file = runCatching {
            File(path).takeIf { it.isAbsolute && it.absoluteFile == it.canonicalFile &&
                it.isFile && it.canRead() && it.length() == record.size &&
                (record.sourceModified == 0L || it.lastModified() == record.sourceModified) }
                ?.let { FileEntry.from(it) }
        }.getOrNull()
        if (file != null) return HistorySource(file = file)
    }
    val raw = record.sourceUri.takeIf { it.isNotBlank() } ?: return null
    val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
    if (uri.scheme != "content") return null
    val ok = runCatching {
        val resolver = context.contentResolver
        val size = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }
        // Opening the descriptor checks the current grant and catches stale provider URIs.
        resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
            (size ?: descriptor.length) == record.size
        } == true
    }.getOrDefault(false)
    return if (ok) HistorySource(uri = uri) else null
}

/** Two actual lists of the same durable journal. A legacy sent entry may not contain a source. */
@Composable
internal fun TransferReceivedPreview(history: TransferHistory, onOpenAll: () -> Unit) {
    val records by history.entries.collectAsStateWithLifecycle()
    val operationsVersion by appContainer().operations.version.collectAsStateWithLifecycle()
    var revision by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val received = records.filter { it.received }
    val receivedRows = received
    val chosen = received.filter { historyId(it) in selected }
    val visible = receivedRows
    val nav = LocalNavigator.current
    val origin = LocalLifecycleOwner.current
    var opening by remember(origin) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isTv = isTelevisionUi()
    var tvListMode by rememberSaveable { mutableStateOf(false) }
    var tvSelectMode by remember { mutableStateOf(false) }
    var inaccessible by remember { mutableStateOf<TransferHistory.Entry?>(null) }
    var locateTime by rememberSaveable { mutableStateOf<Long?>(null) }
    var locatePath by rememberSaveable { mutableStateOf<String?>(null) }
    var locateReceived by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var localLocate by rememberSaveable { mutableStateOf(false) }
    fun finding(): TransferHistory.Entry? = records.firstOrNull {
        it.time == locateTime && it.path == locatePath && it.received == locateReceived
    }
    fun rememberLookup(record: TransferHistory.Entry) {
        locateTime = record.time
        locatePath = record.path
        locateReceived = record.received
    }
    fun finishLookup() { locateTime = null; locatePath = null; locateReceived = null; localLocate = false }
    LifecycleResumeEffect(history) { revision++; onPauseOrDispose { } }
    val resolved by produceState<Map<TransferHistory.Entry, HistorySource>?>(null, visible, operationsVersion, revision) {
        value = null
        value = withContext(Dispatchers.IO) {
            visible.mapNotNull { record -> readableSource(context, record)?.let { record to it } }.toMap()
        }
    }
    val available = resolved.orEmpty()
    fun openSource(record: TransferHistory.Entry, source: HistorySource) {
        if (source.file != null) {
            nav.openFileFrom(origin, source.file, available.values.mapNotNull { it.file }.distinctBy { it.path })
        } else if (source.uri != null && nav.isFileOriginCurrent(origin) &&
            origin.lifecycle.currentState == Lifecycle.State.RESUMED) {
            FileActions.openContentUri(context, source.uri, FileActions.mimeOf(record.name))
        }
    }
    fun open(record: TransferHistory.Entry) {
        // Only one user open can be outstanding, and it belongs to this destination.
        // IO may complete after a system picker, Back, a new tab or Activity recreation.
        if (opening || !nav.isFileOriginCurrent(origin)) return
        opening = true
        scope.launch {
            try {
                val actual = withContext(Dispatchers.IO) { readableSource(context, record) }
                if (!nav.isFileOriginCurrent(origin)) return@launch
                origin.lifecycle.withResumed {
                    if (nav.isFileOriginCurrent(origin)) {
                        if (actual == null) { revision++; inaccessible = record }
                        else openSource(record, actual)
                    }
                }
            } finally { opening = false }
        }
    }
    val locator = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val record = finding()
        finishLookup()
        if (uri != null && record != null) scope.launch {
            val updated = try {
                withContext(Dispatchers.IO) { history.locate(record, uri) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                FileActions.toast(context, e.message ?: "Не удалось открыть выбранный файл")
                inaccessible = record
                return@launch
            }
            revision++
            open(updated)
        }
    }
    fun launchDocuments() {
        localLocate = false
        runCatching { locator.launch(arrayOf("*/*")) }.onFailure {
            // DocumentsUI is optional on televisions. The built-in file browser
            // remains available under its existing storage policy.
            localLocate = true
        }
    }
    if(localLocate) TransferFilesDialog(history, choose = { files ->
        val record = finding()
        finishLookup()
        if(record != null) {
            val picked = files.singleOrNull()
            if(picked == null) {
                inaccessible = record
                FileActions.toast(context, "Выберите один исходный файл")
            } else scope.launch {
                val updated = try {
                    withContext(Dispatchers.IO) { history.locateLocal(record, picked) }
                } catch(e: kotlinx.coroutines.CancellationException) { throw e }
                catch(e: Exception) {
                    inaccessible = record
                    FileActions.toast(context, e.message ?: "Не удалось открыть выбранный файл")
                    return@launch
                }
                revision++
                open(updated)
            }
        }
    }, close = ::finishLookup, openProvider = ::launchDocuments)
    fun toggle(record: TransferHistory.Entry) {
        val id = historyId(record)
        selected = if (id in selected) selected - id else selected + id
    }
    BackHandler(enabled = chosen.isNotEmpty() || (isTv && tvSelectMode)) {
        selected = emptySet()
        tvSelectMode = false
    }
    if (confirmDelete && chosen.isNotEmpty()) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Удалить файлы: ${chosen.size}?") },
        text = { Text("Файлы будут удалены с этого устройства без возможности восстановления.") },
        confirmButton = {
            TextButton(onClick = {
                val doomed = chosen
                confirmDelete = false
                selected = emptySet()
                tvSelectMode = false
                scope.launch {
                    val failed = withContext(Dispatchers.IO) { history.deleteReceived(doomed) }
                    revision++
                    if (failed > 0) FileActions.toast(context, "Не удалось безопасно удалить: $failed. Проверьте файлы в Хранилище.")
                }
            }, modifier = Modifier.tvRemoteFocus().testTag("transfer.received.delete.confirm")) { Text("Удалить") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }, modifier = Modifier.tvRemoteFocus()) { Text("Отмена") } })
    inaccessible?.let { record ->
        AlertDialog(onDismissRequest = { inaccessible = null },
            title = { Text("Файл недоступен") },
            text = { Text("Файл перемещён, удалён или недоступен. Можно найти его заново.") },
            confirmButton = {
                TextButton(onClick = {
                    inaccessible = null
                    rememberLookup(record)
                    if(isTv) localLocate = true else launchDocuments()
                }, modifier = Modifier.tvRemoteFocus()) { Text("Найти файл") }
            },
            dismissButton = { TextButton(onClick = { inaccessible = null }, modifier = Modifier.tvRemoteFocus()) { Text("Закрыть") } })
    }
    if (!isTv && androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp >= 600) {
        TabletReceivedDashboard(receivedRows, available, resolved != null, selected,
            open = ::open, toggle = ::toggle, clear = { selected = emptySet() },
            delete = { if (chosen.isNotEmpty()) confirmDelete = true })
        return
    }
    Column(Modifier.fillMaxWidth().testTag("transfer.recent"),
        verticalArrangement = Arrangement.spacedBy(if (isTv) 4.dp else 12.dp)) {
        if (!isTv && chosen.isNotEmpty()) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Выбрано: ${chosen.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { confirmDelete = true },
                modifier = Modifier.tvRemoteFocus().testTag("transfer.received.delete")) { Text("Удалить") }
            TextButton(onClick = { selected = emptySet() }, modifier = Modifier.tvRemoteFocus()) { Text("Отмена") }
        }
        HistorySection("Полученные файлы", "transfer.received", receivedRows, received.size, true,
            {}, available, isTv, { if (chosen.isEmpty() && !(isTv && tvSelectMode)) open(it) else toggle(it) }, selected, ::toggle,
            sourcesResolved = resolved != null,
            tvListMode = tvListMode,
            headerActions = {
                if (isTv) {
                    TextButton(onClick = { tvListMode = !tvListMode },
                        modifier = Modifier.tvRemoteFocus().testTag("transfer.received.layout")) {
                        Text(if (tvListMode) "Карточки" else "Список")
                    }
                    if (tvSelectMode || chosen.isNotEmpty()) {
                        Text("Выбрано: ${chosen.size}", style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { confirmDelete = true }, enabled = chosen.isNotEmpty(),
                            modifier = Modifier.tvRemoteFocus().testTag("transfer.received.delete")) { Text("Удалить") }
                        TextButton(onClick = { selected = emptySet(); tvSelectMode = false },
                            modifier = Modifier.tvRemoteFocus().testTag("transfer.received.selection.cancel")) { Text("Отмена") }
                    } else if (received.isNotEmpty()) {
                        TextButton(onClick = { tvSelectMode = true },
                            modifier = Modifier.tvRemoteFocus().testTag("transfer.received.selection")) { Text("Выбрать") }
                    }
                }
            })
    }
}

private fun historyId(record: TransferHistory.Entry) = "${record.time}.${record.path}"

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistorySection(
    label: String, tag: String, rows: List<TransferHistory.Entry>, count: Int, expanded: Boolean,
    toggle: () -> Unit, available: Map<TransferHistory.Entry,HistorySource>, isTv: Boolean,
    open: (TransferHistory.Entry)->Unit,
    selected: Set<String> = emptySet(),
    select: ((TransferHistory.Entry)->Unit)? = null,
    sourcesResolved: Boolean = false,
    tvListMode: Boolean = false,
    headerActions: @Composable RowScope.() -> Unit = {},
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth().then(if (isTv) Modifier.height(38.dp) else Modifier),
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f),
                style = if (isTv) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
            headerActions()
            if (select == null && count > 3) TextButton(onClick = toggle, modifier = Modifier.tvRemoteFocus().testTag(tag + ".all")) {
                Text(if (expanded) "Свернуть" else "Все ($count)")
            }
        }
        if (rows.isEmpty()) Text("Пока нет файлов", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (isTv && rows.isNotEmpty()) {
            if (tvListMode) TvReceivedHistoryList(tag, rows, available, open, selected, select, sourcesResolved)
            else TvReceivedHistoryRail(tag, rows, available, open, selected, select, sourcesResolved)
        } else rows.forEach { record -> key(historyId(record)) {
            var focused by remember { mutableStateOf(false) }
            val marked = historyId(record) in selected
            val onLong = select?.let { action -> { action(record) } }
            val source = available[record]
            val id = "${record.time}.${record.path}"
            val rowTag = "transfer.history." + (if(record.received) "received." else "sent.") + id
            // A missing file still has a useful action; an old history record is never silently discarded.
            val whenSent = remember(record.time, context.resources.configuration) {
                val value = java.util.Date(record.time)
                android.text.format.DateFormat.getDateFormat(context).format(value) + " " +
                    android.text.format.DateFormat.getTimeFormat(context).format(value)
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 72.dp)
                .background(if (marked) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent, shape)
                .onFocusChanged { focused = it.isFocused }
                .tvRemoteFocus(shape)
                .tvFileRemoteClick(isTv, { focused }, { open(record) }, onLong)
                .combinedClickable(role = Role.Button, onClick = { open(record) }, onLongClick = onLong)
                .testTag(rowTag).padding(horizontal = 4.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                val oldTag = source?.file?.takeIf { record.received }?.let { "transfer.received." + it.path }
                Box(if(oldTag == null) Modifier else Modifier.testTag(oldTag)) {
                    HistoryThumbnail(record, source, 56.dp, "transfer.history.preview." + id)
                }
                Column(Modifier.weight(1f)) {
                    Text(record.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium)
                    if (sourcesResolved && source == null) Text("Файл недоступен",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                    Text(listOf(record.peer, formatSize(record.size), whenSent)
                        .filter { it.isNotBlank() }.joinToString(" · "), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (marked) Text("✓", style = MaterialTheme.typography.titleLarge)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha=.45f))
        } }
    }
}

/** TV-only horizontal rail. Reuses the same resolved sources and open/delete behavior as the tablet rows. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvReceivedHistoryRail(
    tag: String, rows: List<TransferHistory.Entry>, available: Map<TransferHistory.Entry, HistorySource>,
    open: (TransferHistory.Entry) -> Unit, selected: Set<String>,
    select: ((TransferHistory.Entry) -> Unit)?, sourcesResolved: Boolean,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 850.dp) 5 else if (maxWidth >= 650.dp) 4 else 3
        val cardWidth = (maxWidth - 8.dp - 12.dp * (columns - 1)) / columns
        val previewHeight = minOf(92.dp, LocalConfiguration.current.screenHeightDp.dp * .156f)
        LazyRow(
            modifier = Modifier.fillMaxWidth().focusGroup().testTag("$tag.rail"),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(rows, key = { historyId(it) }) { record ->
                val shape = RoundedCornerShape(14.dp)
                val id = historyId(record)
                var focused by remember { mutableStateOf(false) }
                val marked = id in selected
                val source = available[record]
                val onLong = select?.let { action -> { action(record) } }
                Column(
                    Modifier.width(cardWidth)
                        .background(
                            if (marked) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = .84f), shape)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .60f), shape)
                        .onFocusChanged { focused = it.isFocused }
                        .tvRemoteFocus(shape)
                        // Keep the custom rounded D-pad outline, but clip the default interaction fill.
                        .clip(shape)
                        .tvFileRemoteClick(true, { focused }, { open(record) }, onLong)
                        .combinedClickable(role = Role.Button, onClick = { open(record) }, onLongClick = onLong)
                         .semantics { this.selected = marked }
                        .testTag("transfer.history.received.$id")
                        .padding(5.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val oldTag = source?.file?.let { "transfer.received." + it.path }
                    Box(if (oldTag == null) Modifier else Modifier.testTag(oldTag)) {
                        HistoryThumbnail(record, source, previewHeight, "transfer.history.preview.$id", wide = true)
                    }
                    Text(record.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val missing = sourcesResolved && source == null
                        Text(if (missing) "Файл недоступен" else formatSize(record.size), Modifier.weight(1f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (missing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        if (marked) Text("✓", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}

/** Compact TV-only vertical list in the same fixed bottom pane. D-pad scroll remains within the list. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvReceivedHistoryList(
    tag: String, rows: List<TransferHistory.Entry>, available: Map<TransferHistory.Entry, HistorySource>,
    open: (TransferHistory.Entry) -> Unit, selected: Set<String>,
    select: ((TransferHistory.Entry) -> Unit)?, sourcesResolved: Boolean,
) {
    LazyColumn(Modifier.fillMaxWidth().height(minOf(132.dp, LocalConfiguration.current.screenHeightDp.dp * .208f)).focusGroup().testTag("$tag.list"),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(rows, key = { historyId(it) }) { record ->
            val shape = RoundedCornerShape(12.dp)
            val id = historyId(record)
            val source = available[record]
            val marked = id in selected
            var focused by remember { mutableStateOf(false) }
            val onLong = select?.let { action -> { action(record) } }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .background(if (marked) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = .76f), shape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f), shape)
                .onFocusChanged { focused = it.isFocused }
                .tvRemoteFocus(shape)
                .clip(shape)
                .tvFileRemoteClick(true, { focused }, { open(record) }, onLong)
                .combinedClickable(role = Role.Button, onClick = { open(record) }, onLongClick = onLong)
                .semantics { this.selected = marked }
                .testTag("transfer.history.received.$id")
                .padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                val oldTag = source?.file?.let { "transfer.received." + it.path }
                Box(if (oldTag == null) Modifier else Modifier.testTag(oldTag)) {
                    HistoryThumbnail(record, source, 38.dp, "transfer.history.preview.$id", plainGlyph = true)
                }
                Text(record.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium)
                val missing = sourcesResolved && source == null
                Text(if (missing) "Файл недоступен" else formatSize(record.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (missing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (marked) Text("✓", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/** Only a coloured type glyph on TV; the received-file card/row is already the surface. */
@Composable
private fun HistoryKindGlyph(kind: FileKind, size: Dp, plain: Boolean) {
    if (!plain) {
        KindBadge(kind, size)
    } else {
        val (icon, tint) = kindIcon(kind)
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * .72f))
        }
    }
}

/** Real bounded media thumbnails, with the type glyph available on decode failure. */
@Composable
private fun HistoryThumbnail(record: TransferHistory.Entry, source: HistorySource?, size: Dp, tag: String,
    wide: Boolean = false, plainGlyph: Boolean = false) {
    val kind = FileTypes.kindOf(record.name, false)
    val context = LocalContext.current
    val media = kind == FileKind.IMAGE || kind == FileKind.VIDEO
    val shape = RoundedCornerShape(if (wide) 10.dp else size/4)
    val frame = if (wide) Modifier.fillMaxWidth().height(size) else Modifier.size(size)
    val plain = wide || plainGlyph
    val glyphSize = if (wide) minOf(56.dp, size) else size
    if (!media || source == null) {
        if (wide) Box(frame, contentAlignment = Alignment.Center) { HistoryKindGlyph(kind, glyphSize, plain) }
        else HistoryKindGlyph(kind, glyphSize, plain)
        return
    }
    Box(frame.clip(shape), contentAlignment = Alignment.Center) {
        KindBadge(kind, if (wide) 56.dp else size)
        if (source.file != null || kind == FileKind.IMAGE) {
            val model = source.file?.let { MediaThumb.of(it) } ?: source.uri
            var loaded by remember(model) { mutableStateOf(false) }
            AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop,
                onSuccess = { loaded = true }, onError = { loaded = false },
                modifier = Modifier.fillMaxSize().then(if(loaded) Modifier.testTag(tag) else Modifier))
            if (wide && kind == FileKind.VIDEO && loaded) {
                Icon(Icons.Filled.PlayCircle, contentDescription = null,
                    tint = androidx.compose.ui.graphics.Color.White.copy(alpha = .94f), modifier = Modifier.size(32.dp))
            }
        } else if (source.uri != null) {
            val bitmap by produceState<ImageBitmap?>(null, source.uri, record.time) {
                value = withContext(Dispatchers.IO) {
                    val bm = if(Build.VERSION.SDK_INT >= 29) runCatching {
                        context.contentResolver.loadThumbnail(source.uri, Size(144,144), null)
                    }.getOrNull() else null
                    val frame = bm ?: if (Build.VERSION.SDK_INT >= 27) runCatching {
                        MediaMetadataRetriever().let { retriever ->
                            try {
                                retriever.setDataSource(context, source.uri)
                                retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 144, 144)
                            } finally { retriever.release() }
                        }
                    }.getOrNull() else null
                    frame?.asImageBitmap()
                }
            }
            bitmap?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().testTag(tag)) }
            if (wide && kind == FileKind.VIDEO && bitmap != null) {
                Icon(Icons.Filled.PlayCircle, contentDescription = null,
                    tint = androidx.compose.ui.graphics.Color.White.copy(alpha = .94f), modifier = Modifier.size(32.dp))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabletReceivedDashboard(
    rows: List<TransferHistory.Entry>, available: Map<TransferHistory.Entry, HistorySource>,
    resolved: Boolean, selected: Set<String>, open: (TransferHistory.Entry) -> Unit,
    toggle: (TransferHistory.Entry) -> Unit, clear: () -> Unit, delete: () -> Unit,
) {
    val context = LocalContext.current
    var grid by rememberSaveable { mutableStateOf(false) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var limit by rememberSaveable { mutableIntStateOf(8) }
    val shape = RoundedCornerShape(14.dp)
    val inSelection = selecting || selected.isNotEmpty()
    BackHandler(enabled = inSelection) { selecting = false; clear() }
    Column(Modifier.fillMaxWidth().testTag("transfer.recent")) {
        Column(Modifier.fillMaxWidth().testTag("transfer.received"),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Полученные файлы", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold)
                val toggleDescription = if (grid) "Список" else "Сетка"
                Row(Modifier.clip(RoundedCornerShape(15.dp)).background(transferTileFill)
                    .testTag("transfer.received.layout")
                    .clickable(onClickLabel = toggleDescription, role = Role.Button) { grid = !grid }
                    .padding(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf(true, false).forEach { isGrid ->
                        Box(Modifier.size(width = 37.dp, height = 32.dp)
                            .background(if (grid == isGrid) transferAccent else Color.Transparent, RoundedCornerShape(13.dp)),
                            contentAlignment = Alignment.Center) {
                            Icon(if (isGrid) Icons.Outlined.GridView else Icons.Outlined.FormatListBulleted,
                                if (isGrid) "Сетка" else "Список", Modifier.size(19.dp),
                                tint = if (grid == isGrid) transferAccentInk else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val n = rows.size
                val form = if (n % 100 in 11..14) "файлов" else when(n % 10) {1 -> "файл"; in 2..4 -> "файла"; else -> "файлов"}
                Text(if (n == 0) "Пока нет файлов" else "$n $form", Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                if (rows.isNotEmpty()) {
                    if (inSelection) {
                        TextButton(enabled = selected.isNotEmpty(), onClick = { selecting = false; delete() },
                            modifier = Modifier.testTag("transfer.received.delete")) { Text("Удалить (${selected.size})") }
                        TextButton(onClick = { selecting = false; clear() }) { Text("Отмена") }
                    } else TextButton(onClick = { selecting = true }, modifier = Modifier.testTag("transfer.received.selection")) {
                        Text("Выбрать")
                    }
                }
            }
            if (rows.isNotEmpty()) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val cols = if (grid) (maxWidth / 188.dp).toInt().coerceIn(3, 4) else 1
                    val cellWidth = (maxWidth - 6.dp * (cols - 1)) / cols
                    val tileMediaHeight = ((cellWidth - 18.dp) * .60f).coerceIn(72.dp, 150.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        rows.take(limit).chunked(cols).forEach { group ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                group.forEach { entry ->
                                    val id = historyId(entry)
                                    key(id) {
                                        val source = available[entry]
                                        val marked = id in selected
                                        val tile = Modifier.weight(1f).clip(shape)
                                            .background(if (marked) MaterialTheme.colorScheme.secondaryContainer
                                                else transferTileFill)
                                            .border(1.dp, if (marked) transferAccent else transferHairline, shape)
                                            .combinedClickable(role = Role.Button,
                                                onClick = { if (inSelection) toggle(entry) else open(entry) },
                                                onLongClick = { selecting = true; toggle(entry) })
                                            .testTag("transfer.history.received." + id)
                                            .padding(horizontal = 9.dp, vertical = 6.dp)
                                        val title: @Composable () -> Unit = {
                                            Text((if (marked) "✓ " else "") + entry.name,
                                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2,
                                                overflow = TextOverflow.Ellipsis)
                                            val date = remember(entry.time, context.resources.configuration) {
                                                android.text.format.DateFormat.getDateFormat(context).format(java.util.Date(entry.time))
                                            }
                                            Text(if (resolved && source == null) "Файл недоступен" else formatSize(entry.size) + " · " + date,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        val preview: @Composable () -> Unit = {
                                            val file = source?.file
                                            val mediaFrame = if (grid) Modifier.fillMaxWidth() else Modifier.width(80.dp)
                                            Box(if (file == null) mediaFrame else mediaFrame.testTag("transfer.received." + file.path)) {
                                                HistoryThumbnail(entry, source, if (grid) tileMediaHeight else 58.dp,
                                                    "transfer.history.preview." + id, wide = true)
                                            }
                                        }
                                        if (grid) Column(tile, verticalArrangement = Arrangement.spacedBy(4.dp)) { preview(); title() }
                                        else Row(tile.heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            preview(); Column(Modifier.weight(1f)) { title() }; Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                                repeat(cols - group.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                if (rows.size > limit) TextButton(onClick = { limit += 12 },
                    modifier = Modifier.testTag("transfer.received.all")) { Text("Показать ещё") }
            }
        }
    }
}
