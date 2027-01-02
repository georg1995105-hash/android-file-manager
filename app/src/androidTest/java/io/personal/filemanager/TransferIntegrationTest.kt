package io.personal.filemanager

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.DeliveryJournal
import io.personal.filemanager.data.transfer.IncomingTransfer
import io.personal.filemanager.data.transfer.TransferHistory
import io.personal.filemanager.data.transfer.TransferReceiptLedger
import io.personal.filemanager.data.transfer.TransferClient
import io.personal.filemanager.data.transfer.confirmedDelivery
import io.personal.filemanager.data.transfer.TransferManager
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class TransferIntegrationTest {
    private class FaultingHistory(base: android.content.Context) : android.content.ContextWrapper(base) {
        @Volatile var failHistory = false
        @Volatile var rejectCommit = false
        override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
            val prefs = super.getSharedPreferences(name, mode)
            if (name != "transfer-history") return prefs
            return object : android.content.SharedPreferences by prefs {
                override fun edit(): android.content.SharedPreferences.Editor {
                    if (failHistory) throw java.io.IOException("synthetic history outage")
                    val edit = prefs.edit()
                    if (!rejectCommit) return edit
                    return object : android.content.SharedPreferences.Editor by edit {
                        override fun putString(key: String?, value: String?) = this
                        override fun commit() = false
                    }
                }
            }
        }
    }

    @Test fun interruptedPublicationRecoversOnceAndRejectsChangedBytes() {
        val ctx = FaultingHistory(InstrumentationRegistry.getInstrumentation().targetContext)
        val root = File(ctx.filesDir.canonicalFile, "delivery-" + java.util.UUID.randomUUID())
        val history = TransferHistory(ctx)
        val receipts = TransferReceiptLedger(ctx)
        val journal = DeliveryJournal(ctx, history, receipts)
        val bytes = "complete".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val identity = "c".repeat(64)
        try {
            val occupied = File(root, "claimed")
            IncomingTransfer(root.toPath(), root.toPath(), occupied.name, bytes.size.toLong(),
                hash, 1024L, true).use { incoming ->
                incoming.append(0L, bytes.size, hash, bytes.inputStream())
                try {
                    incoming.finish { _, target, _ -> target.toFile().writeText("existing") }
                    fail("Concurrent writer was overwritten")
                } catch (_: java.nio.file.FileAlreadyExistsException) {
                    assertEquals("existing", occupied.readText())
                }
            }
            for ((i, key) in listOf("a".repeat(64), "b".repeat(64)).withIndex()) {
                val receiver = IncomingTransfer(root.toPath(), root.toPath(), "result$i",
                    bytes.size.toLong(), hash, 1024L, true)
                receiver.append(0L, bytes.size, hash, bytes.inputStream())
                val published = journal.publish(receiver, bytes.size.toLong(), hash, "test", key, identity)
                assertTrue(published.file.exists())
                ctx.failHistory = true
                assertFalse(published.complete {})
                ctx.failHistory = false
                if (i == 1) published.file.writeBytes("tampered".toByteArray())
            }
            val fresh = TransferHistory(ctx)
            val reopened = DeliveryJournal(ctx, fresh, receipts)
            val detached = File(root.parentFile, root.name + "-offline")
            assertTrue(root.renameTo(detached))
            try {
                reopened.recover {}
                assertFalse(fresh.entries.value.any { it.path.startsWith(root.path + "/") })
            } finally {
                assertTrue(detached.renameTo(root))
            }
            repeat(2) { reopened.recover {} }
            val restored = fresh.entries.value.filter { it.path.startsWith(root.path + "/") }
            assertEquals(1, restored.size)
            assertEquals("result0", restored.single().name)
            assertEquals(hash, restored.single().sourceHash)
            assertArrayEquals("tampered".toByteArray(), File(root, "result1").readBytes())
            assertNotNull(receipts.lookup("a".repeat(64), identity))
            assertNull(receipts.lookup("a".repeat(64), "d".repeat(64)))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun tlsPairingAndTwoWayTransfer() = tlsTransfer(false)
    @Test fun savedPullSurvivesHistoryOutage() = tlsTransfer(true)

    private fun tlsTransfer(failHistory: Boolean) = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val faults = FaultingHistory(context)
        val manager = TransferManager(faults)
        val fixtures = File(context.cacheDir, "transfer-integration-${System.nanoTime()}").apply { mkdirs() }
        val name = "fixture-${System.nanoTime()}"
        val copies = listOf(File(manager.receivedDirectory, "$name.apk"), File(manager.receivedDirectory, "$name (1).apk"))
        check(copies.none { it.exists() })
        try {
            manager.start()
            withTimeout(15000) { while (!manager.state.value.running) { delay(100); if (manager.state.value.message.startsWith("Не удалось")) error(manager.state.value.message) } }
            val state = manager.state.value
            val address = state.addresses.first()
            val pin = TransferClient(address).inspect()
            assertEquals(state.fingerprint, pin)
            try { TransferClient(address, "wrong").api("/files"); fail("Wrong pin accepted") } catch (_: Exception) { }
            val client = TransferClient(address, pin)
            try { client.api("/files"); fail("Unauthenticated list accepted") } catch (_: Exception) { }
            val pairing = async { client.pair("", "Integration fixture") }
            withTimeout(15000) { while (manager.state.value.approvals.isEmpty()) delay(100) }
            assertTrue(client.token.isBlank())
            manager.approve(manager.state.value.approvals.single().id, true)
            withTimeout(15000) { pairing.await() }
            val data = ByteArray(2 * 1024 * 1024 + 23) { (it % 251).toByte() }
            val file = File(fixtures, "$name.apk").apply { writeBytes(data) }
            manager.share(listOf(file))
            withTimeout(15000) { while (manager.selectedFiles().isEmpty()) delay(100) }
            faults.failHistory = failHistory
            val receipt = withTimeout(60000) { requireNotNull(client.send(manager.selectedFiles().single()) {}) }
            assertFalse(receipt.item.canDelete) // staging/cache is never a user original

            for (method in listOf("POST", "GET")) {
                val status = client.api("/upload/${receipt.key}", method)
                assertTrue(confirmedDelivery(status, receipt.key, receipt.item.hash, receipt.item.size))
            }
            assertTrue(copies.first().isFile)
            assertFalse(copies.last().exists())
            val remote = client.api("/files").getJSONArray("files").getJSONObject(0)
            faults.failHistory = false
            faults.rejectCommit = failHistory
            var result = ""
            client.receive(remote, manager) { result = it }
            assertTrue(result, result.contains(copies.last().name))
            assertEquals(failHistory, result.contains("Не удалось сохранить историю"))
            assertFalse(File(manager.receivedDirectory, "$name (2).apk").exists())
            val results = copies.filter { it.isFile }
            assertEquals(2, results.size)
            results.forEach { assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(data), MessageDigest.getInstance("SHA-256").digest(it.readBytes())) }
        } finally {
            manager.stop()
            fixtures.deleteRecursively()
            copies.forEach { it.delete() }
        }
    }

    /** Exercise the exact HTTP endpoint encoded into the QR, not the separate TLS app transport. */
    @Test fun qrBrowserUploadSavesExactBytes() = browserTransfer(false)
    @Test fun repeatedCommitSurvivesHistoryOutage() = browserTransfer(true)

    private fun browserTransfer(failHistory: Boolean) = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val faults = FaultingHistory(context)
        val manager = TransferManager(faults)
        val name = "qr-tv-test-${System.nanoTime()}.bin"
        val expected = ByteArray(128 * 1024 + 17) { (it % 251).toByte() }
        try {
            manager.start()
            withTimeout(15000) { while (!manager.state.value.running) {
                delay(100)
                check(!manager.state.value.message.startsWith("Не удалось")) { manager.state.value.message }
            } }
            val address = java.net.URI(manager.state.value.browserAddresses.first())
            fun request(method: String, path: String, body: ByteArray = byteArrayOf(),
                        headers: Map<String, String> = emptyMap()): String {
                // Raw socket matches browser HTTP while keeping Android's app cleartext policy unchanged.
                return java.net.Socket().use { socket ->
                    socket.connect(java.net.InetSocketAddress(address.host, address.port), 5000)
                    socket.soTimeout = 15000
                    val head = buildString {
                        append("$method $path HTTP/1.1\r\nHost: ${address.host}:${address.port}\r\n")
                        append("Content-Length: ${body.size}\r\nConnection: close\r\n")
                        headers.forEach { (key, value) -> append("$key: $value\r\n") }
                        append("\r\n")
                    }
                    socket.getOutputStream().apply { write(head.toByteArray(Charsets.US_ASCII)); write(body); flush() }
                    val response = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
                    assertTrue(response.take(300), response.startsWith("HTTP/1.1 200 "))
                    response.substringAfter("\r\n\r\n")
                }
            }
            assertTrue(request("GET", "/").contains("Выбрать файлы"))
            assertTrue(request("GET", "/appjs").isNotBlank())
            val pair = org.json.JSONObject(request("POST", "/pair", """{"name":"QR browser test"}""".toByteArray())).getString("id")
            assertTrue(org.json.JSONObject(request("GET", "/pair/$pair")).isNull("token"))
            manager.approve(pair, true)
            val token = org.json.JSONObject(request("GET", "/pair/$pair")).getString("token")
            val auth = mapOf("Authorization" to "Bearer $token")
            val batch = org.json.JSONObject(request("POST", "/batch", headers = auth)).getString("id")
            val offer = org.json.JSONObject().put("name", name).put("size", expected.size).put("batch", batch)
            val id = org.json.JSONObject(request("POST", "/offer", offer.toString().toByteArray(), auth)).getString("id")
            val uploaded = org.json.JSONObject(request("PUT", "/upload/$id", expected, auth + ("X-Offset" to "0")))
            assertEquals(expected.size.toLong(), uploaded.getLong("offset"))
            faults.failHistory = failHistory
            assertFalse(org.json.JSONObject(request("POST", "/upload/$id", headers = auth)).has("sha256"))
            assertEquals(failHistory, manager.state.value.receiveNotice?.text.orEmpty().contains("Не удалось сохранить историю"))
            // Retrying a lost completion acknowledgement must not publish a duplicate.
            request("POST", "/upload/$id", headers = auth)
            assertTrue(org.json.JSONObject(request("GET", "/upload/$id", headers = auth)).getBoolean("done"))
            assertArrayEquals(expected, File(manager.receivedDirectory, name).readBytes())
            assertFalse(File(manager.receivedDirectory,name.removeSuffix(".bin")+" (1).bin").exists())
        } finally {
            manager.stop()
            File(manager.receivedDirectory, name).delete()
        }
    }
}
