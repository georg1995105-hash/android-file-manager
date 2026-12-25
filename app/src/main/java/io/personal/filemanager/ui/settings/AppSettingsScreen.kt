package io.personal.filemanager.ui.settings
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester

import androidx.compose.ui.platform.testTag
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.font.FontWeight
import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.ui.theme.NexusLayer
import io.personal.filemanager.ui.theme.nexusMaterial
import io.personal.filemanager.BuildConfig
import io.personal.filemanager.data.settings.UiConfig
import io.personal.filemanager.data.settings.NexusTheme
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
    val tv = io.personal.filemanager.ui.isTelevisionUi()
    val phone = !tv && system.smallestScreenWidthDp < 600
    val rootPhone = phone && !showBack
    val theme by settings.nexusTheme.collectAsStateWithLifecycle(initialValue = AppColors.theme)
    val tvLinksVisible by settings.tvLinksVisible.collectAsStateWithLifecycle(initialValue = false)
    var themePicker by rememberSaveable { mutableStateOf(false) }
    // NavHost preserves this marker with the Settings entry, not globally.
    // Mark only the History action, and restore after this entry is RESUMED
    // (after its pop transition), not while leaving or on every composition.
    var historyFocusPending by rememberSaveable { mutableStateOf(false) }
    val historyRowFocus = remember { FocusRequester() }
    var historyRowFocused by remember { mutableStateOf(false) }
    if (tv) {
        LifecycleResumeEffect(category, historyRowFocus) {
            val restore = if (category == NexusSettingsCategory.STORAGE && historyFocusPending) {
                scope.launch {
                    // A focus node may attach on the next frame. Bound the
                    // attempt to this resume; never steal later D-pad focus.
                    repeat(3) {
                        withFrameNanos { }
                        if (historyRowFocused) {
                            historyFocusPending = false
                            return@launch
                        }
                        runCatching { historyRowFocus.requestFocus() }
                    }
                    historyFocusPending = false
                }
            } else null
            onPauseOrDispose { restore?.cancel() }
        }
    }

    Column(
        Modifier.fillMaxSize().then(if (rootPhone) {
            // The selected primary navigation item already labels this root.
            // Retain the safe top inset even without a visible screen header.
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
        } else Modifier)
    ) {
        if (!rootPhone) {
            ScreenTopBar(title = "Настройки", onBack = if (showBack) ({ navigator.back() }) else null)
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val sideBySide = tv || (system.smallestScreenWidthDp >= 600 && maxWidth >= 440.dp)
            NexusSettingsContent(
                category = category,
                select = { categoryName = it.name },
                sideBySide = sideBySide,
                phoneBottomCategories = phone,
                bottomAlignShortParameters = rootPhone,
                showStorageCleanup = rootPhone,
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
                        SettingsRow(
                            "История передач", Icons.Outlined.History,
                            modifier = if (tv) Modifier.focusRequester(historyRowFocus)
                                .onFocusChanged { historyRowFocused = it.isFocused } else Modifier,
                        ) {
                            if (tv) historyFocusPending = true
                            navigator.open(Routes.TRANSFER_HISTORY)
                        }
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
                        SettingsRow("Цветовая тема", Icons.Outlined.Palette, theme.title) { themePicker = true }
                        SettingsDivider()
                        if (tv) {
                            SettingsToggle(
                                "Показывать ссылки на Android TV",
                                "Добавляет раздел «Ссылки» в верхнюю навигацию.",
                                tvLinksVisible,
                                modifier = Modifier.testTag("tv_links_visibility"),
                            ) { visible -> scope.launch { settings.setTvLinksVisible(visible) } }
                            SettingsDivider()
                        }
                        SettingsRow("Главная и размер плиток", Icons.Outlined.GridView) { navigator.open(Routes.SETTINGS_TILES) }
                        SettingsDivider()
                        SettingsRow("Навигация и разделы", Icons.Outlined.ViewModule) { navigator.open(Routes.SETTINGS_TABS) }
                    }
                }
            }
        }
    }
    if (themePicker) {
        AlertDialog(
            onDismissRequest = { themePicker = false },
            title = { Text("Цветовая тема") },
            text = {
                Column(Modifier.selectableGroup()) {
                    NexusTheme.entries.forEach { choice ->
                        val choiceShape = RoundedCornerShape(13.dp)
                        Row(
                            Modifier.fillMaxWidth().clip(choiceShape).tvRemoteFocus(choiceShape)
                                .selectable(
                                    selected = choice == theme,
                                    role = Role.RadioButton,
                                    onClick = {
                                        scope.launch { settings.setNexusTheme(choice) }
                                        themePicker = false
                                    },
                                ).heightIn(min = 52.dp).padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = choice == theme, onClick = null)
                            Text(choice.title, Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { themePicker = false }, modifier = Modifier.tvRemoteFocus()) { Text("Закрыть") }
            },
        )
    }
}

@Composable
internal fun NexusSettingsContent(
    category: NexusSettingsCategory,
    select: (NexusSettingsCategory) -> Unit,
    sideBySide: Boolean,
    modifier: Modifier = Modifier,
    categoryWidth: androidx.compose.ui.unit.Dp = 190.dp,
    phoneBottomCategories: Boolean = false,
    bottomAlignShortParameters: Boolean = false,
    showStorageCleanup: Boolean = false,
    parameters: @Composable ColumnScope.() -> Unit
) {
    val group = RoundedCornerShape(20.dp)
    if (sideBySide) {
        Box(modifier, contentAlignment = Alignment.TopCenter) {
            Row(
                Modifier.widthIn(max = 1060.dp).fillMaxWidth()
                    .padding(start = 16.dp, top = 6.dp, end = 16.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    Modifier.width(categoryWidth).verticalScroll(rememberScrollState()).selectableGroup()
                        .nexusMaterial(group, NexusLayer.Recess).padding(5.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    NexusSettingsCategory.values().forEach { item ->
                        SettingsCategoryButton(item, category == item, { select(item) }, Modifier.fillMaxWidth(), compactGrid = false)
                    }
                }
                key(category) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
                        NexusSettingsPanel(parameters)
                    }
                }
            }
        }
    } else if (phoneBottomCategories) {
        // AppRoot already consumes the measured floating navigation inset.
        // The remaining IME inset is local to this screen; no fixed nav height.
        BoxWithConstraints(
            modifier.imePadding().padding(
                start = 12.dp, end = 12.dp, top = 4.dp,
                bottom = if (bottomAlignShortParameters) 12.dp else 4.dp,
            )
        ) {
            val viewportWidth = maxWidth
            val viewportHeight = maxHeight
            val density = LocalDensity.current
            val imeVisible = WindowInsets.ime.getBottom(density) > 0
            val crampedHeight = maxHeight < 280.dp
            // Capture the BoxWithConstraints receiver before entering ColumnScope.
            val compactCategoryRow = crampedHeight && maxWidth >= 330.dp
            val largeText = LocalDensity.current.fontScale >= 1.4f
            val categoryMaxHeight = (maxHeight * (if (crampedHeight || largeText) .46f else .42f))
                .coerceAtLeast(1.dp)
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                key(category) {
                    if (bottomAlignShortParameters) {
                        // This weighted box owns the remaining viewport, not
                        // the panel's height. A short scroll child wraps and
                        // meets the category grid; a long one occupies the
                        // entire viewport with ordinary top-start scrolling.
                        // Measure the actual available gap; do not allocate space for a
                        // recommendation or change the already anchored settings controls.
                        var viewportPx by remember(viewportWidth, viewportHeight, density) { mutableIntStateOf(0) }
                        var parametersPx by remember(viewportWidth, viewportHeight, density) { mutableIntStateOf(0) }
                        Box(
                            Modifier.weight(1f).fillMaxWidth().onSizeChanged { viewportPx = it.height },
                            contentAlignment = Alignment.BottomCenter,
                            propagateMinConstraints = false,
                        ) {
                            Column(
                                Modifier.fillMaxWidth().onSizeChanged { parametersPx = it.height }
                                    .verticalScroll(rememberScrollState())
                            ) {
                                NexusSettingsPanel(parameters)
                            }
                            if (showStorageCleanup && !imeVisible && !crampedHeight &&
                                density.fontScale < 1.3f && viewportWidth >= 300.dp && parametersPx > 0 &&
                                viewportPx - parametersPx >= with(density) { 132.dp.roundToPx() }
                            ) {
                                Box(Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                                    .fillMaxWidth().heightIn(max = 112.dp)) {
                                    StorageCleanupCard()
                                }
                            }
                        }
                    } else {
                        // Nested phone settings retain the existing header/layout.
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                            NexusSettingsPanel(parameters)
                        }
                    }
                }
                // Independent scroll only matters when landscape, a short
                // window, large text or a keyboard makes both rows too tall.
                SettingsCategoryGrid(
                    category, select, Modifier.fillMaxWidth().heightIn(max = categoryMaxHeight),
                    group, bottomGrid = true, compactRow = compactCategoryRow, scrollable = true
                )
            }
        }
    } else {
        // Narrow tablet split-screen: the already approved compact tablet
        // arrangement stays exactly as before.
        Column(
            modifier.verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SettingsCategoryGrid(category, select, Modifier.fillMaxWidth(), group)
            NexusSettingsPanel(parameters)
        }
    }
}

