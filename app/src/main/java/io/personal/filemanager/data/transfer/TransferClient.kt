package io.personal.filemanager.data.transfer

import java.io.*
import java.net.*
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.*
import org.json.JSONObject
import kotlinx.coroutines.*

/** A final commit was attempted, but the same transfer ID could not be verified.
 * Never re-offer this item automatically: it may already exist at the receiver. */
internal class DeliveryUncertainException(
    cause: Throwable? = null,
    val receiptId: String? = null,
    val sessionExpired: Boolean = false,
) : IOException("Результат отправки не подтверждён", cause)

internal fun confirmedDelivery(result: JSONObject?, key: String, hash: String, size: Long): Boolean =
    result?.let { it.optString("id") == key && it.optString("sha256") == hash &&
        it.optLong("size", -1L) == size && it.optBoolean("done") } == true

internal class TransferHttpException(val status: Int, message: String) : IllegalArgumentException(message)
/** Only a genuine receiver session rejection is safe for automatic renewal.
 * A denied durable authorization is a different condition. */
internal class TransferSessionExpiredException(cause: Throwable? = null) : IOException("Сеанс истёк", cause)
internal class TransferAuthorizationRequiredException(val explicitPairRequired: Boolean = false) : IllegalArgumentException("Подключите устройство заново")
internal class TransferScopeDeniedException : IllegalArgumentException("Разрешена только отправка файлов")

