package io.personal.filemanager.ui.transfer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.content.SharedPreferences

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.transfer.TransferClient
import io.personal.filemanager.data.transfer.TransferManager
import io.personal.filemanager.data.transfer.TransferReceipt
import io.personal.filemanager.data.transfer.TransferQueue
import io.personal.filemanager.ui.components.tvRemoteFocus
import io.personal.filemanager.ui.theme.NexusLayer
import io.personal.filemanager.ui.theme.nexusMaterial
import java.io.IOException
import kotlinx.coroutines.*

/** Подключение открывает очередь для проверки. Передача начинается отдельной кнопкой. */
// Only current discovery snapshots are inspected; no periodic probing.
private val identityProbeDispatcher = Dispatchers.IO.limitedParallelism(3)

@Composable
internal fun TransferPeerPanel(
    manager: TransferManager,
    showMain: Boolean,
    additionalOpen: Boolean,
    onAdditionalClose: () -> Unit,
    nativeQr: TransferQrTarget.Native?,
    onNativeQrConsumed: () -> Unit,
    extraContent: @Composable ColumnScope.() -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("transfer-trusted-certificates", Context.MODE_PRIVATE) }
    val peers by manager.discovery.peers.collectAsStateWithLifecycle()
    val own by manager.state.collectAsStateWithLifecycle()
    val session = manager.peerSession
    val scope = session.scope
    var manual by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    var otherDevices by rememberSaveable { mutableStateOf(false) }
    var pullOpen by rememberSaveable { mutableStateOf(false) }
    var manageOpen by rememberSaveable { mutableStateOf(false) }
    fun readKnownPins(): Map<String, String> = prefs.all.mapNotNull { (name, value) ->
        normalizeTransferPin(value as? String)?.let { name to it }
    }.toMap()
    var knownPins by remember { mutableStateOf(readKnownPins()) }
    var verifiedNearby by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var checkingKnown by remember { mutableStateOf(false) }
    var resumeRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> knownPins = readKnownPins() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LifecycleResumeEffect(Unit) {
        resumeRevision++
        onPauseOrDispose { }
    }

    var client by session::client
    var connectedName by session::connectedName
    var files by session::files
    var receipts by session::receipts
    var message by session::message
    var job by session::job
    var busy by session::busy
    fun runTransfer(action: suspend () -> Unit) {
        if (busy) return
        runCatching { context.startForegroundService(android.content.Intent(context, io.personal.filemanager.data.transfer.TransferService::class.java)) }
            .onFailure { message = "Не удалось включить фоновую передачу: ${it.message}"; return }
        busy = true
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { withContext(Dispatchers.IO) { action() } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "Ошибка подключения" }
            finally { busy = false }
        }
    }
    suspend fun refreshFiles(peer: TransferClient) {
        val list = peer.api("/files").getJSONArray("files")
        files = (0 until list.length()).map { list.getJSONObject(it) }
    }
    var queue by session::queue
    suspend fun prepare(peer: TransferClient, name: String): TransferQueue? {
        val selected = manager.selectedFiles().distinctBy { it.file.absolutePath }
        if (selected.isEmpty() || queue != null) return null
        receipts = emptyList()
        val pending = TransferQueue(context.applicationContext, session, name, peer.base, requireNotNull(peer.pin),
            peer.trusted, selected)
        pending.measure(peer, manager)
        currentCoroutineContext().ensureActive()
        val shared = manager.selectedFiles()
        check(selected.all { original -> shared.any { it === original } }) { "Выбор файлов изменился" }
        queue = pending
        pending.save()
        return pending
    }
    suspend fun connect(name: String, rawAddress: String, previous: TransferQueue? = null, automatic: Boolean = false,
                        expectedPin: String? = null): TransferClient {
        message = "Подключение к «$name»…"
        val probe = TransferClient(rawAddress)
        val fingerprint = probe.inspect()
        currentCoroutineContext().ensureActive()
        // The QR and verified mDNS row identify a public certificate only.
        // Never pair or trust a changed endpoint before this comparison.
        if (expectedPin != null) check(matchesTransferPin(expectedPin, fingerprint)) {
            "Сертификат не соответствует QR или знакомому устройству"
        }
        val known = prefs.getString(name, null)
        if (automatic && known == null) error("Подключите устройство заново")
        if ((known != null && known != fingerprint) || (previous != null && previous.pin != fingerprint)) {
            error("Сертификат «$name» изменился. Если приложение там переустанавливали — нажмите «Забыть устройства» и подключитесь снова.")
        }
        val peer = TransferClient(probe.base, fingerprint)
        receipts = emptyList()
        client = peer; connectedName = name; files = emptyList()
        peer.pairTrusted(context.applicationContext, Build.MODEL, automatic) {
            message = "Сверьте код $it и разрешите подключение на другом устройстве"
        }
        currentCoroutineContext().ensureActive()
        if (peer.trusted) prefs.edit().putString(name, fingerprint).apply()
        message = "Подключено к «$name»"
        // A successful connection is not consent to send files or to browse
        // remote files. The explicit actions below use the same old APIs.
        return peer
    }
    suspend fun resume(pending: TransferQueue, automatic: Boolean) {
        try {
            if (!automatic) pending.pause(false)
            val current = client
            // Prefer a currently advertised endpoint verified against the
            // queued certificate, not an advertised name or an old address.
            // connect() still re-inspects TLS and enforces previous.pin/prefs.
            val discovered = manager.discovery.peers.value
            val pendingPin = normalizeTransferPin(pending.pin)
            val verified = verifiedNearby
            val target = discovered.firstOrNull {
                pendingPin != null && verified[it.address] == pendingPin
            }?.address ?: discovered.firstOrNull {
                it.name.removePrefix("Мои файлы ") == pending.device
            }?.address ?: pending.address
            val peer = if (!pending.reconnect && current != null && current.pin == pending.pin && current.token.isNotEmpty())
                current else connect(pending.device, target, pending, automatic)
            if (pending.trusted) check(peer.trusted) { "Подключите доверенное устройство заново" }
            pending.measure(peer, manager)
            currentCoroutineContext().ensureActive()
            if (queue !== pending || (automatic && pending.paused.value)) return
            pending.send(manager, peer)
            if (pending.pending.isEmpty() && queue === pending) queue = null
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            pending.reconnect = pending.trusted
            pending.save()
            message = if (pending.trusted) "Ждём «${pending.device}» в сети…" else "Устройство недоступно"
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            pending.reconnect = false
            client = null
            pending.save()
            throw e
        }
    }
    LaunchedEffect(session) {
        if (!session.queueLoaded) {
            val saved = withContext(Dispatchers.IO) { TransferQueue.load(context, session) }
            if (!session.queueLoaded && queue == null) queue = saved
            session.queueLoaded = true
        }
    }
    val visible = peers.filterNot { it.address in own.addresses }
    val connected = client?.token?.isNotEmpty() == true
    val currentPeer = client

    LaunchedEffect(showMain, own.running, resumeRevision) {
        // TransferManager.stop() also clears NSD. Send can independently
        // resume discovery without reopening the receiver.
        if (showMain) manager.discovery.discover()
    }
    LaunchedEffect(visible.map { it.name to it.address }, knownPins, showMain, resumeRevision) {
        verifiedNearby = emptyMap()
        if (!showMain || knownPins.isEmpty()) return@LaunchedEffect
        checkingKnown = true
        try {
            val pins = knownPins.values.toList()
            // Check familiar advertised names first; identity is established
            // only by the actual TLS certificate, never by mDNS name/IP.
            val ranked = visible.distinctBy { it.address }.sortedByDescending {
                it.name.removePrefix("Мои файлы ") in knownPins
            }
            for (batch in ranked.chunked(3)) {
                val checked = coroutineScope {
                    batch.map { candidate ->
                        async(identityProbeDispatcher) {
                            val actual = runCatching { TransferClient(candidate.address).inspect() }.getOrNull()
                            verifiedKnownFingerprint(actual, pins)?.let { candidate.address to it }
                        }
                    }.awaitAll().filterNotNull()
                }
                currentCoroutineContext().ensureActive()
                verifiedNearby = verifiedNearby + checked.toMap()
            }
        } finally {
            checkingKnown = false
        }
    }
    LaunchedEffect(nativeQr, session.queueLoaded) {
        val target = nativeQr ?: return@LaunchedEffect
        if (!session.queueLoaded) return@LaunchedEffect
        onNativeQrConsumed()
        if (busy || queue != null) {
            message = "Завершите или отмените текущую очередь"
        } else runTransfer {
            connect(target.deviceName, target.appAddress, expectedPin = target.fingerprint)
        }
    }
    LaunchedEffect(connected, currentPeer?.base) {
        if (connected) {
            otherDevices = false
            if (manual) {
                manual = false
                onAdditionalClose()
            }
        }
    }
    LaunchedEffect(additionalOpen) {
        if (!additionalOpen) {
            manual = false; pullOpen = false; manageOpen = false
        }
    }

    val pending = queue
    val paused = if (pending != null) pending.paused.collectAsStateWithLifecycle().value else false
    LaunchedEffect(own.running, pending, paused, pending?.reconnect, busy) {
        if (pending != null && own.running && pending.reconnect && !paused && !busy) {
            delay(5000)
            if (queue === pending && !pending.paused.value) runTransfer { resume(pending, true) }
        }
    }
    val canConnect = !busy && session.queueLoaded && pending == null
    if (showMain || pending != null || busy) {
        Column(
            Modifier.fillMaxWidth().nexusMaterial(RoundedCornerShape(18.dp), NexusLayer.Instrument).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            val connectedLabel = "Подключено к «$connectedName»"
            if (message.isNotBlank() && message != connectedLabel && !additionalOpen) {
                Text(message, style = MaterialTheme.typography.titleSmall)
            }
            if (pending != null) {
                TransferQueuePanel(pending, busy, paused,
                    start = { runTransfer { resume(pending, false) } },
                    cancel = { session.discardQueue(); message = "Очередь отменена" })
            } else if (showMain) {
                if (connected && currentPeer != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(connectedLabel, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { otherDevices = !otherDevices }, enabled = canConnect,
                            modifier = Modifier.tvRemoteFocus()) { Text(if (otherDevices) "Скрыть" else "Другое устройство") }
                    }
                    if (own.shared > 0) {
                        Button(enabled = canConnect, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).tvRemoteFocus(), onClick = {
                            runTransfer {
                                val prepared = prepare(currentPeer, connectedName) ?: return@runTransfer
                                // Preserve the existing queue/capacity warning
                                // and manual retry when storage is insufficient.
                                // Ordinary Send calls the real verified push.
                                if (prepared.remoteFree in 0 until prepared.pending.sumOf { it.size }) {
                                    message = "У получателя может не хватить места"
                                } else resume(prepared, false)
                            }
                        }) { Text("Отправить (" + own.shared + ")") }
                    }
                }
                if (!connected || otherDevices) {
                    val knownOnline = visible.filter { it.address in verifiedNearby }
                    val onlinePins = knownOnline.mapNotNull { verifiedNearby[it.address] }.toSet()
                    if (knownPins.isNotEmpty()) {
                        Text("Знакомые устройства", style = MaterialTheme.typography.titleMedium)
                        knownOnline.forEach { candidate ->
                            val pin = verifiedNearby.getValue(candidate.address)
                            val name = knownPins.entries.firstOrNull { it.value == pin }?.key
                                ?: candidate.name.removePrefix("Мои файлы ")
                            FilledTonalButton(enabled = canConnect,
                                modifier = Modifier.fillMaxWidth().tvRemoteFocus(),
                                onClick = { runTransfer { connect(name, candidate.address, expectedPin = pin) } }) {
                                Text("$name · В сети")
                            }
                        }
                        if (checkingKnown) Text("Проверяем устройства…", style = MaterialTheme.typography.bodySmall)
                        else knownPins.entries.distinctBy { it.value }.filter { it.value !in onlinePins }.forEach { (name, _) ->
                            Text("$name · Не найдено", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    val nearby = visible.filterNot { it.address in verifiedNearby }
                    if (nearby.isNotEmpty() || visible.isEmpty()) {
                        Text("Устройства рядом", style = MaterialTheme.typography.titleSmall)
                        if (visible.isEmpty()) {
                            Text("Поиск устройств…", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        nearby.forEach { candidate ->
                            val name = candidate.name.removePrefix("Мои файлы ").ifBlank { candidate.name }
                            OutlinedButton(enabled = canConnect, modifier = Modifier.fillMaxWidth().tvRemoteFocus(),
                                onClick = { runTransfer { connect(name, candidate.address) } }) {
                                Text(name)
                            }
                        }
                    }
                }
            }
            if (busy && pending?.running != true) OutlinedButton(onClick = {
                if (pending?.reconnect == true) pending.pause(true)
                job?.cancel(); client?.cancel(); message = "Отменено"
            }, modifier = Modifier.tvRemoteFocus()) { Text("Отменить") }
        }
    }

    if (additionalOpen) AlertDialog(
        onDismissRequest = onAdditionalClose,
        title = { Text("Дополнительно") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
                TextButton(enabled = !busy, onClick = { manual = !manual },
                    modifier = Modifier.fillMaxWidth().tvRemoteFocus()) {
                    Text(if (manual) "Скрыть ввод адреса" else "Подключиться по адресу")
                }
                if (manual) {
                    OutlinedTextField(address, { address = it }, enabled = !busy,
                        label = { Text("Адрес приложения HTTPS") },
                        placeholder = { Text("https://192.168.0.10:40000") },
                        singleLine = true, modifier = Modifier.fillMaxWidth().tvRemoteFocus())
                    Button(enabled = canConnect && address.isNotBlank(), modifier = Modifier.tvRemoteFocus(), onClick = {
                        runTransfer { connect(address.trim().removePrefix("https://").substringBefore(':'), address) }
                    }) { Text("Подключиться") }
                }
                if (connected && currentPeer != null) {
                    TextButton(enabled = !busy, modifier = Modifier.fillMaxWidth().tvRemoteFocus(), onClick = {
                        pullOpen = !pullOpen
                        if (pullOpen) runTransfer { refreshFiles(currentPeer) }
                    }) { Text(if (pullOpen) "Скрыть файлы устройства" else "Получить файлы с устройства") }
                    if (pullOpen) {
                        if (files.isEmpty() && !busy) Text("Нет выбранных файлов", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        files.forEach { file ->
                            OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth().tvRemoteFocus(), onClick = {
                                runTransfer {
                                    currentPeer.receive(file, manager) { message = it }
                                    message = "«" + file.optString("name") + "» — в «Полученных файлах»"
                                }
                            }) { Text("Скачать «" + file.optString("name") + "»") }
                        }
                        TextButton(enabled = !busy, modifier = Modifier.tvRemoteFocus(),
                            onClick = { runTransfer { refreshFiles(currentPeer) } }) { Text("Обновить список") }
                    }
                    if (currentPeer.trusted) {
                        TextButton(enabled = !busy, modifier = Modifier.fillMaxWidth().tvRemoteFocus(),
                            onClick = { manageOpen = !manageOpen }) {
                            Text(if (manageOpen) "Скрыть управление файлами" else "Управление файлами")
                        }
                        if (manageOpen) RemoteFilesPanel(manager, currentPeer, busy) { action -> runTransfer(action) }
                    }
                }
                if (connected && currentPeer != null && !busy && receipts.isNotEmpty() &&
                    own.fingerprint.isNotBlank() && !currentPeer.pin.isNullOrBlank() && currentPeer.pin != own.fingerprint) {
                    VerifiedTransfers(connectedName, receipts) { selected ->
                        runTransfer {
                            message = "Проверяем оригиналы и копии на «$connectedName»…"
                            val removed = manager.freeSpace(currentPeer, selected)
                            message = "Удалено оригиналов: $removed из " + selected.size + "." +
                                if (removed < selected.size) " Остальные сохранены. Проверьте соединение и файлы на обоих устройствах." else ""
                        }
                    }
                }
                extraContent()
                if (busy && pending?.running != true) TextButton(onClick = {
                    if (pending?.reconnect == true) pending.pause(true)
                    job?.cancel(); client?.cancel(); message = "Отменено"
                }, modifier = Modifier.tvRemoteFocus()) { Text("Отменить") }
            }
        },
        confirmButton = { TextButton(onClick = onAdditionalClose, modifier = Modifier.tvRemoteFocus()) { Text("Закрыть") } },
    )

}

@Composable
private fun VerifiedTransfers(
    device: String,
    receipts: List<TransferReceipt>,
    onConfirm: (List<TransferReceipt>) -> Unit,
) {
    var keys by remember(receipts) { mutableStateOf(emptySet<String>()) }
    var confirming by remember(receipts) { mutableStateOf(false) }
    val selected = receipts.filter { it.item.canDelete && it.key in keys }
    val size = formatSize(selected.sumOf { it.item.size })
    Text("Сохранено на «$device» и проверено по SHA-256: ${receipts.size}",
        style = MaterialTheme.typography.titleMedium)
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
        items(receipts, key = { it.key }) { receipt ->
            val checked = receipt.key in keys
            Row(
                Modifier.fillMaxWidth().tvRemoteFocus().toggleable(checked, enabled = receipt.item.canDelete, role = Role.Checkbox) {
                    keys = if (it) keys + receipt.key else keys - receipt.key
                }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked, onCheckedChange = null, enabled = receipt.item.canDelete)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text("${receipt.item.name} · ${formatSize(receipt.item.size)}")
                    Text(
                        if (receipt.item.canDelete) receipt.item.file.absolutePath
                        else "Нет прямого доступа к оригиналу",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
    if (receipts.none { it.item.canDelete }) return
    Text("Выбрано: ${selected.size} · Освободится около $size")
    OutlinedButton(modifier = Modifier.tvRemoteFocus(), onClick = { confirming = true }, enabled = selected.isNotEmpty()) {
        Text("Освободить место")
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("Удалить выбранные оригиналы?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Файлов на этом устройстве: ${selected.size} ($size). " +
                    "Удаление необратимо. Сначала снова проверим каждый оригинал и копию на «$device».")
                LazyColumn(Modifier.heightIn(max = 180.dp)) {
                    items(selected, key = { it.key }) {
                        Text(it.item.file.absolutePath, Modifier.padding(vertical = 4.dp))
                    }
                }
            }
        },
        dismissButton = { TextButton(modifier = Modifier.tvRemoteFocus(), onClick = { confirming = false }) { Text("Отмена") } },
        confirmButton = {
            TextButton(modifier = Modifier.tvRemoteFocus(), onClick = {
                confirming = false
                onConfirm(selected)
            }) { Text("Удалить навсегда", color = MaterialTheme.colorScheme.error) }
        },
    )
}
