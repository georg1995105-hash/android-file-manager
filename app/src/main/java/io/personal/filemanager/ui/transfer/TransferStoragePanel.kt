package io.personal.filemanager.ui.transfer

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.selected
import io.personal.filemanager.data.FileEntry
import io.personal.filemanager.ui.components.FileThumbnail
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
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TransferReceivedPreview(history, onOpenAll = {}, standalone = true, onVerifyApk = ::inspect)
            val sent = entries.filterNot { it.received }
            if (sent.isNotEmpty()) Text("Отправленные файлы", style = MaterialTheme.typography.titleMedium)
            sent.forEach { entry ->
                val direction = "Отправлено"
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
    val wideSend = onFiles != null && (isTv || LocalConfiguration.current.smallestScreenWidthDp >= 600)
    var returnPath by remember { mutableStateOf<String?>(null) }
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
        returnPath = current?.absolutePath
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
    Dialog(onDismissRequest = { if (wideSend && current != null && !checking) up() else close() },
        properties = DialogProperties(usePlatformDefaultWidth = !wideSend,
            dismissOnClickOutside = !wideSend)) {
        BackHandler(enabled = !wideSend && current != null) {
            if (onFiles != null && checking) close() else up()
        }
        Surface(shape = if (wideSend) RoundedCornerShape(0.dp) else MaterialTheme.shapes.large) {
            val compactSend = onFiles != null && !isTv
            Column(Modifier.fillMaxWidth().fillMaxHeight(if (wideSend) 1f else .9f)
                .then(if (wideSend) Modifier.safeDrawingPadding() else Modifier)
                .then(if (onFiles != null) Modifier.testTag("transfer-local-picker") else Modifier)
                .padding(if (compactSend) 12.dp else 16.dp),
                verticalArrangement = Arrangement.spacedBy(if (compactSend) 6.dp else 8.dp)) {
                if (!wideSend) Text(if (onFiles != null) "Файлы для отправки" else if (onPick == null) "Папка приёма" else "Доступ с телефона", style = MaterialTheme.typography.titleLarge)
                if (!wideSend && current != null) {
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
                if (!wideSend && error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                val choices by key(current, access, storageRevision) { produceState<List<TransferPathChoice>?>(null, current, access, onFiles != null, storageRevision) {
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
                } }
                if (wideSend) {
                    val origin = root ?: current
                    val displayPath = if (current == null || origin == null) "Накопители" else {
                        val title = if (origin.path == storage.rootPath) "Встроенная память"
                            else origin.name.ifBlank { "Накопитель" }
                        val relative = runCatching { origin.toPath().relativize(current.toPath()).joinToString(" / ") }
                            .getOrDefault(current.name)
                        listOf(title, relative).filter { it.isNotBlank() }.joinToString(" / ")
                    }
                    key(current) {
                        WideTransferFiles(
                            path = displayPath, atRoot = current == null, choices = choices,
                            selected = selected, tv = isTv, busy = checking, error = error,
                            savedFocus = returnPath, allowed = access,
                            onPermission = { FileActions.openAllFilesAccessSettings(context) },
                            onProvider = openProvider?.takeIf { current == null },
                            onUp = ::up, onClose = close, onConfirm = ::confirmFiles,
                            onChoose = { row ->
                                if (!checking) {
                                    error = ""
                                    if (!row.regularFile) {
                                        returnPath = null
                                        if (current == null) root = row.file
                                        folder = row.file
                                    } else if (row.file in selected) selected.remove(row.file)
                                    else if (selected.size < TransferPickerPolicy.MAX_FILES) selected.add(row.file)
                                    else error = "За один раз можно выбрать до 100 файлов"
                                }
                            },
                        )
                    }
                } else {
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
}

/** A file-picker browser, not the receive-folder dialog. Shared selection is
 * stable across directories; no write, delete, share or provider roundtrip
 * occurs until the visible send action is activated. */
@Composable
private fun ColumnScope.WideTransferFiles(
    path: String, atRoot: Boolean, choices: List<TransferPathChoice>?,
    selected: List<File>, tv: Boolean, busy: Boolean, error: String, savedFocus: String?,
    allowed: Boolean, onPermission: () -> Unit, onProvider: (() -> Unit)?,
    onUp: () -> Unit, onClose: () -> Unit, onConfirm: () -> Unit,
    onChoose: (TransferPathChoice) -> Unit,
) {
    val items = choices.orEmpty()
    val cols = if (LocalConfiguration.current.screenWidthDp >= 850) 3 else 2
    val grid = rememberLazyGridState()
    val coroutine = rememberCoroutineScope()
    val up = remember { FocusRequester() }
    val cancel = remember { FocusRequester() }
    val confirm = remember { FocusRequester() }
    val provider = remember { FocusRequester() }
    val permission = remember { FocusRequester() }
    var last by remember { mutableIntStateOf(0) }
    var wanted by remember { mutableIntStateOf(-1) }
    var visit by remember { mutableIntStateOf(0) }
    var entered by remember { mutableStateOf(false) }
    fun cell(index: Int) {
        if (items.isEmpty()) {
            (if (!allowed) permission else up).requestFocus()
            return
        }
        val destination = index.coerceIn(0, items.lastIndex)
        coroutine.launch {
            if (grid.layoutInfo.visibleItemsInfo.none { it.index == destination }) grid.scrollToItem(destination)
            wanted = destination
            visit++
        }
    }
    fun action() { (if (selected.isNotEmpty() && !busy) confirm else cancel).requestFocus() }
    fun Modifier.arrows(handle: (Key) -> Boolean): Modifier =
        if (!tv) this else onPreviewKeyEvent { event ->
            val dir = event.key
            if (dir !in setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)) false
            else if (event.type == KeyEventType.KeyDown) handle(dir)
            else true
        }
    LaunchedEffect(choices, tv) {
        if (!tv || entered || choices == null) return@LaunchedEffect
        entered = true
        withFrameNanos { }
        if (items.isEmpty()) (if (!allowed) permission else up).requestFocus()
        else cell(items.indexOfFirst { it.file.absolutePath == savedFocus }.coerceAtLeast(0))
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = if (atRoot) onClose else onUp, enabled = !busy,
            modifier = Modifier.focusRequester(up).tvRemoteFocus().testTag("transfer-picker-up")
                .arrows { dir ->
                    when (dir) {
                        Key.DirectionDown -> { cell(last); true }
                        Key.DirectionRight -> {
                            if (onProvider != null) provider.requestFocus() else action()
                            true
                        }
                        else -> true
                    }
                }) { Text(if (atRoot) "Назад" else "‹ Назад") }
        Column(Modifier.weight(1f)) {
            Text("Файлы для отправки", style = MaterialTheme.typography.titleLarge)
            Text(path, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onProvider != null) TextButton(onClick = onProvider, enabled = !busy,
            modifier = Modifier.focusRequester(provider).tvRemoteFocus().testTag("transfer-picker-external")
                .arrows { dir ->
                    when (dir) {
                        Key.DirectionLeft -> up.requestFocus()
                        Key.DirectionDown -> cell(last)
                        Key.DirectionRight -> action()
                    }
                    true
                }) { Text("Другие источники") }
    }
    if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
        when {
            !allowed -> OutlinedButton(onClick = onPermission, modifier = Modifier
                .focusRequester(permission).tvRemoteFocus()
                .arrows { dir -> when (dir) {
                    Key.DirectionUp -> up.requestFocus()
                    Key.DirectionDown -> cancel.requestFocus()
                }; true }) { Text("Разрешить доступ к памяти") }
            choices == null -> CircularProgressIndicator()
            items.isEmpty() -> Text("Здесь нет доступных файлов или папок.")
            else -> LazyVerticalGrid(columns = GridCells.Fixed(cols), state = grid,
                modifier = Modifier.fillMaxSize().testTag("transfer-wide-file-grid"),
                contentPadding = PaddingValues(5.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(items, key = { _, row -> row.file.absolutePath }) { index, row ->
                    val picked = row.regularFile && row.file in selected
                    val label = when {
                        atRoot -> row.label
                        !row.regularFile -> "Папка · ${row.label}"
                        else -> row.label
                    }
                    val focus = remember(row.file) { FocusRequester() }
                    LaunchedEffect(wanted, visit) {
                        if (tv && wanted == index) {
                            withFrameNanos { }
                            focus.requestFocus()
                        }
                    }
                    val shape = RoundedCornerShape(13.dp)
                    Row(Modifier.fillMaxWidth().focusRequester(focus)
                        .onFocusChanged { if (it.isFocused) { last = index; wanted = -1 } }
                        .tvRemoteFocus(shape)
                        .nexusMaterial(shape, if (picked) NexusLayer.Instrument else NexusLayer.Recess)
                        .testTag("transfer-picker-row-${row.file.absolutePath}")
                        .semantics { this.selected = picked }
                        .arrows { direction ->
                            when (direction) {
                                Key.DirectionLeft -> {
                                    if (index % cols == 0) up.requestFocus() else cell(index - 1)
                                }
                                Key.DirectionRight -> {
                                    if (index % cols == cols - 1 || index == items.lastIndex) action()
                                    else cell(index + 1)
                                }
                                Key.DirectionUp -> {
                                    if (index < cols) up.requestFocus() else cell(index - cols)
                                }
                                Key.DirectionDown -> {
                                    if (index / cols == items.lastIndex / cols) action()
                                    else cell((index + cols).coerceAtMost(items.lastIndex))
                                }
                            }
                            true
                        }
                        .clickable(enabled = !busy, role = Role.Button) { onChoose(row) }
                        .heightIn(min = if (tv) 66.dp else 58.dp)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        val entry = remember(row) { FileEntry(row.file.absolutePath, row.file.name,
                            !row.regularFile, row.bytes ?: 0L, 0L) }
                        FileThumbnail(entry, if (tv) 48.dp else 42.dp)
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            row.bytes?.let { Text(formatSize(it), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        if (picked) Text("✓", color = AppColors.Accent,
                            style = MaterialTheme.typography.titleMedium)
                        else if (!row.regularFile) Icon(Icons.Outlined.KeyboardArrowRight, null,
                            Modifier.size(20.dp))
                    }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
        Text("Выбрано: ${selected.size}", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        TextButton(onClick = onClose, modifier = Modifier.focusRequester(cancel)
            .testTag("transfer-picker-cancel").tvRemoteFocus().arrows { dir ->
                when (dir) {
                    Key.DirectionUp -> cell(last)
                    Key.DirectionRight -> { if (selected.isNotEmpty() && !busy) confirm.requestFocus() }
                }; true }) { Text("Отмена") }
        Button(onClick = onConfirm, enabled = selected.isNotEmpty() && !busy,
            modifier = Modifier.focusRequester(confirm).testTag("transfer-picker-confirm").tvRemoteFocus()
                .arrows { dir ->
                    when (dir) {
                        Key.DirectionUp -> cell(last)
                        Key.DirectionLeft -> cancel.requestFocus()
                    }; true }) { Text("Выбрать (${selected.size})") }
    }
}
