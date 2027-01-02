package io.personal.filemanager.data

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.ops.ConflictPolicy
import io.personal.filemanager.data.ops.FileOperations
import io.personal.filemanager.data.ops.TrashStore
import io.personal.filemanager.data.transfer.TransferHistory
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class StorageRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = Files.createTempDirectory(context.cacheDir.toPath(), "fixture").toFile()
    private val src = File(root, "src").apply { mkdir() }
    private val dst = File(root, "dst").apply { mkdir() }
    private val trashRoot = File(root, TrashStore.TRASH_DIR)
    private val trash = TrashStore { trashRoot }
    private val ops = FileOperations(trash) { null }

    @After fun cleanup() { root.deleteRecursively() }

    @Test fun replacementCancellationAndConcurrentChangeKeepBothOriginals() {
        val source = File(src, "big.bin").apply { writeBytes(ByteArray(800000) { 42 }) }
        val destination = File(dst, source.name).apply { writeText("original") }
        var checks = 0
        val report = ops.copy(listOf(source), dst, ConflictPolicy.REPLACE, isCancelled = {
            assertEquals("original", destination.readText())
            ++checks >= 4
        })
        assertTrue(report.cancelled)
        assertEquals("original", destination.readText())
        assertTrue(trash.list(listOf(trashRoot)).isEmpty())
        assertEquals(listOf(source.name), dst.list()!!.toList())
        checks = 0
        val raced = ops.move(listOf(source), dst, ConflictPolicy.REPLACE, isCancelled = {
            if (++checks == 4) destination.appendText(" updated")
            false
        })
        assertFalse(raced.ok)
        assertTrue(source.isFile)
        assertEquals("original updated", destination.readText())
        val done = ops.move(listOf(source), dst, ConflictPolicy.REPLACE, isCancelled = {
            // Cancellation becomes visible only after the atomic rename.
            destination.length() == 800000L
        })
        assertFalse(done.cancelled)
        assertTrue(done.failed.toString(), done.ok)
        assertFalse(source.exists())
        assertEquals(800000L, destination.length())
        val prior = trash.list(listOf(trashRoot)).single()
        assertEquals("original updated", prior.payload.readText())
        assertEquals("original updated", trash.restore(prior).getOrThrow().readText())
        assertEquals(800000L, destination.length())
    }

    @Test fun crossVolumeMoveCannotDeleteANewChild() {
        val folder = File(src, "moving").apply { mkdirs() }
        File(folder, "old").writeText("old")
        val incoming = File(folder, "new")
        val cross = FileOperations(trash) { if (it.path.startsWith(dst.path)) "other" else "source" }
        val result = cross.move(listOf(folder), dst, ConflictPolicy.SKIP, isCancelled = {
            if (File(dst, "moving/old").exists() && !incoming.exists()) incoming.writeText("concurrent")
            false
        })
        assertFalse(result.ok)
        assertEquals("concurrent", incoming.readText())
        assertEquals("old", File(dst, "moving/old").readText())
    }

    @Test fun rescanFailureDoesNotInvalidateSavedHistory() {
        val isolated = object : android.content.ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences(root.name + name, mode)
        }
        val manager = io.personal.filemanager.data.transfer.TransferManager(isolated)
        val file = File(dst, "saved").apply { writeText("ok") }
        var scans = 0
        try {
            assertTrue(manager.recordReceived(file, 2, "", "fixture") { scans++; throw SecurityException() })
            assertEquals(1, scans)
            assertEquals(file.name, TransferHistory(isolated).entries.value.single().name)
            assertEquals("ok", file.readText())
        } finally {
            manager.stop()
            isolated.getSharedPreferences("transfer-history", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test fun parallelHistoryIsCompleteAfterReopening() {
        val isolated = object : android.content.ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences(root.name + name, mode)
        }
        val history = TransferHistory(isolated)
        val workers = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val tasks = (1..32).map { id ->
                workers.submit {
                    start.await()
                    val file = File(src, "transfer-$id").apply { writeText("ok") }
                    history.received(file, 2, "", "fixture")
                }
            }
            start.countDown()
            tasks.forEach { it.get(15, TimeUnit.SECONDS) }
            val saved = TransferHistory(isolated).entries.value
            assertEquals((1..32).map { "transfer-$it" }.toSet(), saved.map { File(it.path).name }.toSet())
            assertEquals(32, saved.size)
        } finally {
            workers.shutdownNow()
            isolated.getSharedPreferences("transfer-history", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
