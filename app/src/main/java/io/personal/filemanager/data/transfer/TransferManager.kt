package io.personal.filemanager.data.transfer

import kotlinx.coroutines.flow.collect
import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.json.JSONArray
import java.io.*
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

class TransferManager(private val context: Context) {
    data class Approval(val id: String, val description: String)
    data class ReceiveActivity(val id: String, val name: String, val bytes: Long, val total: Long, val peer: String)
    data class ReceiveNotice(val id: Long, val text: String)
    /** [addresses] — HTTPS для приложения; [browserAddresses] — обычный HTTP для браузера по QR (без предупреждения о сертификате). */
    data class State(val running: Boolean = false, val addresses: List<String> = emptyList(), val browserAddresses: List<String> = emptyList(), val code: String = "",
        val fingerprint: String = "", val approvals: List<Approval> = emptyList(), val message: String = "",
        val shared: Int = 0, val progress: String = "",
        val receiving: List<ReceiveActivity> = emptyList(), val receiveNotice: ReceiveNotice? = null)
    val discovery = TransferDiscovery(context)
    internal val peerSession = TransferPeerSession(context.applicationContext)
    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val random = SecureRandom()
    private var server: LocalHttpsServer? = null
    private var browserServer: LocalHttpsServer? = null
    private val lock = Any()
    internal val history by lazy { TransferHistory(context) }
    internal val access = TransferAccess(context)
    private val partials = TransferPartials(context)
    private val receiptLedger = TransferReceiptLedger(context)
    private data class Upload(val owner: String, val name: String, val size: Long, val hash: String, val batch: String,
        val native: Boolean, val resume: String?, val peer: String, val identity: String?, var saved: File? = null,
        @Volatile var receiver: IncomingTransfer? = null, @Volatile var done: Boolean = false,
        @Volatile var cancelled: Boolean = false, @Volatile var receivedBytes: Long = 0, var finishedAt: Long = 0)
    data class Shared(val file: File, val name: String, val size: Long, val modified: Long, val hash: String) {
        internal var original: FileStamp? = null
        internal var sourceUri: String = ""
        val canDelete get() = original != null
        internal fun unchanged() = canDelete && file.length() == size && file.lastModified() == modified &&
            file.stamp() == original
    }
    private val batches = ConcurrentHashMap<String, String>()
    private val uploads = ConcurrentHashMap<String, Upload>()
    private val shared = ConcurrentHashMap<String, Shared>()
    private val tickets = ConcurrentHashMap<String, Pair<String, String>>()
    private var attempts = 0
    private var window = 0L
    private var codeExpires = 0L
    private var generation = 0L
    private var shareGeneration = 0L
    private var shareJob: Job? = null
    private var publishedSelection: Long? = null
    private var receiveNoticeSequence = 0L
    val receivedDirectory: File get() = history.directory.value
    /** Недокачанное лежит рядом с итоговой папкой (та же файловая система — атомарный перенос), скрыто точкой. */
    val stagingDirectory: File get() = File(receivedDirectory, ".staging")
    private fun id() = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    private fun now() = android.os.SystemClock.elapsedRealtime()
    private fun update(block: (State) -> State) = synchronized(lock) { mutable.value = block(mutable.value) }
    fun message(text: String) = update { it.copy(message = text) }
    fun acknowledgeReceiveNotice(id: Long) = update {
        if (it.receiveNotice?.id == id) it.copy(receiveNotice = null) else it
    }
    private fun refreshReceiving(noticeText: String? = null) {
        val notice = synchronized(lock) {
            val current = uploads.entries.mapNotNull { (key, upload) ->
                if (upload.receiver == null || upload.done || upload.cancelled) null
                else ReceiveActivity(key, upload.name, upload.receivedBytes, upload.size, upload.peer)
            }.sortedBy { it.id }
            val fresh = noticeText?.let { ReceiveNotice(++receiveNoticeSequence, it) }
            mutable.value = mutable.value.copy(receiving = current, progress = "",
                receiveNotice = fresh ?: mutable.value.receiveNotice)
            fresh
        }
        // Expiry is service-scoped, not dependent on screen lifetime.
        if (notice != null) scope.launch { delay(3000); acknowledgeReceiveNotice(notice.id) }
    }
    fun rescan(path: String) = android.media.MediaScannerConnection.scanFile(context, arrayOf(path), null, null)
    // finish() has committed the file. Neither indexing nor the local history
    // may turn that result into a failed transfer or a second download.
    internal fun recordReceived(file: File, size: Long, hash: String, peer: String,
                                scan: (String) -> Unit = ::rescan): Boolean {
        val recorded = try { history.received(file, size, hash, peer) } catch (_: Exception) { false }
        try { scan(file.absolutePath) } catch (_: Exception) {
            // The file is already accessible by path. MediaStore can rescan it later.
        }
        return recorded
    }

