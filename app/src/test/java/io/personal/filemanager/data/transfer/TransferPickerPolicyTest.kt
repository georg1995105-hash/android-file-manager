package io.personal.filemanager.data.transfer

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TransferPickerPolicyTest {
    @get:Rule val temp = TemporaryFolder()

    private fun fixture(root: File, path: String): File =
        File(root, path).apply { parentFile!!.mkdirs(); writeText("actual bytes") }.canonicalFile

    @Test fun exactSelectedOriginalsAcrossMountedRootsAreNotCopied() {
        val primary = TransferPickerPolicy.root(temp.newFolder("primary"))!!
        val sd = TransferPickerPolicy.root(temp.newFolder("sd"))!!
        val first = fixture(primary, "Download/a.txt")
        val second = fixture(sd, "Documents/b.txt").apply { setReadOnly() }
        val selected = listOf(first, second)
        val result = TransferPickerPolicy.confirm(selected, listOf(primary, sd))
        assertEquals(selected, result)
        assertSame(first, result[0])
        assertSame(second, result[1])
        assertEquals("actual bytes", second.readText())
        assertTrue(TransferPickerPolicy.readableDirectory(primary, listOf(primary, sd)))
        assertTrue(TransferPickerPolicy.readableDirectory(first.parentFile!!, listOf(primary, sd)))
    }

    @Test fun staleOutsidePrivateAndSymlinkPathsCannotBeSubmitted() {
        val root = TransferPickerPolicy.root(temp.newFolder("shared"))!!
        val outside = fixture(temp.newFolder("private"), "outside.txt")
        val hidden = fixture(root, ".staging/file.txt")
        val data = fixture(root, "Android/data/file.txt")
        val obb = fixture(root, "Android/obb/file.txt")
        val deleted = fixture(root, "deleted.txt").apply { delete() }
        val link = File(root, "linked.txt")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        val valid = fixture(root, "Download/valid.txt")
        assertTrue(TransferPickerPolicy.readableFile(valid, listOf(root)))
        for (file in listOf(outside, hidden, data, obb, deleted, link)) {
            assertFalse(TransferPickerPolicy.readableFile(file, listOf(root)))
            try {
                TransferPickerPolicy.confirm(listOf(file), listOf(root))
                fail("Unsafe selection allowed: " + file.name)
            } catch (_: IllegalArgumentException) {}
        }
        assertFalse(TransferPickerPolicy.readableDirectory(data.parentFile!!, listOf(root)))
    }

    @Test fun duplicateDirectoryAndOutOfBoundsSelectionRejected() {
        val root = TransferPickerPolicy.root(temp.newFolder("shared"))!!
        val file = fixture(root, "one.txt")
        for (bad in listOf(emptyList(), listOf(file, file), listOf(root), List(101) { file })) {
            try {
                TransferPickerPolicy.confirm(bad, listOf(root))
                fail("Invalid selection accepted")
            } catch (_: IllegalArgumentException) {}
        }
    }
}
