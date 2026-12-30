package io.personal.filemanager.data.transfer

import android.content.Context
import org.json.JSONObject

/**
 * Durable mutual grants are deliberately separate from legacy FULL trust.
 * A reciprocal outbound key is never copied into the old full-key store.
 * Endpoints/names are recoverable hints, never authorization.
 */
internal object TransferMutualConsent {
    private const val STORE = "transfer-mutual-v1"
    private val pinPattern = Regex("(?:[0-9A-F]{2}:){31}[0-9A-F]{2}")
    private val keyPattern = Regex("[a-f0-9]{64}")
    private fun prefs(context: Context) = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    private fun fullKeys(context: Context) = context.getSharedPreferences("transfer-outbound", Context.MODE_PRIVATE)
    private fun names(context: Context) = context.getSharedPreferences("transfer-trusted-certificates", Context.MODE_PRIVATE)
    private fun endpoints(context: Context) = context.getSharedPreferences("transfer-peer-endpoints", Context.MODE_PRIVATE)
    private fun key(pin: String) = requireNotNull(pin.takeIf(pinPattern::matches))
    private fun cleanName(name: String): String = name.filterNot { it.isISOControl() ||
        Character.getType(it) == Character.FORMAT.toInt() }.take(50).ifBlank { "Устройство" }

    @Synchronized fun canOffer(context: Context, pin: String): Boolean =
        pinPattern.matches(pin) && !prefs(context).contains("decision:$pin") && !completed(context, pin)
    // A previous "not now" suppresses automatic offers only. An explicit row
    // action may ask again, but only for the existing FULL outgoing identity.
    @Synchronized fun canRequest(context: Context, pin: String): Boolean =
        pinPattern.matches(pin) && !completed(context, pin) &&
            keyPattern.matches(fullKeys(context).getString(pin, null).orEmpty())

    // The association is recorded only after the actual signed claim on that
    // very legacy inbound session. Never infer it from a displayed name.
    @Synchronized fun migratedPin(context: Context, identity: String): String? {
        if (!keyPattern.matches(identity)) return null
        val pin = prefs(context).getString("legacy:$identity", null)
            ?.takeIf(pinPattern::matches) ?: return null
        return pin.takeIf { outboundKey(context, it) != null ||
            keyPattern.matches(fullKeys(context).getString(it, null).orEmpty()) }
    }

    @Synchronized fun allowed(context: Context, pin: String): Boolean =
        pinPattern.matches(pin) && prefs(context).getString("decision:$pin", null) == "allow"
    @Synchronized fun allow(context: Context, pin: String) {
        key(pin)
        check(prefs(context).edit().putString("decision:$pin", "allow").commit()) { "Не удалось сохранить согласие" }
    }
    @Synchronized fun defer(context: Context, pin: String) {
        key(pin)
        if (!allowed(context, pin))
            check(prefs(context).edit().putString("decision:$pin", "later").commit())
    }
    @Synchronized fun completed(context: Context, pin: String): Boolean =
        pinPattern.matches(pin) && when (prefs(context).getString("completed:$pin", null)) {
            "bound" -> true
            // Older peers acknowledged an existing FULL direction without
            // writing a reverse grant. Retry only with recorded mutual consent.
            "existing" -> !allowed(context, pin)
            else -> false
        }

    private data class Inbound(val pin: String, val name: String)
    private fun inboundRecord(value: String?): Inbound? = runCatching {
        val record = JSONObject(requireNotNull(value))
        val pin = key(record.getString("pin"))
        Inbound(pin, cleanName(record.getString("name")))
    }.getOrNull()
    @Synchronized fun inboundName(context: Context, identity: String): String? =
        if (keyPattern.matches(identity)) inboundRecord(prefs(context).getString("inbound:$identity", null))?.name else null
    @Synchronized fun hasInbound(context: Context): Boolean =
        prefs(context).all.any { (k, v) -> k.startsWith("inbound:") &&
            keyPattern.matches(k.removePrefix("inbound:")) && inboundRecord(v as? String) != null }
    @Synchronized fun inboundCount(context: Context): Int =
        prefs(context).all.count { (k, v) -> k.startsWith("inbound:") &&
            keyPattern.matches(k.removePrefix("inbound:")) && inboundRecord(v as? String) != null }

