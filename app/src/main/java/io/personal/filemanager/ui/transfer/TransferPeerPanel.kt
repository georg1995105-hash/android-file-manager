package io.personal.filemanager.ui.transfer

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.*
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
import kotlinx.coroutines.*
import org.json.JSONObject

/** Найденные устройства: одно нажатие — подключиться и сразу отправить выбранное; затем можно скачать их файлы. */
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
    fun launch(action: suspend () -> Unit) {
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
    suspend fun sendSelected(peer: TransferClient, name: String) {
        receipts = emptyList()
        val selected = manager.selectedFiles()
        if (selected.isEmpty()) return
        peer.beginBatch()
        val verified = mutableListOf<TransferReceipt>()
        try {
            selected.forEachIndexed { i, item ->
                val receipt = peer.send(item) { message = "${i + 1} из ${selected.size}: $it" }
                if (receipt != null) verified.add(receipt)
            }
        } finally {
            // Сохраняем также подтверждения файлов, успевших дойти до обрыва связи.
            if (client === peer && currentCoroutineContext().isActive) {
                val shared = manager.selectedFiles()
                val counts = verified.groupingBy { it.key }.eachCount()
                receipts = verified.filter { receipt -> counts[receipt.key] == 1 && shared.any { it === receipt.item } }
                    .distinctBy { it.item.file.absolutePath }
            }
        }
        message = "Отправлено на «$name»: ${selected.size}"
    }
    suspend fun connect(name: String, rawAddress: String) {
        receipts = emptyList()
        message = "Подключение к «$name»…"
        val probe = TransferClient(rawAddress)
        val fingerprint = probe.inspect()
        currentCoroutineContext().ensureActive()
        // Первое подключение запоминает сертификат устройства; если у того же устройства он сменился — останавливаемся.
        val known = prefs.getString(name, null)
        if (known != null && known != fingerprint) {
            error("Сертификат «$name» изменился. Если приложение там переустанавливали — нажмите «Забыть устройства» и подключитесь снова.")
        }
        val peer = TransferClient(probe.base, fingerprint)
        client = peer; connectedName = name; files = emptyList()
        message = "Подключение к «$name»…"
        peer.pair("", Build.MODEL)
        prefs.edit().putString(name, fingerprint).apply()
        message = "Подключено к «$name»"
        sendSelected(peer, name)
        refreshFiles(peer)
    }
    DisposableEffect(Unit) {
        manager.discovery.discover()
        onDispose { manager.discovery.stopDiscovery() }
    }
    val visible = peers.filterNot { it.address in own.addresses }
    val connected = client?.token?.isNotEmpty() == true

    Text("Устройства рядом", style = MaterialTheme.typography.titleLarge)
    if (visible.isEmpty()) {
        Text("Поиск устройств в Wi-Fi…", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    visible.forEach { peer ->
        val name = peer.name.removePrefix("Мои файлы ").ifBlank { peer.name }
        Button(enabled = !busy, onClick = { launch { connect(name, peer.address) } }, modifier = Modifier.fillMaxWidth()) {
            Text(if (own.shared > 0) "Отправить на «$name»" else "Подключиться к «$name»")
        }
    }
    TextButton(enabled = !busy, onClick = { manual = !manual }) { Text(if (manual) "Скрыть ввод адреса" else "Ввести адрес") }
    if (manual) {
        OutlinedTextField(address, { address = it }, enabled = !busy, label = { Text("Адрес с экрана другого устройства") },
            placeholder = { Text("https://192.168.0.10:40000") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(enabled = !busy && address.isNotBlank(), onClick = {
            launch { connect(address.trim().removePrefix("https://").substringBefore(':'), address) }
        }) { Text("Подключиться") }
    }
    val peer = client
    if (connected && peer != null && !busy && receipts.isNotEmpty() &&
        own.fingerprint.isNotBlank() && !peer.pin.isNullOrBlank() && peer.pin != own.fingerprint) {
        VerifiedTransfers(connectedName, receipts) { selected ->
            launch {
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
                launch { client!!.receive(file, manager) { message = it }; message = "«${file.optString("name")}» — в «Полученных файлах»" }
            }, modifier = Modifier.fillMaxWidth()) {
                Text("Скачать «${file.optString("name")}» (${formatSize(file.optLong("size"))})")
            }
        }
        Row {
            TextButton(enabled = !busy, onClick = { launch { refreshFiles(client!!) } }) { Text("Обновить список") }
            if (own.shared > 0) TextButton(enabled = !busy, onClick = { launch { sendSelected(client!!, connectedName) } }) { Text("Отправить выбранные (${own.shared})") }
        }
    }
    if (busy) OutlinedButton(onClick = { job?.cancel(); client?.cancel(); message = "Отменено" }) { Text("Отменить") }
    if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.titleSmall)
    if (prefs.all.isNotEmpty()) {
        TextButton(enabled = !busy, onClick = {
            session.cancel()
            prefs.edit().clear().apply()
            message = "Запомненные устройства забыты"
        }) { Text("Забыть устройства") }
    }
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
                Modifier.fillMaxWidth().toggleable(checked, enabled = receipt.item.canDelete, role = Role.Checkbox) {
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
    OutlinedButton(onClick = { confirming = true }, enabled = selected.isNotEmpty()) {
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
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Отмена") } },
        confirmButton = {
            TextButton(onClick = {
                confirming = false
                onConfirm(selected)
            }) { Text("Удалить навсегда", color = MaterialTheme.colorScheme.error) }
        },
    )
}
