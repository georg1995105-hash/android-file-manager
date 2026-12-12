package io.personal.filemanager.ui.transfer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.transfer.TransferQueue
import io.personal.filemanager.ui.components.tvRemoteFocus

@Composable
internal fun TransferQueuePanel(
    queue: TransferQueue,
    busy: Boolean,
    paused: Boolean,
    start: () -> Unit,
    cancel: () -> Unit,
) {
    val items = queue.pending
    val size = items.sumOf { it.size }
    Text("Очередь на «${queue.device}» · ${items.size} · ${formatSize(size)}", style = MaterialTheme.typography.titleMedium)
    if (queue.storageError) Text("Не удалось сохранить очередь для перезапуска", color = MaterialTheme.colorScheme.error)
    if (queue.restored) Text("Очередь восстановлена. Перед отправкой проверим оригиналы.")
    if (!queue.trusted) Text("Для разового подключения очередь хранится до закрытия приложения.")
    else if (queue.hasTemporaryFiles) Text("После перезапуска временные копии нужно будет выбрать заново.")
    if (queue.localFree >= 0) {
        Text("Свободно здесь: ${formatSize(queue.localFree)} · У получателя: ${formatSize(queue.remoteFree)}")
        if (queue.remoteFree in 0 until size && !queue.running) {
            Text("У получателя может не хватить места", color = MaterialTheme.colorScheme.error)
        }
    }
    if (queue.running) {
        val total = queue.total
        val ratio = if (total > 0) (queue.done.toFloat() / total).coerceIn(0f, 1f) else 0f
        val speed = queue.bytesPerSecond
        LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
        Text("${(ratio * 100).toInt()}% · ${formatSize(queue.done)} из ${formatSize(total)}")
        if (paused) Text("Пауза") else if (speed > 0) {
            val seconds = ((total - queue.done).coerceAtLeast(0) + speed - 1) / speed
            Text("${formatSize(speed)}/с · Осталось около ${seconds / 60} мин ${seconds % 60} с")
        }
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
        itemsIndexed(items, key = { _, entry -> entry.file.absolutePath }) { index, item ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${index + 1}. ${item.name} · ${formatSize(item.size)}")
                    queue.failures[item]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                if (items.size > 1) {
                    for (step in listOf(-1, 1)) {
                        val to = index + step
                        TextButton(
                            onClick = { queue.move(item, step) },
                            enabled = to in items.indices && queue.active != item && items[to] != queue.active,
                            modifier = Modifier.tvRemoteFocus(),
                        ) { Text(if (step < 0) "Выше" else "Ниже") }
                    }
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (queue.running || (queue.reconnect && !paused)) {
            Button(onClick = { queue.pause(!paused) }, modifier = Modifier.tvRemoteFocus()) {
                Text(if (paused) "Продолжить" else "Пауза")
            }
        } else {
            Button(onClick = start, enabled = !busy, modifier = Modifier.tvRemoteFocus()) {
                Text(when {
                    queue.failures.isNotEmpty() -> "Повторить ошибки"
                    paused || queue.restored -> "Продолжить"
                    else -> "Начать передачу"
                })
            }
        }
        TextButton(onClick = cancel, modifier = Modifier.tvRemoteFocus()) { Text("Отменить очередь") }
    }
}
