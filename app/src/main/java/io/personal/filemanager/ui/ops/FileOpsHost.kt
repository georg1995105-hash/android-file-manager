package io.personal.filemanager.ui.ops
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.focus.focusProperties

import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.core.pluralRu
import androidx.compose.foundation.layout.heightIn
import android.widget.Toast
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.personal.filemanager.data.FileSystemRepository
import io.personal.filemanager.data.archive.ArchiveCreator
import io.personal.filemanager.data.archive.ArchiveFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.filemanager.core.SectionId
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.FileEntry
import io.personal.filemanager.data.ops.ConflictPolicy
import io.personal.filemanager.data.ops.FileOperations
import io.personal.filemanager.data.ops.RenameResult
import io.personal.filemanager.data.ops.TransferMode
import io.personal.filemanager.ui.LocalNavigator
import io.personal.filemanager.data.settings.UiConfig
import io.personal.filemanager.ui.Routes
import io.personal.filemanager.ui.appContainer
import io.personal.filemanager.ui.isTelevisionUi
import io.personal.filemanager.ui.components.card
import io.personal.filemanager.ui.components.tvRemoteFocus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File

/** Расширения хоста (избранное) подключаются через этот интерфейс. */
interface FileOpsExtensions {
    val supportsFavorites: Boolean get() = false
    fun toggleFavorite(entry: FileEntry) = Unit
    fun isFavorite(path: String): Boolean = false
}

/**
 * Хост файловых операций: предоставляет [LocalFileOps], показывает диалоги и нижнюю панель
 * «Вставить сюда» / прогресс операции. [bottomInset] — высота нижней навигации над панелью.
 */
