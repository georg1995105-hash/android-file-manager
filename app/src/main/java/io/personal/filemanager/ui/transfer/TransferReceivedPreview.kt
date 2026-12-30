package io.personal.filemanager.ui.transfer

import androidx.compose.material.icons.Icons
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.outlined.*
import androidx.compose.foundation.border
import androidx.compose.ui.text.font.FontWeight

import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalDensity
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
internal fun TransferReceivedPreview(
    history: TransferHistory, onOpenAll: () -> Unit,
    standalone: Boolean = false, onVerifyApk: ((TransferHistory.Entry) -> Unit)? = null,
) {
    val records by history.entries.collectAsStateWithLifecycle()
    val operationsVersion by appContainer().operations.version.collectAsStateWithLifecycle()
    var revision by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var deleteRequest by remember { mutableStateOf<List<TransferHistory.Entry>?>(null) }
    var recordOnly by remember { mutableStateOf(emptySet<TransferHistory.Entry>()) }
    val received = records.filter { it.received }
    val receivedRows = received
    val chosen = received.filter { historyId(it) in selected }
    val visible = if (standalone) records else receivedRows
    val nav = LocalNavigator.current
    val origin = LocalLifecycleOwner.current
    var opening by remember(origin) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isTv = isTelevisionUi()
    val tvRail = isTv && !standalone
    val layoutPrefs = remember(context) { context.getSharedPreferences("transfer-ui", Context.MODE_PRIVATE) }
    val layoutKey = "receivedGrid." + when {
        standalone -> "history"
        tvRail -> "tv"
        else -> "tablet"
    }
    var grid by rememberSaveable(layoutKey) { mutableStateOf(layoutPrefs.getBoolean(layoutKey, tvRail)) }
    var limit by rememberSaveable { mutableIntStateOf(8) }
    var sentLimit by rememberSaveable { mutableIntStateOf(8) }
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
            nav.openFileFrom(origin, source.file, available.filterKeys { it.received == record.received }.values.mapNotNull { it.file }.distinctBy { it.path })
        } else if (source.uri != null && nav.isFileOriginCurrent(origin) &&
            origin.lifecycle.currentState == Lifecycle.State.RESUMED) {
            FileActions.openContentUri(context, source.uri, FileActions.mimeOf(record.name))
        }
    }
    fun open(record: TransferHistory.Entry) {
        // Only one user open can be outstanding, and it belongs to this destination.
        // IO may complete after a system picker, Back, a new tab or Activity recreation.
        if (opening || !nav.isFileOriginCurrent(origin)) return
        if (record.installable && onVerifyApk != null) {
            onVerifyApk(record)
            return
        }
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
    LaunchedEffect(receivedRows) {
        selected = selected.intersect(receivedRows.map(::historyId).toSet())
    }
    fun requestDelete(items: List<TransferHistory.Entry>) {
        if (items.isEmpty()) return
        deleteRequest = items
        // Explicit record-only removal when an old receive is no longer readable.
        // Never attempt to remove the separately located source or a replacement.
        recordOnly = if (resolved == null) emptySet()
            else items.filter { available[it] == null }.toSet()
    }
    BackHandler(enabled = selected.isNotEmpty() && deleteRequest == null) {
        selected = emptySet()
    }
    deleteRequest?.let { doomed ->
        val onlyRecords = doomed.filter { it in recordOnly }
        val files = doomed.filterNot { it in recordOnly }
        AlertDialog(
            onDismissRequest = { deleteRequest = null },
            title = { Text(if (files.isEmpty()) "Удалить записи: ${doomed.size}?" else "Удалить файлы: ${files.size}?") },
            text = { Text(when {
                files.isEmpty() -> "Недоступные записи будут удалены из истории. Файлы не затрагиваются."
                onlyRecords.isNotEmpty() -> "Доступные полученные файлы будут удалены. Недоступные записи будут удалены только из истории."
                else -> "Полученные файлы будут удалены с этого устройства без возможности восстановления."
            }) },
            confirmButton = {
                TextButton(onClick = {
                    deleteRequest = null
                    selected = emptySet()
                    scope.launch {
                        val failed = withContext(Dispatchers.IO) {
                            val failedFiles = history.deleteReceived(files)
                            failedFiles + history.removeReceivedHistoryRows(onlyRecords)
                        }
                        revision++
                        if (failed > 0) FileActions.toast(context, "Не удалось безопасно удалить: $failed. Проверьте файлы в Хранилище.")
                    }
                }, modifier = Modifier.tvRemoteFocus().testTag("transfer.received.delete.confirm")) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { deleteRequest = null }, modifier = Modifier.tvRemoteFocus()) { Text("Отмена") } },
        )
    }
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
    Column((if (tvRail) Modifier.fillMaxSize() else Modifier.fillMaxWidth()).testTag("transfer.recent"),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Column((if (tvRail) Modifier.fillMaxSize() else Modifier.fillMaxWidth()).testTag("transfer.received"),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            ReceivedHeader(grid, { grid = it; layoutPrefs.edit().putBoolean(layoutKey, it).apply() }, selected.size, isTv,
                onDelete = { requestDelete(chosen) }, onCancel = { selected = emptySet() })
            if (receivedRows.isEmpty()) Text("Пока нет файлов", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else if (tvRail) {
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    if (grid) TvReceivedHistoryRail(receivedRows, available, selected, resolved != null,
                        click = { if (selected.isEmpty()) open(it) else toggle(it) }, hold = ::toggle)
                    else LazyColumn(Modifier.fillMaxSize().focusGroup().testTag("transfer.received.list"),
                        contentPadding = PaddingValues(bottom = 5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(receivedRows, key = { historyId(it) }) { row ->
                            ReceivedListRow(row, available[row], resolved != null, historyId(row) in selected,
                                selected.isNotEmpty(), true, onClick = { if (selected.isEmpty()) open(row) else toggle(row) },
                                onLong = { toggle(row) }, onDelete = { requestDelete(listOf(row)) })
                        }
                    }
                }
            } else {
                if (grid) BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val cols = (maxWidth / 154.dp).toInt().coerceIn(2, 4)
                    val w = (maxWidth - 6.dp * (cols - 1)) / cols
                    val h = ((w - 12.dp) * .60f).coerceIn(64.dp, 150.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        receivedRows.take(limit).chunked(cols).forEach { group ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                group.forEach { row -> key(historyId(row)) {
                                    ReceivedTile(row, available[row], resolved != null, historyId(row) in selected,
                                        Modifier.weight(1f), h, isTv, false,
                                        onClick = { if (selected.isEmpty()) open(row) else toggle(row) },
                                        onLong = { toggle(row) })
                                } }
                                repeat(cols - group.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                } else Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    receivedRows.take(limit).forEach { row -> key(historyId(row)) {
                        ReceivedListRow(row, available[row], resolved != null, historyId(row) in selected,
                            selected.isNotEmpty(), isTv, onClick = { if (selected.isEmpty()) open(row) else toggle(row) },
                            onLong = { toggle(row) }, onDelete = { requestDelete(listOf(row)) })
                    } }
                }
                if (receivedRows.size > limit) TextButton(onClick = { limit += 12 },
                    modifier = Modifier.testTag("transfer.received.all").tvRemoteFocus()) { Text("Показать ещё") }
            }
        }
        // The separate history destination preserves sent originals and allows
        // preview/open without offering deletion of the sender's source.
        if (standalone) {
            val sent = records.filterNot { it.received }
            if (sent.isNotEmpty()) Column(Modifier.fillMaxWidth().testTag("transfer.sent"),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Отправленные файлы", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                sent.take(sentLimit).forEach { row -> key(historyId(row)) {
                    ReceivedListRow(row, available[row], resolved != null, false, false, isTv,
                        onClick = { open(row) }, onLong = null, onDelete = null)
                } }
                if (sent.size > sentLimit) TextButton(onClick = { sentLimit += 12 },
                    modifier = Modifier.tvRemoteFocus()) { Text("Показать ещё") }
            }
        }
    }
}

