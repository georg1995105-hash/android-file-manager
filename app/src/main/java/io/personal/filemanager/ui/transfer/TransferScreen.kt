package io.personal.filemanager.ui.transfer
import android.os.Build

import io.personal.filemanager.ui.components.tvRemoteFocus
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.personal.filemanager.data.transfer.LocalShareFiles
import kotlinx.coroutines.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.background
import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.ui.theme.NexusLayer
import io.personal.filemanager.ui.theme.nexusMaterial
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.filemanager.data.transfer.PAIRING_QR_LIFETIME_MS
import io.personal.filemanager.data.transfer.TransferService
import io.personal.filemanager.ui.*

enum class TransferEntryMode { RECEIVE, SEND }

@Composable
fun TransferScreen(
    incomingShared: List<Uri> = emptyList(),
    onSharedConsumed: () -> Unit = {},
    entryMode: TransferEntryMode? = null,
) {
    val manager = appContainer().transfer
    val state by manager.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = context.applicationContext
    val nav = LocalNavigator.current
    val isTv = isTelevisionUi()
    var localPicker by rememberSaveable { mutableStateOf(false) }
    var additional by rememberSaveable { mutableStateOf(false) }
    var qrOpen by rememberSaveable { mutableStateOf(false) }
    var scannerOpen by rememberSaveable { mutableStateOf(false) }
    var receiveRequested by rememberSaveable { mutableStateOf(false) }
    var entryHandled by rememberSaveable(entryMode?.name) { mutableStateOf(false) }
    var nativeQr by remember { mutableStateOf<TransferQrTarget.Native?>(null) }
    var shareChoice by remember(incomingShared) { mutableStateOf(incomingShared.isNotEmpty()) }
    val scope = rememberCoroutineScope()
    fun receive() {
        qrOpen = true
        val starting = receiveRequested && !manager.state.value.running
        receiveRequested = true
        if (manager.hasExplicitReceiver() || starting) return
        runCatching { app.startForegroundService(Intent(app, TransferService::class.java)) }.onFailure {
            receiveRequested = false
            qrOpen = false
            FileActions.toast(context, "Не удалось включить приём")
        }
    }
    fun stopReceive() {
        if (manager.state.value.receiving.isNotEmpty() || manager.peerSession.busy || manager.peerSession.preparingSelection) return
        qrOpen = false
        receiveRequested = false
        app.stopService(Intent(app, TransferService::class.java))
    }
    // A failed service start is retryable. Never infer activity from an old filename/path.
    LaunchedEffect(state.running, state.message) {
        if (!state.running && receiveRequested && state.message.startsWith("Не удалось запустить")) {
            qrOpen = false
            receiveRequested = false
            FileActions.toast(context, "Не удалось включить приём")
        }
    }
    LaunchedEffect(state.receiveNotice?.id) {
        val n = state.receiveNotice ?: return@LaunchedEffect
        FileActions.toast(context, n.text)
        manager.acknowledgeReceiveNotice(n.id)
    }
    fun openInbox() {
        scope.launch {
            try {
                val target = withContext(Dispatchers.IO) { manager.history.requireDestination() }
                // Navigation mutates the Android main-thread back stack.
                // Keep the storage validation off Main, even when a caller
                // supplies a different coroutine continuation interceptor.
                withContext(Dispatchers.Main.immediate) {
                    nav.open(Routes.browser(target.absolutePath))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    FileActions.toast(context, e.message ?: "Папка недоступна")
                }
            }
        }
    }
    val hasCamera = !isTv && context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)
    fun scanRecipient() {
        if (!hasCamera) return
        additional = false
        scannerOpen = true
    }
    if (hasCamera && scannerOpen) TransferQrScannerDialog(
        onDecoded = { raw ->
            // Ignore a late camera result after an explicit Back/Close.
            if (scannerOpen) {
                scannerOpen = false
                when (val target = parseTransferQr(raw)) {
                    is TransferQrTarget.Native -> nativeQr = target
                    is TransferQrTarget.Browser -> runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target.address)))
                    }.onFailure { FileActions.toast(context, "Не удалось открыть страницу получателя") }
                    null -> FileActions.toast(context, "QR передачи не распознан")
                }
            }
        },
        onDismiss = { scannerOpen = false },
    )
    val compact = !isTv && LocalConfiguration.current.smallestScreenWidthDp < 600
    var pickReceiveFolder by rememberSaveable { mutableStateOf(false) }
    val receiveStatus: @Composable () -> Unit = {
        val receiving = state.receiving
        if (receiving.isNotEmpty()) {
            val current = receiving.first()
            TransferMaterialBlock(tag = "transfer.receive.active", layer = NexusLayer.Instrument) {
                val sender = if (current.peer.isBlank()) "Приём файла" else "Приём от ${current.peer}"
                Text(if (receiving.size == 1) sender else "$sender · активных: ${receiving.size}",
                    style = MaterialTheme.typography.labelLarge, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(current.name.substringAfterLast('/'), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                val count = current.bytes
                val size = current.total
                if (size > 0) {
                    LinearProgressIndicator(progress = { (count.toFloat() / size).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                }
                TextButton(onClick = { manager.cancel(current.id) }, modifier = Modifier.tvRemoteFocus()) { Text("Отменить приём") }
            }
        } else if (state.running && receiveRequested) {
            TransferMaterialBlock(tag = "transfer.receive", layer = NexusLayer.Instrument) {
                Text("Готов к приёму", style = MaterialTheme.typography.titleMedium)
                Text("Ожидание файлов", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { qrOpen = true }, modifier = Modifier.tvRemoteFocus()) { Text("Показать QR-код") }
                    TextButton(onClick = ::stopReceive, modifier = Modifier.tvRemoteFocus()) { Text("Остановить") }
                }
            }
        }
    }
    Column(
        Modifier.fillMaxSize().statusBarsPadding().testTag("transfer.screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (isTv) {
            // Fixed header never scrolls behind the TV dock. A real listener
            // status is separate from the verified remote-device count.
            Row(Modifier.widthIn(max = 1020.dp).fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp)
                .heightIn(min = 52.dp).testTag("transfer.tv.header"),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Передача", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall)
                val ready = state.running && state.addresses.isNotEmpty()
                val unavailable = state.running && state.addresses.isEmpty() && state.browserAddresses.isEmpty() ||
                    !state.running && state.message.startsWith("Не удалось запустить")
                val status = when {
                    ready -> "Приём доступен"
                    unavailable -> "Не в сети"
                    state.running && state.browserAddresses.isNotEmpty() -> "Приём по QR"
                    receiveRequested -> "Подключение…"
                    else -> "Ожидание подключения"
                }
                val statusTint = when {
                    ready -> Color(0xFF80D6A4)
                    unavailable -> Color(0xFFF19A98)
                    else -> AppColors.TextSecondary
                }
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("transfer.own.availability")) {
                    Box(Modifier.size(8.dp).background(statusTint, CircleShape))
                    Text(status, style = MaterialTheme.typography.labelLarge, color = statusTint,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(10.dp))
                // No M3 focused fill or rectangular outline around the round
                // control. Padding gives a full closed focus stroke.
                Box(Modifier.padding(2.dp).size(48.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
                    .tvRemoteFocus(CircleShape).testTag("transfer.more")
                    .clickable(role = Role.Button) { additional = true },
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Дополнительно",
                        tint = AppColors.TextPrimary)
                }
            }
        }
        Column(Modifier.widthIn(max = 1020.dp).fillMaxWidth()
            .then(if (isTv) Modifier.weight(1f) else Modifier)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (compact) 14.dp else 20.dp, vertical = if (isTv) 8.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!isTv) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Передача", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = { additional = true }, modifier = Modifier.tvRemoteFocus()
                    .testTag("transfer.more")) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Дополнительно")
                }
            }
            TransferPeerPanel(
                manager = manager, additionalOpen = additional, wideLayout = !compact,
                onAdditionalClose = { additional = false }, nativeQr = nativeQr,
                onNativeQrConsumed = { nativeQr = null }, scan = if (hasCamera) ::scanRecipient else null,
                actions = { canChoose, submit ->
                    val capture: (List<Uri>, Boolean) -> Unit = { uris, fromPicker ->
                        if (uris.size > 100) FileActions.toast(context, "Выберите до 100 файлов")
                        else if (uris.isNotEmpty()) submit { LocalShareFiles.stage(app, uris, fromPicker) }
                    }
                    var sourceOpen by rememberSaveable { mutableStateOf(false) }
                    var resultArmed by rememberSaveable { mutableStateOf(false) }
                    var resultPin by rememberSaveable { mutableStateOf<String?>(null) }
                    fun currentPin() = manager.peerSession.client?.takeIf { it.token.isNotEmpty() }?.pin
                    fun arm() {
                        resultPin = currentPin()
                        resultArmed = true
                    }
                    fun captured(uris: List<Uri>, fromPicker: Boolean) {
                        val sameReceiver = resultArmed && resultPin == currentPin()
                        resultArmed = false
                        resultPin = null
                        if (!sameReceiver || !canChoose) {
                            if (uris.isNotEmpty()) FileActions.toast(context, "Получатель изменился. Выберите файлы заново.")
                            return
                        }
                        if (uris.isNotEmpty()) capture(uris, fromPicker)
                    }
                    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
                        captured(it, true)
                    }
                    val provider = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                        if (result.resultCode == android.app.Activity.RESULT_OK) {
                            runCatching { selectedTransferUris(result.data) }
                                .onSuccess { captured(it, false) }
                                .onFailure {
                                    resultArmed = false; resultPin = null
                                    FileActions.toast(context, "Выберите до 100 доступных файлов")
                                }
                        } else { resultArmed = false; resultPin = null }
                    }
                    fun chooseFiles() {
                        if (!canChoose) return
                        if (isTv) localPicker = true else sourceOpen = true
                    }
                    fun chooseProvider(source: TransferSource?) {
                        if (!canChoose) return
                        arm()
                        try {
                            if (source == null) picker.launch(arrayOf("*/*"))
                            else provider.launch(Intent.createChooser(transferSourceIntent(source),
                                if (source == TransferSource.GALLERY) "Галерея" else "Выберите файловый менеджер"))
                            localPicker = false
                            sourceOpen = false
                        } catch (_: android.content.ActivityNotFoundException) {
                            resultArmed = false; resultPin = null
                            FileActions.toast(context, "Источник недоступен. Выберите другой.")
                        } catch (_: SecurityException) {
                            resultArmed = false; resultPin = null
                            FileActions.toast(context, "Не удалось открыть источник файлов")
                        }
                    }
                    if (sourceOpen) AlertDialog(
                        onDismissRequest = { sourceOpen = false },
                        title = { Text("Отправить из") },
                        text = {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = { chooseProvider(TransferSource.GALLERY) },
                                    modifier = Modifier.fillMaxWidth().testTag("transfer-source-gallery")) { Text("Галерея") }
                                FilledTonalButton(onClick = { chooseProvider(TransferSource.FILES) },
                                    modifier = Modifier.fillMaxWidth().testTag("transfer-source-files")) { Text("Файловый менеджер") }
                                TextButton(onClick = { sourceOpen = false; localPicker = true },
                                    modifier = Modifier.fillMaxWidth().testTag("transfer-source-local")) { Text("Мои файлы") }
                            }
                        },
                        confirmButton = { TextButton(onClick = { sourceOpen = false }) { Text("Отмена") } },
                    )
                    if (localPicker) TransferFilesDialog(history = manager.history,
                        choose = { files -> localPicker = false; if (files.isNotEmpty() && canChoose) submit { files } },
                        close = { localPicker = false }, openProvider = { chooseProvider(null) })
                    LaunchedEffect(entryMode, canChoose) {
                        if (!entryHandled && entryMode != null) {
                            if (entryMode == TransferEntryMode.RECEIVE) {
                                entryHandled = true
                                receive()
                            } else if (canChoose && incomingShared.isEmpty()) {
                                entryHandled = true
                                chooseFiles()
                            }
                        }
                    }
                    TransferActionPair(receive = ::receive, send = ::chooseFiles, canSend = canChoose,
                        canReceive = !manager.peerSession.busy && !manager.peerSession.preparingSelection, largeDevice = !compact)
                    if (shareChoice && incomingShared.isNotEmpty()) AlertDialog(
                        onDismissRequest = { shareChoice = false; onSharedConsumed() },
                        title = { Text("Как отправить файлы?") },
                        text = { Text("Файлов: ${incomingShared.size}") },
                        confirmButton = { TextButton(enabled = canChoose, onClick = {
                            entryHandled = true; shareChoice = false; capture(incomingShared.toList(), false); onSharedConsumed()
                        }) { Text("По Wi-Fi") } },
                        dismissButton = { Row {
                            if (io.personal.filemanager.BuildConfig.PFM_DRIVE_ENABLED) TextButton(onClick = {
                                shareChoice = false; nav.open(Routes.CLOUD)
                            }) { Text("Google Диск") }
                            TextButton(onClick = { shareChoice = false; onSharedConsumed() }) { Text("Отмена") }
                        } },
                    )
                },
                idleOperation = receiveStatus,
                shortcuts = {
                    if (compact) {
                        TransferStoragePanel(manager.history, tileLayout = true,
                            onCloud = if (io.personal.filemanager.BuildConfig.PFM_DRIVE_ENABLED) {
                                { nav.open(Routes.CLOUD); Unit }
                            } else null, showFolder = true)
                    } else {
                        val driveEnabled = io.personal.filemanager.BuildConfig.PFM_DRIVE_ENABLED
                        TransferWideActionCard(label = "Google Диск", tag = "transfer.wide.drive",
                            enabled = driveEnabled, supporting = if (driveEnabled) null else "Недоступен",
                            onClick = { nav.open(Routes.CLOUD) },
                            icon = { modifier, tint -> Icon(Icons.Outlined.Cloud, null, modifier, tint = tint) })
                    }
                },
                recentReceived = { if (!compact) TransferReceivedPreview(manager.history, onOpenAll = ::openInbox) },
                extraContent = {
                    if (compact) TextButton(onClick = { additional = false; openInbox() }, modifier = Modifier.tvRemoteFocus()) {
                        Text("Полученные файлы")
                    }
                    else TransferMenuAction("Папка приёма", isTv,
                        onClick = { additional = false; pickReceiveFolder = true })
                    if (state.receiving.size > 1) state.receiving.forEach { a ->
                        TransferMenuAction("Отменить приём: ${a.name}", isTv, onClick = { manager.cancel(a.id) })
                    }
                    if (state.message.isNotBlank()) Text(state.message,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // On television the QR is the receiver address. Keep the
                    // explicit manual connection fallback in the peer menu,
                    // not a list of raw local interfaces and copy buttons.
                    if (!isTv) TransferAddressDetails(state.addresses, state.browserAddresses)
                    TrustedDevicesPanel(manager)
                    if (!isTv) TransferSecurityContent(state.fingerprint)
                },
            )
        }
    }
    if (pickReceiveFolder) FolderDialog(manager.history) { pickReceiveFolder = false }
    if (qrOpen) AlertDialog(
        onDismissRequest = { qrOpen = false }, title = { Text("Приём файлов") },
        text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (state.running && state.browserAddresses.isNotEmpty()) {
                val pairingCode by manager.access.displayedPairingCode.collectAsStateWithLifecycle()
                if (state.addresses.isNotEmpty()) {
                    LifecycleResumeEffect(manager) {
                        val rotation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            while (isActive) {
                                manager.access.showPairingQr()
                                delay(PAIRING_QR_LIFETIME_MS)
                            }
                        }
                        onPauseOrDispose {
                            rotation.cancel()
                            manager.access.hidePairingQr()
                        }
                    }
                }
                val qrPayload = remember(state.browserAddresses, state.addresses, state.fingerprint, pairingCode) {
                    transferQrPayload(state.browserAddresses.firstOrNull(), state.addresses, state.fingerprint, Build.MODEL, pairingCode)
                }
                if (state.addresses.isEmpty() || pairingCode != null) TransferQr(qrPayload, isTv, compact)
                else Text("Готовим QR…")
            } else if (state.running && !manager.hasExplicitReceiver()) Text("Включаем приём…")
            else if (state.running) TransferQr(null, isTv, compact)
            else Text("Включаем приём…")
        } },
        confirmButton = {
            TransferMenuAction("Готово", isTv, onClick = { qrOpen = false }, fullWidth = false)
        },
        dismissButton = {
            TransferMenuAction("Остановить приём", isTv, onClick = ::stopReceive, fullWidth = false,
                enabled = state.running && state.receiving.isEmpty() && !manager.peerSession.busy)
        },
    )
}

