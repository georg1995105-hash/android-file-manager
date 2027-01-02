package io.personal.filemanager

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.*
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run the two phases in separate instrumentation processes on the same install. */
@RunWith(AndroidJUnit4::class)
class DeliveryRestartTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir.canonicalFile, "delivery-restart")
    private val manager = (context.applicationContext as FileManagerApp).container.transfer
    private val ledger = TransferReceiptLedger(context)
    private val journal = manager.deliveries
    private val bytes = "received".toByteArray()
    private val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val key = "e".repeat(64)
    private val identity = "f".repeat(64)

    @Test fun stage() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("phase") == "stage")
        val receiver = IncomingTransfer(root.toPath(), root.toPath(), "received.bin",
            bytes.size.toLong(), hash, 1024L, true)
        receiver.append(0L, bytes.size, hash, bytes.inputStream())
        val saved = journal.publish(receiver, bytes.size.toLong(), hash, "test", key, identity)
        assertArrayEquals(bytes, saved.file.readBytes())
        assertNull(ledger.lookup(key, identity))
        // Deliberately leave between publication and the durable receipt.
    }

    @Test fun reopen() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("phase") == "reopen")
        kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeout(15000) { manager.initialRecovery.join() }
        }
        assertNotNull(ledger.lookup(key, identity))
        repeat(2) { journal.recover {} }
        val history = TransferHistory(context)
        val received = File(root, "received.bin")
        assertArrayEquals(bytes, received.readBytes())
        val entry = history.entries.value.single { it.path == received.path }
        assertEquals(hash, entry.sourceHash)
        assertEquals(hash, requireNotNull(ledger.lookup(key, identity)).getString("sha256"))
        assertNull(ledger.lookup(key, "9".repeat(64)))
    }
}
