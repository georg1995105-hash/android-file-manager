package io.personal.filemanager

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.SystemClock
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
import java.net.ServerSocket
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.update
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

@RunWith(AndroidJUnit4::class)
class TransferReconnectV75UiTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()

    @Test fun rememberedPeerChangedPortAndMixedFilesRetriedExactlyOnce() {
        val offlineOnly=InstrumentationRegistry.getArguments().getString("offlineOnly")=="true"
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val fixtureContext=ctx.createDeviceProtectedStorageContext()
        val fixture=TransferManager(fixtureContext)
        val prefs=ctx.getSharedPreferences("transfer-trusted-certificates",Context.MODE_PRIVATE)
        val ep=ctx.getSharedPreferences("transfer-peer-endpoints",Context.MODE_PRIVATE)
        val label="QA reconnect receiver"
        val prefix="qa75-"+UUID.randomUUID().toString().take(8)
        val source=File(Environment.getExternalStorageDirectory(),"Download/$prefix").apply { check(mkdirs()) }
        val mixed=if(offlineOnly) emptyList() else listOf(File(source,"$prefix-document.txt").apply { writeText("document "+prefix) },
            File(source,"$prefix-archive.zip").apply { ZipOutputStream(outputStream()).use { z -> z.putNextEntry(ZipEntry("fixture.txt"));z.write(prefix.toByteArray());z.closeEntry() } },
            File(source,"$prefix-package.apk").also { File("/sdcard/Download/pfm-known-qa.apk").copyTo(it) },
            File(source,"$prefix-audio.mp3").apply { writeBytes(ByteArray(4099) { (it%251).toByte() }) },
            File(source,"$prefix-large.bin").apply {
                val block=ByteArray(128*1024){(it%251).toByte()}
                var left=290L*1024*1024+23
                outputStream().buffered(block.size).use { out -> while(left>0) {
                    val count=minOf(left,block.size.toLong()).toInt();out.write(block,0,count);left-=count
                } }
            })
        val extra=File(source,"$prefix-offline.txt").apply { writeText("offline "+prefix) }
        var pin=""
        var previousEndpoint:String?=null
        var hintUsed=false
        val manager=(rule.activity.application as FileManagerApp).container.transfer
        val availableEndpoint=AtomicReference<String?>(null)
        val discoveryRefills=AtomicInteger()
        fun evidence(phase:String) : String {
            val queue=manager.peerSession.queue
            val state=fixture.state.value
            val sizes=(mixed+extra).joinToString(","){ f -> f.name.substringAfter(prefix+"-")+":"+File(fixture.receivedDirectory,f.name).let {if(it.exists())it.length() else -1L} }
            val q=queue?.let { "pending="+it.pending.map { f -> f.name }+" running="+it.running+" uncertain="+it.uncertain.size+" failures="+it.failures.values+" done="+it.done+" total="+it.total+" remoteFree="+it.remoteFree } ?: "none"
            return "QA75 phase=$phase busy="+manager.peerSession.busy+" preparing="+manager.peerSession.preparingSelection+" selected="+manager.selectedFiles().size+" message="+manager.peerSession.message+" queue="+q+" discovered="+manager.discovery.peers.value.map { it.address }+" fixture="+state.addresses+" receiving="+state.receiving.toString()+" exact_dest_sizes=$sizes"
        }
        fun report(phase:String) {
            val line=evidence(phase)
            android.util.Log.i("QA75Transfer",line)
            InstrumentationRegistry.getInstrumentation().sendStatus(2,android.os.Bundle().apply { putString("diagnostic",line) })
        }
        // Same-process DNS-SD can suppress our own service. Only the test
        // supplies a live endpoint advertisement, and only while fixture is
        // actually listening. Production must still inspect TLS and pair.
        val feedScope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val feeder=feedScope.launch {
            while(isActive) {
                val address=availableEndpoint.get()
                if(address!=null && address in fixture.state.value.addresses &&
                    address !in manager.state.value.addresses &&
                    manager.discovery.peers.value.none {it.address==address}) {
                    val count=discoveryRefills.incrementAndGet()
                    android.util.Log.i("QA75Transfer","QA75 fixture_advertisement_lost refill=$count live=$address")
                    manager.discovery.peers.update { old -> if(old.any {it.address==address})old else old+TransferDiscovery.Peer("Мои файлы $label",address) }
                }
                delay(300)
            }
        }
        fun receiverAddress():String=runBlocking(Dispatchers.IO) {
            withTimeout(12_000){while(fixture.state.value.addresses.isEmpty())delay(20)}
            fixture.state.value.addresses.first()
        }
        fun makeAvailable():String {
            fixture.foregroundOpened()
            val address=receiverAddress()
            assertEquals(pin,TransferClient(address).inspect(1500))
            availableEndpoint.set(address)
            report("fixture-live")
            // A single disposable AVD may suppress self-advertisements. Use
            // the actual live listener's endpoint as the discovery fixture,
            // never as trusted identity; production must still verify its pin.
            if(manager.discovery.peers.value.none {it.address==address}) {
                hintUsed=true
                rule.runOnIdle { manager.discovery.peers.value = listOf(TransferDiscovery.Peer("Мои файлы $label",address)) }
            }
            return address
        }
        fun stopAndRotate(address:String) {
            availableEndpoint.set(null)
            fixture.stop()
            val oldPort=android.net.Uri.parse(address).port
            // Do not race Android TIME_WAIT / linger sockets by attempting to
            // bind the just-closed old port. Choose a genuinely free new port
            // for the isolated receiver's existing preferred-port setting.
            runBlocking(Dispatchers.IO) {
                withTimeout(5000) {
                    while(runCatching { TransferClient(address).inspect(400) }.isSuccess) delay(100)
                }
                check(fixture.state.value.addresses.isEmpty())
                var next=oldPort
                repeat(6) { if(next==oldPort)next=ServerSocket(0).use { it.localPort } }
                check(next!=oldPort && next in 1024..65535)
                check(fixtureContext.getSharedPreferences("transfer-local-listener",Context.MODE_PRIVATE).edit().putInt("nativePort",next).commit())
                android.util.Log.i("QA75Transfer","QA75 fixture old TLS inaccessible; next preferred port="+next)
            }
            rule.runOnIdle { manager.discovery.peers.value=emptyList() }
            report("old-listener-inaccessible")
        }
        fun clickText(text:String) {
            val match=hasText(text,substring=true) and hasClickAction()
            rule.waitUntil(10_000) {
                if(rule.onAllNodes(match).fetchSemanticsNodes().isNotEmpty()) true
                else {
                    runCatching { rule.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToNode(match) }
                    rule.onAllNodes(match).fetchSemanticsNodes().isNotEmpty()
                }
            }
            val node=rule.onNode(match)
            if(!node.isDisplayed())node.performScrollTo()
            node.performClick()
        }
        fun choose(files:List<File>) {
            rule.onNodeWithTag("transfer.mode.send").performClick()
            rule.onNodeWithTag("transfer-source-local").performClick()
            rule.onNodeWithTag("transfer-local-picker").assertExists()
            clickText("Встроенная память")
            clickText("Download")
            clickText(source.name)
            files.forEach { clickText(it.name) }
            rule.onNodeWithTag("transfer-picker-confirm").performClick()
            report("picker-confirmed")
        }
        fun sha(file:File):ByteArray {
            val digest=java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer=ByteArray(128*1024)
                while(true){val n=input.read(buffer);if(n<0)break;if(n>0)digest.update(buffer,0,n)}
            }
            return digest.digest()
        }
        fun verifyDelivered(files:List<File>) {
            val begin=SystemClock.elapsedRealtime()
            var last=0L
            var terminalSince=0L
            try {
                rule.waitUntil(120_000) {
                    val now=SystemClock.elapsedRealtime()
                    if(now-last>5000){last=now;report("await-exact-"+(now-begin))}
                    val q=manager.peerSession.queue
                    val complete=files.all { File(fixture.receivedDirectory,it.name).exists() } &&
                        q==null && manager.selectedFiles().isEmpty()
                    // Fail fast only when UI/preparation/network are idle and
                    // the terminal pending state is stable for 6s.
                    val idle=!manager.peerSession.busy && !manager.peerSession.preparingSelection && q?.running!=true
                    if(!complete && idle) {
                        if(terminalSince==0L)terminalSince=now
                        if(now-terminalSince>6000)throw AssertionError(evidence("terminal-incomplete"))
                    } else terminalSince=0L
                    complete
                }
            } catch(e:Throwable) { report("failure-before-cleanup");throw e }
            report("exact-delivered")
            for(f in files) {
                val delivered=File(fixture.receivedDirectory,f.name)
                assertEquals(f.length(),delivered.length())
                assertArrayEquals("SHA256 "+f.name,sha(f),sha(delivered))
                val names=fixture.receivedDirectory.listFiles().orEmpty().filter { it.name.startsWith(f.nameWithoutExtension) }
                assertEquals("No duplicate of "+f.name,1,names.size)
            }
        }
        try {
            runBlocking(Dispatchers.IO) {
                fixture.start()
                val address=receiverAddress()
                pin=fixture.state.value.fingerprint;previousEndpoint=ep.getString(pin,null)
                val peer=TransferClient(address,pin)
                val auth=async{peer.pairTrusted(ctx,Build.MODEL)}
                withTimeout(12_000){while(!auth.isCompleted&&fixture.state.value.approvals.isEmpty())delay(20)
                    fixture.state.value.approvals.firstOrNull()?.let { fixture.approve(it.id,true) };auth.await()}
                check(peer.trusted)
                prefs.edit().putString(label,pin).commit();ep.edit().putString(pin,address).commit()
                fixture.stop()
            }
            rule.waitUntil(20_000){rule.onAllNodesWithTag("hub-tab-TRANSFER").fetchSemanticsNodes().isNotEmpty()}
            val begin=SystemClock.elapsedRealtime()
            makeAvailable()
            rule.onNodeWithTag("hub-tab-TRANSFER").performClick()
            val row=hasText(label) and hasClickAction()
            rule.waitUntil(12_000){rule.onAllNodes(row and hasText("В сети",substring=true)).fetchSemanticsNodes().isNotEmpty()}
            val online=SystemClock.elapsedRealtime()-begin
            rule.onNode(row).performScrollTo().performClick()
            rule.waitUntil(12_000){runCatching { rule.onNode(row).assertIsSelected() }.isSuccess && manager.peerSession.client?.token?.isNotEmpty()==true}
            val stale=requireNotNull(manager.peerSession.client)
            report("known-authenticated")
            var mixedMs=0L
            if(!offlineOnly) {
                stopAndRotate(stale.base)
                val replacement=makeAvailable()
                assertNotEquals(stale.base,replacement)
                assertSame(stale,manager.peerSession.client)
                report("stale-selected-replacement-live")
                val sendStarted=SystemClock.elapsedRealtime()
                choose(mixed)
                verifyDelivered(mixed)
                File(fixture.receivedDirectory,"$prefix-package.apk").copyTo(File("/sdcard/Download/pfm-verified-qa.apk"),overwrite=true)
                mixedMs=SystemClock.elapsedRealtime()-sendStarted
                assertEquals(replacement,manager.peerSession.client?.base)
                assertEquals(pin,manager.peerSession.client?.pin)
                assertTrue(fixture.state.value.approvals.isEmpty())
            }
            val replacement=requireNotNull(manager.peerSession.client).base

            // An offline selection becomes a real durable queue, not vanished consent.
            stopAndRotate(replacement)
            choose(listOf(extra))
            rule.waitUntil(20_000) {
                !manager.peerSession.busy && manager.peerSession.queue?.pending?.size==1
            }
            assertEquals(extra.name,manager.peerSession.queue?.pending?.single()?.name)
            assertFalse(File(fixture.receivedDirectory,extra.name).exists())
            val second=makeAvailable()
            assertNotEquals(replacement,second)
            // This pending queue failed before any payload, so there are no
            // per-file failures. The actual compact phone action is "Продолжить".
            assertTrue(manager.peerSession.queue?.failures?.isEmpty()==true)
            clickText("Продолжить")
            report("actual-continue-clicked")
            verifyDelivered(listOf(extra))
            assertEquals(second,manager.peerSession.client?.base)
            assertEquals(pin,manager.peerSession.client?.pin)
            assertTrue(fixture.state.value.approvals.isEmpty())
            InstrumentationRegistry.getInstrumentation().sendStatus(2,android.os.Bundle().apply {
                putString("metrics","ui_online_ms=$online picker_and_mixed_send_ms=$mixedMs discovery_fixture=$hintUsed fixture_refills=${discoveryRefills.get()} mixed_exact=${mixed.size} mixed_bytes=${mixed.sumOf { it.length() }} offline_retry_exact=1")
            })
        } finally {
            availableEndpoint.set(null);feeder.cancel();feedScope.cancel()
            fixture.stop()
            (mixed+extra).forEach { f ->
                f.delete();fixture.receivedDirectory.listFiles().orEmpty().filter{it.name.startsWith(f.nameWithoutExtension)}.forEach{it.delete()}
            }
            source.delete()
            prefs.edit().remove(label).commit()
            if(pin.isNotBlank()) { val e=ep.edit();if(previousEndpoint==null)e.remove(pin)else e.putString(pin,previousEndpoint);e.commit() }
        }
    }
}
