package io.personal.filemanager

import android.content.ClipData
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.*
import io.personal.filemanager.ui.transfer.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Existing signed trust + real URI bytes, no external traffic or owner media. */
@RunWith(AndroidJUnit4::class)
class TransferV71ScenarioTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun trustedForegroundAndBothSourcesDeliverActualBytesWithoutReprompt() = runBlocking(Dispatchers.IO) {
        val manager = TransferManager(context)
        val session = manager.peerSession
        val root = File(context.cacheDir, "imported-files/v71-${System.nanoTime()}").apply { check(mkdirs()) }
        val photo = File(root, "qa-${root.name}.png").apply { writeBytes(byteArrayOf(1,2,3,4,5)) }
        val document = File(root, "qa-${root.name}.txt").apply { writeText("v71 fixture document") }
        val mediaIntent = transferSourceIntent(TransferSource.GALLERY)
        val fileIntent = transferSourceIntent(TransferSource.FILES)
        assertEquals(Intent.ACTION_GET_CONTENT, mediaIntent.action)
        assertEquals(Intent.ACTION_GET_CONTENT, fileIntent.action)
        assertNull(mediaIntent.`package`)
        assertNull(fileIntent.`package`)
        assertArrayEquals(arrayOf("image/*", "video/*"), mediaIntent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
        assertTrue(mediaIntent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertTrue(fileIntent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertTrue(mediaIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val photoUri = FileProvider.getUriForFile(context, context.packageName + ".files", photo)
        val docUri = FileProvider.getUriForFile(context, context.packageName + ".files", document)
        val galleryResult = Intent().setData(photoUri).apply { clipData = ClipData.newRawUri("fixture", photoUri) }
        val fileResult = Intent().setData(docUri)
        assertEquals(listOf(photoUri), selectedTransferUris(galleryResult))
        assertEquals(listOf(docUri), selectedTransferUris(fileResult))
        val received = listOf(photo, document).map { File(manager.receivedDirectory, it.name) }
        val staged = mutableListOf<File>()
        try {
            // Establish the exact same authorized flow as owner device pairing.
            manager.start()
            withTimeout(20_000) { while (!manager.state.value.running) delay(50) }
            val first = TransferClient(manager.state.value.addresses.first(), manager.state.value.fingerprint)
            val pair = async { first.pairTrusted(context, "v71 fixture") }
            withTimeout(20_000) {
                while (!pair.isCompleted && manager.state.value.approvals.isEmpty()) delay(50)
                manager.state.value.approvals.firstOrNull()?.let { manager.approve(it.id, true) }
                pair.await()
            }
            assertTrue(first.trusted)
            val savedPin = requireNotNull(first.pin)
            manager.stop()
            // No Receive button, no browser listener and no new trust approval.
            manager.foregroundOpened()
            withTimeout(10_000) { while (!manager.state.value.running) delay(50) }
            assertTrue(manager.state.value.browserAddresses.isEmpty())
            assertEquals(savedPin, manager.state.value.fingerprint)
            val endpoint = manager.state.value.addresses.first()
            val unknown = TransferClient(endpoint, savedPin)
            assertTrue(runCatching { unknown.pair("00000000", "unpaired fixture") }.isFailure)
            assertTrue(manager.state.value.approvals.isEmpty())
            val peer = TransferClient(endpoint, savedPin)
            withTimeout(5_000) { peer.pairTrusted(context, "v71 fixture", automatic = true) }
            assertTrue(peer.trusted)
            assertTrue(manager.state.value.approvals.isEmpty())
            session.client = peer
            session.connectedName = "v71 fixture"
            for ((result, original) in listOf(galleryResult to photo, fileResult to document)) {
                val copies = LocalShareFiles.stage(context, selectedTransferUris(result), false)
                staged += copies
                assertEquals(1, copies.size)
                assertNotEquals(original.canonicalPath, copies.single().canonicalPath)
                assertArrayEquals(original.readBytes(), copies.single().readBytes())
                val items = requireNotNull(requireNotNull(manager.share(copies)).await())
                session.armSendConsent(items, savedPin)
                assertTrue(session.consumeSendConsent(items, savedPin))
                val queue = TransferQueue(context, session, "v71 fixture", peer.base, savedPin, true, items)
                session.queue = queue
                withTimeout(40_000) { queue.send(manager, peer) }
                assertEquals(1, queue.confirmedCount)
                assertTrue(queue.pending.isEmpty() && queue.uncertain.isEmpty())
                assertArrayEquals(original.readBytes(), File(manager.receivedDirectory, original.name).readBytes())
                session.queue = null
            }
            assertSame(peer, session.client)
            manager.foregroundClosed()
            withTimeout(5_000) { while (manager.state.value.running) delay(50) }
        } finally {
            manager.stop()
            received.forEach { it.delete() }
            staged.forEach { if (it.canonicalPath.startsWith(context.cacheDir.canonicalPath + "/transfer-selected/")) it.delete() }
            root.deleteRecursively()
        }
    }
}
