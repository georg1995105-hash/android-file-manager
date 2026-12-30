@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package io.personal.filemanager.ui

import androidx.lifecycle.compose.LifecycleStartEffect

import io.personal.filemanager.ui.components.tvFocusOutline

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.onFocusChanged
import android.content.Context
import io.personal.filemanager.data.updates.OtaUpdater
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import io.personal.filemanager.ui.hub.HubHome
import io.personal.filemanager.ui.hub.DriveScreen
import android.net.Uri
import io.personal.filemanager.ui.hub.HubSettings
import io.personal.filemanager.ui.hub.HubNavigation
import io.personal.filemanager.ui.hub.HubTab
import io.personal.filemanager.ui.hub.hubRootSwipe
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import io.personal.filemanager.BuildConfig
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.personal.filemanager.core.FileKind
import io.personal.filemanager.core.SectionId
import io.personal.filemanager.data.FileEntry
import io.personal.filemanager.data.MediaCategory
import io.personal.filemanager.data.settings.TabConfig
import io.personal.filemanager.ui.home.HomeScreen
import io.personal.filemanager.ui.components.QuickCreateDialog
import io.personal.filemanager.ui.icons.IconCatalog
import io.personal.filemanager.ui.sections.ApkScreen
import io.personal.filemanager.ui.sections.AppsScreen
import io.personal.filemanager.ui.sections.BrowserScreen
import io.personal.filemanager.ui.sections.MediaListScreen
import io.personal.filemanager.ui.sections.SearchScreen
import io.personal.filemanager.ui.sections.TrashScreen
import io.personal.filemanager.ui.ops.FileOpsHost
import io.personal.filemanager.ui.ops.FileOpsExtensions
import io.personal.filemanager.ui.personal.FavoritesScreen
import io.personal.filemanager.ui.personal.LinksScreen
import io.personal.filemanager.ui.personal.NoteEditorScreen
import io.personal.filemanager.ui.personal.NotesScreen
import io.personal.filemanager.ui.settings.BackupScreen
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import io.personal.filemanager.ui.analyzer.AnalyzerScreen
import io.personal.filemanager.ui.vault.VaultScreen
import io.personal.filemanager.ui.archive.ArchiveScreen
import io.personal.filemanager.data.archive.ArchiveFormats
import io.personal.filemanager.ui.settings.TabSettingsScreen
import io.personal.filemanager.ui.settings.AppSettingsScreen
import io.personal.filemanager.ui.settings.UpdateScreen
import io.personal.filemanager.ui.settings.TileSettingsScreen
import io.personal.filemanager.ui.theme.AccentColors
import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.ui.viewer.AudioPlayerScreen
import io.personal.filemanager.ui.viewer.MediaViewerScreen
import io.personal.filemanager.ui.viewer.TextViewerScreen
import io.personal.filemanager.ui.viewer.PdfViewerScreen
import io.personal.filemanager.ui.viewer.findActivity

