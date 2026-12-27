package io.personal.filemanager

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64
import java.util.Date
import java.util.UUID
import javax.security.auth.x500.X500Principal

@RunWith(AndroidJUnit4::class)
class TransferReciprocalV77Test {
    // Separate real preference/receipt stores for both logical devices.
    // Tests must never forget an installed user's actual pairings.
    private class FixtureContext(base: Context, private val prefix: String) : ContextWrapper(base) {
        private val location = File(base.cacheDir, prefix).apply { mkdirs() }
        private val preferences = mutableSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = synchronized(preferences) {
            val actual = "$prefix-$name"
            preferences.add(actual)
            super.getSharedPreferences(actual, mode)
        }
        override fun getFilesDir(): File = File(location, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(location, "cache").apply { mkdirs() }
        override fun getNoBackupFilesDir(): File = File(location, "no-backup").apply { mkdirs() }
        fun cleanup() {
            synchronized(preferences) { preferences.forEach { super.deleteSharedPreferences(it) } }
            location.deleteRecursively()
        }
    }

    private data class TestIdentity(val alias: String, val privateKey: PrivateKey, val certificate: ByteArray) {
        val pin = MessageDigest.getInstance("SHA-256").digest(certificate).joinToString(":") { "%02X".format(it) }
        fun sign(binding: ReciprocalBinding): ReciprocalSignature {
            val signed = Signature.getInstance("SHA256withRSA").apply {
                initSign(privateKey)
                update(binding.transcript("claim"))
            }.sign()
            return ReciprocalSignature(Base64.getEncoder().encodeToString(certificate), Base64.getEncoder().encodeToString(signed))
        }
        fun cleanup() {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    private fun independentIdentity(): TestIdentity {
        val alias = "qa-reciprocal-" + UUID.randomUUID().toString()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setCertificateSubject(X500Principal("CN=QA Independent Peer"))
                .setCertificateNotBefore(Date(0))
                .setCertificateNotAfter(Date(4102444800000L))
                .build())
            generateKeyPair()
        }
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return TestIdentity(alias, store.getKey(alias, null) as PrivateKey, store.getCertificate(alias).encoded)
    }

    private suspend fun listener(manager: TransferManager): TransferClient {
        manager.start()
        withTimeout(20_000) {
            while (!manager.state.value.running || manager.state.value.addresses.isEmpty()) delay(50)
        }
        val state = manager.state.value
        return TransferClient(state.addresses.first(), state.fingerprint)
    }

    private fun pair(client: TransferClient, target: TransferManager, key: String, automatic: Boolean): JSONObject {
        client.token = ""
        val id = client.api("/pair", "POST", JSONObject().put("name", "QA reciprocal peer")
            .put("deviceKey", key).put("automatic", automatic)).getString("id")
        if (!automatic) {
            assertTrue(target.state.value.approvals.any { it.id == id })
            target.approve(id, true)
        } else {
            assertTrue(target.state.value.approvals.isEmpty())
        }
        val result = client.api("/pair/$id")
        assertTrue(result.getBoolean("trusted"))
        client.token = result.getString("token")
        assertTrue(client.token.isNotBlank())
        return result
    }

    private fun expire(client: TransferClient, manager: TransferManager) {
        // Advance only this disposable session's deadline. No sleeps, global
        // clock mutations or production timeout hooks.
        manager.access.session(client.token, true).expires = 0L
    }

    private fun assertExpired(call: () -> Unit) {
        val failure = runCatching(call).exceptionOrNull()
        assertTrue("expected typed session expiry, got ${failure?.javaClass?.simpleName}", failure is TransferSessionExpiredException)
    }

    private fun payloadHash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

