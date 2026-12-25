package io.personal.filemanager.data.transfer

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal fun randomKey() = ByteArray(32).also { SecureRandom().nextBytes(it) }.hex()
internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
internal fun String.transferHash() = MessageDigest.getInstance("SHA-256").digest(toByteArray()).hex()
internal fun String.pairCode() = take(6).uppercase(java.util.Locale.ROOT)

/** Sessions are scoped to one listener. Only a pinned TLS client can remember a pairing.
 * Never expose the bearer token in Compose state or persist it across service restarts. */
internal class TransferAccess(private val context: Context) {
    private val known = context.getSharedPreferences("transfer-inbound", Context.MODE_PRIVATE)
    fun hasKnown() = known.all.isNotEmpty()
    data class Device(val id: String, val name: String, val folder: String? = null)
    private val devices = MutableStateFlow<List<Device>>(emptyList())
    val connected = devices.asStateFlow()
    class Session(val name: String, val tls: Boolean, val identity: String?, val code: String, var expires: Long) {
        val id = randomKey()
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
    private fun refresh() {
        devices.value = sessions.values.filter { it.identity != null }
            .map { Device(it.id, it.name + " · " + it.code, it.remote?.root?.absolutePath) }
    }
    @Synchronized fun begin(value: JSONObject, tls: Boolean, trustedOnly: Boolean = false, ask: (String, String) -> Unit): String {
        require(pairs.size < 64 && sessions.size < 64)
        val secret = value.optString("deviceKey")
        val identity = if (tls && secret.matches(Regex("[a-f0-9]{64}"))) secret.transferHash() else null
        val trusted = identity != null && known.contains(identity)
        check(trusted || (!trustedOnly && !value.optBoolean("automatic"))) { "Подключите устройство заново" }
        val name = (if (trusted) known.getString(identity, null) else null)
            ?: value.optString("name").filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
                .take(50).ifBlank { "Устройство" }
        val key = randomKey()
        val pending = Pending(Session(name, tls, identity, key.pairCode(), 0), now() + 120_000)
        pairs[key] = pending
        if (trusted) grant(pending) else {
            val mode = when {
                identity != null -> "Приложение «$name». Сверьте код ${key.pairCode()} на обоих экранах. Разрешить передачу и запомнить устройство?"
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
            require(known.contains(identity) || known.all.size < 64) { "Список устройств заполнен" }
            known.edit().putString(identity, s.name).apply()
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
    }
    @Synchronized fun session(token: String, tls: Boolean): Session {
        val s = sessions[token]
        require(s != null && s.tls == tls && s.expires > now()) { "Сеанс истёк" }
        s.expires = now() + 3600_000
        return s
    }
    @Synchronized fun manage(id: String, root: File?, rescan: (String) -> Unit) {
        val s = sessions.values.firstOrNull { it.id == id && it.identity != null && it.expires > now() } ?: return
        s.revoke()
        s.remote = root?.let { RemoteFiles(it, rescan) }
        refresh()
    }
    @Synchronized fun live(token: String) = (sessions[token]?.expires ?: 0L) > now()
    @Synchronized fun pending(id: String) = pairs[id]?.let { it.expires > now() && it.token == null } == true
    @Synchronized fun prune() {
        val time = now()
        pairs.entries.removeIf { it.value.expires <= time }
        if (sessions.entries.removeIf { (_, session) ->
            (session.expires <= time).also { if (it) session.revoke() }
        }) refresh()
    }
    @Synchronized fun clear(forget: Boolean = false) {
        sessions.values.forEach { it.revoke() }
        sessions.clear()
        pairs.clear()
        if (forget) {
            known.edit().clear().apply()
            listOf("transfer-outbound", "transfer-trusted-certificates", "transfer-peer-endpoints").forEach {
                context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().apply()
            }
        }
        refresh()
    }
}
