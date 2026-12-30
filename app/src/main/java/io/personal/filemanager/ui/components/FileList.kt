package io.personal.filemanager.ui.components

import androidx.compose.ui.platform.testTag

import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import io.personal.filemanager.ui.isTelevisionUi

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import io.personal.filemanager.ui.ops.LocalFileOps
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.snapshotFlow
import io.personal.filemanager.data.ScrollPosition
import androidx.compose.material.icons.filled.SwapHoriz
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.personal.filemanager.core.FileKind
import io.personal.filemanager.core.gridStamp
import io.personal.filemanager.core.formatFullDate
import io.personal.filemanager.core.formatShortDate
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.core.pluralRu
import io.personal.filemanager.data.FileEntry
import io.personal.filemanager.ui.FileActions
import io.personal.filemanager.ui.LocalNavigator
import io.personal.filemanager.ui.theme.AppColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope

/** Множественный выбор по пути файла. */
@Stable
class SelectionState {
    var paths by mutableStateOf<Set<String>>(emptySet())
        private set

    val active: Boolean get() = paths.isNotEmpty()

    fun toggle(path: String) {
        paths = FileSelectionPolicy.toggle(paths, path)
    }

    fun set(all: Collection<String>) {
        paths = FileSelectionPolicy.all(all)
    }

    fun reconcile(visible: Collection<String>) {
        paths = FileSelectionPolicy.reconcile(paths, visible)
    }

    fun begin(path: String, visible: Collection<String>) {
        paths = FileSelectionPolicy.begin(paths, path, visible)
    }

    fun tap(path: String, visible: Collection<String>): Boolean {
        val result = FileSelectionPolicy.tap(paths, path, visible)
        paths = result.paths
        return result.handled
    }

    fun clear() {
        paths = emptySet()
    }
}

/** Range uses the original selection and the actual visual path order. */
internal fun dragSelectionResult(
    allPaths: List<String>,
    base: Set<String>,
    anchorIndex: Int,
    currentIndex: Int,
    selecting: Boolean,
): Set<String> = FileSelectionPolicy.dragRange(allPaths, base, anchorIndex, currentIndex, selecting)

/** Какая дата показывается в строке файла. */
enum class DateShown { MODIFIED, ADDED, RECENT }

fun FileEntry.shownDate(mode: DateShown): Long = when (mode) {
    DateShown.MODIFIED -> lastModified
    DateShown.ADDED -> dateAdded ?: lastModified
    DateShown.RECENT -> recentAt ?: 0L
}

fun FileEntry.subtitle(mode: DateShown): String = if (isDirectory) {
    val count = childCount
    val items = if (count != null) pluralRu(count, "объект", "объекта", "объектов") else "папка"
    "${formatShortDate(lastModified)} • $items"
} else {
    "${formatShortDate(shownDate(mode))} • ${formatSize(size)}"
}

@OptIn(ExperimentalFoundationApi::class)
private class TvFileRowFocus {
    val row = FocusRequester()
    val delete = FocusRequester()
    val menu = FocusRequester()
}

// Handle a physical TV OK hold before combinedClickable sees the key.
// Short click is dispatched on key-up; a long press fires once, never opens the file.
@Composable
internal fun Modifier.tvFileRemoteClick(
    enabled: Boolean,
    focused: () -> Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
): Modifier {
    if (!enabled || onLongClick == null) return this
    var down by remember { mutableStateOf(false) }
    var handledLong by remember { mutableStateOf(false) }
    return onPreviewKeyEvent { key ->
        val event = key.nativeKeyEvent
        val center = event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
            event.keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
            event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
        if (!center || !focused()) false
        else when (event.action) {
            android.view.KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) { down = true; handledLong = false }
                else if (down && !handledLong && (event.isLongPress ||
                    event.eventTime - event.downTime >= android.view.ViewConfiguration.getLongPressTimeout())) {
                    handledLong = true
                    onLongClick()
                }
                true
            }
            android.view.KeyEvent.ACTION_UP -> {
                if (down && !handledLong && !event.isCanceled) {
                    if (event.eventTime - event.downTime >= android.view.ViewConfiguration.getLongPressTimeout()) onLongClick()
                    else onClick()
                }
                down = false
                true
            }
            else -> false
        }
    }
}

