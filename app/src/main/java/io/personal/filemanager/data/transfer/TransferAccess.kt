package io.personal.filemanager.data.transfer

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal const val PAIRING_QR_LIFETIME_MS = 120_000L

internal fun randomKey() = ByteArray(32).also { SecureRandom().nextBytes(it) }.hex()
internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
internal fun String.transferHash() = MessageDigest.getInstance("SHA-256").digest(toByteArray()).hex()
internal fun String.pairCode() = take(6).uppercase(java.util.Locale.ROOT)

/** Sessions are scoped to one listener. Only a pinned TLS client can remember a pairing.
 * Never expose the bearer token in Compose state or persist it across service restarts. */
internal class TransferAccess(private val context: Context) {
    private val known = context.getSharedPreferences("transfer-inbound", Context.MODE_PRIVATE)
    fun hasKnown() = known.all.isNotEmpty() || TransferMutualConsent.hasInbound(context)
    @Synchronized fun authorizes(deviceKey: String): Boolean {
        if (!deviceKey.matches(Regex("[a-f0-9]{64}"))) return false
        val identity = deviceKey.transferHash()
        return !TransferMutualConsent.deniedIdentity(context, identity) &&
            (known.contains(identity) || TransferMutualConsent.inboundName(context, identity) != null)
    }
    data class Device(val id: String, val name: String, val folder: String? = null)
    private val devices = MutableStateFlow<List<Device>>(emptyList())
    val connected = devices.asStateFlow()
    class Session(val name: String, val tls: Boolean, val identity: String?, val code: String, var expires: Long,
                  val uploadOnly: Boolean = false, var scanned: Boolean = false) {
        val id = randomKey()
        val reciprocalChallenge = randomKey()
        var reciprocalExpires = 0L
        var reciprocalAccepted: String? = null
        var reciprocalAck: JSONObject? = null
        @Volatile var remote: RemoteFiles? = null
        fun revoke() {
            val current = remote
            remote = null
            current?.revoke()
        }
    }
    private class Pending(val session: Session, val expires: Long, var token: String? = null)
    private val pairs = mutableMapOf<String, Pending>()
    private val sessions = mutableMapOf<String, Session>()
    private fun now() = android.os.SystemClock.elapsedRealtime()
    private val qrPairingCode = MutableStateFlow<String?>(null)
    val displayedPairingCode = qrPairingCode.asStateFlow()
    private var qrExpiresAt = 0L

    // Ordinary rotation overlaps only the final four seconds of the old code's
    // original lifetime. Either successful scan burns the whole displayed generation.
    private var previousQr: String? = null
    private var previousQrUntil = 0L

    @Synchronized fun rotatePairingQr() {
        val current = qrPairingCode.value ?: return
        val at = now()
        previousQr = current
        previousQrUntil = minOf(qrExpiresAt, at + 4_000L)
        qrExpiresAt = at + PAIRING_QR_LIFETIME_MS
        qrPairingCode.value = randomKey()
    }

    @Synchronized fun showPairingQr() {
        previousQr = null
        previousQrUntil = 0L
        qrExpiresAt = now() + PAIRING_QR_LIFETIME_MS
        qrPairingCode.value = randomKey()
    }

