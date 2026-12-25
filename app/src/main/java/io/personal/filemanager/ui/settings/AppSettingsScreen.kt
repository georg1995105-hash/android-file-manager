package io.personal.filemanager.ui.settings

import androidx.compose.ui.platform.testTag
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.filemanager.BuildConfig
import io.personal.filemanager.data.settings.UiConfig
import io.personal.filemanager.ui.LocalNavigator
import io.personal.filemanager.ui.Routes
import io.personal.filemanager.ui.appContainer
import io.personal.filemanager.ui.components.ScreenTopBar
import io.personal.filemanager.ui.components.tvRemoteFocus
import kotlinx.coroutines.launch

internal enum class NexusSettingsCategory(val label: String, val icon: ImageVector) {
    APP("Приложение", Icons.Outlined.Widgets),
    STORAGE("Хранилище", Icons.Outlined.FolderOpen),
    SECURITY("Безопасность", Icons.Outlined.Shield),
    APPEARANCE("Внешний вид", Icons.Outlined.Tune)
}

/** The routes, preferences and repositories are shared. Only the arrangement changes. */
@Composable
fun AppSettingsScreen(showBack: Boolean = true) {
    val navigator = LocalNavigator.current
    val settings = appContainer().settings
    val config by settings.uiConfig.collectAsStateWithLifecycle(initialValue = UiConfig.defaults())
    val scope = rememberCoroutineScope()
    var categoryName by rememberSaveable { mutableStateOf(NexusSettingsCategory.APP.name) }
    val category = NexusSettingsCategory.valueOf(categoryName)
    val system = LocalConfiguration.current
    val tv = (system.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION

    Column(Modifier.fillMaxSize()) {
        ScreenTopBar(title = "Настройки", onBack = if (showBack) ({ navigator.back() }) else null)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val sideBySide = tv || (system.smallestScreenWidthDp >= 600 && maxWidth >= 440.dp)
            NexusSettingsContent(
                category = category,
                select = { categoryName = it.name },
                sideBySide = sideBySide,
                modifier = Modifier.fillMaxSize(),
                categoryWidth = (maxWidth * 0.31f).coerceIn(144.dp, 246.dp)
            ) {
                when (category) {
                    NexusSettingsCategory.APP -> {
                        SettingsRow("Версия и обновления", Icons.Outlined.SystemUpdate, BuildConfig.VERSION_NAME) { navigator.open(Routes.UPDATES) }
                        SettingsDivider()
                        SettingsRow("Резервные копии", Icons.Outlined.Save) { navigator.open(Routes.BACKUP) }
                    }
                    NexusSettingsCategory.STORAGE -> {
                        SettingsRow("Личное облако", Icons.Outlined.Cloud, "Google Диск") { navigator.open(Routes.CLOUD) }
                        SettingsDivider()
                        SettingsRow("Анализ памяти", Icons.Outlined.Storage) { navigator.open(Routes.ANALYZER) }
                        SettingsDivider()
                        SettingsRow("Корзина", Icons.Outlined.DeleteOutline) { navigator.open(Routes.TRASH) }
                        SettingsDivider()
                        SettingsToggle("Использовать корзину", "При выключении — удаление без восстановления.", config.trashEnabled) { value ->
                            scope.launch { settings.updateUiConfig { it.copy(trashEnabled = value) } }
                        }
                        SettingsDivider()
                        SettingsToggle("Корзина в меню", "Сохранённые файлы не удаляются.", config.showTrashShortcut) { value ->
                            scope.launch { settings.updateUiConfig { it.copy(showTrashShortcut = value) } }
                        }
                    }
                    NexusSettingsCategory.SECURITY ->
                        SettingsRow("Личный сейф", Icons.Outlined.Lock, "PIN · лицо или отпечаток") { navigator.open(Routes.VAULT) }
                    NexusSettingsCategory.APPEARANCE -> {
                        SettingsRow("Главная и размер плиток", Icons.Outlined.GridView) { navigator.open(Routes.SETTINGS_TILES) }
                        SettingsDivider()
                        SettingsRow("Навигация и разделы", Icons.Outlined.ViewModule) { navigator.open(Routes.SETTINGS_TABS) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun NexusSettingsContent(
    category: NexusSettingsCategory,
    select: (NexusSettingsCategory) -> Unit,
    sideBySide: Boolean,
    modifier: Modifier = Modifier,
    categoryWidth: androidx.compose.ui.unit.Dp = 190.dp,
    parameters: @Composable ColumnScope.() -> Unit
) {
    if (sideBySide) {
        Row(modifier.padding(start = 14.dp, top = 6.dp, end = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.width(categoryWidth).verticalScroll(rememberScrollState()).selectableGroup()
                .padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                NexusSettingsCategory.values().forEach { item ->
                    SettingsCategoryButton(item, category == item, { select(item) }, Modifier.fillMaxWidth())
                }
            }
            key(category) {
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                    NexusSettingsPanel(parameters)
                }
            }
        }
    } else {
        Column(modifier.verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 5.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                NexusSettingsCategory.values().asList().chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        pair.forEach { item ->
                            SettingsCategoryButton(item, category == item, { select(item) }, Modifier.weight(1f))
                        }
                    }
                }
            }
            NexusSettingsPanel(parameters)
        }
    }
}

@Composable
internal fun NexusSettingsPanel(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(17.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(Brush.verticalGradient(listOf(colors.surfaceVariant, colors.surface)))
        .border(1.dp, colors.outlineVariant.copy(alpha = .65f), shape).padding(3.dp), content = content)
}

@Composable
private fun SettingsCategoryButton(item: NexusSettingsCategory, selected: Boolean, onSelect: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    val configuration = LocalConfiguration.current
    val tv = (configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
    val categoryInteraction = remember { MutableInteractionSource() }
    Row(modifier.clip(shape).background(if (selected) colors.secondaryContainer else colors.surfaceVariant)
        .border(1.dp, if (selected) colors.primary.copy(alpha = .60f) else colors.outlineVariant.copy(alpha = .65f), shape)
        .tvRemoteFocus(shape).testTag("nexus_settings_" + item.name.lowercase()).selectable(
            selected = selected,
            interactionSource = categoryInteraction,
            indication = if (tv) null else LocalIndication.current,
            role = Role.Tab,
            onClick = onSelect
        )
        .heightIn(min = 50.dp).padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(item.icon, contentDescription = null, modifier = Modifier.size(21.dp), tint = colors.primary)
        Text(item.label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 11.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
}

@Composable
private fun SettingsRow(title: String, icon: ImageVector, subtitle: String? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(13.dp)
    Row(Modifier.fillMaxWidth().clip(shape).tvRemoteFocus(shape).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        Icon(Icons.Outlined.ChevronRight, contentDescription = null, modifier = Modifier.size(19.dp), tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun SettingsToggle(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(13.dp)
    Row(Modifier.fillMaxWidth().clip(shape).tvRemoteFocus(shape)
        .toggleable(checked, role = Role.Switch, onValueChange = onChange)
        .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
