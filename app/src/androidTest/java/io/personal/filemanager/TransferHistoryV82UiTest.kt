package io.personal.filemanager

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Process
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.TransferHistory
import io.personal.filemanager.data.transfer.TransferManager
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Device instrumentation over the real journal, thumbnails, app navigation and ordinary URI grant.
 * Only disposable files and a deliberately pristine app history are used. No permission grants.
 */
@RunWith(AndroidJUnit4::class)
class TransferHistoryV82UiTest {
    @Test fun approvedReferenceHandheldForeground() {
        val args = InstrumentationRegistry.getArguments()
        val form = requireNotNull(args.getString("form"))
        require(form in setOf("phone","tablet-portrait","tablet-landscape") && !tv)
        val tablet = form.startsWith("tablet")
        val config = rule.activity.resources.configuration
        assertEquals(tablet, config.smallestScreenWidthDp >= 600)
        if (tablet) assertEquals(form == "tablet-landscape", config.orientation == Configuration.ORIENTATION_LANDSCAPE)
        val manager = app.container.transfer
        val history = manager.history
        val proof = File(app.cacheDir,"v86-handheld-proof").apply { mkdirs() }
        fun take(name:String) {
            // A system ANR must never be accepted as a screenshot of the application's UI.
            rule.waitUntil(12_000) {
                val root = instrumentation.uiAutomation.rootInActiveWindow
                val pack = root?.packageName?.toString()
                if (pack == "android" && root != null &&
                    find(root) { it.text?.toString()?.contains("Pixel Launcher", ignoreCase=true) == true } != null) {
                    find(root) { it.viewIdResourceName == "android:id/aerr_close" }?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                pack == rule.activity.packageName && rule.activity.hasWindowFocus()
            }
            assertTrue("lost foreground before screenshot",hostResumed())
            rule.onNodeWithTag("transfer.screen").assertIsDisplayed()
            rule.waitForIdle()
            val snap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            try { File(proof,form+"-"+name+".png").outputStream().use { assertTrue(snap.compress(Bitmap.CompressFormat.PNG,100,it)) } }
            finally { snap.recycle() }
        }
        enterTransfer()
        val trust = app.getSharedPreferences("transfer-trusted-certificates", Context.MODE_PRIVATE)
        val saved = listOf("MiTV-AFMU0" to "a".repeat(64), "DBY-W09" to "b".repeat(64), "X96Max Plus2" to "c".repeat(64))
        val edit = trust.edit()
        saved.forEach { (name,pin) ->
            check(!trust.contains(name) || trust.getString(name,null) == pin)
            edit.putString(name,pin)
        }
        check(edit.commit())
        val honest = hasText("Статус неизвестен",substring=true) or hasText("Не в сети",substring=true)
        fun checkSavedPeers() { rule.waitUntil(20_000) {
            saved.all { (_,pin) -> runCatching { rule.onNodeWithTag("transfer-device-"+pin.uppercase(java.util.Locale.ROOT).chunked(2).joinToString(":")).assertIsDisplayed().assert(honest); true }.getOrDefault(false) }
        } }
        val scan = rule.onNodeWithTag("transfer.add.device").fetchSemanticsNode().boundsInRoot
        val qr = rule.onNodeWithTag("transfer.my.qr").fetchSemanticsNode().boundsInRoot
        assertTrue("QR actions must align",kotlin.math.abs(scan.center.y-qr.center.y)<3f && qr.left>=scan.right)
        if (!tablet) {
            val more = rule.onNodeWithTag("transfer.more").fetchSemanticsNode().boundsInRoot
            val send = rule.onNodeWithTag("transfer.send.files").fetchSemanticsNode().boundsInRoot
            val screen = rule.onNodeWithTag("transfer.screen").fetchSemanticsNode().boundsInRoot
            assertTrue("overflow belongs in QR row",kotlin.math.abs(more.center.y-qr.center.y)<3f && more.left>=qr.right)
            assertTrue("send action must be near thumb",send.center.y>screen.top+screen.height*.73f)
            rule.onNodeWithTag("transfer.received",useUnmergedTree=true).assertDoesNotExist()
            take("peer-foreground")
            checkSavedPeers()
            take("approved-filled")
            return
        }
        val dir=File(app.filesDir,"reference-visual-fixture").apply {mkdirs()}
        val files=listOf("Фото.jpg","Видео.mp4","Приложение.apk","Документ.pdf").map { File(dir,it) }
        if (!files[0].isFile) {
            for ((index,arg) in listOf("mockPhotoBase64","mockVideoBase64").withIndex()) {
                val encoded=checkNotNull(args.getString(arg));require(encoded.length in 100..32_768)
                files[index].writeBytes(java.util.Base64.getDecoder().decode(encoded))
            }
            File(app.applicationInfo.sourceDir).copyTo(files[2])
            val doc=android.graphics.pdf.PdfDocument()
            try { val page=doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(360,500,1).create())
                page.canvas.drawText("Снимок — тестовый документ",16f,52f,android.graphics.Paint().apply {textSize=16f})
                doc.finishPage(page)
                files[3].outputStream().use {doc.writeTo(it)}
            } finally {doc.close()}
            for (file in files.asReversed()) {history.received(file,file.length(),sha(file),"Тестовое устройство");Thread.sleep(12)}
        }
        val entries=files.map {record(history,it,true)}
        rule.waitForIdle()
        take("populated-foreground")
        checkSavedPeers()
        val parent=rule.onNodeWithTag("transfer.received",useUnmergedTree=true)
        val left=rule.onNodeWithTag("transfer.tablet.left",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        val right=rule.onNodeWithTag("transfer.tablet.right",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        if(form=="tablet-landscape") {
            assertTrue("panels share y and correct split",kotlin.math.abs(left.top-right.top)<3f && right.left>left.right && left.width/(left.width+right.width) in .345f..0.385f && kotlin.math.abs(left.bottom-right.bottom)<4f)
        } else assertTrue("portrait panels stack",right.top>=left.bottom-1)
        rule.waitUntil(16_000){entries.all{row(it).isDisplayed()} && entries.take(2).all{preview(it).isDisplayed()}}
        val width=parent.fetchSemanticsNode().boundsInRoot.width
        if(row(entries[0]).fetchSemanticsNode().boundsInRoot.width < width*.55f) activate(rule.onNodeWithTag("transfer.received.layout"))
        rule.waitUntil(10_000){entries.take(2).all{preview(it).isDisplayed()}}
        for(e in entries.take(2)) {
            val im=preview(e).captureToImage().toPixelMap()
            val cs=mutableSetOf<Int>();for(y in 0 until im.height step 5) for(x in 0 until im.width step 5) cs+=im[x,y].toArgb()
            assertTrue("real decoded scenic image must not be a flat block",cs.size>20)
        }
        take("approved-list")
        activate(rule.onNodeWithTag("transfer.received.layout"))
        rule.waitUntil(10_000){entries.take(2).all{preview(it).isDisplayed()}}
        val card=row(entries[0]).fetchSemanticsNode().boundsInRoot
        val pic=preview(entries[0]).fetchSemanticsNode().boundsInRoot
        assertTrue("resolved media uses tile width",pic.width>.76f*card.width)
        take("approved-grid")
    }

    @Test fun v86HandheldTransferAndForegroundEvidence() {
        val args = InstrumentationRegistry.getArguments()
        val form = requireNotNull(args.getString("form"))
        require(form in setOf("phone","tablet-portrait","tablet-landscape") && !tv)
        val tablet = form.startsWith("tablet")
        val config = rule.activity.resources.configuration
        assertEquals(tablet, config.smallestScreenWidthDp >= 600)
        if (tablet) assertEquals(form == "tablet-landscape", config.orientation == Configuration.ORIENTATION_LANDSCAPE)
        val manager = app.container.transfer
        val history = manager.history
        val proof = File(app.cacheDir,"v86-handheld-proof").apply { mkdirs() }
        fun take(name:String) {
            // A system ANR must never be accepted as a screenshot of the application's UI.
            rule.waitUntil(12_000) {
                val root = instrumentation.uiAutomation.rootInActiveWindow
                val pack = root?.packageName?.toString()
                if (pack == "android" && root != null &&
                    find(root) { it.text?.toString()?.contains("Pixel Launcher", ignoreCase=true) == true } != null) {
                    find(root) { it.viewIdResourceName == "android:id/aerr_close" }?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                pack == rule.activity.packageName && rule.activity.hasWindowFocus()
            }
            assertTrue("lost foreground before screenshot",hostResumed())
            rule.onNodeWithTag("transfer.screen").assertIsDisplayed()
            rule.waitForIdle()
            val snap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            try { File(proof,form+"-"+name+".png").outputStream().use { assertTrue(snap.compress(Bitmap.CompressFormat.PNG,100,it)) } }
            finally { snap.recycle() }
        }
        fun tapTag(tag:String) = activate(rule.onNodeWithTag(tag))
        fun tapText(text:String) {
            val marker = hasText(text,substring=true)
            rule.waitUntil(12_000) { rule.onAllNodes(marker).fetchSemanticsNodes().isNotEmpty() }
            activate(rule.onAllNodes(marker)[0])
        }
        enterTransfer()
        stage("handheld-header")
        assertSections()
        rule.onNodeWithText("Устройства рядом").assertDoesNotExist()
        rule.onNodeWithText("Готов к приёму").assertDoesNotExist()
        rule.onNodeWithText("Сканировать",substring=false).assertExists()
        rule.onNodeWithText("Мой QR",substring=false).assertExists()
        val primary = rule.onNodeWithTag("transfer.send.files")
        primary.assertExists()
        if (!tablet) {
            val a = primary.fetchSemanticsNode().boundsInRoot
            val b = rule.onNodeWithTag("transfer.screen").fetchSemanticsNode().boundsInRoot
            assertTrue("phone CTA outside thumb area", a.center.y > b.top + .66f*b.height)
        }
        take("main")
        val visualOnly = args.getString("visualOnly") == "true"
        if (!visualOnly) {
        tapTag("transfer.my.qr")
        rule.onNodeWithText("Мой QR-код").assertIsDisplayed()
        rule.waitUntil(20_000) { rule.onAllNodesWithContentDescription("QR подключения",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("QR подключения",useUnmergedTree=true).assertIsDisplayed()
        tapText("Закрыть")
        val camera = rule.activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)
        if (!tablet) assertTrue("phone AVD needs emulated camera",camera)
        if (camera) {
            tapTag("transfer.add.device")
            rule.waitUntil(10_000) { rule.onAllNodesWithTag("transfer.qr.scanner").fetchSemanticsNodes().isNotEmpty() }
            tapTag("transfer.qr.close")
        }
        stage("handheld-real-internal-picker")
        tapTag("transfer.send.files")
        tapTag("transfer-source-local")
        rule.onNodeWithTag("transfer-local-picker",useUnmergedTree=true).assertExists()
        tapText("Встроенная память")
        tapText("000-Files-v86-QA")
        tapText("ui-picker-check.txt")
        tapTag("transfer-picker-confirm")
        rule.waitUntil(18_000) { rule.onAllNodesWithTag("transfer.send.pick-peer",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("transfer.send.active",useUnmergedTree=true).assertDoesNotExist()
        assertTrue("file must be staged, not automatically sent", manager.selectedFiles().isNotEmpty())
        rule.onNode(hasText("Отмена") and hasAnyAncestor(hasTestTag("transfer.send.pick-peer")),useUnmergedTree=true).performClick()
        }
        if (!tablet) return
        stage("tablet-filled-receipts")
        val root = File(app.filesDir.canonicalFile,"received").apply { mkdirs() }
        val photo = File(root,if(form=="tablet-landscape") "Закат у озера.jpg" else "Вечерний пейзаж.jpg")
        val video = File(root,if(form=="tablet-landscape") "Первый ролик.mp4" else "Второй ролик.mp4")
        assertFalse(photo.exists()); assertFalse(video.exists())
        try {
            val bmp = Bitmap.createBitmap(640,360,Bitmap.Config.ARGB_8888)
            try {
                val cv = android.graphics.Canvas(bmp)
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                paint.shader = android.graphics.LinearGradient(0f,0f,0f,360f,
                    intArrayOf(Color.rgb(226,28,213),Color.rgb(240,48,207),Color.rgb(255,157,122),Color.rgb(38,77,115)),
                    floatArrayOf(0f,.45f,.68f,1f), android.graphics.Shader.TileMode.CLAMP)
                cv.drawRect(0f,0f,640f,360f,paint); paint.shader=null
                paint.color=Color.rgb(255,218,162); cv.drawCircle(480f,147f,35f,paint)
                paint.color=Color.rgb(107,73,125)
                val far=android.graphics.Path().apply { moveTo(0f,198f); lineTo(114f,125f); lineTo(200f,189f); lineTo(305f,155f); lineTo(440f,215f); lineTo(640f,161f); lineTo(640f,245f); lineTo(0f,245f);close() }
                cv.drawPath(far,paint)
                paint.color=Color.rgb(44,57,90)
                val rim=android.graphics.Path().apply { moveTo(0f,240f);lineTo(135f,185f);lineTo(279f,231f);lineTo(440f,202f);lineTo(640f,237f);lineTo(640f,258f);lineTo(0f,258f);close() }
                cv.drawPath(rim,paint)
                photo.outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG,93,it)) }
            } finally { bmp.recycle() }
            createVideo(video)
            for (file in listOf(video,photo)) history.received(file,file.length(),sha(file),"Тестовое устройство")
            val p = record(history,photo,true); val v = record(history,video,true)
            rule.waitUntil(12_000) { rule.onAllNodesWithTag(rowTag(p), useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
            show(row(p)); awaitColor(p,true); show(row(v)); awaitColor(v,false)
            take("list")
            tapTag("transfer.received.layout")
            show(row(p)); awaitColor(p,true); show(row(v)); awaitColor(v,false)
            val r = row(p).fetchSemanticsNode().boundsInRoot
            val thumb = preview(p).fetchSemanticsNode().boundsInRoot
            assertTrue("decoded grid media must fill the card width", thumb.width > r.width * .76f)
            if (form == "tablet-landscape" && config.screenWidthDp >= 1280) {
                val shell = rule.onNodeWithTag("transfer.screen").fetchSemanticsNode().boundsInRoot
                val left = primary.fetchSemanticsNode().boundsInRoot.left
                val right = rule.onNodeWithTag("transfer.received", useUnmergedTree=true).fetchSemanticsNode().boundsInRoot.right
                assertTrue("landscape tablet clipped to former 1020dp cap",right-left > shell.width*.82f)
            }
            take("grid")
            if (visualOnly) return
            openMedia(p,photo,"received-photo")
            tapTag("transfer.received.selection")
            activate(row(p))
            take("selection")
            tapTag("transfer.received.delete")
            rule.onNodeWithTag("transfer.received.delete.confirm").assertIsDisplayed()
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            rule.waitUntil(5_000) { rule.onAllNodesWithTag("transfer.received.delete.confirm").fetchSemanticsNodes().isEmpty() }
            assertTrue(photo.isFile && video.isFile)
            tapTag("transfer.received.delete")
            tapTag("transfer.received.delete.confirm")
            rule.waitUntil(15_000) { !photo.exists() && video.exists() }
            assertTrue(video.length()>0)
        } finally {
            // All paths here are synthetic files under this emulator's app sandbox.
            // Never strand a synthetic record pointing at a deleted file during the orientation test.
            val journal = history.entries.value
            if (photo.exists() && journal.none { it.received && it.name == photo.name }) photo.delete()
            if (video.exists() && journal.none { it.received && it.name == video.name }) video.delete()
        }
    }

    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Volatile private var currentPhase = "not-started"
    // Baseline lane exists only to reproduce/localize .34's first-photo crash.
    // The .35 gate never sets this flag and must prove resumed destination readiness.
    private val baselineProbe: Boolean get() =
        androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("historyBaseline") == "true"

    private fun stage(phase: String) {
        currentPhase=phase
        val message="HISTORY_V82_STAGE $phase"
        android.util.Log.i("HistoryV82Stage",message)
        println(message)
        System.out.flush()
    }

    private fun stageFailure(t: Throwable) {
        val message="HISTORY_V82_FAILURE phase=$currentPhase type=${t.javaClass.name}"
        android.util.Log.e("HistoryV82Stage",message,t)
        println(message)
        t.printStackTrace(System.out)
        System.out.flush()
    }

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = rule.activity.application as FileManagerApp
    private val tv get() = rule.activity.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK ==
        Configuration.UI_MODE_TYPE_TELEVISION

    private class LegacyContext(base: Context, private val namespace: String) : ContextWrapper(base) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            super.getSharedPreferences(if (name == "transfer-history") namespace else name, mode)
    }

    @Test fun fortyTwoPersistedV81RowsSurviveReopenAndOneNewReceipt() {
        val namespace = "qa-history-v82-" + UUID.randomUUID().toString()
        val context = LegacyContext(app, namespace)
        val prefs = context.getSharedPreferences("transfer-history", Context.MODE_PRIVATE)
        val prefix = "history-v82-" + UUID.randomUUID().toString()
        val root = File(app.filesDir.canonicalFile, "received")
        check(root.isDirectory || root.mkdirs())
        val array = JSONArray()
        val expected = (0 until 42).map { i ->
            val received = i % 2 == 0
            val name = "$prefix-${if (received) "in" else "out"}-$i.bin"
            val path = if (received) File(root, name).absolutePath else name
            JSONObject().put("time", 1_700_000_100_000L - i).put("peer", "Fixture peer $i")
                .put("size", (100+i).toLong()).put("path", path).put("received", received)
                .put("verified", i % 3 == 0).put("apkHash", "").also { array.put(it) }
        }
        try {
            assertTrue(prefs.edit().putString("records", array.toString()).commit())
            val before = TransferHistory(context).entries.value
            assertEquals(42,before.size)
            assertEquals(21,before.count { it.received })
            assertEquals(21,before.count { !it.received })
            before.forEachIndexed { index, entry ->
                val old = expected[index]
                assertEquals(old.getLong("time"),entry.time)
                assertEquals(old.getString("peer"),entry.peer)
                assertEquals(old.getLong("size"),entry.size)
                assertEquals(old.getString("path"),entry.path)
                assertEquals(old.getBoolean("received"),entry.received)
                assertEquals(old.getBoolean("verified"),entry.verified)
                assertEquals(File(old.getString("path")).name,entry.name)
                // Old sent basenames must not acquire an arbitrary local source.
                if (!entry.received) assertEquals("",entry.sourcePath)
            }
            val fresh = TransferHistory(context)
            assertEquals(before,fresh.entries.value)
            val added = File(root,"$prefix-added.bin").apply { writeBytes(byteArrayOf(4,2,8)) }
            try {
                fresh.received(added,added.length(),sha(added),"New fixture")
                assertEquals(43,fresh.entries.value.size)
                assertEquals(before,fresh.entries.value.drop(1))
                assertEquals(fresh.entries.value,TransferHistory(context).entries.value)
            } finally { assertTrue(added.delete()) }
        } finally {
            // This namespace is exclusively synthetic. The installed real history is never reset.
            assertTrue(app.deleteSharedPreferences(namespace))
        }
    }

    @Test fun tvCompactReceivedLayoutsAndRemoteFocus() {
        assertTrue("This scope requires Android TV", tv)
        val history = app.container.transfer.history
        assertTrue("Use pristine disposable install", history.entries.value.isEmpty())
        fun screenshot(name: String) {
            assertTrue("Transfer host is no longer resumed", hostResumed())
            rule.onNodeWithTag("transfer.screen").assertIsDisplayed()
            val bm = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                assertEquals(1920, bm.width); assertEquals(1080, bm.height)
                val dir = File(app.cacheDir, "tv-layout-proof")
                check(dir.isDirectory || dir.mkdirs())
                File(dir, "$name.png").outputStream().use { assertTrue(bm.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bm.recycle() }
        }
        enterTransfer()
        val qr = rule.onNodeWithContentDescription("QR подключения", useUnmergedTree = true)
        val footer = rule.onNodeWithTag("transfer.tv.received", useUnmergedTree = true)
        val upper = rule.onNodeWithTag("transfer.tv.connections", useUnmergedTree = true)
        rule.waitUntil(20_000) { qr.isDisplayed() }
        rule.onNodeWithText("Пока нет файлов", substring = false).assertIsDisplayed()
        val emptyQr = qr.fetchSemanticsNode().boundsInRoot
        val upperRect = upper.fetchSemanticsNode().boundsInRoot
        val footerRect = footer.fetchSemanticsNode().boundsInRoot
        screenshot("Peredacha-TV-empty")
        stage("v86-TV-geometry QR=$emptyQr UPPER=$upperRect FOOTER=$footerRect")
        assertTrue("QR must be mock-sized and square: $emptyQr",
            emptyQr.width in 470f..505f && kotlin.math.abs(emptyQr.width-emptyQr.height)<3f)
        assertTrue("QR must sit in right upper panel", emptyQr.left >= upperRect.center.x)
        assertTrue("Full-width history must sit below QR", footerRect.top >= emptyQr.bottom - 2f)
        // Approved mock: 22dp TV safe gutters, 12dp panel gap, 45/55 adapted partition.
        val qrPanel = rule.onNodeWithTag("transfer.tv.qr.panel", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val devicesPanel = rule.onNodeWithTag("transfer.tv.devices.panel", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val ratio = devicesPanel.width / (devicesPanel.width + qrPanel.width)
        stage("v86-TV-approved-panels LEFT=$devicesPanel RIGHT=$qrPanel QR=$emptyQr FOOTER=$footerRect ratio=$ratio")
        assertTrue("Both TV panels must be aligned with the approved mock and safe margins",
            devicesPanel.top in 145f..185f && devicesPanel.bottom in 660f..705f &&
                kotlin.math.abs(devicesPanel.top-qrPanel.top)<2f &&
                kotlin.math.abs(devicesPanel.bottom-qrPanel.bottom)<2f &&
                kotlin.math.abs(devicesPanel.left-upperRect.left-44f)<=3f &&
                kotlin.math.abs(upperRect.right-qrPanel.right-44f)<=3f &&
                kotlin.math.abs(qrPanel.left-devicesPanel.right-24f)<=3f && ratio in .44f.. .46f)
        assertTrue("Full-width history must align with outer panels and follow them",
            kotlin.math.abs(footerRect.left-devicesPanel.left)<=2f &&
                kotlin.math.abs(footerRect.right-qrPanel.right)<=2f &&
                footerRect.width >= upperRect.width*.95f && footerRect.top >= devicesPanel.bottom)
        assertTrue("QR must be completely inside its right panel",
            emptyQr.left >= qrPanel.left && emptyQr.right <= qrPanel.right &&
                emptyQr.top >= qrPanel.top && emptyQr.bottom <= qrPanel.bottom)
        val ownStatus = rule.onNodeWithTag("transfer.own.availability", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val more = rule.onNodeWithTag("transfer.more", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Real receiver status and options belong inside the QR panel",
            ownStatus.left >= qrPanel.left && ownStatus.right <= qrPanel.right &&
                ownStatus.top >= qrPanel.top && ownStatus.bottom <= qrPanel.bottom &&
                more.left >= qrPanel.left && more.right <= qrPanel.right && more.top >= qrPanel.top && more.bottom <= qrPanel.bottom)
        val dir = File(app.filesDir.canonicalFile, "received")
        check(dir.isDirectory || dir.mkdirs())
        val first = File(dir, "Фото.jpg")
        val second = File(dir, "Видео.mp4")
        val third = File(dir, "Документ.pdf")
        val fourth = File(dir, "Пейзаж.jpg")
        val fifth = File(dir, "Архив.zip")
        val sixth = File(dir, "Фото-2.jpg")
        createPhoto(first)
        createVideo(second)
        third.writeBytes("%PDF-1.4\n%%EOF".toByteArray())
        val landscape = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        try {
            val canvas = android.graphics.Canvas(landscape)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.shader = android.graphics.LinearGradient(0f,0f,0f,360f,
                intArrayOf(Color.rgb(38,88,149),Color.rgb(249,183,120),Color.rgb(24,56,48)), null, android.graphics.Shader.TileMode.CLAMP)
            canvas.drawRect(0f,0f,640f,360f,paint)
            paint.shader=null
            paint.color=Color.rgb(255,215,132); canvas.drawCircle(480f,104f,48f,paint)
            paint.color=Color.rgb(51,84,108)
            val mountains=android.graphics.Path().apply { moveTo(0f,290f);lineTo(120f,115f);lineTo(220f,280f);lineTo(342f,74f);lineTo(550f,290f);lineTo(640f,180f);lineTo(640f,360f);lineTo(0f,360f);close() }
            canvas.drawPath(mountains, paint)
            paint.color=Color.rgb(25,69,55);canvas.drawOval(-40f,276f,700f,500f,paint)
            fourth.outputStream().use { assertTrue(landscape.compress(Bitmap.CompressFormat.JPEG,93,it)) }
        } finally { landscape.recycle() }
        fifth.writeBytes(byteArrayOf(80,75,5,6,0,0,0,0))
        fourth.copyTo(sixth)
        val files = listOf(first, second, third, fourth, fifth, sixth)
        for (f in files.asReversed()) {
            history.received(f, f.length(), sha(f), "QA fixture")
            Thread.sleep(12)
        }
        val entries = files.map { record(history, it, true) }
        rule.waitUntil(20_000) { entries.take(2).all { row(it).isDisplayed() } }
        assertSections()
        awaitColor(entries[0], photoColor=true)
        awaitColor(entries[1], photoColor=false)
        rule.waitUntil(15_000) { preview(entries[3]).isDisplayed() }
        val qrAfter = qr.fetchSemanticsNode().boundsInRoot
        assertEquals("QR geometry must not jump with file count", emptyQr, qrAfter)
        val rail = rule.onNodeWithTag("transfer.received.rail", useUnmergedTree = true)
        rail.assertIsDisplayed()
        instrumentation.setInTouchMode(false)
        row(entries[0]).performSemanticsAction(SemanticsActions.RequestFocus)
        row(entries[0]).assertIsFocused().assertHasClickAction()
        screenshot("Peredacha-TV-cards")
        rule.waitUntil(10_000) { entries.take(5).all { row(it).isDisplayed() } }
        val bounds = entries.take(5).map { row(it).fetchSemanticsNode().boundsInRoot }
        stage("v86-TV-cards-geometry $bounds")
        assertTrue("Five compact cards must be horizontal and below the upper panel",
            bounds.zipWithNext().all { (a,b) -> a.right < b.left && kotlin.math.abs(a.top-b.top)<2f } &&
                bounds.all { it.top >= footerRect.top && it.bottom <= footerRect.bottom + 2f &&
                    it.width in 300f..390f && it.height in 225f..295f })
        val mediaBounds = preview(entries[0]).fetchSemanticsNode().boundsInRoot
        assertTrue("TV media preview should retain useful height at five columns: $mediaBounds",
            mediaBounds.height in 150f..185f)
        // Actual remote focus movement, including scroll to cards initially beyond the viewport.
        for (i in 0 until entries.lastIndex) {
            row(entries[i]).performKeyInput { pressKey(Key.DirectionRight) }
            rule.waitUntil(8_000) {
                runCatching { row(entries[i+1]).assertIsFocused(); true }.getOrDefault(false)
            }
        }
        row(entries.last()).assertIsDisplayed()
        screenshot("Peredacha-TV-scrolled")
        rail.performScrollToIndex(0)
        row(entries[0]).performSemanticsAction(SemanticsActions.RequestFocus)
        row(entries[0]).assertIsFocused()
        row(entries[0]).performKeyInput { pressKey(Key.DirectionCenter) }
        waitViewerReady(entries[0], first, "v86-tv-photo")
        returnFromViewer(entries[0], "v86-tv-photo")
        assertEquals(6, history.entries.value.size)
        activate(rule.onNodeWithTag("transfer.received.layout"))
        val list = rule.onNodeWithTag("transfer.received.list", useUnmergedTree = true)
        list.assertIsDisplayed()
        row(entries[0]).assertIsDisplayed()
        row(entries[1]).assertIsDisplayed()
        screenshot("Peredacha-TV-list")
        val a = row(entries[0]).fetchSemanticsNode().boundsInRoot
        val b = row(entries[1]).fetchSemanticsNode().boundsInRoot
        assertTrue("List must be vertical and wide", a.bottom < b.top && a.width >= footerRect.width * .9f)
        assertEquals(emptyQr, qr.fetchSemanticsNode().boundsInRoot)
        activate(rule.onNodeWithTag("transfer.received.selection"))
        activate(row(entries[0])); row(entries[0]).assertIsSelected()
        activate(row(entries[1])); row(entries[1]).assertIsSelected()
        rule.onNodeWithText("Выбрано: 2", substring=false).assertIsDisplayed()
        screenshot("Peredacha-TV-selected")
        activate(rule.onNodeWithTag("transfer.received.delete"))
        rule.onNodeWithText("Удалить файлы: 2?", substring=false).assertIsDisplayed()
        activate(rule.onNodeWithTag("transfer.received.delete.confirm"))
        rule.waitUntil(20_000) { history.entries.value.size == 4 }
        assertFalse(first.exists()); assertFalse(second.exists())
        assertTrue(files.drop(2).all { it.exists() })
        stage("v86-TV-layout-QR-stable-five-compact-real-cards-list-DPAD-open-select-delete-PASS")

        // Approved-mock visual proof on the same disposable installation. Use real prefs, real files
        // and the production renderer. Three deliberately unreachable saved test devices cannot claim online.
        val trust = app.getSharedPreferences("transfer-trusted-certificates", Context.MODE_PRIVATE)
        val saved = listOf("Тестовый телефон" to "1".repeat(64), "Тестовый планшет" to "2".repeat(64),
            "Тестовый ТВ" to "3".repeat(64))
        check(saved.none { trust.contains(it.first) })
        val edit = trust.edit()
        saved.forEach { (name,pin) -> edit.putString(name,pin) }
        assertTrue(edit.commit())
        val peerRows = saved.map { (_,pin) -> rule.onNodeWithTag("transfer-device-"+pin.uppercase(java.util.Locale.ROOT).chunked(2).joinToString(":")) }
        val honestStatus = hasText("Статус неизвестен", substring=true) or hasText("Не в сети", substring=true)
        // List was left active after deleting the two disposable functional fixtures.
        activate(rule.onNodeWithTag("transfer.received.layout"))
        fun visualFile(name: String): File = File(dir,name).also { check(!it.exists()) }
        fun suppliedVisual(argument: String, file: File) {
            val encoded = checkNotNull(InstrumentationRegistry.getArguments().getString(argument))
            require(encoded.length in 100..32_768)
            file.writeBytes(java.util.Base64.getDecoder().decode(encoded))
        }
        val photo = visualFile("Фото.jpg")
        val video = visualFile("Видео.mp4")
        suppliedVisual("mockPhotoBase64",photo)
        suppliedVisual("mockVideoBase64",video)
        assertNotNull(android.graphics.BitmapFactory.decodeFile(photo.path)?.also { it.recycle() })
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(video.path)
            assertNotNull(retriever.getFrameAtTime(0L)?.also { it.recycle() })
        } finally { retriever.release() }
        val apk = visualFile("Приложение.apk")
        File(app.applicationInfo.sourceDir).copyTo(apk)
        val pdf = visualFile("Отчёт.pdf")
        val document = android.graphics.pdf.PdfDocument()
        try {
            val page = document.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300,440,1).create())
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize=20f; color=Color.BLACK }
            page.canvas.drawText("Тестовый документ", 24f, 50f, paint)
            document.finishPage(page)
            pdf.outputStream().use { document.writeTo(it) }
        } finally { document.close() }
        val zip = visualFile("Архив-2.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { archive ->
            archive.putNextEntry(java.util.zip.ZipEntry("README.txt"))
            archive.write("Disposable TV test archive".toByteArray())
            archive.closeEntry()
        }
        val visualFiles = listOf(photo,video,apk,pdf,zip)
        for (f in visualFiles.asReversed()) {
            history.received(f,f.length(),sha(f),"QA mock fixture")
            Thread.sleep(12)
        }
        val visualEntries = visualFiles.map { record(history,it,true) }
        rule.waitForIdle()
        screenshot("Peredacha-TV-approved-foreground")
        rule.waitUntil(20_000) {
            peerRows.all { node -> runCatching { node.assertIsDisplayed().assert(honestStatus); true }.getOrDefault(false) }
        }
        val visualRail = rule.onNodeWithTag("transfer.received.rail", useUnmergedTree=true)
        visualRail.performScrollToIndex(0)
        rule.waitUntil(20_000) {
            visualEntries.all { row(it).isDisplayed() } &&
                preview(visualEntries[0]).isDisplayed() && preview(visualEntries[1]).isDisplayed()
        }
        row(visualEntries[0]).performSemanticsAction(SemanticsActions.RequestFocus)
        row(visualEntries[0]).assertIsFocused()
        screenshot("Peredacha-TV-approved-filled")
        // The photos/video must be decoded, colourful real preview pixels, not glyphs or test blocks.
        for (entry in visualEntries.take(2)) {
            val bitmap = preview(entry).captureToImage().toPixelMap()
            val colours = mutableSetOf<Int>()
            for (y in 0 until bitmap.height step 12) for (x in 0 until bitmap.width step 12) colours += bitmap[x,y].toArgb()
            assertTrue("Natural synthetic media must render actual varied pixels", colours.size > 20)
        }
        assertEquals(emptyQr,qr.fetchSemanticsNode().boundsInRoot)
        for (node in peerRows) node.assertIsDisplayed().assert(honestStatus)
        activate(rule.onNodeWithTag("transfer.received.layout"))
        row(visualEntries[0]).performSemanticsAction(SemanticsActions.RequestFocus)
        row(visualEntries[0]).assertIsFocused()
        screenshot("Peredacha-TV-approved-list")
        stage("v86-TV-approved-mock-proof-PASS QR-stable panels-filled-real-media-and-honest-saved-devices")
    }

    @Test fun separatedJournalShowsRealMediaOpensFilesAndHandlesMissingWithoutReset() {
        val manager = app.container.transfer
        val history = manager.history
        assertTrue("Run this targeted QA on a pristine disposable installation",history.entries.value.isEmpty())
        val unique = "history-v82-" + UUID.randomUUID().toString()
        val root = File(app.filesDir.canonicalFile,"received")
        check(root.isDirectory || root.mkdirs())
        val owned = mutableListOf<File>()
        fun file(suffix: String): File = File(root,"$unique-$suffix").also { owned += it; check(!it.exists()) }
        val missingSent = File(app.cacheDir,"$unique-sent-missing.bin").also { owned += it; it.writeText("staged only") }
        val missingReceived = file("received-missing.bin").apply { writeText("temporarily here") }
        val sentPhoto = file("sent-photo.jpg")
        val sentVideo = file("sent-video.mp4")
        val sentBinary = file("sent-binary.bin").apply { writeBytes(byteArrayOf(5,7,9,11)) }
        val receivedPhoto = file("received-photo.jpg")
        val receivedVideo = file("received-video.mp4")
        val receivedBinary = file("received-binary.bin").apply { writeBytes(byteArrayOf(8,6,4,2)) }
        var failure: Throwable? = null
        try {
            stage("journal-enter-start")
            enterTransfer()
            stage("journal-enter-complete")
            // Exercise the real staging/selection path, including a non-durable cache source.
            addSent(manager,listOf(missingSent))
            history.received(missingReceived,missingReceived.length(),sha(missingReceived),"Fixture receipt")
            assertTrue(missingSent.delete());assertTrue(missingReceived.delete())
            val unavailableSent = record(history,missingSent,false)
            val unavailableReceived = record(history,missingReceived,true)
            assertEquals("",unavailableSent.sourcePath)
            assertSections()
            stage("missing-sent-start")
            row(unavailableSent).assertDoesNotExist()
            stage("missing-sent-returned")
            stage("missing-received-start")
            if (showReceived()) assertUnavailable(unavailableReceived) else row(unavailableReceived).assertDoesNotExist()
            stage("missing-received-returned")
            assertEquals(2,history.entries.value.size)

            stage("fixture-generation-start")
            createPhoto(sentPhoto)
            createPhoto(receivedPhoto)
            createVideo(sentVideo)
            sentVideo.copyTo(receivedVideo)
            addSent(manager,listOf(sentPhoto,sentVideo,sentBinary))
            listOf(receivedPhoto,receivedVideo,receivedBinary).forEach {
                history.received(it,it.length(),sha(it),"Fixture receipt")
            }
            val before = history.entries.value.toList()
            assertEquals(8,before.size)
            assertEquals(4,before.count { it.received })
            assertEquals(4,before.count { !it.received })
            assertSections()
            stage("eight-records-and-sections-verified")
            for ((f,received) in listOf(sentPhoto to false,sentVideo to false,sentBinary to false,
                                        receivedPhoto to true,receivedVideo to true,receivedBinary to true)) {
                val entry = record(history,f,received)
                val fixture = "${if(received) "received" else "sent"}-${f.extension}"
                stage("$fixture-row-start")
                if (!received) assertEquals(f.canonicalPath,entry.sourcePath)
                if (!received || !showReceived()) {
                    row(entry).assertDoesNotExist()
                    assertEquals(before,history.entries.value)
                    continue
                }
                show(row(entry))
                row(entry).assertHasClickAction()
                // The preview child is tagged only after genuine media decoding.
                // Binary rows intentionally show KindBadge without this media tag.
                when (f.extension) {
                    "jpg" -> awaitColor(entry,photoColor=true)
                    "mp4" -> awaitColor(entry,photoColor=false)
                    "bin" -> assertBadgePixels(entry)
                }
                stage("$fixture-preview-verified")
                when (f.extension) {
                    "jpg","mp4" -> openMedia(entry,f,fixture)
                    "bin" -> openBinary(entry,f,fixture)
                }
                assertEquals(before,history.entries.value)
                stage("$fixture-history-retained")
                if (f==receivedPhoto) {
                    if (baselineProbe) {
                        stage("baseline-first-photo-returned-without-crash")
                        return
                    }
                    rapidDoubleOpen(entry,f)
                    assertEquals(before,history.entries.value)
                    stage("rapid-double-open-history-retained")
                    // Recreate with an actual image destination at the top, rather than
                    // merely recreating the already returned journal.
                    activate(row(entry))
                    waitViewerReady(entry,f,"viewer-before-recreate")
                    stage("viewer-activity-recreate-start")
                    rule.activityRule.scenario.recreate()
                    waitViewerReady(entry,f,"viewer-after-recreate")
                    returnFromViewer(entry,"viewer-after-recreate")
                    assertEquals(before,history.entries.value)
                }
            }
            // Recreate the actual hub, then independently read the persisted journal.
            stage("activity-recreate-start")
            rule.activityRule.scenario.recreate()
            enterTransfer()
            assertSections()
            assertEquals(before,history.entries.value)
            assertEquals(before,TransferHistory(app).entries.value)
            listOf(sentPhoto,receivedPhoto).forEach { f ->
                val entry = before.single { it.name == f.name }
                if (entry.received && showReceived()) { show(row(entry));row(entry).assertHasClickAction() }
                else row(entry).assertDoesNotExist()
            }
            stage("activity-recreate-and-persisted-history-verified")
        } catch (t: Throwable) {
            failure=t
            // Publish the exact first throwable before cleanup or ActivityScenario teardown
            // can mask it with a secondary lifecycle exception.
            stageFailure(t)
            throw t
        } finally {
            try {
                stage("fixture-cleanup-start")
                manager.clearShared()
                // Never clear another test's/file owner's history. Only our unique isolated fixture.
                if (history.entries.value.all { it.name.startsWith(unique) }) history.clear()
                owned.forEach { if (it.exists()) assertTrue("Cannot remove disposable fixture ${it.name}",it.delete()) }
                stage("fixture-cleanup-complete")
            } catch (cleanup: Throwable) {
                stageFailure(cleanup)
                val primary=failure
                if (primary!=null) primary.addSuppressed(cleanup) else throw cleanup
            }
        }
    }

    private fun addSent(manager: TransferManager, files: List<File>) {
        val selection = checkNotNull(runBlocking {
            withTimeout(20_000) { checkNotNull(manager.share(files)).await() }
        })
        assertEquals(files.map { it.name }.toSet(),selection.map { it.name }.toSet())
        selection.forEach { manager.history.sent(it,"Fixture destination",true) }
        manager.clearShared()
    }

    private fun record(history: TransferHistory, f: File, received: Boolean) =
        history.entries.value.single { it.name == f.name && it.received == received }

    private fun rowTag(entry: TransferHistory.Entry) =
        "transfer.history.${if (entry.received) "received" else "sent"}.${entry.time}.${entry.path}"

    private fun row(entry: TransferHistory.Entry) = rule.onNodeWithTag(rowTag(entry))

    private fun hostResumed(): Boolean = runCatching {
        rule.activityRule.scenario.state==androidx.lifecycle.Lifecycle.State.RESUMED &&
            !rule.activity.isFinishing && !rule.activity.isDestroyed
    }.getOrDefault(false)

    private fun awaitJournal(entry: TransferHistory.Entry) {
        rule.waitUntil(12_000) {
            hostResumed() &&
                rule.onAllNodesWithTag("transfer.history.viewer.resumed",useUnmergedTree=true).fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodesWithTag("transfer-local-picker",useUnmergedTree=true).fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodesWithText("Файл перемещён, удалён или недоступен. Можно найти его заново.",substring=false).fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodesWithTag("hub-tab-TRANSFER").fetchSemanticsNodes().isNotEmpty() &&
                rule.onAllNodesWithTag("transfer.received",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() &&
                rule.onAllNodesWithTag(rowTag(entry)).fetchSemanticsNodes().isNotEmpty()
        }
        show(row(entry))
        row(entry).assertHasClickAction()
        rule.onAllNodes(hasText("Файл недоступен") and hasAnyAncestor(hasTestTag(rowTag(entry))), useUnmergedTree=true).assertCountEquals(0)
        assertTrue("Host activity is finishing after journal return",hostResumed())
    }

    private fun preview(entry: TransferHistory.Entry) =
        rule.onNodeWithTag("transfer.history.preview.${entry.time}.${entry.path}",useUnmergedTree=true)

    private fun enterTransfer() {
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("hub-tab-TRANSFER").fetchSemanticsNodes().isNotEmpty() }
        activate(rule.onNodeWithTag("hub-tab-TRANSFER"))
        rule.waitUntil(15_000) { rule.onAllNodesWithTag("transfer.screen").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun showReceived() = rule.activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) ||
        rule.activity.resources.configuration.smallestScreenWidthDp >= 600

    private fun assertSections() {
        rule.onNodeWithTag("transfer.sent",useUnmergedTree=true).assertDoesNotExist()
        val received = rule.onNodeWithTag("transfer.received",useUnmergedTree=true)
        if (showReceived()) received.assertExists() else received.assertDoesNotExist()
    }

    private fun show(node: SemanticsNodeInteraction) {
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed()
    }

    private fun activate(node: SemanticsNodeInteraction) {
        show(node)
        if (tv) {
            instrumentation.setInTouchMode(false)
            node.performSemanticsAction(SemanticsActions.RequestFocus)
            node.performKeyInput { pressKey(Key.DirectionCenter) }
        } else node.performClick()
    }

    private fun assertUnavailable(entry: TransferHistory.Entry) {
        row(entry).assertHasClickAction()
        activate(row(entry))
        rule.onNodeWithText("Файл недоступен",substring=false).assertIsDisplayed()
        val locate=rule.onNodeWithText("Найти файл",substring=false)
        locate.assertIsDisplayed().assertHasClickAction()
        if (tv) {
            // The TV product path really opens its D-pad-compatible built-in picker.
            // Observe its real dialog, then back out without selecting a user's file.
            activate(locate)
            val pickerTag="transfer-local-picker"
            rule.waitUntil(7_000) { rule.onAllNodesWithTag(pickerTag,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag(pickerTag,useUnmergedTree=true).assertIsDisplayed()
            rule.onNodeWithText("Файл недоступен",substring=false).assertDoesNotExist()
            // The picker opens at the root (folder == null). Deliver one real
            // key to the focused Dialog window. MainRule.back() instead calls
            // MainActivity's dispatcher and can skip the dialog's dismiss path.
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            awaitJournal(entry)
            return
        }
        val open=AtomicReference<Intent>()
        // On touch devices verify the real SAF launch path without choosing or reading a user's file.
        val monitor=object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if(intent.action!=Intent.ACTION_OPEN_DOCUMENT)return null
                open.set(Intent(intent))
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED,null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            activate(locate)
            rule.waitUntil(7_000) { open.get()!=null }
            val intent=checkNotNull(open.get())
            // ActivityResultContracts.OpenDocument from Activity 1.13.0 emits
            // ACTION_OPEN_DOCUMENT and */* without promising CATEGORY_OPENABLE.
            assertEquals(Intent.ACTION_OPEN_DOCUMENT,intent.action)
            assertEquals("*/*",intent.type)
            assertNull(intent.data)
            assertNull(intent.clipData)
            assertFalse(intent.hasExtra(Intent.EXTRA_STREAM))
        } finally { instrumentation.removeMonitor(monitor) }
        // The intercepted picker returned RESULT_CANCELED; verify that this
        // returned to the original journal without any extra navigation.
        awaitJournal(entry)
    }

    private fun awaitColor(entry: TransferHistory.Entry, photoColor: Boolean) {
        // A placeholder with a valid testTag is not a thumbnail. Require real fixture pixels.
        rule.waitUntil(20_000) {
            runCatching {
                val pixels = preview(entry).captureToImage().toPixelMap()
                var count = 0
                for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                    val p = pixels[x,y]
                    if (photoColor) {
                        if (p.red > .78f && p.blue > .70f && p.green < .30f) count++
                    } else if (p.green > .68f && p.red < .34f && p.blue < .34f) count++
                }
                count >= 30 && count >= pixels.width*pixels.height/15
            }.getOrDefault(false)
        }
    }

    private fun assertBadgePixels(entry: TransferHistory.Entry) {
        // KindBadge has no decoded-preview tag. Sample the actual row's left
        // thumbnail area, not the filename or the entire row background.
        val pixels = row(entry).captureToImage().toPixelMap()
        val side=minOf(pixels.height,pixels.width/3)
        val colors = mutableSetOf<Int>()
        for (y in pixels.height/4 until pixels.height*3/4)
            for (x in side/6 until side*2/3) colors += pixels[x,y].toArgb()
        assertTrue("Binary badge is not a blank uniform placeholder",colors.size >= 3)
    }

    private fun waitViewerReady(entry: TransferHistory.Entry, file: File, fixture: String) {
        stage("$fixture-await-real-viewer-title-and-lifecycle")
        rule.waitUntil(15_000) {
            hostResumed() &&
                rule.onAllNodesWithTag(rowTag(entry)).fetchSemanticsNodes().isEmpty() &&
                (baselineProbe || rule.onAllNodesWithTag("transfer.history.viewer.resumed",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()) &&
                rule.onAllNodesWithText(file.name,substring=false).fetchSemanticsNodes().isNotEmpty() &&
                (!tv || rule.onAllNodesWithTag("tv-media-surface").fetchSemanticsNodes().isNotEmpty())
        }
        // A filename alone or semantic visibility during a transition is not readiness.
        if(!baselineProbe) rule.onNodeWithTag("transfer.history.viewer.resumed",useUnmergedTree=true).assertExists()
        if (tv) rule.onNodeWithTag("tv-media-surface").assertExists()
        assertTrue("Media host is not resumed",hostResumed())
        stage("$fixture-viewer-resumed-title-verified")
        // Real on-screen compositor pixels, including native video surfaces.
        // The small synthetic solid-color media makes a placeholder or empty page fail.
        val photo = file.extension.equals("jpg",true)
        rule.waitUntil(20_000) {
            runCatching {
                val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return@runCatching false
                try {
                    var matched=0
                    var total=0
                    val stride=maxOf(4,minOf(bitmap.width,bitmap.height)/80)
                    for (y in bitmap.height/5 until bitmap.height*4/5 step stride) {
                        for (x in bitmap.width/5 until bitmap.width*4/5 step stride) {
                            val c = bitmap.getPixel(x,y)
                            total++
                            val r=android.graphics.Color.red(c); val g=android.graphics.Color.green(c); val b=android.graphics.Color.blue(c)
                            if (if(photo) r>198 && b>178 && g<77 else g>173 && r<87 && b<87) matched++
                        }
                    }
                    val valid=matched>=30 && matched*20>=total
                    if(valid) {
                        val dir=java.io.File(app.cacheDir,"history-v83-proof")
                        check(dir.isDirectory || dir.mkdirs())
                        val target=java.io.File(dir,fixture+".png")
                        target.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)) }
                    }
                    valid
                } finally { bitmap.recycle() }
            }.getOrDefault(false)
        }
        stage("$fixture-real-viewer-pixels-verified")
    }

    private fun returnFromViewer(entry: TransferHistory.Entry, fixture: String) {
        stage("$fixture-physical-back-send")
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        stage("$fixture-physical-back-delivered")
        awaitJournal(entry)
        stage("$fixture-single-back-exact-journal-returned")
    }

    private fun openMedia(entry: TransferHistory.Entry, file: File, fixture: String) {
        stage("$fixture-activate-row")
        activate(row(entry))
        stage("$fixture-row-activated")
        waitViewerReady(entry,file,fixture)
        returnFromViewer(entry,fixture)
    }

    private fun rapidDoubleOpen(entry: TransferHistory.Entry, file: File) {
        stage("rapid-double-open-two-genuine-semantic-clicks")
        show(row(entry))
        // Obtain the actual clickable action while the row is displayed, then
        // deliver two clicks in the same main-loop turn before IO can finish.
        val click = checkNotNull(row(entry).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.runOnIdle {
            assertTrue(click())
            assertTrue(click())
        }
        stage("rapid-double-open-two-clicks-dispatched")
        waitViewerReady(entry,file,"rapid-double-open")
        // If a second viewer was enqueued, one Back would leave the viewer
        // instead of the exact journal. This is checked, not assumed.
        returnFromViewer(entry,"rapid-double-open")
    }

    private fun openBinary(entry: TransferHistory.Entry, file: File, fixture: String) {
        stage("$fixture-activate-binary-row")
        activate(row(entry))
        stage("$fixture-binary-row-activated")
        val expected = "History QA verified ${file.name} bytes=${file.length()} sha256=${sha(file)} uid="
        val testPackage = instrumentation.context.packageName
        val deadline = android.os.SystemClock.elapsedRealtime()+20_000
        var opened = ""
        var chooserSelected = false
        var onceSelected = false
        while (android.os.SystemClock.elapsedRealtime()<deadline) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root != null) {
                val result = find(root) { node -> node.packageName?.toString()==testPackage &&
                    node.text?.toString()?.startsWith(expected)==true }
                if (result != null) { opened=result.text.toString();break }
                val chooser = find(root) { node -> node.packageName?.toString()!=app.packageName &&
                    node.packageName?.toString()!=testPackage &&
                    node.text?.toString()=="History QA byte viewer" }
                // The resolver can leave the chosen row visible when it adds
                // the one-time-selection buttons. Never keep re-clicking the row.
                if (!chooserSelected && chooser != null) chooserSelected=clickAccessible(chooser)
                else if (chooserSelected && !onceSelected) {
                    val justOnce = find(root) { node -> node.packageName?.toString()!=app.packageName &&
                        node.packageName?.toString()!=testPackage &&
                        node.text?.toString() in setOf("Just once","Только сейчас","Только в этот раз") }
                    if (justOnce != null) onceSelected=clickAccessible(justOnce)
                }
            }
            android.os.SystemClock.sleep(250)
        }
        assertTrue("Actual separate test Activity did not verify granted bytes",opened.startsWith(expected))
        val uid = opened.removePrefix(expected).toInt()
        assertNotEquals("Reader must be a separate Android UID",Process.myUid(),uid)
        stage("$fixture-independent-view-grant-bytes-verified")
        stage("$fixture-global-back-send")
        assertTrue(instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
        awaitJournal(entry)
        stage("$fixture-exact-journal-returned")
    }

    private fun find(node: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (match(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            find(child,match)?.let { return it }
        }
        return null
    }

    private fun clickAccessible(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        repeat(5) {
            if (current?.isClickable==true &&
                current?.performAction(AccessibilityNodeInfo.ACTION_CLICK)==true) return true
            current = current?.parent
        }
        return false
    }

    private fun sha(f: File): String =
        MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun createPhoto(f: File) {
        val bitmap = Bitmap.createBitmap(160,128,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.rgb(242,18,235))
            f.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,96,it)) }
        } finally { bitmap.recycle() }
    }

