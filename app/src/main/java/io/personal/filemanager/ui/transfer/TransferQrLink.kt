package io.personal.filemanager.ui.transfer

import java.net.URI
import java.nio.ByteBuffer
import java.util.Base64
import java.util.Locale

/** Native pairing codes travel in the fragment and are redeemed over pinned TLS. */
internal sealed interface TransferQrTarget {
    data class Browser(val address: String) : TransferQrTarget
    data class Native(
        val browserAddress: String,
        val appAddress: String,
        val fingerprint: String,
        val deviceName: String,
        val pairingCode: String? = null,
    ) : TransferQrTarget
}

internal fun normalizeTransferPin(value: String?): String? {
    val raw = value ?: return null
    val compact = raw.replace(":", "").uppercase(Locale.ROOT)
    if (!compact.matches(Regex("[0-9A-F]{64}"))) return null
    // Accept only the actual compact or colon-separated fingerprint formats.
    if (raw.length != 64 && !raw.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){31}"))) return null
    return compact.chunked(2).joinToString(":")
}

internal fun matchesTransferPin(expected: String, actual: String): Boolean {
    val good = normalizeTransferPin(expected) ?: return false
    return good == normalizeTransferPin(actual)
}

internal fun verifiedKnownFingerprint(actual: String?, known: Collection<String>): String? {
    val normalized = normalizeTransferPin(actual) ?: return null
    return normalized.takeIf { pin -> known.any { matchesTransferPin(it, pin) } }
}

/** TransferManager advertises only literal RFC1918 IPv4 addresses for its browser QR. */
private fun localEndpoint(raw: String, scheme: String, allowFragment: Boolean = false): URI? {
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (uri.scheme != scheme || uri.port !in 1..65535 || uri.rawUserInfo != null ||
        uri.rawQuery != null || (!allowFragment && uri.rawFragment != null) ||
        (scheme == "https" && !uri.rawPath.isNullOrEmpty()) ||
        (scheme == "http" && uri.rawPath != "" && uri.rawPath != "/")) return null
    val host = uri.host ?: return null
    val parts = host.split(".")
    if (parts.size != 4) return null
    val octets = parts.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 && n.toString() == it } ?: return null }
    val local = octets[0] == 10 || octets[0] == 172 && octets[1] in 16..31 ||
        octets[0] == 192 && octets[1] == 168
    return uri.takeIf { local }
}

private fun validName(name: String): Boolean =
    name.isNotBlank() && name.length <= 100 && name.none { Character.isISOControl(it) }

private val pairingCodePattern = Regex("[a-f0-9]{64}")

internal fun transferQrPayload(
    browserAddress: String?, appAddresses: List<String>, fingerprint: String, deviceName: String,
    pairingCode: String? = null,
): String? {
    val browser = browserAddress ?: return null
    val endpoint = localEndpoint(browser, "http") ?: return browser
    val app = appAddresses.mapNotNull { localEndpoint(it, "https") }.firstOrNull { it.host == endpoint.host } ?: return browser
    val pin = normalizeTransferPin(fingerprint) ?: return browser
    if (!validName(deviceName)) return browser
    val label = Base64.getUrlEncoder().withoutPadding().encodeToString(deviceName.toByteArray(Charsets.UTF_8))
    val metadata = app.port.toString() + "." + pin.replace(":", "") + "." + label
    // The browser strips the fragment on startup and authenticates separately.
    return if (pairingCode == null) browser + "#pfm1=" + metadata
    else browser + "#pfm2=" + metadata + "." + pairingCode.also { require(pairingCodePattern.matches(it)) }
}

internal fun parseTransferQr(raw: String): TransferQrTarget? {
    val text = raw.trim()
    if (text.isEmpty() || text.length > 1024) return null
    val browser = localEndpoint(text, "http", allowFragment = true) ?: return null
    val fragment = browser.rawFragment ?: return TransferQrTarget.Browser(text)
    val fields = fragment.substringAfter('=').split(".")
    val pairingCode = when (fragment.substringBefore('=')) {
        "pfm1" -> if (fields.size == 3) null else return null
        "pfm2" -> fields.getOrNull(3)?.takeIf { fields.size == 4 && pairingCodePattern.matches(it) } ?: return null
        else -> return null
    }
    if (!fields[1].matches(Regex("[0-9a-fA-F]{64}")) ||
        !fields[2].matches(Regex("[A-Za-z0-9_-]{1,400}"))) return null
    val port = fields[0].toIntOrNull()?.takeIf { it in 1..65535 && it.toString() == fields[0] } ?: return null
    val pin = normalizeTransferPin(fields[1]) ?: return null
    val name = runCatching {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Base64.getUrlDecoder().decode(fields[2]))).toString()
    }.getOrNull()
        ?.takeIf(::validName) ?: return null
    val app = "https://" + browser.host + ":" + port
    if (localEndpoint(app, "https")?.host != browser.host) return null
    return TransferQrTarget.Native(text.substringBefore('#'), app, pin, name, pairingCode)
}