@Composable
fun FileRow(
    entry: FileEntry,
    dateShown: DateShown,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onMenu: () -> Unit,
    modifier: Modifier = Modifier,
    onDelete: (() -> Unit)? = null,
    largeTvRow: Boolean = false,
) {
    val tvUi = isTelevisionUi()
    val large = tvUi && largeTvRow
    var focused by remember(entry.path) { mutableStateOf(false) }
    val remote = if (tvUi && !selectionMode) {
        remember(entry.path) { TvFileRowFocus() }
    } else null
    val hasDelete = onDelete != null && !selectionMode
    // A wide, independently clickable row contains two independently clickable icons.
    // On TV spatial focus alone can skip children whose bounds are inside the row.
    // Supply a local, deterministic Right/Left path, leaving Up/Down and touch unchanged.
    val rowRemoteOrder = remote?.let { targets ->
        Modifier.focusRequester(targets.row).focusProperties {
            right = if (hasDelete) targets.delete else targets.menu
        }
    } ?: Modifier
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("local-file-row-${entry.name}")
            .clip(GRID_TILE_SHAPE)
            .background(if (selected) AppColors.AccentContainer.copy(alpha = 0.55f) else Color.Transparent)
            .folderFocus(entry.path)
            .then(rowRemoteOrder)
            .onFocusChanged { focused = it.isFocused }
            .then(if (selected) Modifier.border(2.dp, AppColors.Accent, GRID_TILE_SHAPE) else Modifier)
            .tvFocusOutline(tvUi && focused, GRID_TILE_SHAPE)
            .tvFileRemoteClick(tvUi, { focused }, onClick, onLongClick)
            .then(
                if (onLongClick != null) Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                else Modifier.clickable(onClick = onClick)
            )
            .padding(start = 16.dp, end = 4.dp, top = if (large) 8.dp else 6.dp, bottom = if (large) 8.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            FileThumbnail(entry, if (large) 64.dp else if (dateShown == DateShown.RECENT) 52.dp else 44.dp)
            if (selectionMode) {
                Icon(
                    if (selected) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                    contentDescription = if (selected) "Выбрано" else "Не выбрано",
                    tint = if (selected) AppColors.Accent else Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(20.dp)
                        .background(AppColors.Background, RoundedCornerShape(50)),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                style = if (large) MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp) else MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                entry.subtitle(dateShown),
                style = if (large) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (onDelete != null && !selectionMode) {
            val deleteRemoteOrder = remote?.let { targets ->
                Modifier.focusRequester(targets.delete).focusProperties {
                    left = targets.row
                    right = targets.menu
                }
            } ?: Modifier
            FileDeleteButton(entry.name, modifier = deleteRemoteOrder, onClick = onDelete)
        }
        val menuRemoteOrder = remote?.let { targets ->
            Modifier.focusRequester(targets.menu).focusProperties {
                left = if (hasDelete) targets.delete else targets.row
            }
        } ?: Modifier
        IconButton(onClick = onMenu, enabled = !selectionMode, modifier = menuRemoteOrder.tvRemoteFocus()) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Действия с «${entry.name}»")
        }
    }
}

@Composable
private fun FileDeleteButton(name: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember(name) { mutableStateOf(false) }
    IconButton(onClick = onClick, modifier = modifier.onFocusChanged { focused = it.isFocused }
        .tvFocusOutline(focused, RoundedCornerShape(10.dp))) {
        Icon(Icons.Filled.Delete, contentDescription = "Удалить «$name»")
    }
}

/**
 * One parent recognizer claims a genuine long press. Consume the following
 * movement AND release at Initial pass, before a descendant clickable can
 * interpret the release as a second tap (toggle the same selected path).
 * Ordinary taps/scrolls before the long-press timeout are still handled by
 * the existing item and Lazy container. Never begin a range or edge scroll
 * just because the user holds still near an edge.
 */
@Composable
private fun Modifier.dragSelectFiles(
    orderedPaths: List<String>,
    selection: SelectionState,
    hitPath: (Offset) -> String?,
    scroll: suspend (Float) -> Float,
    edgeDp: Int,
    maxStepDp: Int,
): Modifier {
    val latestPaths by rememberUpdatedState(orderedPaths)
    val latestHit by rememberUpdatedState(hitPath)
    val latestScroll by rememberUpdatedState(scroll)
    return pointerInput(selection, edgeDp, maxStepDp) {
        coroutineScope {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val paths = latestPaths
                val initialPath = latestHit(down.position)
                val long = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                // A refresh may have moved a different file under the finger.
                // Claim release of this old press, but don't select the wrong file.
                val anchorPath = initialPath?.takeIf { it == latestHit(long.position) && latestPaths == paths }
                val indexByPath = paths.withIndex().associate { it.value to it.index }
                val anchor = anchorPath?.let(indexByPath::get) ?: -1
                val base = FileSelectionPolicy.reconcile(selection.paths, paths)
                val selecting = anchorPath == null || anchorPath !in base
                var lastIndex = anchor
                var pointer = long.position
                var speed = 0f
                var scrolling: Job? = null
                var moved = false
                var invalidated = anchor < 0

                fun currentOrder(): Boolean {
                    if (latestPaths != paths) invalidated = true
                    return !invalidated
                }

                fun stopEdgeScroll() {
                    speed = 0f
                    scrolling?.cancel()
                    scrolling = null
                }

                fun updateRange(position: Offset) {
                    if (!moved || !currentOrder()) return
                    val index = latestHit(position)?.let(indexByPath::get) ?: return
                    if (index == lastIndex) return
                    selection.set(dragSelectionResult(paths, base, anchor, index, selecting))
                    lastIndex = index
                }

                fun edgeScroll(position: Offset) {
                    pointer = position
                    if (!moved || !currentOrder()) {
                        stopEdgeScroll()
                        return
                    }
                    val edge = edgeDp.dp.toPx()
                    val step = maxStepDp.dp.toPx()
                    speed = when {
                        position.y < edge -> -step * ((edge - position.y) / edge).coerceIn(0.25f, 1f)
                        position.y > size.height - edge -> step * ((position.y - (size.height - edge)) / edge).coerceIn(0.25f, 1f)
                        else -> 0f
                    }
                    if (speed == 0f) stopEdgeScroll()
                    else if (scrolling == null) {
                        scrolling = launch {
                            while (isActive && speed != 0f && currentOrder()) {
                                latestScroll(speed)
                                updateRange(pointer)
                                delay(16)
                            }
                        }
                    }
                }

                // Initial hold is a single idempotent selection, not a toggle or drag.
                if (anchor >= 0) selection.begin(paths[anchor], paths)
                long.consume()
                try {
                    // Initial pass reaches children before Main-pass clickable.
                    // Keep consuming until release even if membership changed meanwhile.
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == long.id }
                        event.changes.forEach { it.consume() }
                        if (change == null || !change.pressed) {
                            stopEdgeScroll()
                            // Finish ownership of any other pointers in this gesture.
                            var remaining = event
                            while (remaining.changes.any { it.pressed }) {
                                remaining = awaitPointerEvent(PointerEventPass.Initial)
                                remaining.changes.forEach { it.consume() }
                            }
                            break
                        }
                        if (!moved && (change.position - long.position).getDistance() >= viewConfiguration.touchSlop) {
                            moved = true
                        }
                        if (!currentOrder()) {
                            stopEdgeScroll()
                        } else if (moved) {
                            updateRange(change.position)
                            edgeScroll(change.position)
                        }
                    }
                } finally {
                    stopEdgeScroll()
                }
            }
        }
    }
}

