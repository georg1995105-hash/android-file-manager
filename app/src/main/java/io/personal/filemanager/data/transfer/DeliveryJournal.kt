package io.personal.filemanager.data.transfer

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

/** A write-ahead record never grants access to the sender's original or retries a transfer. */
internal class DeliveryJournal(context: Context, private val history: TransferHistory,
                               private val receipts: TransferReceiptLedger) {
    private val pending = context.getSharedPreferences("transfer-pending-v1", Context.MODE_PRIVATE)
    private companion object {
        val lock = Any()
        val active = mutableSetOf<String>()
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    fun publish(receiver: IncomingTransfer, size: Long, hash: String, peer: String,
                receipt: String = "", identity: String = ""): Publication {
        if (pending.all.size >= 128) recover {}
        val id = UUID.randomUUID().toString()
        val row = JSONObject().put("time", System.currentTimeMillis()).put("peer", peer.take(100))
            .put("hash", hash).put("size", size).put("receipt", receipt).put("identity", identity)
            .put("historyEpoch", history.generation()).put("receiptEpoch", receipts.generation())
        try {
            val path = receiver.finish { source, target, digest ->
                val stat = Os.lstat(source.toString())
                val actual = digest.hex()
                require(OsConstants.S_ISREG(stat.st_mode) && stat.st_size == size)
                require(hash.isEmpty() || hash == actual)
                row.put("path", target.toString()).put("dev", stat.st_dev).put("inode", stat.st_ino)
                    .put("mtime", stat.st_mtime).put("actual", actual)
                    .put("parent", Os.lstat(target.parent.toString()).st_ino)
                synchronized(lock) {
                    if (pending.all.size >= 128 || !pending.edit().putString(id, row.toString()).commit())
                        throw IOException("Не удалось сохранить состояние приёма")
                    active.add(id)
                }
            }
            return Publication(path.toFile(), id, row)
        } catch (failure: Exception) {
            synchronized(lock) {
                active.remove(id)
                runCatching { pending.edit().remove(id).apply() }
            }
            throw failure
        }
    }

    inner class Publication(val file: File, private val id: String, private val row: JSONObject) {
        fun complete(scan: (String) -> Unit): Boolean {
            try {
                val hash = row.getString("hash")
                val size = row.getLong("size")
                val identity = row.getString("identity")
                val confirmed = identity.isEmpty() || runCatching {
                    receipts.rememberIfCurrent(row.getString("receiptEpoch"), row.getString("receipt"),
                        identity, hash, size)
                }.getOrDefault(false)
                val recorded = runCatching {
                    history.received(file, size, hash, row.getString("peer"), row.getLong("time"),
                        row.getString("historyEpoch"))
                }.getOrDefault(false)
                if (recorded && confirmed) runCatching { pending.edit().remove(id).apply() }
                runCatching { scan(file.absolutePath) }
                return recorded
            } finally {
                synchronized(lock) { active.remove(id) }
            }
        }
    }

    // Only unfinished commits need a second read. Missing access is inconclusive.
    private fun matches(file: File, row: JSONObject): Boolean {
        val path = file.toPath()
        // ENOENT on a detached volume does not prove that the file is gone.
        // Confirm that the original parent is present and readable before
        // dropping a record, including after a concurrent mount change.
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
            val parent = requireNotNull(file.parentFile)
            val directory = Os.lstat(parent.path)
            if (!OsConstants.S_ISDIR(directory.st_mode) || !parent.canRead() ||
                directory.st_dev != row.getLong("dev") || directory.st_ino != row.getLong("parent"))
                throw IOException("Папка приёма временно недоступна")
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return false
        }
        if (file.canonicalFile != file) return false
        fun sameFile(): Boolean {
            val s = Os.lstat(file.path)
            return OsConstants.S_ISREG(s.st_mode) && s.st_size == row.getLong("size") &&
                s.st_ino == row.getLong("inode") && s.st_dev == row.getLong("dev") &&
                s.st_mtime == row.getLong("mtime")
        }
        if (!sameFile()) return false
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(65536)
            var remaining = row.getLong("size")
            while (remaining > 0) {
                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (n <= 0) return false
                digest.update(buffer, 0, n)
                remaining -= n
            }
        }
        return digest.digest().hex() == row.getString("actual") && sameFile()
    }

    fun recover(scan: (String) -> Unit) {
        val rows = synchronized(lock) { pending.all.filterKeys { it !in active } }
        for ((id, raw) in rows) {
            synchronized(lock) {
                if (pending.getString(id, null) != raw || !active.add(id)) null else id
            } ?: continue
            try {
                val row = JSONObject(raw as String)
                val file = File(row.getString("path"))
                if (matches(file, row)) Publication(file, id, row).complete(scan)
                else pending.edit().remove(id).apply()
            } catch (_: Exception) {
                // Storage may be offline or permission revoked. Leave this record alone.
            } finally {
                synchronized(lock) { active.remove(id) }
            }
        }
    }
}
