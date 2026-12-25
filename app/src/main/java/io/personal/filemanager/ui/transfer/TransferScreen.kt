package io.personal.filemanager.ui.transfer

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

@Composable
fun TransferScreen(incomingShared:List<Uri> = emptyList(), onSharedConsumed:()->Unit = {}) {
    val manager = appContainer().transfer
    val state by manager.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val isTv = isTelevisionUi()
    var localPicker by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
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
    // Открыли «Передачу» — устройство сразу видно другим, без отдельной кнопки (как «Обмен с окружением»).
    LaunchedEffect(Unit) { if (!manager.state.value.running) start() }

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
                TransferQr(state.browserAddresses.firstOrNull(), isTv, compact, wideTablet = true, actions = actions)
            } else {
                TransferQr(state.browserAddresses.firstOrNull(), isTv, compact)
                actions()
            }
        } else {
            actions()
        }
        activeReceives()
    }
    val receiveDetails: @Composable ColumnScope.(Boolean) -> Unit = { wideTablet ->
        TrustedDevicesPanel(manager)
        TextButton(
            onClick = { details = !details },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).tvRemoteFocus(),
            contentPadding = PaddingValues(horizontal = 6.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (details) "Скрыть сведения о безопасности" else "Сведения о безопасности",
                    Modifier.weight(1f))
                Icon(if (details) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null)
            }
        }
        if (details) {
            if (wideTablet) {
                AlertDialog(
                    onDismissRequest = { details = false },
                    title = { Text("Сведения о безопасности") },
                    text = {
                        Column(
                            Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) { TransferSecurityContent(state.fingerprint) }
                    },
                    confirmButton = {
                        TextButton(onClick = { details = false }, modifier = Modifier.tvRemoteFocus()) {
                            Text("Закрыть")
                        }
                    },
                )
            } else {
                TransferSecurityContent(state.fingerprint)
            }
        }
    }
    val openCloud: (() -> Unit)? = if (io.personal.filemanager.BuildConfig.PFM_DRIVE_ENABLED) {
        { nav.open(Routes.CLOUD); Unit }
    } else null
    val send: @Composable ColumnScope.() -> Unit = {
        val heroShape = RoundedCornerShape(20.dp)
        Button(
            enabled = !preparing,
            onClick = {
                if (isTv) {
                    // Android TV may have no DocumentsUI. Use the same on-device volume browser
                    // as receive folders, explicitly selecting read-only source files.
                    localPicker = true
                } else {
                    try {
                        picker.launch(arrayOf("*/*"))
                    } catch (_: android.content.ActivityNotFoundException) {
                        localPicker = true
                    }
                }
            },
            shape = heroShape,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color.Transparent,
                contentColor = AppColors.Background),
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = if (isTv) 64.dp else 56.dp)
                .tvRemoteFocus(heroShape)
                .then(if (preparing) Modifier else Modifier.nexusMaterial(heroShape, NexusLayer.Ice)),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (preparing) "Подготовка…" else "Выбрать файлы",
                    modifier = Modifier.weight(1f),
                    style = if (isTv) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                Icon(Icons.Filled.Send, contentDescription = null, modifier = Modifier.size(24.dp))
            }
        }
        if (state.shared > 0) {
            val shape = RoundedCornerShape(13.dp)
            Row(Modifier.fillMaxWidth().nexusMaterial(shape, NexusLayer.Recess)
                .padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Выбрано: ${state.shared}", modifier = Modifier.weight(1f))
                TextButton(onClick = manager::clearShared, modifier = Modifier.tvRemoteFocus()) { Text("Очистить") }
            }
        }
        TransferMaterialBlock(layer = NexusLayer.Instrument) { TransferPeerPanel(manager) }
    }

    if (localPicker) {
        TransferFilesDialog(
            history = manager.history,
            choose = { files -> manager.share(files); localPicker = false },
            close = { localPicker = false },
        )
    }

    val paneState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    // Preserve independent scrolling on large screens and one scroll owner on narrow screens.
    // The pane ratio follows the approved reference rather than equal cards stretched to fill.
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().testTag("transfer.screen")) {
        val configuration = LocalConfiguration.current
        val landscape = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val wide = (isTv || landscape) && maxWidth >= 640.dp
        val wideTablet = wide && !isTv
        val compactPhone = !isTv && !wide && configuration.smallestScreenWidthDp < 600
        if (wide) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TransferHeading(state.progress, state.message)
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(
                        Modifier.weight(if (wideTablet) 0.90f else 0.84f).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        paneState.SaveableStateProvider("receive") {
                            TransferMaterialBlock(tag = "transfer.receive") { receiveMain(false, wideTablet) }
                        }
                        paneState.SaveableStateProvider("receive-details") {
                            TransferMaterialBlock(tag = "transfer.receive.details", layer = NexusLayer.Instrument) { receiveDetails(wideTablet) }
                        }
                    }
                    Column(
                        Modifier.weight(if (wideTablet) 1.10f else 1.16f).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        paneState.SaveableStateProvider("send") {
                            Column(Modifier.fillMaxWidth().testTag("transfer.send"), verticalArrangement = Arrangement.spacedBy(10.dp)) { send() }
                        }
                        paneState.SaveableStateProvider("storage") {
                            TransferStoragePanel(manager.history, tileLayout = isTv, onCloud = openCloud)
                        }
                    }
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                io.personal.filemanager.ui.components.ScreenTopBar(
                    title = "Передача файлов", onBack = null,
                    modifier = Modifier.semantics { heading() },
                )
                Column(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.progress.isNotBlank() || state.message.isNotBlank()) TransferNotices(state.progress, state.message)
                    paneState.SaveableStateProvider("receive") {
                        TransferMaterialBlock(tag = "transfer.receive") { receiveMain(compactPhone, false) }
                    }
                    paneState.SaveableStateProvider("send") {
                        Column(Modifier.fillMaxWidth().testTag("transfer.send"), verticalArrangement = Arrangement.spacedBy(10.dp)) { send() }
                    }
                    paneState.SaveableStateProvider("storage") {
                        TransferStoragePanel(manager.history, tileLayout = true, onCloud = openCloud)
                    }
                    paneState.SaveableStateProvider("receive-details") {
                        TransferMaterialBlock(tag = "transfer.receive.details", layer = NexusLayer.Instrument) { receiveDetails(false) }
                    }
                }
            }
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
private fun TransferHeading(progress: String, message: String) {
    Text(
        "Передача файлов",
        modifier = Modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineSmall,
    )
    TransferNotices(progress, message)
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
                horizontal -> 144.dp
                isTv -> 202.dp
                compact -> 136.dp
                else -> 170.dp
            }
            val ratio = if (horizontal) 0.37f else if (compact) 0.48f else 0.57f
            val qrSize = minOf(qrLimit, (maxWidth * ratio).coerceAtLeast(108.dp), maxWidth)
            val addressShape = RoundedCornerShape(13.dp)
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
                Text("Сканируйте QR в той же сети", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            val addressBlock: @Composable () -> Unit = {
                // A slightly denser text style only in the horizontal tablet
                // instrument; never truncate or substitute the actual endpoint.
                val addressStyle = if (horizontal) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium
                Box(
                    Modifier.fillMaxWidth().nexusMaterial(addressShape, NexusLayer.Recess)
                        .padding(horizontal = 10.dp, vertical = if (horizontal) 8.dp else 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isTv) {
                        Text(address, style = addressStyle,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    } else {
                        SelectionContainer {
                            Text(address, style = addressStyle,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                }
                if (bitmap?.isFailure == true) {
                    Text("QR-код недоступен. Откройте указанный адрес в браузере телефона.",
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
                        addressBlock()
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
                    addressBlock()
                    actions?.invoke()
                }
            }
        }
    }
}
