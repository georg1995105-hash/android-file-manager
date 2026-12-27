package io.personal.filemanager

import android.content.Context
import android.graphics.Bitmap
import android.os.Environment
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** User entry point: selected known receiver, expired session, Send/photo
 * picker, automatic recovery without scanning/pairing again. */
@RunWith(AndroidJUnit4::class)
class TransferExpiryV77UiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun expiredKnownSessionPhotoDeliveredExactlyOnceWithoutQr() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val fixtureCtx = ctx.createDeviceProtectedStorageContext()
        val fixture = TransferManager(fixtureCtx)
        val manager = (rule.activity.application as FileManagerApp).container.transfer
        val prefs = ctx.getSharedPreferences("transfer-trusted-certificates", Context.MODE_PRIVATE)
        val endpointPrefs = ctx.getSharedPreferences("transfer-peer-endpoints", Context.MODE_PRIVATE)
        val outbound = ctx.getSharedPreferences("transfer-outbound", Context.MODE_PRIVATE)
        val mutual = ctx.getSharedPreferences("transfer-mutual-v1", Context.MODE_PRIVATE)
        val prefix = "qa77-ui-" + UUID.randomUUID().toString().take(8)
        val label = "QA expiry receiver $prefix"
        val sourceDir = File(Environment.getExternalStorageDirectory(), "Download/$prefix").apply { check(mkdirs()) }
        val photo = File(sourceDir, "$prefix.jpg")
        val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(android.graphics.Color.rgb(24, 132, 89))
            photo.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
        } finally { image.recycle() }
        val output = File(fixture.receivedDirectory, photo.name)
        val primary = randomKey()
        var pin = ""
        var previousEndpoint: String? = null
        var previousKey: String? = null
        var previousDecision: String? = null
        fun clickText(text: String) {
            val match = hasText(text, substring = true) and hasClickAction()
            rule.waitUntil(10_000) {
                if (rule.onAllNodes(match).fetchSemanticsNodes().isNotEmpty()) true
                else {
                    runCatching { rule.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToNode(match) }
                    rule.onAllNodes(match).fetchSemanticsNodes().isNotEmpty()
                }
            }
            val node = rule.onNode(match)
            if (!node.isDisplayed()) node.performScrollTo()
            node.performClick()
        }
        try {
            val address = runBlocking(Dispatchers.IO) {
                fixture.start()
                withTimeout(20_000) {
                    while (!fixture.state.value.running || fixture.state.value.addresses.isEmpty()) delay(50)
                }
                pin = fixture.state.value.fingerprint
                previousEndpoint = endpointPrefs.getString(pin, null)
                previousKey = outbound.getString(pin, null)
                previousDecision = mutual.getString("decision:$pin", null)
                // This same-AVD listener shares the app certificate. Model the
                // already-known one-way device whose owner declined additional
                // pairing earlier; the real reciprocal path has its own test.
                assertTrue(mutual.edit().putString("decision:$pin", "later").commit())
                val receiverAddress = fixture.state.value.addresses.first()
                // Explicit initial pairing only. Subsequent expiry recovery
                // must use exactly this remembered credential.
                val client = TransferClient(receiverAddress, pin)
                val id = client.api("/pair", "POST", JSONObject().put("name", label)
                    .put("deviceKey", primary).put("automatic", false)).getString("id")
                assertTrue(fixture.state.value.approvals.any { it.id == id })
                fixture.approve(id, true)
                assertTrue(client.api("/pair/$id").getBoolean("trusted"))
                assertTrue(prefs.edit().putString(label, pin).commit())
                assertTrue(endpointPrefs.edit().putString(pin, receiverAddress).commit())
                assertTrue(outbound.edit().putString(pin, primary).commit())
                receiverAddress
            }
            rule.waitUntil(20_000) { rule.onAllNodesWithTag("hub-tab-TRANSFER").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag("hub-tab-TRANSFER").performClick()
            rule.runOnIdle {
                if (manager.discovery.peers.value.none { it.address == address })
                    manager.discovery.peers.value = listOf(TransferDiscovery.Peer("Мои файлы $label", address))
            }
            val row = hasText(label) and hasClickAction()
            rule.waitUntil(15_000) {
                rule.onAllNodes(row and hasText("В сети", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNode(row).performScrollTo().performClick()
            rule.waitUntil(15_000) {
                runCatching { rule.onNode(row).assertIsSelected() }.isSuccess &&
                    manager.peerSession.client?.token?.isNotEmpty() == true
            }
            val oldToken = requireNotNull(manager.peerSession.client).token
            synchronized(fixture.access) { fixture.access.session(oldToken, true).expires = 0L }
            assertFalse(fixture.access.live(oldToken))
            assertFalse(output.exists())

            rule.onNodeWithTag("transfer.mode.send").performClick()
            rule.onNodeWithTag("transfer-source-local").performClick()
            rule.onNodeWithTag("transfer-local-picker").assertExists()
            clickText("Встроенная память")
            clickText("Download")
            clickText(sourceDir.name)
            clickText(photo.name)
            rule.onNodeWithTag("transfer-picker-confirm").performClick()
            rule.waitUntil(45_000) {
                output.isFile && manager.peerSession.queue == null && manager.selectedFiles().isEmpty()
            }
            assertArrayEquals(photo.readBytes(), output.readBytes())
            assertEquals(fileHashes(photo).first, fileHashes(output).first)
            assertEquals(1, fixture.receivedDirectory.listFiles().orEmpty().count { it.name.startsWith(photo.nameWithoutExtension) })
            assertEquals(pin, manager.peerSession.client?.pin)
            assertTrue(manager.peerSession.client?.token?.isNotBlank() == true)
            assertTrue(manager.peerSession.client?.token != oldToken)
            assertTrue(fixture.state.value.approvals.isEmpty())
            rule.onNodeWithTag("transfer.send.active").assertDoesNotExist()
        } finally {
            fixture.stop()
            output.delete()
            fixture.receivedDirectory.listFiles().orEmpty().filter { it.name.startsWith(photo.nameWithoutExtension) }.forEach { it.delete() }
            sourceDir.deleteRecursively()
            fixtureCtx.getSharedPreferences("transfer-inbound", Context.MODE_PRIVATE)
                .edit().remove(primary.transferHash()).commit()
            prefs.edit().remove(label).commit()
            if (pin.isNotBlank()) {
                val ep = endpointPrefs.edit()
                if (previousEndpoint == null) ep.remove(pin) else ep.putString(pin, previousEndpoint)
                ep.commit()
                val keys = outbound.edit()
                if (previousKey == null) keys.remove(pin) else keys.putString(pin, previousKey)
                keys.commit()
                val choice = mutual.edit()
                if (previousDecision == null) choice.remove("decision:$pin")
                else choice.putString("decision:$pin", previousDecision)
                choice.commit()
            }
        }
    }
}
