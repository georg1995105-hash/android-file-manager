package io.personal.filemanager

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/** Real external ACTION_SEND -> receiver tap -> staging -> native TLS, twice. */
@RunWith(AndroidJUnit4::class)
class TransferExternalSendV87Test {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun externalContentSendAndSecondBatchReachTrustedPeerExactlyOnce() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Preserve the actual launcher signature (including categories) across ACTION_SEND.
        val launchIntent = rule.runOnIdle { Intent(rule.activity.intent) }
        val context = instrumentation.targetContext
        val fixture = TransferManager(context.createDeviceProtectedStorageContext())
        val manager = (rule.activity.application as FileManagerApp).container.transfer
        val preferences = context.getSharedPreferences("transfer-trusted-certificates", Context.MODE_PRIVATE)
        val endpoints = context.getSharedPreferences("transfer-peer-endpoints", Context.MODE_PRIVATE)
        val prefix = "qa87-external-" + UUID.randomUUID().toString().take(8)
        val label = "$prefix receiver"
        // App-private FileProvider source, with an ordinary read grant.
        val source = File(context.cacheDir, "imported-files/$prefix").apply { check(mkdirs()) }
        val files = listOf(
            File(source, "$prefix-first.bin").apply {
                writeBytes(ByteArray(2 * 1024 * 1024 + 29) { ((it * 31 + 7) % 251).toByte() })
            },
            File(source, "$prefix-second.txt").apply { writeText("second ACTION_SEND: $prefix\n".repeat(257)) },
        )
        val hashes = files.associateWith(::sha256)
        val modified = files.associateWith { it.lastModified() }
        val errors = ConcurrentLinkedQueue<String>()
        val forbidden = listOf("Не удалось подготовить файлы", "Не удалось подготовить выбранные файлы")
        var pin = ""
        var previousEndpoint: String? = null
        var hintUsed = false

        fun checkNoPreparationError() {
            assertTrue("Unexpected preparation toast: $errors", errors.isEmpty())
            assertFalse(manager.peerSession.message, forbidden.any { manager.peerSession.message.contains(it) })
            assertFalse(manager.state.value.message, forbidden.any { manager.state.value.message.contains(it) })
            forbidden.forEach { rule.onAllNodesWithText(it, substring = true).assertCountEquals(0) }
        }

        fun receiverAddress(): String = runBlocking(Dispatchers.IO) {
            withTimeout(12_000) {
                while (fixture.state.value.addresses.isEmpty()) delay(20)
            }
            fixture.state.value.addresses.first()
        }

