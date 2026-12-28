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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Real native TLS protocol and actual local receiver bytes; disposable app test fixtures only. */
@RunWith(AndroidJUnit4::class)
class TransferBatchLifecycleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun consecutiveBatchesAndPartialFailureKeepOnlyPending() = runBlocking(Dispatchers.IO) {
        val manager = TransferManager(context)
        val session = manager.peerSession
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "batch-").toFile()
        val stem = "batch-${System.nanoTime()}"
        val a = File(root, "$stem-a.bin").apply { writeBytes(ByteArray(131073) { (it % 251).toByte() }) }
        val nested = File(root, "$stem-overlap").apply { mkdir() }
        val b = File(nested, "$stem-b.bin").apply { writeText("second") }
        val c = File(root, "$stem-c.bin").apply { writeText("third") }
        val d = File(root, "$stem-d.bin").apply { writeText("must not send changed file") }
        val results = listOf(a,b,c,d).map { File(manager.receivedDirectory, it.name) }
        val overlapResult = File(manager.receivedDirectory, "$stem-overlap/${b.name}")
        assertTrue(results.none { it.exists() })
        try {
            manager.start()
            withTimeout(20000) { while (!manager.state.value.running) delay(100) }
            val client = TransferClient(manager.state.value.addresses.first(), manager.state.value.fingerprint)
            val pair = async { client.pairTrusted(context, "Batch lifecycle fixture") }
            withTimeout(20000) {
                while (!pair.isCompleted && manager.state.value.approvals.isEmpty()) delay(100)
                manager.state.value.approvals.firstOrNull()?.let { manager.approve(it.id, true) }
                pair.await()
            }
            assertTrue(client.trusted)
            session.client = client
            session.connectedName = "Batch lifecycle fixture"
            val pin = requireNotNull(client.pin)
            fun queue(items: List<TransferManager.Shared>): TransferQueue =
                TransferQueue(context, session, "fixture", client.base, pin, client.trusted, items).also { session.queue = it }

            // Cancelled picker preparation must not publish files or erase a newer choice.
            val abandoned = requireNotNull(manager.share(listOf(a)))
            assertNotNull(abandoned.await())
            assertTrue(manager.abandonPreparation(abandoned))
            assertEquals(0, manager.state.value.shared)

            val first = requireNotNull(requireNotNull(manager.share(listOf(a))).await())
            assertFalse(manager.abandonPreparation(abandoned))
            assertTrue(manager.selectionMatches(first))
            session.armSendConsent(first, pin)
            assertFalse(session.consumeSendConsent(first, "different-pin"))
            assertTrue(session.consumeSendConsent(first, pin))
            assertFalse(session.consumeSendConsent(first, pin))
            val qa = queue(first)
            withTimeout(60000) { qa.send(manager, client) }
            assertEquals(1, qa.confirmedCount)
            assertTrue(qa.pending.isEmpty() && qa.uncertain.isEmpty())
            assertEquals(0, manager.state.value.shared)
            assertSame(client, session.client)
            assertArrayEquals(a.readBytes(), results[0].readBytes())

            // No Clear/reconnect/re-pair; exact same session, new explicit selection.
            // Overlapping folder+file selection must prepare and send only one path.
            val second = requireNotNull(requireNotNull(manager.share(listOf(nested,b))).await())
            assertEquals(1, second.size)
            val qb = queue(second)
            withTimeout(60000) { qb.send(manager, client) }
            assertEquals(1, qb.confirmedCount)
            assertTrue(qb.pending.isEmpty() && qb.uncertain.isEmpty())
            assertEquals(0, manager.state.value.shared)
            assertSame(client, session.client)
            assertTrue(manager.state.value.running)
            assertArrayEquals(b.readBytes(), overlapResult.readBytes())
            assertFalse(results[1].exists())

            // A confirmed first item is removed; the changed second original
            // has never been offered/committed and remains explicitly retryable.
            val partial = requireNotNull(requireNotNull(manager.share(listOf(c,d))).await())
            d.appendText(" changed")
            val qp = queue(partial)
            withTimeout(60000) { qp.send(manager, client) }
            assertEquals(1, qp.confirmedCount)
            assertEquals(listOf(d.name), qp.pending.map { it.name })
            assertTrue(qp.uncertain.isEmpty())
            assertEquals(listOf(d.name), manager.selectedFiles().map { it.name })
            assertArrayEquals(c.readBytes(), results[2].readBytes())
            assertFalse(results[3].exists())
            assertTrue(manager.state.value.running)
            assertTrue(manager.state.value.receiving.isEmpty())
            assertEquals("", manager.state.value.progress)
            manager.state.value.receiveNotice?.let {
                assertEquals("Файл получен", it.text)
                manager.acknowledgeReceiveNotice(it.id)
            }
            assertTrue(manager.dismissOutgoingQueue(qp))
            assertEquals(0, manager.state.value.shared)
            assertTrue(a.isFile && b.isFile && c.isFile && d.isFile)
            assertSame(client, session.client)
        } finally {
            session.discardQueue()
            TransferQueue.clearIfIdle(context, session)
            manager.stop()
            results.forEach { it.delete() }
            overlapResult.delete()
            overlapResult.parentFile?.delete() // unique fixture directory; never recursive on shared storage
            root.deleteRecursively()
        }
    }

    /**
     * The peer is a test-only pinned TLS endpoint with real IncomingTransfer
     * staging/finish. Faults happen after the actual durable file commit,
     * not before a fake success. No production authorization path is modified.
     */
    @Test fun lostCommitAckAndCancellationNeverReofferCommittedBytes() = runBlocking(Dispatchers.IO) {
        for (mode in listOf("reconciled", "unknown", "cancel-before-commit")) {
            val root = Files.createTempDirectory(context.cacheDir.toPath(), "ack-").toFile()
            val source = File(root, "fixture.bin").apply { writeBytes(ByteArray(65537) { (it % 251).toByte() }) }
            val hash = fileHashes(source).first
            val target = File(root, "destination").apply { mkdirs() }
            // The ungrouped fixture deliberately publishes into an isolated UUID
            // directory. The receiver returns the real committed file.
            val published = AtomicReference<File?>()
            val receiver = IncomingTransfer(File(root, ".staging").toPath(), target.toPath(), source.name,
                source.length(), hash, source.length())
            val key = "a".repeat(64)
            val pairId = "b".repeat(64)
            val offers = AtomicInteger()
            val commits = AtomicInteger()
            val deletes = AtomicInteger()
            val marker = AtomicBoolean()
            val putEntered = CountDownLatch(1)
            val releasePut = CountDownLatch(1)
            val manager = TransferManager(context)
            val session = manager.peerSession
            val (tls, pin) = TransferTls.context()
            val server = LocalHttpsServer(tls.serverSocketFactory) { r, out ->
                fun reply(value: JSONObject) = LocalHttpsServer.reply(out, 200, "application/json", value.toString().toByteArray())
                when {
                    r.path == "/pair" && r.method == "POST" -> reply(JSONObject().put("id", pairId))
                    r.path == "/pair/$pairId" && r.method == "GET" -> reply(JSONObject().put("token", "fixture-token").put("trusted", true))
                    r.path == "/batch" && r.method == "POST" -> reply(JSONObject().put("id", "fixture-batch"))
                    r.path == "/offer" && r.method == "POST" -> {
                        val offer = JSONObject(r.body.readBytes().toString(Charsets.UTF_8))
                        check(offer.getString("name") == source.name && offer.getLong("size") == source.length() && offer.getString("sha256") == hash)
                        offers.incrementAndGet()
                        reply(JSONObject().put("id", key))
                    }
                    r.path == "/upload/$key" && r.method == "GET" -> {
                        if (commits.get() == 0) reply(JSONObject().put("accepted", true).put("offset", receiver.offset()).put("done", false))
                        else if (mode == "reconciled") reply(JSONObject().put("accepted", true).put("offset", source.length())
                            .put("done", true).put("id", key).put("size", source.length()).put("sha256", hash))
                        // For unknown, close without response even though bytes are committed.
                    }
                    r.path == "/upload/$key" && r.method == "PUT" -> {
                        receiver.append(r.headers.getValue("x-offset").toLong(), r.length.toInt(), r.headers.getValue("x-sha256"), r.body)
                        putEntered.countDown()
                        if (mode == "cancel-before-commit") releasePut.await(20, TimeUnit.SECONDS)
                        reply(JSONObject().put("offset", receiver.offset()))
                    }
                    r.path == "/upload/$key" && r.method == "POST" -> {
                        synchronized(receiver) {
                            if (commits.get() == 0) {
                                // The original upload ID is idempotent. Verify that
                                // the marker was actually readable before commit.
                                val restored = TransferQueue.load(context, session)
                                marker.set(restored?.uncertain?.singleOrNull()?.hash == hash && restored?.pending?.isEmpty() == true)
                                published.set(receiver.finish().toFile())
                                commits.incrementAndGet()
                            }
                        }
                        // Intentionally drop the response after real commit.
                    }
                    r.path == "/upload/$key" && r.method == "DELETE" -> {
                        deletes.incrementAndGet()
                        receiver.close()
                        reply(JSONObject())
                    }
                    else -> error("Unexpected fixture request: ${r.method} ${r.path}")
                }
            }
            val serverJob = launch(Dispatchers.IO) { server.run() }
            try {
                val client = TransferClient("https://127.0.0.1:${server.port()}", pin)
                client.pair("", "fixture")
                assertTrue(client.trusted)
                session.client = client
                val items = requireNotNull(requireNotNull(manager.share(listOf(source))).await())
                val queue = TransferQueue(context, session, "fixture", client.base, pin, true, items)
                session.queue = queue
                if (mode == "cancel-before-commit") {
                    val send = launch(Dispatchers.IO) { queue.send(manager, client) }
                    session.job = send
                    assertTrue(putEntered.await(20, TimeUnit.SECONDS))
                    // Same queue must never admit a second concurrent sender.
                    assertTrue(runCatching { queue.send(manager, client) }.isFailure)
                    session.cancelOutgoing()
                    releasePut.countDown()
                    withTimeout(20000) { send.join() }
                    assertEquals(0, commits.get())
                    assertEquals(1, queue.pending.size)
                    assertTrue(queue.uncertain.isEmpty())
                    assertNull(published.get())
                    assertTrue(target.walkTopDown().none { it.isFile })
                } else {
                    withTimeout(90000) { queue.send(manager, client) }
                    assertEquals(1, commits.get())
                    assertTrue(marker.get())
                    assertTrue(queue.pending.isEmpty())
                    assertEquals(0, manager.state.value.shared)
                    val committed = requireNotNull(published.get()).canonicalFile
                    assertEquals(target.canonicalFile, committed.parentFile?.parentFile)
                    assertEquals(source.name, committed.name)
                    assertEquals(listOf(committed), target.walkTopDown().filter { it.isFile }.map { it.canonicalFile }.toList())
                    assertArrayEquals(source.readBytes(), committed.readBytes())
                    assertEquals(0, deletes.get())
                    if (mode == "reconciled") {
                        assertEquals(1, queue.confirmedCount)
                        assertTrue(queue.uncertain.isEmpty())
                    } else {
                        assertEquals(0, queue.confirmedCount)
                        assertEquals(hash, queue.uncertain.single().hash)
                        val recovered = requireNotNull(TransferQueue.load(context, session))
                        assertTrue(recovered.pending.isEmpty())
                        assertEquals(hash, recovered.uncertain.single().hash)
                        assertFalse(recovered.reconnect)
                        assertTrue(recovered.paused.value)
                    }
                }
                assertEquals(1, offers.get()) // never a new offer after any commit uncertainty
                assertTrue(source.isFile)
            } finally {
                releasePut.countDown()
                session.discardQueue()
                TransferQueue.clearIfIdle(context, session)
                server.close()
                withTimeout(10000) { serverJob.join() }
                receiver.close()
                root.deleteRecursively()
            }
        }
    }
}
