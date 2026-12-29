package io.personal.filemanager.ui.transfer

import org.junit.Assert.*
import org.junit.Test

class TransferQrContractTest {
    private val pin = (0..31).joinToString(":") { "%02X".format(it) }
    private val differentPin = (32..63).joinToString(":") { "%02X".format(it) }
    private val browser = "http://192.168.10.20:40111"
    private val app = "https://192.168.10.20:40112"

    @Test fun legacyBrowserAndVersionedNativeShareTheSameBrowserOrigin() {
        assertEquals(TransferQrTarget.Browser(browser), parseTransferQr(browser))
        val encoded = transferQrPayload(browser, listOf(app), pin, "DBY-W09")!!
        assertEquals(browser, encoded.substringBefore('#'))
        assertTrue(encoded.startsWith(browser + "#pfm1="))
        assertEquals(TransferQrTarget.Native(browser, app, pin, "DBY-W09"), parseTransferQr(encoded))
        assertEquals(browser, transferQrPayload(browser, listOf("https://192.168.10.21:40112"), pin, "DBY-W09"))
    }

    @Test fun pairingQrKeepsTheOneTimeCodeInTheFragment() {
        val code = "ab".repeat(32)
        val payload = transferQrPayload(browser, listOf(app), pin, "Телевизор", code)!!
        assertEquals(browser, payload.substringBefore('#'))
        assertTrue(payload.startsWith(browser + "#pfm2="))
        assertEquals(TransferQrTarget.Native(browser, app, pin, "Телевизор", code), parseTransferQr(payload))
        assertNull(parseTransferQr(payload.substringBeforeLast('.')))
        assertNull(parseTransferQr(payload.dropLast(1)))
        assertNull(parseTransferQr(payload + ".extra"))
        assertNull(parseTransferQr(payload.dropLast(1) + "!"))
    }

    @Test fun rejectUnrelatedEndpointsAndMalformedNativeClaims() {
        listOf("https://192.168.10.20:40111", "http://8.8.8.8:40111", "http://localhost:40111",
            "http://user:pass@192.168.10.20:40111", "http://192.168.10.20:40111?x=y",
            "http://192.168.10.20:40111/file", "http://192.168.10.20:0",
            "http://192.168.010.20:40111", browser + "#unknown=1", browser + "#pfm1=0.invalid.bad",
            browser + "#pfm1=40112." + pin.replace(":", "") + ".bad!").forEach { assertNull(it, parseTransferQr(it)) }
        val invalidPort = transferQrPayload(browser, listOf("https://192.168.10.20:99999"), pin, "DBY-W09")
        assertEquals(browser, invalidPort)
    }

    @Test fun currentCertificateNotDeviceNameDeterminesKnownIdentity() {
        assertTrue(matchesTransferPin(pin, pin.lowercase()))
        assertFalse(matchesTransferPin(pin, differentPin))
        assertFalse(matchesTransferPin(pin, "invalid"))
        assertEquals(pin, verifiedKnownFingerprint(pin, listOf(pin)))
        assertNull(verifiedKnownFingerprint(differentPin, listOf(pin)))
        assertNull(verifiedKnownFingerprint(null, listOf(pin)))
    }

    @Test fun cameraQrPixelsDecodeTheExactTrustedLinkAndLegacyBrowserLink() {
        val native = transferQrPayload(browser, listOf(app), pin, "DBY-W09")!!
        val pairingCode = "aa".repeat(32)
        val pairing = transferQrPayload(browser, listOf(app), pin, "DBY-W09", pairingCode)!!
        val cases = listOf(
            pairing to TransferQrTarget.Native(browser, app, pin, "DBY-W09", pairingCode),
            native to TransferQrTarget.Native(browser, app, pin, "DBY-W09"),
            browser to TransferQrTarget.Browser(browser),
            (browser + "#unknown=1") to null,
        )
        for ((payload, expected) in cases) {
            val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
                payload, com.google.zxing.BarcodeFormat.QR_CODE, 320, 320,
            )
            val pixels = IntArray(matrix.width * matrix.height) { i ->
                if (matrix[i % matrix.width, i / matrix.width]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
            val source = com.google.zxing.RGBLuminanceSource(matrix.width, matrix.height, pixels)
            val bitmap = com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(source))
            val result = com.google.zxing.MultiFormatReader().decode(bitmap,
                mapOf(com.google.zxing.DecodeHintType.POSSIBLE_FORMATS to listOf(com.google.zxing.BarcodeFormat.QR_CODE)))
            assertEquals(com.google.zxing.BarcodeFormat.QR_CODE, result.barcodeFormat)
            assertEquals(payload, result.text)
            assertEquals(expected, parseTransferQr(result.text))
        }
    }

}
