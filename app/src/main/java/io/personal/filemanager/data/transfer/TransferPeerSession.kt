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

    fun discardQueue() {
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

    fun cancel() {
        queue?.pause(true)
        job?.cancel()
        client?.cancel()
        receipts = emptyList()
        client = null
        files = emptyList()
        connectedName = ""
    }
}