@Composable
private fun Modifier.dragSelectFilesInList(
    paths: List<String>, state: LazyListState, selection: SelectionState,
): Modifier = dragSelectFiles(paths, selection,
    hitPath = { position ->
        // Visible item offsets start at viewportStartOffset, which can be
        // negative because of before-content padding.
        val info = state.layoutInfo
        val y = position.y + info.viewportStartOffset
        info.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }?.key as? String
    },
    scroll = { state.scrollBy(it) }, edgeDp = 64, maxStepDp = 28)

@Composable
private fun Modifier.dragSelectFilesInGrid(
    paths: List<String>, state: LazyGridState, selection: SelectionState,
): Modifier = dragSelectFiles(paths, selection,
    hitPath = { position ->
        val info = state.layoutInfo
        val y = position.y + info.viewportStartOffset
        val x = position.x
        info.visibleItemsInfo.firstOrNull {
            x >= it.offset.x && x < it.offset.x + it.size.width &&
                y >= it.offset.y && y < it.offset.y + it.size.height
        }?.key as? String
    },
    scroll = { state.scrollBy(it) }, edgeDp = 72, maxStepDp = 30)

/**
 * Полноценный список файлов: открытие, долгое нажатие — выбор, меню действий, сведения,
 * панель выбора внизу (зона большого пальца) с «Поделиться».
 */
/** TV selection has explicit routes from edge cells and a stable return
 * address. No user operation is invoked just by moving focus. */
@Stable
class TvSelectionFocus internal constructor() {
    val cancel = FocusRequester()
    val all = FocusRequester()
    val copy = FocusRequester()
    val move = FocusRequester()
    val delete = FocusRequester()
    val more = FocusRequester()
    private val cells = LinkedHashMap<String, FocusRequester>()
    private var returnPath: String? = null
    private var pendingReturn = false

    fun bind(path: String, requester: FocusRequester) { cells[path] = requester }
    fun unbind(path: String, requester: FocusRequester) {
        if (cells[path] === requester) cells.remove(path)
    }
    fun cellFocused(path: String) {
        returnPath = path
        pendingReturn = false
    }
    private fun focus(requester: FocusRequester): Boolean =
        runCatching { requester.requestFocus() }.getOrDefault(false)
    fun go(path: String, requester: FocusRequester): Boolean {
        returnPath = path
        pendingReturn = true
        if (!focus(requester)) { pendingReturn = false; return false }
        return true
    }
    fun restore() {
        val path = returnPath
        pendingReturn = false
        if (path != null && cells[path]?.let(::focus) == true) return
        cells.values.toList().firstOrNull { focus(it) }
    }
    fun restoreAfterSelection() { if (pendingReturn) restore() }

    // All toolbar functions remain reachable: Cancel/All on the first row,
    // copy/move/delete/more on the second. Up from any button returns to the
    // file which gave focus to the panel, not the first file in the catalog.
    fun button(requester: FocusRequester): Modifier = Modifier
        .focusRequester(requester)
        .onFocusChanged { if (it.isFocused) pendingReturn = true }
        .onPreviewKeyEvent { key ->
            val event = key.nativeKeyEvent
            val target = when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_LEFT -> when (requester) {
                    cancel -> null
                    all -> cancel
                    copy -> cancel
                    move -> copy
                    delete -> move
                    more -> delete
                    else -> return@onPreviewKeyEvent false
                }
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> when (requester) {
                    cancel -> all
                    all -> null
                    copy -> move
                    move -> delete
                    delete -> more
                    more -> null
                    else -> return@onPreviewKeyEvent false
                }
                android.view.KeyEvent.KEYCODE_DPAD_DOWN -> when (requester) {
                    cancel -> copy
                    all -> more
                    else -> null
                }
                android.view.KeyEvent.KEYCODE_DPAD_UP -> null
                else -> return@onPreviewKeyEvent false
            }
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (target == null) restore() else focus(target)
            }
            true
        }
}

@Composable
internal fun Modifier.tvSelectionCell(
    remote: TvSelectionFocus?, path: String, active: Boolean, leftEdge: Boolean,
    rightEdge: Boolean, bottomEdge: Boolean,
): Modifier {
    if (remote == null) return this
    val requester = remember(path) { FocusRequester() }
    DisposableEffect(remote, path, requester) {
        remote.bind(path, requester)
        onDispose { remote.unbind(path, requester) }
    }
    return focusRequester(requester).onFocusChanged {
        if (it.isFocused) remote.cellFocused(path)
    }.onPreviewKeyEvent { key ->
        if (!active) return@onPreviewKeyEvent false
        val e = key.nativeKeyEvent
        val target = when {
            e.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT && leftEdge -> remote.cancel
            e.keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && rightEdge -> remote.delete
            e.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN && bottomEdge -> remote.delete
            e.keyCode == android.view.KeyEvent.KEYCODE_MENU -> remote.delete
            else -> return@onPreviewKeyEvent false
        }
        if (e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0)
            remote.go(path, target)
        true
    }
}

