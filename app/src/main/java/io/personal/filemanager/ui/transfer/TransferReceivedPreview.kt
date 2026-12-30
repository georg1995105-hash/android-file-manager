package io.personal.filemanager.ui.transfer

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Size
import android.media.MediaMetadataRetriever
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.ui.focus.onFocusChanged
import io.personal.filemanager.ui.components.tvFileRemoteClick
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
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
    var sentExpanded by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val sent = records.filterNot { it.received }
    val received = records.filter { it.received }
    val sentRows = if (sentExpanded) sent else sent.take(3)
    val receivedRows = received
    val chosen = received.filter { historyId(it) in selected }
    val visible = sentRows + receivedRows
    val nav = LocalNavigator.current
    val origin = LocalLifecycleOwner.current
    var opening by remember(origin) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isTv = isTelevisionUi()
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
    val available by produceState<Map<TransferHistory.Entry, HistorySource>>(emptyMap(), visible, operationsVersion, revision) {
        value = withContext(Dispatchers.IO) {
            visible.mapNotNull { record -> readableSource(context, record)?.let { record to it } }.toMap()
        }
    }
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
    BackHandler(enabled = chosen.isNotEmpty()) { selected = emptySet() }
    if (confirmDelete && chosen.isNotEmpty()) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Удалить файлы: ${chosen.size}?") },
        text = { Text("Файлы будут удалены с этого устройства без возможности восстановления.") },
        confirmButton = {
            TextButton(onClick = {
                val doomed = chosen
                confirmDelete = false
                selected = emptySet()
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
            text = { Text("Исходный файл перемещён, удалён или Android больше не даёт к нему доступа. Запись истории сохранена. Можно выбрать исходный файл заново.") },
            confirmButton = {
                TextButton(onClick = {
                    inaccessible = null
                    rememberLookup(record)
                    if(isTv) localLocate = true else launchDocuments()
                }, modifier = Modifier.tvRemoteFocus()) { Text("Найти файл") }
            },
            dismissButton = { TextButton(onClick = { inaccessible = null }, modifier = Modifier.tvRemoteFocus()) { Text("Закрыть") } })
    }
    Column(Modifier.fillMaxWidth().testTag("transfer.recent"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HistorySection("Отправленные файлы", "transfer.sent", sentRows, sent.size, sentExpanded,
            { sentExpanded = !sentExpanded }, available, isTv, ::open)
        if (chosen.isNotEmpty()) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Выбрано: ${chosen.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { confirmDelete = true },
                modifier = Modifier.tvRemoteFocus().testTag("transfer.received.delete")) { Text("Удалить") }
            TextButton(onClick = { selected = emptySet() }, modifier = Modifier.tvRemoteFocus()) { Text("Отмена") }
        }
        HistorySection("Полученные файлы", "transfer.received", receivedRows, received.size, true,
            {}, available, isTv, { if (chosen.isEmpty()) open(it) else toggle(it) }, selected, ::toggle)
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
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (select == null && count > 3) TextButton(onClick = toggle, modifier = Modifier.tvRemoteFocus().testTag(tag + ".all")) {
                Text(if (expanded) "Свернуть" else "Все ($count)")
            }
        }
        if (rows.isEmpty()) Text("Пока нет файлов", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        rows.forEach { record -> key(historyId(record)) {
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

/** Real bounded media thumbnails, with the type glyph available on decode failure. */
@Composable
private fun HistoryThumbnail(record: TransferHistory.Entry, source: HistorySource?, size: Dp, tag: String) {
    val kind = FileTypes.kindOf(record.name, false)
    val context = LocalContext.current
    val media = kind == FileKind.IMAGE || kind == FileKind.VIDEO
    val shape = RoundedCornerShape(size/4)
    if (!media || source == null) {
        KindBadge(kind, size)
        return
    }
    Box(Modifier.size(size).clip(shape)) {
        KindBadge(kind, size)
        if (source.file != null || kind == FileKind.IMAGE) {
            val model = source.file?.let { MediaThumb.of(it) } ?: source.uri
            var loaded by remember(model) { mutableStateOf(false) }
            AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop,
                onSuccess = { loaded = true }, onError = { loaded = false },
                modifier = Modifier.fillMaxSize().then(if(loaded) Modifier.testTag(tag) else Modifier))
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
        }
    }
}
