package io.personal.filemanager.ui.transfer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.*

@Composable
internal fun TransferStoragePanel(history: TransferHistory) {
    val directory by history.directory.collectAsStateWithLifecycle()
    val entries by history.entries.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    var showing by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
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
                showing = false
                nav.open(Routes.apk(copy.path))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileActions.toast(context, e.message ?: "Не удалось проверить APK")
            } finally { checking = false }
        }
    }

    val space by produceState<Long?>(null, directory, entries.firstOrNull()) {
        value = withContext(Dispatchers.IO) {
            runCatching { (if (directory.isDirectory) directory else directory.parentFile)?.usableSpace }.getOrNull()
        }
    }
    val spaceLabel = space?.takeIf { it > 0 }?.let { " · свободно ${formatSize(it)}" }.orEmpty()
    Text("Папка приёма · ${directory.path}$spaceLabel", style = MaterialTheme.typography.bodyLarge)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.weight(1f).heightIn(min = 52.dp).tvRemoteFocus()) {
            Text("Сменить папку")
        }
        OutlinedButton(onClick = { showing = true }, modifier = Modifier.weight(1f).heightIn(min = 52.dp).tvRemoteFocus()) {
            Text("История (${entries.size})")
        }
    }
    entries.firstOrNull()?.takeIf { it.installable }?.let { apk ->
        Text("Получено · ${apk.name} · ${formatSize(apk.size)}")
        Button(onClick = { inspect(apk) }, enabled = !checking, modifier = actionSize()) {
            Text(if (checking) "Проверяем APK…" else "Проверить и установить APK")
        }
    }

    if (picking) FolderDialog(history) { picking = false }
    if (showing) Dialog(onDismissRequest = { showing = false }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("История передачи", style = MaterialTheme.typography.titleLarge)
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
                                        showing = false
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { clearing = true }, enabled = entries.isNotEmpty() && !checking,
                        modifier = Modifier.weight(1f).tvRemoteFocus()) { Text("Очистить историю") }
                    Button(onClick = { showing = false }, modifier = Modifier.weight(1f).tvRemoteFocus()) { Text("Закрыть") }
                }
            }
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

private fun actionSize() = Modifier.fillMaxWidth().heightIn(min = 52.dp).tvRemoteFocus()

@Composable
internal fun AccessFolderDialog(onPick: (File) -> Unit, onDismiss: () -> Unit) {
    FolderDialog(appContainer().transfer.history, onPick, onDismiss)
}

@Composable
private fun FolderDialog(history: TransferHistory, onPick: ((File) -> Unit)? = null, close: () -> Unit) {
    val context = LocalContext.current
    val storage = appContainer().storage
    var access by remember { mutableStateOf(storage.hasAllFilesAccess()) }
    LifecycleResumeEffect(storage) {
        access = storage.hasAllFilesAccess()
        onPauseOrDispose { }
    }
    var root by remember { mutableStateOf<File?>(null) }
    var folder by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val current = folder
    fun up() {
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
        BackHandler(enabled = current != null) { up() }
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (onPick == null) "Папка приёма" else "Доступ с телефона", style = MaterialTheme.typography.titleLarge)
                if (current != null) Text(current.path, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                val choices by produceState<List<Pair<File, String>>?>(null, current, access) {
                    value = null
                    value = withContext(Dispatchers.IO) {
                        runCatching {
                            if (current == null) history.roots()
                            else {
                                check(current.canonicalFile == current)
                                checkNotNull(current.listFiles()).filter {
                                    !it.name.startsWith('.') && Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS)
                                }.sortedBy { it.name.lowercase() }.map { it to it.name }
                            }
                        }.getOrNull()
                    }
                    if (value == null) error = "Не удалось прочитать папку или накопитель"
                }
                key(current) {
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (current == null) {
                            if (onPick == null) {
                                item { Button(onClick = { select(null) }, modifier = actionSize()) { Text("По умолчанию") } }
                            } else {
                                item { Text("Телефон сможет просматривать, скачивать и удалять файлы в этой папке и её подпапках.") }
                            }
                            if (!access) item {
                                OutlinedButton(onClick = { FileActions.openAllFilesAccessSettings(context) }, modifier = actionSize()) {
                                    Text("Разрешить доступ к памяти")
                                }
                            }
                            item { Text("Доступные для записи накопители USB и SD появятся здесь после подключения.") }
                        } else item {
                            OutlinedButton(onClick = { up() }, modifier = actionSize()) { Text("На уровень выше") }
                        }
                        items(choices.orEmpty()) { (file, label) ->
                            OutlinedButton(onClick = {
                                if (current == null) root = file
                                error = ""
                                folder = file
                            }, modifier = actionSize()) { Text(label) }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = close, modifier = Modifier.weight(1f).tvRemoteFocus()) { Text("Отмена") }
                    if (current != null) Button(onClick = { select(current) }, enabled = choices != null,
                        modifier = Modifier.weight(1f).tvRemoteFocus()) {
                        Text(if (onPick == null) "Сохранять здесь" else "Выбрать папку")
                    }
                }
            }
        }
    }
}