        fun sendFromExternalIntent(file: File, offlineThenBackground: Boolean = false) {
            if (offlineThenBackground) fixture.stop()
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
            assertArrayEquals(hashes.getValue(file), context.contentResolver.openInputStream(uri)!!.use { input ->
                MessageDigest.getInstance("SHA-256").digest(input.readBytes())
            })
            val intent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("Disposable external transfer", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            // Dispatch through MainActivity.onNewIntent; never call share or staging.
            rule.runOnUiThread { rule.activity.startActivity(intent) }
            rule.waitUntil(20_000) {
                rule.onAllNodesWithTag("transfer.external-targets").fetchSemanticsNodes().isNotEmpty()
            }
            val row = rule.onNodeWithTag("transfer-device-$pin")
            rule.waitUntil(15_000) {
                rule.onAllNodesWithTag("transfer-device-$pin").fetchSemanticsNodes().isNotEmpty() &&
                    !manager.peerSession.busy && manager.peerSession.queueLoaded
            }
            row.performScrollTo().assertIsEnabled().performClick()
            if (offlineThenBackground) {
                rule.waitUntil(20_000) {
                    manager.peerSession.queue?.pending?.size == 1 && manager.peerSession.busy
                }
                assertFalse(File(fixture.receivedDirectory, file.name).exists())
                rule.runOnUiThread { assertTrue(rule.activity.moveTaskToBack(true)) }
                runBlocking {
                    withTimeout(10_000) {
                        while (rule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) delay(20)
                    }
                }
                fixture.foregroundOpened()
                val restoredAddress = receiverAddress()
                assertEquals(pin, TransferClient(restoredAddress).inspect(1500))
                if (manager.discovery.peers.value.none { it.address == restoredAddress }) {
                    hintUsed = true
                    instrumentation.runOnMainSync {
                        manager.discovery.peers.value = manager.discovery.peers.value +
                            TransferDiscovery.Peer("Мои файлы $label", restoredAddress)
                    }
                }
                // Do not touch Compose or press Continue while waiting in background.
                runBlocking {
                    withTimeout(75_000) {
                        while (!(File(fixture.receivedDirectory, file.name).isFile &&
                            manager.peerSession.queue == null && !manager.peerSession.busy)) {
                            if (errors.isNotEmpty()) throw AssertionError("Original preparation failure: $errors")
                            delay(50)
                        }
                    }
                }
                assertFalse("Delivered while Activity stopped",
                    rule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
                instrumentation.runOnMainSync {
                    context.startActivity(Intent(launchIntent).apply {
                        // Never replay the test runner initial CLEAR_TASK flag on a resume.
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        check(flags and Intent.FLAG_ACTIVITY_CLEAR_TASK == 0)
                    })
                }
                rule.waitUntil(10_000) {
                    rule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                        launchIntent.filterEquals(rule.activity.intent)
                }
            }
            rule.waitUntil(45_000) {
                if (errors.isNotEmpty()) throw AssertionError("Original preparation failure: $errors")
                File(fixture.receivedDirectory, file.name).isFile &&
                    manager.peerSession.queue == null && !manager.peerSession.busy &&
                    manager.selectedFiles().isEmpty() &&
                    rule.onAllNodesWithTag("transfer.external-targets").fetchSemanticsNodes().isEmpty()
            }
            val received = File(fixture.receivedDirectory, file.name)
            assertEquals(file.length(), received.length())
            assertArrayEquals("Received SHA256 " + file.name, hashes.getValue(file), sha256(received))
            assertEquals("Exactly one physical delivery", 1,
                fixture.receivedDirectory.listFiles().orEmpty().count { it.name.startsWith(file.nameWithoutExtension) })
            assertEquals("Exactly one committed incoming history row", 1,
                fixture.history.entries.value.count { it.received && it.name == file.name })
            assertTrue("Original preserved", file.isFile)
            assertEquals("Original metadata preserved", modified.getValue(file), file.lastModified())
            assertArrayEquals("Original bytes preserved", hashes.getValue(file), sha256(file))
            assertEquals(pin, manager.peerSession.client?.pin)
            assertTrue("No fresh receiver confirmation", fixture.state.value.approvals.isEmpty())
            checkNoPreparationError()
        }

        try {
            instrumentation.uiAutomation.setOnAccessibilityEventListener { event ->
                if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
                    val text = event.text.joinToString(" ")
                    if (forbidden.any { text.contains(it) }) errors.add(text)
                }
            }
            runBlocking(Dispatchers.IO) {
                fixture.start()
                val address = receiverAddress()
                pin = fixture.state.value.fingerprint
                previousEndpoint = endpoints.getString(pin, null)
                val peer = TransferClient(address, pin, context = context)
                val pairing = async { peer.pairTrusted(context, Build.MODEL) }
                withTimeout(12_000) {
                    while (!pairing.isCompleted && fixture.state.value.approvals.isEmpty()) delay(20)
                    fixture.state.value.approvals.firstOrNull()?.let { fixture.approve(it.id, true) }
                    pairing.await()
                }
                check(peer.trusted)
                check(preferences.edit().putString(label, pin).commit())
                check(endpoints.edit().putString(pin, address).commit())
                // A single AVD may hide its own NSD advertisement (as in V75).
                // The hint is not identity: TLS/pin/auth/upload remain real.
                if (manager.discovery.peers.value.none { it.address == address }) {
                    hintUsed = true
                    withContext(Dispatchers.Main) {
                        manager.discovery.peers.value =
                            manager.discovery.peers.value + TransferDiscovery.Peer("Мои файлы $label", address)
                    }
                }
            }
            sendFromExternalIntent(files[0])
            val firstClient = requireNotNull(manager.peerSession.client)
            sendFromExternalIntent(files[1], offlineThenBackground = true)
            assertEquals(firstClient.pin, manager.peerSession.client?.pin)
            assertEquals(2, fixture.history.entries.value.count { it.received && it.name.startsWith(prefix) })
            instrumentation.sendStatus(2, Bundle().apply {
                putString("metrics", "external_batches=2 exact_incoming=2 original_preserved=2 provider=FileProvider real_tls=true initial_offline_background_auto_retry=1 discovery_fixture=$hintUsed")
            })
        } finally {
            instrumentation.uiAutomation.setOnAccessibilityEventListener(null)
            fixture.stop()
            files.forEach { file ->
                file.delete()
                fixture.receivedDirectory.listFiles().orEmpty()
                    .filter { it.name.startsWith(file.nameWithoutExtension) }.forEach { it.delete() }
            }
            source.delete()
            preferences.edit().remove(label).commit()
            if (pin.isNotBlank()) {
                endpoints.edit().apply {
                    if (previousEndpoint == null) remove(pin) else putString(pin, previousEndpoint)
                }.commit()
            }
        }
    }

    private fun sha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val block = ByteArray(128 * 1024)
            while (true) {
                val count = input.read(block)
                if (count < 0) break
                if (count > 0) digest.update(block, 0, count)
            }
        }
        return digest.digest()
    }
}