    // The automatic listener is local, foreground-only and accepts existing
    // trusted inbound identities. It neither enables a browser nor accepts
    // a new pairing. An explicit Receive/Send keeps the existing service mode.
    @Volatile private var automaticReceiver = false
    private var foregroundRequested = false
    private var backgroundRequested = false
    private var explicitRequested = false

    init {
        scope.launch {
            discovery.epoch.collect {
                synchronized(lock) {
                    if (server != null || browserServer != null) {
                        val hosts = localHosts()
                        mutable.value = mutable.value.copy(
                            addresses = server?.let { s -> hosts.map { "https://$it:${s.port()}" } }.orEmpty(),
                            browserAddresses = browserServer?.let { b -> hosts.map { "http://$it:${b.port()}" } }.orEmpty(),
                        )
                    }
                }
            }
        }
        scope.launch {
            state.collect { current ->
                if (current.receiving.isEmpty()) {
                    delay(1200) // Allow the terminal receipt to leave the socket.
                    synchronized(lock) { closeIdleAutomaticReceiver() }
                }
            }
        }
    }

    private fun localHosts() = runCatching { TransferLanPath.hosts(context) }.getOrDefault(emptyList())

    fun hasExplicitReceiver() = synchronized(lock) { browserServer != null }
    fun foregroundOpened() {
        runCatching { TransferMutualConsent.repairMirrors(context) }
        synchronized(lock) { foregroundRequested = true }
        if ((context.applicationContext as? io.personal.filemanager.FileManagerApp)?.container?.transfer === this)
            TransferService.startRemembered(context)
        start(automatic = true)
    }
    internal fun backgroundOpened() {
        synchronized(lock) { backgroundRequested = true }
        start(automatic = true)
    }
    fun foregroundClosed() {
        synchronized(lock) { foregroundRequested = false }
        scope.launch {
            delay(1200)
            synchronized(lock) { closeIdleAutomaticReceiver() }
        }
    }
    private fun closeIdleAutomaticReceiver() {
        if (!automaticReceiver || foregroundRequested || backgroundRequested || explicitRequested || mutable.value.receiving.isNotEmpty()) return
        automaticReceiver = false
        server?.close(); server = null
        discovery.stop()
        access.clear(); tickets.clear(); batches.clear()
        val abandoned = uploads.values.toList(); uploads.clear()
        scope.launch { abandoned.forEach { runCatching { it.release() } } }
        // Do not cancel outgoing selection or reset the trusted profiles.
        mutable.value = mutable.value.copy(running = false, addresses = emptyList(),
            browserAddresses = emptyList(), code = "", fingerprint = "", approvals = emptyList())
    }