@Composable
fun FileListPane(
    entries: List<FileEntry>,
    dateShown: DateShown,
    modifier: Modifier = Modifier,
    onOpen: ((FileEntry) -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(bottom = 16.dp),
    header: (LazyListScope.() -> Unit)? = null,
    selection: SelectionState = remember { SelectionState() },
    initialPosition: ScrollPosition = ScrollPosition(),
    onScrollPosition: ((Int, Int) -> Unit)? = null,
    firstVisibleFocus: FocusRequester? = null,
) {
    val navigator = LocalNavigator.current
    val tvUi = isTelevisionUi()
    val fileOps = LocalFileOps.current
    val files = remember(entries) { entries.filter { !it.isDirectory } }
    val pathKeys = remember(entries) { entries.map { it.path }.distinct() }
    val visiblePaths = remember(pathKeys) { pathKeys.toSet() }
    val visibleSelection = selection.paths.intersect(visiblePaths)
    val selectionMode = visibleSelection.isNotEmpty()
    val remoteSelection = if (tvUi) remember { TvSelectionFocus() } else null
    LaunchedEffect(selectionMode) {
        if (!selectionMode && remoteSelection != null) { withFrameNanos { }; remoteSelection.restoreAfterSelection() }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    var selectionBarHeightPx by remember { mutableStateOf(0) }
    // Measure the actual outer overlay (its margin, card and remaining navigation
    // padding). A long/accessible toolbar must never conceal the last item.
    val selectionClearance = if (selectionMode) with(density) { selectionBarHeightPx.toDp() } else 0.dp
    val open: (FileEntry) -> Unit = onOpen ?: { navigator.openFile(it, files) }
    // «Назад» в режиме выбора снимает выбор, а не уходит с экрана.
    BackHandler(enabled = selectionMode) {
        remoteSelection?.restore()
        selection.clear()
    }
    var menuFor by remember { mutableStateOf<FileEntry?>(null) }
    var detailsFor by remember { mutableStateOf<FileEntry?>(null) }
    val listState = rememberLazyListState(initialPosition.index.coerceAtMost(entries.lastIndex.coerceAtLeast(0)), initialPosition.offset)
    val navigationPath = if (tvUi && firstVisibleFocus != null && header == null) {
        (entries.getOrNull(listState.firstVisibleItemIndex) ?: entries.firstOrNull())?.path
    } else null
    if (onScrollPosition != null) {
        DisposableEffect(listState) { onDispose { onScrollPosition(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) } }
        LaunchedEffect(listState) { snapshotFlow { if (listState.isScrollInProgress) null else listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }.filterNotNull().distinctUntilChanged().collect { onScrollPosition(it.first, it.second) } }
    }

    // Выбранные, но исчезнувшие из списка файлы снимаются с выбора.
    LaunchedEffect(visiblePaths) { selection.reconcile(visiblePaths) }

    Box(modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().dragSelectFilesInList(pathKeys, listState, selection),
            contentPadding = PaddingValues(start = contentPadding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr), end = contentPadding.calculateRightPadding(androidx.compose.ui.unit.LayoutDirection.Ltr), top = contentPadding.calculateTopPadding(), bottom = contentPadding.calculateBottomPadding() + selectionClearance),
        ) {
            header?.invoke(this)
            items(entries, key = { it.path }) { entry ->
                FileRow(
                    entry = entry,
                    dateShown = dateShown,
                    selected = entry.path in visibleSelection,
                    selectionMode = selectionMode,
                    onClick = { if (!selection.tap(entry.path, visiblePaths)) open(entry) },
                    onLongClick = if (tvUi) { { if (!selection.tap(entry.path, visiblePaths)) selection.begin(entry.path, visiblePaths) } } else null,
                    onMenu = { menuFor = entry },
                    onDelete = if (tvUi) ({ fileOps.delete(listOf(entry)) }) else null,
                    largeTvRow = tvUi,
                    modifier = (if (firstVisibleFocus != null && entry.path == navigationPath)
                        Modifier.focusRequester(firstVisibleFocus) else Modifier)
                        .tvSelectionCell(remoteSelection, entry.path, selectionMode, true, true,
                            entry.path == pathKeys.lastOrNull()),
                )
                // Ненавязчивая граница вместо отдельных тяжёлых карточек для каждой строки.
                HorizontalDivider(
                    modifier = Modifier.padding(start = if (tvUi) 90.dp else 70.dp),
                    thickness = 0.5.dp,
                    color = AppColors.Divider,
                )
            }
        }
        SelectionBar(
            selection = selection,
            entries = entries,
            modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { selectionBarHeightPx = it.height },
            onAllActions = { menuFor = it }, remote = remoteSelection,
        )
    }

    menuFor?.let { entry ->
        FileActionsSheet(
            entry = entry,
            onDismiss = { menuFor = null },
            onOpen = { open(entry) },
            onSelect = { selection.begin(entry.path, visiblePaths) },
            onDetails = { detailsFor = entry },
        )
    }
    detailsFor?.let { entry -> FileDetailsSheet(entry, onDismiss = { detailsFor = null }) }
}

