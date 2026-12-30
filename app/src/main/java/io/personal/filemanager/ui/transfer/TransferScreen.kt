package io.personal.filemanager.ui.transfer
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.filled.MoreVert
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
import io.personal.filemanager.data.transfer.TransferManager
import io.personal.filemanager.data.transfer.TransferService
import io.personal.filemanager.ui.*

enum class TransferEntryMode { RECEIVE, SEND, OPTIONS }

@Composable
fun TransferScreen(
    incomingShared: List<Uri> = emptyList(),
    onSharedConsumed: () -> Unit = {},
    entryMode: TransferEntryMode? = null,
    incomingShareId: Long = 0L,
) {
    val manager = appContainer().transfer
    val state by manager.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = context.applicationContext
    val nav = LocalNavigator.current
    val isTv = isTelevisionUi()
    var localPicker by rememberSaveable { mutableStateOf(false) }
    var additional by rememberSaveable(entryMode?.name) { mutableStateOf(entryMode == TransferEntryMode.OPTIONS) }
    var scannerOpen by rememberSaveable { mutableStateOf(false) }
    var myQr by rememberSaveable { mutableStateOf(false) }
    var browserOffer by remember { mutableStateOf<String?>(null) }
    var entryHandled by rememberSaveable(entryMode?.name) { mutableStateOf(false) }
    var nativeQr by remember { mutableStateOf<TransferQrTarget.Native?>(null) }
    val scope = rememberCoroutineScope()
    fun startListener() {
        if (manager.hasExplicitReceiver()) return
        runCatching { app.startForegroundService(Intent(app, TransferService::class.java)) }.onFailure {
            FileActions.toast(context, "Не удалось включить передачу")
        }
    }
    LifecycleResumeEffect(manager) {
        startListener()
        onPauseOrDispose { }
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
                    is TransferQrTarget.Browser -> browserOffer = target.address
                    null -> FileActions.toast(context, "QR передачи не распознан")
                }
            }
        },
        onDismiss = { scannerOpen = false },
    )
    browserOffer?.let { address ->
        AlertDialog(onDismissRequest = { browserOffer = null },
            title = { Text("Это ссылка для браузера") },
            text = { Text("Она не запомнит устройство. Для постоянной пары отсканируйте QR-код из приложения «Файлы».") },
            confirmButton = { TextButton(onClick = {
                browserOffer = null
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address))) }
                    .onFailure { FileActions.toast(context, "Не удалось открыть страницу получателя") }
            }) { Text("Открыть в браузере") } },
            dismissButton = { TextButton(onClick = { browserOffer = null }) { Text("Отмена") } })
    }
    val compact = !isTv && LocalConfiguration.current.smallestScreenWidthDp < 600
    val tvFooterHeight = minOf(240.dp, LocalConfiguration.current.screenHeightDp.dp * .355f)
    val window = LocalConfiguration.current
    val stackTablet = !isTv && !compact && (window.screenWidthDp < 840 || window.screenWidthDp <= window.screenHeightDp)
    var requestPhonePicker by remember { mutableStateOf(false) }
    var allowPhonePicker by remember { mutableStateOf(false) }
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
        }
    }
    Column(
        Modifier.fillMaxSize().statusBarsPadding().testTag("transfer.screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val tablet = !isTv && !compact
        val bodyWidth = if (tablet) window.screenWidthDp.dp.coerceAtMost(1920.dp) else 1020.dp
        if (!isTv) Row(Modifier.widthIn(max = bodyWidth).fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 2.dp)
            .testTag("transfer.phone.header"), horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically) {
            ReferenceLocalStatus(state.running && state.addresses.isNotEmpty())
            if (tablet) {
                Spacer(Modifier.width(10.dp))
                TransferMatteAction("Дополнительно", Icons.Filled.MoreVert, Modifier.width(48.dp),
                    "transfer.more", onlyIcon = true) { additional = true }
            }
        }
        Row(Modifier.widthIn(max = bodyWidth).fillMaxWidth().weight(1f)
            .then(if (tablet) Modifier.padding(horizontal = 16.dp, vertical = 6.dp) else Modifier)
            .then(if (isTv) Modifier.testTag("transfer.tv.connections").padding(horizontal = 22.dp, vertical = 8.dp) else Modifier),
            horizontalArrangement = Arrangement.spacedBy(if (isTv || tablet && !stackTablet) 12.dp else 0.dp)) {
        Column(Modifier.weight(if (isTv) .45f else if (tablet && !stackTablet) .365f else 1f)
            .then(if (isTv) Modifier.fillMaxHeight().transferTvPanelSurface().testTag("transfer.tv.devices.panel") else Modifier)
            .then(if (tablet && !stackTablet) Modifier.fillMaxHeight().transferPlate().testTag("transfer.tablet.left") else Modifier)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (isTv) 14.dp else if (compact) 16.dp else if (tablet) 0.dp else 20.dp,
                vertical = if (isTv) 12.dp else if (compact) 8.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(if (isTv) 10.dp else 12.dp)) {
            Column(Modifier.fillMaxWidth()
                .then(if (tablet && stackTablet) Modifier.transferPlate().testTag("transfer.tablet.left") else Modifier)
                .then(if (tablet) Modifier.padding(14.dp) else Modifier),
                verticalArrangement = Arrangement.spacedBy(if (isTv) 10.dp else 12.dp)) {
            if (tablet) {
                TransferMatteAction("Отправить файлы", Icons.Outlined.SwapHoriz,
                    Modifier.fillMaxWidth(), "transfer.send.files", allowPhonePicker, primary = true) { requestPhonePicker = true }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TransferMatteAction("Сканировать", Icons.Outlined.QrCodeScanner, Modifier.weight(1f),
                        "transfer.add.device", available = hasCamera, onClick = ::scanRecipient)
                    TransferMatteAction("Мой QR", Icons.Outlined.QrCode2, Modifier.weight(1f),
                        "transfer.my.qr") { myQr = true }
                }
                Spacer(Modifier.height(1.dp))
            }
            receiveStatus()
            TransferPeerPanel(
                manager = manager, additionalOpen = additional, wideLayout = !compact,
                externalUris = incomingShared, externalId = incomingShareId, onExternalConsumed = onSharedConsumed,
                onAdditionalClose = { additional = false },
                onAdditionalDismiss = {
                    additional = false
                    if (entryMode == TransferEntryMode.OPTIONS) nav.back()
                },
                additionalTitle = if (entryMode == TransferEntryMode.OPTIONS) "Параметры передачи" else "Дополнительно",
                nativeQr = nativeQr,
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
                    if (!isTv) {
                        val available = canChoose && incomingShared.isEmpty() && !(state.shared > 0 && manager.peerSession.hasSendConsent(manager.selectedFiles()))
                        SideEffect { allowPhonePicker = available }
                        LaunchedEffect(requestPhonePicker) {
                            if (requestPhonePicker) {
                                requestPhonePicker = false
                                if (available) chooseFiles()
                            }
                        }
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
                            if (entryMode != TransferEntryMode.SEND) {
                                entryHandled = true
                            } else if (canChoose && incomingShared.isEmpty()) {
                                entryHandled = true
                                chooseFiles()
                            }
                        }
                    }
                    if (incomingShared.isNotEmpty()) {
                        Column(Modifier.fillMaxWidth().testTag("transfer.external-targets")) {
                            Text("Выберите устройство · файлов: ${incomingShared.size}",
                                style = MaterialTheme.typography.titleMedium)
                            Row {
                                if (io.personal.filemanager.BuildConfig.PFM_DRIVE_ENABLED)
                                    TextButton(enabled = canChoose, onClick = { nav.open(Routes.CLOUD) }) { Text("Google Диск") }
                                TextButton(enabled = canChoose, onClick = onSharedConsumed) { Text("Отмена") }
                            }
                        }
                    }
                },
                idleOperation = {},
                extraContent = {
                    TransferMenuAction("Папка приёма", isTv,
                        onClick = { additional = false; pickReceiveFolder = true })
                    TransferMenuAction("Открыть папку приёма", isTv, onClick = { additional = false; openInbox() })
                    if (io.personal.filemanager.BuildConfig.PFM_DRIVE_ENABLED) {
                        TransferMenuAction("Google Диск", isTv, onClick = { additional = false; nav.open(Routes.CLOUD) })
                    }
                    if (!manager.peerSession.busy && state.receiving.isEmpty() && manager.hasExplicitReceiver()) {
                        TransferMenuAction("Остановить передачу", isTv, onClick = {
                            additional = false
                            app.stopService(Intent(app, TransferService::class.java))
                        })
                    }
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
            if (stackTablet) Column(Modifier.fillMaxWidth().transferPlate().testTag("transfer.tablet.right").padding(14.dp)) {
                TransferReceivedPreview(manager.history, onOpenAll = ::openInbox)
            }
            // Phone is for sending/receiving, not duplicating the file browser.
        }
        if (isTv) Column(Modifier.weight(.55f).fillMaxHeight().transferTvPanelSurface()
            .testTag("transfer.tv.qr.panel").padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            TransferPairingPanel(manager, state, true, ::startListener) {
                TransferTvAvailability(state, onMore = { additional = true })
            }
        } else if (!compact && !stackTablet) {
            Column(Modifier.weight(.635f).fillMaxHeight().transferPlate().testTag("transfer.tablet.right")
                .verticalScroll(rememberScrollState()).padding(14.dp)) {
                TransferReceivedPreview(manager.history, onOpenAll = ::openInbox)
            }
        }
        }
        if (isTv) {
            // Fixed-height, full-width history rail: receipt count never moves or resizes the QR.
            Column(Modifier.widthIn(max = 1020.dp).fillMaxWidth().height(tvFooterHeight)
                .padding(start = 22.dp, end = 22.dp, bottom = 8.dp)
                .testTag("transfer.tv.received")) {
                TransferReceivedPreview(manager.history, onOpenAll = ::openInbox)
            }
        }
        if (compact) TransferPhoneActionDock(
            canScan = hasCamera, canSend = allowPhonePicker,
            scan = ::scanRecipient, myQr = { myQr = true }, send = { requestPhonePicker = true },
        )
    }
    if (!isTv && myQr) AlertDialog(
        onDismissRequest = { myQr = false },
        title = { Text("Мой QR-код") },
        text = { TransferPairingPanel(manager, state, false, ::startListener) },
        confirmButton = { TextButton(onClick = { myQr = false }) { Text("Закрыть") } },
    )
    if (pickReceiveFolder) FolderDialog(manager.history) { pickReceiveFolder = false }
}

