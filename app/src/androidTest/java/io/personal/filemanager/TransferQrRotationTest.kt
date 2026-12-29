package io.personal.filemanager

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.TransferAccess
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TransferQrRotationTest {
    private class Isolated(base: Context) : ContextWrapper(base) {
        private val prefix = "qa-qr-rotation-" + UUID.randomUUID()
        private val touched = linkedSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val key = "$prefix-$name"
            touched += key
            return super.getSharedPreferences(key, mode)
        }
        fun dispose() { touched.forEach { super.deleteSharedPreferences(it) } }
    }
    private fun identity() = (UUID.randomUUID().toString() + UUID.randomUUID().toString()).replace("-", "")
    private fun withStore(block: (TransferAccess) -> Unit) {
        val ctx = Isolated(InstrumentationRegistry.getInstrumentation().targetContext)
        try { block(TransferAccess(ctx)) } finally { ctx.dispose() }
    }
    private fun current(store: TransferAccess) = requireNotNull(store.displayedPairingCode.value)
    private fun scan(store: TransferAccess, code: String, actor: String) {
        val req = JSONObject().put("name", "Тестовое устройство").put("deviceKey", actor).put("pairingCode", code)
        store.begin(req, true) { _, _ -> throw AssertionError("Native QR must not open a manual grant") }
        assertTrue(store.authorizes(actor))
    }
    private fun requireRejected(store: TransferAccess, code: String) {
        val actor = identity()
        val failure = runCatching { scan(store, code, actor) }.exceptionOrNull()
        assertTrue("Expired or spent code must fail closed", failure is IllegalArgumentException)
        assertFalse(store.authorizes(actor))
    }

    @Test fun previousFrameWorksOnceAndARegisteredScanAlsoConsumesDisplayedGeneration() = withStore { access ->
        val actor = identity()
        access.showPairingQr()
        val firstFrame = current(access)
        access.rotatePairingQr()
        val secondFrame = current(access)
        assertNotEquals(firstFrame, secondFrame)
        scan(access, firstFrame, actor)
        requireRejected(access, firstFrame)
        requireRejected(access, secondFrame)
        val third = current(access)
        scan(access, third, actor)
        requireRejected(access, third)
        assertNotEquals(third, current(access))
    }

    @Test fun overlapExpiresAndHidingReceiverInvalidatesBothImages() = withStore { access ->
        access.showPairingQr()
        val old = current(access)
        access.rotatePairingQr()
        SystemClock.sleep(4_100)
        requireRejected(access, old)
        val live = current(access)
        access.rotatePairingQr()
        val next = current(access)
        access.hidePairingQr()
        assertNull(access.displayedPairingCode.value)
        requireRejected(access, live)
        requireRejected(access, next)
    }
}
