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
 * Only opaque receipt IDs are persisted for positive delivery reconciliation;
 * no session credential, cached content or permission to delete is persisted. */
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
    initialUncertainKeys: Map<String, String> = emptyMap(),
) {
    val initialCount = items.size + initialUncertain.size
    var confirmedCount by mutableStateOf(0)
        private set
    var uncertain by mutableStateOf(initialUncertain)
        private set
    // A durable marker covers death between the server's commit and our ACK.
    private var committing: TransferManager.Shared? = null
    private var committingKey: String? = null
    private val uncertainKeys = initialUncertainKeys.toMutableMap()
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

    /** An in-memory queue is armed by an explicit send/continue. Restored queues
     * remain paused until that action; no persisted auto-send grant is added. */
    internal fun canRetryNetwork(): Boolean = synchronized(this) {
        trusted && !discarded && !paused.value && !running && !storageError &&
            pending.isNotEmpty() && uncertain.isEmpty() && committing == null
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
    /** Reconcile only exact positive receipts on the same freshly authorized
     * destination. Missing evidence is never permission to re-offer a file. */
    suspend fun reconcileUncertain(manager: TransferManager, peer: TransferClient) {
        val unknown = synchronized(this) {
            check(!running && !discarded && peer.pin == pin &&
                session.client === peer && session.queue === this)
            if (!trusted || !peer.trusted) return
            uncertain.mapNotNull { item ->
                uncertainKeys[item.file.absolutePath]?.let { item to it }
            }
        }
        for ((item, key) in unknown) {
            currentCoroutineContext().ensureActive()
            val receipt = peer.reconcileReceipt(item, key) ?: continue
            synchronized(this) {
                check(!discarded && session.client === peer && session.queue === this)
                uncertain = uncertain.filterNot { it === item }
                uncertainKeys.remove(item.file.absolutePath)
                confirmedCount++
            }
            manager.detachOutgoingSelection(item)
            // Do not turn persisted reconciliation evidence into permission to
            // delete an original. Freshly sent, locally verified files retain
            // their existing separate explicit free-space workflow.
            save()
            runCatching { manager.history.sent(item, device, true) }
        }
    }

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
                    }, beforeCommit = { receiptId ->
                        synchronized(this) {
                            check(!discarded && session.queue === this && session.client === peer)
                            committing = item
                            committingKey = receiptId
                        }
                        // Without a durable marker we cannot safely recover a
                        // persisted queue. Do not start the irreversible request.
                        check(save() && session.queue === this && session.client === peer &&
                            !synchronized(this) { discarded }) { "Не удалось сохранить состояние отправки" }
                    }) { session.message = it }
                    synchronized(this) {
                        pending = pending.filterNot { it === item }
                        committing = null
                        committingKey = null
                        uncertainKeys.remove(item.file.absolutePath)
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
                        (e.receiptId ?: committingKey)?.let { uncertainKeys[item.file.absolutePath] = it }
                        committing = null
                        committingKey = null
                    }
                    manager.detachOutgoingSelection(item)
                    save()
                    session.message = "Результат отправки не подтверждён"
                    currentCoroutineContext().ensureActive()
                    // A fresh authenticated session may reconcile exact
                    // committed receipts, but unresolved files remain uncertain.
                    if (e.sessionExpired) throw TransferSessionExpiredException(e)
                    break
                } catch (e: TransferSessionExpiredException) {
                    throw e
                } catch (e: TransferAuthorizationRequiredException) {
                    throw e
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
                        if (committing === item) { committing = null; committingKey = null }
                        active = null
                    }
                }
            }
            session.message = when {
                uncertain.isNotEmpty() -> "Результат отправки не подтверждён"
                pending.isNotEmpty() -> "Отправлено: $confirmedCount из $initialCount"
                else -> "Отправлено: $confirmedCount"
            }
        } catch (e: TransferSessionExpiredException) {
            currentCoroutineContext().ensureActive()
            reconnect = trusted
            session.message = "Восстанавливаем соединение"
            throw e
        } catch (e: TransferAuthorizationRequiredException) {
            currentCoroutineContext().ensureActive()
            reconnect = trusted
            session.message = "Доступ отозван. Подключите устройство заново."
            throw e
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            reconnect = trusted
            session.message = "Связь прервалась. Восстанавливаем соединение…"
            throw e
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
        val (rows, unknown, keys) = synchronized(this) {
            if (!trusted) Triple(emptyList<TransferManager.Shared>(), emptyList<TransferManager.Shared>(), emptyMap<String, String>())
            else Triple(pending.filterNot { it === committing },
                (uncertain + listOfNotNull(committing)).distinctBy { it.file.absolutePath },
                uncertainKeys.toMutableMap().apply {
                    val path = committing?.file?.absolutePath
                    val key = committingKey
                    if (path != null && key != null) put(path, key)
                })
        }
        fun encode(items: List<TransferManager.Shared>, includeTemporary: Boolean = false): JSONArray = JSONArray().apply {
            for (item in items) {
                if (!includeTemporary && item.file.toPath().startsWith(context.cacheDir.toPath())) continue
                val row = JSONObject().put("path", item.file.absolutePath).put("name", item.name)
                    .put("size", item.size).put("modified", item.modified).put("hash", item.hash)
                if (includeTemporary) keys[item.file.absolutePath]?.let { row.put("receiptId", it) }
                put(row)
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
                val uncertaintyRows = json.optJSONArray("uncertain") ?: JSONArray()
                val unknown = if (knownFormat) decode(uncertaintyRows) else items
                val known = if (knownFormat) items else emptyList()
                val keys = if (knownFormat) (0 until uncertaintyRows.length()).mapNotNull { i ->
                    val row = uncertaintyRows.getJSONObject(i)
                    row.optString("receiptId").takeIf { it.matches(Regex("[a-f0-9]{64}")) }
                        ?.let { row.getString("path") to it }
                }.toMap() else emptyMap()
                require(known.size + unknown.size in 1..1000)
                TransferQueue(context.applicationContext, session, json.getString("device"), json.getString("address"),
                    json.getString("pin"), true, known, restored = true, initialUncertain = unknown, initialUncertainKeys = keys).apply {
                    reconnect = false
                    paused.value = true
                }
            }.getOrNull()
        }
    }
}
