package io.personal.filemanager.ui.transfer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.transfer.TransferClient
import io.personal.filemanager.data.transfer.TransferManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

@Composable
internal fun RemoteFilesPanel(
    manager: TransferManager,
    peer: TransferClient,
    busy: Boolean,
    launch: (suspend () -> Unit) -> Unit,
) {
    val session = manager.peerSession
    var page by remember(peer) { mutableStateOf<JSONObject?>(null) }
    var pending by remember(peer) { mutableStateOf<JSONObject?>(null) }
    var history by remember(peer) { mutableStateOf(emptyList<Int>()) }
    val path = page?.getString("path").orEmpty()
    val root = page?.getString("root").orEmpty()
    val label = if (path.isEmpty()) root else "$root/$path"
    val device = session.connectedName

    suspend fun load(folder: String, offsets: List<Int> = emptyList()) {
        val request = JSONObject().put("path", folder).put("offset", offsets.lastOrNull() ?: 0)
        val result = peer.api("/remote/list", "POST", request)
        currentCoroutineContext().ensureActive()
        history = offsets
        page = result
    }

    suspend fun prepare(row: JSONObject): JSONObject {
        session.message = "Проверяем «${row.getString("name")}» на «$device»…"
        val file = peer.api("/remote/file", "POST", JSONObject().put("id", row.getString("id")))
        currentCoroutineContext().ensureActive()
        check(file.getString("name") == row.getString("name") && file.getString("id") == row.getString("id") &&
            file.getLong("size") == row.getLong("size") && file.getString("sha256").matches(Regex("[0-9a-f]{64}"))) {
            "Файл изменился. Обновите список"
        }
        session.message = ""
        return file
    }

    Text("Управление файлами на «$device»", style = MaterialTheme.typography.titleMedium)
    if (page == null) {
        Text("На другом устройстве откройте «Дополнительно» → «Доступ с телефона», выберите код ${peer.sessionCode} и разрешите доступ к папке.",
            style = MaterialTheme.typography.bodySmall)
        OutlinedButton(enabled = !busy, onClick = {
            launch { load(""); session.message = "" }
        }) { Text("Открыть папку") }
        return
    }

    Text(label)
    Row {
        if (path.isNotEmpty()) TextButton(enabled = !busy, onClick = {
            launch { load(path.substringBeforeLast('/', "")) }
        }) { Text("Вверх") }
        TextButton(enabled = !busy, onClick = {
            launch { load(path, history); session.message = "" }
        }) { Text("Обновить") }
        TextButton(enabled = !busy, onClick = { page = null; pending = null }) { Text("Скрыть") }
    }
    val rows = remember(page) {
        val array = page!!.getJSONArray("items")
        List(array.length()) { array.getJSONObject(it) }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(page) { listState.scrollToItem(0) }
    if (rows.isEmpty()) Text("Нет доступных файлов")
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), state = listState) {
        items(rows) { row ->
            val name = row.getString("name")
            if (row.getBoolean("directory")) {
                OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                    launch { load(if (path.isEmpty()) name else "$path/$name") }
                }) { Text("Папка · $name") }
            } else {
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text("$name · ${formatSize(row.getLong("size"))}")
                    Row {
                        TextButton(enabled = !busy, onClick = {
                            launch {
                                val file = prepare(row)
                                peer.receive(file, manager) { session.message = it }
                            }
                        }) { Text("Скачать") }
                        TextButton(enabled = !busy, onClick = {
                            launch { pending = prepare(row) }
                        }) { Text("Удалить на устройстве", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
    val next = page!!.getInt("next")
    Row {
        if (history.isNotEmpty()) TextButton(enabled = !busy, onClick = {
            launch { load(path, history.dropLast(1)) }
        }) { Text("Предыдущие") }
        if (next >= 0) TextButton(enabled = !busy, onClick = {
            launch { load(path, history + next) }
        }) { Text("Следующие") }
    }
    val file = pending ?: return
    AlertDialog(
        onDismissRequest = { pending = null },
        title = { Text("Удалить файл на «$device»?") },
        text = {
            Text("$label/${file.getString("name")}\n${formatSize(file.getLong("size"))}\n\n" +
                "Файл будет удалён с другого устройства без возможности восстановления.",
                Modifier.verticalScroll(rememberScrollState()))
        },
        dismissButton = { TextButton(onClick = { pending = null }) { Text("Отмена") } },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                pending = null
                launch {
                    val request = JSONObject().put("id", file.getString("id"))
                        .put("sha256", file.getString("sha256")).put("confirmed", true)
                    currentCoroutineContext().ensureActive()
                    page = null
                    try {
                        check(peer.api("/remote/delete", "POST", request).getBoolean("deleted"))
                    } catch (_: java.io.IOException) {
                        session.message = "Ответ не получен. Проверьте, остался ли файл на другом устройстве."
                        return@launch
                    }
                    session.message = "На «$device» удалён файл «${file.getString("name")}»"
                    try { load(path, history) }
                    catch (_: java.io.IOException) { session.message += ". Не удалось обновить список" }
                }
            }) { Text("Удалить навсегда", color = MaterialTheme.colorScheme.error) }
        },
    )
}