    @Synchronized fun hidePairingQr() {
        previousQr = null
        previousQrUntil = 0L
        qrExpiresAt = 0L
        qrPairingCode.value = null
    }
    private fun refresh() {
        devices.value = sessions.values.filter { it.identity != null && !it.uploadOnly }
            .map { Device(it.id, it.name + " · " + it.code, it.remote?.root?.absolutePath) }
    }
    @Synchronized fun begin(value: JSONObject, tls: Boolean, trustedOnly: Boolean = false, ask: (String, String) -> Unit): String {
        require(pairs.size < 64 && sessions.size < 64)
        val secret = value.optString("deviceKey")
        val identity = if (tls && secret.matches(Regex("[a-f0-9]{64}"))) secret.transferHash() else null
        val revoked = identity != null && TransferMutualConsent.deniedIdentity(context, identity)
        val fullKnown = identity != null && !revoked && known.contains(identity)
        val reciprocalName = identity?.let { TransferMutualConsent.inboundName(context, it) }
        val uploadOnly = !fullKnown && reciprocalName != null
        val trusted = fullKnown || uploadOnly
        val automatic = trustedOnly || value.optBoolean("automatic")
        val suppliedCode = value.optString("pairingCode").takeIf { value.has("pairingCode") }
        val at = now()
        fun matches(value: String?) = suppliedCode != null && value != null &&
            MessageDigest.isEqual(suppliedCode.toByteArray(), value.toByteArray())
        val validDisplayed = (at < qrExpiresAt && matches(qrPairingCode.value)) ||
            (at < previousQrUntil && matches(previousQr))
        if (revoked && (!validDisplayed || !tls || automatic)) throw TransferAuthorizationRequiredException()
        val qrAuthorized = !trusted && suppliedCode != null
        if (qrAuthorized) {
            require(tls && identity != null && !automatic && validDisplayed) {
                "QR больше не действует. Отсканируйте новый код на устройстве."
            }
        } else if (!trusted && automatic) throw TransferAuthorizationRequiredException()
        val name = (if (fullKnown) known.getString(identity, null) else reciprocalName)
            ?: value.optString("name").filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
                .take(50).ifBlank { "Устройство" }
        val key = randomKey()
        val pending = Pending(Session(name, tls, identity, key.pairCode(), 0, uploadOnly), now() + 120_000)
        pending.session.scanned = validDisplayed && tls && identity != null && !automatic
        if (trusted || qrAuthorized) grant(pending)
        // Burn the previous code only after durable approval. A second device
        // can scan the fresh code immediately while this screen is still open.
        if (validDisplayed && tls && identity != null && !automatic) showPairingQr()
        pairs[key] = pending
        if (pending.token == null) {
            val mode = when {
                identity != null -> "Приложение «$name». Сверьте код ${key.pairCode()} на обоих экранах. Разрешить обмен файлами и запомнить устройство?"
                tls -> "Приложение «$name». Разрешить обмен на этот сеанс?"
                else -> "Браузер «$name». Разрешить приём и скачивание выбранных файлов на этот сеанс? Соединение без шифрования."
            }
            ask(key, mode)
        }
        return key
    }
    private fun grant(p: Pending) {
        val s = p.session
        s.identity?.let { identity ->
            if (s.uploadOnly) {
                require(TransferMutualConsent.inboundName(context, identity) != null)
            } else {
                require(known.contains(identity) ||
                    known.all.size + TransferMutualConsent.inboundCount(context) < 64) { "Список устройств заполнен" }
                check(known.edit().putString(identity, s.name).commit()) { "Не удалось сохранить доверенное устройство" }
                // A new challenge is granted only for FULL native approval;
                // never let reciprocal upload sessions bootstrap more rights.
                if (s.scanned) TransferMutualConsent.afterScannedIdentity(context, identity)
                s.reciprocalExpires = now() + 120_000L
            }
            sessions.values.filter { it.identity == identity }.forEach { old -> old.revoke() }
            sessions.entries.removeIf { it.value.identity == identity }
        }
        s.expires = now() + 3600_000
        val token = randomKey()
        sessions[token] = s
        p.token = token
        refresh()
    }
    @Synchronized fun approve(key: String, accept: Boolean) {
        val p = pairs[key] ?: return
        if (p.token != null) return
        if (accept && p.expires > now() && sessions.size < 64) grant(p) else pairs.remove(key)
    }
    @Synchronized fun poll(key: String, tls: Boolean): JSONObject {
        val p = pairs[key]
        require(p != null && p.expires > now() && p.session.tls == tls) { "Подключение отклонено или истекло" }
        return JSONObject().put("token", p.token ?: JSONObject.NULL)
            .put("trusted", p.token != null && p.session.identity != null)
            .put("uploadOnly", p.session.uploadOnly)
            .also { response ->
                val session = p.session
                if (p.token != null && session.tls && !session.uploadOnly &&
                    session.identity != null && session.reciprocalExpires > now()) {
                    response.put("reciprocalChallenge", session.reciprocalChallenge)
                        .put("reciprocalExpiresAt", session.reciprocalExpires)
                }
            }
    }
    private fun validScope(s: Session): Boolean =
        s.identity?.let { TransferMutualConsent.deniedIdentity(context, it) } != true &&
            (!s.uploadOnly || s.identity?.let { TransferMutualConsent.inboundName(context, it) } != null)

