package io.personal.filemanager.ui.viewer

import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.personal.filemanager.ui.components.tvRemoteFocus
import io.personal.filemanager.ui.theme.AppColors

/** UTF-16 offsets into the original document, including CRLF and blank lines. */
internal fun lineStarts(text: String): IntArray {
    var count = 1
    for (i in text.indices) {
        if (text[i] == '\n' || (text[i] == '\r' && text.getOrNull(i + 1) != '\n')) count++
    }
    val starts = IntArray(count)
    var next = 1
    for (i in text.indices) {
        if (text[i] == '\n' || (text[i] == '\r' && text.getOrNull(i + 1) != '\n')) starts[next++] = i + 1
    }
    return starts
}

internal fun lineSelection(text: String, starts: IntArray, index: Int): TextRange {
    val start = starts[index]
    var end = starts.getOrNull(index + 1) ?: text.length
    while (end > start && (text[end - 1] == '\n' || text[end - 1] == '\r')) end--
    return TextRange(start, end)
}

internal fun moveTextEdge(text: String, range: TextRange, direction: Int, extend: Boolean): TextRange {
    val end = range.end
    if (end == 0 && direction < 0 || end == text.length && direction > 0) return range
    var moved = Character.offsetByCodePoints(text, end, direction)
    if (moved > 0 && text.getOrNull(moved) == '\n' && text[moved - 1] == '\r') moved += direction
    return TextRange(if (extend) range.start else moved, moved)
}

@Composable
internal fun TvTextReader(
    text: String, starts: IntArray, mono: Boolean, syntax: SyntaxHighlight,
    initial: Int, onFocus: (Int) -> Unit, onCopy: (TextRange) -> Unit,
    onSelect: (TextRange) -> Unit, actions: FocusRequester, marks: List<TextRange> = emptyList(),
) {
    val first = remember(text) { initial.coerceIn(starts.indices) }
    val state = rememberLazyListState(first)
    val scope = rememberCoroutineScope()
    val input = androidx.compose.ui.platform.LocalInputModeManager.current
    var target by remember(text) { mutableStateOf<Int?>(first) }
    fun move(i: Int, delta: Int): Boolean {
        val layout = state.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.index == i } ?: return false
        val height = layout.viewportEndOffset - layout.viewportStartOffset
        // A single wrapped URL may occupy several screens.
        if (row.size > height) {
            val remaining = if (delta > 0) row.offset + row.size - layout.viewportEndOffset
                else layout.viewportStartOffset - row.offset
            if (remaining > 0) {
                scope.launch { state.scrollBy(delta * minOf(height * .8f, remaining.toFloat())) }
                return true
            }
        }
        val next = i + delta
        if (next !in starts.indices) return false
        target = next
        if (layout.visibleItemsInfo.none { it.index == next }) scope.launch { state.scrollToItem(next) }
        return true
    }
    LazyColumn(Modifier.fillMaxSize().padding(12.dp), state = state) {
        items(starts.size) { i ->
            val requester = remember { FocusRequester() }
            if (target == i) LaunchedEffect(i) {
                input.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)
                requester.requestFocus()
                target = null
            }
            val range = lineSelection(text, starts, i)
            val marked = remember(marks, range) { marks.filter { it.min < range.max && range.min < it.max } }
            var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
            val line = remember(text, i, marked) {
                val styled = syntax.filter(AnnotatedString(text.substring(range.min, range.max))).text
                val builder = AnnotatedString.Builder(styled)
                for (mark in marked) builder.addStyle(
                    SpanStyle(fontFamily = FontFamily.Monospace, background = AppColors.Accent.copy(alpha = .28f),
                        color = AppColors.TextPrimary),
                    maxOf(mark.min, range.min) - range.min, minOf(mark.max, range.max) - range.min)
                builder.toAnnotatedString()
            }
            val preferred = marked.singleOrNull() ?: range
            var focused by remember { mutableStateOf(false) }
            val shape = RoundedCornerShape(8.dp)
            Row(Modifier.fillMaxWidth()
                .focusRequester(requester)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onFocus(i)
                }
                .onPreviewKeyEvent {
                    if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                        Key.DirectionRight -> { actions.requestFocus(); true }
                        Key.DirectionDown -> move(i, 1)
                        Key.DirectionUp -> move(i, -1)
                        else -> false
                    }
                }
                .tvRemoteFocus(shape)
                .background(if (focused) AppColors.Accent.copy(alpha = .14f) else androidx.compose.ui.graphics.Color.Transparent, shape)
                .combinedClickable(
                    onClickLabel = if (preferred == range) "Копировать строку" else "Копировать моно",
                    onClick = { onFocus(i); onCopy(preferred) },
                    onLongClickLabel = "Выделить текст", onLongClick = { onFocus(i); onSelect(preferred) },
                )
                .padding(horizontal = 12.dp, vertical = if (range.collapsed) 2.dp else 9.dp)) {
                Text((i + 1).toString(), Modifier.width(54.dp), color = AppColors.TextSecondary, fontSize = 13.sp)
                Text(line, color = AppColors.TextPrimary, fontSize = 16.sp, lineHeight = 22.sp,
                    onTextLayout = { layout = it },
                    modifier = if (marked.isEmpty()) Modifier else Modifier.pointerInput(marked, range) {
                        detectTapGestures(onLongPress = { onFocus(i); onSelect(range) }) { position ->
                            val offset = layout?.getOffsetForPosition(position) ?: return@detectTapGestures
                            onFocus(i)
                            onCopy(marked.firstOrNull { offset + range.min in it.min until it.max } ?: range)
                        }
                    },
                    fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
            }
        }
    }
}
