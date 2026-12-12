package io.personal.filemanager

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.TransferClient
import io.personal.filemanager.data.transfer.TransferManager
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URI

/** Opt-in pair of disposable emulators. Start receiver first and forward its HTTPS port. */
@RunWith(AndroidJUnit4::class)
class TransferSpaceTest {
    private val args = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val batch get() = requireNotNull(args.getString("fixture")).also { require(it.matches(Regex("space-[0-9]+"))) }
    private suspend fun start(manager: TransferManager) {
        manager.start()
        withTimeout(30000) { while (manager.state.value.addresses.isEmpty()) delay(100) }
    }

    @Test fun receiver() = runBlocking(Dispatchers.IO) {
        assumeTrue(args.containsKey("fixture"))
        val manager = TransferManager(context)
        val root = File(manager.receivedDirectory, batch)
        check(!root.exists())
        try {
            start(manager)
            android.util.Log.i("SpaceTest", "port=" + URI(manager.state.value.addresses.first()).port)
            withTimeout(240000) {
                while (manager.state.value.approvals.isEmpty()) delay(100)
                manager.approve(manager.state.value.approvals.single().id, true)
                val missing = File(root, "missing")
                while (!missing.exists()) delay(100)
                check(missing.delete())
                android.util.Log.i("SpaceTest", "copy deleted")
                while (!File(root, "offline").exists()) delay(100)
                check(File(root, "normal").readText() == "original")
                check(File(root, "changed").readText() == "original")
                delay(20000)
            }
        } finally {
            manager.stop()
            root.deleteRecursively()
        }
    }

    @Test fun sender() = runBlocking(Dispatchers.IO) {
        assumeTrue(args.containsKey("fixture") && args.containsKey("address"))
        val manager = TransferManager(context)
        val root = File(context.getExternalFilesDir(null), batch)
        check(root.mkdir())
        try {
            start(manager)
            val address = requireNotNull(args.getString("address"))
            val pin = TransferClient(address).inspect()
            assertNotEquals(manager.state.value.fingerprint, pin)
            val peer = TransferClient(address, pin)
            peer.pair("", "Space fixture")
            manager.peerSession.client = peer
            val names = listOf("normal", "changed", "missing", "keep", "offline")
            names.forEach { File(root, it).writeText("original") }
            manager.share(listOf(root))
            withTimeout(15000) { while (manager.selectedFiles().size != names.size) delay(100) }
            val items = manager.selectedFiles().associateBy { it.file.name }
            peer.beginBatch()
            suspend fun send(name: String) = requireNotNull(peer.send(items.getValue(name)) {})
                .also { assertTrue(it.item.canDelete) }
            val normal = send("normal")
            val keep = send("keep")
            val changed = send("changed")
            val missing = send("missing")
            manager.peerSession.receipts = listOf(normal, changed, missing, keep)
            changed.item.file.writeText("modified")
            changed.item.file.setLastModified(changed.item.modified)
            delay(1500)
            assertEquals(1, manager.freeSpace(peer, listOf(normal, changed, missing)))
            assertFalse(normal.item.file.exists())
            assertEquals("modified", changed.item.file.readText())
            assertTrue(missing.item.file.exists())
            assertTrue(keep.item.file.exists())
            android.util.Log.i("SpaceTest", "normal, selection, changed and missing passed")
            val offline = send("offline")
            manager.peerSession.receipts = listOf(offline)
            android.util.Log.i("SpaceTest", "disconnect now")
            val network = context.getSystemService(android.net.ConnectivityManager::class.java)
            withTimeout(30000) { while (network.activeNetwork != null) delay(100) }
            assertEquals(0, manager.freeSpace(peer, listOf(offline)))
            assertTrue(offline.item.file.exists())
            android.util.Log.i("SpaceTest", "offline passed")
            Unit
        } finally {
            manager.stop()
            root.deleteRecursively()
        }
    }
}