    /** Called only after a signed bound ACK on the previously pinned FULL
     * session, with the original persisted key and explicit sender consent.
     * A regrant removes the older limited secret for that exact cert pin. */
    @Synchronized fun rememberInbound(context: Context, peerPin: String, name: String,
                                      primaryKey: String, reverseKey: String) {
        key(peerPin)
        require(keyPattern.matches(primaryKey) && keyPattern.matches(reverseKey))
        check(allowed(context, peerPin) &&
            fullKeys(context).getString(peerPin, null) == primaryKey) { "Доверие изменилось" }
        val state = prefs(context)
        val hash = reverseKey.transferHash()
        val previous = state.all.filter { (k, v) -> k.startsWith("inbound:") &&
            inboundRecord(v as? String)?.pin == peerPin }.keys
        val full = context.getSharedPreferences("transfer-inbound", Context.MODE_PRIVATE).all.size
        check(full + inboundCount(context) - previous.size < 64) { "Список устройств заполнен" }
        val edit = state.edit()
        previous.forEach { edit.remove(it) }
        edit.putString("inbound:$hash", JSONObject().put("pin", peerPin).put("name", cleanName(name)).toString())
            .putString("completed:$peerPin", "bound")
        check(edit.commit()) { "Не удалось сохранить доверенное устройство" }
    }

    /** Do not overwrite or silently broaden an independently approved full
     * direction. Existing full reverse pairing remains its owner's choice. */
    @Synchronized fun markExisting(context: Context, pin: String, primaryKey: String) {
        key(pin)
        check(allowed(context, pin) && fullKeys(context).getString(pin, null) == primaryKey) { "Доверие изменилось" }
        check(prefs(context).edit().putString("completed:$pin", "existing").commit())
    }

    private data class Outgoing(val key: String, val name: String, val endpoint: String?)
    private fun outgoingRecord(value: String?): Outgoing? = runCatching {
        val r = JSONObject(requireNotNull(value))
        val secret = r.getString("key")
        require(keyPattern.matches(secret))
        Outgoing(secret, cleanName(r.getString("name")), if (r.isNull("endpoint")) null else r.getString("endpoint"))
    }.getOrNull()
    @Synchronized fun outboundKey(context: Context, pin: String): String? =
        if (pinPattern.matches(pin)) outgoingRecord(prefs(context).getString("outbound:$pin", null))?.key else null

    @Synchronized fun deviceName(context: Context, pin: String, requested: String): String {
        val map = names(context).all
        map.entries.firstOrNull { it.value == pin }?.let { return it.key }
        val base = cleanName(requested)
        if (!map.containsKey(base)) return base
        val suffix = pin.replace(":", "").takeLast(6)
        for (i in 0..64) {
            val label = base.take(38) + " · " + suffix + if (i == 0) "" else " $i"
            if (!map.containsKey(label) || map[label] == pin) return label
        }
        error("Список устройств заполнен")
    }
    private fun mirror(context: Context, pin: String, record: Outgoing) {
        // Canonical key is in the new store. If an installed full direction
        // exists, keep it; never replace it with an upload-only key.
        val label = deviceName(context, pin, record.name)
        val names = names(context)
        if (names.getString(label, null) != pin)
            check(names.edit().putString(label, pin).commit()) { "Не удалось сохранить устройство" }
        val hint = record.endpoint
        val endpointPrefs = endpoints(context)
        if (hint != null && endpointPrefs.getString(pin, null) == null)
            check(endpointPrefs.edit().putString(pin, hint).commit()) { "Не удалось сохранить адрес" }
    }
    /** Bounded canonical recovery if a power loss happened between the
     * authoritative reciprocal write and the two existing UI hint mirrors. */
    @Synchronized fun repairMirrors(context: Context) {
        prefs(context).all.filterKeys { it.startsWith("outbound:") }.entries.take(64).forEach { (k, v) ->
            val pin = k.removePrefix("outbound:")
            if (!pinPattern.matches(pin) || requiresScan(context, pin)) return@forEach
            outgoingRecord(v as? String)?.let { record -> runCatching { mirror(context, pin, record) } }
        }
    }

