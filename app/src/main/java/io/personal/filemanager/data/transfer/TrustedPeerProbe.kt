package io.personal.filemanager.data.transfer

import io.personal.filemanager.ui.transfer.normalizeTransferPin
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicInteger

/** An address is never evidence of identity. Expected pins constrain cached or
 * named endpoints; unknown advertisements must still match a known cert. */
internal data class PeerProbeTarget(val address: String, val expectedPin: String? = null)
internal data class PeerProbeResult<T>(val target: PeerProbeTarget, val pin: String?, val authenticated: T?)

/** Concurrent bounded workers, with each result delivered immediately on the
 * calling context. A cancelled discovery epoch cannot publish late results. */
internal suspend fun <T> probeTrustedEndpoints(
    targets: List<PeerProbeTarget>,
    trustedPins: Set<String>,
    parallelism: Int = 4,
    inspect: suspend (String) -> String?,
    authenticate: suspend (String, String) -> T?,
    onResult: (PeerProbeResult<T>) -> Unit,
) = coroutineScope {
    val items = targets.distinctBy { it.address }
    val trusted = trustedPins.mapNotNull(::normalizeTransferPin).toSet()
    val workers = parallelism.coerceIn(1, 4)
    val next = AtomicInteger()
    val channel = Channel<PeerProbeResult<T>>(capacity = workers)
    val epoch = this
    suspend fun <R> attempt(block: suspend () -> R): R? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    val jobs = List(minOf(workers, items.size)) {
        launch {
            try {
                while (true) {
                    ensureActive()
                    val target = items.getOrNull(next.getAndIncrement()) ?: break
                    val actual = attempt { inspect(target.address) }?.let(::normalizeTransferPin)
                    ensureActive()
                    val expected = normalizeTransferPin(target.expectedPin)
                    val pin = actual?.takeIf {
                        it in trusted && (target.expectedPin == null || expected == it)
                    }
                    val result = pin?.let { attempt { authenticate(target.address, it) } }
                    ensureActive()
                    channel.send(PeerProbeResult(target, pin, result))
                }
            } catch (cancelled: CancellationException) {
                epoch.cancel(cancelled)
                throw cancelled
            }
        }
    }
    try {
        repeat(items.size) {
            val result = channel.receive()
            ensureActive()
            onResult(result)
        }
        jobs.joinAll()
    } finally {
        channel.cancel()
    }
}
