package io.personal.filemanager.ui.viewer

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.focus.onFocusChanged
import io.personal.filemanager.ui.isTelevisionUi
import io.personal.filemanager.ui.components.tvRemoteFocus
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.FileEntry
import io.personal.filemanager.data.TextFileEditor
import io.personal.filemanager.data.TextLoader
import io.personal.filemanager.data.TextResult
import io.personal.filemanager.ui.FileActions
import io.personal.filemanager.ui.LocalNavigator
import io.personal.filemanager.ui.ops.LocalFileOps
import io.personal.filemanager.ui.appViewModel
import io.personal.filemanager.ui.appContainer
import io.personal.filemanager.ui.components.EmptyState
import io.personal.filemanager.ui.components.LoadingBox
import io.personal.filemanager.ui.components.ScreenTopBar
import io.personal.filemanager.ui.components.card
import io.personal.filemanager.ui.theme.AppColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val LINES_PER_CHUNK = 120
/** Вставка по позиции курсора с заменой выделения; не превращает текст в одну строку. */
internal fun insertAtSelection(value: TextFieldValue, inserted: String): TextFieldValue {
    val begin = value.selection.min.coerceIn(0, value.text.length)
    val end = value.selection.max.coerceIn(begin, value.text.length)
    val result = buildString(value.text.length - (end - begin) + inserted.length) {
        append(value.text, 0, begin)
        append(inserted)
        append(value.text, end, value.text.length)
    }
    return TextFieldValue(result, selection = TextRange(begin + inserted.length))
}

internal class TextViewerViewModel(private val path: String, private val allowDraft: Boolean, private val storage: TextMarks) : ViewModel() {
    private val _result = MutableStateFlow<TextResult?>(null)
    val result: StateFlow<TextResult?> = _result.asStateFlow()

