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
    initialUncertain: List<TransferManager.Shared> = emptyList(),
) {
    val initialCount = items.size + initialUncertain.size
    var confirmedCount by mutableStateOf(0)
        private set
    var uncertain by mutableStateOf(initialUncertain)
        private set
    // A durable marker covers death between the server's commit and our ACK.
    private var committing: TransferManager.Shared? = null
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
        remoteFree = try { peer.api("/space", quickTimeoutMillis = 1800).getLong("free") }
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
        synchronized(this) {
            check(!running && !discarded && peer.pin == pin && session.client === peer && session.queue === this)
            running = true
        }
        reconnect = false
        failures = emptyMap()
        total = pending.sumOf { it.size }
        done = 0
        bytesPerSecond = 0
        var completed = 0L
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
                    }, beforeCommit = {
                        synchronized(this) {
                            check(!discarded && session.queue === this && session.client === peer)
                            committing = item
                        }
                        // Without a durable marker we cannot safely recover a
                        // persisted queue. Do not start the irreversible request.
                        check(save() && session.queue === this && session.client === peer &&
                            !synchronized(this) { discarded }) { "Не удалось сохранить состояние отправки" }
                    }) { session.message = it }
                    synchronized(this) {
                        pending = pending.filterNot { it === item }
                        committing = null
                        active = null
                        confirmedCount++
                    }
                    // Synchronous, reference-identity cleanup. Never clears a newer
                    // selection, connection, or the user's source file.
                    manager.detachOutgoingSelection(item)
                    completed += item.size
                    done = completed
                    verified.add(receipt)
                    if (session.client === peer) session.receipts = verified.toList()
                    save()
                    runCatching { manager.history.sent(item, device, true) }
                } catch (e: DeliveryUncertainException) {
                    synchronized(this) {
                        pending = pending.filterNot { it === item }
                        if (uncertain.none { it === item }) uncertain = uncertain + item
                        committing = null
                    }
                    manager.detachOutgoingSelection(item)
                    save()
                    session.message = "Результат отправки не подтверждён"
                    currentCoroutineContext().ensureActive()
                    // Other unstarted items remain pending for an explicit retry.
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (item.file.canRead()) throw e
                    failures += item to "Не удалось прочитать оригинал"
                } catch (e: Exception) {
                    failures += item to (e.message ?: "Не удалось отправить")
                } finally {
                    // A failure before the first POST is retryable; an attempted
                    // commit was already classified and retained above.
                    synchronized(this) {
                        if (committing === item) committing = null
                        active = null
                    }
                }
            }
            session.message = when {
                uncertain.isNotEmpty() -> "Результат отправки не подтверждён"
                pending.isNotEmpty() -> "Отправлено: $confirmedCount из $initialCount"
                else -> "Отправлено: $confirmedCount"
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            reconnect = trusted
            session.message = "Связь прервалась. Повторите отправку."
        } finally {
            try {
                if (session.client === peer && session.queue === this) {
                    val counts = verified.groupingBy { it.key }.eachCount()
                    session.receipts = verified.filter { r -> counts[r.key] == 1 }
                        .distinctBy { it.item.file.absolutePath }
                }
                save()
            } finally {
                synchronized(this) { running = false }
            }
        }
    }

    fun save(): Boolean = synchronized(storageLock) {
        if (session.queue !== this || synchronized(this) { discarded }) return@synchronized false
        // AtomicFile.failWrite retains the last valid marker. Never delete that
        // evidence on a write failure: a successful POST may have preceded it.
        storageError = runCatching { writeQueue() }.isFailure
        !storageError
    }

    private fun writeQueue() {
        val file = storage(context)
        val (rows, unknown) = synchronized(this) {
            if (!trusted) emptyList<TransferManager.Shared>() to emptyList<TransferManager.Shared>()
            else pending.filterNot { it === committing } to
                (uncertain + listOfNotNull(committing)).distinctBy { it.file.absolutePath }
        }
        fun encode(items: List<TransferManager.Shared>, includeTemporary: Boolean = false): JSONArray = JSONArray().apply {
            for (item in items) {
                if (!includeTemporary && item.file.toPath().startsWith(context.cacheDir.toPath())) continue
                put(JSONObject().put("path", item.file.absolutePath).put("name", item.name)
                    .put("size", item.size).put("modified", item.modified).put("hash", item.hash))
            }
        }
        val list = encode(rows)
        // Preserve only uncertainty metadata for staged URIs. Their temporary
        // bytes are not retained/restored or treated as authority to retry/delete.
        val unknownList = encode(unknown, includeTemporary = true)
        if (list.length() + unknownList.length() == 0) {
            file.delete()
            check(!file.baseFile.exists()) { "Не удалось очистить сохранённую очередь" }
            return
        }
        val json = JSONObject().put("device", device).put("address", address).put("pin", pin)
            .put("format", 2).put("auto", false).put("files", list).put("uncertain", unknownList)
        val encoded = json.toString().toByteArray()
        val stream = file.startWrite()
        try {
            stream.write(encoded)
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        // AtomicFile.finishWrite is void on Android; require the exact persisted
        // bytes before treating the state as a durable commit boundary.
        check(file.readFully().contentEquals(encoded)) { "Сохранённая очередь не подтверждена" }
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
                fun decode(rows: JSONArray): List<TransferManager.Shared> {
                    require(rows.length() <= 1000)
                    return List(rows.length()) { i ->
                        val row = rows.getJSONObject(i)
                        TransferManager.Shared(File(row.getString("path")), row.getString("name"),
                            row.getLong("size"), row.getLong("modified"), row.getString("hash"))
                    }
                }
                val items = decode(json.getJSONArray("files"))
                // Legacy records cannot prove whether their active item was
                // already committed. Keep them visible as uncertain, not retryable.
                val knownFormat = json.optInt("format") == 2
                val unknown = if (knownFormat) decode(json.optJSONArray("uncertain") ?: JSONArray()) else items
                val known = if (knownFormat) items else emptyList()
                require(known.size + unknown.size in 1..1000)
                TransferQueue(context.applicationContext, session, json.getString("device"), json.getString("address"),
                    json.getString("pin"), true, known, restored = true, initialUncertain = unknown).apply {
                    reconnect = false
                    paused.value = true
                }
            }.getOrNull()
        }
    }
}
