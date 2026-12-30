package io.personal.filemanager.ui.transfer
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import io.personal.filemanager.data.transfer.probeTrustedEndpoints
import io.personal.filemanager.data.transfer.deviceStatusProbeTargets
import io.personal.filemanager.data.transfer.findTrustedEndpoint
import io.personal.filemanager.data.transfer.TransferHttpException
import io.personal.filemanager.data.transfer.PeerProbeTarget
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
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import io.personal.filemanager.ui.theme.AppColors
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
import io.personal.filemanager.data.transfer.TransferPermissionProof
import io.personal.filemanager.data.transfer.TransferSessionExpiredException
import io.personal.filemanager.data.transfer.TransferAuthorizationRequiredException
import io.personal.filemanager.data.transfer.TransferMutualConsent
import io.personal.filemanager.data.transfer.TransferManager
import io.personal.filemanager.data.transfer.TransferReceipt
import io.personal.filemanager.data.transfer.TransferQueue
import io.personal.filemanager.ui.components.tvRemoteFocus
import io.personal.filemanager.ui.isTelevisionUi
import io.personal.filemanager.ui.theme.NexusLayer
import io.personal.filemanager.ui.theme.nexusMaterial
import java.io.IOException
import kotlinx.coroutines.*

/** Only an explicit picker result can arm a send to a pinned recipient. */
// A small bounded foreground-only identity probe pool.
private val identityProbeDispatcher = Dispatchers.IO.limitedParallelism(4)
private const val PERMISSION_PROOF_TTL_MS = 15_000L
private data class PeerPermissionObservation(
    val pin: String,
    val proof: TransferPermissionProof,
    val at: Long,
    val epoch: Long,
    val resume: Int,
) {
    fun fresh(expectedPin: String, currentEpoch: Long, currentResume: Int): Boolean =
        pin == expectedPin && epoch == currentEpoch && resume == currentResume &&
            android.os.SystemClock.elapsedRealtime() - at < PERMISSION_PROOF_TTL_MS
}