@Composable
private fun TransferActionPair(receive: () -> Unit, send: () -> Unit, canSend: Boolean, canReceive: Boolean, largeDevice: Boolean = false) {
    if (largeDevice) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TransferWideActionCard("Принять", receive, modifier = Modifier.weight(1f),
                enabled = canReceive, tag = "transfer.mode.receive",
                icon = { modifier, tint -> TransferModeIcon(false, tint, modifier) })
            TransferWideActionCard("Отправить", send, modifier = Modifier.weight(1f),
                enabled = canSend, tag = "transfer.mode.send",
                icon = { modifier, tint -> TransferModeIcon(true, tint, modifier) })
        }
        return
    }
    val shape = RoundedCornerShape(20.dp)
    val button: @Composable (Boolean, Modifier) -> Unit = { outgoing, m ->
        val color = if (outgoing) AppColors.Background else AppColors.TextPrimary
        val enabled = if (outgoing) canSend else canReceive
        Column(
            m.nexusMaterial(shape, if (outgoing) NexusLayer.Ice else NexusLayer.Tile)
                .tvRemoteFocus(shape).testTag(if (outgoing) "transfer.mode.send" else "transfer.mode.receive")
                .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button,
                    onClick = if (outgoing) send else receive)
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            TransferModeIcon(outgoing, color.copy(alpha = if (enabled) 1f else .50f),
                Modifier.size(29.dp))
            Text(if (outgoing) "Отправить" else "Принять", color = color.copy(alpha = if (enabled) 1f else .55f),
                style = MaterialTheme.typography.titleMedium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 228.dp) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            button(false, Modifier.weight(1f).fillMaxHeight()); button(true, Modifier.weight(1f).fillMaxHeight())
        } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            button(false, Modifier.fillMaxWidth()); button(true, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun TransferModeIcon(outgoing: Boolean, color: Color, modifier: Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width; val h = size.height
        val ink = color
        val tip = if (outgoing) .1f else .68f
        val shoulder = if (outgoing) .31f else .47f
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(ink,
            androidx.compose.ui.geometry.Offset(w*x1,h*y1),
            androidx.compose.ui.geometry.Offset(w*x2,h*y2), w*.052f,
            cap = androidx.compose.ui.graphics.StrokeCap.Round)
        line(.5f,if(outgoing) .70f else .1f,.5f,tip)
        line(.30f,shoulder,.5f,tip); line(.5f,tip,.70f,shoulder)
        line(.12f,.78f,.12f,.94f); line(.12f,.94f,.88f,.94f); line(.88f,.94f,.88f,.78f)
    }
}

