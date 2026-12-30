package io.personal.filemanager

import android.content.Intent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransferUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun transferButtonsRespondToRemoteCenter() {
        // A remote or keyboard leaves touch mode; only then Compose buttons take D-pad focus (phones start in touch mode).
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER).setPackage(rule.activity.packageName)
        assertNotNull(rule.activity.packageManager.resolveActivity(launch, 0))
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("hub-tab-TRANSFER").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("hub-tab-TRANSFER").performSemanticsAction(SemanticsActions.RequestFocus)
        rule.onNodeWithTag("hub-tab-TRANSFER").performKeyInput { pressKey(Key.DirectionCenter) }
        val isTv = rule.activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
        if (!isTv) {
            rule.onNodeWithContentDescription("QR подключения").assertDoesNotExist()
            rule.onNodeWithTag("transfer.more").performSemanticsAction(SemanticsActions.RequestFocus)
            rule.onNodeWithTag("transfer.more").performKeyInput { pressKey(Key.DirectionCenter) }
            rule.waitUntil(15_000) { rule.onAllNodesWithText("Мой QR-код").fetchSemanticsNodes().isNotEmpty() }
            rule.remoteCenter("Мой QR-код")
        }
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("QR подключения").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("QR подключения").assertIsDisplayed()
        if (!isTv) rule.remoteCenter("Закрыть")
        rule.onNodeWithTag("transfer.mode.receive").assertDoesNotExist()
        rule.onNodeWithTag("transfer.mode.send").assertDoesNotExist()
    }

    @Test fun receivedFilesAppearImmediatelyAndOpenFromRemote() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val app = rule.activity.application as FileManagerApp
        val manager = app.container.transfer
        val prefix = "tv-live-" + java.util.UUID.randomUUID().toString().take(8)
        val image = android.graphics.Bitmap.createBitmap(320,240,android.graphics.Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.CYAN)
        val bytes = java.io.ByteArrayOutputStream().also {
            check(image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it))
        }.toByteArray()
        image.recycle()
        val payloads = listOf(
            "$prefix-original.jpg" to bytes,
            "$prefix-video.mp4" to java.io.File("/sdcard/Download/pfm-tv-test.mp4").readBytes(),
            "$prefix-notes.txt" to "Real received file".toByteArray(),
            "$prefix-latest.jpg" to bytes,
        )
        rule.waitUntil(20000) { rule.onAllNodesWithTag("hub-tab-TRANSFER").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("hub-tab-TRANSFER").performSemanticsAction(SemanticsActions.RequestFocus)
        rule.onNodeWithTag("hub-tab-TRANSFER").performKeyInput { pressKey(Key.DirectionCenter) }
        val isTv = rule.activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
        if (isTv) rule.waitUntil(15000) { rule.onAllNodesWithContentDescription("QR подключения").fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(15000) { manager.state.value.browserAddresses.isNotEmpty() }
        val address = java.net.URI(manager.state.value.browserAddresses.first())
        val receivedPaths = mutableMapOf<String, java.io.File>()
        fun request(method: String, path: String, body: ByteArray = byteArrayOf(),
                    headers: Map<String,String> = emptyMap()): String {
            return java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress(address.host,address.port),5000)
                socket.soTimeout=15000
                val head=buildString {
                    append("$method $path HTTP/1.1\r\nHost: ${address.host}:${address.port}\r\n")
                    append("Content-Length: ${body.size}\r\nConnection: close\r\n")
                    headers.forEach { (key,value) -> append("$key: $value\r\n") }
                    append("\r\n")
                }
                socket.getOutputStream().apply { write(head.toByteArray(Charsets.US_ASCII));write(body);flush() }
                val result=socket.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(result.take(150), result.startsWith("HTTP/1.1 200 "))
                result.substringAfter("\r\n\r\n")
            }
        }
        try {
            val pair=org.json.JSONObject(request("POST","/pair","""{"name":"TV receive acceptance"}""".toByteArray())).getString("id")
            assertTrue(org.json.JSONObject(request("GET","/pair/$pair")).isNull("token"))
            manager.approve(pair,true)
            val accessToken=org.json.JSONObject(request("GET","/pair/$pair")).getString("token")
            val auth=mapOf("Authorization" to "Bearer $accessToken")
            val batch=org.json.JSONObject(request("POST","/batch",headers=auth)).getString("id")
            for ((name,data) in payloads) {
                val offer=org.json.JSONObject().put("name",name).put("size",data.size).put("batch",batch)
                val id=org.json.JSONObject(request("POST","/offer",offer.toString().toByteArray(),auth)).getString("id")
                val uploaded=org.json.JSONObject(request("PUT","/upload/$id",data,auth+("X-Offset" to "0")))
                assertEquals(data.size.toLong(),uploaded.getLong("offset"))
                request("POST","/upload/$id",headers=auth)
                rule.waitUntil(15_000) { manager.history.entries.value.any { it.received && it.name == name } }
                val entry = manager.history.entries.value.first { it.received && it.name == name }
                val output = java.io.File(entry.path)
                assertTrue(output.canonicalFile.toPath().startsWith(manager.receivedDirectory.canonicalFile.toPath()))
                assertArrayEquals(data,output.readBytes())
                receivedPaths[name] = output
            }
            fun recordTag(path: String): String {
                val entry = manager.history.entries.value.first { it.received && it.path == path }
                return "transfer.history.received." + entry.time + "." + entry.path
            }
            // All four real received files must have visible, scrollable rows without an expand action.
            for ((name, _) in payloads) {
                val row = rule.onNodeWithTag(recordTag(requireNotNull(receivedPaths[name]).path))
                row.assertExists()
                row.performScrollTo().assertIsDisplayed()
            }
            rule.onNodeWithTag("transfer.received.all").assertDoesNotExist()
            val last=requireNotNull(receivedPaths[payloads.last().first])
            val card=rule.onNodeWithTag(recordTag(last.path))
            card.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
            if (isTv) card.performKeyInput { pressKey(Key.DirectionCenter) }
            else card.performTouchInput { click() }
            rule.waitUntil(15_000) {
                rule.onAllNodesWithTag("transfer.history.viewer.resumed", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty() &&
                    rule.onAllNodesWithText(last.name, substring = false).fetchSemanticsNodes().isNotEmpty()
            }
            if (isTv) rule.onNodeWithTag("tv-media-surface").assertExists()
            // Verify actual cyan JPEG pixels on the phone compositor, not a TV-only tag.
            if (!isTv) rule.waitUntil(20_000) {
                runCatching {
                    val bm = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                        .uiAutomation.takeScreenshot() ?: return@runCatching false
                    try {
                        var total = 0
                        var cyan = 0
                        val step = maxOf(4, minOf(bm.width, bm.height) / 80)
                        for (y in bm.height / 5 until bm.height * 4 / 5 step step)
                            for (x in bm.width / 5 until bm.width * 4 / 5 step step) {
                                val c = bm.getPixel(x, y); total++
                                if (android.graphics.Color.red(c) < 80 && android.graphics.Color.green(c) > 180 &&
                                    android.graphics.Color.blue(c) > 180) cyan++
                            }
                        cyan >= 30 && cyan * 20 >= total
                    } finally { bm.recycle() }
                }.getOrDefault(false)
            }
            rule.back()
            rule.onNodeWithTag(recordTag(last.path)).assertExists()

            // Exercise the new selection and deletion using a verified receive fixture.
            val safe = java.io.File(rule.activity.cacheDir.canonicalFile, "$prefix-delete.bin")
            val safeBytes = byteArrayOf(21, 22, 23)
            safe.writeBytes(safeBytes)
            val safeHash = java.security.MessageDigest.getInstance("SHA-256").digest(safeBytes)
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            receivedPaths[safe.name] = safe
            manager.history.received(safe, safe.length(), safeHash, "Delete fixture")
            val safeTag = recordTag(safe.path)
            rule.waitUntil(15_000) { rule.onAllNodesWithTag(safeTag).fetchSemanticsNodes().isNotEmpty() }
            val safeRow = rule.onNodeWithTag(safeTag).performScrollTo()
            if (isTv) {
                safeRow.performSemanticsAction(SemanticsActions.RequestFocus)
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
                    .executeShellCommand("input keyevent --longpress 23").use { fd ->
                        java.io.FileInputStream(fd.fileDescriptor).readBytes()
                    }
            } else {
                safeRow.performTouchInput { longClick() }
            }
            rule.waitUntil(10_000) { rule.onAllNodesWithTag("transfer.received.delete").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Выбрано: 1").assertExists()
            val delete = rule.onNodeWithTag("transfer.received.delete").performScrollTo()
            if (isTv) {
                delete.performSemanticsAction(SemanticsActions.RequestFocus)
                delete.performKeyInput { pressKey(Key.DirectionCenter) }
            } else delete.performTouchInput { click() }
            val confirm = rule.onNodeWithTag("transfer.received.delete.confirm")
            if (isTv) {
                confirm.performSemanticsAction(SemanticsActions.RequestFocus)
                confirm.performKeyInput { pressKey(Key.DirectionCenter) }
            } else confirm.performTouchInput { click() }
            rule.waitUntil(15_000) { !safe.exists() && manager.history.entries.value.none { it.path == safe.path } }
            rule.onNodeWithTag(safeTag).assertDoesNotExist()
        } finally {
            app.stopService(Intent(app, io.personal.filemanager.data.transfer.TransferService::class.java))
            manager.stop()
            receivedPaths.values.forEach { it.delete() }
        }
    }

    private fun MainRule.remoteCenter(text: String) {
        val button=onNodeWithText(text)
        if (!button.isDisplayed()) button.performScrollTo()
        button.performSemanticsAction(SemanticsActions.RequestFocus)
        button.performKeyInput { pressKey(Key.DirectionCenter) }
    }
}
