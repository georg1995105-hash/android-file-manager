package io.personal.filemanager.ui.personal

import androidx.activity.compose.BackHandler
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets

import androidx.compose.ui.platform.testTag
import androidx.compose.ui.focus.focusProperties
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.outlined.Add
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.widthIn
import android.content.res.Configuration
import android.view.ViewTreeObserver
import io.personal.filemanager.ui.components.card
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.produceState
import androidx.compose.material.icons.filled.Language
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import io.personal.filemanager.ui.components.tapClickable
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.ui.text.font.FontWeight
import io.personal.filemanager.data.settings.FileViewMode
import io.personal.filemanager.data.settings.UiConfig
import io.personal.filemanager.data.settings.viewMode
import io.personal.filemanager.data.links.SiteIcons
import io.personal.filemanager.ui.components.tvRemoteFocus
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.filemanager.core.formatShortDate
import io.personal.filemanager.data.db.Link
import io.personal.filemanager.data.db.LinkRules
import io.personal.filemanager.data.ops.FileOperations
import io.personal.filemanager.data.ops.uniqueTarget
import io.personal.filemanager.ui.FileActions
import io.personal.filemanager.ui.LocalNavigator
import io.personal.filemanager.ui.appContainer
import io.personal.filemanager.ui.components.EmptyState
import io.personal.filemanager.ui.components.ScreenTopBar
import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.ui.theme.NexusLayer
import io.personal.filemanager.ui.theme.nexusMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Ссылки: название, URL, заметка; поиск, открытие в браузере, копирование, отправка, экспорт. */
@Composable
fun LinksScreen(showBack: Boolean = true) {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val container = appContainer()
    val links by container.personal.links.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<Link?>(null) }
    var deleting by remember { mutableStateOf<Link?>(null) }
    val iconsOn by container.settings.linkIcons.collectAsStateWithLifecycle(initialValue = true)
    val config by container.settings.uiConfig.collectAsStateWithLifecycle(initialValue = UiConfig.defaults())
    val grid = config.viewMode("LINKS") == FileViewMode.GRID
    var topMenu by remember { mutableStateOf(false) }

    val configuration = LocalConfiguration.current
    val isTv = (configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
    val wide = isTv || configuration.screenWidthDp >= 720
    // On TV, navigation focus is not text editing. A read-only field can
    // receive D-pad focus without starting the native IME (including API 28).
    // Only the remote's explicit OK/Enter enters editing.
    val linkSearchFocus = remember { FocusRequester() }
    val linkSearchKeyboard = LocalSoftwareKeyboardController.current
    var tvSearchEditing by remember { mutableStateOf(false) }
    val linkSearchClearFocus = remember { FocusRequester() }
    var tvSearchImeSeen by remember { mutableStateOf(false) }
    val tvSearchImeVisible = isTv && WindowInsets.ime.getBottom(LocalDensity.current) > 0
    LaunchedEffect(isTv, tvSearchEditing) {
        if (isTv && tvSearchEditing) {
            withFrameNanos { }
            runCatching { linkSearchFocus.requestFocus() }
            withFrameNanos { }
            linkSearchKeyboard?.show()
        }
    }
    LaunchedEffect(isTv, tvSearchEditing, tvSearchImeVisible) {
        if (!isTv || !tvSearchEditing) {
            tvSearchImeSeen = false
        } else if (tvSearchImeVisible) {
            tvSearchImeSeen = true
        } else if (tvSearchImeSeen) {
            // The real native IME was visible and Back dismissed it.
            // Retain the query and field focus, but resume navigation mode.
            tvSearchEditing = false
            tvSearchImeSeen = false
        }
    }
    // Only keep requesters for composed items, never the entire personal collection.
    val rowFocus = remember { mutableMapOf<Long, FocusRequester>() }
    val addFocus = remember { FocusRequester() }
    var returnFromEditor by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(returnFromEditor, editing) {
        val id = returnFromEditor ?: return@LaunchedEffect
        if (!isTv || editing != null) return@LaunchedEffect
        withFrameNanos { }
        runCatching { (rowFocus[id] ?: addFocus).requestFocus() }
        returnFromEditor = null
    }
    var openedWithRemote by rememberSaveable { mutableStateOf<Long?>(null) }
    val view = LocalView.current
    if (isTv) DisposableEffect(view) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { regained ->
            if (regained) openedWithRemote?.let { id ->
                openedWithRemote = null
                view.post { rowFocus[id]?.let { runCatching { it.requestFocus() } } }
            }
        }
        observer.addOnWindowFocusChangeListener(listener)
        onDispose { if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener) }
    }
    fun openLink(link: Link) {
        if (launchSavedLink(context, link.url) && isTv) openedWithRemote = link.id
    }
    fun newLink() = Link(0, "", "", "", 0, 0)
    fun dismissLinkEditor(link: Link) {
        if (isTv) returnFromEditor = link.id
        editing = null
    }
    fun saveLinkEditor(link: Link, title: String, url: String, note: String) {
        val now = System.currentTimeMillis()
        scope.launch {
            container.personal.saveLink(link.copy(title = title, url = url, note = note,
                created = if (link.id == 0L) now else link.created, updated = now))
        }
        dismissLinkEditor(link)
    }

    // TV uses the same component colors and storage actions, but a normal
    // in-app editor rather than multiple simultaneous native input connections
    // in a floating window. Android 9 can leave the URI editor focused after
    // hiding the keyboard and navigating down in the old multi-editor dialog.
    val tvEdit = editing
    if (isTv && tvEdit != null) {
        TvLinkEditor(
            initial = tvEdit,
            onDismiss = { dismissLinkEditor(tvEdit) },
            onSave = { title, url, note -> saveLinkEditor(tvEdit, title, url, note) },
        )
        return
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        val list = links
        ScreenTopBar(
            title = "Ссылки",
            subtitle = list?.let { "Всего: ${it.size}" },
            onBack = if (showBack) ({ navigator.back() }) else null,
            actions = {
                if (!list.isNullOrEmpty()) {
                    TextButton(modifier = Modifier.tvRemoteFocus(), onClick = {
                        scope.launch {
                            runCatching { exportLinks(container, list) }
                                .onSuccess { FileActions.toast(context, "Экспортировано: Загрузки/${it.name}") }
                                .onFailure { FileActions.toast(context, it.message ?: "Ошибка экспорта") }
                        }
                    }) { Text("Экспорт") }
                }
                IconButton(onClick = { scope.launch { container.settings.updateUiConfig {
                    it.copy(viewModes = it.viewModes + ("LINKS" to (if (grid) FileViewMode.LIST else FileViewMode.GRID).name))
                } } }, modifier = Modifier.tvRemoteFocus()) {
                    Icon(if (grid) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView,
                        contentDescription = if (grid) "Список" else "Сетка")
                }
                Box {
                    IconButton(onClick = { topMenu = true }, modifier = Modifier.tvRemoteFocus()) { Icon(Icons.Filled.MoreVert, contentDescription = "Меню") }
                    DropdownMenu(expanded = topMenu, onDismissRequest = { topMenu = false }) {
                        DropdownMenuItem(
                            modifier = Modifier.tvRemoteFocus(),
                            text = { Text(if (iconsOn) "Не загружать значки сайтов" else "Загружать значки сайтов") },
                            onClick = { topMenu = false; scope.launch { container.settings.setLinkIcons(!iconsOn) } },
                        )
                    }
                }
            },
        )
        val filtered = remember(list, query) { list.orEmpty().filter {
            query.isBlank() || it.title.contains(query, true) || it.url.contains(query, true) || it.note.contains(query, true)
        } }
        if (!list.isNullOrEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    readOnly = isTv && !tvSearchEditing,
                    keyboardOptions = if (isTv) KeyboardOptions(imeAction = ImeAction.Search) else KeyboardOptions.Default,
                    keyboardActions = if (isTv) KeyboardActions(onSearch = {
                        linkSearchKeyboard?.hide()
                        tvSearchEditing = false
                    }) else KeyboardActions.Default,
                    placeholder = { Text("Поиск ссылок") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        // A TV Clear action must be a sibling focus target, not a
                        // descendant of the focus-owning Android EditText.
                        if (!isTv && query.isNotEmpty()) IconButton(
                            modifier = Modifier.tvRemoteFocus(),
                            onClick = { query = "" },
                        ) { Icon(Icons.Filled.Close, contentDescription = "Очистить") }
                    },
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedBorderColor = AppColors.Accent,
                        unfocusedBorderColor = Color.Transparent,
                    ),
                    modifier = Modifier.weight(1f)
                        .then(if (isTv) Modifier.focusRequester(linkSearchFocus) else Modifier)
                        .tvRemoteFocus(RoundedCornerShape(18.dp))
                        .then(if (isTv) Modifier.testTag("nexus_links_search")
                            .onFocusChanged { if (!it.hasFocus) tvSearchEditing = false }
                            .onPreviewKeyEvent { event ->
                                // Read-only remote navigation: BasicTextField itself can
                                // otherwise consume Right as a cursor move after IME Back.
                                // Do not intercept cursor navigation while editing.
                                if (!tvSearchEditing && !tvSearchImeVisible &&
                                    event.key == Key.DirectionRight
                                ) {
                                    return@onPreviewKeyEvent when (event.type) {
                                        KeyEventType.KeyDown -> true
                                        KeyEventType.KeyUp -> {
                                            if (query.isNotEmpty()) linkSearchClearFocus.requestFocus()
                                            else addFocus.requestFocus()
                                            true
                                        }
                                        else -> false
                                    }
                                }
                                // Allow the native IME hardware Search while on-screen.
                                val ok = event.key == Key.DirectionCenter ||
                                    (event.key == Key.Enter && !tvSearchImeVisible)
                                if (!ok) {
                                    false
                                } else when (event.type) {
                                    KeyEventType.KeyDown -> true
                                    KeyEventType.KeyUp -> {
                                        if (tvSearchEditing) linkSearchKeyboard?.show() else tvSearchEditing = true
                                        true
                                    }
                                    else -> false
                                }
                            } else Modifier)
                        .nexusMaterial(RoundedCornerShape(18.dp), NexusLayer.Recess),
                )
                if (isTv && query.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        modifier = Modifier
                            .focusRequester(linkSearchClearFocus)
                            .focusProperties {
                                left = linkSearchFocus
                                right = addFocus
                            }
                            .tvRemoteFocus()
                            .testTag("nexus_links_search_clear"),
                        onClick = {
                            // Return to the read-only search field before removal
                            // of this conditional focus target. Never open the IME.
                            tvSearchEditing = false
                            linkSearchKeyboard?.hide()
                            linkSearchFocus.requestFocus()
                            query = ""
                        },
                    ) { Icon(Icons.Filled.Close, contentDescription = "Очистить") }
                }
                Spacer(Modifier.width(8.dp))
                LinksAddAction(
                    withText = wide,
                    modifier = Modifier.focusRequester(addFocus)
                        .then(if (isTv) Modifier.focusProperties {
                            left = if (query.isNotEmpty()) linkSearchClearFocus else linkSearchFocus
                        } else Modifier),
                    onClick = { editing = newLink() }
                )
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f)) {
            when {
                list == null -> Unit
                list.isEmpty() -> EmptyState(
                    Icons.Filled.Link,
                    "Ссылок пока нет",
                    "Ссылки хранятся только на этом устройстве и открываются в установленном браузере. Приложение обращается к сайту " +
                        "ссылки только за его значком (по HTTPS, без передачи других данных); это можно выключить в меню.",
                    action = { LinksAddAction(withText = true, modifier = Modifier.focusRequester(addFocus),
                        onClick = { editing = newLink() }) },
                )
                filtered.isEmpty() -> EmptyState(Icons.Filled.Search, "Ничего не найдено", "Измените запрос.")
                grid -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(if (wide) 188.dp else 144.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(filtered, key = { it.id }) { link ->
                        val focus = rememberLinkTvFocus(link.id, isTv, rowFocus)
                        val shape = RoundedCornerShape(16.dp)
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .then(focus?.cardModifier() ?: Modifier)
                                .tvRemoteFocus(shape)
                                .card(shape).clip(shape)
                                .clickable(onClickLabel = "Открыть ссылку") { openLink(link) }
                                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween) {
                                SiteIcon(link.url, enabled = iconsOn)
                                LinkMenu(link, onOpen = { openLink(link) }, onEdit = { editing = link }, onDelete = { deleting = link }, tvFocus = focus)
                            }
                            Text(link.displayTitle(), style = MaterialTheme.typography.titleSmall,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(link.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered, key = { it.id }) { link ->
                        val focus = rememberLinkTvFocus(link.id, isTv, rowFocus)
                        Row(Modifier.fillMaxWidth().then(focus?.cardModifier() ?: Modifier).tvRemoteFocus(RoundedCornerShape(14.dp))
                            .card(RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
                            .clickable(onClickLabel = "Открыть ссылку") { openLink(link) }.padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            SiteIcon(link.url, enabled = iconsOn)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(link.displayTitle(), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(link.url, style = MaterialTheme.typography.bodySmall, color = AppColors.TextSecondary,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            LinkMenu(link, onOpen = { openLink(link) }, onEdit = { editing = link }, onDelete = { deleting = link }, tvFocus = focus)
                        }
                    }
                }
            }
        }

    }

    editing?.let { link ->
        LinkDialog(
            initial = link,
            isTv = isTv,
            onDismiss = { dismissLinkEditor(link) },
            onSave = { title, url, note -> saveLinkEditor(link, title, url, note) },
        )
    }
    deleting?.let { link ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить ссылку?") },
            text = { Text(link.title.ifBlank { link.url }) },
            confirmButton = {
                TextButton(modifier = Modifier.tvRemoteFocus(), onClick = {
                    scope.launch { container.personal.deleteLink(link.id) }
                    deleting = null
                }) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(modifier = Modifier.tvRemoteFocus(), onClick = { deleting = null }) { Text("Отмена") } },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        )
    }
}

/** One CTA, identical in the empty and populated collection. Keep the compact phone row. */
@Composable
private fun LinksAddAction(withText: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 56.dp).widthIn(min = 56.dp)
            .testTag("nexus_links_add").tvRemoteFocus(shape).nexusMaterial(shape, NexusLayer.Ice),
        shape = shape,
        contentPadding = PaddingValues(horizontal = if (withText) 14.dp else 12.dp, vertical = 10.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onPrimary),
    ) {
        Icon(Icons.Outlined.Add, contentDescription = if (withText) null else "Добавить ссылку", modifier = Modifier.size(24.dp))
        if (withText) {
            Spacer(Modifier.width(6.dp))
            Text("Добавить ссылку", style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * A saved card and its overflow are both real focus targets. On TV the spatial
 * focus search cannot reliably discover an action inside the card's rectangle.
 * Give each composed item two direct local edges without intercepting the rest
 * of the grid/list navigation, or a nested control's own OK.
 */
private class LinkTvFocus {
    val card = FocusRequester()
    val actions = FocusRequester()
    private var cardFocused = false
    private var actionsFocused = false

    fun cardModifier(): Modifier = Modifier
        .focusRequester(card)
        .onFocusChanged { cardFocused = it.isFocused }
        .onPreviewKeyEvent {
            cardFocused && moveFocus(it, Key.DirectionRight, actions)
        }

    fun actionsModifier(): Modifier = Modifier
        .focusRequester(actions)
        .onFocusChanged { actionsFocused = it.isFocused }
        .onPreviewKeyEvent {
            actionsFocused && moveFocus(it, Key.DirectionLeft, card)
        }

    private fun moveFocus(event: KeyEvent, direction: Key, target: FocusRequester): Boolean {
        if (event.key != direction) return false
        return when (event.type) {
            KeyEventType.KeyDown -> true
            KeyEventType.KeyUp -> {
                target.requestFocus()
                true
            }
            else -> false
        }
    }
}

@Composable
private fun rememberLinkTvFocus(id: Long, enabled: Boolean, registry: MutableMap<Long, FocusRequester>): LinkTvFocus? {
    if (!enabled) return null
    val focus = remember(id) { LinkTvFocus() }
    DisposableEffect(registry, id, focus) {
        // Returning from the editor or browser still focuses the saved card.
        registry[id] = focus.card
        onDispose { if (registry[id] === focus.card) registry.remove(id) }
    }
    return focus
}

@Composable
private fun LinkMenu(
    link: Link,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    tvFocus: LinkTvFocus? = null,
) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val popupFocus = remember(tvFocus) { if (tvFocus == null) emptyList() else List(5) { FocusRequester() } }
    fun itemFocus(index: Int): Modifier = if (popupFocus.isEmpty()) Modifier else Modifier
        .focusRequester(popupFocus[index])
        .focusProperties {
            if (index > 0) up = popupFocus[index - 1]
            if (index < popupFocus.lastIndex) down = popupFocus[index + 1]
        }
    Box {
        IconButton(
            onClick = { open = true },
            modifier = (tvFocus?.actionsModifier() ?: Modifier).tvRemoteFocus(),
        ) { Icon(Icons.Filled.MoreVert, contentDescription = "Действия") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (open && popupFocus.isNotEmpty()) {
                LaunchedEffect(Unit) {
                    // Start native remote navigation on the first real popup item.
                    withFrameNanos { }
                    runCatching { popupFocus.first().requestFocus() }
                }
            }
            DropdownMenuItem(modifier = itemFocus(0).tvRemoteFocus(), text = { Text("Открыть в браузере") }, onClick = { open = false; onOpen() })
            DropdownMenuItem(modifier = itemFocus(1).tvRemoteFocus(), text = { Text("Копировать адрес") }, onClick = {
                open = false
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(link.title, link.url))
                FileActions.toast(context, "Адрес скопирован")
            })
            DropdownMenuItem(modifier = itemFocus(2).tvRemoteFocus(), text = { Text("Поделиться") }, onClick = {
                open = false
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, link.title)
                    .putExtra(Intent.EXTRA_TEXT, link.url)
                context.startActivity(Intent.createChooser(send, "Поделиться ссылкой").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            })
            DropdownMenuItem(modifier = itemFocus(3).tvRemoteFocus(), text = { Text("Изменить") }, onClick = { open = false; onEdit() })
            DropdownMenuItem(modifier = itemFocus(4).tvRemoteFocus(), text = { Text("Удалить", color = MaterialTheme.colorScheme.error) }, onClick = { open = false; onDelete() })
        }
    }
}

internal fun openUrl(context: android.content.Context, url: String) {
    launchSavedLink(context, url)
}

private fun launchSavedLink(context: android.content.Context, url: String): Boolean {
    val safe = LinkRules.normalize(url) ?: run {
        FileActions.toast(context, "Некорректный адрес")
        return false
    }
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safe)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        FileActions.toast(context, "Нет приложения для открытия ссылок")
        false
    }
}

