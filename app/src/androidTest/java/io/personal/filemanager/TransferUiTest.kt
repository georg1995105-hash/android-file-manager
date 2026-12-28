package io.personal.filemanager

import android.content.Intent
import android.view.KeyEvent
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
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
        // Explicit receive starts the listener. Modal QR dismissal does not stop it.
        rule.waitText("Принять", 15000)
        rule.remoteCenter("Принять")
        rule.waitUntil(15_000) {
            rule.onAllNodesWithContentDescription("QR подключения").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("QR подключения").assertIsDisplayed()
        rule.remoteCenter("Готово")
        rule.waitText("Готов к приёму", 15000)
        rule.remoteCenter("Показать QR-код")
        rule.onNodeWithContentDescription("QR подключения").assertIsDisplayed()
        rule.remoteCenter("Остановить приём")
        rule.waitText("Принять", 15000)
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
        rule.waitText("Принять",15000)
        rule.remoteCenter("Принять")
        rule.waitUntil(15000) { rule.onAllNodesWithContentDescription("QR подключения").fetchSemanticsNodes().isNotEmpty() }
        rule.remoteCenter("Готово")
        rule.waitText("Готов к приёму",15000)
        val address = java.net.URI(manager.state.value.browserAddresses.first())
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
        fun stage(name:String){android.util.Log.i("TVLifecycleProof","stage=$name")}
        var phase="receiving"
        try {
            stage(phase)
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
                val output=java.io.File(manager.receivedDirectory,name)
                assertArrayEquals(data,output.readBytes())
                rule.waitUntil(15000) { rule.onAllNodesWithTag("transfer.received."+output.canonicalPath).fetchSemanticsNodes().isNotEmpty() }
            }
            val first=java.io.File(manager.receivedDirectory,payloads.first().first)
            rule.onNodeWithTag("transfer.received."+first.canonicalPath).assertDoesNotExist()
            payloads.drop(1).forEach { (name,_) ->
                rule.onNodeWithTag("transfer.received."+java.io.File(manager.receivedDirectory,name).canonicalPath).assertExists()
            }
            phase="opening-full-browser";stage(phase)
            val more=rule.onNodeWithTag("transfer.received.all")
            more.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
            // Inject the real D-pad event instead of Compose's clock-controlled key queue.
            more.assertIsFocused()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            phase="waiting-full-browser";stage(phase)
            // Since v76 "Все файлы" enters the actual BrowserScreen; the
            // old modal and its full.* test tags were intentionally removed.
            // Wait for this live route, not a stale dialog or a timing sleep.
            rule.waitText("Файлы с ваших устройств",15000)
            phase="locating-older-file-in-real-browser";stage(phase)
            val actualRow=hasTestTag("local-file-row-"+first.name) or hasContentDescription(first.name)
            rule.waitUntil(15000){rule.onAllNodes(actualRow).fetchSemanticsNodes().isNotEmpty()}
            val older=rule.onAllNodes(actualRow).onFirst()
            if(!older.isDisplayed()) older.performScrollTo()
            older.assertIsDisplayed()
            phase="returning-from-browser";stage(phase)
            val inst=InstrumentationRegistry.getInstrumentation()
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            rule.waitUntil(15000){rule.onAllNodesWithTag("transfer.received.all").fetchSemanticsNodes().isNotEmpty()}
            rule.waitForIdle()
            phase="opening-real-received-media";stage(phase)
            val last=java.io.File(manager.receivedDirectory,payloads.last().first)
            val card=rule.onNodeWithTag("transfer.received."+last.canonicalPath)
            card.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
            card.assertIsFocused()
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            rule.waitUntil(15000){rule.onAllNodesWithTag("tv-media-surface").fetchSemanticsNodes().isNotEmpty()}
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            rule.waitUntil(15000){rule.onAllNodesWithTag("transfer.received."+last.canonicalPath).fetchSemanticsNodes().isNotEmpty()}

            // Back while the asynchronous storage check is pending may
            // legitimately leave Transfer for HOME; if the browser opened
            // first, Back instead returns to Transfer. No stale callback may
            // navigate into the browser after the user has left.
            fun selectedTab(tab:String)=runCatching {
                rule.onNodeWithTag("hub-tab-$tab").assertIsDisplayed().assertIsSelected()
                true
            }.getOrDefault(false)
            fun rootTab():String?=when {
                selectedTab("TRANSFER")->"TRANSFER"
                selectedTab("STORAGE")->"HOME"
                else ->null
            }
            phase="asynchronous-received-open-cancel";stage(phase)
            rule.waitForIdle()
            val control=rule.onNodeWithTag("transfer.received.all")
            if(!control.isDisplayed())control.performScrollTo()
            control.performSemanticsAction(SemanticsActions.RequestFocus)
            control.assertIsFocused()
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            rule.waitUntil(15000){rootTab()!=null}
            rule.waitForIdle()
            val returned=requireNotNull(rootTab())
            android.util.Log.i("TVLifecycleProof","immediate Back settled on $returned")
            // Observe for a bounded real second after a valid route; this
            // detects a late IO callback jumping forward, not an app delay.
            val until=android.os.SystemClock.elapsedRealtime()+1000
            while(android.os.SystemClock.elapsedRealtime()<until) {
                rule.waitForIdle()
                assertEquals("Unexpected stale navigation after Back",returned,rootTab())
                assertFalse(rule.textShown("Файлы с ваших устройств"))
                android.os.SystemClock.sleep(60)
            }
            if(returned=="HOME") {
                val transfer=rule.onNodeWithTag("hub-tab-TRANSFER")
                transfer.performSemanticsAction(SemanticsActions.RequestFocus)
                transfer.assertIsFocused()
                inst.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            }
            rule.waitUntil(15000){rule.onAllNodesWithTag("transfer.received.all").fetchSemanticsNodes().isNotEmpty()}
            val reopened=rule.onNodeWithTag("transfer.received.all")
            if(!reopened.isDisplayed()) reopened.performScrollTo()
            reopened.assertIsDisplayed()
            rule.waitForIdle()
            assertTrue(selectedTab("TRANSFER"))
            assertTrue(manager.state.value.running)
            for((name,data) in payloads) {
                val file=java.io.File(manager.receivedDirectory,name)
                assertArrayEquals(data,file.readBytes())
                assertEquals(1,manager.history.entries.value.count{it.received&&it.path==file.canonicalPath})
            }
            android.util.Log.i("TVLifecycleProof","Actual received browser and media, immediate Back valid root, no delayed navigation, re-entered same four exact files")
        } catch(failure:Throwable) {
            // Preserve the actual failing assertion before ActivityScenarioRule.after
            // can mask it with the AndroidX lifecycle exception.
            android.util.Log.e("TVLifecycleProof","original failure stage=$phase",failure)
            throw failure
        } finally {
            app.stopService(Intent(app, io.personal.filemanager.data.transfer.TransferService::class.java))
            manager.stop()
            payloads.forEach { java.io.File(manager.receivedDirectory,it.first).delete() }
        }
    }

    private fun MainRule.remoteCenter(text: String) {
        val button=onNodeWithText(text)
        if (!button.isDisplayed()) button.performScrollTo()
        button.performSemanticsAction(SemanticsActions.RequestFocus)
        button.performKeyInput { pressKey(Key.DirectionCenter) }
    }
}