/** TV-only matte panels match the approved layout; no additional wrapping of the handheld screen. */
@Composable
private fun Modifier.transferTvPanelSurface(): Modifier {
    val shape = RoundedCornerShape(14.dp)
    return this.background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = .72f), shape)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .60f), shape)
        .clip(shape)
}

/** The receiver's actual availability, now inside the QR panel rather than consuming a separate strip. */
@Composable
private fun TransferTvAvailability(state: TransferManager.State, onMore: () -> Unit) {
    val ready = state.running && state.addresses.isNotEmpty()
    val unavailable = state.running && state.addresses.isEmpty() && state.browserAddresses.isEmpty() ||
        !state.running && state.message.startsWith("Не удалось запустить")
    val status = when {
        ready -> "В сети"
        unavailable -> "Не в сети"
        state.running && state.browserAddresses.isNotEmpty() -> "Приём по QR"
        else -> "Ожидание подключения"
    }
    val tint = when {
        ready -> Color(0xFF80D6A4)
        unavailable -> Color(0xFFF19A98)
        else -> AppColors.TextSecondary
    }
    Row(Modifier.fillMaxWidth().testTag("transfer.tv.header"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.weight(1f).testTag("transfer.own.availability"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(8.dp).background(tint, CircleShape))
            Text(status, style = MaterialTheme.typography.labelLarge, color = tint,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(38.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
            .tvRemoteFocus(CircleShape).clip(CircleShape).testTag("transfer.more")
            .clickable(role = Role.Button, onClick = onMore),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Дополнительно", tint = AppColors.TextPrimary)
        }
    }
}

@Composable
private fun TransferPairingPanel(
    manager: TransferManager,
    state: TransferManager.State,
    isTv: Boolean,
    retry: () -> Unit,
    tvControls: (@Composable () -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val pairingCode by manager.access.displayedPairingCode.collectAsStateWithLifecycle()
    if (state.addresses.isNotEmpty() && state.browserAddresses.isNotEmpty()) {
        LifecycleResumeEffect(manager, state.addresses.firstOrNull(), state.browserAddresses.firstOrNull(), state.fingerprint) {
            manager.access.showPairingQr()
            val rotation = scope.launch {
                while (isActive) {
                    delay(PAIRING_QR_LIFETIME_MS - 4_000L)
                    manager.access.rotatePairingQr()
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
    Column(
        Modifier.fillMaxWidth().testTag("transfer.pairing"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (isTv && !(qrPayload != null && (state.addresses.isEmpty() || pairingCode != null))) {
            tvControls?.invoke()
        }
        when {
            qrPayload != null && (state.addresses.isEmpty() || pairingCode != null) ->
                key(state.browserAddresses.firstOrNull(), state.addresses.firstOrNull(), state.fingerprint) {
                    TransferQr(qrPayload, isTv, tvControls)
                }
            state.message.startsWith("Не удалось запустить") || state.message == "Передача выключена" ->
                TextButton(onClick = retry, modifier = Modifier.tvRemoteFocus()) { Text("Показать QR") }
            state.running && state.browserAddresses.isEmpty() && manager.hasExplicitReceiver() ->
                Text("Подключитесь к Wi-Fi или Ethernet")
            else -> CircularProgressIndicator(modifier = Modifier.size(28.dp))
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
private fun TransferQr(address: String, isTv: Boolean, tvControls: (@Composable () -> Unit)? = null) {
    // The parent keys the receiver's actual endpoints and certificate. Keep the last complete
    // image only during rotation on that same receiver. A cancelled encode cannot publish.
    run {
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
            val height = LocalConfiguration.current.screenHeightDp.dp
            val qrLimit = if (isTv) minOf(250.dp, height * .46f) else minOf(320.dp, height * .48f)
            val qrSize = if (isTv) minOf(qrLimit, maxWidth * .72f, maxHeight)
                else minOf(qrLimit, maxWidth * .94f)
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
                    style = if (isTv) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                    textAlign = if (isTv) androidx.compose.ui.text.style.TextAlign.Start else androidx.compose.ui.text.style.TextAlign.Center)
            }
            val qrFailure: @Composable () -> Unit = {
                if (bitmap?.isFailure == true) {
                    Text("QR-код недоступен. Адрес — в «Дополнительно».",
                        modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (isTv) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f).align(Alignment.Top).padding(end = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        tvControls?.invoke()
                        Spacer(Modifier.height(5.dp))
                        Text("Подключение", style = MaterialTheme.typography.titleLarge)
                        caption()
                        qrFailure()
                    }
                    code()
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
                }
            }
        }
    }
}