/** A TV text field is focused by D-pad, but focus/Center alone does not request the
 * native keyboard on Android 9. Request the IME on the normal OK release inside
 * this dialog's own owner, without affecting touch or directional/navigation keys. */
private enum class TvLinkEditField(val role: String, val label: String) {
    ADDRESS("address", "Адрес (URL)"),
    TITLE("title", "Название"),
    NOTE("note", "Заметка (необязательно)"),
}

/** Explicit ordinary remote movement for the active in-app row or editor.
 * Both key halves are consumed; only KeyUp requests the next focus target. */
private fun Modifier.tvLinkMove(
    up: FocusRequester? = null,
    down: FocusRequester? = null,
    left: FocusRequester? = null,
    right: FocusRequester? = null,
): Modifier = onPreviewKeyEvent { event ->
    val target = when (event.key) {
        Key.DirectionUp -> up
        Key.DirectionDown -> down
        Key.DirectionLeft -> left
        Key.DirectionRight -> right
        else -> null
    }
    if (target == null) false else when (event.type) {
        KeyEventType.KeyDown -> true
        KeyEventType.KeyUp -> { target.requestFocus(); true }
        else -> false
    }
}

@Composable
private fun TvLinkEditor(
    initial: Link,
    onDismiss: () -> Unit,
    onSave: (title: String, url: String, note: String) -> Unit,
) {
    var url by remember(initial.id) { mutableStateOf(initial.url) }
    var title by remember(initial.id) { mutableStateOf(initial.title) }
    var note by remember(initial.id) { mutableStateOf(initial.note) }
    var active by remember(initial.id) { mutableStateOf<TvLinkEditField?>(null) }
    var draft by remember(initial.id) { mutableStateOf("") }
    var returnField by remember(initial.id) { mutableStateOf(TvLinkEditField.ADDRESS) }
    val fields = remember { TvLinkEditField.values().toList() }
    val rows = remember { fields.associateWith { FocusRequester() } }
    val editorFocus = remember { FocusRequester() }
    val doneFocus = remember { FocusRequester() }
    val fieldCancel = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val normalized = LinkRules.normalize(url)
    val shape = RoundedCornerShape(16.dp)

    fun value(field: TvLinkEditField) = when (field) {
        TvLinkEditField.ADDRESS -> url
        TvLinkEditField.TITLE -> title
        TvLinkEditField.NOTE -> note
    }

    fun open(field: TvLinkEditField) {
        draft = value(field)
        active = field
    }

    fun leaveField(accept: Boolean) {
        val field = active ?: return
        if (accept) when (field) {
            TvLinkEditField.ADDRESS -> url = draft
            TvLinkEditField.TITLE -> title = draft
            TvLinkEditField.NOTE -> note = draft
        }
        keyboard?.hide()
        returnField = field
        active = null
    }

    // Native Back hides the system IME first; Back from the field editor
    // retains the entered draft and returns focus to that exact row.
    val navigateBack: () -> Unit = {
        if (active == null) onDismiss() else leaveField(accept = true)
    }
    BackHandler(onBack = navigateBack)
    LaunchedEffect(active, returnField) {
        withFrameNanos { }
        if (active == null) {
            rows.getValue(returnField).requestFocus()
        } else {
            editorFocus.requestFocus()
            withFrameNanos { }
            keyboard?.show()
        }
    }

    Column(Modifier.fillMaxSize().imePadding().testTag("nexus_tv_link_editor")) {
        ScreenTopBar(title = if (initial.id == 0L) "Новая ссылка" else "Изменить ссылку", onBack = navigateBack)
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val field = active
            if (field == null) {
                fields.forEachIndexed { index, item ->
                    val previous = fields.getOrNull(index - 1)?.let { rows.getValue(it) }
                    val following = fields.getOrNull(index + 1)?.let { rows.getValue(it) }
                        ?: if (normalized != null) saveFocus else cancelFocus
                    Button(
                        onClick = { open(item) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)
                            .focusRequester(rows.getValue(item))
                            .tvLinkMove(up = previous, down = following)
                            .tvRemoteFocus(shape).testTag("nexus_link_field_" + item.role),
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Card, contentColor = AppColors.TextPrimary),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(item.label, style = MaterialTheme.typography.titleMedium)
                            Text(value(item).ifBlank { "Не указано" },
                                color = AppColors.TextSecondary, maxLines = if (item == TvLinkEditField.NOTE) 2 else 1,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (url.isNotBlank() && normalized == null) {
                    Text("Нужен адрес http(s)://…", color = MaterialTheme.colorScheme.error)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.focusRequester(cancelFocus).tvLinkMove(up = rows.getValue(TvLinkEditField.NOTE),
                            right = if (normalized != null) saveFocus else null)
                            .tvRemoteFocus().testTag("nexus_link_cancel"),
                    ) { Text("Отмена") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = normalized != null,
                        onClick = { normalized?.let { onSave(title.trim(), it, note.trim()) } },
                        modifier = Modifier.focusRequester(saveFocus).tvLinkMove(up = rows.getValue(TvLinkEditField.NOTE), left = cancelFocus)
                            .tvRemoteFocus().testTag("nexus_link_save"),
                    ) { Text("Сохранить") }
                }
            } else {
                // A single real Android input connection exists here. D-pad OK
                // opens the native keyboard; Done or a focused normal button
                // commits this field and restores focus to its row.
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text(field.label) },
                    singleLine = field != TvLinkEditField.NOTE,
                    maxLines = if (field == TvLinkEditField.NOTE) 4 else 1,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (field == TvLinkEditField.ADDRESS) KeyboardType.Uri else KeyboardType.Text,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { leaveField(accept = true) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(editorFocus)
                        .tvLinkMove(down = doneFocus)
                        .tvLinkKeyboardOnOk(true).tvRemoteFocus()
                        .testTag("nexus_link_" + field.role),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = { leaveField(accept = false) },
                        modifier = Modifier.focusRequester(fieldCancel)
                            .tvLinkMove(up = editorFocus, right = doneFocus)
                            .tvRemoteFocus().testTag("nexus_link_field_cancel"),
                    ) { Text("Отмена") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { leaveField(accept = true) },
                        modifier = Modifier.focusRequester(doneFocus)
                            .tvLinkMove(up = editorFocus, left = fieldCancel)
                            .tvRemoteFocus().testTag("nexus_link_field_done"),
                    ) { Text("Готово") }
                }
            }
        }
    }
}

