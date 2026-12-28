package io.personal.filemanager.ui.transfer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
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
import io.personal.filemanager.ui.isTelevisionUi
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
internal fun TransferReceivedPreview(history: TransferHistory, onOpenAll: () -> Unit) {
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
    fun open(entry: FileEntry) {
        scope.launch {
            val actual = withContext(Dispatchers.IO) { readableReceived(entry.path) }
            // The verification above is IO, while these effects belong to
            // the main-thread composition and Android navigation controller.
            withContext(Dispatchers.Main.immediate) {
                if (actual == null) {
                    revision++
                    FileActions.toast(context, "Файл недоступен")
                } else nav.openFile(actual, files)
            }
        }
    }
    val isTv = isTelevisionUi()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Полученные файлы", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (files.size > 3) {
            Box(Modifier.testTag("transfer.received.all").tvRemoteFocus(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClick = onOpenAll)
                .heightIn(min = 44.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center) {
                Text("Все файлы", style = MaterialTheme.typography.labelLarge, color = AppColors.TextPrimary)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val preview = files.take(3)
        val horizontal = maxWidth >= 700.dp
        if (horizontal) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                preview.forEach { entry ->
                    key(entry.path) {
                        ReceivedRow(entry, "transfer.received."+entry.path, Modifier.weight(1f),
                            isTv = isTv) { open(entry) }
                    }
                }
                repeat(3-preview.size) { Spacer(Modifier.weight(1f)) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                preview.forEach { entry ->
                    key(entry.path) { ReceivedRow(entry, "transfer.received."+entry.path,
                        Modifier.fillMaxWidth(), isTv = isTv) { open(entry) } }
                }
            }
        }
    }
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
private fun ReceivedRow(entry: FileEntry, tag: String, modifier: Modifier, isTv: Boolean, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(17.dp)
    Row(modifier.heightIn(min = if (isTv) 88.dp else 76.dp)
        .nexusMaterial(shape, NexusLayer.Tile).tvRemoteFocus(shape)
        .testTag(tag).clickable(role = Role.Button, onClick = onOpen).padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        ReceivedThumbnail(entry, if (isTv) 64.dp else 56.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(formatSize(entry.size), style = MaterialTheme.typography.labelMedium, color = AppColors.TextSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
