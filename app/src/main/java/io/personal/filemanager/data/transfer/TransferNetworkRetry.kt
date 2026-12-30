package io.personal.filemanager.data.transfer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.FileNotFoundException
import java.io.IOException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Only transport loss before a commit may be replayed. A rejection or missing
 * receipt stays terminal even if an outer transport exception wraps it. */
internal fun retryableTransferNetworkFailure(error: IOException): Boolean {
    var cause: Throwable? = error
    val seen = HashSet<Throwable>()
    while (cause != null && seen.add(cause)) {
        if (cause is DeliveryUncertainException || cause is TransferSessionExpiredException ||
            cause is TransferAuthorizationRequiredException || cause is TransferScopeDeniedException ||
            cause is SSLHandshakeException || cause is SSLPeerUnverifiedException || cause is CertificateException || cause is FileNotFoundException ||
            cause is TransferHttpException && cause.status in listOf(401, 403)) return false
        cause = cause.cause
    }
    return true
}

/** Runs in the existing outgoing session job. It never schedules a second job,
 * persists automatic permission, or turns a paused/unknown queue into a send. */
internal suspend fun retryTransferNetwork(
    canRetry: () -> Boolean,
    onRetry: suspend (IOException, Long) -> Unit,
    action: suspend () -> Unit,
) {
    var failures = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            action()
            return
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            if (!retryableTransferNetworkFailure(error) || !canRetry()) throw error
            val waitMillis = (1000L shl failures.coerceAtMost(5)).coerceAtMost(30_000L)
            failures = (failures + 1).coerceAtMost(5)
            onRetry(error, waitMillis)
            delay(waitMillis)
            currentCoroutineContext().ensureActive()
            // Pause, cancel, discard or a replaced selection during backoff
            // must win over the already scheduled transport retry.
            if (!canRetry()) return
        }
    }
}
