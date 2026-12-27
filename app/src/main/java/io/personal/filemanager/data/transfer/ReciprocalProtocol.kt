package io.personal.filemanager.data.transfer

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val RECIPROCAL_DOMAIN = "phantom-local-transfer/reciprocal/v1"
private val canonicalPin = Regex("(?:[0-9A-F]{2}:){31}[0-9A-F]{2}")
private val hex64 = Regex("[0-9a-f]{64}")
private val endpointPattern = Regex("https://(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2}):([1-9][0-9]{0,4})")
private val roles = setOf("claim", "ack-bound", "ack-existing")

/** Unambiguous, versioned, ASCII fields with explicit UTF-8 byte lengths. */
private fun transcriptBytes(vararg fields: String): ByteArray = ByteArrayOutputStream().let { bytes ->
    DataOutputStream(bytes).use { output ->
        fields.forEach { field ->
            val utf8 = field.toByteArray(Charsets.UTF_8)
            output.writeInt(utf8.size)
            output.write(utf8)
        }
    }
    bytes.toByteArray()
}

private fun validEndpoint(endpoint: String): Boolean {
    val match = endpointPattern.matchEntire(endpoint) ?: return false
    val numbers = match.groupValues.drop(1).map { it.toInt() }
    val (a, b, _, _, port) = numbers
    if (numbers.take(4).any { it !in 0..255 } || port !in 1..65535) return false
    // Same local address classes as TransferClient, strictly canonical IPv4;
    // no DNS lookup, alternate IPv4 spellings, URI decorations or IPv6.
    return a == 10 || a == 127 || (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) || (a == 169 && b == 254)
}
private fun JSONObject.strictString(name: String): String =
    get(name) as? String ?: throw IllegalArgumentException("Invalid reciprocal field")

/** Expiry is opaque in this signed value. The issuing receiver validates its
 * own monotonic deadline and single-use challenge separately. */
internal data class ReciprocalBinding(
    val senderPin: String,
    val receiverPin: String,
    val challenge: String,
    val expiresAt: Long,
    val senderIdentity: String,
    val reverseKeyHash: String,
    val endpoint: String?,
) {
    init {
        require(canonicalPin.matches(senderPin) && canonicalPin.matches(receiverPin) && senderPin != receiverPin)
        require(hex64.matches(challenge) && hex64.matches(senderIdentity) && hex64.matches(reverseKeyHash))
        require(expiresAt > 0)
        require(endpoint == null || validEndpoint(endpoint))
    }

    fun transcript(role: String): ByteArray {
        require(role in roles)
        return transcriptBytes(
            RECIPROCAL_DOMAIN, role, "receive-only", senderPin, receiverPin,
            challenge, expiresAt.toString(), senderIdentity, reverseKeyHash,
            if (endpoint == null) "endpoint-absent" else "endpoint-present",
            endpoint.orEmpty(),
        )
    }

    fun toJson(): JSONObject = JSONObject()
        .put("senderPin", senderPin).put("receiverPin", receiverPin)
        .put("challenge", challenge).put("expiresAt", expiresAt)
        .put("senderIdentity", senderIdentity).put("reverseKeyHash", reverseKeyHash)
        .put("endpoint", endpoint ?: JSONObject.NULL)

    companion object {
        fun parse(json: JSONObject): ReciprocalBinding {
            val expiry = when (val value = json.get("expiresAt")) {
                is Long -> value
                is Int -> value.toLong()
                else -> throw IllegalArgumentException("Invalid reciprocal expiry")
            }
            val address = json.get("endpoint")
            return ReciprocalBinding(
                json.strictString("senderPin"), json.strictString("receiverPin"),
                json.strictString("challenge"), expiry,
                json.strictString("senderIdentity"), json.strictString("reverseKeyHash"),
                if (address === JSONObject.NULL) null
                else address as? String ?: throw IllegalArgumentException("Invalid reciprocal endpoint"),
            )
        }
    }
}

private fun boundedBase64(value: String, maxBytes: Int): ByteArray {
    require(value.length in 4..((maxBytes + 2) / 3 * 4))
    val decoded = Base64.getDecoder().decode(value)
    require(decoded.isNotEmpty() && decoded.size <= maxBytes)
    require(Base64.getEncoder().encodeToString(decoded) == value)
    return decoded
}

internal data class ReciprocalSignature(val certificate: String, val signature: String) {
    fun toJson(): JSONObject = JSONObject().put("certificate", certificate).put("signature", signature)

    companion object {
        fun parse(json: JSONObject): ReciprocalSignature {
            val proof = ReciprocalSignature(json.strictString("certificate"), json.strictString("signature"))
            boundedBase64(proof.certificate, 8192)
            boundedBase64(proof.signature, 512)
            return proof
        }
    }
}

internal object ReciprocalProtocol {
    fun deriveReverseKey(primaryKey: String, senderPin: String, receiverPin: String): String {
        require(hex64.matches(primaryKey))
        require(canonicalPin.matches(senderPin) && canonicalPin.matches(receiverPin) && senderPin != receiverPin)
        val key = ByteArray(32) { index -> primaryKey.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            mac.doFinal(transcriptBytes(RECIPROCAL_DOMAIN, "derive-reverse-key", senderPin, receiverPin))
                .joinToString("") { "%02x".format(it) }
        } finally {
            key.fill(0)
        }
    }

    fun verify(binding: ReciprocalBinding, role: String, proof: ReciprocalSignature, expectedPin: String): Boolean {
        return try {
            val boundPin = when (role) {
                "claim" -> binding.senderPin
                "ack-bound", "ack-existing" -> binding.receiverPin
                else -> return false
            }
            if (!canonicalPin.matches(expectedPin) || expectedPin != boundPin) return false
            val der = boundedBase64(proof.certificate, 8192)
            val signature = boundedBase64(proof.signature, 512)
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(der)
                .joinToString(":") { "%02X".format(it) }
            if (fingerprint != expectedPin) return false
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
            // Refuse trailing DER data/noncanonical encoding as well as a mismatched pin.
            if (!certificate.encoded.contentEquals(der)) return false
            certificate.checkValidity()
            val publicKey = certificate.publicKey as? RSAPublicKey ?: return false
            val bits = publicKey.modulus.bitLength()
            if (bits !in 2048..4096 || signature.size != (bits + 7) / 8) return false
            Signature.getInstance("SHA256withRSA").apply {
                initVerify(publicKey)
                update(binding.transcript(role))
            }.verify(signature)
        } catch (_: Exception) {
            false
        }
    }
}