    fun start(automatic: Boolean = false) {
        val requestedGeneration = synchronized(lock) {
            if (!automatic) explicitRequested = true
            generation
        }
        scope.launch {
            runCatching {
                synchronized(lock) {
                    if (requestedGeneration != generation) return@launch
                    if (automatic && ((!foregroundRequested && !backgroundRequested) || explicitRequested || !access.hasKnown() || server != null || browserServer != null))
                        return@launch
                    if (!automatic && browserServer != null) return@launch
                    val existing = server
                    if (!automatic && existing == null) File(context.filesDir, "transfer-staging").deleteRecursively()
                    val tlsResult = if (existing == null) runCatching {
                        val (tls, fingerprint) = TransferTls.context()
                        val endpoints = context.getSharedPreferences("transfer-local-listener", Context.MODE_PRIVATE)
                        val preferred = endpoints.getInt("nativePort", 0).takeIf { it in 1024..65535 } ?: 0
                        val native = LocalHttpsServer(tls.serverSocketFactory, preferred) { request, out -> handle(request, out, true) }
                        if (native.port() != preferred) endpoints.edit().putInt("nativePort", native.port()).apply()
                        native to fingerprint
                    } else Result.success(existing to mutable.value.fingerprint)
                    val listener = tlsResult.getOrNull()?.first
                    val fingerprint = tlsResult.getOrNull()?.second.orEmpty()
                    if (automatic && listener == null) return@launch
                    // Publish/serve native TLS only on automatic foreground start.
                    // Explicit service start upgrades it without revoking pinned sessions.
                    server = listener
                    val browser = if (automatic) null else LocalHttpsServer(javax.net.ServerSocketFactory.getDefault()) { request, out -> handle(request, out, false) }
                    browserServer = browser
                    automaticReceiver = automatic
                    if (existing == null) listener?.let { discovery.advertise(it.port()) }
                    codeExpires = now() + 120_000
                    val hosts = localHosts()
                    mutable.value = mutable.value.copy(running = true,
                        addresses = listener?.let { s -> hosts.map { "https://$it:${s.port()}" } }.orEmpty(),
                        browserAddresses = browser?.let { b -> hosts.map { "http://$it:${b.port()}" } }.orEmpty(),
                        code = "%08d".format(random.nextInt(100_000_000)), fingerprint = fingerprint,
                        message = if (listener == null) "Передача по QR доступна. Поиск устройств недоступен." else "")
                    if (existing == null) listener?.let { scope.launch { it.run() } }
                    browser?.let { scope.launch { it.run() } }
                }
            }.onFailure { error ->
                synchronized(lock) {
                    if (requestedGeneration == generation) {
                        automaticReceiver = false
                        explicitRequested = false
                        server?.close(); server = null
                        browserServer?.close(); browserServer = null
                        discovery.stop()
                        mutable.value = mutable.value.copy(running = false, addresses = emptyList(),
                            browserAddresses = emptyList(), message = "Не удалось запустить: ${error.message}")
                    }
                }
            }
        }
    }
    fun renewCode() = synchronized(lock) {
        codeExpires = now() + 120_000
        mutable.value = mutable.value.copy(code = "%08d".format(random.nextInt(100_000_000)))
    }
    fun stop() {
        peerSession.cancel()
        synchronized(lock) {
            generation++
            backgroundRequested = false
            automaticReceiver = false
            explicitRequested = false
            shareGeneration++
            shareJob?.cancel()
            server?.close(); server = null
            browserServer?.close(); browserServer = null
            discovery.stop()
            access.clear(); tickets.clear(); batches.clear()
            val abandoned = uploads.values.toList(); uploads.clear()
            scope.launch { abandoned.forEach { runCatching { it.release() } } }
            mutable.value = State(shared = shared.size, message = "Передача выключена")
        }
    }
    private fun Upload.release() {
        if (resume != null) receiver?.detach() else receiver?.close()
    }

    private fun offer(token: String, session: TransferAccess.Session, v: JSONObject): String {
        val name = v.getString("name")
        IncomingTransfer.validatePath(name)
        val size = v.getLong("size")
        require(size >= 0)
        val hash = v.optString("sha256")
        require(hash.isEmpty() || hash.matches(Regex("[0-9a-f]{64}")))
        val target = history.requireDestination()
        val native = session.tls && hash.isNotEmpty()
        val resume = session.identity?.takeIf { native && v.optBoolean("resume") }
            ?.let { partials.key(it, target, name, size, hash) }
        val key = id()
        var replaced: Upload? = null
        val upload = synchronized(lock) {
            if (!access.live(token)) throw TransferSessionExpiredException()
            if (resume != null) {
                val previous = uploads.entries.firstOrNull { !it.value.done && it.value.resume == resume }
                if (previous != null) {
                    require(previous.value.receiver != null) { "Файл уже готовится" }
                    uploads.remove(previous.key)
                    replaced = previous.value
                }
            }
            require(uploads.values.count { !it.done } < 100 && uploads.values.count { it.owner == token && !it.done } < 8)
            val batch = v.optString("batch")
            require(batch.isEmpty() || batches[batch] == token)
            Upload(token, name, size, hash, batch, native, resume, session.name, session.identity).also { uploads[key] = it }
        }
        try {
            replaced?.release()
            val partial = resume?.let { partials.find(it, target) }
            val existing = partial?.let { File(target, ".staging/$it").length() } ?: 0L
            check(size - existing <= target.usableSpace - 64L * 1024 * 1024) { "Недостаточно места" }
            val receiver = IncomingTransfer(File(target, ".staging").toPath(), target.toPath(), name,
                size, hash, size, true, partial).renameOnConflict()
            synchronized(lock) {
                if (uploads[key] !== upload || !access.live(token)) {
                    if (partial == null) receiver.close() else receiver.detach()
                    throw TransferSessionExpiredException()
                }
                if (resume != null) partials.remember(resume, receiver)
                upload.receivedBytes = receiver.offset()
                upload.receiver = receiver
            }
            refreshReceiving()
            return key
        } catch (e: Exception) {
            uploads.remove(key, upload)
            refreshReceiving()
            throw e
        }
    }