@Composable
internal fun TransferPeerPanel(
    manager: TransferManager,
    additionalOpen: Boolean,
    onAdditionalClose: () -> Unit,
    nativeQr: TransferQrTarget.Native?,
    onNativeQrConsumed: () -> Unit,
    scan: (() -> Unit)?,
    actions: @Composable (Boolean, (suspend () -> List<java.io.File>) -> Unit) -> Unit,
    idleOperation: @Composable () -> Unit,
    wideLayout: Boolean = false,
    externalUris: List<android.net.Uri> = emptyList(),
    externalId: Long = 0L,
    onExternalConsumed: () -> Unit = {},
    onAdditionalDismiss: () -> Unit = onAdditionalClose,
    additionalTitle: String = "Дополнительно",
    extraContent: @Composable ColumnScope.() -> Unit,
) {
    val context = LocalContext.current
    val isTv = isTelevisionUi()
    val currentExternalId by androidx.compose.runtime.rememberUpdatedState(externalId)
    val currentExternalUris by androidx.compose.runtime.rememberUpdatedState(externalUris)
    val prefs = remember { context.getSharedPreferences("transfer-trusted-certificates", Context.MODE_PRIVATE) }
    val endpointPrefs = remember { context.getSharedPreferences("transfer-peer-endpoints", Context.MODE_PRIVATE) }
    val peers by manager.discovery.peers.collectAsStateWithLifecycle()
    val networkEpoch by manager.discovery.epoch.collectAsStateWithLifecycle()
    val own by manager.state.collectAsStateWithLifecycle()
    val session = manager.peerSession
    val scope = session.scope
    var manual by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    var pullOpen by rememberSaveable { mutableStateOf(false) }
    var manageOpen by rememberSaveable { mutableStateOf(false) }
    fun readKnownPins(): Map<String, String> = prefs.all.mapNotNull { (name, value) ->
        normalizeTransferPin(value as? String)?.let { name to it }
    }.toMap()
    var knownPins by remember { mutableStateOf(readKnownPins()) }
    var verifiedNearby by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var permissionProofs by remember { mutableStateOf<Map<String, PeerPermissionObservation>>(emptyMap()) }
    var legacyOffer by remember { mutableStateOf<Pair<TransferClient, String>?>(null) }
    var resumeRevision by remember { mutableIntStateOf(0) }
    var foreground by remember { mutableStateOf(false) }
    var proofEpoch by remember { mutableLongStateOf(-1L) }
    var proofResume by remember { mutableIntStateOf(-1) }
    var staleRefreshResume by remember { mutableIntStateOf(-1) }
    var checkedPins by remember { mutableStateOf<Set<String>>(emptySet()) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> knownPins = readKnownPins() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LifecycleResumeEffect(Unit) {
        resumeRevision++
        foreground = true
        onPauseOrDispose { foreground = false }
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
            .onFailure { message = "Не удалось включить передачу"; return }
        busy = true
        // Publish the exact owning job before I/O can begin preparing a SEND batch.
        val transfer = scope.launch(start = CoroutineStart.LAZY) {
            try { withContext(Dispatchers.IO) { action() } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                message = when {
                    e is TransferAuthorizationRequiredException -> "Подключите устройство заново"
                    e is TransferSessionExpiredException -> "Сеанс истёк. Повторите подключение"
                    e is IOException -> "Не удалось подключиться. Проверьте, что устройство в сети"
                    e is TransferHttpException && e.status in listOf(401, 403) -> "Не удалось подтвердить доверенное подключение. Подключите устройство заново"
                    else -> e.message ?: "Ошибка подключения"
                }
            }
            finally { busy = false }
        }
        job = transfer
        transfer.start()
    }
    suspend fun refreshFiles(peer: TransferClient) {
        val list = peer.api("/files").getJSONArray("files")
        files = (0 until list.length()).map { list.getJSONObject(it) }
    }
    var queue by session::queue
    suspend fun prepare(peer: TransferClient, name: String, authorized: List<TransferManager.Shared>): TransferQueue? {
        if (!manager.selectionMatches(authorized)) return null
        val selected = authorized.distinctBy { it.file.absolutePath }
        if (selected.isEmpty() || queue != null) return null
        receipts = emptyList()
        val pending = TransferQueue(context.applicationContext, session, name, peer.base, requireNotNull(peer.pin),
            peer.trusted, selected)
        currentCoroutineContext().ensureActive()
        check(manager.selectionMatches(authorized)) { "Выбор файлов изменился" }
        if (!session.consumeSendConsent(authorized, requireNotNull(peer.pin))) return null
        queue = pending
        pending.save()
        return pending
    }
    fun markAuthorized(peer: TransferClient) {
        val pin = normalizeTransferPin(peer.pin) ?: return
        permissionProofs = permissionProofs + (peer.base to PeerPermissionObservation(pin,
            TransferPermissionProof.AUTHORIZED, android.os.SystemClock.elapsedRealtime(), networkEpoch, resumeRevision))
    }
    fun markRevoked(peer: TransferClient) {
        val pin = normalizeTransferPin(peer.pin) ?: return
        // A permission denial from a pinned device is not a network outage.
        verifiedNearby = verifiedNearby + (peer.base to pin)
        permissionProofs = permissionProofs + (peer.base to PeerPermissionObservation(pin,
            TransferPermissionProof.REVOKED, android.os.SystemClock.elapsedRealtime(), networkEpoch, resumeRevision))
    }
    suspend fun grantReciprocal(peer: TransferClient, name: String, reportFailure: Boolean, refresh: Boolean = false) {
        val pin = normalizeTransferPin(peer.pin) ?: return
        if (session.client !== peer || !peer.trusted || !peer.supportsReciprocal ||
            !TransferMutualConsent.allowed(context.applicationContext, pin) ||
            (!refresh && TransferMutualConsent.completed(context.applicationContext, pin))) return
        val success = try {
            peer.enableReciprocal(context.applicationContext, name, manager.state.value.addresses.firstOrNull())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!success && reportFailure && session.client === peer)
            message = "Отправка доступна. Не удалось настроить встречный приём"
    }
    suspend fun connect(name: String, rawAddress: String, previous: TransferQueue? = null, automatic: Boolean = false,
                        expectedPin: String? = null, freshProof: String? = null,
                        mutualIntent: Boolean = false, pairingCode: String? = null): TransferClient {
        message = "Подключение к «$name»…"
        val probe = TransferClient(rawAddress, context = context.applicationContext)
        session.connectingClient = probe
        try {
            val fingerprint = freshProof ?: probe.inspect(timeoutMillis = if (expectedPin != null) 2500 else 10_000)
            currentCoroutineContext().ensureActive()
            if (expectedPin != null) check(matchesTransferPin(expectedPin, fingerprint)) {
                "Сертификат не соответствует QR или знакомому устройству"
            }
            val known = prefs.getString(name, null)
            if (automatic && known == null) error("Подключите устройство заново")
            if ((known != null && !matchesTransferPin(known, fingerprint)) || (previous != null && !matchesTransferPin(previous.pin, fingerprint))) {
                error("Сертификат «$name» изменился. Проверьте устройство перед новым подключением.")
            }
            val peer = TransferClient(probe.base, fingerprint, context = context.applicationContext)
            session.connectingClient = peer
            try {
                peer.pairTrusted(context.applicationContext, Build.MODEL, automatic, pairingCode) {
                    message = "Сверьте код $it и разрешите подключение на другом устройстве"
                }
            } catch (e: TransferAuthorizationRequiredException) {
                markRevoked(peer)
                throw e
            }
            currentCoroutineContext().ensureActive()
            check(peer.token.isNotEmpty()) { "Подключение не подтверждено" }
            if (peer.trusted) {
                prefs.edit().putString(name, fingerprint).apply()
                endpointPrefs.edit().putString(fingerprint, peer.base).apply()
                normalizeTransferPin(fingerprint)?.let { verifiedNearby = verifiedNearby + (peer.base to it) }
            }
            // Never replace an authorized session with an unapproved or failed attempt.
            if (client?.pin != peer.pin) receipts = emptyList()
            client = peer; connectedName = name; files = emptyList()
            message = if (mutualIntent) "Устройство «$name» подключено" else "Подключено к «$name»"
            if (peer.trusted) {
                markAuthorized(peer)
                val pin = normalizeTransferPin(peer.pin)
                if (pin != null && peer.supportsReciprocal && mutualIntent && expectedPin != null &&
                    matchesTransferPin(expectedPin, pin)) {
                    TransferMutualConsent.allow(context.applicationContext, pin)
                }
                // Retry only already-recorded consent following a real authenticated pairing.
                grantReciprocal(peer, name, reportFailure = mutualIntent, refresh = pairingCode != null)
            }
            return peer
        } finally {
            session.connectingClient = null
        }
    }
    fun recoverableBeforePayload(error: Exception): Boolean =
        error is IOException // Includes typed expiry; a genuine denial must not be retried.

    suspend fun resolveKnown(name: String, expectedPin: String, hint: String?): PeerProbeTarget {
        val pin = requireNotNull(normalizeTransferPin(expectedPin))
        check(matchesTransferPin(prefs.getString(name, null).orEmpty(), pin)) {
            "Устройство больше не доверенное. Подключите его заново"
        }
        manager.discovery.discover()
        val found = findTrustedEndpoint(
            pin = pin,
            candidates = {
                val live = manager.discovery.peers.value
                    .filterNot { it.address in manager.state.value.addresses }
                buildList {
                    // New discovered exact-name endpoints and fresh certificate evidence
                    // precede cached hints, but the cert, not the name, awards trust.
                    addAll(verifiedNearby.filterValues { matchesTransferPin(pin, it) }.keys)
                    addAll(live.filter { it.name.removePrefix("Мои файлы ") == name }.map { it.address })
                    hint?.let { add(it) }
                    endpointPrefs.getString(pin, null)?.let { add(it) }
                    addAll(live.map { it.address })
                }.filterNot { it in manager.state.value.addresses }
            },
            refresh = manager.discovery::refreshAfterStale,
            inspect = { address -> withContext(identityProbeDispatcher) {
                TransferClient(address, context = context.applicationContext).inspect(timeoutMillis = 1200)
            } },
        )
        return found ?: throw IOException("Устройство не ответило в локальной сети")
    }

    suspend fun connectKnown(name: String, pin: String, hint: String?, previous: TransferQueue? = null): TransferClient {
        val endpoint = resolveKnown(name, pin, hint)
        return connect(name, endpoint.address, previous, automatic = true, expectedPin = pin, freshProof = endpoint.expectedPin)
    }

    fun markUnavailable(peer: TransferClient?) {
        peer?.let {
            verifiedNearby = verifiedNearby - it.base
            permissionProofs = permissionProofs - it.base
        }
    }

    suspend fun resumeOnce(pending: TransferQueue, automatic: Boolean) {
        try {
            if (queue !== pending || pending.paused.value) return
            val existing = client?.takeIf { it.token.isNotEmpty() && matchesTransferPin(pending.pin, it.pin.orEmpty()) }
            var peer = existing?.takeIf { !pending.reconnect }
            // A currently verified moved endpoint is faster than touching the old socket.
            val replacement = verifiedNearby.entries.firstOrNull {
                matchesTransferPin(pending.pin, it.value) && it.key != existing?.base &&
                    manager.discovery.peers.value.any { live -> live.address == it.key }
            }?.key
            if (pending.trusted && replacement != null) peer = null
            val measured = peer
            if (measured != null) {
                try {
                    // Harmless pinned/authenticated proof; short timeout, NO payload.
                    pending.measure(measured, manager)
                    if (measured.trusted) {
                        normalizeTransferPin(pending.pin)?.let { verifiedNearby = verifiedNearby + (measured.base to it) }
                        markAuthorized(measured)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (!pending.trusted || !recoverableBeforePayload(e)) throw e
                    markUnavailable(measured)
                    peer = null
                }
            }
            if (peer == null) {
                val fresh = if (pending.trusted)
                    connectKnown(pending.device, pending.pin, replacement ?: existing?.base ?: pending.address, pending)
                else connect(pending.device, pending.address, pending, automatic, expectedPin = pending.pin)
                pending.measure(fresh, manager)
                peer = fresh
            }
            val active = requireNotNull(peer)
            if (pending.trusted) check(active.trusted) { "Подключите доверенное устройство заново" }
            currentCoroutineContext().ensureActive()
            if (queue !== pending || (automatic && pending.paused.value)) return
            // Positive exact receipt reconciliation is read-only on the receiver.
            // No uncertain item is ever re-offered; explicit Continue may proceed
            // with other, previously unstarted items.
            if (pending.uncertain.isNotEmpty()) pending.reconcileUncertain(manager, active)
            currentCoroutineContext().ensureActive()
            if (queue !== pending || pending.paused.value) return
            if (pending.pending.isEmpty()) {
                if (pending.uncertain.isEmpty()) queue = null
                else message = "Результат отправки не подтверждён"
                return
            }
            if (automatic && pending.uncertain.isNotEmpty()) {
                message = "Результат отправки не подтверждён. Проверьте очередь"
                return
            }
            // The receiver checks the missing bytes of an existing partial.
            if (!pending.trusted && pending.remoteFree in 0 until pending.pending.sumOf { it.size }) {
                message = "У получателя недостаточно места"
                return
            }
            try {
                pending.send(manager, active)
            } catch (e: TransferSessionExpiredException) {
                currentCoroutineContext().ensureActive()
                // Typed expiry can accompany a persisted uncertain receipt. Renew
                // once, reconcile without replay, then send only known unsent items.
                if (!pending.trusted || queue !== pending || pending.paused.value ||
                    (pending.uncertain.isEmpty() && pending.pending.isEmpty())) throw e
                pending.reconnect = true
                pending.save()
                message = "Восстанавливаем подключение…"
                val renewed = connectKnown(pending.device, pending.pin, active.base, pending)
                pending.measure(renewed, manager)
                currentCoroutineContext().ensureActive()
                if (queue !== pending || pending.paused.value) return
                if (pending.uncertain.isNotEmpty()) pending.reconcileUncertain(manager, renewed)
                currentCoroutineContext().ensureActive()
                if (queue !== pending || pending.paused.value) return
                if (pending.uncertain.isNotEmpty()) {
                    message = "Результат отправки не подтверждён. Проверьте очередь"
                    return
                }
                if (pending.pending.isEmpty()) {
                    queue = null
                    return
                }
                check(renewed.trusted && matchesTransferPin(pending.pin, renewed.pin.orEmpty())) {
                    "Подключите доверенное устройство заново"
                }
                // Exactly one renewed attempt in this call. Successfully sent items
                // have already been detached by the original queue, not reconstructed.
                pending.send(manager, renewed)
            }
            if (pending.pending.isEmpty() && pending.uncertain.isEmpty() && queue === pending) queue = null
        } catch (_: TransferAuthorizationRequiredException) {
            currentCoroutineContext().ensureActive()
            client?.takeIf { matchesTransferPin(pending.pin, it.pin.orEmpty()) }?.let(::markRevoked)
            pending.reconnect = pending.trusted
            pending.save()
            message = "Подключите устройство заново"
        } catch (_: TransferSessionExpiredException) {
            currentCoroutineContext().ensureActive()
            pending.reconnect = pending.trusted
            pending.save()
            message = "Сеанс истёк. Повторите отправку"
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            markUnavailable(client)
            pending.reconnect = pending.trusted
            pending.save()
            message = "Устройство не в сети. Восстанавливаем подключение…"
            throw error
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            pending.save()
            throw e
        }
    }
    suspend fun resume(pending: TransferQueue, automatic: Boolean) {
        if (!automatic) pending.pause(false) // One explicit Continue, never each retry.
        var firstAttempt = true
        session.retryNetwork(pending) {
            if (queue !== pending || pending.paused.value) return@retryNetwork
            val automaticAttempt = automatic || !firstAttempt
            firstAttempt = false
            resumeOnce(pending, automaticAttempt)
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


    LaunchedEffect(own.running, resumeRevision) {
        manager.discovery.discover(refreshKnown = true)
    }
    // Saved endpoints are hints only; verify their pinned cert anew even if
    // mDNS has not finished resolving. Never keep an address marked online
    // across a changed network/foreground epoch.
    val cachedTargets = knownPins.values.distinct().mapNotNull { pin ->
        endpointPrefs.getString(pin, null)?.let { PeerProbeTarget(it, pin) }
    }
    val observed = (visible.map { it.address } + cachedTargets.map { it.address }).filterNot { it in own.addresses }.toSet()
    LaunchedEffect(visible.map { it.name to it.address }.sortedBy { it.second }, knownPins,
        cachedTargets, own.addresses, resumeRevision, networkEpoch, foreground) {
        val pins = knownPins.values.toSet()
        if (!foreground || proofEpoch != networkEpoch || proofResume != resumeRevision) {
            verifiedNearby = emptyMap()
            permissionProofs = emptyMap()
            proofEpoch = networkEpoch
            proofResume = resumeRevision
        }
        verifiedNearby = verifiedNearby.filter { (address, pin) -> address in observed && pin in pins }
        permissionProofs = permissionProofs.filter { (address, value) -> address in observed && value.pin in pins }
        checkedPins = emptySet()
        if (pins.isEmpty() || !foreground) return@LaunchedEffect
        val advertised = visible.distinctBy { it.address }.sortedByDescending {
            it.name.removePrefix("Мои файлы ") in knownPins
        }.map { PeerProbeTarget(it.address, knownPins[it.name.removePrefix("Мои файлы ")]) }
        val targets = deviceStatusProbeTargets(advertised, cachedTargets, own.addresses)
        if (targets.isEmpty()) {
            delay(1500L)
            checkedPins = pins
            return@LaunchedEffect
        }
        var missDelay = 750L
        while (isActive) {
            val cached = permissionProofs
            probeTrustedEndpoints<PeerPermissionObservation>(
                targets = targets, trustedPins = pins, parallelism = 4,
                inspect = { address -> withContext(identityProbeDispatcher) {
                    TransferClient(address, context = context.applicationContext).inspect(timeoutMillis = 1500)
                } },
                // Keep TLS identity independently of the non-mutating receive permission proof.
                // No probe pairs, authorizes, rotates tokens, or changes the active session.
                authenticate = { address, pin ->
                    cached[address]?.takeIf { it.fresh(pin, networkEpoch, resumeRevision) }
                        ?: PeerPermissionObservation(pin, try {
                            withContext(identityProbeDispatcher) {
                                TransferClient(address, pin, context = context.applicationContext).checkPermission(context.applicationContext)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            TransferPermissionProof.UNKNOWN
                        }, android.os.SystemClock.elapsedRealtime(), networkEpoch, resumeRevision)
                },
                onResult = { result ->
                    val address = result.target.address
                    val proof = result.authenticated
                    // A valid pinned TLS identity remains useful to the reconnect resolver,
                    // even when an old or revoked permission is not authorized for sending.
                    if (result.pin != null) {
                        verifiedNearby = verifiedNearby + (address to result.pin)
                        if (proof != null && (permissionProofs[address]?.at ?: -1L) <= proof.at)
                            permissionProofs = permissionProofs + (address to proof)
                    } else {
                        verifiedNearby = verifiedNearby - address
                        permissionProofs = permissionProofs - address
                    }
                },
            )
            checkedPins = pins
            // One fresh mDNS discovery per foreground resume when every cached
            // certificate proof misses. Do not wait for a long DNS-SD TTL or
            // restart discovery on each regular probe/epoch.
            if (verifiedNearby.isEmpty() && cachedTargets.isNotEmpty() && staleRefreshResume != resumeRevision) {
                staleRefreshResume = resumeRevision
                manager.discovery.refreshAfterStale()
            }
            // The partner may still be opening its receiver. Give it bounded short,
            // foreground-only retries; established/idle polling keeps its prior rate.
            if (verifiedNearby.isEmpty() && missDelay < 6000L) {
                delay(missDelay)
                missDelay = (missDelay * 2).coerceAtMost(6000L)
            } else delay(6000)
        }
    }

    fun sameEndpoint(left: String, right: String) = left.trimEnd('/') == right.trimEnd('/')
    // Prepare and send only a snapshot bound to a real picker/peer action, never on a state replay.
    suspend fun sendConsented(peer: TransferClient, name: String, items: List<TransferManager.Shared>?) {
        val pin = peer.pin ?: return
        if (items.isNullOrEmpty() || !manager.selectionMatches(items) ||
            !session.hasSendConsent(items)) return
        val prepared = prepare(peer, name, items) ?: return
        resume(prepared, false)
    }

    suspend fun stageExternal(expectedPin: String, requestId: Long,
                              external: List<android.net.Uri>): List<TransferManager.Shared>? {
        if (currentExternalId != requestId || currentExternalUris != external) return null
        session.clearSendConsent()
        val operation = requireNotNull(session.job)
        val files = io.personal.filemanager.data.transfer.LocalShareFiles.stage(context.applicationContext, external, false)
        currentCoroutineContext().ensureActive()
        if (currentExternalId != requestId || currentExternalUris != external) return null
        val task = manager.shareForOperation(files, operation) ?: error("Другая передача ещё не завершена")
        try {
            val items = task.await()
            currentCoroutineContext().ensureActive()
            if (items.isNullOrEmpty()) error(manager.state.value.message.ifBlank { "Не удалось прочитать файл" })
            if (!manager.selectionMatches(items)) error("Выбор файлов изменился")
            if (currentExternalId != requestId || currentExternalUris != external) {
                manager.abandonPreparation(task)
                return null
            }
            session.armSendConsent(items, expectedPin)
            return items
        } catch (e: CancellationException) {
            manager.abandonPreparation(task)
            throw e
        }
    }
    suspend fun consumeExternal(requestId: Long, external: List<android.net.Uri>) {
        withContext(Dispatchers.Main.immediate) {
            if (currentExternalId == requestId && currentExternalUris == external) onExternalConsumed()
        }
    }
    suspend fun prepareRemembered(name: String, pin: String, hint: String?,
                                  intended: List<TransferManager.Shared>?, requestId: Long,
                                  external: List<android.net.Uri>?): TransferQueue? {
        check(matchesTransferPin(prefs.getString(name, null).orEmpty(), pin)) {
            "Устройство больше не доверенное. Подключите его заново"
        }
        val hasKey = context.getSharedPreferences("transfer-outbound", android.content.Context.MODE_PRIVATE)
            .contains(pin) || TransferMutualConsent.outboundKey(context.applicationContext, pin) != null
        if (!hasKey) return null
        val address = hint ?: endpointPrefs.getString(pin, null) ?: return null
        // Validate an old endpoint as a hint only. resume still verifies the actual TLS identity.
        TransferClient(address, pin, context = context.applicationContext)
        val items = if (external != null) stageExternal(pin, requestId, external) else intended
        if (items.isNullOrEmpty() || !manager.selectionMatches(items) || queue != null) return null
        val pending = TransferQueue(context.applicationContext, session, name, address, pin, true,
            items.distinctBy { it.file.absolutePath })
        currentCoroutineContext().ensureActive()
        check(manager.selectionMatches(items)) { "Выбор файлов изменился" }
        if (!session.consumeSendConsent(items, pin)) return null
        queue = pending
        connectedName = name
        check(pending.save()) { "Не удалось сохранить очередь отправки" }
        if (external != null) consumeExternal(requestId, external)
        return pending
    }
    suspend fun sendExternal(peer: TransferClient, name: String, expectedPin: String,
                             requestId: Long, external: List<android.net.Uri>) {
        val pin = peer.pin
        check(pin != null && matchesTransferPin(expectedPin, pin) && peer.token.isNotEmpty())
        val items = stageExternal(pin, requestId, external) ?: return
        val prepared = prepare(peer, name, items) ?: error("Не удалось начать передачу")
        consumeExternal(requestId, external)
        resume(prepared, false)
    }
    fun selectPeer(name: String, endpoint: String?, expectedPin: String? = null, automaticKnown: Boolean = false,
                   mutualIntent: Boolean = false, explicitMutual: Boolean = false, pairingCode: String? = null, externalTap: Boolean = false) {
        if (busy || session.preparingSelection || !session.queueLoaded || queue != null) return
        // An external URI batch belongs to this explicit target tap, never to the last connected peer.
        val external = externalUris.takeIf { externalTap && automaticKnown && expectedPin != null && expectedPin in knownPins.values && it.isNotEmpty() }?.toList()
        val requestId = externalId
        val intended = manager.selectedFiles().takeIf { externalUris.isEmpty() && it.isNotEmpty() && session.hasSendConsent(it) }
        runTransfer {
            if (automaticKnown && expectedPin != null && (external != null || intended != null)) {
                val pending = prepareRemembered(name, expectedPin, endpoint, intended, requestId, external)
                if (pending != null) {
                    resume(pending, false)
                    return@runTransfer
                }
            }
            val peer = if (automaticKnown && expectedPin != null) connectKnown(name, expectedPin, endpoint)
                else connect(name, requireNotNull(endpoint), expectedPin = expectedPin, mutualIntent = mutualIntent,
                    pairingCode = pairingCode)
            if (external != null && expectedPin != null) sendExternal(peer, name, expectedPin, requestId, external)
            else if (!mutualIntent && !explicitMutual) sendConsented(peer, name, intended)
            val pin = normalizeTransferPin(peer.pin)
            if (explicitMutual && pin != null && peer.trusted && peer.supportsReciprocal && session.client === peer &&
                TransferMutualConsent.canRequest(context.applicationContext, pin))
                legacyOffer = peer to name
        }
    }
    // A discovery label and its IP are only hints. Re-inspect this exact endpoint, then
    // use an existing identity and its stored credentials, never a new manual grant.
    fun selectDiscovered(endpoint: String) {
        if (busy || session.preparingSelection || !session.queueLoaded || queue != null) return
        val external = externalUris.takeIf { it.isNotEmpty() }?.toList()
        val requestId = externalId
        val intended = manager.selectedFiles().takeIf { external == null && it.isNotEmpty() && session.hasSendConsent(it) }
        runTransfer {
            val probe = TransferClient(endpoint, context = context.applicationContext)
            session.connectingClient = probe
            val fingerprint = try { probe.inspect(timeoutMillis = 2500) }
                finally { if (session.connectingClient === probe) session.connectingClient = null }
            currentCoroutineContext().ensureActive()
            val known = readKnownPins().entries.firstOrNull { matchesTransferPin(it.value, fingerprint) }
            if (known == null) {
                message = if (isTv) "Чтобы запомнить новое устройство, отсканируйте QR-код на телевизоре"
                    else "Для нового устройства нажмите «Сканировать QR»"
                return@runTransfer
            }
            val peer = connect(known.key, endpoint, automatic = true, expectedPin = known.value, freshProof = fingerprint)
            if (external != null) sendExternal(peer, known.key, known.value, requestId, external)
            else sendConsented(peer, known.key, intended)
        }
    }
    fun submitFiles(source: suspend () -> List<java.io.File>) {
        if (busy || session.preparingSelection || !session.queueLoaded || queue != null) return
        session.preparingSelection = true
        message = ""
        session.clearSendConsent()
        val preparation = scope.launch(start = CoroutineStart.LAZY) {
            var hashing: Deferred<List<TransferManager.Shared>?>? = null
            try {
                val chosen = withContext(Dispatchers.IO) { source() }
                if (chosen.isEmpty()) return@launch
                val task = manager.share(chosen)
                hashing = task
                val items = task?.await()
                currentCoroutineContext().ensureActive()
                if (items.isNullOrEmpty() || !manager.selectionMatches(items)) {
                    message = "Не удалось подготовить выбранные файлы"
                    return@launch
                }
                session.armSendConsent(items, null)
            } catch (e: CancellationException) {
                // Hashing is service-scoped, not a child of this picker job. Revoke
                // only this generation, including a commit raced against await.
                hashing?.let { manager.abandonPreparation(it) }
                throw e
            } catch (e: Exception) {
                message = "Не удалось прочитать выбранные файлы"
            } finally {
                session.preparingSelection = false
            }
        }
        session.job = preparation
        preparation.start()
    }
    LaunchedEffect(nativeQr, session.queueLoaded) {
        val target = nativeQr ?: return@LaunchedEffect
        if (!session.queueLoaded) return@LaunchedEffect
        onNativeQrConsumed()
        if (busy || session.preparingSelection || queue != null) {
            message = "Завершите текущую передачу"
        } else {
            val label = TransferMutualConsent.deviceName(context.applicationContext, target.fingerprint, target.deviceName)
            selectPeer(label, target.appAddress, target.fingerprint, mutualIntent = true, pairingCode = target.pairingCode)
        }
    }
    LaunchedEffect(connected, currentPeer?.base) {
        if (connected && manual) {
            manual = false
            onAdditionalClose()
        }
    }
    LaunchedEffect(additionalOpen) {
        if (!additionalOpen) {
            manual = false; pullOpen = false; manageOpen = false
        }
    }
    // A terminal message is a one-shot notice, not an extra permanent card or an old filename.
    LaunchedEffect(message, busy, session.preparingSelection, additionalOpen) {
        val event = message
        if (event.isNotBlank() && !busy && !session.preparingSelection && !additionalOpen) {
            val label = when {
                event.startsWith("Отправлено на ") -> if (session.receipts.isNotEmpty() &&
                    queue?.pending?.isNotEmpty() != true && queue?.uncertain?.isNotEmpty() != true)
                    "Отправлено: ${session.receipts.size}" else null
                event.startsWith("Подключено к ") -> null // Selected row already conveys it.
                else -> event
            }
            if (label != null) io.personal.filemanager.ui.FileActions.toast(context, label)
            if (session.message == event) session.message = ""
        }
    }

    val pending = queue
    val canConnect = !busy && !session.preparingSelection && session.queueLoaded && pending == null
    var addOpen by rememberSaveable { mutableStateOf(false) }
    var dismissPending by remember { mutableStateOf<TransferQueue?>(null) }
    val selectedPin = if (connected) normalizeTransferPin(currentPeer?.pin) else null
    val rows = transferDeviceRows(knownPins, verifiedNearby, observed, selectedPin?.takeIf { it in knownPins.values }, connectedName)
    var offlineExpanded by rememberSaveable { mutableStateOf(isTv) }
    val offlineRows = rows.filter { it.endpoint == null && !it.selected }
    val displayedRows = if (isTv || offlineExpanded || rows.size > 6) transferVisibleRows(rows, offlineExpanded) else rows
    val choosingRecipient = externalUris.isNotEmpty() || (own.shared > 0 && session.hasSendConsent(manager.selectedFiles()))
    val unknownNearby = visible.filterNot { it.address in verifiedNearby }.distinctBy { it.address }
    val devicesUi = remember(context) { context.getSharedPreferences("transfer-ui", Context.MODE_PRIVATE) }
    var devicesExpanded by remember(devicesUi, choosingRecipient) { mutableStateOf(choosingRecipient || devicesUi.getBoolean("devicesExpanded", true)) }
    var forgetTarget by remember { mutableStateOf<TransferDeviceRow?>(null) }
    var forgetError by remember { mutableStateOf<String?>(null) }
    forgetTarget?.let { target ->
        AlertDialog(onDismissRequest = { forgetTarget = null }, title = { Text("Забыть устройство?") },
            text = { Text(forgetError ?: "Чтобы снова передавать файлы на «${target.name}», потребуется сканирование QR-кода. Файлы останутся.") },
            dismissButton = { TextButton(onClick = { forgetTarget = null }, modifier = Modifier.tvRemoteFocus()) { Text("Отмена") } },
            confirmButton = { TextButton(modifier = Modifier.tvRemoteFocus().testTag("transfer.forget.confirm"),
                onClick = {
                    runCatching { manager.forgetDevice(target.pin) }
                        .onSuccess {
                            knownPins = readKnownPins()
                            if (legacyOffer?.first?.pin == target.pin) legacyOffer = null
                            forgetTarget = null
                        }.onFailure { forgetError = it.message ?: "Не удалось забыть устройство" }
                }) { Text("Забыть", color = MaterialTheme.colorScheme.error) } })
    }
    val devices: @Composable () -> Unit = {
        val rowShape = RoundedCornerShape(12.dp)
        Column(Modifier.fillMaxWidth().testTag("transfer.devices"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().tvRemoteFocus(rowShape).testTag("transfer.devices.expand")
                .clickable(role = Role.Button) {
                    devicesExpanded = !devicesExpanded
                    devicesUi.edit().putBoolean("devicesExpanded", devicesExpanded).apply()
                }.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Устройства", Modifier.weight(1f).semantics { heading() },
                    style = if (isTv) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
                Text("${if (isTv) rows.size else rows.size + unknownNearby.size}", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Icon(if (devicesExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    if (devicesExpanded) "Свернуть устройства" else "Развернуть устройства")
            }
            if (devicesExpanded) Column(Modifier.fillMaxWidth().then(if (isTv) Modifier else Modifier.transferPlate(tile = true, radius = 16)
                .padding(horizontal = 10.dp, vertical = 4.dp))) {
            if (rows.isEmpty() && (isTv || unknownNearby.isEmpty())) Text(if (isTv) "Подключите устройство по QR-коду." else "Нет устройств",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else if (displayedRows.isEmpty() && (isTv || unknownNearby.isEmpty())) Text("Нет доступных устройств",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (displayedRows.isNotEmpty()) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (isTv) 6.dp else 0.dp)) {
                    displayedRows.forEachIndexed { index, row ->
                        val (pin, name, endpoint, selected) = row
                        key(pin) {
                            val mayClick = canConnect
                            val online = endpoint != null
                            val permission = endpoint?.let { permissionProofs[it] }?.takeIf {
                                foreground && it.fresh(pin, networkEpoch, resumeRevision)
                            }?.proof
                            val authorizedOnline = online && permission == TransferPermissionProof.AUTHORIZED
                            val unseen = (wideLayout || !isTv) && !online && (!foreground ||
                                (cachedTargets.none { it.expectedPin == pin } &&
                                    visible.none { knownPins[it.name.removePrefix("Мои файлы ")] == pin }))
                            val checking = !online && ((foreground && pin !in checkedPins) || (busy && selected))
                            val statusTint = when {
                                authorizedOnline -> androidx.compose.ui.graphics.Color(0xFF80D6A4)
                                online && permission == TransferPermissionProof.REVOKED -> androidx.compose.ui.graphics.Color(0xFFF19A98)
                                online -> MaterialTheme.colorScheme.onSurfaceVariant
                                checking || unseen -> MaterialTheme.colorScheme.onSurfaceVariant
                                else -> androidx.compose.ui.graphics.Color(0xFFF19A98)
                            }
                            val stateLabel = when {
                                authorizedOnline -> "В сети"
                                online && permission == TransferPermissionProof.REVOKED -> "В сети · нужен QR"
                                online -> "В сети · проверка"
                                checking -> "Проверяем…"
                                unseen -> "Статус неизвестен"
                                else -> "Не в сети"
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).then(if (isTv)
                                    Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = .86f), rowShape)
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .52f), rowShape)
                                    else Modifier)
                                .tvRemoteFocus(rowShape)
                                .then(if (isTv) Modifier.clip(rowShape) else Modifier)
                                .semantics { this.selected = selected }
                                .testTag("transfer-device-$pin")
                                .heightIn(min = if (isTv) 46.dp else if (wideLayout) 52.dp else 48.dp)
                                .clickable(enabled = mayClick, role = Role.Button) {
                                    selectPeer(name, endpoint, pin, automaticKnown = true, externalTap = true)
                                }
                                .padding(horizontal = 8.dp, vertical = if (isTv) 5.dp else 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (!isTv) {
                                    ReferencePeerLine(name, stateLabel, statusTint)
                                } else {
                                    Icon(Icons.Outlined.Devices, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyLarge)
                                    Box(Modifier.size(7.dp).background(statusTint, CircleShape))
                                    Text(if (selected) "Выбрано · $stateLabel" else stateLabel,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelMedium, color = statusTint)
                                }
                                }
                                if (selected) Icon(Icons.Outlined.CheckCircle, contentDescription = "Выбранное устройство",
                                    tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(21.dp))
                            }
                            IconButton(onClick = { forgetError = null; forgetTarget = row }, modifier = Modifier
                                .tvRemoteFocus(rowShape).testTag("transfer.forget.$pin")) {
                                Icon(Icons.Outlined.LinkOff, contentDescription = "Забыть устройство «$name»",
                                    modifier = Modifier.size(20.dp))
                            }
                            }
                            if (!isTv && index < displayedRows.size - 1) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))
                        }
                    }
                }
            }
            if (offlineRows.isNotEmpty() && (isTv || rows.size > 6)) {
                TextButton(onClick = { offlineExpanded = !offlineExpanded },
                    modifier = Modifier.fillMaxWidth().then(if (isTv) Modifier.height(38.dp) else Modifier)
                        .tvRemoteFocus().testTag("transfer.devices.offline")) {
                    Text(if (offlineExpanded) "Свернуть недоступные" else "Недоступные (${offlineRows.size})",
                        Modifier.weight(1f))
                    Icon(if (offlineExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = if (offlineExpanded) "Свернуть" else "Развернуть")
                }
            }
            if (unknownNearby.isNotEmpty()) {
                if (isTv) Text("Устройства рядом", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                unknownNearby.forEach { candidate ->
                key(candidate.address) {
                    val label = candidate.name.removePrefix("Мои файлы ").ifBlank { "Устройство рядом" }
                    if (isTv) OutlinedButton(enabled = canConnect, onClick = { selectDiscovered(candidate.address) },
                        modifier = Modifier.fillMaxWidth().tvRemoteFocus()) {
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else {
                        if (displayedRows.isNotEmpty() || candidate != unknownNearby.first())
                            HorizontalDivider(color = transferHairline.copy(alpha = .65f))
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(enabled = canConnect, role = Role.Button) { selectDiscovered(candidate.address) }
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReferencePeerLine(label, "Не сопряжено", MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            }
            }
        }
    }
    val operation: @Composable () -> Unit = {
        if (pending != null) {
            val paused by pending.paused.collectAsStateWithLifecycle()
            TransferMaterialBlock(tag = "transfer.send.active", layer = NexusLayer.Instrument) {
                Text("Отправка на ${pending.device}", style = MaterialTheme.typography.labelLarge)
                val file = pending.active ?: pending.pending.firstOrNull()
                if (file != null) Text(file.name.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium)
                if (pending.running && pending.total > 0) {
                    val ratio = (pending.done.toFloat() / pending.total).coerceIn(0f, 1f)
                    LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                    val stats = buildList {
                        add("${(ratio * 100).toInt()}%")
                        if (pending.bytesPerSecond > 0) add(formatSize(pending.bytesPerSecond) + "/с")
                        if (pending.initialCount > 1) add("Подтверждено ${pending.confirmedCount} из ${pending.initialCount}")
                    }
                    Text(stats.joinToString(" · "), style = MaterialTheme.typography.labelMedium)
                }
                if (busy && message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("transfer.queue.status"))
                if (pending.storageError) Text("Очередь не сохранена", color = MaterialTheme.colorScheme.error)
                if (pending.uncertain.isNotEmpty()) Text("Результат не подтверждён: ${pending.uncertain.size}. Проверьте у получателя.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (!pending.running && pending.pending.isNotEmpty() && pending.failures.isNotEmpty())
                    Text("Не отправлено: ${pending.pending.size}", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    if (pending.running || busy) {
                        TextButton(onClick = { pending.pause(!paused) }, modifier = Modifier.tvRemoteFocus()) {
                            Text(if (paused) "Продолжить" else "Пауза")
                        }
                    } else if (pending.pending.isNotEmpty()) {
                        TextButton(enabled = !busy, onClick = { runTransfer { resume(pending, false) } },
                            modifier = Modifier.tvRemoteFocus()) {
                            Text(if (pending.failures.isNotEmpty()) "Повторить неотправленные" else "Продолжить")
                        }
                    }
                    TextButton(onClick = {
                        if (pending.running || busy) session.cancelOutgoing() else dismissPending = pending
                    }, modifier = Modifier.tvRemoteFocus()) {
                        Text(if (pending.running || busy) "Отменить" else "Закрыть очередь")
                    }
                }
            }
        } else if (busy || session.preparingSelection) {
            TransferMaterialBlock(tag = "transfer.operation", layer = NexusLayer.Instrument) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (session.preparingSelection) "Подготовка файлов…" else message.ifBlank { "Подключение…" },
                        Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { session.cancelOutgoing() }, modifier = Modifier.tvRemoteFocus()) { Text("Отменить") }
                }
            }
        } else {
            if (choosingRecipient) {
                TransferMaterialBlock(tag = "transfer.send.pick-peer") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Выберите получателя · ${own.shared}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = manager::clearShared, modifier = Modifier.tvRemoteFocus()) { Text("Отмена") }
                    }
                }
            } else idleOperation()
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Keep the ActivityResult launcher in one stable composition position across window sizes.
        actions(canConnect, ::submitFiles)
        operation()
        devices()
    }
    if (addOpen) AlertDialog(
        onDismissRequest = { addOpen = false }, title = { Text("Подключить устройство") },
        text = { Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (scan != null) TextButton(onClick = { addOpen = false; scan() }, modifier = Modifier.tvRemoteFocus()) {
                Text("Сканировать QR")
            }
            if (unknownNearby.isEmpty()) Text("Новых устройств рядом нет", style = MaterialTheme.typography.bodyMedium)
            unknownNearby.forEach { candidate ->
                val name = candidate.name.removePrefix("Мои файлы ").ifBlank { candidate.name }
                OutlinedButton(enabled = canConnect, onClick = { addOpen = false; selectDiscovered(candidate.address) },
                    modifier = Modifier.fillMaxWidth().tvRemoteFocus()) { Text(name) }
            }
        } },
        confirmButton = { TextButton(onClick = { addOpen = false }, modifier = Modifier.tvRemoteFocus()) { Text("Закрыть") } },
    )
    val offer = legacyOffer?.takeIf { (peer, _) ->
        session.client === peer && canConnect && foreground && !additionalOpen && !addOpen
    }
    offer?.let { (peer, name) ->
        val pin = normalizeTransferPin(peer.pin)
        if (pin != null && TransferMutualConsent.canRequest(context.applicationContext, pin)) {
            fun decline() {
                if (session.client === peer) TransferMutualConsent.defer(context.applicationContext, pin)
                legacyOffer = null
            }
            AlertDialog(
                onDismissRequest = ::decline,
                title = { Text("Разрешить приём от этого устройства?") },
                text = { Text("«$name» сможет отправлять вам файлы. Доступ к вашим файлам не предоставляется.") },
                confirmButton = { TextButton(onClick = {
                    legacyOffer = null
                    if (session.client === peer && canConnect && peer.trusted && peer.supportsReciprocal &&
                        normalizeTransferPin(peer.pin) == pin) {
                        TransferMutualConsent.allow(context.applicationContext, pin)
                        runTransfer { grantReciprocal(peer, name, reportFailure = true) }
                    }
                }, modifier = Modifier.tvRemoteFocus()) { Text("Разрешить") } },
                dismissButton = { TextButton(onClick = ::decline, modifier = Modifier.tvRemoteFocus()) { Text("Не сейчас") } },
            )
        }
    }
    LaunchedEffect(currentPeer) {
        if (legacyOffer?.first !== currentPeer) legacyOffer = null
    }
    if (dismissPending != null) AlertDialog(
        onDismissRequest = { dismissPending = null }, title = { Text("Закрыть очередь?") },
        text = { Text(if (dismissPending?.uncertain?.isNotEmpty() == true)
            "Часть файлов могла быть доставлена. Они не будут отправлены повторно." else "Оставшиеся файлы не будут отправлены.") },
        confirmButton = { TextButton(onClick = {
            val target = dismissPending
            if (target != null && queue === target && !busy) {
                manager.dismissOutgoingQueue(target)
            }
            dismissPending = null
        }, modifier = Modifier.tvRemoteFocus()) { Text("Закрыть очередь") } },
        dismissButton = { TextButton(onClick = { dismissPending = null }, modifier = Modifier.tvRemoteFocus()) { Text("Назад") } },
    )

    if (additionalOpen) AlertDialog(
        onDismissRequest = onAdditionalDismiss,
        title = { Text(additionalTitle) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
                if (pending != null) {
                    Text("Текущая очередь", style = MaterialTheme.typography.titleSmall)
                    if (pending.restored) Text("Очередь восстановлена. Перед отправкой проверим файлы.")
                    if (!pending.trusted) Text("Разовая очередь хранится до закрытия приложения.")
                    else if (pending.hasTemporaryFiles) Text("После перезапуска временные файлы может потребоваться выбрать заново.")
                    if (pending.localFree >= 0 && pending.remoteFree >= 0)
                        Text("Свободно здесь: ${formatSize(pending.localFree)} · У получателя: ${formatSize(pending.remoteFree)}")
                    pending.pending.forEachIndexed { index, item ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                pending.failures[item]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                            if (pending.pending.size > 1) for (step in listOf(-1, 1)) {
                                val to = index + step
                                if (to in pending.pending.indices) TextButton(
                                    onClick = { pending.move(item, step) },
                                    enabled = pending.active != item && pending.pending[to] != pending.active,
                                    modifier = Modifier.tvRemoteFocus()) { Text(if (step < 0) "Выше" else "Ниже") }
                            }
                        }
                    }
                    pending.uncertain.forEach { item ->
                        Text("Без подтверждения: ${item.name}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                // The same device roster is always visible on the main screen.
                if (canConnect) TransferMenuAction("Поиск устройств рядом", isTv,
                    onClick = { onAdditionalClose(); addOpen = true })
                val currentPin = currentPeer?.pin
                if (currentPin != null && canConnect &&
                    TransferMutualConsent.canRequest(context.applicationContext, currentPin)) {
                    TransferMenuAction("Разрешить приём от этого устройства", isTv, onClick = {
                        onAdditionalClose()
                        selectPeer(connectedName, currentPeer.base, currentPin, automaticKnown = true, explicitMutual = true)
                    })
                }

                if (isTv) TransferMenuAction(
                    label = if (manual) "Скрыть ввод адреса" else "Подключиться по адресу",
                    isTv = true, onClick = { manual = !manual }, enabled = !busy,
                ) else TextButton(enabled = !busy, onClick = { manual = !manual },
                    modifier = Modifier.fillMaxWidth().tvRemoteFocus()) {
                    Text(if (manual) "Скрыть ввод адреса" else "Подключиться по адресу")
                }
                if (manual) {
                    OutlinedTextField(address, { address = it }, enabled = !busy,
                        label = { Text("Адрес приложения HTTPS") },
                        placeholder = { Text("https://192.168.0.10:40000") },
                        singleLine = true, modifier = Modifier.fillMaxWidth().tvRemoteFocus())
                    Button(enabled = canConnect && address.isNotBlank(), modifier = Modifier.tvRemoteFocus(), onClick = {
                        selectPeer(address.trim().removePrefix("https://").substringBefore(':'), address)
                    }) { Text("Подключиться") }
                }
                if (connected && currentPeer != null && !currentPeer.uploadOnly) {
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
                    session.cancelOutgoing(); message = "Отменено"
                }, modifier = Modifier.tvRemoteFocus()) { Text("Отменить") }
            }
        },
        confirmButton = {
            if (isTv) TransferMenuAction("Закрыть", true, onAdditionalDismiss, fullWidth = false)
            else TextButton(onClick = onAdditionalDismiss, modifier = Modifier.tvRemoteFocus()) { Text("Закрыть") }
        },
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
