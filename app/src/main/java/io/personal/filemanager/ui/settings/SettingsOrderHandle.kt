package io.personal.filemanager.ui.settings

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import io.personal.filemanager.ui.components.tvRemoteFocus

/** Touch keeps the existing drag gesture. TV operates the same move callbacks using OK and the D-pad. */
@Composable
internal fun SettingsOrderHandle(
    title: String, handle: Modifier, moveUp: (() -> Unit)?, moveDown: (() -> Unit)?
) {
    val config = LocalConfiguration.current
    val isTv = (config.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
    if (!isTv) {
        Box(handle.size(40.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.DragIndicator, contentDescription = "Перетащить «$title»", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    var choose by remember(title) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { choose = true }, enabled = moveUp != null || moveDown != null,
            modifier = Modifier.tvRemoteFocus()) {
            Icon(Icons.Outlined.SwapVert, contentDescription = "Переместить «$title»", tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
            DropdownMenuItem(text = { Text("Выше") }, enabled = moveUp != null, onClick = {
                choose = false
                moveUp?.invoke()
            }, modifier = Modifier.tvRemoteFocus())
            DropdownMenuItem(text = { Text("Ниже") }, enabled = moveDown != null, onClick = {
                choose = false
                moveDown?.invoke()
            }, modifier = Modifier.tvRemoteFocus())
        }
    }
}