@Composable
fun AppRoot(incomingPath: String? = null, onIncomingConsumed: () -> Unit = {}, incomingShared: List<Uri> = emptyList(), onSharedConsumed: () -> Unit = {}, incomingShareId: Long = 0L) {
    val nav = rememberNavController()
    val context = LocalContext.current
    val tvUi = isTelevisionUi()
    val container = appContainer()
    // Discover local receivers while the app is in the foreground. This NSD
    // operation does not create/register an HTTP(S) listener or grant access.
    // Active foreground receiver/transfer still owns its discovery lifecycle.
    LifecycleStartEffect(container.transfer) {
        container.transfer.discovery.discover(refreshKnown = true)
        container.transfer.foregroundOpened()
        onStopOrDispose {
            container.transfer.foregroundClosed()
            if (!container.transfer.state.value.running) container.transfer.discovery.stopDiscovery()
        }
    }
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val currentTab = when {
        route == Routes.HOME -> HubTab.STORAGE
        route == Routes.HUB_SETTINGS -> HubTab.SETTINGS
        route == Routes.SECTION && backStack?.arguments?.getString("id") == SectionId.TRANSFER.name -> HubTab.TRANSFER
        route == Routes.SECTION && backStack?.arguments?.getString("id") == SectionId.LINKS.name -> HubTab.LINKS
        else -> null
    }
    // This preference is independent of the legacy phone/tablet UiConfig.tabs.
    // Wait for the persisted TV value before deciding whether a restored Links
    // route should leave the stack. Non-TV windows always display all four.
    val tvLinksPreference: Boolean? = if (tvUi) {
        val value by remember(container.settings) {
            container.settings.tvLinksVisible.map<Boolean, Boolean?> { it }
        }.collectAsStateWithLifecycle(initialValue = null)
        value
    } else true
    val hubTabs = remember(tvUi, tvLinksPreference) {
        io.personal.filemanager.ui.hub.hubTabsForDevice(tvUi, tvLinksPreference == true)
    }
    val hiddenLinksRoute = tvUi && tvLinksPreference == false && currentTab == HubTab.LINKS
    val visibleCurrentTab = if (hiddenLinksRoute) HubTab.STORAGE else currentTab?.takeIf { it in hubTabs }
    val showBar = visibleCurrentTab != null
    var focusStorageAfterHide by remember { mutableStateOf(false) }
    LaunchedEffect(hiddenLinksRoute) {
        if (hiddenLinksRoute) {
            focusStorageAfterHide = true
            if (!nav.popBackStack(Routes.HOME, false)) {
                // A restored/deep-linked route can lack HOME. Remove the hidden
                // section rather than leave a Back path to an invisible tab.
                nav.navigate(Routes.HOME) {
                    popUpTo(Routes.SECTION) { inclusive = true }
                    launchSingleTop = true
                }
            }
        }
    }
    val window = LocalConfiguration.current
    // A rotated handset stays a handset; narrow split windows also use compact chrome.
    val widthClass = minOf(window.screenWidthDp, window.smallestScreenWidthDp.takeIf { it > 0 } ?: window.screenWidthDp)
    val chrome = nexusChromeMode(tvUi, widthClass)
    val wide = chrome != NexusChrome.Phone
    val selectHub: (HubTab) -> Unit = { tab ->
        if (tab in hubTabs && tab != currentTab) {
            if (tab == HubTab.STORAGE) nav.popBackStack(Routes.HOME, false)
            else nav.navigate(tab.route) { popUpTo(Routes.HOME); launchSingleTop = true }
        }
    }
    // «Создать» находится в меню ⋮ контекстных экранов, а не в глобальной FAB.
    var showCreateDialog by remember { mutableStateOf(false) }
    val openCreateDialog = { showCreateDialog = true }

    // Навигацию выполняем после снятия модального окна из композиции:
    // иначе NavBackStackEntry может остаться в INITIALIZED во время теста/ухода Activity.
    var pendingEditPath by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(showCreateDialog, pendingEditPath) {
        val next = pendingEditPath ?: return@LaunchedEffect
        if (!showCreateDialog) {
            pendingEditPath = null
            nav.navigate(Routes.edit(next)) { launchSingleTop = true }
        }
    }

    val hostOwner = LocalLifecycleOwner.current
    val navigator = remember(nav, hostOwner) {
        object : AppNavigator {
            override fun openSection(id: SectionId) {
                nav.navigate(Routes.section(id)) { launchSingleTop = true }
            }

            override fun isFileOriginCurrent(origin: LifecycleOwner): Boolean =
                nav.currentBackStackEntry === origin &&
                    origin.lifecycle.currentState != Lifecycle.State.DESTROYED &&
                    hostOwner.lifecycle.currentState != Lifecycle.State.DESTROYED

            override fun openFileFrom(origin: LifecycleOwner, entry: FileEntry, siblings: List<FileEntry>): Boolean {
                // Both the host and the exact originating destination must still own the foreground.
                // No late IO callback can insert a route into a paused/removed back stack.
                if (!isFileOriginCurrent(origin) || origin.lifecycle.currentState != Lifecycle.State.RESUMED ||
                    hostOwner.lifecycle.currentState != Lifecycle.State.RESUMED) return false
                openFileInternal(entry, siblings, singleTop = true)
                return true
            }

            override fun openFile(entry: FileEntry, siblings: List<FileEntry>) {
                openFileInternal(entry, siblings, singleTop = false)
            }

            private fun openFileInternal(entry: FileEntry, siblings: List<FileEntry>, singleTop: Boolean) {
                fun go(route: String) { nav.navigate(route) { launchSingleTop = singleTop } }
                when (entry.kind) {
                    FileKind.IMAGE, FileKind.VIDEO -> {
                        // Соседние фото и видео листаются в одном просмотре.
                        MediaViewerSession.paths = siblings.filter { it.kind == FileKind.IMAGE || it.kind == FileKind.VIDEO }
                            .map { it.path }
                            .ifEmpty { listOf(entry.path) }
                        go(if (entry.kind == FileKind.IMAGE) Routes.image(entry.path) else Routes.video(entry.path))
                    }
                    FileKind.AUDIO -> {
                        AudioViewerSession.paths = siblings.filter { it.kind == FileKind.AUDIO }
                            .map { it.path }.ifEmpty { listOf(entry.path) }
                        go(Routes.audio(entry.path))
                    }
                    FileKind.TEXT -> go(Routes.text(entry.path))
                    FileKind.APK -> go(Routes.apk(entry.path))
                    FileKind.PDF -> go(Routes.pdf(entry.path))
                    FileKind.ARCHIVE -> if (ArchiveFormats.detect(entry.name) != null) {
                        go(Routes.archive(entry.path))
                    } else {
                        FileActions.openExternally(context, entry)
                    }
                    // Папка из поиска/избранного — открываем в обзоре файлов.
                    FileKind.FOLDER -> go(Routes.browser(entry.path))
                    else -> FileActions.openExternally(context, entry)
                }
            }

            override fun openSearch() {
                nav.navigate(Routes.SEARCH) { launchSingleTop = true }
            }

            override fun openTileSettings() {
                nav.navigate(Routes.SETTINGS_TILES) { launchSingleTop = true }
            }

            override fun openTabSettings() {
                nav.navigate(Routes.SETTINGS_TABS) { launchSingleTop = true }
            }

            override fun open(route: String) {
                nav.navigate(route) { launchSingleTop = true }
            }

            override fun back() {
                if (!nav.popBackStack()) context.findActivity()?.finish()
            }
        }
    }

    LaunchedEffect(incomingShared, incomingShareId) {
        if (incomingShared.isNotEmpty()) nav.navigate(Routes.section(SectionId.TRANSFER)) { launchSingleTop = true }
    }
    LaunchedEffect(incomingPath) {
        val path = incomingPath ?: return@LaunchedEffect
        onIncomingConsumed()
        navigator.openFile(FileEntry.from(File(path)))
    }

    // All device types use the same signed OTA channel; quiet foreground checks, no debug prompts.
    var pendingUpdate by remember { mutableStateOf<String?>(null) }
    var updateResume by remember { mutableStateOf(0) }
    var lastAttempt by remember { mutableStateOf(0L) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { updateResume++ }
    LaunchedEffect(updateResume,route) {
        if (BuildConfig.DEBUG || route != Routes.HOME) return@LaunchedEffect
        val prefs = context.getSharedPreferences("pfm-ota", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val hour = 60L * 60L * 1000L
        if (now - prefs.getLong("lastChecked", 0L) >= hour && now - lastAttempt >= 60_000L) {
            lastAttempt = now
            runCatching { OtaUpdater(context.applicationContext).latest() }.onSuccess { available ->
                prefs.edit().putLong("lastChecked", now).apply()
                if (available != null) pendingUpdate = available.version
            }
        }
    }
    if (route == Routes.HOME && pendingUpdate != null) {
        AlertDialog(
            onDismissRequest = { pendingUpdate = null },
            title = { Text("Обновление «Передача»") },
            text = { Text("Доступна новая версия: ${pendingUpdate}") },
            confirmButton = {
                TextButton(onClick = {
                    pendingUpdate = null
                    nav.navigate(Routes.UPDATES) { launchSingleTop = true }
                }) { Text("Обновить") }
            },
            dismissButton = {
                TextButton(onClick = { pendingUpdate = null }) { Text("Позже") }
            },
        )
    }
    CompositionLocalProvider(LocalNavigator provides navigator, LocalCreateDialog provides openCreateDialog) {
        io.personal.filemanager.ui.transfer.TransferApprovalDialog()
        FileOpsHost(bottomInset = if (showBar && !wide) 80.dp else 0.dp, extensions = rememberFavoritesExtension()) {
            Scaffold(
                modifier = Modifier.fillMaxSize().background(AppColors.Backdrop)
                    .semantics { testTagsAsResourceId = true },
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
                topBar = {
                    if (showBar && wide) HubNavigation(
                        visibleCurrentTab, top = true, onSelect = selectHub, tabs = hubTabs,
                        restoreStorageFocus = focusStorageAfterHide && currentTab == HubTab.STORAGE,
                        onStorageFocusRestored = { focusStorageAfterHide = false },
                    )
                },
                bottomBar = {
                    if (showBar && !wide) HubNavigation(visibleCurrentTab, top = false, onSelect = selectHub, tabs = hubTabs)
                },
            ) { inner ->
                Row(
                    Modifier.fillMaxSize().padding(inner).consumeWindowInsets(inner)
                        .hubRootSwipe(currentTab, tvUi, selectHub)
                ) {
                    NavHost(
                    navController = nav,
                    startDestination = Routes.HOME,
                    // Короткий cross-fade: переход остаётся быстрым, но не выглядит резким.
                    enterTransition = { fadeIn(animationSpec = tween(durationMillis = 120)) },
                    exitTransition = { fadeOut(animationSpec = tween(durationMillis = 80)) },
                    popEnterTransition = { fadeIn(animationSpec = tween(durationMillis = 120)) },
                    popExitTransition = { fadeOut(animationSpec = tween(durationMillis = 80)) },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                ) {
                    composable(Routes.HOME) { HubHome() }
                    composable(Routes.LOCAL_FILES) { HomeScreen() }
                    composable(Routes.CLOUD) { DriveScreen(incomingShared, onSharedConsumed) }
                    composable(Routes.HUB_SETTINGS) { HubSettings() }
                    composable(
                        Routes.SECTION,
                        arguments = listOf(
                            navArgument("id") { type = NavType.StringType },
                            navArgument("transferMode") {
                                type = NavType.StringType
                                nullable = true
                                defaultValue = null
                            },
                        ),
                    ) { entry ->
                        val id = entry.arguments?.getString("id")?.let(SectionId::fromKey) ?: SectionId.FILES
                        if (id == SectionId.TRANSFER) {
                            val mode = when (entry.arguments?.getString("transferMode")) {
                                "options" -> io.personal.filemanager.ui.transfer.TransferEntryMode.OPTIONS
                                "receive" -> io.personal.filemanager.ui.transfer.TransferEntryMode.RECEIVE
                                "send" -> io.personal.filemanager.ui.transfer.TransferEntryMode.SEND
                                else -> null
                            }
                            io.personal.filemanager.ui.transfer.TransferScreen(incomingShared, onSharedConsumed, mode, incomingShareId)
                        }
                        else SectionScreen(id, showBack = id != SectionId.LINKS || nav.previousBackStackEntry?.destination?.route != Routes.HOME)
                    }
                    composable(Routes.SEARCH) { SearchScreen() }
                    composable(
                        Routes.EDIT,
                        arguments = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" }),
                    ) { entry -> TextViewerScreen(entry.arguments?.getString("path").orEmpty(), autoEdit = true) }
                    composable(
                        Routes.IMAGE,
                        arguments = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" }),
                    ) { entry -> ResumedMediaDestination(entry.arguments?.getString("path").orEmpty()) }
                    composable(
                        Routes.TEXT,
                        arguments = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" }),
                    ) { entry -> TextViewerScreen(entry.arguments?.getString("path").orEmpty()) }
                    composable(
                        Routes.VIDEO,
                        arguments = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" }),
                    ) { entry -> ResumedMediaDestination(entry.arguments?.getString("path").orEmpty()) }
                    composable(
                        Routes.AUDIO,
                        arguments = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" }),
                    ) { entry -> AudioPlayerScreen(entry.arguments?.getString("path").orEmpty()) }
                    composable(Routes.SETTINGS) { AppSettingsScreen() }
                    composable(Routes.UPDATES) { UpdateScreen() }
                    composable(Routes.SETTINGS_TILES) { TileSettingsScreen() }
                    composable(Routes.SETTINGS_TABS) { TabSettingsScreen() }
                    composable(Routes.TRASH) { TrashScreen() }
                    composable(
                        Routes.ARCHIVE,
                        arguments = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" }),
                    ) { entry -> ArchiveScreen(entry.arguments?.getString("path").orEmpty()) }
                    composable(
                        Routes.NOTE,
                        arguments = listOf(navArgument("id") { type = NavType.LongType; defaultValue = 0L }),
                    ) { entry -> NoteEditorScreen(entry.arguments?.getLong("id") ?: 0L) }
                    composable(
                        Routes.BROWSER,
                        arguments = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" }),
                    ) { entry ->
                        val path = entry.arguments?.getString("path").orEmpty()
                        BrowserScreen(title = if (File(path).absoluteFile == container.transfer.receivedDirectory.absoluteFile) "Полученные файлы" else File(path).name.ifEmpty { path }, rootPath = path)
                    }
                    composable(Routes.BACKUP) { BackupScreen() }
                    composable(Routes.TRANSFER_HISTORY) { io.personal.filemanager.ui.transfer.TransferHistoryScreen() }
                    composable(Routes.ANALYZER) { AnalyzerScreen() }
                    composable(
                        Routes.ANALYZER_FOCUSED,
                        arguments = listOf(navArgument("focus") { type = NavType.StringType }),
                    ) { entry ->
                        AnalyzerScreen(initialFocus = entry.arguments?.getString("focus"))
                    }
                    composable(Routes.VAULT) { VaultScreen() }
                    composable(
                        Routes.PDF,
                        arguments = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" }),
                    ) { entry -> PdfViewerScreen(entry.arguments?.getString("path").orEmpty()) }
                    composable(
                        Routes.APK,
                        arguments = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" }),
                    ) { entry -> ApkScreen(entry.arguments?.getString("path").orEmpty()) }
                }
            }
            }
            if (showCreateDialog) {
                QuickCreateDialog(
                    initialFolder = container.storage.downloadsPath,
                    rootFolder = container.storage.rootPath,
                    downloadsFolder = container.storage.downloadsPath,
                    onDismiss = { showCreateDialog = false },
                    onCreate = { folder, isFolder, name ->
                        withContext(Dispatchers.IO) {
                            if (isFolder) container.fileSystem.createFolder(folder, name)
                            else container.fileSystem.prepareFile(folder, name)
                        }
                    },
                    onCreated = { created ->
                        if (created.isDirectory) container.operations.notify("Папка создана")
                        else container.operations.notify("Файл будет создан после сохранения текста")
                        if (!created.isDirectory) pendingEditPath = created.path
                    },
                )
            }
        }
    }
}

@Composable
private fun SectionScreen(id: SectionId, showBack: Boolean = true) {
    val storage = appContainer().storage
    when (id) {
        SectionId.TRANSFER -> io.personal.filemanager.ui.transfer.TransferScreen()
        SectionId.FILES -> BrowserScreen(title = "Внутренняя память", rootPath = storage.rootPath)
        SectionId.DOWNLOADS -> BrowserScreen(title = SectionId.DOWNLOADS.title, rootPath = storage.downloadsPath, viewKey = "DOWNLOADS")
        SectionId.RECENT -> MediaListScreen(id, MediaCategory.RECENT)
        SectionId.PHOTOS -> MediaListScreen(id, MediaCategory.PHOTOS)
        SectionId.VIDEOS -> MediaListScreen(id, MediaCategory.VIDEOS)
        SectionId.AUDIO -> MediaListScreen(id, MediaCategory.AUDIO)
        SectionId.DOCUMENTS -> MediaListScreen(id, MediaCategory.DOCUMENTS)
        SectionId.ARCHIVES -> MediaListScreen(id, MediaCategory.ARCHIVES)
        SectionId.APPS -> AppsScreen()
        SectionId.NOTES -> NotesScreen()
        SectionId.LINKS -> LinksScreen(showBack = showBack)
        SectionId.FAVORITES -> FavoritesScreen()
    }
}

/** Вкладка «Файлы» — главный экран «Передача»; остальные — разделы. Назад с вкладки ведёт на главную. */
/** Semantics-only lifecycle marker; retains existing viewer, sizing and transitions. */
@Composable
private fun ResumedMediaDestination(path: String) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().then(if (current == Lifecycle.State.RESUMED)
        Modifier.testTag("transfer.history.viewer.resumed") else Modifier)) {
        MediaViewerScreen(path)
    }
}