    fun approve(id: String, accept: Boolean) = synchronized(lock) {
        runCatching { access.approve(id, accept) }.onFailure { message("Не удалось подключить устройство") }
        update { it.copy(approvals = it.approvals.filterNot { a -> a.id == id }) }
    }

    /** Revoke precisely the selected certificate; unrelated sessions, queues,
     * receipt history and files are intentionally outside this operation. */
    internal fun forgetDevice(pin: String) {
        check(!peerSession.busy && peerSession.queue?.pin != pin) {
            "Сначала завершите или отмените отправку"
        }
        synchronized(lock) {
            access.forget(pin)
            pruneSessions()
        }
        if (peerSession.client?.pin == pin) peerSession.cancel()
    }

    fun forgetDevices() {
        peerSession.discardQueue()
        peerSession.cancel()
        synchronized(lock) {
            val accessCleared = runCatching { access.clear(forget = true) }.isSuccess
            val receiptsCleared = runCatching { receiptLedger.clear() }.getOrDefault(false)
            uploads.values.toList().forEach { upload -> scope.launch { upload.release() } }
            uploads.clear()
            pruneSessions()
            update { it.copy(receiving = emptyList(), receiveNotice = null, progress = "",
                message = if (accessCleared && receiptsCleared) "Устройства забыты, доступ закрыт"
                    else "Не удалось полностью сохранить удаление доверия") }
        }
    }

