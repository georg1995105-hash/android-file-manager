package io.personal.filemanager

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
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

private const val TV_PACKAGE = "io.personal.filemanager"
private const val PEER_PACKAGE = "io.personal.filemanager.consentpeer"
private const val TV_NAME = "QA television"
private const val PEER_NAME = "QA previously paired device"
private object LegacyQA {
    val inst get() = InstrumentationRegistry.getInstrumentation()
    val ctx get() = inst.targetContext
    val manager get() = (ctx.applicationContext as FileManagerApp).container.transfer
    val files get() = File(android.os.Environment.getExternalStorageDirectory(), "Download/transfer-legacy-qa")
    val prefs get() = ctx.getSharedPreferences("transfer-trusted-certificates", Context.MODE_PRIVATE)
    val endpoints get() = ctx.getSharedPreferences("transfer-peer-endpoints", Context.MODE_PRIVATE)
    val outbound get() = ctx.getSharedPreferences("transfer-outbound", Context.MODE_PRIVATE)
    val inbound get() = ctx.getSharedPreferences("transfer-inbound", Context.MODE_PRIVATE)
    fun proof(message:String) {
        android.util.Log.i("LEGACY_TV_QA",message)
        inst.sendStatus(2, Bundle().apply { putString("proof",message) })
    }
    fun checkTv() {
        assertTrue(Build.VERSION.SDK_INT==28)
        assertEquals(Configuration.UI_MODE_TYPE_TELEVISION,ctx.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK)
        val other=if(ctx.packageName==TV_PACKAGE)PEER_PACKAGE else TV_PACKAGE
        assertNotEquals(ctx.applicationInfo.uid,ctx.packageManager.getApplicationInfo(other,0).uid)
    }
    suspend fun until(limit:Long=30_000, p:()->Boolean) {withTimeout(limit){while(!p())delay(100)}}
    suspend fun start(role:String):String {
        manager.history.selectFolder(File(files,"received-$role").apply { mkdirs() })
        manager.start()
        until { manager.state.value.running && manager.state.value.addresses.isNotEmpty() }
        val s=manager.state.value
        val address=s.addresses.first()
        assertEquals(s.fingerprint,TransferClient(address).inspect(1500))
        File(files,"$role-endpoint").writeText(address+"\n"+s.fingerprint)
        proof("$role listening as independent UID")
        inst.sendStatus(2,Bundle().apply{putString("ready",role)})
        return address
    }
    fun marker(name:String)=File(files,name)
    fun target(role:String):Pair<String,String> = marker("$role-endpoint").readLines().let { it[0] to it[1] }
    fun saveKnown(name:String,pin:String,address:String) {
        assertTrue(prefs.edit().putString(name,pin).commit())
        assertTrue(endpoints.edit().putString(pin,address).commit())
    }
    fun bytes()=ByteArray(192*1024+15){(it*7%251).toByte()}
}
@RunWith(AndroidJUnit4::class)
class TransferLegacyHostTest {
    @Test fun hostSeed() = runBlocking(Dispatchers.IO) {
        LegacyQA.checkTv();assertEquals(TV_PACKAGE,LegacyQA.ctx.packageName)
        val m=LegacyQA.manager
        try {
            LegacyQA.start("seed")
            LegacyQA.until { m.state.value.approvals.size==1 }
            m.approve(m.state.value.approvals.single().id,true)
            LegacyQA.until { LegacyQA.marker("seed-complete").exists() }
            assertEquals(1,LegacyQA.inbound.all.size)
            assertTrue(LegacyQA.prefs.all.isEmpty())
            LegacyQA.proof("old one-way pairing: only receive permission persisted on TV; no outbound pin")
        } finally {m.stop()}
    }
    @Test fun seedPeer()= runBlocking(Dispatchers.IO) {
        LegacyQA.checkTv();assertEquals(PEER_PACKAGE,LegacyQA.ctx.packageName)
        val (address,pin)=LegacyQA.target("seed")
        val peer=TransferClient(address,pin)
        peer.pairTrusted(LegacyQA.ctx,PEER_NAME,automatic=false)
        assertTrue(peer.trusted&&!peer.uploadOnly)
        assertEquals(TransferPermissionProof.AUTHORIZED,peer.checkPermission(LegacyQA.ctx))
        LegacyQA.saveKnown(TV_NAME,pin,address)
        assertNotNull(LegacyQA.outbound.getString(pin,null))
        LegacyQA.marker("seed-complete").writeText("done")
    }
    @Test fun hostGrant()= runBlocking(Dispatchers.IO) {
        LegacyQA.checkTv();val m=LegacyQA.manager
        val identity=LegacyQA.inbound.all.keys.single()
        try {
            LegacyQA.start("grant")
            LegacyQA.until(150_000) { LegacyQA.marker("denied").exists() }
            assertNull(TransferMutualConsent.migratedPin(LegacyQA.ctx,identity))
            assertTrue(LegacyQA.prefs.all.isEmpty())
            assertEquals(1,LegacyQA.inbound.all.size)
            LegacyQA.marker("deny-checked").writeText("denied and original inbound preserved")
            LegacyQA.until(150_000) { LegacyQA.marker("granted").exists() }
            val pin=LegacyQA.marker("granted").readText()
            assertEquals(pin, TransferMutualConsent.migratedPin(LegacyQA.ctx,identity))
            assertTrue(LegacyQA.prefs.all.values.contains(pin))
            assertNotNull(TransferMutualConsent.outboundKey(LegacyQA.ctx,pin))
            assertNull(LegacyQA.outbound.getString(pin,null))
            assertTrue(LegacyQA.inbound.contains(identity))
            LegacyQA.proof("actual signed grant bound legacy identity to same remote pin, stored scoped reverse key; old inbound unchanged")
        } finally {m.stop()}
    }
    @Test fun hostReceive()= runBlocking(Dispatchers.IO) {
        LegacyQA.checkTv();val m=LegacyQA.manager
        try {
            LegacyQA.start("receive")
            val (address,pin)=LegacyQA.target("receive")
            LegacyQA.until(150_000){LegacyQA.marker("sent").exists()}
            val f=File(m.receivedDirectory,"legacy-payload.bin")
            assertArrayEquals(LegacyQA.bytes(),f.readBytes())
            assertEquals(1,m.receivedDirectory.listFiles().orEmpty().count{it.name.startsWith("legacy-payload")})
            val hash=fileHashes(f).first
            val record=m.history.entries.value.filter{it.name=="legacy-payload.bin"}
            assertEquals(1,record.size);assertTrue(record.single().received&&record.single().verified)
            LegacyQA.proof("receiver actual bytes=${f.length()} sha256=$hash receipt=verified exactly_one")
            // Revoke only this entirely disposable test installation.
            m.forgetDevices()
            LegacyQA.marker("revoked").writeText("done")
            LegacyQA.until(30_000){LegacyQA.marker("revoke-checked").exists()}
            LegacyQA.proof("revoked scoped sender could not reconnect")
        } finally {m.stop()}
    }
}
@RunWith(AndroidJUnit4::class)
class TransferLegacyDpadTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private fun remote(node:SemanticsNodeInteraction) {
        if(!node.isDisplayed())node.performScrollTo()
        node.assertIsDisplayed().assertHasClickAction()
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        node.assertIsFocused()
        node.performKeyInput{pressKey(Key.DirectionCenter)}
    }
    private fun tag(value:String):SemanticsNodeInteraction {
        rule.waitUntil(20_000){rule.onAllNodesWithTag(value).fetchSemanticsNodes().isNotEmpty()}
        return rule.onNodeWithTag(value)
    }
    private fun text(value:String):SemanticsNodeInteraction {
        val match=hasText(value) and hasClickAction()
        rule.waitUntil(20_000){rule.onAllNodes(match).fetchSemanticsNodes().isNotEmpty()}
        return rule.onNode(match)
    }
    private fun open() {
        LegacyQA.checkTv();LegacyQA.inst.setInTouchMode(false)
        remote(tag("hub-tab-TRANSFER"))
        tag("transfer.devices").assertExists()
    }
    private fun known(role:String):Pair<String,String> {
        val (address,pin)=LegacyQA.target(role)
        assertEquals(pin,TransferClient(address).inspect(1500))
        LegacyQA.saveKnown(TV_NAME,pin,address)
        rule.runOnIdle {
            LegacyQA.manager.discovery.peers.value=listOf(TransferDiscovery.Peer("Мои файлы "+TV_NAME,address))
        }
        return address to pin
    }
    @Test fun inboundDpad() {
        open()
        assertTrue(LegacyQA.prefs.all.isEmpty())
        val row=tag("transfer.inbound.device")
        row.assert(hasText("Только приём · настроить отправку"))
        rule.onAllNodesWithText("0 в сети").onFirst().assertExists()
        assertFalse(LegacyQA.prefs.all.values.any{it is String&&it.contains(":")})
        remote(row)
        rule.waitUntil(5_000){rule.onAllNodesWithText("Повторно сканировать QR не нужно",substring=true).fetchSemanticsNodes().isNotEmpty()}
        remote(text("Понятно"))
        assertTrue(LegacyQA.prefs.all.isEmpty())
        LegacyQA.proof("TV inbound-only row receives DPAD center, explains native counterpart consent without a new QR; no authority created")
    }
    @Test fun grantFromKnown() {
        open();val m=LegacyQA.manager;val (address,pin)=known("grant")
        val oldKey=LegacyQA.outbound.getString(pin,null)
        assertNotNull(oldKey)
        val row=tag("transfer-device-$pin")
        remote(row)
        remote(text("Не сейчас"))
        assertFalse(TransferMutualConsent.allowed(LegacyQA.ctx,pin))
        assertTrue(TransferMutualConsent.canRequest(LegacyQA.ctx,pin))
        assertFalse(TransferMutualConsent.canOffer(LegacyQA.ctx,pin))
        val before=requireNotNull(m.peerSession.client)
        assertEquals(TransferPermissionProof.AUTHORIZED,before.checkPermission(LegacyQA.ctx))
        // Valid FULL session, real signature, but a different legacy sender
        // identity may not create any reverse trust. A wrong TLS pin also fails.
        val fake=TransferClient(address,pin)
        val primary=requireNotNull(oldKey)
        val id=fake.api("/pair","POST",JSONObject().put("name",PEER_NAME).put("deviceKey",primary).put("automatic",true)).getString("id")
        val response=fake.api("/pair/$id")
        fake.token=response.getString("token")
        val local=TransferTls.identityPin()
        assertNotEquals(local,pin)
        val reverse=ReciprocalProtocol.deriveReverseKey(primary,local,pin)
        val bad=ReciprocalBinding(local,pin,response.getString("reciprocalChallenge"),
            response.getLong("reciprocalExpiresAt"),"e".repeat(64),reverse.transferHash(),null)
        val body=JSONObject().put("binding",bad.toJson()).put("proof",TransferTls.signReciprocal(bad,"claim").toJson()).put("reverseKey",reverse)
        assertTrue(runCatching{fake.api("/reciprocal","POST",body)}.isFailure)
        assertTrue(runCatching { TransferClient(address,local).api("/trust","POST",JSONObject().put("deviceKey",primary)) }.isFailure)
        LegacyQA.proof("valid signature with wrong original inbound identity rejected; mismatched TLS pin not accepted")
        LegacyQA.marker("denied").writeText("done")
        rule.waitUntil(15_000){LegacyQA.marker("deny-checked").exists()}
        remote(row)
        rule.waitUntil(15_000){!m.peerSession.busy&&m.peerSession.client?.token?.isNotEmpty()==true}
        assertFalse(rule.textShown("Разрешить приём от этого устройства?"))
        remote(tag("transfer.mutual.explicit"))
        remote(text("Разрешить"))
        rule.waitUntil(30_000){TransferMutualConsent.completed(LegacyQA.ctx,pin)}
        assertEquals(oldKey,LegacyQA.outbound.getString(pin,null))
        assertEquals(TransferPermissionProof.AUTHORIZED,requireNotNull(m.peerSession.client).checkPermission(LegacyQA.ctx))
        assertEquals(0,m.state.value.approvals.size)
        tag("transfer-device-$pin").assertIsSelected()
        assertFalse(rule.onAllNodesWithTag("transfer.mutual.explicit").fetchSemanticsNodes().isNotEmpty())
        val actual=TransferTls.identityPin()
        LegacyQA.marker("granted").writeText(actual)
        LegacyQA.proof("explicit remote consent persisted after previous decline; original FULL direction remains authorized, no QR/repeated prompt")
    }
    @Test fun sendFromMigrated(){
        open()
        val m=LegacyQA.manager
        val (address,pin)=LegacyQA.target("receive")
        val identity=LegacyQA.inbound.all.keys.single()
        assertEquals(pin,TransferMutualConsent.migratedPin(LegacyQA.ctx,identity))
        LegacyQA.endpoints.edit().putString(pin,address).commit()
        rule.runOnIdle{m.discovery.peers.value=listOf(TransferDiscovery.Peer("Мои файлы "+PEER_NAME,address))}
        rule.onNodeWithTag("transfer.inbound.device").assertDoesNotExist()
        val row=tag("transfer-device-$pin")
        rule.waitUntil(20_000){rule.onAllNodes(hasTestTag("transfer-device-$pin") and hasText("В сети",substring=true)).fetchSemanticsNodes().isNotEmpty()}
        val source=File(LegacyQA.files,"legacy-payload.bin").apply{writeBytes(LegacyQA.bytes())}
        // Picker tested separately. Start with its exact consent boundary:
        // actual manager-selected hash snapshot and consent for one selection.
        val items=runBlocking{requireNotNull(m.share(listOf(source))?.await())}
        rule.runOnIdle { m.peerSession.armSendConsent(items,null) }
        remote(row)
        rule.waitUntil(90_000){m.peerSession.receipts.size==1&&m.peerSession.queue==null&&m.selectedFiles().isEmpty()}
        assertEquals(pin,m.peerSession.client?.pin)
        assertTrue(requireNotNull(m.peerSession.client).uploadOnly)
        assertTrue(m.peerSession.receipts.single().item.hash==fileHashes(source).first)
        LegacyQA.proof("TV selected same verified receiver by DPAD, actual scoped transfer and exact receipt, queue cleared")
        val scoped=requireNotNull(m.peerSession.client)
        val forbidden=runCatching{scoped.api("/files")}.exceptionOrNull()
        assertNotNull(forbidden)
        LegacyQA.marker("sent").writeText("done")
        rule.waitUntil(30_000){LegacyQA.marker("revoked").exists()}
        assertEquals(TransferPermissionProof.REVOKED,scoped.checkPermission(LegacyQA.ctx))
        assertTrue(runBlocking(Dispatchers.IO){runCatching{TransferClient(address,pin).pairTrusted(LegacyQA.ctx,Build.MODEL,automatic=true)}.exceptionOrNull() is TransferAuthorizationRequiredException})
        LegacyQA.marker("revoke-checked").writeText("done")
    }
}
