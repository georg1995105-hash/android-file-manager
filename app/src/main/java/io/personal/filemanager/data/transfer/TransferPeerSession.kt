package io.personal.filemanager.data.transfer

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import org.json.JSONObject

/** A single outgoing job belongs to the service, not to the lifetime of a screen. */
internal class TransferPeerSession(private val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var client by mutableStateOf<TransferClient?>(null)
    var connectedName by mutableStateOf("")
    var files by mutableStateOf<List<JSONObject>>(emptyList())
    var receipts by mutableStateOf<List<TransferReceipt>>(emptyList())
    var message by mutableStateOf("")
    var job by mutableStateOf<Job?>(null)
    var busy by mutableStateOf(false)

    var queue by mutableStateOf<TransferQueue?>(null)
    var queueLoaded by mutableStateOf(false)
    var preparingSelection by mutableStateOf(false)
    var connectingClient by mutableStateOf<TransferClient?>(null)

    // One explicit picker/peer action, tied to the exact prepared selection and
    // optionally to the already verified destination. Not restored after death.
    private data class SendConsent(val items: List<TransferManager.Shared>, val pin: String?)
    private var sendConsent: SendConsent? = null
    private fun sameItems(a: List<TransferManager.Shared>, b: List<TransferManager.Shared>) =
        a.size == b.size && a.all { item -> b.any { it === item } }
    @Synchronized fun armSendConsent(items: List<TransferManager.Shared>, targetPin: String?) {
        require(items.isNotEmpty())
        sendConsent = SendConsent(items.toList(), targetPin)
    }
    @Synchronized fun hasSendConsent(items: List<TransferManager.Shared>): Boolean =
        sendConsent?.let { sameItems(it.items, items) } == true
    @Synchronized fun consumeSendConsent(items: List<TransferManager.Shared>, targetPin: String): Boolean {
        val consent = sendConsent ?: return false
        if (targetPin.isBlank() || !sameItems(consent.items, items) ||
            (consent.pin != null && consent.pin != targetPin)) return false
        sendConsent = null
        return true
    }
    @Synchronized fun clearSendConsent() { sendConsent = null }

    /** The caller already owns this session's outgoing job and explicit queue. */
    suspend fun retryNetwork(pending: TransferQueue, action: suspend () -> Unit) {
        retryTransferNetwork(
            canRetry = { queue === pending && pending.canRetryNetwork() },
            onRetry = { error, waitMillis ->
                pending.reconnect = true
                message = "Связь прервалась. Повтор через ${waitMillis / 1000} с…"
                if (!withContext(Dispatchers.IO) { pending.save() })
                    throw java.io.IOException("Не удалось сохранить состояние отправки", error)
            },
            action = action,
        )
    }

    fun discardQueue() {
        clearSendConsent()
        queueLoaded = true
        queue?.let {
            it.discard()
            if (it.running) {
                job?.cancel()
                client?.cancel()
            }
        }
        queue = null
        scope.launch(Dispatchers.IO) { TransferQueue.clearIfIdle(context, this@TransferPeerSession) }
    }

    fun cancelOutgoing() {
        clearSendConsent()
        queue?.pause(true)
        job?.cancel()
        connectingClient?.cancel()
        client?.cancel()
    }

    fun cancel() {
        cancelOutgoing()
        receipts = emptyList()
        client = null
        files = emptyList()
        connectedName = ""
    }
}
