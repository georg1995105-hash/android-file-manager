package io.personal.filemanager.data.transfer

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.security.auth.x500.X500Principal

/** A transport identity, unrelated to APK signing. Private key never leaves Android Keystore. */
internal object TransferTls {
    private const val alias = "local-transfer-tls-v2"

    // A listener start, incoming claim and outgoing signature may race on
    // different workers. Never replace an already-created transport identity.
    @Synchronized
    private fun identityStore(): KeyStore {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        // v2: TLS signs raw digests (NONEwithRSA / RSA NoPadding for PSS), which v1 did not authorize.
        if (store.containsAlias("local-transfer-tls-v1")) store.deleteEntry("local-transfer-tls-v1")
        if (!store.containsAlias(alias)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE, KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
                    .setCertificateSubject(X500Principal("CN=Local File Transfer"))
                    .setCertificateSerialNumber(BigInteger.ONE)
                    .setCertificateNotBefore(Date(0))
                    .setCertificateNotAfter(Date(4102444800000L)).build())
                generateKeyPair()
            }
        }
        return store
    }

    private fun pin(store: KeyStore): String =
        MessageDigest.getInstance("SHA-256").digest(store.getCertificate(alias).encoded)
            .joinToString(":") { "%02X".format(it) }

    fun identityPin(): String = pin(identityStore())

    fun signReciprocal(binding: ReciprocalBinding, role: String): ReciprocalSignature {
        val store = identityStore()
        val own = pin(store)
        val expected = when (role) {
            "claim" -> binding.senderPin
            "ack-bound", "ack-existing" -> binding.receiverPin
            else -> throw IllegalArgumentException("Invalid reciprocal role")
        }
        check(own == expected) { "Incorrect reciprocal signer" }
        val privateKey = store.getKey(alias, null) as PrivateKey
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(privateKey)
            update(binding.transcript(role))
        }.sign()
        return ReciprocalSignature(
            Base64.getEncoder().encodeToString(store.getCertificate(alias).encoded),
            Base64.getEncoder().encodeToString(signature),
        )
    }

    fun context(): Pair<SSLContext, String> {
        val store = identityStore()
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, null) }
        val ssl = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        return ssl to pin(store)
    }
}
