package io.personal.filemanager.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.personal.filemanager.core.SectionId
import io.personal.filemanager.data.settings.TabConfig
import io.personal.filemanager.ui.components.SectionIcon
import io.personal.filemanager.ui.components.tvFocusOutline
import io.personal.filemanager.ui.components.tvRemoteFocus
import io.personal.filemanager.ui.theme.AppColors

/**
 * Saved local shortcuts are independent from the four fixed top-level destinations.
 * This composer is only used inside Routes.LOCAL_FILES, where the Hub bar is absent.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LocalFileShortcuts(
    tabs: List<TabConfig>,
    onOpen: (SectionId) -> Unit,
    onConfigure: () -> Unit,
    onCreateRecent: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = tabs.mapNotNull { tab -> SectionId.fromKey(tab.id)?.let { it to tab } }
    if (items.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Быстрый доступ", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface)
            IconButton(onClick = onConfigure, modifier = Modifier.tvRemoteFocus()) {
                Icon(Icons.Filled.Edit, contentDescription = "Настроить быстрый доступ")
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("local-shortcuts"),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items.forEach { (id, tab) ->
                key(id) {
                    var focused by remember { mutableStateOf(false) }
                    var menu by remember { mutableStateOf(false) }
                    val shape = RoundedCornerShape(14.dp)
                    Box {
                        Row(Modifier.onFocusChanged { focused = it.isFocused }
                            .clip(shape).background(if (focused) AppColors.AccentContainer else AppColors.Card)
                            .border(1.dp, AppColors.CardBorder, shape).tvFocusOutline(focused, shape, AppColors.Accent)
                            .testTag("local-shortcut-${id.name}")
                            .combinedClickable(role = Role.Button, onClick = { onOpen(id) },
                                onLongClick = if (id == SectionId.RECENT) ({ menu = true }) else null,
                                onLongClickLabel = if (id == SectionId.RECENT) "Создать файл или папку" else null)
                            .widthIn(min = 88.dp).heightIn(min = 52.dp)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            SectionIcon(tab.icon, tab.color, 24.dp)
                            Text(id.title, style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (id == SectionId.RECENT) {
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Создать файл или папку") }, onClick = {
                                    menu = false; onCreateRecent()
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}