/**
 * Сетка файлов с теми же действиями, что и список: [columns] файлов в ряду, под миниатюрой — имя, дата и время
 * («25.10 · 16:15»; в узкой ячейке — в две строки, часы и минуты не скрываются).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileGridPane(
    entries: List<FileEntry>,
    modifier: Modifier = Modifier,
    columns: Int = 3,
    dateShown: DateShown = DateShown.MODIFIED,
    galleryMode: Boolean = false,
    onOpen: ((FileEntry) -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(bottom = 16.dp),
    header: (LazyGridScope.() -> Unit)? = null,
    selection: SelectionState = remember { SelectionState() },
    initialPosition: ScrollPosition = ScrollPosition(),
    onScrollPosition: ((Int, Int) -> Unit)? = null,
    firstVisibleFocus: FocusRequester? = null,
) {
    val navigator = LocalNavigator.current
    val tvUi = isTelevisionUi()
    val fileOps = LocalFileOps.current
    val files = remember(entries) { entries.filter { !it.isDirectory } }
    val pathKeys = remember(entries) { entries.map { it.path }.distinct() }
    val visiblePaths = remember(pathKeys) { pathKeys.toSet() }
    val visibleSelection = selection.paths.intersect(visiblePaths)
    val selectionMode = visibleSelection.isNotEmpty()
    val remoteSelection = if (tvUi) remember { TvSelectionFocus() } else null
    LaunchedEffect(selectionMode) {
        if (!selectionMode && remoteSelection != null) { withFrameNanos { }; remoteSelection.restoreAfterSelection() }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    var selectionBarHeightPx by remember { mutableStateOf(0) }
    // Measure the actual outer overlay (its margin, card and remaining navigation
    // padding). A long/accessible toolbar must never conceal the last item.
    val selectionClearance = if (selectionMode) with(density) { selectionBarHeightPx.toDp() } else 0.dp
    val open: (FileEntry) -> Unit = onOpen ?: { navigator.openFile(it, files) }
    var detailsFor by remember { mutableStateOf<FileEntry?>(null) }
    var menuFor by remember { mutableStateOf<FileEntry?>(null) }
    val gridState = rememberLazyGridState(initialPosition.index.coerceAtMost(entries.lastIndex.coerceAtLeast(0)), initialPosition.offset)
    val navigationPath = if (tvUi && firstVisibleFocus != null && header == null && !galleryMode) {
        (entries.getOrNull(gridState.firstVisibleItemIndex) ?: entries.firstOrNull())?.path
    } else null
    if (onScrollPosition != null) {
        DisposableEffect(gridState) { onDispose { onScrollPosition(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset) } }
        LaunchedEffect(gridState) { snapshotFlow { if (gridState.isScrollInProgress) null else gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }.filterNotNull().distinctUntilChanged().collect { onScrollPosition(it.first, it.second) } }
    }
    BackHandler(enabled = selectionMode) {
        remoteSelection?.restore()
        selection.clear()
    }
    LaunchedEffect(visiblePaths) { selection.reconcile(visiblePaths) }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val monthGroups = remember(entries, dateShown, galleryMode) {
            if (galleryMode) {
                val monthFormatter = java.text.SimpleDateFormat("LLLL yyyy", java.util.Locale.forLanguageTag("ru"))
                entries.groupBy { entry ->
                    val timestamp = entry.stampTime(dateShown).first
                    if (timestamp != null && timestamp > 0L) {
                        monthFormatter.format(java.util.Date(timestamp))
                            .replaceFirstChar { it.titlecase(java.util.Locale.forLanguageTag("ru")) }
                    } else "Без даты"
                }
            } else emptyMap()
        }
        // Gallery groups may reorder raw entries; range follows the displayed order.
        val visualPaths = remember(pathKeys, monthGroups, galleryMode) {
            if (galleryMode) monthGroups.values.flatten().map { it.path }.distinct() else pathKeys
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            modifier = Modifier.fillMaxSize().dragSelectFilesInGrid(visualPaths, gridState, selection),
            contentPadding = PaddingValues(
                start = if (galleryMode) 2.dp else GRID_SIDE,
                end = if (galleryMode) 2.dp else GRID_SIDE,
                top = 4.dp,
                bottom = contentPadding.calculateBottomPadding() + selectionClearance,
            ),
            horizontalArrangement = Arrangement.spacedBy(if (galleryMode) 3.dp else GRID_GAP),
            verticalArrangement = Arrangement.spacedBy(if (galleryMode) 3.dp else GRID_GAP),
        ) {
            header?.invoke(this)
            if (galleryMode) {
                monthGroups.forEach { (month, groupEntries) ->
                    fullWidthItem {
                        Text(
                            month,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    itemsIndexed(groupEntries, key = { _, entry -> entry.path }, contentType = { _, _ -> "gallery-media" }) { index, entry ->
                        Column {
                            GalleryMediaCell(
                                entry = entry,
                                selected = entry.path in visibleSelection,
                                selectionMode = selectionMode,
                                dateShown = dateShown,
                                onClick = { if (!selection.tap(entry.path, visiblePaths)) open(entry) },
                                onLongClick = if (tvUi) { { if (!selection.tap(entry.path, visiblePaths)) selection.begin(entry.path, visiblePaths) } } else null,
                                modifier = Modifier.tvSelectionCell(remoteSelection, entry.path, selectionMode,
                                    index % columns == 0, index % columns == columns - 1 || index == groupEntries.lastIndex,
                                    month == monthGroups.keys.lastOrNull() && index / columns == groupEntries.lastIndex / columns),
                            )
                            if (tvUi && !selectionMode) FileDeleteButton(entry.name) { fileOps.delete(listOf(entry)) }
                        }
                    }
                }
            } else {
                itemsIndexed(entries, key = { _, entry -> entry.path }, contentType = { _, _ -> "file" }) { index, entry ->
                    Column {
                        GridCell(
                            entry = entry,
                            selected = entry.path in visibleSelection,
                            selectionMode = selectionMode,
                            dateShown = dateShown,
                            onClick = { if (!selection.tap(entry.path, visiblePaths)) open(entry) },
                            onLongClick = if (tvUi) { { if (!selection.tap(entry.path, visiblePaths)) selection.begin(entry.path, visiblePaths) } } else null,
                            modifier = (if (firstVisibleFocus != null && entry.path == navigationPath)
                                Modifier.focusRequester(firstVisibleFocus) else Modifier)
                                .tvSelectionCell(remoteSelection, entry.path, selectionMode,
                                    index % columns == 0, index % columns == columns - 1 || index == entries.lastIndex,
                                    index / columns == entries.lastIndex / columns),
                        )
                        if (tvUi && !selectionMode) FileDeleteButton(entry.name) { fileOps.delete(listOf(entry)) }
                    }
                }
            }
        }
        SelectionBar(selection, entries,
            Modifier.align(Alignment.BottomCenter).onSizeChanged { selectionBarHeightPx = it.height },
            onAllActions = { menuFor = it }, remote = remoteSelection)
    }
    menuFor?.let { entry ->
        FileActionsSheet(
            entry = entry,
            onDismiss = { menuFor = null },
            onOpen = { open(entry) },
            onSelect = { selection.begin(entry.path, visiblePaths) },
            onDetails = { detailsFor = entry },
        )
    }
    detailsFor?.let { entry -> FileDetailsSheet(entry, onDismiss = { detailsFor = null }) }
}

// Almost edge-to-edge, matching a modern gallery; no bulky card margins.
private val GRID_SIDE = 2.dp
private val GRID_GAP = 3.dp
// Square thumbnails remain unchanged. The compact footer has room for font
// scaling and a consistent 7dp rounded-card inner bottom clearance.
private val GRID_TILE_SHAPE = RoundedCornerShape(7.dp)

/** Actual file date and metadata below the preview (not overlaying thumbnails). */
@Composable
private fun FileGridMetadata(
    entry: FileEntry,
    dateShown: DateShown,
    includeName: Boolean,
    uniformHeight: Boolean = false,
    selected: Boolean,
) {
    val (epoch, fallback) = remember(entry, dateShown) { entry.stampTime(dateShown) }
    val stamp = remember(epoch) { gridStamp(epoch) }
    val date = remember(stamp, fallback) {
        stamp?.oneLine?.let { if (fallback) "изм. $it" else it } ?: "Дата неизвестна"
    }
    val meta = if (!entry.isDirectory) formatSize(entry.size) else entry.childCount?.let { "$it объектов" }
    val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .background(if (selected) AppColors.AccentContainer else AppColors.Card)
            .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 7.dp)
    ) {
        // Use natural minimum line metrics instead of rigid 62dp slots with a
        // permanently empty second date line. At narrower widths/large fonts
        // keep space for two date lines and allow the footer to grow naturally.
        val nameLine = (14f * scale).dp
        val metaLine = (12f * scale).dp
        val dateLines = if (maxWidth < (88f * scale).dp) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (includeName || uniformHeight) {
                Box(Modifier.fillMaxWidth().heightIn(min = nameLine)) {
                    if (includeName) Text(entry.name, color = AppColors.TextPrimary,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            }
            if (meta != null || uniformHeight) {
                Box(Modifier.fillMaxWidth().heightIn(min = metaLine)) {
                    if (meta != null) Text(meta, color = AppColors.TextSecondary,
                        fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1,
                        softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.fillMaxWidth().heightIn(min = metaLine * dateLines)) {
                Text(date, color = AppColors.TextSecondary, fontSize = 10.sp,
                    maxLines = 2, softWrap = true, lineHeight = 12.sp,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Square gallery thumbnails with date, time and size, but no filename captions. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryMediaCell(
    entry: FileEntry,
    selected: Boolean,
    selectionMode: Boolean,
    dateShown: DateShown,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    uniformFooter: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val tvUi = isTelevisionUi()
    var focused by remember(entry.path) { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth()
            .folderFocus(entry.path)
            .onFocusChanged { focused = it.isFocused }
            .clip(GRID_TILE_SHAPE)
            .then(if (selected) Modifier.border(2.dp, AppColors.Accent, GRID_TILE_SHAPE) else Modifier)
            .tvFocusOutline(tvUi && focused, GRID_TILE_SHAPE)
            .tvFileRemoteClick(tvUi, { focused }, onClick, onLongClick)
            .then(
                if (onLongClick != null) Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                else Modifier.clickable(onClick = onClick)
            ),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            GridThumbnail(entry)
            if (selected) {
                Box(Modifier.fillMaxSize().background(AppColors.Accent.copy(alpha = 0.25f)))
            }
            if (selectionMode) {
                Icon(
                    if (selected) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                    contentDescription = if (selected) "Выбрано" else "Выбрать",
                    tint = if (selected) AppColors.Accent else Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp)
                        .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(50)),
                )
            }
        }
        FileGridMetadata(entry, dateShown, includeName = false, uniformHeight = uniformFooter, selected = selected)
    }
}

/** Время для подписи; недавние файлы используют отдельное подтверждённое событие файла. */
private fun FileEntry.stampTime(mode: DateShown): Pair<Long?, Boolean> =
    if (mode == DateShown.RECENT) recentAt to false
    else if (mode == DateShown.ADDED && dateAdded != null) dateAdded to false
    else if (mode == DateShown.ADDED) lastModified.takeIf { it > 0 } to true
    else lastModified.takeIf { it > 0 } to false

/**
 * Shared compact grid item. Preserve full-size square previews and add a slim
 * metadata footer outside the preview for ALL types, including APKs and folders.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GridCell(
    entry: FileEntry,
    selected: Boolean,
    selectionMode: Boolean,
    dateShown: DateShown,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (entry.kind == FileKind.IMAGE || entry.kind == FileKind.VIDEO) {
        GalleryMediaCell(
            entry = entry,
            selected = selected,
            selectionMode = selectionMode,
            dateShown = dateShown,
            onClick = onClick,
            onLongClick = onLongClick,
            uniformFooter = true,
            modifier = modifier,
        )
        return
    }

    val shape = GRID_TILE_SHAPE
    val tvUi = isTelevisionUi()
    var focused by remember(entry.path) { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth()
            .folderFocus(entry.path)
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(if (selected) AppColors.AccentContainer else AppColors.Card)
            .then(if (selected) Modifier.border(2.dp, AppColors.Accent, shape) else Modifier)
            .tvFocusOutline(tvUi && focused, shape)
            .tvFileRemoteClick(tvUi, { focused }, onClick, onLongClick)
            .then(
                if (onLongClick != null) Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                else Modifier.clickable(onClick = onClick)
            ),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            GridThumbnail(entry)
            if (selectionMode) {
                Icon(
                    if (selected) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                    contentDescription = if (selected) "Выбрано" else "Выбрать",
                    tint = if (selected) AppColors.Accent else Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp)
                        .background(Color.Black.copy(alpha = 0.48f), RoundedCornerShape(50)),
                )
            }
        }
        FileGridMetadata(entry, dateShown, includeName = true, uniformHeight = true, selected = selected)
    }
}

/** Действие панели выбора: значок с подписью, чтобы было видно, что делает кнопка. */
@Composable
private fun LabeledAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String,
    modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .tvRemoteFocus(RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = label, tint = AppColors.TextPrimary)
        Text(label, style = MaterialTheme.typography.labelSmall, color = AppColors.TextPrimary, maxLines = 1)
    }
}

fun LazyGridScope.fullWidthItem(content: @Composable () -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { content() }
}

/** Панель режима выбора: количество, «Выбрать все», действия. [onAllActions] — полное меню для одного файла. */
@Composable
fun SelectionBar(
    selection: SelectionState,
    entries: List<FileEntry>,
    modifier: Modifier = Modifier,
    onAllActions: ((FileEntry) -> Unit)? = null,
    remote: TvSelectionFocus? = null,
) {
    if (!selection.active) return
    val context = LocalContext.current
    val transferManager = io.personal.filemanager.ui.appContainer().transfer
    val transferNavigator = LocalNavigator.current
    val fileOps = LocalFileOps.current
    val visible = remember(entries) { entries.distinctBy { it.path } }
    val chosen = remember(visible, selection.paths) { visible.filter { it.path in selection.paths } }
    if (chosen.isEmpty()) return
    var more by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(12.dp)
            .navigationBarsPadding()
            .card(RoundedCornerShape(20.dp))
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { remote?.restore(); selection.clear() },
                modifier = (remote?.let { it.button(it.cancel) } ?: Modifier).tvRemoteFocus()) {
                Icon(Icons.Filled.Close, contentDescription = "Отменить выбор")
            }
            Text("Выбрано: ${chosen.size}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { selection.set(visible.map { it.path }) },
                modifier = (remote?.let { it.button(it.all) } ?: Modifier).tvRemoteFocus()) {
                Icon(Icons.Filled.SelectAll, contentDescription = "Выбрать все")
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            LabeledAction(Icons.Filled.ContentCopy, "Копировать", remote?.let { it.button(it.copy) } ?: Modifier) { fileOps.copy(chosen); selection.clear() }
            LabeledAction(Icons.AutoMirrored.Filled.DriveFileMove, "Переместить", remote?.let { it.button(it.move) } ?: Modifier) { fileOps.move(chosen); selection.clear() }
            // Выбор не сбрасывается: при «Отмене» в диалоге он остаётся; удалённые файлы уходят из выбора сами.
            LabeledAction(Icons.Filled.Delete, "Удалить", remote?.let { it.button(it.delete) } ?: Modifier) { fileOps.delete(chosen) }
            Box {
                LabeledAction(Icons.Filled.MoreVert, "Ещё", remote?.let { it.button(it.more) } ?: Modifier) { more = true }
                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    DropdownMenuItem(text = { Text("Поделиться") }, onClick = { more = false; FileActions.share(context, chosen) })
                    DropdownMenuItem(text = { Text("Передать") }, onClick = {
                        more = false; transferManager.share(chosen.map { java.io.File(it.path) }); transferNavigator.openSection(io.personal.filemanager.core.SectionId.TRANSFER)
                    })
                    if (chosen.size == 1 && onAllActions != null) {
                        DropdownMenuItem(
                            text = { Text("Все действия…") },
                            onClick = { more = false; val one = chosen.first(); selection.clear(); onAllActions(one) },
                        )
                    }
                    if (chosen.size == 1) {
                        DropdownMenuItem(
                            text = { Text("Переименовать") },
                            onClick = { more = false; fileOps.rename(chosen.first()); selection.clear() },
                        )
                    }
                    if (fileOps.supportsArchives) {
                        DropdownMenuItem(
                            text = { Text("Сжать в архив") },
                            onClick = { more = false; fileOps.compress(chosen); selection.clear() },
                        )
                    }
                }
            }
        }
    }
}

