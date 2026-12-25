package io.personal.filemanager.ui.transfer
import com.journeyapps.barcodescanner.ScanOptions
import com.journeyapps.barcodescanner.ScanContract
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
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    val nav = LocalNavigator.current
    val isTv = isTelevisionUi()
    var localPicker by rememberSaveable { mutableStateOf(false) }
    var additional by rememberSaveable { mutableStateOf(false) }
    var modeKey by rememberSaveable(entryMode?.name) {
        mutableStateOf(entryMode?.name ?: if (incomingShared.isNotEmpty() || state.shared > 0) TransferEntryMode.SEND.name else null)
    }
    var entryHandled by rememberSaveable(entryMode?.name) { mutableStateOf(false) }
    var nativeQr by remember { mutableStateOf<TransferQrTarget.Native?>(null) }
    val scope=rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    var shareChoice by remember(incomingShared) { mutableStateOf(incomingShared.isNotEmpty()) }
    fun choose(uris:List<Uri>, fromPicker: Boolean = false) {
        if(uris.isEmpty() || preparing)return
        preparing=true
        scope.launch {
            try {
                val files=withContext(Dispatchers.IO){LocalShareFiles.stage(context,uris.take(100), fromPicker)}
                manager.share(files)
                modeKey = TransferEntryMode.SEND.name
            }catch(e:CancellationException){throw e}
            catch(e:Exception){manager.message(e.message?:"Не удалось прочитать файлы")}
            finally { preparing=false }
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){choose(it, fromPicker = true)}
    val start = {
        runCatching { context.startForegroundService(Intent(context, TransferService::class.java)) }
            .onFailure { manager.message(it.message ?: "Ошибка запуска") }
        Unit
    }
    // Discovering available devices does not need a receiving listener.
    // Only the explicit Home receive shortcut (or the button below) starts it.
    LaunchedEffect(entryMode) {
        if (entryMode == TransferEntryMode.RECEIVE && !entryHandled) {
            entryHandled = true
            if (!manager.state.value.running) start()
        }
    }
    val qrPayload = remember(state.browserAddresses, state.addresses, state.fingerprint) {
        transferQrPayload(state.browserAddresses.firstOrNull(), state.addresses, state.fingerprint, Build.MODEL)
    }

    fun openInbox() {
        scope.launch {
            try {
                val target = withContext(Dispatchers.IO) { manager.history.requireDestination() }
                nav.open(Routes.browser(target.absolutePath))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileActions.toast(context, e.message ?: "Папка недоступна")
            }
        }
    }

    // Receiver, sender, and utility modules reuse the same actions for every window size.
    // No receiver/session/data operations are duplicated by the adaptive arrangement.
    val activeReceives: @Composable ColumnScope.() -> Unit = {
        manager.activeReceives().forEach { active ->
            TextButton(
                onClick = { manager.cancel(active.id) },
                modifier = Modifier.fillMaxWidth().tvRemoteFocus(),
            ) { Text("Отменить приём: ${active.description}") }
        }
    }
    val receiveMain: @Composable ColumnScope.(Boolean, Boolean) -> Unit = { compact, wideTablet ->
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Приём файлов", modifier = Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val statusColor = if (state.running) AppColors.Accent else MaterialTheme.colorScheme.onSurfaceVariant
                Box(Modifier.size(7.dp).background(statusColor, RoundedCornerShape(50)))
                Text(
                    if (state.running) "Приём включён" else "Приём выключен",
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                )
            }
        }
        val buttonShape = RoundedCornerShape(13.dp)
        val actionHeight = if (isTv) 50.dp else 48.dp
        val toggle: @Composable (Modifier) -> Unit = { actionModifier ->
            if (state.running) {
                TextButton(
                    onClick = { context.stopService(Intent(context, TransferService::class.java)) },
                    shape = buttonShape,
                    modifier = actionModifier.heightIn(min = actionHeight).tvRemoteFocus(buttonShape),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
                ) { Text("Остановить передачу") }
            } else {
                Button(
                    onClick = start,
                    shape = buttonShape,
                    modifier = actionModifier.heightIn(min = actionHeight).tvRemoteFocus(buttonShape),
                ) { Text("Включить передачу") }
            }
        }
        // Received files remain available even while the receiver is stopped.
        val inbox: @Composable (Modifier) -> Unit = { actionModifier ->
            FilledTonalButton(
                onClick = ::openInbox,
                shape = buttonShape,
                modifier = actionModifier.heightIn(min = actionHeight).tvRemoteFocus(buttonShape),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = AppColors.AccentContainer,
                    contentColor = AppColors.TextPrimary,
                ),
            ) { Text("Полученные файлы") }
        }
        val actions: @Composable () -> Unit = {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= 280.dp) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (state.running) {
                            inbox(Modifier.weight(1.05f))
                            toggle(Modifier.weight(0.95f))
                        } else {
                            toggle(Modifier.weight(1.05f))
                            inbox(Modifier.weight(0.95f))
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (state.running) {
                            inbox(Modifier.fillMaxWidth())
                            toggle(Modifier.fillMaxWidth())
                        } else {
                            toggle(Modifier.fillMaxWidth())
                            inbox(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
        if (state.running) {
            if (wideTablet) {
                TransferQr(qrPayload, isTv, compact, wideTablet = true, actions = actions)
            } else {
                TransferQr(qrPayload, isTv, compact)
                actions()
            }
        } else {
            actions()
        }
        activeReceives()
    }
    val openCloud: (() -> Unit)? = if (io.personal.filemanager.BuildConfig.PFM_DRIVE_ENABLED) {
        { nav.open(Routes.CLOUD); Unit }
    } else null
    val hasCamera = !isTv && context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)
    val scanner = rememberLauncherForActivityResult(ScanContract()) { scan ->
        val raw = scan.contents
        if (raw != null) {
            when (val target = parseTransferQr(raw)) {
                is TransferQrTarget.Native -> {
                    modeKey = TransferEntryMode.SEND.name
                    nativeQr = target
                }
                is TransferQrTarget.Browser -> {
                    // A legacy receiver QR is an actual browser page, never
                    // a native HTTPS peer or a grant of app trust.
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target.address))) }
                        .onFailure { manager.message("Не удалось открыть страницу получателя") }
                }
                null -> manager.message("QR передачи не распознан")
            }
        }
    }
    fun scanRecipient() {
        if (!hasCamera || isTv) return
        additional = false
        runCatching {
            scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("QR получателя").setBeepEnabled(false).setOrientationLocked(false))
        }.onFailure { manager.message("Камера недоступна") }
    }
    val chooseFiles: () -> Unit = {
        if (isTv) localPicker = true
        else {
            try { picker.launch(arrayOf("*/*")) }
            catch (_: android.content.ActivityNotFoundException) { localPicker = true }
        }
    }
    if (localPicker) {
        TransferFilesDialog(
            history = manager.history,
            choose = { files -> manager.share(files); localPicker = false; modeKey = TransferEntryMode.SEND.name },
            close = { localPicker = false },
        )
    }

    val mode = TransferEntryMode.entries.firstOrNull { it.name == modeKey }
    val connected = manager.peerSession.client?.token?.isNotEmpty() == true
    val configuration = LocalConfiguration.current
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().testTag("transfer.screen"),
        contentAlignment = Alignment.TopCenter) {
        val modeActionsInRow = maxWidth >= 260.dp
        val wide = maxWidth >= 640.dp
        val wideTablet = wide && !isTv
        val compactPhone = !isTv && configuration.smallestScreenWidthDp < 600 && !wide
        Column(
            Modifier.widthIn(max = if (wide) 960.dp else 560.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(horizontal = if (wide) 16.dp else 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Передача файлов", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = { additional = true }, modifier = Modifier.tvRemoteFocus()) { Text("Дополнительно") }
            }
            if (state.progress.isNotBlank() || state.message.isNotBlank()) TransferNotices(state.progress, state.message)
            val modeAction: @Composable (TransferEntryMode, String, Modifier) -> Unit = { target, label, m ->
                val choosing = mode == null
                val active = mode == target
                val shape = RoundedCornerShape(16.dp)
                Button(
                    onClick = {
                        modeKey = target.name
                        if (target == TransferEntryMode.RECEIVE && !manager.state.value.running) start()
                    },
                    modifier = m.heightIn(min = if (choosing) 50.dp else 44.dp).tvRemoteFocus(shape)
                        .testTag(if (target == TransferEntryMode.RECEIVE) "transfer.mode.receive" else "transfer.mode.send"),
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = when {
                            choosing -> AppColors.ActionStart
                            active -> MaterialTheme.colorScheme.secondaryContainer
                            else -> AppColors.Surface
                        },
                        contentColor = when {
                            choosing -> AppColors.Background
                            active -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    ),
                ) { Text(label, style = MaterialTheme.typography.titleMedium) }
            }
            if (modeActionsInRow) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    modeAction(TransferEntryMode.RECEIVE, "Принять", Modifier.weight(1f))
                    modeAction(TransferEntryMode.SEND, "Отправить", Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    modeAction(TransferEntryMode.RECEIVE, "Принять", Modifier.fillMaxWidth())
                    modeAction(TransferEntryMode.SEND, "Отправить", Modifier.fillMaxWidth())
                }
            }

            if (mode == TransferEntryMode.RECEIVE) {
                TransferMaterialBlock(tag = "transfer.receive") { receiveMain(compactPhone, wideTablet) }
            }
            if (mode == TransferEntryMode.SEND) {
                Column(Modifier.fillMaxWidth().testTag("transfer.send"), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    if (hasCamera && !connected) {
                        Button(enabled = !manager.peerSession.busy, onClick = ::scanRecipient,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).tvRemoteFocus()) {
                            Text("Сканировать QR")
                        }
                    }
                    if (state.shared == 0) {
                        OutlinedButton(enabled = !preparing, onClick = chooseFiles,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).tvRemoteFocus()) {
                            Text(if (preparing) "Подготовка файлов…" else "Выбрать файлы")
                        }
                    } else {
                        Row(Modifier.fillMaxWidth().nexusMaterial(RoundedCornerShape(13.dp), NexusLayer.Recess)
                            .padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Выбрано: " + state.shared, modifier = Modifier.weight(1f))
                            TextButton(enabled = !preparing && !manager.peerSession.busy,
                                onClick = chooseFiles, modifier = Modifier.tvRemoteFocus()) { Text("Изменить") }
                            TextButton(enabled = !manager.peerSession.busy, onClick = manager::clearShared,
                                modifier = Modifier.tvRemoteFocus()) { Text("Очистить") }
                        }
                    }
                }
            }
            // Keep the existing session/queue/resume machinery mounted across
            // mode switches. Unselected Send has no ordinary peer controls.
            TransferPeerPanel(
                manager = manager, showMain = mode == TransferEntryMode.SEND,
                additionalOpen = additional, onAdditionalClose = { additional = false },
                nativeQr = nativeQr, onNativeQrConsumed = { nativeQr = null },
                extraContent = {
                    if (hasCamera && connected) TextButton(enabled = !manager.peerSession.busy,
                        onClick = ::scanRecipient, modifier = Modifier.tvRemoteFocus()) { Text("Сканировать другой QR") }
                    TransferAddressDetails(state.addresses, state.browserAddresses)
                    TrustedDevicesPanel(manager)
                    TransferSecurityContent(state.fingerprint)
                },
            )
            if (mode != TransferEntryMode.RECEIVE) activeReceives()
            // These are actual independent storage/cloud routes, not send actions.
            TransferStoragePanel(manager.history, tileLayout = compactPhone, onCloud = openCloud)
        }
    }
    if(shareChoice && incomingShared.isNotEmpty()) AlertDialog(
        onDismissRequest={shareChoice=false;onSharedConsumed()},
        title={Text("Как отправить файлы?")},text={Text("Файлов: ${incomingShared.size}")},
        confirmButton={TextButton(onClick={shareChoice=false;choose(incomingShared);onSharedConsumed()}){Text("По Wi-Fi")}},
        dismissButton={Row {
            if(io.personal.filemanager.BuildConfig.PFM_DRIVE_ENABLED) TextButton(onClick={shareChoice=false;nav.open(Routes.CLOUD)}){Text("Google Диск")}
            TextButton(onClick={shareChoice=false;onSharedConsumed()}){Text("Отмена")}
        }}
    )
}


@Composable
private fun TransferNotices(progress: String, message: String) {
    if (progress.isNotBlank()) Text(progress, style = MaterialTheme.typography.bodyMedium)
    if (message.isNotBlank() && message != progress) {
        Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TransferMaterialBlock(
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
            val ratio = if (horizontal) 0.40f else if (isTv) 0.55f else 0.66f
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
                Text(if (isTv) "Сканируйте QR телефоном" else "Сканируйте QR в той же сети", color = MaterialTheme.colorScheme.onSurfaceVariant,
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