private fun selectTab(nav: NavHostController, id: SectionId) {
    if (id == SectionId.FILES) {
        if (nav.currentDestination?.route != Routes.HOME) nav.popBackStack(Routes.HOME, inclusive = false)
        return
    }
    if (nav.currentDestination?.route == Routes.SECTION &&
        nav.currentBackStackEntry?.arguments?.getString("id") == id.name) return
    nav.navigate(Routes.section(id)) {
        popUpTo(Routes.HOME)
        launchSingleTop = true
    }
}

/** Compact navigation with a hard-bounded row and Android system-bar spacing. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BottomTabBar(
    tabs: List<TabConfig>,
    current: SectionId?,
    onSelect: (SectionId) -> Unit = {},
    onCreateRecent: () -> Unit = {},
) {
    if (!isTelevisionUi()) {
        OriginalTouchBottomTabBar(tabs, current, onSelect, onCreateRecent)
        return
    }
    TvBottomTabBar(tabs.filterNot { SectionId.fromKey(it.id) == SectionId.LINKS }, current, onSelect, onCreateRecent)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OriginalTouchBottomTabBar(
    tabs: List<TabConfig>,
    current: SectionId?,
    onSelect: (SectionId) -> Unit = {},
    onCreateRecent: () -> Unit = {},
) {
    // Do not use weighted Columns as children of Material3 NavigationBar:
    // its internal measurement may allow them to occupy the entire Scaffold.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(AppColors.Surface)
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(thickness = 1.dp, color = AppColors.CardBorder.copy(alpha = 0.6f))
        Row(
            modifier = Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            tabs.forEach { tab ->
                val id = SectionId.fromKey(tab.id) ?: return@forEach
                val selected = id == current
                val color = if (selected) AccentColors.of(tab.color) else AppColors.TextSecondary
                var createMenu by remember(id) { mutableStateOf(false) }

                Box(modifier = Modifier.weight(1f).height(70.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("bottom-tab-${id.name}")
                            .clip(RoundedCornerShape(16.dp))
                            .combinedClickable(
                                onClick = { onSelect(id) },
                                onLongClick = if (id == SectionId.RECENT) {
                                    { createMenu = true }
                                } else null,
                                onLongClickLabel = if (id == SectionId.RECENT) "Создать файл или папку" else null,
                            )
                            .semantics { role = Role.Tab; this.selected = selected },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(58.dp)
                                .height(32.dp)
                                .clip(RoundedCornerShape(17.dp))
                                .background(if (selected) color.copy(alpha = 0.17f) else Color.Transparent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                IconCatalog.of(tab.icon),
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                                tint = color,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            id.title,
                            style = MaterialTheme.typography.labelSmall,
                            color = color,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (id == SectionId.RECENT) {
                        DropdownMenu(
                            expanded = createMenu,
                            onDismissRequest = { createMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Создать файл или папку") },
                                onClick = {
                                    createMenu = false
                                    onCreateRecent()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Remote-only navigation remains precisely as in the verified TV build. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvBottomTabBar(
    tabs: List<TabConfig>,
    current: SectionId?,
    onSelect: (SectionId) -> Unit,
    onCreateRecent: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(AppColors.Surface)
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(thickness = 1.dp, color = AppColors.CardBorder.copy(alpha = 0.6f))
        Row(
            modifier = Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            tabs.forEach { tab ->
                val id = SectionId.fromKey(tab.id) ?: return@forEach
                val selected = id == current
                val color = if (selected) AccentColors.of(tab.color) else AppColors.TextSecondary
                var createMenu by remember(id) { mutableStateOf(false) }
                var focused by remember(id) { mutableStateOf(false) }

                Box(modifier = Modifier.weight(1f).height(70.dp).padding(horizontal = 1.dp, vertical = 3.dp)) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("bottom-tab-${id.name}")
                            .onFocusChanged { focused = it.isFocused }
                            .clip(RoundedCornerShape(16.dp))
                            .tvFocusOutline(focused, RoundedCornerShape(16.dp), MaterialTheme.colorScheme.onSurface)
                            .combinedClickable(
                                interactionSource = remember(id) { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                                onClick = { onSelect(id) },
                                onLongClick = if (id == SectionId.RECENT) {
                                    { createMenu = true }
                                } else null,
                                onLongClickLabel = if (id == SectionId.RECENT) "Создать файл или папку" else null,
                            )
                            .semantics { role = Role.Tab; this.selected = selected },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(58.dp)
                                .height(32.dp)
                                .clip(RoundedCornerShape(17.dp))
                                .background(if (selected && !focused) color.copy(alpha = 0.17f) else Color.Transparent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                IconCatalog.of(tab.icon),
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                                tint = color,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            id.title,
                            style = MaterialTheme.typography.labelSmall,
                            color = color,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (id == SectionId.RECENT) {
                        DropdownMenu(
                            expanded = createMenu,
                            onDismissRequest = { createMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Создать файл или папку") },
                                onClick = {
                                    createMenu = false
                                    onCreateRecent()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Избранное в меню действий файла: отметка хранится в локальной базе (путь, без копии файла). */
@Composable
private fun rememberFavoritesExtension(): FileOpsExtensions {
    val container = appContainer()
    val paths by remember { container.personal.favorites.map { list -> list.map { it.path }.toSet() } }
        .collectAsStateWithLifecycle(initialValue = emptySet())
    return remember(paths) {
        object : FileOpsExtensions {
            override val supportsFavorites = true
            override fun isFavorite(path: String) = path in paths
            override fun toggleFavorite(entry: FileEntry) {
                container.appScope.launch {
                    val added = container.personal.toggleFavorite(entry.path, entry.name, entry.isDirectory)
                    container.operations.notify(if (added) "Добавлено в избранное" else "Убрано из избранного")
                }
            }
        }
    }
}