@Composable
internal fun TransferWideActionCard(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tag: String? = null,
    supporting: String? = null,
    icon: @Composable (Modifier, Color) -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val color = AppColors.Background.copy(alpha = if (enabled) 1f else .55f)
    Row(modifier.fillMaxWidth().height(80.dp)
        .nexusMaterial(shape, NexusLayer.Ice).tvRemoteFocus(shape)
        .then(if (tag == null) Modifier else Modifier.testTag(tag))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        icon(Modifier.size(28.dp), color)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = color, style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (supporting != null) Text(supporting, color = color.copy(alpha = color.alpha * .82f),
                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun TransferMenuAction(
    label: String,
    isTv: Boolean,
    onClick: () -> Unit,
    fullWidth: Boolean = true,
    enabled: Boolean = true,
) {
    if (!isTv) {
        TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.tvRemoteFocus()) { Text(label) }
    } else {
        val shape = RoundedCornerShape(12.dp)
        Box(Modifier.then(if (fullWidth) Modifier.fillMaxWidth() else Modifier)
            .heightIn(min = 48.dp).tvRemoteFocus(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart) {
            Text(label, style = MaterialTheme.typography.bodyLarge,
                color = AppColors.TextPrimary.copy(alpha = if (enabled) 1f else .50f),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun TransferMaterialBlock(
    tag: String? = null,
    layer: NexusLayer = NexusLayer.Tile,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier.fillMaxWidth()
            .then(if (tag == null) Modifier else Modifier.testTag(tag))
            .nexusMaterial(shape, layer)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
        content = content,
    )
}

@Composable
private fun TransferAddressDetails(appAddresses: List<String>, browserAddresses: List<String>) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
    val groups = listOf("Адрес для браузера" to browserAddresses, "Адрес для приложения" to appAddresses)
    for ((title, addresses) in groups) {
        if (addresses.isEmpty()) continue
        Text(title, style = MaterialTheme.typography.titleSmall)
        for (address in addresses.distinct()) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SelectionContainer { Text(address, style = MaterialTheme.typography.bodySmall) }
                TextButton(enabled = clipboard != null, modifier = Modifier.tvRemoteFocus(), onClick = {
                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText(title, address))
                }) { Text("Копировать") }
            }
        }
    }
}

@Composable
private fun TransferSecurityContent(fingerprint: String) {
    Text(
        "Передача идёт внутри локальной сети. Подтверждайте только знакомые устройства. " +
            "Между приложениями трафик шифруется. Страница по QR использует HTTP без шифрования. " +
            "Открывайте её только в доверенной сети. Отпечаток сертификата (SHA-256):",
        style = MaterialTheme.typography.bodySmall,
    )
    SelectionContainer { Text(fingerprint, style = MaterialTheme.typography.bodySmall) }
}
 
@Composable
private fun TransferQr(
    address: String?,
    isTv: Boolean,
    compact: Boolean = false,
    wideTablet: Boolean = false,
    actions: (@Composable () -> Unit)? = null,
) {
    if (address == null) {
        Text("Нет локального адреса. Подключитесь к Wi-Fi или Ethernet и перезапустите передачу.")
        actions?.invoke()
        return
    }

    // The address and image always refer to the same live receiver. Do not retain the old
    // QR for even a frame after the interface or port changes.
    key(address) {
        val bitmap by produceState<Result<androidx.compose.ui.graphics.ImageBitmap>?>(null, address) {
            value = withContext(Dispatchers.Default) {
                runCatching {
                    val side = 512
                    val matrix = com.google.zxing.MultiFormatWriter()
                        .encode(address, com.google.zxing.BarcodeFormat.QR_CODE, side, side)
                    val pixels = IntArray(side * side) { i ->
                        if (matrix[i % side, i / side]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                    }
                    android.graphics.Bitmap.createBitmap(pixels, side, side, android.graphics.Bitmap.Config.ARGB_8888)
                        .asImageBitmap()
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Wide touch tablets fit the live QR, address and the actual receive
            // controls side-by-side. Keep the existing centered phone/TV instrument.
            val horizontal = wideTablet && maxWidth >= 260.dp
            val qrLimit = when {
                horizontal -> 220.dp
                isTv -> 300.dp
                compact -> 212.dp
                else -> 240.dp
            }
            val ratio = if (horizontal) 0.40f else 0.94f
            val qrSize = minOf(qrLimit, (maxWidth * ratio).coerceAtLeast(108.dp), maxWidth)
            val code: @Composable () -> Unit = {
                Box(Modifier.size(qrSize), contentAlignment = Alignment.Center) {
                    val image = bitmap?.getOrNull()
                    if (image != null) {
                        androidx.compose.foundation.Image(
                            painter = BitmapPainter(image, filterQuality = FilterQuality.None),
                            contentDescription = "QR подключения",
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(7.dp)),
                            contentScale = ContentScale.Fit,
                        )
                    } else if (bitmap == null) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                }
            }
            val caption: @Composable () -> Unit = {
                Text(if ("#pfm2=" in address) "Сканируйте QR в приложении, чтобы запомнить устройство"
                    else "Сканируйте QR в той же сети", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            val qrFailure: @Composable () -> Unit = {
                if (bitmap?.isFailure == true) {
                    Text("QR-код недоступен. Адрес — в «Дополнительно».",
                        modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (horizontal) {
                Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    code()
                    Column(
                        Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        caption()
                        qrFailure()
                        actions?.invoke()
                    }
                }
            } else {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    code()
                    caption()
                    qrFailure()
                    actions?.invoke()
                }
            }
        }
    }
}