    fun activeReceives(): List<Approval> = uploads.entries.filter { it.value.receiver != null && !it.value.done }.map { Approval(it.key, it.value.name) }
    fun cancel(id: String) {
        val upload = uploads[id] ?: return
        scope.launch { cancelReceive(id, upload) }
    }
    private fun cancelReceive(id: String, upload: Upload) {
        val removed = synchronized(upload) {
            // No new offer may reuse the old .part between its removal from the
            // active table and its durable resume mapping being removed.
            synchronized(lock) {
                if (upload.done || !uploads.remove(id, upload)) false
                else { upload.cancelled = true; partials.remove(upload.resume); true }
            }
        }
        if (!removed) return
        runCatching { upload.receiver?.close() }
        update { it.copy(approvals = it.approvals.filterNot { a -> a.id == id }) }
        refreshReceiving()
    }
    fun share(files: List<File>): Deferred<List<Shared>?>? = prepareShare(files, null)
    // Only the already running explicit SEND operation may prepare its own URI batch.
    // Other picker actions remain blocked while that operation owns the session.
    internal fun shareForOperation(files: List<File>, operation: Job): Deferred<List<Shared>?>? =
        prepareShare(files, operation)
    private fun prepareShare(files: List<File>, operation: Job?): Deferred<List<Shared>?>? = synchronized(lock) {
        fun ownsSelection() = if (operation == null) !peerSession.busy
            else peerSession.busy && peerSession.job === operation && operation.isActive
        val queue = peerSession.queue
        if (!ownsSelection() || shareJob?.isActive == true || queue?.running == true ||
            queue?.pending?.isNotEmpty() == true || queue?.uncertain?.isNotEmpty() == true) return@synchronized null
        peerSession.discardQueue()
        peerSession.receipts = emptyList()
        shareJob?.cancel()
        val snapshot = generation
        val selection = ++shareGeneration
        val task = scope.async {
            try {
                val request = currentCoroutineContext()
                val found = LinkedHashMap<String, Shared>()
                val seenPaths = HashSet<String>()
                for (root in files) {
                    val rootPath = root.toPath()
                    Files.walk(rootPath).use { paths ->
                        val iterator = paths.iterator()
                        while (iterator.hasNext()) {
                            request.ensureActive()
                            val path = iterator.next()
                            if (Files.isSymbolicLink(path)) error("Символические ссылки не передаются")
                            if (!Files.isRegularFile(path)) continue
                            if (!seenPaths.add(path.toAbsolutePath().normalize().toString())) continue
                            if (found.size >= 1000) error("За один раз можно выбрать до 1000 файлов")
                            val f = path.toFile()
                            val size = f.length(); val modified = f.lastModified()
                            val stamp = if (!path.startsWith(context.cacheDir.toPath()) && f.parentFile?.canWrite() == true)
                                f.stamp() else null
                            val hash = fileHashes(f) { request.ensureActive() }.first
                            check(size == f.length() && modified == f.lastModified()) { "Файл изменился: ${f.name}" }
                            val relative = if (root.isDirectory) root.name + "/" + rootPath.relativize(path) else root.name
                            found[id()] = Shared(f, relative, size, modified, hash).apply {
                                original = stamp
                                sourceUri = LocalShareFiles.sourceFor(f)
                            }
                        }
                    }
                }
                synchronized(lock) {
                    check(snapshot == generation && selection == shareGeneration && request.isActive) { "Сеанс остановлен" }
                    val activeQueue = peerSession.queue
                    check(ownsSelection() && activeQueue?.running != true &&
                        activeQueue?.pending?.isNotEmpty() != true && activeQueue?.uncertain?.isNotEmpty() != true) {
                        "Текущая отправка ещё не завершена"
                    }
                    peerSession.receipts = emptyList()
                    shared.clear(); shared.putAll(found); tickets.clear()
                    publishedSelection = selection
                    mutable.value = mutable.value.copy(shared = shared.size, message = "")
                    found.values.toList()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (synchronized(lock) { selection == shareGeneration }) message("Не удалось подготовить: ${e.message}")
                null
            }
        }
        shareJob = task
        task
    }
    fun selectedFiles(): List<Shared> = synchronized(lock) { shared.values.toList() }
    fun selectionMatches(items: List<Shared>): Boolean = synchronized(lock) {
        shareJob?.isActive != true && items.isNotEmpty() && shared.size == items.size &&
            items.all { item -> shared.values.any { it === item } }
    }
    fun abandonPreparation(task: Deferred<List<Shared>?>): Boolean = synchronized(lock) {
        val queue = peerSession.queue
        if (shareJob !== task || queue?.running == true ||
            queue?.pending?.isNotEmpty() == true || queue?.uncertain?.isNotEmpty() == true) return@synchronized false
        // Even a Deferred that completed immediately before its awaiting UI job
        // was cancelled owns this precise publication generation, not a new one.
        if (publishedSelection == shareGeneration) {
            shared.clear(); tickets.clear(); publishedSelection = null
            mutable.value = mutable.value.copy(shared = 0)
        }
        shareGeneration++
        task.cancel()
        shareJob = null
        peerSession.clearSendConsent()
        true
    }
    fun abandonSelection(items: List<Shared>): Boolean = synchronized(lock) {
        val queue = peerSession.queue
        if (!selectionMatches(items) || shareJob?.isActive == true || queue?.running == true ||
            queue?.pending?.isNotEmpty() == true || queue?.uncertain?.isNotEmpty() == true) return@synchronized false
        items.forEach { detachOutgoingSelection(it) }
        publishedSelection = null
        peerSession.clearSendConsent()
        true
    }
    internal fun detachOutgoingSelection(item: Shared) = synchronized(lock) {
        shared.entries.removeIf { it.value === item }
        tickets.entries.removeIf { !shared.containsKey(it.value.second) }
        mutable.value = mutable.value.copy(shared = shared.size)
    }
    internal fun dismissOutgoingQueue(queue: TransferQueue): Boolean = synchronized(lock) {
        if (peerSession.queue !== queue || peerSession.busy || queue.running) return@synchronized false
        (queue.pending + queue.uncertain).forEach { detachOutgoingSelection(it) }
        peerSession.discardQueue()
        true
    }
    fun clearShared() = synchronized(lock) {
        if (peerSession.busy || peerSession.queue?.running == true) return@synchronized
        peerSession.discardQueue(); peerSession.receipts = emptyList(); shareGeneration++
        shareJob?.cancel(); shared.clear(); tickets.clear(); publishedSelection = null
        mutable.value = mutable.value.copy(shared = 0)
    }
    /** Only the local confirmation dialog invokes this operation. No remote delete endpoint. */
    internal suspend fun freeSpace(peer: TransferClient, selected: List<TransferReceipt>): Int {
        val job = currentCoroutineContext()
        fun valid(receipt: TransferReceipt): Boolean {
            val local = mutable.value
            return local.running && local.fingerprint.isNotBlank() && !peer.pin.isNullOrBlank() &&
                local.fingerprint != peer.pin && peerSession.client === peer &&
                // Receipts are independent of the now-cleared send selection.
                // Still bound to this live pinned session and explicit local proof.
                peerSession.receipts.any { it === receipt }
        }
        var removed = 0
        for (receipt in selected.distinctBy { it.key }) {
            job.ensureActive()
            if (!synchronized(lock) { valid(receipt) }) continue
            val verified = try {
                receipt.verify(peer, id())
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                // A disconnected device cannot confirm any remaining files.
                peerSession.receipts = peerSession.receipts - selected.toSet()
                break
            } catch (_: Exception) { false }
            val item = receipt.item
            synchronized(lock) {
                job.ensureActive()
                if (!valid(receipt)) continue
                peerSession.receipts = peerSession.receipts - receipt
                if (verified && item.unchanged() && item.file.delete()) {
                    removed++
                    shared.entries.removeIf { it.value.file == item.file }
                    tickets.entries.removeIf { !shared.containsKey(it.value.second) }
                    mutable.value = mutable.value.copy(shared = shared.size)
                    runCatching { rescan(item.file.absolutePath) }
                }
            }
        }
        return removed
    }
    private fun json(out: OutputStream, status: Int = 200, obj: JSONObject = JSONObject()) =
        LocalHttpsServer.reply(out, status, "application/json; charset=utf-8", obj.toString().toByteArray())
    private fun body(r: LocalHttpsServer.Request): JSONObject {
        require(r.length <= 16384) { "Слишком большой запрос" }
        return JSONObject(r.body.readBytes().toString(Charsets.UTF_8))
    }
    /** Expired credentials and completed receipts cannot permanently exhaust the session tables. */
    private fun pruneSessions() {
        access.prune()
        update { state -> state.copy(approvals = state.approvals.filter { access.pending(it.id) }) }
        tickets.entries.removeIf { !access.live(it.value.first) }
        for ((key, upload) in uploads.entries.filter { !access.live(it.value.owner) && (it.value.done || it.value.resume == null) }) {
            if (uploads.remove(key, upload) && !upload.done && upload.resume == null) scope.launch { upload.release() }
        }
        batches.entries.removeIf { !access.live(it.value) }
        uploads.entries.filter { it.value.done }.sortedByDescending { it.value.finishedAt }
            .drop(1000).forEach { uploads.remove(it.key, it.value) }
        refreshReceiving()
    }

    private fun handle(r: LocalHttpsServer.Request, out: OutputStream, tls: Boolean) {
        var downloadStarted = false
        try {
            if (r.method == "GET" && r.path in listOf("/", "/appjs", "/style")) {
                val asset = when (r.path) { "/appjs" -> "app.js"; "/style" -> "style.css"; else -> "index.html" }
                val type = when (r.path) { "/appjs" -> "text/javascript"; "/style" -> "text/css"; else -> "text/html; charset=utf-8" }
                LocalHttpsServer.reply(out, 200, type, context.assets.open("transfer/$asset").use { it.readBytes() }); return
            }
            if (tls && r.path == "/trust" && r.method == "POST") {
                val key = body(r).getString("deviceKey")
                require(key.matches(Regex("[a-f0-9]{64}")))
                json(out, obj = JSONObject().put("version", 1).put("authorized", access.authorizes(key)))
                return
            }
            if (r.path == "/pair" && r.method == "POST") {
                val value = body(r)
                synchronized(lock) {
                    if (now() - window > 60_000) { window = now(); attempts = 0 }
                    pruneSessions()
                    // Reconnecting an already authorized native TLS identity
                    // does not consume the allowance for new pairing requests.
                    if (!tls || !access.authorizes(value.optString("deviceKey")))
                        require(++attempts <= 12) { "Лимит попыток. Подождите минуту" }
                    val key = access.begin(value, tls, trustedOnly = automaticReceiver) { id, description ->
                        update { it.copy(approvals = it.approvals + Approval(id, description)) }
                        scope.launch { delay(121_000); synchronized(lock) { pruneSessions() } }
                    }
                    json(out, obj = JSONObject().put("id", key)); return
                }
            }
            if (r.path.startsWith("/pair/") && r.method == "GET") {
                val key = r.path.removePrefix("/pair/")
                json(out, obj = access.poll(key, tls)); return
            }
            if (r.path.startsWith("/download/") && r.method == "GET") {
                val ticket = tickets[r.path.removePrefix("/download/")] ?: error("Ссылка истекла")
                val session = access.session(ticket.first, tls)
                if (session.uploadOnly) throw TransferScopeDeniedException()
                val remote = if (ticket.second.startsWith("r")) {
                    require(tls && r.headers["authorization"] == "Bearer " + ticket.first)
                    requireNotNull(session.remote)
                } else null
                val item = remote?.shared(ticket.second) ?: shared[ticket.second] ?: error("Файл больше не доступен")
                require(item.size == item.file.length() && item.modified == item.file.lastModified()) { "Файл изменён; выберите его заново" }
                val rangeHeader = r.headers["range"]
                val range = try { LocalHttpsServer.parseRange(rangeHeader, item.size) }
                    catch (_: java.io.IOException) { LocalHttpsServer.unsatisfiedRange(out, item.size); return }
                java.nio.file.Files.newByteChannel(item.file.toPath(), java.nio.file.StandardOpenOption.READ,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS).use { channel ->
                    check(channel.size() == item.size) { "Файл изменён; выберите его заново" }
                    channel.position(range.start)
                    downloadStarted = true
                    LocalHttpsServer.downloadHeaders(out, range, item.size, rangeHeader != null)
                    val input = java.nio.channels.Channels.newInputStream(channel)
                    val buffer = ByteArray(65536)
                    var remaining = range.length()
                    while (remaining > 0) {
                        if (!access.live(ticket.first) || remote != null && session.remote !== remote) break
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (n < 0) break
                        if (n > 0) { out.write(buffer, 0, n); remaining -= n }
                    }
                }; return
            }
            val token = r.headers["authorization"]?.removePrefix("Bearer ") ?: error("Требуется подключение")
            synchronized(lock) { pruneSessions() }
            val session = access.session(token, tls)
            if (session.uploadOnly && !reciprocalUploadAllowed(r.method, r.path))
                throw TransferScopeDeniedException()
            when {
                tls && r.method == "POST" && r.path == "/reciprocal" -> {
                    val request = body(r)
                    json(out, obj = access.acceptReciprocal(token,
                        ReciprocalBinding.parse(request.getJSONObject("binding")),
                        ReciprocalSignature.parse(request.getJSONObject("proof")), request.getString("reverseKey")))
                }
                tls && r.method == "GET" && r.path == "/space" ->
                    json(out, obj = JSONObject().put("free", (history.requireDestination().usableSpace - 64L * 1024 * 1024).coerceAtLeast(0)))
                tls && r.method == "POST" && r.path.startsWith("/remote/") -> {
                    val remote = session.remote ?: error("Разрешите управление в разделе «Доступ с телефона» на другом устройстве")
                    val request = body(r)
                    val response = when (r.path) {
                        "/remote/list" -> remote.list(request)
                        "/remote/file" -> remote.file(request)
                        "/remote/delete" -> remote.delete(request)
                        else -> error("Неизвестный запрос")
                    }
                    json(out, obj = response)
                }
                r.path == "/files" && r.method == "GET" -> {
                    val array = JSONArray()
                    shared.forEach { (id, s) -> array.put(JSONObject().put("id", id).put("name", s.name).put("size", s.size).put("sha256", s.hash)) }
                    json(out, obj = JSONObject().put("files", array))
                }
                r.path.startsWith("/ticket/") && r.method == "POST" -> {
                    val file = r.path.removePrefix("/ticket/")
                    if (file.startsWith("r")) requireNotNull(session.remote).shared(file)
                    else require(shared.containsKey(file))
                    synchronized(lock) {
                        val ticket = tickets.entries.firstOrNull { it.value == (token to file) }?.key
                            ?: id().also { require(tickets.size < 2000); tickets[it] = token to file }
                        json(out, obj = JSONObject().put("url", "/download/$ticket"))
                    }
                }
                r.path == "/batch" && r.method == "POST" -> {
                    synchronized(lock) {
                        val active = uploads.values.filter { !it.done }.map { it.batch }.toSet()
                        batches.entries.removeIf { it.value == token && it.key !in active }
                        require(batches.size < 100)
                        val batch = id(); batches[batch] = token
                        json(out, obj = JSONObject().put("id", batch))
                    }
                }
                r.path == "/offer" && r.method == "POST" -> {
                    json(out, obj = JSONObject().put("id", offer(token, session, body(r))))
                }
                tls && r.method == "POST" && r.path.startsWith("/verify/") -> {
                    val key = r.path.removePrefix("/verify/")
                    val upload = uploads[key] ?: error("Нет подтверждения")
                    require(upload.native && upload.owner == token && upload.done)
                    val saved = requireNotNull(upload.saved)
                    val challenge = body(r).getString("challenge")
                    require(challenge.matches(Regex("[a-f0-9]{64}")))
                    val before = requireNotNull(saved.stamp())
                    require(saved.length() == upload.size)
                    val (hash, proof) = fileHashes(saved, challenge)
                    require(hash == upload.hash && saved.stamp() == before && uploads[key] === upload)
                    json(out, obj = JSONObject().put("id", key).put("proof", proof))
                }
                r.path.startsWith("/upload/") -> {
                    val key = r.path.removePrefix("/upload/")
                    val u = uploads[key]
                    if (u == null || u.owner != token) {
                        // Only a freshly authorized native sender may obtain
                        // its own exact confirmed receipt across token changes.
                        val confirmed = if (tls && r.method == "GET") receiptLedger.lookup(key, session.identity) else null
                        if (confirmed != null) { json(out, obj = confirmed); return }
                        error("Передача отменена")
                    }
                    fun status(): JSONObject {
                        val done = u.done
                        val result = JSONObject().put("accepted", u.receiver != null)
                            .put("offset", u.receiver?.offset() ?: 0).put("done", done)
                        if (tls && done && u.native && u.saved != null) {
                            result.put("id", key).put("size", u.size).put("sha256", u.hash)
                        }
                        return result
                    }
                    val receiver = u.receiver
                    when (r.method) {
                        "GET" -> json(out, obj = status())
                        "DELETE" -> { cancelReceive(key, u); json(out) }
                        "PUT" -> {
                            require(receiver != null)
                            val acknowledgedOffset = synchronized(u) {
                                if (!access.live(token)) throw TransferSessionExpiredException()
                                require(!u.done && !u.cancelled && uploads[key] === u)
                                val offset = r.headers["x-offset"]?.toLong() ?: error("Нет смещения")
                                val hash = r.headers["x-sha256"].orEmpty() // страница браузера отправляет без суммы — быстрее
                                receiver.append(offset, r.length.toInt(), hash, r.body)
                                u.receivedBytes = receiver.offset()
                                u.receivedBytes
                            }
                            refreshReceiving()
                            json(out, obj = JSONObject().put("offset", acknowledgedOffset))
                        }
                        "POST" -> {
                            require(receiver != null)
                            synchronized(u) {
                                if (!u.done) {
                                    if (!access.live(token)) throw TransferSessionExpiredException()
                                    require(!u.cancelled && uploads[key] === u)
                                    val saved = receiver.finish()
                                    if (u.native && tls) u.saved = saved.toFile()
                                    u.finishedAt = now(); u.done = true
                                    // The atomic file commit already succeeded.
                                    // If persistence fails, keep the in-memory
                                    // receipt; later missing evidence stays unknown.
                                    if (u.native && tls) u.identity?.let { identity ->
                                        runCatching { receiptLedger.remember(key, identity, u.hash, u.size) }
                                    }
                                    runCatching { partials.remove(u.resume) }
                                    val recorded = recordReceived(saved.toFile(), u.size,
                                        if (u.native && tls) u.hash else "", session.name)
                                    refreshReceiving(if (recorded) "Файл получен"
                                        else "Файл получен. Не удалось сохранить историю")
                                }
                            }
                            json(out, obj = status())
                        }
                        else -> error("Метод не поддерживается")
                    }
                }
                else -> json(out, 404, JSONObject().put("error", "Не найдено"))
            }
        } catch (e: Exception) {
            // A partial binary response must end at EOF, never with appended JSON bytes.
            if (!downloadStarted) {
                val (status, code) = when (e) {
                    is TransferSessionExpiredException -> 401 to "SESSION_EXPIRED"
                    is TransferAuthorizationRequiredException -> 403 to "PAIR_REQUIRED"
                    is TransferScopeDeniedException -> 403 to "SCOPE_DENIED"
                    else -> 400 to "TRANSFER_ERROR"
                }
                if ((status == 401 || status == 403) && r.length > 0) {
                    // A valid fixed-length upload chunk must be drained before
                    // closing the socket, otherwise TCP/TLS can discard the 401.
                    // Never write a rejected chunk or drain malformed/oversized
                    // input. parse() already forbids chunked encoding and caps
                    // Content-Length at MAX_CHUNK.
                    val offsetText = r.headers["x-offset"].orEmpty()
                    val offset = offsetText.takeIf { it.matches(Regex("[0-9]{1,19}")) }?.toLongOrNull()
                    val hash = r.headers["x-sha256"].orEmpty()
                    val validChunk = r.method == "PUT" && r.path.matches(Regex("/upload/[a-f0-9]{64}")) &&
                        offset != null && offset <= Long.MAX_VALUE - r.length &&
                        (hash.matches(Regex("[a-f0-9]{64}")) || (!tls && hash.isEmpty()))
                    val smallPost = r.method == "POST" && r.length <= 16384
                    if (validChunk || smallPost) r.discardRejectedBody()
                }
                json(out, status, JSONObject().put("code", code).put("error", e.message?.take(200) ?: "Ошибка передачи"))
            }
        }
    }
}