    @Test fun signedMutualGrantPartialResumeReceiptAndRevocation() = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "qa77-" + UUID.randomUUID().toString().take(12)
        val senderContext = FixtureContext(context, "$prefix-a")
        val receiverContext = FixtureContext(context, "$prefix-b")
        val receiver = TransferManager(receiverContext)
        val reverseReceiver = TransferManager(senderContext)
        val independent = independentIdentity()
        val name = "$prefix-data.bin"
        val bytes = ByteArray(192 * 1024 + 17) { (it % 239).toByte() }
        val hash = payloadHash(bytes)
        val copy = File(receiver.receivedDirectory, name)
        val primary = randomKey()
        try {
            val client = listener(receiver)
            val actualPin = receiver.state.value.fingerprint
            assertNotEquals(actualPin, independent.pin)
            assertEquals(actualPin, client.inspect(1500))
            val initial = pair(client, receiver, primary, automatic = false)
            assertFalse(initial.optBoolean("uploadOnly"))
            val reverse = ReciprocalProtocol.deriveReverseKey(primary, independent.pin, actualPin)
            val binding = ReciprocalBinding(
                independent.pin, actualPin, initial.getString("reciprocalChallenge"),
                initial.getLong("reciprocalExpiresAt"), primary.transferHash(), reverse.transferHash(), null,
            )
            val claim = JSONObject().put("binding", binding.toJson())
                .put("proof", independent.sign(binding).toJson()).put("reverseKey", reverse)
            val ack = client.api("/reciprocal", "POST", claim)
            assertEquals("bound", ack.getString("mode"))
            assertTrue(ReciprocalProtocol.verify(binding, "ack-bound",
                ReciprocalSignature.parse(ack.getJSONObject("proof")), actualPin))
            assertEquals(ack.toString(), client.api("/reciprocal", "POST", claim).toString())
            assertTrue(TransferMutualConsent.outboundKey(receiverContext, independent.pin) == reverse)
            assertNull(receiverContext.getSharedPreferences("transfer-outbound", Context.MODE_PRIVATE)
                .getString(independent.pin, null))

            // Logical sender fixture stores the scoped reverse grant only after
            // verifying the actual receiver's ACK; its separate RSA proof above
            // is genuine. The second local listener shares the app keystore,
            // so this is not a two-physical-device TLS/discovery test.
            senderContext.getSharedPreferences("transfer-outbound", Context.MODE_PRIVATE)
                .edit().putString(actualPin, primary).commit()
            TransferMutualConsent.allow(senderContext, actualPin)
            TransferMutualConsent.rememberInbound(senderContext, actualPin, "QA receiver", primary, reverse)
            val reverseClient = listener(reverseReceiver)
            val reverseResult = pair(reverseClient, reverseReceiver, reverse, automatic = true)
            assertTrue(reverseResult.getBoolean("uploadOnly"))
            assertFalse(reverseResult.has("reciprocalChallenge"))
            assertTrue(reverseClient.api("/space").getLong("free") > 0L)
            val denied = listOf("GET" to "/files", "POST" to "/ticket/" + "a".repeat(64),
                "POST" to "/remote/list", "POST" to "/reciprocal")
            denied.forEach { (method, path) ->
                assertTrue("forbidden reciprocal route $path", runCatching {
                    reverseClient.api(path, method, if (method == "POST") JSONObject() else null)
                }.isFailure)
            }
            assertTrue(reverseClient.api("/space").getLong("free") > 0L)
            val reverseName = "$prefix-reverse.bin"
            val reverseBytes = byteArrayOf(5, 17, 99)
            val reverseHash = payloadHash(reverseBytes)
            val reverseOffer = reverseClient.api("/offer", "POST", JSONObject().put("name", reverseName)
                .put("size", reverseBytes.size).put("sha256", reverseHash).put("resume", true)).getString("id")
            reverseClient.api("/upload/$reverseOffer", "PUT", bytes = reverseBytes,
                headers = mapOf("X-Offset" to "0", "X-SHA256" to reverseHash))
            reverseClient.api("/upload/$reverseOffer", "POST")
            val reverseCopy = File(reverseReceiver.receivedDirectory, reverseName)
            assertArrayEquals(reverseBytes, reverseCopy.readBytes())
            assertEquals(reverseHash, fileHashes(reverseCopy).first)
            reverseCopy.delete()
            reverseReceiver.forgetDevices()
            assertFalse(reverseClient.api("/trust", "POST", JSONObject().put("deviceKey", reverse)).getBoolean("authorized"))
            reverseReceiver.stop()

            val meta = JSONObject().put("name", name).put("size", bytes.size.toLong()).put("sha256", hash)
                .put("resume", true)
            expire(client, receiver)
            assertExpired { client.api("/offer", "POST", meta); Unit }
            assertFalse(copy.exists())
            pair(client, receiver, primary, automatic = true)
            assertTrue(receiver.state.value.approvals.isEmpty())
            // Old challenge cannot be replayed on the replacement session.
            assertTrue(runCatching { client.api("/reciprocal", "POST", claim) }.isFailure)

            val first = client.api("/offer", "POST", meta).getString("id")
            val split = 65536
            val left = bytes.copyOfRange(0, split)
            val right = bytes.copyOfRange(split, bytes.size)
            fun put(id: String, offset: Int, chunk: ByteArray): JSONObject =
                client.api("/upload/$id", "PUT", bytes = chunk,
                    headers = mapOf("X-Offset" to offset.toString(), "X-SHA256" to payloadHash(chunk)))
            assertEquals(split.toLong(), put(first, 0, left).getLong("offset"))
            expire(client, receiver)
            assertExpired { put(first, split, right); Unit }
            assertFalse(copy.exists())
            pair(client, receiver, primary, automatic = true)
            val resumed = client.api("/offer", "POST", meta).getString("id")
            assertEquals(split.toLong(), client.api("/upload/$resumed").getLong("offset"))
            assertEquals(bytes.size.toLong(), put(resumed, split, right).getLong("offset"))
            client.api("/upload/$resumed", "POST")
            assertTrue(client.api("/upload/$resumed").getBoolean("done"))
            assertArrayEquals(bytes, copy.readBytes())
            assertEquals(hash, fileHashes(copy).first)

            expire(client, receiver)
            assertExpired { client.api("/upload/$resumed"); Unit }
            pair(client, receiver, primary, automatic = true)
            val committed = client.api("/upload/$resumed")
            assertTrue(committed.getBoolean("done"))
            assertEquals(resumed, committed.getString("id"))
            assertEquals(bytes.size.toLong(), committed.getLong("size"))
            assertEquals(hash, committed.getString("sha256"))
            assertEquals(1, receiver.receivedDirectory.listFiles().orEmpty().count { it.name.startsWith(prefix) })
            assertEquals(1, receiver.history.entries.value.count { it.name == name && it.verified })
            receiver.forgetDevices()
            assertFalse(client.api("/trust", "POST", JSONObject().put("deviceKey", primary)).getBoolean("authorized"))
            assertTrue(runCatching { pair(client, receiver, primary, automatic = true) }.isFailure)
            assertArrayEquals(bytes, copy.readBytes())
        } finally {
            reverseReceiver.stop()
            receiver.stop()
            listOf(receiver.receivedDirectory, reverseReceiver.receivedDirectory).distinct().forEach { folder ->
                folder.listFiles().orEmpty().filter { it.name.startsWith(prefix) }.forEach { it.delete() }
            }
            independent.cleanup()
            senderContext.cleanup()
            receiverContext.cleanup()
        }
    }
}
