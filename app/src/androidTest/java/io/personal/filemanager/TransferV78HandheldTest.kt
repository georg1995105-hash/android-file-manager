package io.personal.filemanager

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Exact .30 product on actual hosted handheld/tablet AVDs. Real touch input
 * through the picker, with a disposable authenticated native listener. The
 * independent UID and Keystore identity boundary has its separate TV9 proof.
 */
@RunWith(AndroidJUnit4::class)
class TransferV78HandheldTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    val inst get()=InstrumentationRegistry.getInstrumentation()
    private fun report(s:String) {
        android.util.Log.i("V78_HANDHELD",s)
        inst.sendStatus(2,Bundle().apply{putString("proof",s)})
    }
    private fun observed(m:SemanticsMatcher)=runCatching{rule.onAllNodes(m).fetchSemanticsNodes()}.getOrDefault(emptyList())
    private fun node(m:SemanticsMatcher):SemanticsNodeInteraction {
        rule.waitUntil(15_000) {
            if(observed(m).isNotEmpty())true
            else{
                runCatching {rule.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToNode(m)}
                observed(m).isNotEmpty()
            }
        }
        return rule.onAllNodes(m).onFirst()
    }
    private fun tag(t:String)=node(hasTestTag(t))
    private fun button(label:String,substring:Boolean=false)=node(hasText(label,substring=substring) and hasClickAction())
    private fun tap(n:SemanticsNodeInteraction) {
        if(!n.isDisplayed())n.performScrollTo()
        n.assertIsDisplayed().assertIsEnabled().assertHasClickAction()
        n.performTouchInput{click(center)}
    }
    private fun awaitLabel(label:String)=rule.waitUntil(15_000){rule.onAllNodesWithText(label,substring=true).fetchSemanticsNodes().isNotEmpty()}
    private fun digest(f:File)=fileHashes(f).first
    private fun capture(name:String) {
        val b=inst.uiAutomation.takeScreenshot()
        assertNotNull(b)
        File(inst.targetContext.getExternalFilesDir(null),"handheld-proof").apply{mkdirs()}.let{dir->
            File(dir,"$name.png").outputStream().use{assertTrue(b!!.compress(Bitmap.CompressFormat.PNG,90,it))}
        }
        b!!.recycle()
    }
    @Test fun pickerToActualReceiverThenSecondFile() {
        val role=InstrumentationRegistry.getArguments().getString("role") ?: error("role")
        val ctx=inst.targetContext
        val cfg=rule.activity.resources.configuration
        assertFalse(ctx.packageManager.hasSystemFeature("android.hardware.type.television"))
        val wide=role.startsWith("tablet")
        assertEquals(wide,cfg.smallestScreenWidthDp>=600)
        assertEquals(if(role.endsWith("-landscape"))Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT,cfg.orientation)
        if(wide)assertEquals(35,Build.VERSION.SDK_INT) else assertEquals(37,Build.VERSION.SDK_INT)
        val root=Environment.getExternalStorageDirectory().canonicalFile
        val src=File(root,"Download/V78-qa-$role").apply{mkdirs()}
        val empty=File(src,"empty").apply{mkdirs()}
        val pic=File(src,"QA-Photo.jpg")
        val note=File(src,"QA-Report.txt").apply{writeText("synthetic transfer $role")}
        val next=File(src,"QA-Next.bin").apply{writeBytes(ByteArray(151337){(it*11%251).toByte()})}
        Bitmap.createBitmap(120,72,Bitmap.Config.ARGB_8888).also {bmp->
            bmp.eraseColor(0xff29795a.toInt())
            pic.outputStream().use{assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG,90,it))}
            bmp.recycle()
        }
        val destination=File(root,"Download/V78-qa-receive-$role").apply{mkdirs()}
        val expected=listOf(pic,note,next).associate{it.name to digest(it)}
        val manager=(rule.activity.application as FileManagerApp).container.transfer
        val fixture=TransferManager(ctx.createDeviceProtectedStorageContext())
        val peerName="QA Native Receiver $role"
        val prefs=ctx.getSharedPreferences("transfer-trusted-certificates",Context.MODE_PRIVATE)
        val endpoints=ctx.getSharedPreferences("transfer-peer-endpoints",Context.MODE_PRIVATE)
        var pin=""
        try {
            val address=runBlocking(Dispatchers.IO){
                fixture.history.selectFolder(destination)
                fixture.start()
                withTimeout(20_000){while(!fixture.state.value.running||fixture.state.value.addresses.isEmpty())delay(50)}
                pin=fixture.state.value.fingerprint
                val endpoint=fixture.state.value.addresses.first()
                assertEquals(pin,TransferClient(endpoint).inspect(1500))
                val c=TransferClient(endpoint,pin)
                val pair=async{c.pairTrusted(ctx,Build.MODEL)}
                withTimeout(15_000){
                    while(!pair.isCompleted&&fixture.state.value.approvals.isEmpty())delay(50)
                    fixture.state.value.approvals.firstOrNull()?.let{fixture.approve(it.id,true)}
                    pair.await()
                }
                assertTrue(c.trusted)
                assertTrue(prefs.edit().putString(peerName,pin).commit())
                assertTrue(endpoints.edit().putString(pin,endpoint).commit())
                TransferMutualConsent.defer(ctx,pin)
                endpoint
            }
            tap(tag("hub-tab-TRANSFER"))
            rule.runOnIdle{manager.discovery.peers.value=listOf(TransferDiscovery.Peer("Мои файлы $peerName",address))}
            val pickerTag="transfer-local-picker"
            fun openPicker() {
                tap(tag("transfer.mode.send"))
                tap(tag("transfer-source-local"))
                val picker=tag(pickerTag)
                val width=picker.fetchSemanticsNode().boundsInRoot.width
                val display=rule.activity.resources.displayMetrics.widthPixels
                if(wide) {
                    assertTrue("Tablet picker should nearly fill display: $width / $display",width>display*.88)
                    tag("transfer-wide-file-grid").assertExists()
                }else {
                    assertTrue("Phone retains compact picker: $width / $display",width<display*.98)
                    rule.onNodeWithTag("transfer-wide-file-grid").assertDoesNotExist()
                }
                report("$role screen=${display} picker=${width} compact=${!wide}")
                tap(button("Встроенная память"))
                tap(button("Download",true))
                tap(button(src.name,true))
            }
            openPicker()
            tap(button(empty.name,true))
            awaitLabel("Здесь нет доступных файлов или папок.")
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);rule.waitForIdle()
            tap(button(pic.name,true))
            tag("transfer-picker-confirm").assertIsEnabled()
            tap(button(pic.name,true))
            tag("transfer-picker-confirm").assertIsNotEnabled()
            tap(button(pic.name,true))
            if(wide)tap(tag("transfer-picker-cancel"))else tap(button("Отмена"))
            rule.waitUntil(10_000){observed(hasTestTag(pickerTag)).isEmpty()}
            assertTrue(manager.selectedFiles().isEmpty())
            assertTrue(destination.listFiles().orEmpty().filter{it.isFile}.isEmpty())
            report("$role back from empty folder, two touches toggle selection, cancelled without preparing/sending")
            openPicker()
            tag("transfer-picker-confirm").assertIsNotEnabled()
            tap(button(pic.name,true));tap(button(note.name,true))
            capture("$role-two-selected")
            tap(tag("transfer-picker-confirm"))
            rule.waitUntil(25_000){manager.selectedFiles().size==2}
            assertEquals(expected.filterKeys{it!=next.name},manager.selectedFiles().associate{it.name to it.hash})
            awaitLabel("Выберите получателя · 2")
            val t0=SystemClock.elapsedRealtime()
            tap(tag("transfer-device-$pin"))
            rule.waitUntil(90_000){manager.selectedFiles().isEmpty()&&manager.peerSession.queue==null&&manager.peerSession.receipts.size==2}
            assertEquals(pin,manager.peerSession.client?.pin)
            assertEquals(expected.filterKeys{it!=next.name},manager.peerSession.receipts.associate{it.item.name to it.item.hash})
            for(f in listOf(pic,note)){
                val saved=File(destination,f.name)
                assertEquals(digest(f),digest(saved))
                assertEquals(1,destination.listFiles().orEmpty().count{it.name.startsWith(f.nameWithoutExtension)})
            }
            report("$role actual picker→known pinned receiver→2 verified receipts ${SystemClock.elapsedRealtime()-t0}ms, no duplicate")
            capture("$role-sent")
            // Next picker reopens empty; same connected recipient receives it
            // automatically after confirm, without another target selection.
            openPicker()
            tag("transfer-picker-confirm").assertIsNotEnabled()
            tap(button(next.name,true));tap(tag("transfer-picker-confirm"))
            rule.waitUntil(90_000){manager.selectedFiles().isEmpty()&&manager.peerSession.queue==null&&manager.peerSession.receipts.size==1&&File(destination,next.name).isFile}
            assertEquals(next.name,manager.peerSession.receipts.single().item.name)
            assertEquals(pin,manager.peerSession.client?.pin)
            assertEquals(expected,listOf(pic,note,next).associate{it.name to digest(File(destination,it.name))})
            assertEquals(3,destination.listFiles().orEmpty().count{it.isFile})
            assertEquals(expected,listOf(pic,note,next).associate{it.name to digest(it)})
            assertTrue(fixture.state.value.approvals.isEmpty())
            report("$role next picker empty, automatic second transfer to same pin, 3 exact originals unchanged, no duplicate/re-pair")
        }finally{
            fixture.stop()
            manager.stop()
            manager.forgetDevices() // only this disposable emulator's test installations
            src.deleteRecursively();destination.deleteRecursively()
        }
    }
}