    var chunks: List<String> = emptyList()
        private set
    var editing by mutableStateOf(false)
        private set
    var isNew by mutableStateOf(false)
        private set
    var content by mutableStateOf(TextFieldValue(""))
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    var marks by mutableStateOf(emptyList<TextRange>())
        private set
    private var savedMarks = emptyList<TextRange>()
    private var savedText = ""
    private var snapshot: TextFileEditor.Snapshot? = null
    val modified: Boolean get() = content.text != savedText
    val canEdit: Boolean get() = isNew || (snapshot != null && (_result.value as? TextResult.Ok)?.truncated == false)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val file = File(path)
            if (allowDraft && !file.exists()) {
                withContext(Dispatchers.Main) {
                    isNew = true
                    editing = true
                    content = TextFieldValue("")
                    savedText = ""
                    _result.value = TextResult.Ok("", "UTF-8", false, 0)
                }
                return@launch
            }
            val r = TextLoader.load(file)
            val original = (r as? TextResult.Ok)?.text
            val snap = if (r is TextResult.Ok && !r.truncated) TextFileEditor.snapshot(file, r.charsetName) else null
            val loadedMarks = snap?.let { storage.read(it.sha256, original.orEmpty().length) }.orEmpty()
            val blocks = original?.lines()?.chunked(LINES_PER_CHUNK) { it.joinToString("\n") }.orEmpty()
            withContext(Dispatchers.Main) {
                savedMarks = loadedMarks
                marks = loadedMarks
                chunks = blocks
                savedText = original.orEmpty()
                content = TextFieldValue(savedText)
                snapshot = snap
                _result.value = r
            }
        }
    }

    fun toggleMark() {
        val range = content.selection
        if (!canEdit || busy || range.collapsed) return
        val normalized = TextRange(range.min, range.max)
        val removing = normalized in marks
        val others = marks.filterNot { it.min < range.max && range.min < it.max }
        marks = if (removing) others else (others + normalized).sortedBy { it.min }
        if (!modified && snapshot != null) {
            savedMarks = marks
            storage.write(checkNotNull(snapshot).sha256, marks)
        }
        message = when {
            modified -> "Метки применятся после сохранения файла"
            removing -> "Метка снята"
            else -> "Нажмите на выделенный фрагмент, чтобы скопировать"
        }
    }

    fun select(range: TextRange) {
        content = content.copy(selection = range, composition = null)
    }

    fun edit() {
        if (canEdit) { editing = true; message = null }
    }

    fun change(value: TextFieldValue) {
        // Лимит по символам — дешёвый верхний барьер во время печати.
        // Точное ограничение в байтах проверяется при вставке и сохранении.
        if (value.text.length > TextFileEditor.MAX_EDIT_BYTES) {
            message = "Максимальный размер редактируемого файла — 12 МБ"
            return
        }
        marks = shiftMarks(content.text, value.text, marks)
        content = value
        message = null
    }

    fun paste(text: String) {
        if (!canEdit || busy || !editing) return
        val candidate = insertAtSelection(content, text)
        val charset = snapshot?.charsetName ?: if (isNew) "UTF-8" else return
        val problem = TextFileEditor.validationError(candidate.text, charset)
        if (problem != null) { message = problem; return }
        marks = shiftMarks(content.text, candidate.text, marks)
        content = candidate
        message = null
    }

    fun showMessage(value: String) { message = value }

    fun discard() {
        marks = savedMarks
        content = TextFieldValue(savedText)
        editing = false
        message = null
    }

    fun formatJson() {
        if (content.text.length > 2_000_000) {
            message = "Большой JSON можно редактировать и сохранять, но автоформатирование ограничено 2 млн символов."
            return
        }
        val formatted = JsonPrettyPrinter.format(content.text)
        if (formatted.isSuccess) {
            val pretty = formatted.getOrThrow()
            val charset = snapshot?.charsetName ?: if (isNew) "UTF-8" else return
            val problem = TextFileEditor.validationError(pretty, charset)
            if (problem != null) {
                message = "Не удалось форматировать: $problem"
                return
            }
            marks = shiftMarks(content.text, pretty, marks)
            content = content.copy(text = pretty, selection = TextRange(pretty.length))
            message = "JSON отформатирован. Для записи нажмите «Сохранить»."
        } else {
            message = "Некорректный JSON: проверьте скобки, кавычки и запятые"
        }
    }

    fun save(onSaved: () -> Unit) {
        if (busy || !editing) return
        val current = snapshot
        if (!modified && !isNew) {
            message = "Изменений нет"
            return
        }
        busy = true
        val textToSave = content.text
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                if (isNew) TextFileEditor.create(File(path), textToSave)
                else if (current != null) TextFileEditor.save(File(path), textToSave, current)
                else TextFileEditor.Result.Failure("Файл недоступен для сохранения")
            }
            when (outcome) {
                is TextFileEditor.Result.Saved -> {
                    snapshot = outcome.snapshot
                    savedMarks = marks
                    storage.write(outcome.snapshot.sha256, marks)
                    isNew = false
                    savedText = textToSave
                    val newResult = TextResult.Ok(
                        text = textToSave,
                        charsetName = outcome.snapshot.charsetName,
                        truncated = false,
                        totalBytes = File(path).length(),
                    )
                    chunks = textToSave.lines().chunked(LINES_PER_CHUNK) { it.joinToString("\n") }
                    _result.value = newResult
                    message = "Сохранено"
                    onSaved()
                }
                TextFileEditor.Result.ChangedExternally ->
                    message = "Файл изменился в другом приложении. Сохранение отменено во избежание потери данных."
                is TextFileEditor.Result.Failure -> message = outcome.message
            }
            busy = false
        }
    }
}

private val monospaceExtensions = setOf(
    "json", "yaml", "yml", "xml", "log", "csv", "tsv", "ini", "conf", "cfg", "toml",
    "kt", "kts", "java", "py", "js", "ts", "sh", "bash", "sql", "gradle", "properties", "env",
)

