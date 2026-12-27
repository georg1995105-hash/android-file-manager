package io.personal.filemanager.ui.transfer

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.ui.semantics.Role
import io.personal.filemanager.data.StorageRepository
import io.personal.filemanager.data.transfer.TransferPickerPolicy
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.transfer.TransferHistory
import io.personal.filemanager.ui.FileActions
import io.personal.filemanager.ui.LocalNavigator
import io.personal.filemanager.ui.Routes
import io.personal.filemanager.ui.appContainer
import io.personal.filemanager.ui.components.tvRemoteFocus
import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.ui.theme.NexusLayer
import io.personal.filemanager.ui.theme.nexusMaterial
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.*

@Composable
internal fun TransferStoragePanel(
    history: TransferHistory,
    tileLayout: Boolean = false,
    onCloud: (() -> Unit)? = null,
    showFolder: Boolean = true,
) {
    var picking by remember { mutableStateOf(false) }
    LifecycleResumeEffect(history) {
        history.refreshDefault()
        onPauseOrDispose { }
    }
    if (!showFolder) {
        if (onCloud != null) TransferShortcut("Google Диск", Icons.Outlined.Cloud, onClick = onCloud,
            modifier = Modifier.fillMaxWidth(), vertical = false)
        return
    }
    val shapeAction: @Composable (Modifier, Boolean) -> Unit = { modifier, vertical ->
        TransferShortcut("Папка приёма", Icons.Outlined.Folder,
            onClick = { picking = true }, modifier = modifier, vertical = vertical)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val vertical = tileLayout && maxWidth < 390.dp
        if (onCloud != null && maxWidth >= 240.dp) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                shapeAction(Modifier.weight(1f).fillMaxHeight(), vertical)
                TransferShortcut("Google Диск", Icons.Outlined.Cloud, onClick = onCloud,
                    modifier = Modifier.weight(1f).fillMaxHeight(), vertical = vertical)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                shapeAction(Modifier.fillMaxWidth(), false)
                if (onCloud != null) TransferShortcut("Google Диск", Icons.Outlined.Cloud, onClick = onCloud,
                    modifier = Modifier.fillMaxWidth(), vertical = false)
            }
        }
    }
    // The full destination path remains inside its actual picker only.
    if (picking) FolderDialog(history) { picking = false }
}

@Composable
fun TransferHistoryScreen() {
    val history = appContainer().transfer.history
    val entries by history.entries.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    LifecycleResumeEffect(history) {
        history.refreshDefault()
        onPauseOrDispose { }
    }
    fun inspect(entry: TransferHistory.Entry) {
        if (checking) return
        checking = true
        scope.launch {
            try {
                val copy = withContext(Dispatchers.IO) { history.prepareApk(entry) }
                nav.open(Routes.apk(copy.path))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileActions.toast(context, e.message ?: "Не удалось проверить APK")
            } finally { checking = false }
        }
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        io.personal.filemanager.ui.components.ScreenTopBar(
            title = "История передач",
            subtitle = "Записей: " + entries.size,
            onBack = { nav.back() },
        )
        Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val dates = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        if (entries.isEmpty()) Text("Здесь появятся последние 50 переданных файлов.")
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(entries) { entry ->
                val direction = if (entry.received) "Получено" else "Отправлено"
                val peer = if (entry.peer.isBlank()) "" else " · ${entry.peer}"
                val hash = if (entry.verified) " · SHA-256 подтверждён" else ""
                OutlinedButton(onClick = {
                    if (entry.received) {
                        scope.launch {
                            val parent = withContext(Dispatchers.IO) {
                                runCatching {
                                    File(entry.path).parentFile?.takeIf { it.isDirectory && it.canonicalFile == it }
                                }.getOrNull()
                            }
                            if (parent != null) {
                                nav.open(Routes.browser(parent.path))
                            } else FileActions.toast(context, "Папка недоступна")
                        }
                    } else FileActions.toast(context, entry.path)
                }, modifier = actionSize(), shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth()) {
                        Text("$direction$peer · ${dates.format(Date(entry.time))}")
                        Text(entry.path, style = MaterialTheme.typography.bodyLarge)
                        Text(formatSize(entry.size) + hash)
                        if (entry.received) Text("Открыть папку")
                    }
                }
                if (entry.installable) Button(onClick = { inspect(entry) }, enabled = !checking, modifier = actionSize()) {
                    Text(if (checking) "Проверяем APK…" else "Проверить и установить APK")
                }
            }
        }
            TextButton(onClick = { clearing = true }, enabled = entries.isNotEmpty() && !checking,
                modifier = Modifier.fillMaxWidth().tvRemoteFocus()) { Text("Очистить историю") }
        }
    }
    if (clearing) AlertDialog(
        onDismissRequest = { clearing = false },
        title = { Text("Очистить историю?") },
        text = { Text("Все файлы останутся на своих местах.") },
        confirmButton = { TextButton(onClick = { history.clear(); clearing = false }, modifier = Modifier.tvRemoteFocus()) { Text("Очистить") } },
        dismissButton = { TextButton(onClick = { clearing = false }, modifier = Modifier.tvRemoteFocus()) { Text("Отмена") } },
    )
}

