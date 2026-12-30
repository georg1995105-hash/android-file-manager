package io.personal.filemanager.data.transfer

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** Only remove the received object authenticated by its persisted content digest. */
internal object ReceivedFileDeletion {
    fun remove(file: File, size: Long, expectedSha256: String): Boolean = runCatching {
        if (file.absoluteFile != file.canonicalFile) return false
        val path = file.toPath()
        val parent = path.parent ?: return false
        if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return false
        // An unavailable volume is not proof of an absent file.
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return true
        if (size < 0 || !expectedSha256.matches(Regex("[a-f0-9]{64}"))) return false
        fun attrs() = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        val before = attrs()
        if (!before.isRegularFile || before.size() != size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { stream ->
            val buffer = ByteArray(256 * 1024)
            var remaining = size
            while (remaining > 0) {
                val n = stream.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (n <= 0) return false
                digest.update(buffer, 0, n)
                remaining -= n
            }
            if (stream.read() != -1) return false
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        if (actual != expectedSha256) return false
        val after = attrs()
        if (!after.isRegularFile || after.size() != before.size() ||
            after.lastModifiedTime() != before.lastModifiedTime() ||
            after.creationTime() != before.creationTime() ||
            after.fileKey() != before.fileKey() ||
            file.absoluteFile != file.canonicalFile) return false
        Files.delete(path)
        true
    }.getOrDefault(false)
}
