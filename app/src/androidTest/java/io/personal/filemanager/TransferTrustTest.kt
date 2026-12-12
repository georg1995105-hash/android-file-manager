package io.personal.filemanager

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class TransferTrustTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun start(manager: TransferManager): TransferClient {
        manager.start()
        withTimeout(20000) { while (!manager.state.value.running) delay(100) }
        return TransferClient(manager.state.value.addresses.first(), manager.state.value.fingerprint)
    }

    @Test fun trustResumeAndRevoke() = runBlocking(Dispatchers.IO) {
        val manager = TransferManager(context)
        val root = Files.createTempDirectory(context.filesDir.toPath(), "trusted-").toFile().canonicalFile
        val source = File(root, "fixture-${System.nanoTime()}.bin").apply { writeText("verified") }
        val copy = File(manager.receivedDirectory, source.name)
        check(!copy.exists())
        try {
            val client = start(manager)
            val denied = client.api("/pair", "POST", JSONObject().put("name", "test")).getString("id")
            manager.approve(denied, false)
            assertTrue(runCatching { client.api("/pair/$denied") }.isFailure)
            val attempt = async { client.pairTrusted(context, "phone") }
            withTimeout(15000) {
                while (!attempt.isCompleted && manager.state.value.approvals.isEmpty()) delay(100)
                manager.state.value.approvals.firstOrNull()?.let { manager.approve(it.id, true) }
                attempt.await()
            }
            assertTrue(client.trusted)
            assertTrue(client.api("/space").getLong("free") > 0)
            val request = JSONObject().put("path", "")
            assertTrue(runCatching { client.api("/remote/list", "POST", request) }.isFailure)
            val device = manager.access.connected.value.single().id
            manager.access.manage(device, root) {}
            val row = client.api("/remote/list", "POST", request).getJSONArray("items").getJSONObject(0)
            val remote = client.api("/remote/file", "POST", row)
            assertEquals(source.name, remote.getString("name"))
            manager.access.manage(device, null) {}
            assertTrue(runCatching { client.api("/remote/delete", "POST", remote.put("confirmed", true)) }.isFailure)
            assertTrue(source.isFile)

            val hash = fileHashes(source).first
            val offer = JSONObject().put("name", source.name).put("size", source.length()).put("sha256", hash).put("resume", true)
            val id = client.api("/offer", "POST", offer).getString("id")
            val prefix = "ver".toByteArray()
            client.api("/upload/$id", "PUT", bytes = prefix, headers = mapOf("X-Offset" to "0", "X-SHA256" to "ver".transferHash()))
            manager.stop()
            val next = start(manager)
            next.pairTrusted(context, "phone", automatic = true)
            assertTrue(manager.state.value.approvals.isEmpty())
            assertTrue(runCatching { next.api("/remote/list", "POST", request) }.isFailure)
            val item = TransferManager.Shared(source, source.name, source.length(), source.lastModified(), hash)
            val offsets = mutableListOf<Long>()
            assertNotNull(next.send(item, onBytes = { offsets.add(it) }) {})
            assertEquals(listOf(3L, 8L), offsets)
            assertEquals("verified", copy.readText())
            assertTrue(manager.history.entries.value.first().verified)
            manager.forgetDevices()
            assertTrue(runCatching { next.api("/files") }.isFailure)
            assertTrue(runCatching { next.pairTrusted(context, "phone", automatic = true) }.isFailure)
        } finally {
            manager.stop()
            copy.delete()
            root.deleteRecursively()
        }
    }

    @Test fun queuePreservesOrderAndPause() = runBlocking(Dispatchers.IO) {
        val session = TransferPeerSession(context)
        val root = Files.createTempDirectory(context.filesDir.toPath(), "queue-").toFile()
        check(!File(context.noBackupFilesDir, "transfer-queue.json").exists())
        try {
            val files = listOf("a", "b").map { name ->
                val source = File(root, name).apply { writeText(name) }
                TransferManager.Shared(source, name, 1, source.lastModified(), fileHashes(source).first)
            }
            val q = TransferQueue(context, session, "fixture", "https://127.0.0.1:1234", "pin", true, files)
            session.queue = q
            q.move(files.last(), -1)
            q.pause(true)
            q.save()
            val loaded = requireNotNull(TransferQueue.load(context, session))
            assertTrue(loaded.paused.value)
            assertFalse(loaded.reconnect)
            assertEquals(listOf("b", "a"), loaded.pending.map { it.name })
            assertTrue(loaded.pending.none { it.canDelete })
            session.discardQueue()
            TransferQueue.clearIfIdle(context, session)
            assertNull(TransferQueue.load(context, session))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun verifyApkAndRejectReplacement() = runBlocking(Dispatchers.IO) {
        val history = TransferHistory(context)
        val apk = File.createTempFile("apk-check-", ".apk", context.cacheDir)
        try {
            File(InstrumentationRegistry.getInstrumentation().context.applicationInfo.sourceDir).copyTo(apk, overwrite = true)
            history.received(apk, apk.length(), fileHashes(apk).first, "fixture")
            val entry = history.entries.value.first()
            val checked = history.prepareApk(entry)
            assertEquals(entry.apkHash, fileHashes(checked).first)
            checked.delete()
            apk.writeText("modified")
            assertTrue(runCatching { history.prepareApk(entry) }.isFailure)
            history.received(apk, apk.length(), "", "browser")
            assertFalse(history.entries.value.first().installable)
        } finally { apk.delete() }
    }
}
