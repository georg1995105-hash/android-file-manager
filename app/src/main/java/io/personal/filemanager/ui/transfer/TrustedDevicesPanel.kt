package io.personal.filemanager.ui.transfer

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.filemanager.data.transfer.TransferManager
import io.personal.filemanager.ui.components.tvRemoteFocus
import io.personal.filemanager.ui.isTelevisionUi
import java.io.File
import kotlinx.coroutines.*

@Composable
internal fun TrustedDevicesPanel(manager: TransferManager) {
    val isTv = isTelevisionUi()
    val connected by manager.access.connected.collectAsStateWithLifecycle()
    val state by manager.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<File?>(null) }
    var forget by remember { mutableStateOf(false) }
    if (connected.isNotEmpty()) {
        Text("Доступ с телефона", style = MaterialTheme.typography.titleLarge)
        for (device in connected) {
            Text("«${device.name}» · " + (device.folder ?: "Только передача"))
            val label = if (device.folder == null) "Выбрать папку для управления" else "Закрыть доступ к папке"
            val action = {
                if (device.folder == null) picking = device.id
                else manager.access.manage(device.id, null, manager::rescan)
                Unit
            }
            if (isTv) TransferMenuAction(label, true, action)
            else OutlinedButton(modifier = Modifier.fillMaxWidth().tvRemoteFocus(), onClick = action) { Text(label) }
        }
    }
    val device = connected.firstOrNull { it.id == picking }
    val folder = selected
    fun dismiss() { picking = null; selected = null }
    if (device != null) {
        if (folder == null) AccessFolderDialog({ selected = it }, ::dismiss)
        else AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text("Разрешить управление файлами?") },
            text = { Text("«${device.name}» сможет просматривать, скачивать и удалять файлы в папке ${folder.path} и её подпапках. Удаление подтверждается на телефоне. Доступ действует до окончания сеанса.") },
            dismissButton = { TextButton(onClick = ::dismiss) { Text("Отмена") } },
            confirmButton = { Button(onClick = {
                dismiss()
                scope.launch(Dispatchers.IO) {
                    runCatching { manager.access.manage(device.id, folder, manager::rescan) }
                        .onFailure { manager.message("Папка недоступна") }
                }
            }) { Text("Разрешить") } },
        )
    }
    if (state.running || manager.access.hasKnown() || manager.peerSession.client != null) {
        if (isTv) TransferMenuAction("Забыть устройства", true, { forget = true })
        else TextButton(onClick = { forget = true }, modifier = Modifier.tvRemoteFocus()) { Text("Забыть устройства") }
    }
    if (forget) AlertDialog(
        onDismissRequest = { forget = false },
        title = { Text("Забыть все устройства?") },
        text = { Text("Доступ к файлам закроется. Очередь отправки будет отменена. Для следующего подключения понадобится подтверждение.") },
        dismissButton = {
            if (isTv) TransferMenuAction("Отмена", true, { forget = false }, fullWidth = false)
            else TextButton(onClick = { forget = false }) { Text("Отмена") }
        },
        confirmButton = {
            if (isTv) TransferMenuAction("Отключить и забыть", true,
                { forget = false; manager.forgetDevices() }, fullWidth = false)
            else Button(onClick = { forget = false; manager.forgetDevices() }) { Text("Отключить и забыть") }
        },
    )
}
