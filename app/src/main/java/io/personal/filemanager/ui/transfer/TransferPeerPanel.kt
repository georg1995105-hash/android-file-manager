package io.personal.filemanager.ui.transfer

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
@Composable
fun TransferPeerPanel(manager: TransferManager) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("transfer-trusted-certificates", Context.MODE_PRIVATE) }
    val peers by manager.discovery.peers.collectAsStateWithLifecycle()
    val own by manager.state.collectAsStateWithLifecycle()
    val session = manager.peerSession
    val scope = session.scope
    var manual by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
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
    suspend fun prepare(peer: TransferClient, name: String) {
        val selected = manager.selectedFiles().distinctBy { it.file.absolutePath }
        if (selected.isEmpty() || queue != null) return
        receipts = emptyList()
        val pending = TransferQueue(context.applicationContext, session, name, peer.base, requireNotNull(peer.pin),
            peer.trusted, selected)
        pending.measure(peer, manager)
        currentCoroutineContext().ensureActive()
        val shared = manager.selectedFiles()
        check(selected.all { original -> shared.any { it === original } }) { "Выбор файлов изменился" }
        queue = pending
        pending.save()
        message = "Проверьте очередь перед отправкой"
    }
    suspend fun connect(name: String, rawAddress: String, previous: TransferQueue? = null, automatic: Boolean = false): TransferClient {
        message = "Подключение к «$name»…"
        val probe = TransferClient(rawAddress)
        val fingerprint = probe.inspect()
        currentCoroutineContext().ensureActive()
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
        if (previous == null) {
            prepare(peer, name)
            refreshFiles(peer)
        }
        return peer
    }
    suspend fun resume(pending: TransferQueue, automatic: Boolean) {
        try {
            if (!automatic) pending.pause(false)
            val current = client
            val target = manager.discovery.peers.value.firstOrNull {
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
    DisposableEffect(Unit) {
        manager.discovery.discover()
        onDispose { manager.discovery.stopDiscovery() }
    }
    val visible = peers.filterNot { it.address in own.addresses }
    val connected = client?.token?.isNotEmpty() == true

    if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.titleSmall)
    val pending = queue
    if (pending != null) {
        val paused by pending.paused.collectAsStateWithLifecycle()
        LaunchedEffect(own.running, pending, paused, pending.reconnect, busy) {
            if (own.running && pending.reconnect && !paused && !busy) {
                delay(5000)
                if (queue === pending && !pending.paused.value) runTransfer { resume(pending, true) }
            }
        }
        TransferQueuePanel(pending, busy, paused,
            start = { runTransfer { resume(pending, false) } },
            cancel = { session.discardQueue(); message = "Очередь отменена" })
    }
    val canConnect = !busy && session.queueLoaded && pending == null
    Text("Устройства рядом", style = MaterialTheme.typography.titleMedium)
    if (visible.isEmpty()) {
        Text("Поиск устройств в Wi-Fi…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    visible.forEach { peer ->
        val name = peer.name.removePrefix("Мои файлы ").ifBlank { peer.name }
        FilledTonalButton(enabled = canConnect, onClick = { runTransfer { connect(name, peer.address) } }, modifier = Modifier.fillMaxWidth().tvRemoteFocus()) {
            Text(if (own.shared > 0) "Подготовить отправку на «$name»" else "Подключиться к «$name»")
        }
    }
    val manualShape = RoundedCornerShape(13.dp)
    FilledTonalButton(
        enabled = !busy,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .tvRemoteFocus(manualShape).nexusMaterial(manualShape, NexusLayer.Recess),
        shape = manualShape,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        onClick = { manual = !manual },
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (manual) "Скрыть ввод адреса" else "Ввести адрес", Modifier.weight(1f))
            Icon(if (manual) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowRight,
                contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
    if (manual) {
        OutlinedTextField(address, { address = it }, enabled = !busy, label = { Text("Адрес с экрана другого устройства") },
            placeholder = { Text("https://192.168.0.10:40000") }, singleLine = true, modifier = Modifier.fillMaxWidth().tvRemoteFocus())
        Button(enabled = canConnect && address.isNotBlank(), modifier = Modifier.tvRemoteFocus(), onClick = {
            runTransfer { connect(address.trim().removePrefix("https://").substringBefore(':'), address) }
        }) { Text("Подключиться") }
    }
    val peer = client
    if (connected && peer != null && !busy && receipts.isNotEmpty() &&
        own.fingerprint.isNotBlank() && !peer.pin.isNullOrBlank() && peer.pin != own.fingerprint) {
        VerifiedTransfers(connectedName, receipts) { selected ->
            runTransfer {
                message = "Проверяем оригиналы и копии на «$connectedName»…"
                val removed = manager.freeSpace(peer, selected)
                message = "Удалено оригиналов: $removed из ${selected.size}." +
                    if (removed < selected.size) " Остальные сохранены. Проверьте соединение и файлы на обоих устройствах." else ""
            }
        }
    }
    if (connected) {
        Text("Файлы на «$connectedName»", style = MaterialTheme.typography.titleMedium)
        if (files.isEmpty()) Text("На том устройстве ничего не выбрано для отправки.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        files.forEach { file ->
            OutlinedButton(enabled = !busy, onClick = {
                runTransfer { client!!.receive(file, manager) { message = it }; message = "«${file.optString("name")}» — в «Полученных файлах»" }
            }, modifier = Modifier.fillMaxWidth().tvRemoteFocus()) {
                Text("Скачать «${file.optString("name")}» (${formatSize(file.optLong("size"))})")
            }
        }
        Row {
            TextButton(enabled = !busy, onClick = { runTransfer { refreshFiles(client!!) } }) { Text("Обновить список") }
            if (own.shared > 0 && pending == null) TextButton(enabled = !busy, onClick = { runTransfer { prepare(client!!, connectedName) } }) { Text("Отправить выбранные (${own.shared})") }
        }
    }
    if (connected && peer != null && peer.trusted) RemoteFilesPanel(manager, peer, busy) { action -> runTransfer(action) }
    if (busy && pending?.running != true) OutlinedButton(onClick = {
        if (pending?.reconnect == true) pending.pause(true)
        job?.cancel(); client?.cancel(); message = "Отменено"
    }, modifier = Modifier.tvRemoteFocus()) { Text("Отменить") }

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
