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
import androidx.compose.foundation.border
import io.personal.filemanager.ui.theme.AppColors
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

    // Keep cancellation next to receiver status on phones; the existing wide pane order
    // remains unchanged. Define each action once so compact layout cannot duplicate it.
    val activeReceives: @Composable ColumnScope.() -> Unit = {
        manager.activeReceives().forEach { active ->
            TextButton(onClick = { manager.cancel(active.id) }, modifier = Modifier.tvRemoteFocus()) {
                Text("Отменить приём: ${active.description}")
            }
        }
    }
    val receiveMain: @Composable ColumnScope.(Boolean) -> Unit = { compact ->
        Text(
            if (state.running) "Приём включён" else "Приём выключен",
            style = MaterialTheme.typography.labelLarge,
            color = if (state.running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.running) TransferQr(state.browserAddresses.firstOrNull(), isTv, compact)
        val toggle: @Composable (Modifier) -> Unit = { actionModifier ->
            if (state.running) {
                OutlinedButton(
                    onClick = { context.stopService(Intent(context, TransferService::class.java)) },
                    modifier = actionModifier.tvRemoteFocus(),
                ) { Text("Остановить передачу") }
            } else {
                Button(onClick = start, modifier = actionModifier.tvRemoteFocus()) { Text("Включить передачу") }
            }
        }
        // Received files remain available even while the receiver is stopped.
        val inbox: @Composable (Modifier) -> Unit = { actionModifier ->
            OutlinedButton(onClick = ::openInbox, modifier = actionModifier.tvRemoteFocus()) {
                Text("Полученные файлы")
            }
        }
        if (compact) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= 300.dp) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        toggle(Modifier.weight(1f))
                        inbox(Modifier.weight(1f))
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        toggle(Modifier.fillMaxWidth())
                        inbox(Modifier.fillMaxWidth())
                    }
                }
            }
            activeReceives()
        } else {
            toggle(Modifier.fillMaxWidth())
            inbox(Modifier.fillMaxWidth())
        }
    }
    val receiveDetails: @Composable ColumnScope.(Boolean) -> Unit = { includeActive ->
        TransferStoragePanel(manager.history)
        if (includeActive) activeReceives()
        TrustedDevicesPanel(manager)
        TextButton(onClick = { details = !details }, modifier = Modifier.tvRemoteFocus()) {
            Text(if (details) "Скрыть сведения о безопасности" else "Сведения о безопасности")
        }
        if (details) {
            Text(
                "Передача идёт внутри локальной сети. Подтверждайте только знакомые устройства. " +
                    "Между приложениями трафик шифруется. Страница по QR использует HTTP без шифрования. " +
                    "Открывайте её только в доверенной сети. Отпечаток сертификата (SHA-256):",
                style = MaterialTheme.typography.bodySmall,
            )
            SelectionContainer { Text(state.fingerprint, style = MaterialTheme.typography.bodySmall) }
        }
    }
    val receive: @Composable ColumnScope.() -> Unit = {
        receiveMain(false)
        receiveDetails(true)
    }
    val send: @Composable ColumnScope.() -> Unit = {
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
            colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color.Transparent,
                contentColor = AppColors.Background),
            modifier = Modifier.fillMaxWidth().then(if (preparing) Modifier else Modifier.background(AppColors.IceAction, ButtonDefaults.shape)).tvRemoteFocus(),
        ) { Text(if (preparing) "Подготовка…" else "Выбрать файлы") }
        if (state.shared > 0) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Выбрано: ${state.shared}", modifier = Modifier.weight(1f))
                TextButton(onClick = manager::clearShared, modifier = Modifier.tvRemoteFocus()) { Text("Очистить") }
            }
        }
        TransferPeerPanel(manager)
        if (io.personal.filemanager.BuildConfig.PFM_DRIVE_ENABLED) {
            OutlinedButton(onClick = { nav.open(Routes.CLOUD) }, modifier = Modifier.fillMaxWidth().tvRemoteFocus()) {
                Text("Google Диск")
            }
        }
    }

    if (localPicker) {
        TransferFilesDialog(
            history = manager.history,
            choose = { files -> manager.share(files); localPicker = false },
            close = { localPicker = false },
        )
    }

    val paneState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    // Transfer owns its heading rather than using ScreenTopBar. Respect the same top
    // inset before either pane is measured; already consumed insets are not applied again.
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().testTag("transfer.screen")) {
        val configuration = LocalConfiguration.current
        val landscape = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val wide = (isTv || landscape) && maxWidth >= 640.dp
        val compactPhone = !isTv && !wide && configuration.smallestScreenWidthDp < 600
        // Single scroll owner on narrow screens. A long peer list must not push the receiver
        // controls off the opposite pane on a tablet or TV.
        if (wide) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TransferHeading(state.progress, state.message)
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                        paneState.SaveableStateProvider("receive") { TransferPane("Приём файлов", "transfer.receive", receive) }
                    }
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                        paneState.SaveableStateProvider("send") { TransferPane("Отправка файлов", "transfer.send", send) }
                    }
                }
            }
        } else if (compactPhone) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // Use the ordinary settings top bar, with the same inset and padding.
                io.personal.filemanager.ui.components.ScreenTopBar(
                    title = "Передача", onBack = null,
                    modifier = Modifier.semantics { heading() },
                )
                Column(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TransferNotices(state.progress, state.message)
                    paneState.SaveableStateProvider("receive") {
                        TransferPane("Приём файлов", "transfer.receive") { receiveMain(true) }
                    }
                    paneState.SaveableStateProvider("send") {
                        TransferPane("Отправка файлов", "transfer.send", send)
                    }
                    paneState.SaveableStateProvider("receive-details") {
                        TransferPane("Папка и безопасность", "transfer.receive.details") { receiveDetails(false) }
                    }
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TransferHeading(state.progress, state.message)
                paneState.SaveableStateProvider("receive") { TransferPane("Приём файлов", "transfer.receive", receive) }
                paneState.SaveableStateProvider("send") { TransferPane("Отправка файлов", "transfer.send", send) }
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
        "Передача",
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
private fun TransferPane(
    title: String,
    tag: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.fillMaxWidth().testTag(tag).clip(shape)
            .background(AppColors.MatteCard)
            .border(1.dp, AppColors.CardBorder.copy(alpha = 0.58f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        content()
    }
}

@Composable
private fun TransferQr(address: String?, isTv: Boolean, compact: Boolean = false) {
    if (address == null) {
        Text("Нет локального адреса. Подключитесь к Wi-Fi или Ethernet и перезапустите передачу.")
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
            val sideBySide = if (compact) maxWidth >= 264.dp else maxWidth >= 292.dp
            val qrSize = if (compact) {
                if (sideBySide) (maxWidth * 0.38f).coerceIn(108.dp, 144.dp)
                else minOf(maxWidth, 144.dp)
            } else if (sideBySide) {
                (maxWidth * 0.40f).coerceIn(116.dp, if (isTv) 220.dp else 180.dp)
            } else {
                minOf(maxWidth, if (isTv) 204.dp else 168.dp)
            }
            val code: @Composable () -> Unit = {
                Box(Modifier.size(qrSize), contentAlignment = Alignment.Center) {
                    val image = bitmap?.getOrNull()
                    if (image != null) {
                        androidx.compose.foundation.Image(
                            painter = BitmapPainter(image, filterQuality = FilterQuality.None),
                            contentDescription = "QR подключения",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                    } else if (bitmap == null) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                }
            }
            val addressBlock: @Composable () -> Unit = {
                Text("Сканируйте QR в той же сети", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
                if (isTv) Text(address, style = MaterialTheme.typography.titleMedium)
                else SelectionContainer { Text(address, style = MaterialTheme.typography.titleMedium) }
                if (bitmap?.isFailure == true) {
                    Text("QR-код недоступен. Откройте указанный адрес в браузере телефона.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (sideBySide) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    code()
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { addressBlock() }
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { code() }
                    addressBlock()
                }
            }
        }
    }
}