    /** Receiver-side durable reverse key, only after signed claim validation
     * and authorization of the current original FULL session. Idempotent
     * repeated claims with the same derived key remain bound. */
    @Synchronized fun acceptOutbound(context: Context, senderPin: String, name: String,
                                      reverseKey: String, endpoint: String?, legacyIdentity: String? = null, fromQr: Boolean = false): String {
        key(senderPin); require(keyPattern.matches(reverseKey))
        require(legacyIdentity == null || keyPattern.matches(legacyIdentity))
        // A local record is not proof that its peer still authorizes it.
        // Leave FULL untouched; persist this independently verified limited grant.
        fullKeys(context).getString(senderPin, null)?.let { require(keyPattern.matches(it)) }
        check(!requiresScan(context, senderPin) || fromQr) { "Отсканируйте QR-код заново" }
        val state = prefs(context)
        val recordKey = "outbound:$senderPin"
        val knownPins = names(context).all.values.filterIsInstance<String>().toSet()
        check(senderPin in knownPins || knownPins.size < 64) { "Список устройств заполнен" }
        check(state.contains(recordKey) || state.all.keys.count { it.startsWith("outbound:") } < 64)
        val label = deviceName(context, senderPin, name)
        val record = Outgoing(reverseKey, label, endpoint)
        val value = JSONObject().put("key", reverseKey).put("name", label)
            .put("endpoint", endpoint ?: JSONObject.NULL).toString()
        val edit = state.edit().putString(recordKey, value)
        if (fromQr) edit.remove("forgot:$senderPin")
        if (legacyIdentity != null) edit.putString("legacy:$legacyIdentity", senderPin)
        check(edit.commit()) { "Не удалось сохранить доверенное устройство" }
        mirror(context, senderPin, record)
        return "bound"
    }
    @Synchronized fun requiresScan(context: Context, pin: String): Boolean =
        pinPattern.matches(pin) && prefs(context).getBoolean("forgot:$pin", false)
    @Synchronized fun deniedIdentity(context: Context, hash: String): Boolean =
        keyPattern.matches(hash) && prefs(context).getBoolean("deny:$hash", false)

    // The certificate and signed reciprocal/legacy bindings are the only join
    // keys. In particular two devices may have exactly the same display name.
    @Synchronized fun forget(context: Context, pin: String): Set<String> {
        key(pin)
        val state = prefs(context)
        val all = state.all
        val ids = all.entries.mapNotNull { (k, v) ->
            when {
                k.startsWith("legacy:") && v == pin -> k.removePrefix("legacy:")
                k.startsWith("inbound:") && inboundRecord(v as? String)?.pin == pin -> k.removePrefix("inbound:")
                else -> null
            }
        }.filter(keyPattern::matches).toSet()
        val edit = state.edit().putBoolean("forgot:$pin", true)
            .remove("outbound:$pin").remove("completed:$pin").remove("decision:$pin")
        ids.forEach { edit.putBoolean("deny:$it", true).remove("inbound:$it").remove("legacy:$it") }
        check(edit.commit())
        val inbound = context.getSharedPreferences("transfer-inbound", Context.MODE_PRIVATE).edit()
        ids.forEach { inbound.remove(it) }; check(inbound.commit())
        check(fullKeys(context).edit().remove(pin).commit())
        check(endpoints(context).edit().remove(pin).commit())
        val nameEdit = names(context).edit()
        names(context).all.filterValues { it == pin }.keys.forEach { nameEdit.remove(it) }
        check(nameEdit.commit())
        return ids
    }

    @Synchronized fun afterScannedIdentity(context: Context, identity: String) {
        if (deniedIdentity(context, identity)) check(prefs(context).edit().remove("deny:$identity").commit())
    }

    @Synchronized fun afterScannedPin(context: Context, pin: String) {
        if (requiresScan(context, pin)) check(prefs(context).edit().remove("forgot:$pin").commit())
    }

    @Synchronized fun clear(context: Context): Boolean = prefs(context).edit().clear().commit()
}

/** Upload-only reciprocal sessions cannot list, ticket/download, remotely
 * browse/manage/delete, or negotiate new grants. Receipt verification is
 * constrained again by the existing per-upload owner token. */
internal fun reciprocalUploadAllowed(method: String, path: String): Boolean =
    method == "GET" && path == "/space" ||
        method == "POST" && (path == "/batch" || path == "/offer" || path.matches(Regex("/verify/[a-f0-9]{64}"))) ||
        method in setOf("GET", "PUT", "POST", "DELETE") && path.matches(Regex("/upload/[a-f0-9]{64}"))

internal enum class TransferPermissionProof { AUTHORIZED, REVOKED, UNKNOWN }