/** Native Android/TV client of exactly the same API used by the browser. */
class TransferClient(address: String, internal val pin: String? = null,
                     private val context: android.content.Context? = null) {
    private val peerIp: Inet4Address
    private fun lanNetwork() = TransferLanPath.network(context, peerIp)
    val base: String
    private val host: String
    private val port: Int
    @Volatile private var active: HttpsURLConnection? = null
    var token = ""
    internal var sessionCode = ""
        private set
    var trusted = false
        private set
    var uploadOnly = false
        private set
    private var mutualChallenge: String? = null
    private var mutualExpiresAt = 0L
    private var mutualReceivedAt = 0L
    val supportsReciprocal: Boolean get() = trusted && !uploadOnly &&
        mutualChallenge?.matches(Regex("[a-f0-9]{64}")) == true && mutualExpiresAt > 0L &&
        android.os.SystemClock.elapsedRealtime() - mutualReceivedAt < 120_000L
    private var batch = ""
    fun beginBatch() { batch = api("/batch", "POST").getString("id") }
    init {
        val uri = URI(address.trim().trimEnd('/'))
        require(uri.scheme == "https" && uri.host?.matches(Regex("[0-9.]+")) == true && uri.port in 1..65535 && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null && uri.path.isNullOrEmpty()) { "Введите https://локальный-IP:порт" }
        val ip = InetAddress.getByName(uri.host)
        require(ip is Inet4Address && (ip.isSiteLocalAddress || ip.isLinkLocalAddress || ip.isLoopbackAddress)) { "Нужен локальный адрес" }
        peerIp = ip
        host = uri.host; port = uri.port; base = uri.toString()
    }
    private fun fingerprint(cert: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
    private fun ssl(inspect: ((String) -> Unit)? = null): SSLContext {
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) { error("Client certificates not accepted") }
            override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
                require(chain.isNotEmpty()); chain[0].checkValidity()
                val actual = fingerprint(chain[0])
                if (inspect != null) inspect(actual) else require(actual == pin) { "Сертификат устройства изменился. Требуется новая сверка" }
            }
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    }
    // Один SSLContext на клиента: TLS-сессия переиспользуется, и каждый блок не делает полное рукопожатие заново.
    private val pinnedFactory by lazy { ssl().socketFactory }
    fun inspect(timeoutMillis: Int = 10_000): String {
        require(timeoutMillis in 250..10_000)
        var actual = ""
        val network = lanNetwork()
        if (network == null) {
            // Preserve the deployed default TLS path when Android already
            // routes this peer. In particular, do not opt out of VPN policy.
            val socket = ssl { actual = it }.socketFactory.createSocket() as SSLSocket
            socket.use {
                it.soTimeout = timeoutMillis
                it.connect(InetSocketAddress(host, port), timeoutMillis)
                it.startHandshake()
            }
        } else {
            network.socketFactory.createSocket().use { raw ->
                raw.soTimeout = timeoutMillis
                raw.connect(InetSocketAddress(peerIp, port), timeoutMillis)
                (ssl { actual = it }.socketFactory.createSocket(raw, host, port, true) as SSLSocket).use {
                    it.soTimeout = timeoutMillis
                    it.startHandshake()
                }
            }
        }
        return actual
    }
    fun cancel() { active?.disconnect() }
    private fun connection(path: String, method: String, quickTimeoutMillis: Int? = null): HttpsURLConnection {
        require(pin != null)
        val url = URL(base + path)
        val network = lanNetwork()
        return ((if (network == null) url.openConnection() else network.openConnection(url)) as HttpsURLConnection).apply {
            sslSocketFactory = pinnedFactory
            // The exact certificate pin, approved by the user, replaces hostname PKI for numeric LAN addresses.
            hostnameVerifier = HostnameVerifier { name, _ -> name == host }
            instanceFollowRedirects = false
            connectTimeout = quickTimeoutMillis ?: 10_000
            readTimeout = quickTimeoutMillis ?: if (path.startsWith("/verify/") || path.startsWith("/remote/") || path == "/offer") 600_000 else 30_000
            requestMethod = method; useCaches = false
            if (token.isNotEmpty()) setRequestProperty("Authorization", "Bearer $token")
            active = this
        }
    }
    fun api(path: String, method: String = "GET", value: JSONObject? = null, bytes: ByteArray? = null,
            headers: Map<String, String> = emptyMap(), quickTimeoutMillis: Int? = null): JSONObject {
        require(quickTimeoutMillis == null || quickTimeoutMillis in 250..5000)
        val c = connection(path, method, quickTimeoutMillis)
        try {
            headers.forEach { (key, v) -> c.setRequestProperty(key, v) }
            if (method in listOf("POST", "PUT")) {
                val data = bytes ?: value?.toString()?.toByteArray() ?: byteArrayOf()
                c.doOutput = true; c.setFixedLengthStreamingMode(data.size)
                c.outputStream.use { it.write(data) }
            }
            val status = c.responseCode
            val input = if (status in 200..299) c.inputStream else c.errorStream
            val data = input?.use { it.boundedBytes(1024 * 1024 + 1) } ?: byteArrayOf()
            require(data.size <= 1024 * 1024) { "Слишком большой ответ" }
            if (status == 429 || status >= 500) throw IOException("Временная ошибка HTTP $status")
            if (status !in 200..299) {
                val error = runCatching { JSONObject(data.toString(Charsets.UTF_8)) }.getOrNull()
                val detail = error?.optString("error", "Ошибка HTTP $status") ?: "Ошибка HTTP $status"
                val code = error?.optString("code")
                // v76 peers used exact HTTP 400 text for an expired session.
                // No other error, timeout or certificate failure is auth expiry.
                if (status == 401 || code == "SESSION_EXPIRED" ||
                    status == 400 && detail == "Сеанс истёк") throw TransferSessionExpiredException()
                if (code == "PAIR_REQUIRED" ||
                    status == 400 && detail == "Подключите устройство заново")
                    throw TransferAuthorizationRequiredException(explicitPairRequired = code == "PAIR_REQUIRED")
                throw TransferHttpException(status, detail)
            }
            return JSONObject(data.toString(Charsets.UTF_8))
        } finally { c.disconnect(); active = null }
    }
    suspend fun pairTrusted(context: android.content.Context, name: String, automatic: Boolean = false,
                            pairingCode: String? = null, showCode: (String) -> Unit = {}) {
        val prefs = context.getSharedPreferences("transfer-outbound", android.content.Context.MODE_PRIVATE)
        val fingerprint = requireNotNull(pin)
        val forgotten = TransferMutualConsent.requiresScan(context, fingerprint)
        if (forgotten && (pairingCode == null || automatic)) throw TransferAuthorizationRequiredException()
        val full = if (forgotten) null else prefs.getString(fingerprint, null)
        val reverse = TransferMutualConsent.outboundKey(context, fingerprint)
        // A fresh QR explicitly approves FULL pairing. Never submit the
        // upload-only identity for that flow: it cannot negotiate a reverse grant.
        var usingReverse = full == null && pairingCode == null && reverse != null
        val secret = full ?: reverse?.takeIf { usingReverse } ?: run {
            if (automatic) throw TransferAuthorizationRequiredException()
            randomKey()
        }
        fun request(key: String) = JSONObject().put("name", name).put("deviceKey", key)
            .put("automatic", automatic).also { if (pairingCode != null) it.put("pairingCode", pairingCode) }
        try {
            pairRequest(request(secret), showCode, automatic)
        } catch (e: TransferAuthorizationRequiredException) {
            // The pinned receiver explicitly rejected FULL. Try only an
            // independently saved limited grant, never a new approval request.
            if (!automatic || pairingCode != null || !e.explicitPairRequired ||
                full == null || reverse == null || reverse == full) throw e
            currentCoroutineContext().ensureActive()
            usingReverse = true
            pairRequest(request(reverse), showCode, automatic = true)
        } catch (e: IOException) {
            // A lost QR reply can be recovered with the exact same identity.
            if (pairingCode == null) throw e
            currentCoroutineContext().ensureActive()
            pairRequest(request(secret), showCode, automatic)
        }
        if (automatic && !trusted) throw TransferAuthorizationRequiredException()
        currentCoroutineContext().ensureActive()
        if (TransferMutualConsent.requiresScan(context, fingerprint) && (pairingCode == null || automatic)) throw TransferAuthorizationRequiredException()
        if (trusted && !uploadOnly && !usingReverse)
            check(prefs.edit().putString(fingerprint, secret).commit()) { "Не удалось сохранить доверенное устройство" }
        if (trusted && !uploadOnly && !automatic && pairingCode != null) TransferMutualConsent.afterScannedPin(context, fingerprint)
    }

    /** Non-mutating authorization proof on the same pinned certificate.
     * Legacy peers do not implement /trust; this does not reset or revoke
     * an existing bearer session or turn a network problem into forgotten trust. */
    internal fun checkPermission(context: android.content.Context): TransferPermissionProof {
        val fingerprint = pin ?: return TransferPermissionProof.UNKNOWN
        if (TransferMutualConsent.requiresScan(context, fingerprint)) return TransferPermissionProof.REVOKED
        val full = context.getSharedPreferences("transfer-outbound", android.content.Context.MODE_PRIVATE)
            .getString(fingerprint, null)
        val reverse = TransferMutualConsent.outboundKey(context, fingerprint)
        return try {
            for (key in listOfNotNull(full, reverse).distinct()) {
                val result = api("/trust", "POST", JSONObject().put("deviceKey", key), quickTimeoutMillis = 1800)
                if (result.optInt("version") != 1 || result.opt("authorized") !is Boolean)
                    return TransferPermissionProof.UNKNOWN
                if (result.getBoolean("authorized")) return TransferPermissionProof.AUTHORIZED
            }
            TransferPermissionProof.REVOKED
        } catch (_: Exception) { TransferPermissionProof.UNKNOWN }
    }

    /** Explicit mutual sender consent is persisted independently. The local
     * installation key proves possession, never leaves Android Keystore;
     * ACK is checked against the exact previously pinned remote cert. */
    internal suspend fun enableReciprocal(context: android.content.Context, name: String, localEndpoint: String?): Boolean {
        val remote = pin ?: return false
        if (!supportsReciprocal || !TransferMutualConsent.allowed(context, remote)) return false
        val primary = context.getSharedPreferences("transfer-outbound", android.content.Context.MODE_PRIVATE)
            .getString(remote, null) ?: return false
        val local = TransferTls.identityPin()
        if (local == remote) return false
        val challenge = requireNotNull(mutualChallenge)
        val reverseKey = ReciprocalProtocol.deriveReverseKey(primary, local, remote)
        fun binding(endpoint: String?) = ReciprocalBinding(local, remote, challenge, mutualExpiresAt,
            primary.transferHash(), reverseKey.transferHash(), endpoint)
        val claim = runCatching { binding(localEndpoint) }.getOrElse { binding(null) }
        val proof = TransferTls.signReciprocal(claim, "claim")
        currentCoroutineContext().ensureActive()
        val response = api("/reciprocal", "POST", JSONObject()
            .put("binding", claim.toJson()).put("proof", proof.toJson()).put("reverseKey", reverseKey),
            quickTimeoutMillis = 5000)
        val mode = response.getString("mode")
        require(mode in setOf("bound", "existing"))
        val ack = ReciprocalSignature.parse(response.getJSONObject("proof"))
        require(ReciprocalProtocol.verify(claim, "ack-$mode", ack, remote)) { "Подпись обратного подключения не подтверждена" }
        currentCoroutineContext().ensureActive()
        if (android.os.SystemClock.elapsedRealtime() - mutualReceivedAt >= 120_000L) return false
        if (mode == "bound") TransferMutualConsent.rememberInbound(context, remote, name, primary, reverseKey)
        else TransferMutualConsent.markExisting(context, remote, primary)
        return true
    }

    suspend fun pair(code: String, name: String) =
        pairRequest(JSONObject().put("code", code).put("name", name), {})

    private suspend fun pairRequest(value: JSONObject, showCode: (String) -> Unit, automatic: Boolean = false) {
        token = ""
        trusted = false
        uploadOnly = false
        mutualChallenge = null
        mutualExpiresAt = 0L
        mutualReceivedAt = 0L
        val quick = if (automatic) 2000 else null
        val pending = api("/pair", "POST", value, quickTimeoutMillis = quick).getString("id")
        require(pending.matches(Regex("[a-f0-9]{64}")))
        repeat(if (automatic) 4 else 120) {
            currentCoroutineContext().ensureActive()
            val result = api("/pair/$pending", quickTimeoutMillis = quick)
            if (!result.isNull("token")) {
                trusted = result.optBoolean("trusted")
                uploadOnly = result.optBoolean("uploadOnly")
                if (trusted && !uploadOnly) {
                    mutualChallenge = result.optString("reciprocalChallenge").takeIf { it.matches(Regex("[a-f0-9]{64}")) }
                    mutualExpiresAt = result.optLong("reciprocalExpiresAt", 0L)
                    mutualReceivedAt = android.os.SystemClock.elapsedRealtime()
                }
                sessionCode = pending.pairCode()
                token = result.getString("token")
                return
            }
            if (!automatic && it == 0) showCode(pending.pairCode())
            delay(if (automatic) 250L else 1000L)
        }
        error(if (automatic) "Не удалось подтвердить доверенное подключение" else "Подключение не подтверждено")
    }
    suspend fun send(item: TransferManager.Shared, checkpoint: suspend () -> Unit = {},
                     onBytes: (Long) -> Unit = {}, beforeCommit: (String) -> Unit = {},
                     progress: (String) -> Unit): TransferReceipt {
        require(item.size == item.file.length() && item.modified == item.file.lastModified()) { "Файл изменился" }
        val key = api("/offer", "POST", JSONObject().put("name", item.name).put("size", item.size).put("sha256", item.hash).put("batch", batch).put("resume", trusted)).getString("id")
        require(key.matches(Regex("[a-f0-9]{64}")))
        var commitAttempted = false
        try {
            var accepted = false
            var offset = 0L
            for (attempt in 0 until 300) {
                currentCoroutineContext().ensureActive()
                val status = api("/upload/$key")
                if (status.getBoolean("accepted")) {
                    offset = status.getLong("offset")
                    require(offset in 0..item.size && (trusted || offset == 0L))
                    accepted = true
                    break
                }
                progress("Подтвердите приём ${item.name} на другом устройстве"); delay(1000)
            }
            check(accepted) { "Время подтверждения истекло" }
            java.nio.file.Files.newByteChannel(item.file.toPath(), java.nio.file.StandardOpenOption.READ,
                java.nio.file.LinkOption.NOFOLLOW_LINKS).use { channel ->
                check(channel.size() == item.size && (!item.canDelete || item.unchanged())) { "Оригинал изменился" }
                channel.position(offset)
                val input = java.nio.channels.Channels.newInputStream(channel)
                onBytes(offset)
                // 4 МиБ — предел сервера: вчетверо меньше запросов, чем блоками по 1 МиБ.
                val buffer = ByteArray(IncomingTransfer.MAX_CHUNK)
                while (offset < item.size) {
                    currentCoroutineContext().ensureActive()
                    checkpoint()
                    check(!item.canDelete || item.unchanged()) { "Оригинал изменился" }
                    val count = input.readChunk(buffer, minOf(buffer.size.toLong(), item.size - offset).toInt())
                    check(count > 0) { "Исходный файл изменился" }
                    val chunk = buffer.copyOf(count)
                    val hash = MessageDigest.getInstance("SHA-256").digest(chunk).joinToString("") { "%02x".format(it) }
                    var acknowledged = false
                    for (attempt in 0..4) {
                        currentCoroutineContext().ensureActive()
                        checkpoint()
                        try {
                            val response = api("/upload/$key", "PUT", bytes = chunk, headers = mapOf("X-Offset" to "$offset", "X-SHA256" to hash))
                            check(response.getLong("offset") == offset + count) { "Неверное подтверждение блока" }
                            acknowledged = true; break
                        } catch (e: Exception) {
                            if (e is CancellationException || e is TransferSessionExpiredException ||
                                e is TransferAuthorizationRequiredException) throw e
                            // Обрыв: блок мог дойти — сверяемся с подтверждённым смещением и при необходимости повторяем.
                            val position = runCatching { api("/upload/$key").getLong("offset") }.getOrNull()
                            if (position == offset + count) { acknowledged = true; break }
                            if (attempt == 4) throw e
                            delay(retryDelay(attempt))
                        }
                    }
                    check(acknowledged); offset += count; onBytes(offset); progress("${item.name}: $offset / ${item.size}")
                }
            }
            checkpoint()
            // Persist the uncertainty marker BEFORE the first irreversible request.
            beforeCommit(key)
            commitAttempted = true
            var mayHaveCommitted = false
            var result: JSONObject? = null
            for (attempt in 0..4) {
                currentCoroutineContext().ensureActive()
                try {
                    result = api("/upload/$key", "POST")
                    mayHaveCommitted = true
                    break
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (e is TransferSessionExpiredException || e is TransferAuthorizationRequiredException) {
                        if (!mayHaveCommitted) {
                            // Definite access rejection BEFORE the first possible commit.
                            commitAttempted = false
                            throw e
                        }
                        throw DeliveryUncertainException(e, key, e is TransferSessionExpiredException)
                    }
                    mayHaveCommitted = true
                    // Reconcile ONLY the original upload ID; repeated POST of that
                    // ID is idempotent on the receiver, a new /offer is not.
                    result = try { api("/upload/$key") }
                        catch (reauth: TransferSessionExpiredException) { throw DeliveryUncertainException(reauth, key, true) }
                        catch (denied: TransferAuthorizationRequiredException) { throw DeliveryUncertainException(denied, key) }
                        catch (_: Exception) { null }
                    if (confirmedDelivery(result, key, item.hash, item.size)) break
                    if (attempt == 4) throw e
                    delay(retryDelay(attempt))
                }
            }
            if (!confirmedDelivery(result, key, item.hash, item.size)) {
                result = try { api("/upload/$key") }
                    catch (e: TransferSessionExpiredException) { throw DeliveryUncertainException(e, key, true) }
                    catch (e: TransferAuthorizationRequiredException) { throw DeliveryUncertainException(e, key) }
                    catch (_: Exception) { null }
            }
            if (!confirmedDelivery(result, key, item.hash, item.size)) throw DeliveryUncertainException(receiptId = key)
            return TransferReceipt(item, key)
        } catch (e: Exception) {
            if (commitAttempted) {
                // In particular, cancellation/disconnect after commit is UNKNOWN,
                // never a retryable failure and never DELETE of a possible receipt.
                throw if (e is DeliveryUncertainException) e else DeliveryUncertainException(e, key, e is TransferSessionExpiredException)
            }
            if ((!trusted || e !is IOException) && e !is TransferAuthorizationRequiredException)
                runCatching { api("/upload/$key", "DELETE") }
            throw e
        }
    }
    /** Positive receipt only. Never create a new offer to test uncertain delivery. */
    internal fun reconcileReceipt(item: TransferManager.Shared, key: String): TransferReceipt? {
        require(key.matches(Regex("[a-f0-9]{64}")))
        val result = try { api("/upload/$key", quickTimeoutMillis = 3500) }
            catch (e: TransferSessionExpiredException) { throw e }
            catch (e: TransferAuthorizationRequiredException) { throw e }
            catch (_: Exception) { return null }
        return if (confirmedDelivery(result, key, item.hash, item.size)) TransferReceipt(item, key) else null
    }
    suspend fun receive(file: JSONObject, manager: TransferManager, progress: (String) -> Unit) {
        val name = file.getString("name"); val size = file.getLong("size")
        val expectedHash = file.getString("sha256")
        val target = manager.history.requireDestination()
        val staging = File(target, ".staging")
        target.mkdirs()
        IncomingTransfer(staging.toPath(), target.toPath(), name, size, expectedHash, target.usableSpace - 64L * 1024 * 1024, true).renameOnConflict().use { receiver ->
            val path = api("/ticket/${file.getString("id")}", "POST").getString("url")
            require(path.matches(Regex("/download/[a-f0-9]{64}")))
            val buffer = ByteArray(1024 * 1024)
            var failures = 0
            do {
                currentCoroutineContext().ensureActive()
                val offset = receiver.offset()
                val c = connection(path, "GET")
                try {
                    if (offset > 0) c.setRequestProperty("Range", "bytes=$offset-")
                    val status = c.responseCode
                    if (status == 429 || status >= 500) throw IOException("Временная ошибка HTTP $status")
                    val partial = status == 206 && offset > 0
                    check(if (partial) c.getHeaderField("Content-Range") == "bytes $offset-${size-1}/$size" &&
                        c.contentLengthLong == size-offset else status == 200 && c.contentLengthLong == size) { "Размер ответа изменился" }
                    c.inputStream.use { input ->
                        // Older peers ignore Range; discard the already verified prefix.
                        if (!partial) {
                            var skip = offset
                            while (skip > 0) {
                                currentCoroutineContext().ensureActive()
                                val n = input.readChunk(buffer, minOf(buffer.size.toLong(),skip).toInt())
                                if (n <= 0) throw EOFException("Соединение оборвалось")
                                skip -= n
                            }
                        }
                        while (receiver.offset() < size) {
                            currentCoroutineContext().ensureActive()
                            val n = input.readChunk(buffer, minOf(buffer.size.toLong(), size-receiver.offset()).toInt())
                            if (n <= 0) throw EOFException("Соединение оборвалось")
                            val chunk = buffer.copyOf(n)
                            val hash = MessageDigest.getInstance("SHA-256").digest(chunk).joinToString("") { "%02x".format(it) }
                            try {
                                receiver.append(receiver.offset(), n, hash, ByteArrayInputStream(chunk))
                            } catch (e: IOException) { throw IllegalStateException("Не удалось записать файл", e) }
                            failures = 0
                            progress("$name: ${receiver.offset()} / $size")
                        }
                    }
                    break
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (++failures > 5) throw e
                    delay(retryDelay(failures - 1))
                } finally { c.disconnect(); active = null }
            } while (true)
            currentCoroutineContext().ensureActive()
            val delivery = manager.deliveries.publish(receiver, size, expectedHash,
                manager.peerSession.connectedName.ifBlank { host })
            val saved = delivery.file.toPath()
            val recorded = delivery.complete(manager::rescan)
            progress(if (recorded) "«${saved.fileName}» — в «Полученных файлах»"
                else "Сохранено: ${saved.fileName} → ${saved.parent}. Не удалось сохранить историю")
        }
    }
}

private fun InputStream.readChunk(buffer: ByteArray, limit: Int): Int {
    var count = 0
    while (count < limit) {
        val n = read(buffer, count, limit - count)
        if (n < 0) break
        if (n == 0) continue
        count += n
    }
    return count
}
private fun InputStream.boundedBytes(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (output.size() < limit) {
        val n = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (n < 0) break
        output.write(buffer, 0, n)
    }
    return output.toByteArray()
}

internal fun retryDelay(attempt: Int): Long = 1000L shl attempt.coerceIn(0, 4)
