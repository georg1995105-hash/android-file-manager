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

/** Journal entries, not a directory scan: outgoing files need no retained URI. */
@Composable
internal fun TransferReceivedPreview(history: TransferHistory, onOpenAll: () -> Unit) {
    val records by history.entries.collectAsStateWithLifecycle()
    val operationsVersion by appContainer().operations.version.collectAsStateWithLifecycle()
    var revision by remember { mutableIntStateOf(0) }
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(history) { revision++; onPauseOrDispose { } }
    val slice = if (expanded) records else records.take(3)
    val available by produceState<Map<String, FileEntry>>(emptyMap(), records, operationsVersion, revision) {
        value = withContext(Dispatchers.IO) {
            records.asSequence().filter { it.received }.map { it.path }.distinct()
                .mapNotNull { p -> readableReceived(p)?.let { p to it } }.toMap()
        }
    }
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isTv = isTelevisionUi()
    fun open(entry: FileEntry) {
        scope.launch {
            val actual = withContext(Dispatchers.IO) { readableReceived(entry.path) }
            if (actual == null) {
                revision++
                FileActions.toast(context, "Файл недоступен")
            } else nav.openFile(actual, available.values.toList())
        }
    }
    Column(Modifier.fillMaxWidth().testTag("transfer.recent"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Недавние файлы", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (records.size > 3) TextButton(onClick = { expanded = !expanded }, modifier = Modifier.tvRemoteFocus()) {
                Text(if (expanded) "Свернуть" else "Все (${records.size})")
            }
        }
        if (slice.isEmpty()) Text("Передач пока не было", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        slice.forEach { record ->
            val entry = if (record.received) available[record.path] else null
            val shape = RoundedCornerShape(14.dp)
            val action = if (entry != null) Modifier.tvRemoteFocus(shape)
                .clickable(role = Role.Button, onClick = { open(entry) }) else Modifier
            val whenSent = remember(record.time, context.resources.configuration) {
                val value = java.util.Date(record.time)
                android.text.format.DateFormat.getDateFormat(context).format(value) + " " +
                    android.text.format.DateFormat.getTimeFormat(context).format(value)
            }
            Row(Modifier.fillMaxWidth().nexusMaterial(shape, NexusLayer.Tile).then(action)
                .testTag(if (entry != null) "transfer.received." + entry.path else "transfer.history.record")
                .padding(horizontal = 10.dp, vertical = if (isTv) 8.dp else 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (entry != null) ReceivedThumbnail(entry, 40.dp)
                else Text(if (record.received) "↓" else "↑", style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(record.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyLarge)
                    Text(listOf(if (record.received) "Получено" else "Отправлено", record.peer, formatSize(record.size))
                        .filter { it.isNotBlank() }.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(whenSent, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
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
