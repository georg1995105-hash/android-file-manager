package io.personal.filemanager.data.transfer

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Only a trusted destination and real local files can survive process death.
 * No token, receipt, cached content or permission to delete is persisted. */
internal class TransferQueue(
    private val context: Context,
    private val session: TransferPeerSession,
    val device: String,
    val address: String,
    val pin: String,
    val trusted: Boolean,
    items: List<TransferManager.Shared>,
    val restored: Boolean = false,
) {
    var pending by mutableStateOf(items)
        private set
    var failures by mutableStateOf(emptyMap<TransferManager.Shared, String>())
        private set
    var active by mutableStateOf<TransferManager.Shared?>(null)
        private set
    val paused = MutableStateFlow(false)
    var running by mutableStateOf(false)
    var reconnect by mutableStateOf(false)
    var localFree by mutableStateOf(-1L)
    var remoteFree by mutableStateOf(-1L)
    var done by mutableStateOf(0L)
    var total by mutableStateOf(items.sumOf { it.size })
    var bytesPerSecond by mutableStateOf(0L)
    val hasTemporaryFiles = items.any { it.file.toPath().startsWith(context.cacheDir.toPath()) }
    private var discarded = false
    private var firstByte = 0L
    private var started = 0L
    var storageError by mutableStateOf(false)
        private set

    fun measure(peer: TransferClient, manager: TransferManager) {
        check(peer.pin == pin)
        val root = manager.receivedDirectory
        localFree = (if (root.exists()) root else root.parentFile)?.usableSpace ?: -1
        remoteFree = try { peer.api("/space").getLong("free") }
        catch (e: IllegalArgumentException) { if (trusted) throw e else -1L }
    }

    private fun saveLater() {
        session.scope.launch(Dispatchers.IO) { save() }
    }

    fun move(item: TransferManager.Shared, delta: Int) {
        synchronized(this) {
            val from = pending.indexOf(item)
            val to = from + delta
            if (from < 0 || to !in pending.indices || active == item || pending[to] == active) return
            pending = pending.toMutableList().apply { add(to, removeAt(from)) }
        }
        saveLater()
    }

    fun pause(value: Boolean) {
        paused.value = value
        saveLater()
    }

    fun discard() {
        synchronized(this) { discarded = true; reconnect = false }
    }

    private suspend fun checkpoint() {
        currentCoroutineContext().ensureActive()
        if (paused.value) {
            paused.first { !it }
            started = 0L
        }
        currentCoroutineContext().ensureActive()
        if (synchronized(this) { discarded }) throw CancellationException()
    }

    /** Called on I/O. The active row stays in the persisted queue until finish succeeds. */
    suspend fun send(manager: TransferManager, peer: TransferClient) {
        check(peer.pin == pin && session.client === peer && session.queue === this)
        reconnect = false
        running = true
        failures = emptyMap()
        total = pending.sumOf { it.size }
        done = 0
        bytesPerSecond = 0
        var completed = 0L
        val initial = pending.size
        val verified = session.receipts.toMutableList()
        try {
            save()
            checkpoint()
            peer.beginBatch()
            while (true) {
                checkpoint()
                val item = synchronized(this) {
                    pending.firstOrNull { it !in failures }?.also { active = it }
                } ?: break
                session.message = "Отправляем ${item.name}"
                started = 0
                try {
                    if (restored || trusted && !item.canDelete) {
                        val job = currentCoroutineContext()
                        check((!restored || item.file.stamp() != null) && item.file.length() == item.size &&
                            item.file.lastModified() == item.modified &&
                            try { fileHashes(item.file) { job.ensureActive() }.first == item.hash }
                            catch (_: IOException) { false }) {
                            "Оригинал изменился или недоступен"
                        }
                    }
                    checkpoint()
                    val receipt = peer.send(item, checkpoint = ::checkpoint, onBytes = { bytes ->
                        val now = SystemClock.elapsedRealtime()
                        if (started == 0L) { started = now; firstByte = bytes }
                        done = completed + bytes
                        if (now > started) bytesPerSecond = ((bytes - firstByte) * 1000 / (now - started)).coerceAtLeast(0)
                    }) { session.message = it }
                    synchronized(this) {
                        pending = pending.filterNot { it === item }
                        active = null
                    }
                    completed += item.size
                    done = completed
                    if (receipt != null) verified.add(receipt)
                    save()
                    runCatching { manager.history.sent(item, device, receipt != null) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (item.file.canRead()) throw e
                    failures += item to "Не удалось прочитать оригинал"
                } catch (e: Exception) {
                    failures += item to (e.message ?: "Не удалось отправить")
                } finally {
                    active = null
                }
            }
            session.message = "Отправлено на «$device»: ${initial - pending.size} из $initial"
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            reconnect = trusted
            session.message = if (trusted) "Связь прервалась. Ждём «$device»…" else "Связь прервалась. Повторите отправку."
        } finally {
            running = false
            if (session.client === peer && currentCoroutineContext().isActive) {
                val shared = manager.selectedFiles()
                val counts = verified.groupingBy { it.key }.eachCount()
                session.receipts = verified.filter { r -> counts[r.key] == 1 && shared.any { it === r.item } }
                    .distinctBy { it.item.file.absolutePath }
            }
            save()
        }
    }

    fun save(): Unit = synchronized(storageLock) {
        if (session.queue !== this || synchronized(this) { discarded }) return@synchronized
        storageError = runCatching { writeQueue() }.isFailure
        if (storageError) runCatching { storage(context).delete() }
    }

    private fun writeQueue() {
        val file = storage(context)
        val rows = if (!trusted) emptyList() else pending
        val list = JSONArray()
        for (item in rows) {
            if (item.file.toPath().startsWith(context.cacheDir.toPath())) continue
            list.put(JSONObject().put("path", item.file.absolutePath).put("name", item.name)
                .put("size", item.size).put("modified", item.modified).put("hash", item.hash))
        }
        if (list.length() == 0) {
            file.delete()
            return
        }
        val json = JSONObject().put("device", device).put("address", address).put("pin", pin)
            .put("auto", (running || reconnect) && !paused.value).put("files", list)
        val stream = file.startWrite()
        try {
            stream.write(json.toString().toByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    companion object {
        private val storageLock = Any()
        private fun storage(context: Context) = AtomicFile(File(context.noBackupFilesDir, "transfer-queue.json"))
        fun clearIfIdle(context: Context, session: TransferPeerSession) = synchronized(storageLock) {
            if (session.queue == null) storage(context).delete()
        }
        fun load(context: Context, session: TransferPeerSession): TransferQueue? = synchronized(storageLock) {
            runCatching {
                val json = JSONObject(storage(context).readFully().toString(Charsets.UTF_8))
                val rows = json.getJSONArray("files")
                require(rows.length() in 1..1000)
                val items = List(rows.length()) { i ->
                    val row = rows.getJSONObject(i)
                    TransferManager.Shared(File(row.getString("path")), row.getString("name"),
                        row.getLong("size"), row.getLong("modified"), row.getString("hash"))
                }
                TransferQueue(context.applicationContext, session, json.getString("device"), json.getString("address"),
                    json.getString("pin"), true, items, restored = true).apply {
                    reconnect = json.optBoolean("auto")
                    paused.value = !reconnect
                }
            }.getOrNull()
        }
    }
}