@Composable
private fun SettingsCategoryGrid(
    category: NexusSettingsCategory,
    select: (NexusSettingsCategory) -> Unit,
    modifier: Modifier,
    group: RoundedCornerShape,
    bottomGrid: Boolean = false,
    compactRow: Boolean = false,
    scrollable: Boolean = false,
) {
    val panel = modifier.selectableGroup().nexusMaterial(group, NexusLayer.Recess)
    Column(
        panel.then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(if (bottomGrid) 4.dp else 5.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        NexusSettingsCategory.values().asList().chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                pair.forEach { item ->
                    SettingsCategoryButton(
                        item, category == item, { select(item) }, Modifier.weight(1f), compactGrid = true,
                        bottomGrid = bottomGrid, compactRow = compactRow
                    )
                }
            }
        }
    }
}

@Composable
internal fun NexusSettingsPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().nexusMaterial(RoundedCornerShape(20.dp), NexusLayer.Tile).padding(5.dp),
        content = content
    )
}

@Composable
private fun SettingsCategoryButton(
    item: NexusSettingsCategory, selected: Boolean, onSelect: () -> Unit,
    modifier: Modifier, compactGrid: Boolean,
    bottomGrid: Boolean = false,
    compactRow: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(15.dp)
    val tv = io.personal.filemanager.ui.isTelevisionUi()
    val interaction = remember { MutableInteractionSource() }
    val fill = if (selected) Modifier.background(AppColors.AccentContainer, shape)
        .border(1.dp, AppColors.Accent.copy(alpha = .43f), shape) else Modifier
    val m = modifier.clip(shape).then(fill).tvRemoteFocus(shape)
        .testTag("nexus_settings_" + item.name.lowercase()).selectable(
            selected = selected, interactionSource = interaction,
            indication = if (tv) null else LocalIndication.current,
            role = Role.Tab, onClick = onSelect
        )
    val label: @Composable () -> Unit = {
        Text(item.label, style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) colors.onSurface else colors.onSurfaceVariant)
    }
    if (compactGrid && compactRow) {
        Row(
            m.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(item.icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = AppColors.Accent)
            label()
        }
    } else if (compactGrid) {
        Column(
            m.heightIn(min = if (bottomGrid) 54.dp else 60.dp)
                .padding(horizontal = if (bottomGrid) 10.dp else 12.dp, vertical = if (bottomGrid) 6.dp else 7.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
        ) {
            Icon(item.icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = AppColors.Accent)
            label()
        }
    } else {
        Row(
            m.heightIn(min = if (tv) 57.dp else 50.dp).padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(item.icon, contentDescription = null, modifier = Modifier.size(if (tv) 24.dp else 21.dp), tint = AppColors.Accent)
            label()
        }
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(start = 45.dp, end = 10.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .34f))
}

@Composable
private fun SettingsRow(
    title: String, icon: ImageVector, subtitle: String? = null,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(13.dp)
    Row(Modifier.fillMaxWidth().then(modifier).clip(shape).tvRemoteFocus(shape).clickable(role = Role.Button, onClick = onClick)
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
private fun SettingsToggle(title: String, detail: String, checked: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(13.dp)
    Row(Modifier.fillMaxWidth().then(modifier).clip(shape).tvRemoteFocus(shape)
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