    /** Encode a real small green H.264 MP4 using ordinary platform APIs, no fixture storage permission. */
    private fun createVideo(f: File) {
        // The existing hosted runner can supply a tiny synthetic ffmpeg MP4 as an
        // instrumentation argument. It is decoded only into our private fixture,
        // so older TV emulators need no H.264 encoder and no storage permission.
        val supplied=InstrumentationRegistry.getArguments().getString("historyVideoBase64")
        if (!supplied.isNullOrBlank()) {
            require(supplied.length<=32_768 && f.absoluteFile==f.canonicalFile)
            val bytes=java.util.Base64.getDecoder().decode(supplied)
            require(bytes.size in 128..24_576)
            f.writeBytes(bytes)
            validateVideoFrame(f)
            return
        }
        val width=160;val height=128
        val format=MediaFormat.createVideoFormat("video/avc",width,height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE,160_000)
            setInteger(MediaFormat.KEY_FRAME_RATE,8)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
        }
        val codec=MediaCodec.createEncoderByType("video/avc")
        val muxer=MediaMuxer(f.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val info=MediaCodec.BufferInfo()
        var track=-1;var muxing=false;var inputEnded=false;var outputEnded=false;var frame=0
        try {
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);codec.start()
            val until=android.os.SystemClock.elapsedRealtime()+25_000
            while (!outputEnded && android.os.SystemClock.elapsedRealtime()<until) {
                if (!inputEnded) {
                    val i=codec.dequeueInputBuffer(10_000)
                    if (i>=0) {
                        val pts=frame*125_000L
                        if (frame==8) {
                            codec.queueInputBuffer(i,0,0,pts,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded=true
                        } else {
                            val image=checkNotNull(codec.getInputImage(i))
                            val values=intArrayOf(145,54,34)
                            image.planes.forEachIndexed { planeIndex,plane ->
                                val cols=if(planeIndex==0)width else width/2
                                val rows=if(planeIndex==0)height else height/2
                                val buf=plane.buffer;val start=buf.position()
                                for(y in 0 until rows) for(x in 0 until cols)
                                    buf.put(start+y*plane.rowStride+x*plane.pixelStride,values[planeIndex].toByte())
                            }
                            codec.queueInputBuffer(i,0,width*height*3/2,pts,0);frame++
                        }
                    }
                }
                val out=codec.dequeueOutputBuffer(info,10_000)
                if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    check(!muxing);track=muxer.addTrack(codec.outputFormat);muxer.start();muxing=true
                } else if(out>=0) {
                    if(info.size>0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0) {
                        check(muxing)
                        val buf=checkNotNull(codec.getOutputBuffer(out))
                        buf.position(info.offset);buf.limit(info.offset+info.size)
                        muxer.writeSampleData(track,buf,info)
                    }
                    outputEnded=(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0
                    codec.releaseOutputBuffer(out,false)
                }
            }
            check(outputEnded && muxing && frame==8)
        } finally {
            runCatching { codec.stop() };codec.release()
            if(muxing)muxer.stop()
            muxer.release()
        }
        validateVideoFrame(f)
    }

    private fun validateVideoFrame(f: File) {
        assertTrue(f.isFile && f.length()>0)
        val retriever=MediaMetadataRetriever()
        try {
            retriever.setDataSource(f.absolutePath)
            val bitmap=checkNotNull(retriever.getFrameAtTime(250_000))
            try {
                val color=bitmap.getPixel(bitmap.width/2,bitmap.height/2)
                assertTrue(Color.green(color)>170 && Color.red(color)<90 && Color.blue(color)<90)
            } finally { bitmap.recycle() }
        } finally { retriever.release() }
    }
}