/** The same ordinary focusable Material action becomes a compact Bento tile or a wide row. */
@Composable
private fun TransferShortcut(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier,
    vertical: Boolean,
    secondary: String? = null,
    actionLabel: String = title,
) {
    val shape = RoundedCornerShape(17.dp)
    FilledTonalButton(
        onClick = onClick,
        shape = shape,
        modifier = modifier.heightIn(min = if (vertical) 88.dp else 56.dp)
            .tvRemoteFocus(shape).nexusMaterial(shape, NexusLayer.Tile)
            .semantics { contentDescription = actionLabel },
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(horizontal = if (vertical) 10.dp else 14.dp, vertical = 10.dp),
    ) {
        if (vertical) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = AppColors.Accent)
                Text(title, style = MaterialTheme.typography.bodyMedium)
                if (secondary != null) Text(secondary, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(25.dp), tint = AppColors.Accent)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    if (secondary != null) Text(secondary, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null,
                    modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun actionSize() = Modifier.fillMaxWidth().heightIn(min = 52.dp).tvRemoteFocus()

@Composable
internal fun AccessFolderDialog(onPick: (File) -> Unit, onDismiss: () -> Unit) {
    FolderDialog(appContainer().transfer.history, onPick, onDismiss)
}

private data class TransferPathChoice(
    val file: File, val label: String, val regularFile: Boolean = false, val bytes: Long? = null,
)

/** Sending needs read access, not a writable destination. Use the same
 * mounted storage inventory as the local file browser, including read-only SD. */
private fun transferSendRoots(storage: StorageRepository): List<TransferPathChoice> {
    if (!storage.hasAllFilesAccess()) return emptyList()
    val roots = listOf(File(storage.rootPath) to "Встроенная память") +
        storage.removableVolumes().map { volume ->
            File(volume.path) to ("USB / SD · " + volume.title + if (volume.readOnly) " · Только чтение" else "")
        }
    return roots.mapNotNull { (file, label) ->
        TransferPickerPolicy.root(file)?.let { TransferPathChoice(it, label) }
    }.distinctBy { it.file.path }
}

@Composable
internal fun TransferFilesDialog(
    history: TransferHistory, choose: (List<File>) -> Unit, close: () -> Unit,
    openProvider: (() -> Unit)? = null,
) {
    TransferPathDialog(history, null, choose, close, openProvider)
}

@Composable
internal fun FolderDialog(history: TransferHistory, onPick: ((File) -> Unit)? = null, close: () -> Unit) {
    TransferPathDialog(history, onPick, null, close)
}

@Composable
private fun TransferPathDialog(
    history: TransferHistory, onPick: ((File) -> Unit)?, onFiles: ((List<File>) -> Unit)?, close: () -> Unit,
    openProvider: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val storage = appContainer().storage
    val isTv = io.personal.filemanager.ui.isTelevisionUi()
    var access by remember { mutableStateOf(storage.hasAllFilesAccess()) }
    var storageRevision by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(storage) {
        access = storage.hasAllFilesAccess()
        if (onFiles != null) storageRevision++
        onPauseOrDispose { }
    }
    var root by remember { mutableStateOf<File?>(null) }
    var folder by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val current = folder
    val selected = remember { mutableStateListOf<File>() }
    var checking by remember { mutableStateOf(false) }
    fun confirmFiles() {
        val submit = onFiles ?: return
        if (checking || selected.isEmpty()) return
        val files = selected.toList()
        checking = true
        scope.launch {
            try {
                val confirmed = withContext(Dispatchers.IO) {
                    // Re-read mounted roots/permission after the user confirmed.
                    // Direct original paths are handed to the existing share
                    // manager; no fake URI or cache copy is created.
                    TransferPickerPolicy.confirm(files, transferSendRoots(storage).map { it.file })
                }
                submit(confirmed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Не удалось прочитать выбранные файлы"
            } finally {
                checking = false
            }
        }
    }
    fun up() {
        if (onFiles != null && checking) return
        error = ""
        folder = if (current == root) null else current?.parentFile
    }
    fun select(target: File?) {
        scope.launch {
            try {
                if (onPick == null) {
                    withContext(Dispatchers.IO) { history.selectFolder(target) }
                    close()
                } else {
                    val chosen = checkNotNull(target)
                    withContext(Dispatchers.IO) {
                        check(chosen.canonicalFile == chosen && chosen.isDirectory && chosen.canRead() &&
                            history.roots().any { chosen.toPath().startsWith(it.first.toPath()) }) { "Папка недоступна" }
                    }
                    onPick(chosen)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Нет доступа для записи"
            }
        }
    }
    Dialog(onDismissRequest = close) {
        BackHandler(enabled = current != null) {
            if (onFiles != null && checking) close() else up()
        }
        Surface(shape = MaterialTheme.shapes.large) {
            val compactSend = onFiles != null && !isTv
            Column(Modifier.fillMaxWidth().fillMaxHeight(.9f)
                .then(if (onFiles != null) Modifier.testTag("transfer-local-picker") else Modifier)
                .padding(if (compactSend) 12.dp else 16.dp),
                verticalArrangement = Arrangement.spacedBy(if (compactSend) 6.dp else 8.dp)) {
                Text(if (onFiles != null) "Файлы для отправки" else if (onPick == null) "Папка приёма" else "Доступ с телефона", style = MaterialTheme.typography.titleLarge)
                if (current != null) {
                    val displayPath = if (onFiles == null) current.path else {
                        val origin = root ?: current
                        val title = if (origin.path == storage.rootPath) "Встроенная память"
                            else origin.name.ifBlank { "Накопитель" }
                        val relative = runCatching { origin.toPath().relativize(current.toPath()).joinToString(" / ") }
                            .getOrDefault(current.name)
                        listOf(title, relative).filter { it.isNotBlank() }.joinToString(" / ")
                    }
                    Text(displayPath, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                val choices by produceState<List<TransferPathChoice>?>(null, current, access, onFiles != null, storageRevision) {
                    value = null
                    value = withContext(Dispatchers.IO) {
                        runCatching {
                            val sendRoots = if (onFiles != null) transferSendRoots(storage) else emptyList()
                            val roots = sendRoots.map { it.file }
                            if (current == null) {
                                if (onFiles != null) sendRoots
                                else history.roots().map { TransferPathChoice(it.first, it.second) }
                            } else {
                                if (onFiles != null) check(TransferPickerPolicy.readableDirectory(current, roots))
                                else check(current.canonicalFile == current)
                                checkNotNull(current.listFiles()).mapNotNull { item ->
                                    when {
                                        item.name.startsWith('.') -> null
                                        onFiles != null && !TransferPickerPolicy.allowed(item, roots) -> null
                                        Files.isDirectory(item.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                                            (onFiles == null || item.canRead()) -> TransferPathChoice(item, item.name)
                                        onFiles != null && Files.isRegularFile(item.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                                            item.canRead() -> TransferPathChoice(item, item.name, regularFile = true, bytes = item.length())
                                        else -> null
                                    }
                                }.sortedWith(compareBy<TransferPathChoice> { it.regularFile }.thenBy { it.label.lowercase() })
                            }
                        }.getOrNull()
                    }
                    if (value == null) error = "Не удалось прочитать папку или накопитель"
                }
                key(current) {
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (current == null) {
                            if (onFiles != null) {
                                // The actual mounted volume rows are self-explanatory.
                            } else if (onPick == null) {
                                item { Button(onClick = { select(null) }, modifier = actionSize()) { Text("По умолчанию") } }
                            } else {
                                item { Text("Телефон сможет просматривать, скачивать и удалять файлы в этой папке и её подпапках.") }
                            }
                            if (!access) item {
                                OutlinedButton(onClick = { FileActions.openAllFilesAccessSettings(context) }, modifier = actionSize()) {
                                    Text("Разрешить доступ к памяти")
                                }
                            }
                            if (onFiles == null) item { Text("Доступные для записи накопители USB и SD появятся здесь после подключения.") }
                        } else item {
                            OutlinedButton(onClick = { up() }, enabled = onFiles == null || !checking,
                                modifier = actionSize()) { Text("На уровень выше") }
                        }
                        if (onFiles != null && choices == null && error.isBlank()) item {
                            Box(Modifier.fillMaxWidth().padding(4.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            }
                        }
                        if (onFiles != null && current != null && choices?.isEmpty() == true) {
                            item { Text("Здесь нет доступных файлов или папок.") }
                        }
                        items(choices.orEmpty(), key = { it.file.absolutePath }) { (file, label, regularFile, bytes) ->
                            val picked = regularFile && file in selected
                            val rowLabel = when {
                                onFiles == null || current == null -> label
                                !regularFile -> "Папка · $label"
                                picked -> "✓ $label"
                                else -> label
                            }
                            val chooseRow = {
                                if (!checking) {
                                    error = ""
                                    if (!regularFile) {
                                        if (current == null) root = file
                                        folder = file
                                    } else if (picked) {
                                        selected.remove(file)
                                    } else if (selected.size < TransferPickerPolicy.MAX_FILES) {
                                        selected.add(file)
                                    } else {
                                        error = "За один раз можно выбрать до 100 файлов"
                                    }
                                }
                                Unit
                            }
                            if (onFiles == null || isTv) {
                                // Keep the already proven TV remote button/focus labels
                                // and existing receive/access folder dialogs.
                                OutlinedButton(onClick = chooseRow, enabled = onFiles == null || !checking,
                                    modifier = actionSize()) { Text(rowLabel) }
                            } else {
                                val shape = RoundedCornerShape(13.dp)
                                Row(
                                    Modifier.fillMaxWidth().clip(shape)
                                        .nexusMaterial(shape, if (picked) NexusLayer.Instrument else NexusLayer.Recess)
                                        .clickable(enabled = !checking, role = Role.Button, onClick = chooseRow)
                                        .heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 7.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(if (regularFile) Icons.Outlined.InsertDriveFile else Icons.Outlined.Folder,
                                        contentDescription = null, modifier = Modifier.size(22.dp), tint = AppColors.Accent)
                                    Column(Modifier.weight(1f)) {
                                        Text(rowLabel, style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        bytes?.let {
                                            Text(formatSize(it), style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    if (!regularFile) Icon(Icons.Outlined.KeyboardArrowRight,
                                        contentDescription = null, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                        if (onFiles != null && current == null && openProvider != null) item {
                            // Advanced escape hatch for cloud/provider-only documents;
                            // no SAF/system activity during an ordinary local send.
                            TextButton(onClick = openProvider, enabled = !checking,
                                modifier = actionSize().testTag("transfer-picker-external")) {
                                Text("Другие источники")
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = close, modifier = Modifier.weight(1f).tvRemoteFocus()) { Text("Отмена") }
                    if (onFiles != null) Button(
                        onClick = ::confirmFiles, enabled = selected.isNotEmpty() && !checking,
                        modifier = Modifier.weight(1f).tvRemoteFocus().testTag("transfer-picker-confirm"),
                    ) { Text("Выбрать (${selected.size})") }
                    else if (current != null) Button(onClick = { select(current) }, enabled = choices != null,
                        modifier = Modifier.weight(1f).tvRemoteFocus()) {
                        Text(if (onPick == null) "Сохранять здесь" else "Выбрать папку")
                    }
                }
            }
        }
    }
}