// Android TV must not rely on a draggable partial-height sheet. Android 9 can
// present only the dimmed browser and a handle, with no focusable actions.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilePanel(
    tvUi: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!tvUi) {
        ModalBottomSheet(onDismissRequest = onDismiss, containerColor = AppColors.Surface, content = content)
    } else {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
        ) {
            BoxWithConstraints(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Surface(
                    modifier = Modifier.width(minOf(maxWidth, 620.dp)).heightIn(max = maxHeight),
                    shape = RoundedCornerShape(24.dp),
                    color = AppColors.Surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(1.dp, AppColors.CardBorder),
                ) {
                    Column(content = content)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileActionsSheet(
    entry: FileEntry,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onSelect: (() -> Unit)?,
    onDetails: () -> Unit,
) {
    val context = LocalContext.current
    val transferManager = io.personal.filemanager.ui.appContainer().transfer
    val transferNavigator = LocalNavigator.current
    val fileOps = LocalFileOps.current
    val tvUi = isTelevisionUi()
    val firstAction = if (tvUi) remember { FocusRequester() } else null
    FilePanel(tvUi, onDismiss) {
        if (firstAction != null) {
            LaunchedEffect(firstAction) {
                withFrameNanos { }
                firstAction.requestFocus()
            }
        }
        Row(
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileThumbnail(entry, 44.dp)
            Spacer(Modifier.width(12.dp))
            Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        HorizontalDivider(color = AppColors.Divider)
        val scrollModifier = if (tvUi) Modifier.weight(1f, fill = false) else Modifier
        Column(scrollModifier.verticalScroll(rememberScrollState())) {
            SheetAction(
                Icons.AutoMirrored.Filled.OpenInNew, "Открыть",
                modifier = if (firstAction != null) Modifier.focusRequester(firstAction) else Modifier,
            ) { onDismiss(); onOpen() }
            SheetAction(Icons.Filled.SwapHoriz, "Передать") {
                onDismiss(); transferManager.share(listOf(java.io.File(entry.path))); transferNavigator.openSection(io.personal.filemanager.core.SectionId.TRANSFER)
            }
            if (!entry.isDirectory) {
                SheetAction(Icons.Filled.Share, "Поделиться") { onDismiss(); FileActions.share(context, listOf(entry)) }
                if (entry.kind != FileKind.OTHER) {
                    SheetAction(Icons.AutoMirrored.Filled.OpenInNew, "Открыть в другом приложении") {
                        onDismiss(); FileActions.openExternally(context, entry)
                    }
                }
            }
            if (onSelect != null) {
                SheetAction(Icons.Filled.CheckCircle, "Выбрать") { onDismiss(); onSelect() }
            }
            if (fileOps.supportsArchives && entry.kind == FileKind.ARCHIVE) {
                SheetAction(Icons.Filled.Unarchive, "Распаковать…") { onDismiss(); fileOps.extract(entry) }
            }
            if (fileOps.supportsArchives) {
                SheetAction(Icons.Filled.Archive, "Сжать в архив") { onDismiss(); fileOps.compress(listOf(entry)) }
            }
            SheetAction(Icons.Filled.ContentCopy, "Копировать") { onDismiss(); fileOps.copy(listOf(entry)) }
            SheetAction(Icons.AutoMirrored.Filled.DriveFileMove, "Переместить") { onDismiss(); fileOps.move(listOf(entry)) }
            SheetAction(Icons.Filled.DriveFileRenameOutline, "Переименовать") { onDismiss(); fileOps.rename(entry) }
            if (fileOps.supportsFavorites) {
                val fav = fileOps.isFavorite(entry.path)
                SheetAction(if (fav) Icons.Filled.Star else Icons.Filled.StarBorder, if (fav) "Убрать из избранного" else "В избранное") {
                    onDismiss(); fileOps.toggleFavorite(entry)
                }
            }
            SheetAction(Icons.Filled.Delete, "Удалить") { onDismiss(); fileOps.delete(listOf(entry)) }
            SheetAction(Icons.Filled.Info, "Сведения") { onDismiss(); onDetails() }
            Spacer(Modifier.navigationBarsPadding().padding(bottom = 8.dp))
        }
    }
}

@Composable
private fun SheetAction(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(text) },
        leadingContent = { Icon(icon, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = modifier.tvRemoteFocus().clickable(onClick = onClick),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileDetailsSheet(entry: FileEntry, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val uri = remember(entry.path) { FileActions.contentUri(context, entry.path)?.toString() ?: "недоступен" }
    val tvUi = isTelevisionUi()
    FilePanel(tvUi, onDismiss) {
        val contentModifier = if (tvUi) Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()) else Modifier
        Column(contentModifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            Text("Сведения", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.size(12.dp))
            SelectionContainer {
                Column {
                    DetailLine("Имя", entry.name)
                    DetailLine("Путь", entry.path)
                    if (entry.isDirectory) {
                        DetailLine("Тип", "Папка")
                        entry.childCount?.let { DetailLine("Содержимое", pluralRu(it, "объект", "объекта", "объектов")) }
                    } else {
                        DetailLine("Размер", "${formatSize(entry.size)} (${entry.size} байт)")
                        DetailLine("Тип", FileActions.mimeOf(entry))
                        DetailLine("URI для отправки", uri)
                    }
                    DetailLine("Изменён", formatFullDate(entry.lastModified))
                    entry.dateAdded?.let { DetailLine("Добавлен в медиатеку Android", formatFullDate(it)) }
                }
            }
        }
        if (tvUi) {
            val closeFocus = remember { FocusRequester() }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.End).padding(end = 16.dp, bottom = 8.dp)
                    .focusRequester(closeFocus).tvRemoteFocus(),
            ) { Text("Закрыть") }
            LaunchedEffect(closeFocus) {
                withFrameNanos { }
                closeFocus.requestFocus()
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun GridThumbnail(entry: FileEntry) {
    Box(Modifier.fillMaxSize().background(AppColors.Card), contentAlignment = Alignment.Center) {
        if (entry.kind == FileKind.IMAGE || entry.kind == FileKind.VIDEO) {
            KindBadge(entry.kind, 48.dp)
            coil3.compose.AsyncImage(
                model = MediaThumb.of(entry),
                contentDescription = entry.name,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (entry.kind == FileKind.VIDEO) {
                Icon(
                    Icons.Filled.PlayCircle,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.size(32.dp),
                )
            }
        } else {
            // Папки, документы, архивы, APK (иконка приложения) — понятный значок типа.
            FileThumbnail(entry, 74.dp)
        }
    }
}