/** Просмотр и редактирование небольших документов без потери кодировки. */
@Composable
fun TextViewerScreen(path: String, autoEdit: Boolean = false) {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val vm = appViewModel(key = (if (autoEdit) "edit-" else "text-") + path) {
        TextViewerViewModel(path, allowDraft = autoEdit, storage = TextMarks(context.applicationContext, path))
    }
    val result by vm.result.collectAsStateWithLifecycle()
    val file = remember(path) { File(path) }
    val extension = file.extension.lowercase()
    val entry = remember(path) { FileEntry.from(file) }
    val tv = isTelevisionUi()
    var mono by remember(path) { mutableStateOf(extension in monospaceExtensions) }
    var selecting by remember(path) { mutableStateOf(false) }
    var extending by remember(path) { mutableStateOf(false) }
    var showMarks by remember(path) { mutableStateOf(false) }
    var more by remember(path) { mutableStateOf(false) }
    var line by remember(path) { mutableStateOf(0) }
    var focused by remember(path) { mutableStateOf(false) }
    val actions = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val starts by androidx.compose.runtime.produceState<IntArray?>(null, result, tv) {
        value = null
        val text = (result as? TextResult.Ok)?.text
        if (tv && text != null) value = withContext(Dispatchers.Default) { lineStarts(text) }
    }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmEmpty by remember { mutableStateOf(false) }
    val fileOps = LocalFileOps.current
    val opsVersion by appContainer().operations.version.collectAsStateWithLifecycle()
    LaunchedEffect(opsVersion) {
        if (opsVersion > 0 && !vm.isNew && result is TextResult.Ok && !file.exists()) navigator.back()
    }
    val syntax = remember(extension) { SyntaxHighlight(extension) }
    val operations = appContainer().operations
    val onSaved = { operations.rescan(listOf(path)); FileActions.toast(context, "Файл сохранён") }

    fun pasteFromClipboard() {
        val pasted = try {
            val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
            if (clip == null || clip.itemCount == 0) null
            else clip.getItemAt(0).coerceToText(context)?.toString()
        } catch (_: Exception) { null }
        if (pasted == null) vm.showMessage("В буфере обмена нет доступного текста")
        else vm.paste(pasted)
    }

    fun copyText(contents: String, message: String, verify: Boolean = false): Boolean {
        if (contents.isEmpty()) {
            vm.showMessage("Нет текста для копирования")
            return false
        }
        return try {
            val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
            clipboard.setPrimaryClip(ClipData.newPlainText(file.name, contents))
            if (verify) {
                val clip = clipboard.primaryClip
                check(clip != null && clip.itemCount > 0 && clip.getItemAt(0).text?.toString() == contents)
            }
            FileActions.toast(context, message)
            true
        } catch (_: Exception) {
            vm.showMessage("Не удалось скопировать. Попробуйте выбрать меньший фрагмент.")
            false
        }
    }

    fun copyAll() {
        val displayed = result as? TextResult.Ok ?: return
        copyText(vm.content.text, if (!vm.editing && displayed.truncated) "Скопирована только отображаемая часть"
            else "Весь текст скопирован")
    }
    fun selectText(range: TextRange) {
        vm.select(range)
        selecting = true
        extending = true
    }
    fun copySelection(cut: Boolean) {
        val value = vm.content
        val range = value.selection
        if (range.collapsed || vm.busy || (cut && !vm.canEdit)) return
        if (copyText(value.text.substring(range.min, range.max), "Выделенный текст скопирован", verify = cut) && cut) {
            vm.edit()
            vm.change(insertAtSelection(value, ""))
            selecting = false
            extending = false
        }
    }

    val editorFocus = remember { FocusRequester() }
    LaunchedEffect(vm.editing, selecting) {
        if (vm.editing || selecting) editorFocus.requestFocus()
    }

    LaunchedEffect(autoEdit, result) {
        if (autoEdit && vm.canEdit && !vm.editing) vm.edit()
    }

    fun leaveEditor() {
        if (vm.busy) return
        if (selecting) {
            if (!vm.editing) starts?.let {
                val pos = it.binarySearch(vm.content.selection.min)
                line = if (pos >= 0) pos else -pos - 2
            }
            selecting = false
            extending = false
            vm.select(TextRange(vm.content.selection.end))
        } else if (!vm.editing) navigator.back()
        else if (vm.isNew) {
            if (vm.modified) confirmDiscard = true else navigator.back()
        } else if (vm.modified) confirmDiscard = true
        else vm.discard()
    }

    val saveAction: () -> Unit = {
        if (vm.isNew && vm.content.text.isEmpty()) confirmEmpty = true
        else vm.save(onSaved)
    }
    val deleteAction: () -> Unit = {
        if (vm.isNew) {
            if (vm.modified) confirmDiscard = true else navigator.back()
        } else if (file.exists()) {
            fileOps.delete(listOf(FileEntry.from(file)))
        }
    }

    BackHandler(enabled = vm.editing || selecting) { leaveEditor() }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Несохранённые изменения") },
            text = { Text("Изменения в файле не сохранены. Отменить редактирование?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    if (vm.isNew) navigator.back() else vm.discard()
                }) {
                    Text("Не сохранять")
                }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Продолжить редактирование") } },
        )
    }

    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text("Создать пустой файл?") },
            text = { Text("В файле пока нет текста. Он появится в памяти только после подтверждения.") },
            confirmButton = {
                TextButton(onClick = { confirmEmpty = false; vm.save(onSaved) }) {
                    Text("Создать пустой файл")
                }
            },
            dismissButton = { TextButton(onClick = { confirmEmpty = false }) { Text("Вернуться") } },
        )
    }

    if (showMarks) AlertDialog(
        onDismissRequest = { showMarks = false },
        title = { Text("Моно · нажмите для копирования") },
        text = {
            LazyColumn(Modifier.heightIn(max = 280.dp)) {
                items(vm.marks) { mark ->
                    val marked = vm.content.text.substring(mark.min, mark.max)
                    Row(Modifier.fillMaxWidth()) {
                        TextButton(onClick = {
                            if (copyText(marked, "Фрагмент скопирован")) showMarks = false
                        }, modifier = Modifier.weight(1f).tvRemoteFocus()) {
                            Text(marked, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = {
                            vm.select(mark)
                            vm.toggleMark()
                            if (vm.marks.isEmpty()) showMarks = false
                        }, modifier = Modifier.tvRemoteFocus()) { Text("Снять") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showMarks = false }) { Text("Закрыть") } },
    )
    if (more) AlertDialog(
        onDismissRequest = { more = false },
        title = { Text("Действия с текстом") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                @Composable fun action(label: String, run: () -> Unit) {
                    TextButton(onClick = { more = false; run() }, modifier = Modifier.fillMaxWidth().tvRemoteFocus()) {
                        Text(label)
                    }
                }
                action(if ((result as? TextResult.Ok)?.truncated == true) "Копировать часть" else "Копировать всё") { copyAll() }
                action("Выделить всё") { selectText(TextRange(0, vm.content.text.length)) }
                action(if (mono) "Обычный шрифт" else "Моноширинный шрифт") { mono = !mono }
                if (vm.editing && extension == "json") action("Формат JSON") { vm.formatJson() }
                if (!vm.isNew) {
                    action("Поделиться файлом") { FileActions.share(context, listOf(FileEntry.from(file))) }
                    action("Открыть в другом приложении") { FileActions.openExternally(context, entry) }
                    if (vm.editing) action("Удалить файл") { deleteAction() }
                }
            }
        },
        confirmButton = { TextButton(onClick = { more = false }) { Text("Закрыть") } },
    )

    Column(Modifier.fillMaxSize()) {
        val ok = result as? TextResult.Ok
        ScreenTopBar(
            title = file.name,
            subtitle = if (vm.isNew) "Новый файл • не сохранён" else ok?.let {
                "${it.charsetName} • ${formatSize(it.totalBytes)}" +
                    (if (it.truncated) " • показано начало" else if (vm.editing) " • редактор" else "") +
                    (if (!tv) "" else if (selecting) (if (extending) " • ← → выделение   OK — действия" else " • ← → курсор   OK — действия") else if (vm.editing) " • OK — действия" else " • ↑↓ строки   OK — копировать   → действия")
            },
            onBack = { leaveEditor() },
            actions = {
                if (vm.editing) {
                    IconButton(onClick = saveAction, enabled = !vm.busy && (vm.modified || vm.isNew)) {
                        Icon(Icons.Filled.Save, contentDescription = "Сохранить")
                    }
                } else if (vm.canEdit) {
                    IconButton(onClick = { selecting = false; extending = false; vm.edit() }) {
                        Icon(Icons.Filled.Edit, contentDescription = "Редактировать")
                    }
                }
            },
        )
        Box(Modifier.weight(1f)) {
            when (val r = result) {
                null -> LoadingBox()
                is TextResult.Error -> EmptyState(Icons.Filled.ErrorOutline, "Не удалось открыть", r.message)
                TextResult.Binary -> EmptyState(
                    Icons.Filled.ErrorOutline,
                    "Похоже на двоичный файл",
                    "Его нельзя показать как текст. Откройте в подходящем приложении или отправьте.",
                    action = { Button(onClick = { FileActions.openExternally(context, entry) }) { Text("Открыть в другом приложении") } },
                )
                is TextResult.Ok -> if (vm.editing || selecting) {
                    BasicTextField(
                        value = vm.content,
                        readOnly = !vm.editing || vm.busy,
                        onValueChange = {
                            // Android TV collapses selection on focus loss to the action row.
                            if (!tv || focused || it.text != vm.content.text || !it.selection.collapsed) {
                                if (vm.editing) vm.change(it) else vm.select(it.selection)
                            }
                        },
                        modifier = Modifier.fillMaxSize().focusRequester(editorFocus)
                            .onFocusChanged { focused = it.isFocused }
                            .onPreviewKeyEvent { key ->
                                if (!tv) return@onPreviewKeyEvent false
                                when (key.key) {
                                    Key.DirectionCenter, Key.Enter -> {
                                        if (key.key == Key.Enter && vm.editing && !selecting) return@onPreviewKeyEvent false
                                        if (key.type == KeyEventType.KeyDown) { focused = false; actions.requestFocus() }
                                        true
                                    }
                                    Key.DirectionLeft, Key.DirectionRight -> {
                                        if (!selecting) return@onPreviewKeyEvent false
                                        if (key.type == KeyEventType.KeyDown) vm.select(moveTextEdge(
                                            vm.content.text, vm.content.selection, if (key.key == Key.DirectionLeft) -1 else 1, extending))
                                        true
                                    }
                                    else -> false
                                }
                            }.tvRemoteFocus().padding(horizontal = 16.dp, vertical = 12.dp),
                        textStyle = TextStyle(
                            color = AppColors.TextPrimary,
                            fontFamily = if (mono || !tv) FontFamily.Monospace else FontFamily.Default,
                            fontSize = 14.sp,
                            lineHeight = 21.sp,
                        ),
                        cursorBrush = SolidColor(AppColors.Accent),
                        visualTransformation = syntax,
                    )
                } else if (tv) {
                    val offsets = starts
                    if (offsets == null) LoadingBox()
                    else TvTextReader(r.text, offsets, mono, syntax, line, { line = it },
                        { range -> copyText(r.text.substring(range.min, range.max), "Строка скопирована") },
                        ::selectText, actions, vm.marks)
                } else {
                    TextBody(vm.chunks, r, mono, syntax)
                }
            }
        }

        if (vm.message != null) {
            Text(
                vm.message.orEmpty(),
                color = if (vm.message == "Сохранено") AppColors.Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .card(RoundedCornerShape(18.dp))
                .padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            if (tv && ok != null) {
                val range = vm.content.selection
                val offsets = starts
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    @Composable fun tool(label: String, first: Boolean = false, run: () -> Unit) {
                        TextButton(onClick = run, enabled = !vm.busy,
                            modifier = (if (first) Modifier.focusRequester(actions) else Modifier).tvRemoteFocus()) {
                            Text(label, fontSize = 14.sp)
                        }
                    }
                    if (!vm.editing && !selecting) {
                        tool("Выделить", true) {
                            if (offsets != null) selectText(lineSelection(ok.text, offsets, line.coerceIn(offsets.indices)))
                        }
                        if (vm.canEdit) tool("Редактировать") {
                            vm.select(TextRange(offsets?.getOrNull(line) ?: 0))
                            vm.edit()
                        }
                        if (vm.marks.isNotEmpty()) tool("Моно · ${vm.marks.size}") { showMarks = true }
                        tool(if (ok.truncated) "Копировать часть" else "Копировать всё") { copyAll() }
                    } else {
                        if (!range.collapsed) {
                            tool("Копировать", true) { copySelection(false) }
                            if (vm.canEdit) {
                                tool("Вырезать") { copySelection(true) }
                                tool(if (TextRange(range.min, range.max) in vm.marks) "Снять моно" else "Моно") {
                                    vm.toggleMark()
                                    if (selecting) leaveEditor()
                                }
                            }
                        }
                        tool(if (extending) "Двигать курсор" else "Выделять ← →", range.collapsed) {
                            if (extending) vm.select(TextRange(range.min))
                            extending = !extending
                            selecting = true
                            editorFocus.requestFocus()
                        }
                        if (vm.editing) {
                            if (range.collapsed) tool("Клавиатура") {
                                selecting = false
                                extending = false
                                editorFocus.requestFocus()
                                keyboard?.show()
                            }
                            tool("Вставить") { pasteFromClipboard() }
                            tool("Сохранить") { saveAction() }
                        }
                        tool(if (selecting) "Готово" else "Отмена") { leaveEditor() }
                    }
                    tool("Ещё") { more = true }
                }
            } else if (vm.editing) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = saveAction,
                        enabled = !vm.busy && (vm.modified || vm.isNew),
                        modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                        shape = RoundedCornerShape(15.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF174C3C),
                            contentColor = Color(0xFFB6F3D6),
                            disabledContainerColor = AppColors.Card,
                            disabledContentColor = AppColors.TextSecondary,
                        ),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text("Сохранить", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                    OutlinedButton(
                        onClick = { leaveEditor() },
                        enabled = !vm.busy,
                        modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                        shape = RoundedCornerShape(15.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = AppColors.Card,
                            contentColor = AppColors.TextPrimary,
                        ),
                        border = BorderStroke(1.dp, AppColors.CardBorder),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text("Отмена", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                    OutlinedButton(
                        onClick = deleteAction,
                        enabled = !vm.busy,
                        modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                        shape = RoundedCornerShape(15.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = Color(0xFF321B20),
                            contentColor = AppColors.Danger,
                        ),
                        border = BorderStroke(1.dp, AppColors.Danger.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) {
                        Icon(Icons.Filled.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Удалить", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onClick = { pasteFromClipboard() }, enabled = !vm.busy, modifier = Modifier.weight(1f)) {
                        Text("Вставить", fontSize = 13.sp, maxLines = 1)
                    }
                    TextButton(onClick = { copyAll() }, modifier = Modifier.weight(1f)) {
                        Text("Копировать всё", fontSize = 13.sp, maxLines = 1)
                    }
                    if (extension == "json") {
                        TextButton(onClick = { vm.formatJson() }, enabled = !vm.busy, modifier = Modifier.weight(1f)) {
                            Text("Формат JSON", fontSize = 13.sp, maxLines = 1)
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    if (vm.canEdit) {
                        TextButton(onClick = { vm.edit() }, modifier = Modifier.weight(1f)) {
                            Text("Редактировать", fontSize = 12.sp, maxLines = 1)
                        }
                    }
                    if (ok != null) {
                        TextButton(onClick = { copyAll() }, modifier = Modifier.weight(1f)) {
                            Text(if (ok.truncated) "Копировать часть" else "Копировать всё",
                                fontSize = 12.sp, maxLines = 1)
                        }
                    }
                    TextButton(onClick = { FileActions.share(context, listOf(FileEntry.from(file))) },
                        modifier = Modifier.weight(1f)) {
                        Text("Поделиться", fontSize = 12.sp, maxLines = 1)
                    }
                }
                TextButton(onClick = { FileActions.openExternally(context, entry) },
                    modifier = Modifier.align(androidx.compose.ui.Alignment.End)) {
                    Text("Открыть в другом приложении", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun TextBody(chunks: List<String>, result: TextResult.Ok, mono: Boolean, syntax: SyntaxHighlight) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        if (result.truncated) {
            item {
                Text(
                    "Файл большой: показаны первые ${formatSize(TextLoader.DEFAULT_LIMIT_BYTES.toLong())}. " +
                        "Полностью — через «Открыть в…».",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }
        items(chunks) { chunk ->
            SelectionContainer {
                Text(
                    syntax.filter(AnnotatedString(chunk)).text,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
                        fontSize = if (mono) 13.sp else 15.sp,
                    ),
                )
            }
        }
    }
}
