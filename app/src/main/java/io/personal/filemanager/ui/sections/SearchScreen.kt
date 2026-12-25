package io.personal.filemanager.ui.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import android.webkit.MimeTypeMap
import io.personal.filemanager.data.MediaRepository
import io.personal.filemanager.data.mergeReceivedSearch
import java.io.File
import java.util.Locale
import kotlinx.coroutines.withContext
import io.personal.filemanager.ui.components.rememberFileView
import io.personal.filemanager.ui.components.ViewModeButton
import io.personal.filemanager.ui.components.FilesPane
import io.personal.filemanager.ui.components.SelectionState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.personal.filemanager.AppContainer
import io.personal.filemanager.core.pluralRu
import io.personal.filemanager.data.FileEntry
import io.personal.filemanager.ui.LocalNavigator
import io.personal.filemanager.ui.isTelevisionUi
import io.personal.filemanager.ui.appViewModel
import io.personal.filemanager.ui.components.AllFilesAccessRequired
import io.personal.filemanager.ui.components.DateShown
import io.personal.filemanager.ui.components.EmptyState
import io.personal.filemanager.ui.components.LoadingBox
import io.personal.filemanager.ui.components.ScreenTopBar
import io.personal.filemanager.ui.components.rememberAllFilesAccess
import io.personal.filemanager.ui.components.tvRemoteFocus
import io.personal.filemanager.ui.theme.AppColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SearchState(val query: String = "", val loading: Boolean = false, val results: List<FileEntry>? = null)

class SearchViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()
    private var job: Job? = null

    fun search(query: String) {
        job?.cancel()
        if (query.isBlank()) {
            _state.value = SearchState(query = query)
            return
        }
        _state.value = _state.value.copy(query = query, loading = true)
        job = viewModelScope.launch {
            delay(300) // не искать на каждую букву
            val indexed = runCatching { container.media.searchCancellable(query) }.getOrDefault(emptyList())
            ensureActive()
            // Older Android's provider may omit valid received documents. Only
            // supplement actual retained receipt paths, never scan directories.
            val results = withContext(Dispatchers.IO) {
                val wanted = query.trim()
                val paths = container.transfer.history.entries.value
                    .filter { it.received && it.name.contains(wanted, ignoreCase = true) }
                    .map { it.path }
                if (paths.isEmpty() || !container.storage.hasAllFilesAccess()) indexed
                else {
                    val roots = listOf(File(container.storage.rootPath)) +
                        container.storage.removableVolumes().map { File(it.path) }
                    mergeReceivedSearch(indexed, paths, roots, wanted, MediaRepository.DEFAULT_LIMIT,
                        checkActive = { ensureActive() },
                        mimeTypeFor = { file ->
                            MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase(Locale.ROOT))
                        })
                }
            }
            ensureActive()
            _state.value = SearchState(query = query, loading = false, results = results)
        }
    }
}