@Composable
private fun Modifier.tvLinkKeyboardOnOk(isTv: Boolean): Modifier {
    if (!isTv) return this
    val keyboard = LocalSoftwareKeyboardController.current ?: return this
    return this.onPreviewKeyEvent { event ->
        if (event.key != Key.DirectionCenter && event.key != Key.Enter) {
            false
        } else {
            when (event.type) {
                KeyEventType.KeyDown -> true
                KeyEventType.KeyUp -> {
                    keyboard.show()
                    true
                }
                else -> false
            }
        }
    }
}

@Composable
private fun LinkDialog(initial: Link, isTv: Boolean, onDismiss: () -> Unit, onSave: (title: String, url: String, note: String) -> Unit) {
    var title by remember { mutableStateOf(initial.title) }
    var url by remember { mutableStateOf(initial.url) }
    var note by remember { mutableStateOf(initial.note) }
    val normalized = LinkRules.normalize(url)
    val addressFocus = remember { FocusRequester() }
    val titleFocus = remember { FocusRequester() }
    val noteFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    // The IME remains Android's native keyboard. On TV, move between genuine text fields and
    // both dialog actions, rather than relying on touch or an overlay focus target.
    LaunchedEffect(initial.id, isTv) {
        if (isTv) {
            withFrameNanos { }
            runCatching { addressFocus.requestFocus() }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.id == 0L) "Новая ссылка" else "Изменить ссылку") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url, onValueChange = { url = it }, singleLine = true, label = { Text("Адрес (URL)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { titleFocus.requestFocus() }),
                    isError = url.isNotBlank() && normalized == null,
                    supportingText = { if (url.isNotBlank() && normalized == null) Text("Нужен адрес http(s)://…") },
                    modifier = Modifier.fillMaxWidth().tvLinkKeyboardOnOk(isTv).focusRequester(addressFocus).tvRemoteFocus()
                        .focusProperties { down = titleFocus }
                        .testTag("nexus_link_address")
                )
                OutlinedTextField(
                    value = title, onValueChange = { title = it }, singleLine = true, label = { Text("Название") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { noteFocus.requestFocus() }),
                    modifier = Modifier.fillMaxWidth().tvLinkKeyboardOnOk(isTv).focusRequester(titleFocus).tvRemoteFocus()
                        .focusProperties { up = addressFocus; down = noteFocus }
                        .testTag("nexus_link_title")
                )
                OutlinedTextField(
                    value = note, onValueChange = { note = it }, label = { Text("Заметка (необязательно)") }, maxLines = 4,
                    modifier = Modifier.fillMaxWidth().tvLinkKeyboardOnOk(isTv).focusRequester(noteFocus).tvRemoteFocus()
                        .focusProperties { up = titleFocus; down = if (normalized != null) saveFocus else cancelFocus }
                        .testTag("nexus_link_note")
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = normalized != null,
                modifier = Modifier.focusRequester(saveFocus).tvRemoteFocus()
                    .focusProperties { up = noteFocus; left = cancelFocus }
                    .testTag("nexus_link_save"),
                onClick = { normalized?.let { onSave(title.trim(), it, note.trim()) } }
            ) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(
                modifier = Modifier.focusRequester(cancelFocus).tvRemoteFocus()
                    .focusProperties { up = noteFocus; if (normalized != null) right = saveFocus }
                    .testTag("nexus_link_cancel"),
                onClick = onDismiss
            ) { Text("Отмена") }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    )
}

