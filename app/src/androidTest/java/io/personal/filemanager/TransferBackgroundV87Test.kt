package io.personal.filemanager

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class TransferBackgroundV87Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun busyPreparationRequiresExactLiveOperation() = runBlocking(Dispatchers.IO) {
        val manager = TransferManager(context)
        val session = manager.peerSession
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "owner-v87-").toFile()
        val source = File(directory, "selected.bin").apply { writeBytes(ByteArray(65537) { (it % 251).toByte() }) }
        val operation = Job()
        val stranger = Job()
        try {
            session.job = operation
            session.busy = true
            assertNull(manager.share(listOf(source)))
            assertNull(manager.shareForOperation(listOf(source), stranger))
            val prepared = requireNotNull(requireNotNull(manager.shareForOperation(listOf(source), operation)).await())
            assertEquals(1, prepared.size)
            assertTrue(manager.selectionMatches(prepared))
            assertEquals(fileHashes(source).first, prepared.single().hash)
            assertTrue(source.isFile)
            manager.abandonPreparation(requireNotNull(manager.shareForOperation(listOf(source), operation))).also {
                // A cancellation may race the hash but cannot publish a later selection.
                assertTrue(it)
            }
            operation.cancel()
            assertNull(manager.shareForOperation(listOf(source), operation))
        } finally {
            operation.cancel(); stranger.cancel()
            session.busy = false
            manager.stop()
            directory.deleteRecursively()
        }
    }

    @Test fun restartedServiceReceivesTrustedFileAfterActivityStops() = runBlocking(Dispatchers.IO) {
        val manager = (context.applicationContext as FileManagerApp).container.transfer
        val senderContext = context.createDeviceProtectedStorageContext()
        val inbound = context.getSharedPreferences("transfer-inbound", Context.MODE_PRIVATE)
        val oldInbound = inbound.all.keys.toSet()
        val outbound = senderContext.getSharedPreferences("transfer-outbound", Context.MODE_PRIVATE)
        val oldOutbound = outbound.all.filterValues { it is String }.mapValues { it.value as String }
        val preference = context.getSharedPreferences("transfer-background", Context.MODE_PRIVATE)
        val priorEnabled = if (preference.contains("enabled")) preference.getBoolean("enabled", true) else null
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "background-v87-").toFile()
        val source = File(directory, "background-${System.nanoTime()}.bin")
            .apply { writeBytes(ByteArray(131079) { (it % 239).toByte() }) }
        val copy = File(manager.receivedDirectory, source.name)
        assertFalse(copy.exists())
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            scenario = withContext(Dispatchers.Main) {
                ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java))
            }
            scenario.onActivity { it.startForegroundService(Intent(it, TransferService::class.java)) }
            withTimeout(20000) { while (manager.state.value.addresses.isEmpty()) delay(50) }
            val first = TransferClient(manager.state.value.addresses.first(), manager.state.value.fingerprint, context)
            val pairing = async { first.pairTrusted(senderContext, "Disposable background v87") }
            withTimeout(20000) {
                while (!pairing.isCompleted && manager.state.value.approvals.isEmpty()) delay(50)
                manager.state.value.approvals.firstOrNull()?.let { manager.approve(it.id, true) }
                pairing.await()
            }
            assertTrue(first.trusted)
            val pin = manager.state.value.fingerprint
            context.stopService(Intent(context, TransferService::class.java))
            withTimeout(15000) { while (manager.state.value.running) delay(50) }
            // Restart the actual foreground service in its remembered-only mode.
            scenario.onActivity { TransferService.startRemembered(it) }
            withTimeout(20000) { while (manager.state.value.addresses.isEmpty()) delay(50) }
            assertTrue(manager.state.value.browserAddresses.isEmpty())
            val component = android.content.ComponentName(context, TransferService::class.java)
            @Suppress("DEPRECATION")
            val serviceInfo = context.packageManager.getServiceInfo(component, 0)
            if (android.os.Build.VERSION.SDK_INT >= 29)
                assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, serviceInfo.foregroundServiceType)
            scenario.moveToState(Lifecycle.State.CREATED)
            manager.foregroundClosed()
            delay(1800) // The former foreground-only listener would already have closed.
            assertTrue(manager.state.value.running)
            assertTrue(manager.state.value.browserAddresses.isEmpty())
            android.os.ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation()
                .uiAutomation.executeShellCommand("input keyevent 223")).use { it.readBytes() }
            val peer = TransferClient(manager.state.value.addresses.first(), pin, context)
            peer.pairTrusted(senderContext, "Disposable background v87", automatic = true)
            assertTrue(peer.trusted)
            assertTrue(manager.state.value.approvals.isEmpty())
            val unknown = TransferClient(peer.base, pin, context)
            assertTrue(runCatching { unknown.pair("00000000", "Unknown fixture") }.isFailure)
            assertTrue(manager.state.value.approvals.isEmpty())
            val item = TransferManager.Shared(source, source.name, source.length(), source.lastModified(), fileHashes(source).first)
            peer.beginBatch()
            withTimeout(60000) { peer.send(item) {} }
            assertArrayEquals(source.readBytes(), copy.readBytes())
            assertEquals(fileHashes(source).first, fileHashes(copy).first)
            assertEquals(1, manager.receivedDirectory.listFiles().orEmpty().count { it.name == source.name })
            assertTrue(source.isFile)
            // Explicit Stop persists across receiver restoration.
            context.startService(Intent(context, TransferService::class.java).setAction("stop"))
            withTimeout(15000) { while (manager.state.value.running) delay(50) }
            assertFalse(TransferService.enabled(context))
            TransferRestoreReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            delay(500)
            assertFalse(manager.state.value.running)
        } finally {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation()
                .uiAutomation.executeShellCommand("input keyevent 224")).use { it.readBytes() }
            context.stopService(Intent(context, TransferService::class.java))
            scenario?.close()
            copy.delete()
            directory.deleteRecursively()
            inbound.edit().also { e -> inbound.all.keys.filterNot { it in oldInbound }.forEach(e::remove) }.commit()
            outbound.edit().clear().also { e -> oldOutbound.forEach { (k, v) -> e.putString(k, v) } }.commit()
            preference.edit().also { if (priorEnabled == null) it.remove("enabled") else it.putBoolean("enabled", priorEnabled) }.commit()
        }
    }
}
