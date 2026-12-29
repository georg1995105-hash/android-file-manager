package io.personal.filemanager.data.transfer

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class TransferQrPairingTest {
    private val context = RuntimeEnvironment.getApplication()
    private val access = TransferAccess(context)
    private fun request(key: String, qr: String? = null) =
        JSONObject().put("name", "Phone").put("deviceKey", key).also {
            if (qr != null) it.put("pairingCode", qr)
        }

    @Test fun codeAuthorizesOneNewIdentityAndTheIdentitySurvivesReopening() {
        access.showPairingQr()
        val qr = requireNotNull(access.displayedPairingCode.value)
        val key = randomKey()
        val id = access.begin(request(key, qr), tls = true) { _, _ -> fail("QR must not require approval") }
        val first = access.poll(id, tls = true)
        assertTrue(first.getBoolean("trusted"))
        assertTrue(first.has("reciprocalChallenge"))
        assertFalse(first.isNull("token"))
        assertNotEquals(qr, access.displayedPairingCode.value)
        assertThrows(IllegalArgumentException::class.java) {
            access.begin(request(randomKey(), qr), tls = true) { _, _ -> fail("Reused QR opened approval") }
        }

        val reopened = TransferAccess(context)
        val reconnect = reopened.begin(request(key), tls = true, trustedOnly = true) { _, _ ->
            fail("Saved device must not require approval")
        }
        assertFalse(reopened.poll(reconnect, tls = true).isNull("token"))
    }

    @Test fun closedExpiredBrowserAndAutomaticRequestsCannotAuthorizeWithTheCode() {
        access.showPairingQr()
        val qr = requireNotNull(access.displayedPairingCode.value)
        val key = randomKey()
        assertThrows(IllegalArgumentException::class.java) {
            access.begin(request(key, qr), tls = false) { _, _ -> fail("HTTP redeemed native QR") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            access.begin(request(key, qr), tls = true, trustedOnly = true) { _, _ -> fail("Automatic listener accepted QR") }
        }
        assertFalse(access.authorizes(key))
        ShadowSystemClock.advanceBy(Duration.ofMillis(PAIRING_QR_LIFETIME_MS))
        assertThrows(IllegalArgumentException::class.java) {
            access.begin(request(key, qr), tls = true) { _, _ -> fail("Expired QR opened approval") }
        }
        access.showPairingQr()
        val visible = requireNotNull(access.displayedPairingCode.value)
        access.hidePairingQr()
        assertThrows(IllegalArgumentException::class.java) {
            access.begin(request(key, visible), tls = true) { _, _ -> fail("Hidden QR opened approval") }
        }
        val manual = access.begin(request(key), tls = true) { _, _ -> }
        assertTrue(access.pending(manual))
        assertFalse(access.authorizes(key))
    }
}
