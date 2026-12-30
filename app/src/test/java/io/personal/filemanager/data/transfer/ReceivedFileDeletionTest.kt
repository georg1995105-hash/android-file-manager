package io.personal.filemanager.data.transfer

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class ReceivedFileDeletionTest {
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    @Test fun exactReceivedBytesCanBeRemovedButReplacementCannot() {
        val dir = Files.createTempDirectory("received-delete-").toFile().canonicalFile
        try {
            val file = File(dir, "received.bin")
            val original = byteArrayOf(1, 2, 3)
            file.writeBytes(byteArrayOf(4, 5, 6))
            assertFalse(ReceivedFileDeletion.remove(file, 3, sha(original)))
            assertArrayEquals(byteArrayOf(4, 5, 6), file.readBytes())
            assertFalse(ReceivedFileDeletion.remove(file, 3, ""))
            assertTrue(file.exists())
            file.writeBytes(original)
            assertTrue(ReceivedFileDeletion.remove(file, 3, sha(original)))
            assertFalse(file.exists())
            assertTrue(ReceivedFileDeletion.remove(file, 3, sha(original)))
            assertFalse(ReceivedFileDeletion.remove(File(dir, "offline/missing.bin"), 3, sha(original)))
        } finally { dir.deleteRecursively() }
    }

    @Test fun linksCannotDeleteAnOriginalEvenWithSameBytes() {
        val dir = Files.createTempDirectory("received-link-").toFile().canonicalFile
        try {
            val bytes = byteArrayOf(7, 8, 9)
            val original = File(dir, "original.bin").apply { writeBytes(bytes) }
            val link = File(dir, "link.bin")
            Files.createSymbolicLink(link.toPath(), original.toPath())
            assertFalse(ReceivedFileDeletion.remove(link, 3, sha(bytes)))
            assertArrayEquals(bytes, original.readBytes())
            val sub = File(dir, "sub").apply { mkdir() }
            val inside = File(sub, "same.bin").apply { writeBytes(bytes) }
            val alias = File(dir, "alias")
            Files.createSymbolicLink(alias.toPath(), sub.toPath())
            assertFalse(ReceivedFileDeletion.remove(File(alias, "same.bin"), 3, sha(bytes)))
            assertArrayEquals(bytes, inside.readBytes())
        } finally { dir.deleteRecursively() }
    }
}