@Composable
fun FileOpsHost(
    bottomInset: Dp,
    extensions: FileOpsExtensions = object : FileOpsExtensions {},
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val operations = appContainer().operations
    val clipboard by operations.clipboard.collectAsStateWithLifecycle()
    val running by operations.running.collectAsStateWithLifecycle()
    val uiConfig by appContainer().settings.uiConfig.collectAsStateWithLifecycle(initialValue = UiConfig.defaults())
    val scope = rememberCoroutineScope()

    var currentFolder by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<FileEntry?>(null) }
    var deleteTargets by remember { mutableStateOf<List<FileEntry>?>(null) }
    var conflict by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    var compressTargets by remember { mutableStateOf<List<FileEntry>?>(null) }

    LaunchedEffect(operations) {
        operations.messages.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    val controller = remember(extensions) {
        object : FileOpsController {
            override val supportsArchives = true
            override val supportsFavorites get() = extensions.supportsFavorites

            private fun toClipboard(entries: List<FileEntry>, mode: TransferMode) {
                if (entries.isEmpty()) return
                operations.setClipboard(entries.map { it.path }, mode)
                if (currentFolder == null) {
                    Toast.makeText(context, "Откройте папку назначения и нажмите «Вставить сюда»", Toast.LENGTH_LONG).show()
                }
            }

            override fun copy(entries: List<FileEntry>) = toClipboard(entries, TransferMode.COPY)
            override fun move(entries: List<FileEntry>) = toClipboard(entries, TransferMode.MOVE)
            override fun rename(entry: FileEntry) { renameTarget = entry }
            override fun delete(entries: List<FileEntry>) { if (entries.isNotEmpty()) deleteTargets = entries }
            override fun compress(entries: List<FileEntry>) { if (entries.isNotEmpty()) compressTargets = entries }
            override fun extract(entry: FileEntry) = navigator.open(Routes.archive(entry.path))
            override fun openArchive(entry: FileEntry) = navigator.open(Routes.archive(entry.path))
            override fun toggleFavorite(entry: FileEntry) = extensions.toggleFavorite(entry)
            override fun isFavorite(path: String) = extensions.isFavorite(path)
            override fun setCurrentFolder(path: String?) { currentFolder = path }
        }
    }

    var checkingDestination by remember { mutableStateOf(false) }
    fun paste(dest: String) {
        val clip = clipboard ?: return
        if (checkingDestination) return
        checkingDestination = true
        scope.launch {
            try {
                val names = withContext(Dispatchers.IO) { operations.conflicts(clip.paths, File(dest)) }
                if (operations.clipboard.value != clip) return@launch
                if (names.isEmpty()) operations.paste(File(dest), ConflictPolicy.SKIP) else conflict = dest to names
            } finally { checkingDestination = false }
        }
    }

    CompositionLocalProvider(LocalFileOps provides controller) {
        Box(Modifier.fillMaxSize()) {
            content()
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottomInset)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                running?.let { op ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .card(RoundedCornerShape(18.dp))
                            .padding(14.dp),
                    ) {
                        val p = op.progress
                        val known = p != null && (p.totalBytes > 0 || p.totalItems > 0)
                        val fraction = if (p == null) 0f else if (p.totalBytes > 0) p.fraction
                            else if (p.totalItems > 0) (p.doneItems.toFloat() / p.totalItems).coerceIn(0f, 1f)
                            else 0f
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                op.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = AppColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (known) Text("${(fraction * 100).toInt()}%", style = MaterialTheme.typography.titleSmall, color = AppColors.TextPrimary)
                        }
                        p?.current?.takeIf { it.isNotEmpty() }?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        if (known) {
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        if (p != null && p.totalBytes == 0L && p.totalItems > 0) {
                            Text(
                                "Обработано: ${p.doneItems} из ${p.totalItems}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (p != null && p.doneBytes > 0) {
                            val seconds = (android.os.SystemClock.elapsedRealtime() - op.startedAt).coerceAtLeast(1L) / 1000.0
                            val speed = (p.doneBytes / seconds).toLong()
                            val left = if (known && speed > 0) ((p.totalBytes - p.doneBytes) / speed).coerceAtLeast(0L) else null
                            val items = if (p.totalItems > 1) " • ${p.doneItems}/${p.totalItems}" else ""
                            Text(
                                (if (known) "${formatSize(p.doneBytes)} из ${formatSize(p.totalBytes)}" else formatSize(p.doneBytes)) +
                                    " • ${formatSize(speed)}/с" + items +
                                    (left?.let { " • осталось " + if (it >= 60) "${it / 60} мин ${it % 60} с" else "$it с" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (op.cancellable) {
                            TextButton(onClick = { operations.cancel() }, modifier = Modifier.align(Alignment.End)) {
                                Text("Отмена")
                            }
                        }
                    }
                }
                val clip = clipboard
                if (clip != null && running == null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .card(RoundedCornerShape(18.dp))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${clip.mode.verb}: ${clip.paths.size} шт.",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { operations.clearClipboard() }, modifier = Modifier.tvRemoteFocus()) { Text("Отмена") }
                        val folder = currentFolder
                        if (folder != null) {
                            Button(enabled = !checkingDestination, onClick = { paste(folder) }, modifier = Modifier.tvRemoteFocus()) { Text("Вставить сюда") }
                        } else {
                            Button(onClick = { navigator.openSection(SectionId.FILES) }, modifier = Modifier.tvRemoteFocus()) { Text("Выбрать папку") }
                        }
                    }
                }
            }
        }
    }

    compressTargets?.let { targets ->
        CompressDialog(
            targets = targets,
            onDismiss = { compressTargets = null },
            onCreate = { name, format, password ->
                compressTargets = null
                operations.compress(targets.map { it.path }, name, format, password)
            },
        )
    }

    renameTarget?.let { entry ->
        RenameDialog(
            entry = entry,
            onDismiss = { renameTarget = null },
            onRename = { name ->
                when (val r = operations.rename(entry.path, name)) {
                    is RenameResult.Ok -> null
                    is RenameResult.Error -> r.message
                }
            },
        )
    }

    deleteTargets?.let { targets ->
        val trashable = uiConfig.trashEnabled && targets.all {
            FileOperations.defaultVolumeRoot(File(it.path)) != null &&
                !operations.trash.isInTrash(File(it.path))
        }
        val count = targets.size
        val what = when {
            count == 1 -> if (targets.first().isDirectory) "папку" else "файл"
            targets.none { it.isDirectory } -> pluralRu(count, "файл", "файла", "файлов")
            targets.all { it.isDirectory } -> pluralRu(count, "папку", "папки", "папок")
            else -> pluralRu(count, "объект", "объекта", "объектов")
        }
        AlertDialog(
            onDismissRequest = { deleteTargets = null },
            title = { Text("Удалить $what?") },
            text = {
                Text(
                    (if (count == 1) "«${targets.first().name}»\n" else "") +
                        (if (trashable) "Файлы и папки можно восстановить из корзины. " else "") +
                        "Безвозвратное удаление нельзя отменить.",
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                val cancel = remember { FocusRequester() }
                val inputMode = LocalInputModeManager.current
                val tv = isTelevisionUi()
                LaunchedEffect(targets) {
                    if (tv) inputMode.requestInputMode(InputMode.Keyboard)
                    cancel.requestFocus()
                }
                // First in traversal order even if the device defers initial focus.
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DeleteAction("Отмена", modifier = Modifier.focusRequester(cancel)) { deleteTargets = null }
                    if (trashable) DeleteAction("В корзину") {
                        deleteTargets = null
                        operations.moveToTrash(targets.map { it.path })
                    }
                    DeleteAction("Удалить навсегда", permanent = true) {
                        deleteTargets = null
                        operations.deletePermanently(targets.map { it.path })
                    }
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        )
    }

    conflict?.let { (dest, names) ->
        AlertDialog(
            onDismissRequest = { conflict = null },
            title = { Text("Такие имена уже есть") },
            text = {
                Text(
                    names.take(5).joinToString("\n") { "• $it" } +
                        (if (names.size > 5) "\n…и ещё ${names.size - 5}" else "") +
                        "\n\n«Заменить» отправит существующие объекты в корзину, а не удалит их.",
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { conflict = null; operations.paste(File(dest), ConflictPolicy.RENAME) }) {
                        Text("Сохранить оба (переименовать)")
                    }
                    TextButton(onClick = { conflict = null; operations.paste(File(dest), ConflictPolicy.SKIP) }) {
                        Text("Пропустить совпадающие")
                    }
                    TextButton(onClick = { conflict = null; operations.paste(File(dest), ConflictPolicy.REPLACE) }) {
                        Text("Заменить", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { conflict = null }) { Text("Отмена") }
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        )
    }
}

@Composable
private fun DeleteAction(
    label: String,
    modifier: Modifier = Modifier,
    permanent: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    TextButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.tvRemoteFocus(shape),
        shape = shape,
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (!focused) Color.Transparent else if (permanent) colors.error else colors.primary,
            contentColor = if (focused) colors.onPrimary else if (permanent) colors.error else colors.onSurface,
        ),
    ) { Text(label) }
}

private fun describe(targets: List<FileEntry>): String =
    if (targets.size == 1) "«${targets.first().name}»" else "Объектов: ${targets.size} (${targets.take(3).joinToString { it.name }}${if (targets.size > 3) "…" else ""})"

@Composable
private fun RenameDialog(entry: FileEntry, onDismiss: () -> Unit, onRename: suspend (String) -> String?) {
    val baseEnd = if (entry.isDirectory) entry.name.length else entry.name.lastIndexOf('.').takeIf { it > 0 } ?: entry.name.length
    var value by remember { mutableStateOf(TextFieldValue(entry.name, TextRange(0, baseEnd))) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val tv = io.personal.filemanager.ui.isTelevisionUi()
    val renameFieldFocus = remember { FocusRequester() }
    val renameCancelFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Переименовать") },
        text = {
            OutlinedTextField(
                // On TV9 the single-line editor sometimes consumes D-pad
                // Down after the IME has been dismissed. Make the actual
                // Cancel button a deterministic exit without changing text,
                // Back, Center, typing, or any of the rename operations.
                modifier = if (tv) Modifier.focusRequester(renameFieldFocus)
                    .focusProperties { down = renameCancelFocus }
                    .onPreviewKeyEvent { event ->
                        if (!busy && event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                            runCatching { renameCancelFocus.requestFocus(); true }.getOrDefault(false)
                        } else false
                    } else Modifier,
                value = value,
                onValueChange = { value = it; error = null },
                singleLine = true,
                isError = error != null,
                supportingText = { error?.let { Text(it) } },
            )
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val err = onRename(value.text)
                    busy = false
                    if (err == null) onDismiss() else error = err
                }
            }) { Text("Готово") }
        },
        dismissButton = { TextButton(modifier = if (tv) Modifier.focusRequester(renameCancelFocus).focusProperties { up = renameFieldFocus }.tvRemoteFocus() else Modifier, onClick = onDismiss) { Text("Отмена") } },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    )
}