/** Экспорт всех ссылок в Markdown-файл в «Загрузках» (без перезаписи существующих файлов). */
private suspend fun exportLinks(container: io.personal.filemanager.AppContainer, links: List<Link>): File = withContext(Dispatchers.IO) {
    val dir = File(container.storage.downloadsPath)
    val target = File(dir, "Ссылки.md").let { if (it.exists()) uniqueTarget(dir, it.name) else it }
    val text = buildString {
        appendLine("# Ссылки")
        appendLine()
        links.forEach { l ->
            append("- [").append(l.title.ifBlank { l.url }.replace("]", "\\]")).append("](").append(l.url).append(")")
            if (l.note.isNotBlank()) append(" — ").append(l.note.replace('\n', ' '))
            appendLine()
        }
    }
    val tmp = File(dir, "${FileOperations.PARTIAL_PREFIX}${target.name}")
    tmp.writeText(text)
    if (!tmp.renameTo(target)) {
        tmp.delete()
        error("Не удалось сохранить файл")
    }
    container.operations.rescan(listOf(target.absolutePath))
    target
}

private fun Link.displayTitle() = title.ifBlank { SiteIcons.hostOf(url) ?: url }

/** Значок сайта: локальный кэш; без значка — узнаваемая монограмма домена. */
@Composable
internal fun SiteIcon(url: String, enabled: Boolean, large: Boolean = false) {
    val loader = appContainer().siteIcons
    val bitmap by produceState<android.graphics.Bitmap?>(null, url, enabled) {
        value = if (enabled) loader.cached(url) ?: loader.icon(url) else null
    }
    val image = remember(bitmap) { bitmap?.asImageBitmap() }
    Box(
        Modifier
            .size(if (large) 56.dp else 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(AppColors.AccentContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.size(if (large) 46.dp else 30.dp))
        } else {
            Text(SiteIcons.monogram(url), color = AppColors.Accent, fontWeight = FontWeight.SemiBold,
                style = if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium)
        }
    }
}

