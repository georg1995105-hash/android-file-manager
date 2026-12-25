package io.personal.filemanager.ui.transfer

import java.net.URI
import java.nio.ByteBuffer
import java.util.Base64
import java.util.Locale

/** QR metadata is public transport location/identity only, never authorization. */
internal sealed interface TransferQrTarget {
    data class Browser(val address: String) : TransferQrTarget
    data class Native(
        val browserAddress: String,
        val appAddress: String,
        val fingerprint: String,
        val deviceName: String,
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

internal fun transferQrPayload(browserAddress: String?, appAddresses: List<String>, fingerprint: String, deviceName: String): String? {
    val browser = browserAddress ?: return null
    val endpoint = localEndpoint(browser, "http") ?: return browser
    val app = appAddresses.mapNotNull { localEndpoint(it, "https") }.firstOrNull { it.host == endpoint.host } ?: return browser
    val pin = normalizeTransferPin(fingerprint) ?: return browser
    if (!validName(deviceName)) return browser
    val label = Base64.getUrlEncoder().withoutPadding().encodeToString(deviceName.toByteArray(Charsets.UTF_8))
    // Host is already in the browser origin. Fragment is not sent over HTTP;
    // legacy browser clients ignore it, current web UI removes it on startup.
    return browser + "#pfm1=" + app.port + "." + pin.replace(":", "") + "." + label
}

internal fun parseTransferQr(raw: String): TransferQrTarget? {
    val text = raw.trim()
    if (text.isEmpty() || text.length > 1024) return null
    val browser = localEndpoint(text, "http", allowFragment = true) ?: return null
    val fragment = browser.rawFragment ?: return TransferQrTarget.Browser(text)
    if (!fragment.startsWith("pfm1=")) return null
    val fields = fragment.removePrefix("pfm1=").split(".")
    if (fields.size != 3 || !fields[1].matches(Regex("[0-9a-fA-F]{64}")) ||
        !fields[2].matches(Regex("[A-Za-z0-9_-]{1,400}"))) return null
    val port = fields[0].toIntOrNull()?.takeIf { it in 1..65535 && it.toString() == fields[0] } ?: return null
    val pin = normalizeTransferPin(fields[1]) ?: return null
    val name = runCatching {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Base64.getUrlDecoder().decode(fields[2]))).toString()
    }.getOrNull()
        ?.takeIf(::validName) ?: return null
    val app = "https://" + browser.host + ":" + port
    if (localEndpoint(app, "https")?.host != browser.host) return null
    return TransferQrTarget.Native(text.substringBefore('#'), app, pin, name)
}
