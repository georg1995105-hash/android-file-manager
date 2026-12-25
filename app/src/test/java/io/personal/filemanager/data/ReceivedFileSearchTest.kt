package io.personal.filemanager.data

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReceivedFileSearchTest {
    @get:Rule val temp = TemporaryFolder()

    private fun fixture(root: File, path: String, contents: String = "real bytes"): File =
        File(root, path).apply { parentFile!!.mkdirs(); writeText(contents) }.canonicalFile

    @Test fun findsRealUnindexedReceivedDocumentByLiteralNameAndStat() {
        val root = temp.newFolder("shared")
        val file = fixture(root, "Download/Передача/Receipt_100%.txt", "actual receipt")
        val result = mergeReceivedSearch(emptyList(), listOf(file.path), listOf(root),
            "  RECEIPT_100%  ", 300, mimeTypeFor = { "text/plain" }).single()
        assertEquals(file.path, result.path)
        assertEquals(file.length(), result.size)
        assertEquals(file.lastModified(), result.lastModified)
        assertEquals("text/plain", result.mimeType)
        assertNull(result.mediaId)
        assertFalse(result.isDirectory)
        assertTrue(mergeReceivedSearch(emptyList(), listOf(file.path), listOf(root), "missing", 300).isEmpty())
    }

    @Test fun prefersIndexedEntryAndDeduplicatesCanonicalReceiptPaths() {
        val root = temp.newFolder("shared")
        val file = fixture(root, "Download/receipt.txt")
        val indexed = FileEntry.from(file).copy(mediaId = 12L, mimeType = "text/plain")
        val result = mergeReceivedSearch(listOf(indexed), listOf(file.path, file.path), listOf(root), "receipt", 300)
        assertEquals(listOf(indexed), result)
        assertEquals(1, mergeReceivedSearch(emptyList(), listOf(file.path, file.path), listOf(root), "receipt", 300).size)
    }

    @Test fun excludesDeletedOutsideHiddenSystemPrivateAndReplacedLink() {
        val root = temp.newFolder("shared")
        val outside = fixture(temp.newFolder("private"), "receipt.txt")
        val hidden = fixture(root, "Download/.staging/receipt.txt")
        val data = fixture(root, "Android/data/receipt.txt")
        val obb = fixture(root, "Android/obb/receipt.txt")
        val directory = File(root, "Download/receipt-folder").apply { mkdirs() }
        val deleted = fixture(root, "Download/deleted-receipt.txt").apply { delete() }
        val link = File(root, "Download/link-receipt.txt")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        val safe = fixture(root, "Download/safe-receipt.txt")
        val result = mergeReceivedSearch(emptyList(),
            listOf(outside.path, hidden.path, data.path, obb.path, directory.path, deleted.path, link.path, safe.path),
            listOf(root), "receipt", 300)
        assertEquals(listOf(safe.path), result.map { it.path })
    }

    @Test fun usesAllAllowedMountedRootsAndKeepsExistingSortAndLimit() {
        val root = temp.newFolder("shared")
        val removable = temp.newFolder("removable")
        val oldest = fixture(root, "Download/receipt-old.txt").apply { assertTrue(setLastModified(1_000L)) }
        val newest = fixture(removable, "custom-folder/receipt-new.txt").apply { assertTrue(setLastModified(3_000L)) }
        val middle = fixture(root, "Download/receipt-middle.txt").apply { assertTrue(setLastModified(2_000L)) }
        val index = FileEntry.from(middle)
        val results = mergeReceivedSearch(listOf(index), listOf(oldest.path, newest.path), listOf(root, removable), "receipt", 2)
        assertEquals(listOf(newest.path, middle.path), results.map { it.path })
        assertEquals(index, results[1])
    }

    @Test fun cancellationIsNotSwallowed() {
        val root = temp.newFolder("shared")
        val file = fixture(root, "receipt.txt")
        var count = 0
        try {
            mergeReceivedSearch(emptyList(), listOf(file.path), listOf(root), "receipt", 300,
                checkActive = { if (++count == 2) throw CancellationException() })
            fail("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertEquals(2, count)
        }
    }
}
