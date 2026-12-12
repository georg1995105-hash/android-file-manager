package io.personal.filemanager.ui.components

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import io.personal.filemanager.data.BrowserHistory

/** Restore once per visit, never steal focus again while scrolling. */
internal class FolderFocus(private val history: BrowserHistory, private val key: String) {
    var restore = history.readFocus(key)
    fun focused(path: String) {
        restore = null
        history.saveFocus(key, path)
    }
}

internal val LocalFolderFocus = staticCompositionLocalOf<FolderFocus?> { null }

@Composable
internal fun Modifier.folderFocus(path: String): Modifier {
    val folder = LocalFolderFocus.current ?: return this
    val requester = remember(path) { FocusRequester() }
    LaunchedEffect(folder, path) {
        if (folder.restore == path) {
            folder.restore = null
            requester.requestFocus()
        }
    }
    return focusRequester(requester).onFocusChanged { if (it.isFocused) folder.focused(path) }
}
