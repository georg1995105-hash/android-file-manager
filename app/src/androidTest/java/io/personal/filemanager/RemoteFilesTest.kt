package io.personal.filemanager

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.RemoteFiles
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class RemoteFilesTest {
    @Test fun onlyCurrentFilesUnderApprovedRootCanBeManaged() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val fixture = Files.createTempDirectory(cache.toPath(), "tv-files-").toFile().canonicalFile
        val root = File(fixture, "root")
        val dir = File(root, "docs").apply { check(mkdirs()) }
        val outside = File(fixture, "private.txt").apply { writeText("private") }
        val file = File(dir, "sample.txt").apply { writeText("hello") }
        val link = File(dir, "link")
        val folderLink = File(root, "alias")
        try {
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            Files.createSymbolicLink(folderLink.toPath(), fixture.toPath())
            val remote = RemoteFiles(root)
            fun list(path: String) = remote.list(JSONObject().put("path", path)).getJSONArray("items")
            fun row() = list("docs").also { assertEquals(1, it.length()) }.getJSONObject(0)
            fun rejected(block: () -> Unit) = assertTrue(runCatching(block).isFailure)
            for (bad in listOf("..", "docs/../docs", "/docs", "alias", ".staging")) {
                rejected { list(bad) }
            }
            val folder = list("").also { assertEquals(1, it.length()) }.getJSONObject(0)
            assertFalse(folder.has("id"))
            val original = row()
            rejected { remote.shared(original.getString("id")) }
            val first = remote.file(original)
            assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", first.getString("sha256"))
            assertEquals(file, remote.shared(first.getString("id")).file)
            rejected { remote.delete(first) }
            rejected { remote.delete(first.put("confirmed", false)) }
            val modified = file.lastModified()
            file.writeText("world")
            file.setLastModified(modified)
            rejected { remote.delete(first.put("confirmed", true)) }
            assertEquals("world", file.readText())
            val stale = remote.file(row()).put("confirmed", true)
            val fresh = remote.file(row()).put("confirmed", true)
            rejected { remote.delete(stale) }
            rejected { remote.delete(JSONObject(fresh.toString()).put("sha256", "0".repeat(64))) }
            assertTrue(remote.delete(fresh).getBoolean("deleted"))
            rejected { remote.delete(fresh) }
            assertFalse(file.exists())
            assertTrue(dir.exists())
            assertEquals("private", outside.readText())
            file.writeText("new")
            val pending = remote.file(row()).put("confirmed", true)
            remote.revoke()
            rejected { remote.delete(pending) }
            rejected { list("") }
            assertEquals("new", file.readText())
        } finally {
            Files.deleteIfExists(link.toPath())
            Files.deleteIfExists(folderLink.toPath())
            fixture.deleteRecursively()
        }
    }
}