@Composable
private fun CompressDialog(
    targets: List<FileEntry>,
    onDismiss: () -> Unit,
    onCreate: (name: String, format: ArchiveFormat, password: CharArray?) -> Unit,
) {
    var name by remember { mutableStateOf(ArchiveCreator.suggestedName(targets.map { File(it.path) })) }
    var format by remember { mutableStateOf(ArchiveFormat.ZIP) }
    var usePassword by remember { mutableStateOf(false) }
    var pass1 by remember { mutableStateOf("") }
    var pass2 by remember { mutableStateOf("") }
    val nameError = FileSystemRepository.validateName(name.trim())
    val passError = when {
        !usePassword -> null
        pass1.length < 4 -> "Не короче 4 символов"
        pass1 != pass2 -> "Пароли не совпадают"
        else -> null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Сжать в архив") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(describe(targets), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Имя архива") },
                    suffix = { Text(if (format == ArchiveFormat.ZIP) ".zip" else ".7z") },
                    isError = nameError != null,
                    supportingText = { nameError?.let { Text(it) } },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = format == ArchiveFormat.ZIP, onClick = { format = ArchiveFormat.ZIP })
                    Text("ZIP (открывается везде)")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = format == ArchiveFormat.SEVEN_Z, onClick = { format = ArchiveFormat.SEVEN_Z })
                    Text("7z (сжимает сильнее)")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = usePassword, onCheckedChange = { usePassword = it })
                    Text("Защитить паролем (AES-256)")
                }
                if (usePassword) {
                    OutlinedTextField(
                        value = pass1, onValueChange = { pass1 = it }, singleLine = true,
                        label = { Text("Пароль") }, visualTransformation = PasswordVisualTransformation(),
                    )
                    OutlinedTextField(
                        value = pass2, onValueChange = { pass2 = it }, singleLine = true,
                        label = { Text("Повторите пароль") }, visualTransformation = PasswordVisualTransformation(),
                        isError = passError != null, supportingText = { passError?.let { Text(it) } },
                    )
                    Text(
                        "Пароль нигде не сохраняется. Без него архив открыть нельзя." +
                            if (format == ArchiveFormat.ZIP) " В ZIP имена файлов остаются видимыми." else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = nameError == null && passError == null,
                onClick = { onCreate(name.trim(), format, if (usePassword) pass1.toCharArray() else null) },
            ) { Text("Создать") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    )
}