private fun historyId(record: TransferHistory.Entry) = "${record.time}.${record.path}"

@Composable
private fun ReceivedHeader(grid: Boolean, setGrid: (Boolean) -> Unit, count: Int, tv: Boolean,
    onDelete: () -> Unit, onCancel: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = if (tv) 40.dp else 42.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (count == 0) "Полученные файлы" else "Выбрано: $count",
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = if (tv) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold)
        if (count > 0) {
            TextButton(onClick = onDelete, modifier = Modifier.tvRemoteFocus().testTag("transfer.received.delete")) {
                Text("Удалить")
            }
            TextButton(onClick = onCancel, modifier = Modifier.tvRemoteFocus()
                .testTag("transfer.received.selection.cancel")) { Text("Отмена") }
        } else FileLayoutSwitch(grid, setGrid, "transfer.received.layout", tv)
    }
}

/** Single layout selector shared by received history and both recent-storage destinations. */
@Composable
internal fun FileLayoutSwitch(grid: Boolean, setGrid: (Boolean) -> Unit, tag: String,
    tv: Boolean = isTelevisionUi(), modifier: Modifier = Modifier) {
    Row(modifier.clip(RoundedCornerShape(15.dp)).background(transferTileFill)
        .testTag(tag).padding(2.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(true, false).forEach { wantGrid ->
            val shape = RoundedCornerShape(12.dp)
            val label = if (wantGrid) "Сетка" else "Список"
            Box(Modifier.size(width = if (tv) 44.dp else 43.dp, height = if (tv) 35.dp else 40.dp)
                .tvRemoteFocus(shape).clip(shape).background(if (grid == wantGrid) transferAccent else Color.Transparent)
                .semantics { selected = grid == wantGrid }
                .testTag(tag + if (wantGrid) ".grid" else ".list")
                .clickable(role = Role.RadioButton, onClickLabel = label) { setGrid(wantGrid) },
                contentAlignment = Alignment.Center) {
                Icon(if (wantGrid) Icons.Outlined.GridView else Icons.Outlined.FormatListBulleted,
                    label, Modifier.size(21.dp), tint = if (grid == wantGrid) transferAccentInk
                        else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun receivedDate(record: TransferHistory.Entry): String {
    val context = LocalContext.current
    return remember(record.time, context.resources.configuration) {
        val date = java.util.Date(record.time)
        android.text.format.DateFormat.getDateFormat(context).format(date) + " " +
            android.text.format.DateFormat.getTimeFormat(context).format(date)
    }
}

/** Real thumbnail, two text lines, separate trash target. This follows the file-list visual treatment. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReceivedListRow(record: TransferHistory.Entry, source: HistorySource?, sourcesResolved: Boolean,
    marked: Boolean, choosing: Boolean, isTv: Boolean,
    onClick: () -> Unit, onLong: (() -> Unit)?, onDelete: (() -> Unit)?) {
    val id = historyId(record)
    val shape = RoundedCornerShape(12.dp)
    val rowFocus = remember(id) { FocusRequester() }
    val deleteFocus = remember(id) { FocusRequester() }
    var focused by remember(id) { mutableStateOf(false) }
    val right = if (isTv && !choosing && onDelete != null) Modifier.focusRequester(rowFocus)
        .focusProperties { this.right = deleteFocus } else Modifier
    Row(Modifier.fillMaxWidth().clip(shape).background(if (marked)
        MaterialTheme.colorScheme.secondaryContainer else Color.Transparent),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).then(right).onFocusChanged { focused = it.isFocused }
            .tvRemoteFocus(shape).clip(shape).tvFileRemoteClick(isTv, { focused }, onClick, onLong)
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLong)
            .semantics { selected = marked }.testTag("transfer.history." + (if(record.received) "received." else "sent.") + id)
            .padding(start = 8.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val tag = if (record.received) source?.file?.let { "transfer.received." + it.path } else null
            Box(if (tag == null) Modifier else Modifier.testTag(tag)) {
                HistoryThumbnail(record, source, if (isTv) 46.dp else 48.dp,
                    "transfer.history.preview.$id", plainGlyph = true)
            }
            Column(Modifier.weight(1f)) {
                Text(record.name, Modifier.testTag("transfer.history.title.$id"), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = if (isTv) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge)
                Text(receivedDate(record) + " · " + formatSize(record.size),
                    Modifier.testTag("transfer.history.metadata.$id"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (sourcesResolved && source == null) Text("Файл недоступен", maxLines = 1,
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
            if (choosing) Icon(if (marked) Icons.Outlined.CheckCircle else Icons.Outlined.Circle,
                if (marked) "Выбрано" else "Не выбрано", Modifier.size(22.dp),
                tint = if (marked) transferAccent else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!choosing && onDelete != null) {
            val left = if (isTv) Modifier.focusRequester(deleteFocus).focusProperties {
                this.left = rowFocus
            } else Modifier
            IconButton(onClick = onDelete, modifier = left.tvRemoteFocus(RoundedCornerShape(10.dp))
                .testTag("transfer.history.trash.$id")) {
                Icon(Icons.Filled.Delete, "Удалить «${record.name}»", Modifier.size(22.dp))
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .38f))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReceivedTile(record: TransferHistory.Entry, source: HistorySource?, resolved: Boolean,
    marked: Boolean, modifier: Modifier, previewHeight: Dp, isTv: Boolean, compact: Boolean,
    onClick: () -> Unit, onLong: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val id = historyId(record)
    var focused by remember(id) { mutableStateOf(false) }
    val missing = resolved && source == null
    Column(modifier.background(if (marked) MaterialTheme.colorScheme.secondaryContainer else transferTileFill, shape)
        .border(1.dp, if (marked) transferAccent else transferHairline, shape)
        .onFocusChanged { focused = it.isFocused }.tvRemoteFocus(shape).clip(shape)
        .tvFileRemoteClick(isTv, { focused }, onClick, onLong)
        .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLong)
        .semantics { selected = marked }.testTag("transfer.history.received.$id")
        .padding(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val pathTag = source?.file?.let { "transfer.received." + it.path }
        Box(if (pathTag == null) Modifier else Modifier.testTag(pathTag)) {
            HistoryThumbnail(record, source, previewHeight, "transfer.history.preview.$id", wide = true)
        }
        Text(record.name, Modifier.testTag("transfer.history.title.$id"), maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(formatSize(record.size) + if (missing) " · Нет файла" else if (compact) "" else " · " + receivedDate(record),
                Modifier.weight(1f).testTag("transfer.history.metadata.$id"), maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = if (missing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            if (marked) Text("✓", style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Allocate the card from the actual footer viewport, not total screen height. Larger text gets scroll space. */
@Composable
private fun TvReceivedHistoryRail(rows: List<TransferHistory.Entry>, available: Map<TransferHistory.Entry, HistorySource>,
    selected: Set<String>, resolved: Boolean, click: (TransferHistory.Entry) -> Unit, hold: (TransferHistory.Entry) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cols = if (maxWidth >= 850.dp) 5 else if (maxWidth >= 650.dp) 4 else 3
        val width = (maxWidth - 8.dp - 10.dp * (cols - 1)) / cols
        val scale = LocalDensity.current.fontScale
        val textBudget = ((MaterialTheme.typography.titleSmall.lineHeight.value +
            MaterialTheme.typography.bodySmall.lineHeight.value) * scale).dp + 27.dp
        // At tiny/large-text viewports scroll only this footer rather than clipping the name or metadata.
        val railHeight = maxOf(maxHeight, textBudget + 28.dp)
        val mediaHeight = (railHeight - textBudget).coerceIn(24.dp, 92.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            LazyRow(Modifier.fillMaxWidth().height(railHeight).focusGroup().testTag("transfer.received.rail"),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(rows, key = ::historyId) { row ->
                    ReceivedTile(row, available[row], resolved, historyId(row) in selected,
                        Modifier.width(width), mediaHeight, true, true,
                        onClick = { click(row) }, onLong = { hold(row) })
                }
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
