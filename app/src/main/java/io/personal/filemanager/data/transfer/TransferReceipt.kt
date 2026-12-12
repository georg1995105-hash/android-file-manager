package io.personal.filemanager.data.transfer

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Exists only for the lifetime of the pinned connection and the current selection. */
data class TransferReceipt(val item: TransferManager.Shared, val key: String)

internal data class FileStamp(val device: Long, val inode: Long, val seconds: Long, val nanos: Long)

internal fun File.stamp(): FileStamp? = runCatching {
    check(absoluteFile == canonicalFile)
    val stat = Os.lstat(absolutePath)
    check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L)
    val nanos = if (android.os.Build.VERSION.SDK_INT >= 27) stat.st_ctim.tv_nsec else 0L
    FileStamp(stat.st_dev, stat.st_ino, stat.st_ctime, nanos)
}.getOrNull()

// A fresh challenge binds the reply to a new read of the saved bytes.
// The offer's hash or a cached acknowledgement alone cannot answer it.
internal fun fileHashes(file: File, challenge: String? = null, checkActive: () -> Unit = {}): Pair<String, String?> {
    val digest = MessageDigest.getInstance("SHA-256")
    val proof = challenge?.let { MessageDigest.getInstance("SHA-256").apply { update(it.toByteArray()) } }
    Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).use { input ->
        val buffer = ByteArray(256 * 1024)
        while (true) {
            checkActive()
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
            proof?.update(buffer, 0, n)
        }
    }
    fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }
    return digest.hex() to proof?.hex()
}

internal suspend fun TransferReceipt.verify(peer: TransferClient, challenge: String): Boolean {
    val job = currentCoroutineContext()
    if (!item.unchanged()) return false
    val (hash, proof) = fileHashes(item.file, challenge) { job.ensureActive() }
    if (hash != item.hash || !item.unchanged()) return false
    job.ensureActive()
    val reply = peer.api("/verify/$key", "POST", JSONObject().put("challenge", challenge))
    return reply.getString("proof") == proof && reply.getString("id") == key
}
