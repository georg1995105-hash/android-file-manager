package io.personal.filemanager

import android.content.Context
import android.os.Build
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

@RunWith(AndroidJUnit4::class)
class TransferReconnectV72UiTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()

    @Test fun rememberedReceiverOnlineAndSelectableFromRealTransferScreen() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val fixture=TransferManager(ctx.createDeviceProtectedStorageContext())
        val prefs=ctx.getSharedPreferences("transfer-trusted-certificates",Context.MODE_PRIVATE)
        val ep=ctx.getSharedPreferences("transfer-peer-endpoints",Context.MODE_PRIVATE)
        val label="QA reconnect receiver"
        var pin=""
        var previousEndpoint:String?=null
        try {
            // Independent TLS listener and receiver preferences, within one disposable AVD.
            runBlocking(Dispatchers.IO){
                fixture.start()
                withTimeout(12_000){while(fixture.state.value.addresses.isEmpty())delay(20)}
                val address=fixture.state.value.addresses.first()
                pin=fixture.state.value.fingerprint;previousEndpoint=ep.getString(pin,null)
                val peer=TransferClient(address,pin)
                val auth=async{peer.pairTrusted(ctx,Build.MODEL)}
                withTimeout(12_000){
                    while(!auth.isCompleted && fixture.state.value.approvals.isEmpty())delay(20)
                    fixture.state.value.approvals.firstOrNull()?.let { fixture.approve(it.id,true) }
                    auth.await()
                }
                check(peer.trusted)
                // The same two existing values left by real completed pairing in TransferPeerPanel.
                prefs.edit().putString(label,pin).commit();ep.edit().putString(pin,address).commit()
                fixture.stop()
            }
            rule.waitUntil(20_000){rule.onAllNodesWithTag("hub-tab-TRANSFER").fetchSemanticsNodes().isNotEmpty()}
            val begin=SystemClock.elapsedRealtime()
            fixture.foregroundOpened()
            rule.onNodeWithTag("hub-tab-TRANSFER").performClick()
            val row=hasText(label) and hasClickAction()
            rule.waitUntil(12_000){rule.onAllNodes(row and hasText("В сети",substring=true)).fetchSemanticsNodes().isNotEmpty()}
            val online=SystemClock.elapsedRealtime()-begin
            rule.onNode(row).performScrollTo().performClick()
            rule.waitUntil(12_000){runCatching {rule.onNode(row).assertIsSelected()}.isSuccess}
            val selected=SystemClock.elapsedRealtime()-begin
            assertTrue(fixture.state.value.approvals.isEmpty())
            InstrumentationRegistry.getInstrumentation().sendStatus(2,android.os.Bundle().apply{putString("metrics","ui_online_ms=$online ui_selected_ms=$selected")})
        } finally {
            fixture.stop();prefs.edit().remove(label).commit()
            if(pin.isNotBlank()) { val e=ep.edit();if(previousEndpoint==null)e.remove(pin) else e.putString(pin,previousEndpoint);e.commit() }
        }
    }
}