    /** Same live FULL session, exact signed pins and one fresh challenge.
     * An identical retry is idempotent; another claim on the challenge or
     * replay from an expired/replaced session is refused. */
    @Synchronized fun acceptReciprocal(token: String, binding: ReciprocalBinding,
                                       proof: ReciprocalSignature, reverseKey: String): JSONObject {
        val s = sessions[token] ?: throw TransferSessionExpiredException()
        if (!s.tls || s.expires <= now() || !validScope(s)) throw TransferSessionExpiredException()
        if (s.uploadOnly) throw TransferScopeDeniedException()
        require(s.identity != null)
        require(s.reciprocalExpires > now() && binding.challenge == s.reciprocalChallenge &&
            binding.expiresAt == s.reciprocalExpires)
        require(binding.receiverPin == TransferTls.identityPin() && binding.senderPin != binding.receiverPin &&
            binding.senderIdentity == s.identity)
        require(reverseKey.matches(Regex("[a-f0-9]{64}")) && reverseKey.transferHash() == binding.reverseKeyHash)
        require(ReciprocalProtocol.verify(binding, "claim", proof, binding.senderPin))
        val claim = java.security.MessageDigest.getInstance("SHA-256").digest(binding.transcript("claim")).hex()
        s.reciprocalAccepted?.let { accepted ->
            require(accepted == claim) { "Запрос уже использован" }
            return requireNotNull(s.reciprocalAck)
        }
        val mode = TransferMutualConsent.acceptOutbound(context, binding.senderPin, s.name, reverseKey, binding.endpoint, s.identity, fromQr = s.scanned)
        val ack = JSONObject().put("mode", mode)
            .put("proof", TransferTls.signReciprocal(binding, "ack-$mode").toJson())
        s.reciprocalAccepted = claim
        s.reciprocalAck = ack
        return ack
    }

    @Synchronized fun session(token: String, tls: Boolean): Session {
        val s = sessions[token]
        if (s == null || s.tls != tls || s.expires <= now()) throw TransferSessionExpiredException()
        if (!validScope(s)) throw TransferAuthorizationRequiredException()
        s.expires = now() + 3600_000
        return s
    }
    @Synchronized fun manage(id: String, root: File?, rescan: (String) -> Unit) {
        val s = sessions.values.firstOrNull { it.id == id && it.identity != null && !it.uploadOnly && it.expires > now() } ?: return
        s.revoke()
        s.remote = root?.let { RemoteFiles(it, rescan) }
        refresh()
    }
    @Synchronized fun live(token: String): Boolean = sessions[token]?.let { it.expires > now() && validScope(it) } == true
    @Synchronized fun pending(id: String) = pairs[id]?.let { it.expires > now() && it.token == null } == true
    @Synchronized fun prune() {
        val time = now()
        pairs.entries.removeIf { it.value.expires <= time }
        if (sessions.entries.removeIf { (_, session) ->
            (session.expires <= time || !validScope(session)).also { if (it) session.revoke() }
        }) refresh()
    }
    @Synchronized fun forget(pin: String) {
        val ids = TransferMutualConsent.forget(context, pin)
        pairs.entries.removeIf { it.value.session.identity?.let(ids::contains) == true }
        sessions.entries.removeIf { (_, session) ->
            (session.identity?.let(ids::contains) == true).also { if (it) session.revoke() }
        }
        refresh()
    }

    @Synchronized fun clear(forget: Boolean = false) {
        sessions.values.forEach { it.revoke() }
        sessions.clear()
        pairs.clear()
        hidePairingQr()
        var persisted = true
        if (forget) {
            if (!known.edit().clear().commit()) persisted = false
            if (!TransferMutualConsent.clear(context)) persisted = false
            listOf("transfer-outbound", "transfer-trusted-certificates", "transfer-peer-endpoints").forEach {
                if (!context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()) persisted = false
            }
        }
        refresh()
        check(persisted) { "Не удалось полностью сохранить удаление доверия" }
    }
}
