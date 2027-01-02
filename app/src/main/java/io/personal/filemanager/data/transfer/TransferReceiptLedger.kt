package io.personal.filemanager.data.transfer

import android.content.Context
import org.json.JSONObject

/**
 * Bounded, private confirmations for native authenticated sends, independent
 * of ephemeral bearer sessions. Never stores file contents/paths, returns
 * only the exact opaque receipt for the same durable authorization.
 * A missing receipt is UNKNOWN, not permission to repeat a commit.
 */
internal class TransferReceiptLedger(context: Context) {
    private val store = context.getSharedPreferences("transfer-confirmed-receipts-v1", Context.MODE_PRIVATE)
    private val hex = Regex("[a-f0-9]{64}")
    @Synchronized fun remember(id: String, identity: String, hash: String, size: Long): Boolean {
        require(hex.matches(id) && hex.matches(identity) && hex.matches(hash) && size >= 0)
        val old = store.all
        val edit = store.edit()
        if (!old.containsKey(id) && old.size >= 512) {
            old.entries.filter { it.key != "generation" }.sortedBy { entry ->
                runCatching { JSONObject(entry.value as String).getLong("time") }.getOrDefault(0)
            }.take(old.size - 511).forEach { edit.remove(it.key) }
        }
        edit.putString(id, JSONObject().put("identity", identity).put("hash", hash)
            .put("size", size).put("time", System.currentTimeMillis()).toString())
        return edit.commit()
    }

    @Synchronized fun lookup(id: String, identity: String?): JSONObject? {
        if (!hex.matches(id) || identity == null || !hex.matches(identity)) return null
        return runCatching {
            val r = JSONObject(store.getString(id, null) ?: return null)
            if (r.getString("identity") != identity) return null
            val hash = r.getString("hash")
            val size = r.getLong("size")
            require(hex.matches(hash) && size >= 0)
            JSONObject().put("accepted", true).put("offset", size).put("done", true)
                .put("id", id).put("sha256", hash).put("size", size)
        }.getOrNull()
    }

    fun generation(): String = store.getString("generation", "").orEmpty()

    @Synchronized fun rememberIfCurrent(epoch: String, id: String, identity: String, hash: String, size: Long) =
        epoch != generation() || remember(id, identity, hash, size)

    @Synchronized fun clear(): Boolean = store.edit().clear()
        .putString("generation", java.util.UUID.randomUUID().toString()).commit()
}
