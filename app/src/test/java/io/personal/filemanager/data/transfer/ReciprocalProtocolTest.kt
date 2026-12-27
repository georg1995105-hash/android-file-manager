package io.personal.filemanager.data.transfer

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64
import java.util.concurrent.TimeUnit

class ReciprocalProtocolTest {
    private data class Fixture(val privateKey: PrivateKey, val der: ByteArray) {
        val pin = MessageDigest.getInstance("SHA-256").digest(der).joinToString(":") { "%02X".format(it) }
        fun sign(value: ReciprocalBinding, role: String): ReciprocalSignature {
            val signed = Signature.getInstance("SHA256withRSA").apply {
                initSign(privateKey)
                update(value.transcript(role))
            }.sign()
            return ReciprocalSignature(Base64.getEncoder().encodeToString(der), Base64.getEncoder().encodeToString(signed))
        }
    }

    companion object {
        // Fresh, throwaway test-only RSA certificates; never Android or production keys.
        private fun fixture(name: String): Fixture {
            val directory = Files.createTempDirectory("reciprocal-test").toFile()
            try {
                val path = File(directory, "fixture.p12")
                val password = "test-fixture-only"
                val tool = File(System.getProperty("java.home"), "bin/keytool")
                val process = ProcessBuilder(
                    tool.absolutePath, "-genkeypair", "-alias", "fixture", "-keyalg", "RSA",
                    "-keysize", "2048", "-sigalg", "SHA256withRSA", "-dname", "CN=$name",
                    "-validity", "3650", "-storetype", "PKCS12", "-keystore", path.absolutePath,
                    "-storepass", password, "-keypass", password, "-noprompt",
                ).redirectErrorStream(true).start()
                if (!process.waitFor(30, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    fail("test certificate generation timed out")
                }
                check(process.exitValue() == 0) { process.inputStream.bufferedReader().readText() }
                val store = KeyStore.getInstance("PKCS12")
                path.inputStream().use { store.load(it, password.toCharArray()) }
                return Fixture(store.getKey("fixture", password.toCharArray()) as PrivateKey, store.getCertificate("fixture").encoded)
            } finally {
                directory.deleteRecursively()
            }
        }
        private val sender by lazy { fixture("sender test") }
        private val receiver by lazy { fixture("receiver test") }
        private val outsider by lazy { fixture("unrelated test") }
    }

    private fun binding() = ReciprocalBinding(sender.pin, receiver.pin, "01".repeat(32), 123456L,
        "ab".repeat(32), "cd".repeat(32), "https://192.168.1.12:43481")

    @Test fun rolesAndExactPeerCertificatesBindTheGrant() {
        val b = binding()
        val claim = sender.sign(b, "claim")
        val ack = receiver.sign(b, "ack-bound")
        val existing = receiver.sign(b, "ack-existing")
        assertTrue(ReciprocalProtocol.verify(b, "claim", claim, sender.pin))
        assertTrue(ReciprocalProtocol.verify(b, "ack-bound", ack, receiver.pin))
        assertTrue(ReciprocalProtocol.verify(b, "ack-existing", existing, receiver.pin))
        assertFalse(ReciprocalProtocol.verify(b, "claim", outsider.sign(b, "claim"), sender.pin))
        assertFalse(ReciprocalProtocol.verify(b, "claim", receiver.sign(b, "claim"), receiver.pin))
        assertFalse(ReciprocalProtocol.verify(b, "ack-bound", claim, sender.pin))
        assertFalse(ReciprocalProtocol.verify(b, "ack-existing", ack, receiver.pin))
        assertFalse(ReciprocalProtocol.verify(b, "ack-bound", existing, receiver.pin))
        assertFalse(ReciprocalProtocol.verify(b, "unknown", claim, sender.pin))
    }

    @Test fun signedTranscriptRejectsEveryFieldTamperAndDifferentChallengeReplay() {
        val b = binding()
        val proof = sender.sign(b, "claim")
        val variants = listOf(
            b.copy(senderPin = outsider.pin),
            b.copy(receiverPin = outsider.pin),
            b.copy(challenge = "02".repeat(32)),
            b.copy(expiresAt = b.expiresAt + 1),
            b.copy(senderIdentity = "de".repeat(32)),
            b.copy(reverseKeyHash = "df".repeat(32)),
            b.copy(endpoint = "https://192.168.1.12:43482"),
            b.copy(endpoint = null),
        )
        variants.forEach { changed ->
            assertFalse(b.transcript("claim").contentEquals(changed.transcript("claim")))
            assertFalse(ReciprocalProtocol.verify(changed, "claim", proof, sender.pin))
        }
        assertFalse(b.transcript("claim").contentEquals(b.transcript("ack-bound")))
        assertTrue(ReciprocalProtocol.verify(b, "claim", proof, sender.pin))
        // Re-use against the exact same challenge is handled by Access's one-use state.
    }

    @Test fun reverseKeyDerivationIsDeterministicAndDirectional() {
        val primary = "12".repeat(32)
        val first = ReciprocalProtocol.deriveReverseKey(primary, sender.pin, receiver.pin)
        assertTrue(first.matches(Regex("[0-9a-f]{64}")))
        assertNotEquals(primary, first)
        assertEquals(first, ReciprocalProtocol.deriveReverseKey(primary, sender.pin, receiver.pin))
        assertNotEquals(first, ReciprocalProtocol.deriveReverseKey(primary, receiver.pin, sender.pin))
        assertNotEquals(first, ReciprocalProtocol.deriveReverseKey("34".repeat(32), sender.pin, receiver.pin))
        assertNotEquals(first, ReciprocalProtocol.deriveReverseKey(primary, sender.pin, outsider.pin))
    }

    @Test fun canonicalBindingAndProofRejectMalformedInputs() {
        val b = binding()
        val proof = sender.sign(b, "claim")
        val endpoints = listOf("https://8.8.8.8:1234", "https://192.168.1:12", "https://192.168.01.12:80",
            "https://192.168.1.12:0", "https://192.168.1.12:080", "https://192.168.1.12:65536",
            "https://192.168.1.12:80/", "https://192.168.1.12:80?x=1", "https://localhost:80",
            "https://[::1]:80", "http://192.168.1.12:80", "https://192.168.256.12:80", "https://user@192.168.1.12:80")
        endpoints.forEach { endpoint -> assertTrue(endpoint, runCatching { b.copy(endpoint = endpoint) }.isFailure) }
        assertTrue(runCatching { b.copy(senderPin = b.senderPin.lowercase()) }.isFailure)
        assertTrue(runCatching { b.copy(senderPin = b.receiverPin) }.isFailure)
        assertTrue(runCatching { b.copy(challenge = "x".repeat(64)) }.isFailure)
        assertTrue(runCatching { b.copy(expiresAt = 0L) }.isFailure)
        assertTrue(runCatching { b.transcript("other") }.isFailure)
        assertFalse(ReciprocalProtocol.verify(b, "claim", proof.copy(signature = "AAAA"), sender.pin))
        assertFalse(ReciprocalProtocol.verify(b, "claim", proof.copy(certificate = proof.certificate + "\n"), sender.pin))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ReciprocalWireTest {
    @Test fun jsonRoundTripRejectsMalformedTypesAndOversizeProofs() {
        val b = ReciprocalBinding("AA:".repeat(31) + "AA", "BB:".repeat(31) + "BB", "01".repeat(32),
            123456L, "ab".repeat(32), "cd".repeat(32), "https://192.168.1.12:43481")
        assertEquals(b, ReciprocalBinding.parse(JSONObject(b.toJson().toString())))
        val absent = b.copy(endpoint = null)
        assertEquals(absent, ReciprocalBinding.parse(JSONObject(absent.toJson().toString())))
        val proof = ReciprocalSignature("AAAA", "AAAA")
        assertEquals(proof, ReciprocalSignature.parse(JSONObject(proof.toJson().toString())))
        assertTrue(runCatching { ReciprocalBinding.parse(b.toJson().put("expiresAt", "123456")) }.isFailure)
        assertTrue(runCatching { ReciprocalBinding.parse(b.toJson().put("expiresAt", 123456.5)) }.isFailure)
        assertTrue(runCatching { ReciprocalBinding.parse(b.toJson().put("endpoint", 123)) }.isFailure)
        assertTrue(runCatching { ReciprocalSignature.parse(proof.toJson().put("certificate", "A".repeat(12000))) }.isFailure)
        assertTrue(runCatching { ReciprocalSignature.parse(proof.toJson().put("signature", "AAAA\n")) }.isFailure)
    }
}