/** Поиск по имени во всём индексе файлов. Поле ввода внизу — у большого пальца и над клавиатурой. */
@Composable
fun SearchScreen() {
    val navigator = LocalNavigator.current
    val hasAccess = rememberAllFilesAccess()
    val vm = appViewModel { SearchViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val selection = remember(state.query) { SelectionState() }
    LaunchedEffect(state.query, state.loading, state.results, hasAccess) {
        if (hasAccess && !state.loading) state.results?.let { current ->
            selection.reconcile(current.mapTo(HashSet()) { it.path })
        }
    }
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val view = rememberFileView("SEARCH")
    val tvUi = isTelevisionUi()
    // A selected TV search field is focusable without opening the keyboard.
    // The remote's center/Enter explicitly enters editing; typing still uses
    // the same Android IME and the same indexed search.
    var tvEditing by remember { mutableStateOf(false) }
    var tvImeSeen by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val tvImeVisible = tvUi && WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val resultsFocus = remember { FocusRequester() }
    val clearFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val hasResults = hasAccess && !state.results.isNullOrEmpty()
    LaunchedEffect(tvEditing) {
        if (tvUi && tvEditing) {
            withFrameNanos { }
            runCatching { focus.requestFocus() }
            withFrameNanos { }
            keyboard?.show()
        }
    }

    LaunchedEffect(tvUi, tvEditing, tvImeVisible) {
        if (!tvUi || !tvEditing) {
            tvImeSeen = false
        } else if (tvImeVisible) {
            tvImeSeen = true
        } else if (tvImeSeen) {
            // Native IME Back ends editing, while keeping the entered query.
            tvEditing = false
            tvImeSeen = false
        }
    }

    LaunchedEffect(Unit) {
        if (text.isNotBlank() && state.results == null) vm.search(text)
        runCatching { focus.requestFocus() }
    }

    // Only an explicit D-pad navigation request moves focus to the result.
    // A native field may consume arrows as cursor moves even when read-only.
    val focusResults: () -> Unit = {
        tvEditing = false
        keyboard?.hide()
        val accepted: Any? = runCatching { resultsFocus.requestFocus() }.getOrNull()
        if (accepted == null || accepted == false) focusManager.moveFocus(FocusDirection.Down)
    }

    val searchField: @Composable (Modifier) -> Unit = { fieldModifier ->
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                vm.search(it)
            },
            modifier = fieldModifier
                .focusRequester(focus)
                .then(if (tvUi) {
                    Modifier.testTag("nexus-search-field")
                        .focusProperties {
                            if (!tvImeVisible && hasResults) down = resultsFocus
                            if (!tvEditing && !tvImeVisible && text.isNotEmpty()) right = clearFocus
                        }
                        .tvRemoteFocus(RoundedCornerShape(18.dp))
                        .onFocusChanged { if (!it.hasFocus) tvEditing = false }
                        .onPreviewKeyEvent { event ->
                            // In a single-line TV field, explicit Down after the
                            // keyboard closes exits editing and reaches the real
                            // visible result. Keep native cursor/IME keys intact.
                            val goDown = !tvImeVisible && hasResults && event.key == Key.DirectionDown
                            val goRight = !tvImeVisible && !tvEditing && text.isNotEmpty() &&
                                event.key == Key.DirectionRight
                            if (goDown || goRight) {
                                return@onPreviewKeyEvent when (event.type) {
                                    KeyEventType.KeyDown -> true
                                    KeyEventType.KeyUp -> {
                                        if (goDown) focusResults() else clearFocus.requestFocus()
                                        true
                                    }
                                    else -> false
                                }
                            }
                            // Center can reopen the native keyboard after an IME Back.
                            // While editing, hardware Enter remains the IME Search action.
                            val ok = event.key == Key.DirectionCenter || (!tvEditing && event.key == Key.Enter)
                            if (!ok) false else when (event.type) {
                                KeyEventType.KeyDown -> true
                                KeyEventType.KeyUp -> {
                                    if (tvEditing) keyboard?.show() else tvEditing = true
                                    true
                                }
                                else -> false
                            }
                        }
                } else Modifier),
            readOnly = tvUi && !tvEditing,
            placeholder = { Text("Имя файла") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (!tvUi && text.isNotEmpty()) {
                    IconButton(onClick = { text = ""; vm.search("") }) {
                        Icon(Icons.Filled.Close, contentDescription = "Очистить")
                    }
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = if (tvUi) KeyboardActions(onSearch = {
                keyboard?.hide()
                tvEditing = false
            }) else KeyboardActions.Default,
            shape = RoundedCornerShape(18.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = AppColors.Card,
                unfocusedContainerColor = AppColors.Card,
                unfocusedBorderColor = AppColors.CardBorder,
            ),
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding(),
    ) {
        val results = state.results
        ScreenTopBar(
            title = "Поиск",
            subtitle = when {
                results == null -> "по именам файлов во всей памяти"
                else -> "Найдено: " + pluralRu(results.size, "файл", "файла", "файлов")
            },
            onBack = { navigator.back() },
            actions = { ViewModeButton(view) },
        )
        if (tvUi) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                searchField(Modifier.weight(1f))
                if (text.isNotEmpty()) {
                    // Independent remote focus target, not a nested cursor icon.
                    IconButton(
                        modifier = Modifier.focusRequester(clearFocus)
                            .focusProperties {
                                left = focus
                                if (hasResults) down = resultsFocus
                            }
                            .tvRemoteFocus().testTag("nexus-search-clear"),
                        onClick = {
                            tvEditing = false
                            keyboard?.hide()
                            runCatching { focus.requestFocus() }
                            text = ""
                            vm.search("")
                        },
                    ) { Icon(Icons.Filled.Close, contentDescription = "Очистить") }
                }
            }
        }
        Box(Modifier.weight(1f)) {
            when {
                !hasAccess -> AllFilesAccessRequired()
                state.loading && results == null -> LoadingBox()
                results == null -> EmptyState(Icons.Filled.Search, "Что найти?", if (tvUi) "Введите часть имени файла." else "Введите часть имени файла внизу экрана.")
                results.isEmpty() -> EmptyState(Icons.Filled.SearchOff, "Ничего не найдено", "Проверьте написание или введите другую часть имени.")
                else -> FilesPane(entries = results, view = view, dateShown = DateShown.MODIFIED,
                    selection = selection, firstVisibleFocus = if (tvUi) resultsFocus else null)
            }
        }
        if (!tvUi) searchField(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp))
    }
}
