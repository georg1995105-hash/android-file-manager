package io.personal.filemanager

import android.os.SystemClock
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import java.net.InetSocketAddress
import java.security.MessageDigest

/** Same fixture against the actual v71 + v72 installations; no physical Wi-Fi or time estimates. */
@RunWith(AndroidJUnit4::class)
class TransferReconnectV72Test {
    @Test fun rememberedEndpointAfterForegroundRestartDeliversBytes() = runBlocking(Dispatchers.IO) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val expected = InstrumentationRegistry.getArguments().getString("mode") ?: error("mode required")
        val pm = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        @Suppress("DEPRECATION")
        assertEquals(if (expected == "v72") 72 else 71, pm.versionCode)
        val mgr = TransferManager(ctx)
        val session = mgr.peerSession
        val root = File(ctx.cacheDir, "reconnect-qa-${System.nanoTime()}").apply { check(mkdirs()) }
        val files = listOf("one.bin","two.bin").mapIndexed { i,name ->
            File(root,"${root.name}-$name").apply { writeBytes(ByteArray(4096+i*1407){ ((it*11+i) % 253).toByte() }) }
        }
        fun time()=SystemClock.elapsedRealtime()
        val metrics = mutableMapOf<String,Any>()
        suspend fun endpoint(): String = withTimeout(12_000) {
            while (!mgr.state.value.running || mgr.state.value.addresses.isEmpty()) delay(15)
            mgr.state.value.addresses.first()
        }
        try {
            mgr.start()
            val oldAddress=endpoint()
            val pin=mgr.state.value.fingerprint
            val initial=TransferClient(oldAddress,pin)
            val pair=async { initial.pairTrusted(ctx,"v72 fixture") }
            withTimeout(12_000){
                while (!pair.isCompleted && mgr.state.value.approvals.isEmpty()) delay(20)
                mgr.state.value.approvals.firstOrNull()?.let { mgr.approve(it.id,true) }
                pair.await()
            }
            assertTrue(initial.trusted)
            mgr.stop()
            val start=time()
            mgr.foregroundOpened()
            val nowAddress=endpoint()
            metrics["receiver_ms"]=time()-start
            val cachedProof=runCatching { TransferClient(oldAddress).inspect(1500)==pin }.getOrDefault(false)
            metrics["cached_proof"]=cachedProof;metrics["cached_probe_end_ms"]=time()-start
            metrics["same_port"]=Uri.parse(oldAddress).port==Uri.parse(nowAddress).port
            if(expected=="v72") assertTrue("cached endpoint lost after foreground restart",cachedProof)
            // The baseline fallback here uses the harness endpoint, NOT measured Android/mDNS time.
            val address=if(cachedProof) oldAddress else nowAddress
            assertEquals(pin, TransferClient(address).inspect(1500))
            val peer=TransferClient(address,pin)
            withTimeout(8000){peer.pairTrusted(ctx,"v72 fixture",automatic=true)}
            assertTrue(peer.trusted);assertTrue(mgr.state.value.approvals.isEmpty())
            metrics["authenticated_ms"]=time()-start
            session.client=peer;session.connectedName="v72 fixture"
            val items=requireNotNull(requireNotNull(mgr.share(files)).await())
            session.armSendConsent(items,pin)
            assertTrue(session.consumeSendConsent(items,pin))
            val queue=TransferQueue(ctx,session,"v72 fixture",peer.base,pin,true,items)
            session.queue=queue
            withTimeout(35_000){queue.send(mgr,peer)}
            metrics["batch_done_ms"]=time()-start
            assertEquals(files.size,queue.confirmedCount)
            assertTrue(queue.pending.isEmpty() && queue.uncertain.isEmpty())
            for(f in files) assertArrayEquals(f.readBytes(),File(mgr.receivedDirectory,f.name).readBytes())
            session.queue=null
            mgr.foregroundClosed()
            withTimeout(6000){while(mgr.state.value.running)delay(20)}
            // No fake online state; a stopped receiver does not pass certificate proof.
            assertFalse(runCatching{TransferClient(address).inspect(400)==pin}.getOrDefault(false))
            if(expected=="v72"){
                // Occupied remembered port: force a different port, authenticate again and then
                // prove that this real replacement is retained on another foreground restart.
                val held=ServerSocket().apply { reuseAddress=true;bind(InetSocketAddress(Uri.parse(address).port)) }
                val next=try{
                    mgr.foregroundOpened()
                    endpoint().also { replacement ->
                        assertNotEquals(Uri.parse(address).port,Uri.parse(replacement).port)
                        assertEquals(pin,TransferClient(replacement).inspect(1000))
                        val other=TransferClient(replacement,pin)
                        withTimeout(8000){other.pairTrusted(ctx,"v72 fixture",automatic=true)}
                        assertTrue(other.trusted);assertTrue(mgr.state.value.approvals.isEmpty())
                    }
                }finally{held.close()}
                mgr.foregroundClosed()
                withTimeout(6000){while(mgr.state.value.running)delay(20)}
                mgr.foregroundOpened()
                assertEquals(next,endpoint())
                assertEquals(pin,TransferClient(next).inspect(1000))
                metrics["occupied_fallback"]=true
            }
            val report="mode=$expected "+metrics.entries.joinToString(" "){ "${it.key}=${it.value}" }
            Log.i("PFM_RECONNECT_QA",report)
            // Status text is visible via 'am instrument -w -r' even when Logcat buffers roll.
            InstrumentationRegistry.getInstrumentation().sendStatus(2,android.os.Bundle().apply { putString("metrics",report) })
        } finally {
            mgr.stop()
            files.forEach { File(mgr.receivedDirectory,it.name).delete() };root.deleteRecursively()
        }
    }
}