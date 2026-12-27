package io.personal.filemanager.ui.transfer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.filemanager.core.FileKind
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.FileEntry
import io.personal.filemanager.data.transfer.TransferHistory
import io.personal.filemanager.ui.FileActions
import io.personal.filemanager.ui.LocalNavigator
import io.personal.filemanager.ui.appContainer
import io.personal.filemanager.ui.components.FileThumbnail
import io.personal.filemanager.ui.components.KindBadge
import io.personal.filemanager.ui.components.tvRemoteFocus
import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.ui.theme.NexusLayer
import io.personal.filemanager.ui.theme.nexusMaterial
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** History publishes real receives only after the completed file is durable. No directory scan/store. */
@Composable
internal fun TransferReceivedPreview(history: TransferHistory) {
    val records by history.entries.collectAsStateWithLifecycle()
    val operationsVersion by appContainer().operations.version.collectAsStateWithLifecycle()
    var revision by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(history) {
        revision++
        onPauseOrDispose { }
    }
    val files by produceState(emptyList<FileEntry>(), records, operationsVersion, revision) {
        value = withContext(Dispatchers.IO) {
            records.asSequence().filter { it.received }.distinctBy { it.path }
                .mapNotNull { record -> readableReceived(record.path) }.toList()
        }
    }
    if (files.isEmpty()) return
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAll by remember { mutableStateOf(false) }
    fun open(entry: FileEntry) {
        showAll = false
        scope.launch {
            val actual = withContext(Dispatchers.IO) { readableReceived(entry.path) }
            if (actual == null) {
                revision++
                FileActions.toast(context, "Файл недоступен")
            } else nav.openFile(actual, files)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Полученные файлы", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (files.size > 3) TextButton(onClick = { showAll = true },
            modifier = Modifier.tvRemoteFocus().testTag("transfer.received.all")) { Text("Все") }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val shape = RoundedCornerShape(17.dp)
        val horizontal = maxWidth >= 450.dp
        val preview = files.take(3)
        if (horizontal) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                preview.forEach { entry ->
                    key(entry.path) {
                        Column(Modifier.weight(1f).fillMaxHeight()
                            .nexusMaterial(shape, NexusLayer.Tile).tvRemoteFocus(shape)
                            .testTag("transfer.received."+entry.path)
                            .clickable(role = Role.Button) { open(entry) }.padding(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ReceivedThumbnail(entry, 96.dp)
                            Text(entry.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            Text(formatSize(entry.size), color = AppColors.TextSecondary,
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                repeat(3-preview.size) { Spacer(Modifier.weight(1f)) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                preview.forEach { entry -> key(entry.path) { ReceivedRow(entry, "transfer.received."+entry.path) { open(entry) } } }
            }
        }
    }
    if (showAll) AlertDialog(onDismissRequest = { showAll = false },
        title = { Text("Полученные файлы") },
        text = { LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(files, key = { it.path }) { entry ->
                ReceivedRow(entry, "transfer.received.full."+entry.path) { open(entry) }
            }
        } },
        confirmButton = { TextButton(onClick = { showAll = false }, modifier = Modifier.tvRemoteFocus()) { Text("Закрыть") } })
}

private fun readableReceived(path: String): FileEntry? = runCatching {
    val file = File(path)
    if (file.absoluteFile == file.canonicalFile && file.isFile && file.canRead()) FileEntry.from(file) else null
}.getOrNull()

@Composable
private fun ReceivedThumbnail(entry: FileEntry, size: androidx.compose.ui.unit.Dp) {
    if (entry.kind == FileKind.IMAGE || entry.kind == FileKind.VIDEO) FileThumbnail(entry, size)
    else KindBadge(entry.kind, size)
}

@Composable
private fun ReceivedRow(entry: FileEntry, tag: String, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(17.dp)
    Row(Modifier.fillMaxWidth().nexusMaterial(shape, NexusLayer.Tile).tvRemoteFocus(shape)
        .testTag(tag).clickable(role = Role.Button, onClick = onOpen).padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        ReceivedThumbnail(entry, 64.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(entry.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(formatSize(entry.size), style = MaterialTheme.typography.labelMedium, color = AppColors.TextSecondary)
        }
    }
}
