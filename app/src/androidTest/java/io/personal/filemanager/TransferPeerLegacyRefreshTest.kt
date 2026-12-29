package io.personal.filemanager

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.personal.filemanager.data.transfer.*
import io.personal.filemanager.ui.transfer.transferDeviceRows
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Date
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.security.auth.x500.X500Principal

/** Bounded native protocol/reconnect fixture on ONE disposable Android AVD.
 * Discovered addresses are deterministic synthetic observations, not proof of
 * cross-device multicast, physical Wi-Fi or VPN. All TLS, HTTP and probe
 * operations below use the production client and local HTTPS server. */
@RunWith(AndroidJUnit4::class)
class TransferPeerLegacyRefreshTest {

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        private val prefix = "qa-peer-refresh-" + UUID.randomUUID().toString()
        private val names = mutableSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = synchronized(names) {
            val actual = "$prefix-$name"
            names.add(actual)
            super.getSharedPreferences(actual, mode)
        }
        fun cleanup() = synchronized(names) { names.forEach { super.deleteSharedPreferences(it) } }
    }

    /** Test-only certificate and RSA key, deliberately not the app's fixed
     * transport alias (nor any production signing identity). Explicitly choose
     * this alias so two fixtures cannot accidentally select the same cert from
     * the shared AndroidKeyStore. Reuse one context for both moved endpoints. */
    private class FixtureTls : AutoCloseable {
        private val alias = "qa-peer-refresh-tls-" + UUID.randomUUID().toString()
        val pin: String
        val ssl: SSLContext
        private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

        init {
            try {
                KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                    initialize(KeyGenParameterSpec.Builder(alias,
                        KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY or KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(2048)
                        .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                            KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1,
                            KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE,
                            KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
                        .setCertificateSubject(X500Principal("CN=QA Peer Refresh"))
                        .setCertificateNotBefore(Date(0))
                        .setCertificateNotAfter(Date(4102444800000L))
                        .build())
                    generateKeyPair()
                }
                store.load(null)
                val certificate = store.getCertificate(alias) as X509Certificate
                val privateKey = store.getKey(alias, null) as PrivateKey
                pin = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                    .joinToString(":") { "%02X".format(it) }
                val manager = object : X509ExtendedKeyManager() {
                    private fun server(keyType: String?): String? =
                        alias.takeIf { keyType?.startsWith("RSA", ignoreCase = true) == true }
                    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
                    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
                    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
                        server(keyType)?.let { arrayOf(it) }
                    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = server(keyType)
                    override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?): String? = server(keyType)
                    override fun getCertificateChain(requested: String?): Array<X509Certificate>? =
                        if (requested == alias) arrayOf(certificate) else null
                    override fun getPrivateKey(requested: String?): PrivateKey? =
                        if (requested == alias) privateKey else null
                }
                ssl = SSLContext.getInstance("TLS").apply {
                    init(arrayOf<KeyManager>(manager), null, null)
                }
            } catch (e: Throwable) {
                store.deleteEntry(alias)
                throw e
            }
        }
        override fun close() { store.deleteEntry(alias) }
    }

    private enum class TrustWire { V80, MISSING, MALFORMED, DENIED }
    private enum class PairWire { LEGACY_TOKEN, LEGACY_DENIAL, TYPED_DENIAL }

    /** Exact old JSON shapes for the protocol routes used by this test. All
     * identity/token values are random fixture values, never real pairings.
     * Legacy response intentionally omits later optional grant fields. */
    private class LegacyPeer(host: String, tls: FixtureTls, private val deviceKey: String) : AutoCloseable {
        private val pending = randomKey()
        private val bearer = randomKey()
        private val accepted = AtomicBoolean(false)
        val trustWire = AtomicReference(TrustWire.V80)
        val pairWire = AtomicReference(PairWire.LEGACY_TOKEN)
        val expire = AtomicBoolean(false)
        val requests = AtomicInteger()
        val pairRequests = AtomicInteger()
        val badRequests = AtomicInteger()
        val server = LocalHttpsServer(tls.ssl.serverSocketFactory) { r, out -> handle(r, out) }
        val endpoint = "https://$host:${server.port()}"
        private val worker = Thread({ server.run() }, "qa-peer-refresh-listener").apply {
            isDaemon = true
            start()
        }

        private fun respond(out: OutputStream, status: Int = 200, value: JSONObject = JSONObject()) {
            LocalHttpsServer.reply(out, status, "application/json", value.toString().toByteArray(Charsets.UTF_8))
        }

        private fun requestJson(r: LocalHttpsServer.Request): JSONObject {
            require(r.length in 1L..4096L)
            return JSONObject(r.body.readBytes().toString(Charsets.UTF_8))
        }

        private fun handle(r: LocalHttpsServer.Request, out: OutputStream) {
            requests.incrementAndGet()
            when {
                r.method == "POST" && r.path == "/trust" -> {
                    val request = requestJson(r)
                    when (trustWire.get()) {
                        TrustWire.V80 -> respond(out, value = JSONObject().put("version", 1)
                            .put("authorized", request.optString("deviceKey") == deviceKey))
                        TrustWire.MISSING -> respond(out, 404, JSONObject().put("error", "Не найдено"))
                        TrustWire.MALFORMED -> respond(out, value = JSONObject().put("version", 1).put("authorized", "true"))
                        TrustWire.DENIED -> respond(out, value = JSONObject().put("version", 1).put("authorized", false))
                    }
                }
                r.method == "POST" && r.path == "/pair" -> {
                    pairRequests.incrementAndGet()
                    val request = requestJson(r)
                    if (request.optString("deviceKey") != deviceKey || !request.optBoolean("automatic")) {
                        badRequests.incrementAndGet()
                        respond(out, 403, JSONObject().put("code", "PAIR_REQUIRED"))
                        return
                    }
                    when (pairWire.get()) {
                        PairWire.LEGACY_TOKEN -> {
                            accepted.set(true)
                            respond(out, value = JSONObject().put("id", pending))
                        }
                        PairWire.LEGACY_DENIAL -> respond(out, 400, JSONObject().put("error", "Подключите устройство заново"))
                        PairWire.TYPED_DENIAL -> respond(out, 403, JSONObject()
                            .put("code", "PAIR_REQUIRED").put("error", "Подключите устройство заново"))
                    }
                }
                r.method == "GET" && r.path == "/pair/$pending" && accepted.get() ->
                    respond(out, value = JSONObject().put("token", bearer).put("trusted", true))
                r.method == "GET" && r.path == "/space" -> {
                    if (expire.get()) respond(out, 400, JSONObject().put("error", "Сеанс истёк"))
                    else if (accepted.get() && r.headers["authorization"] == "Bearer $bearer")
                        respond(out, value = JSONObject().put("free", 8192L))
                    else {
                        badRequests.incrementAndGet()
                        respond(out, 401, JSONObject().put("code", "SESSION_EXPIRED"))
                    }
                }
                else -> {
                    badRequests.incrementAndGet()
                    respond(out, 404, JSONObject().put("error", "Unexpected fixture route"))
                }
            }
        }

        // Test a real bearer received from the legacy response without exposing it.
        fun hasToken(client: TransferClient) = client.token == bearer
        override fun close() {
            server.close()
            worker.join(1500)
        }
    }

    private suspend fun statusRound(context: Context, pin: String, old: String, fresh: String, other: String):
            Map<String, PeerProbeResult<TransferPermissionProof>> {
        // Both advertisements have the saved name; neither is authorized by name.
        val targets = deviceStatusProbeTargets(
            listOf(PeerProbeTarget(fresh, pin), PeerProbeTarget(other, pin)),
            listOf(PeerProbeTarget(old, pin)), emptyList())
        val result = linkedMapOf<String, PeerProbeResult<TransferPermissionProof>>()
        probeTrustedEndpoints(
            targets = targets, trustedPins = setOf(pin), parallelism = 3,
            inspect = { TransferClient(it, context = context).inspect(1500) },
            authenticate = { address, proved -> TransferClient(address, proved, context).checkPermission(context) },
            onResult = { result[it.target.address] = it },
        )
        return result
    }

    @Test fun movedKnownPeerAndLegacyWireRemainPinned() = runBlocking(Dispatchers.IO) {
        withTimeout(45_000L) {
            val real = InstrumentationRegistry.getInstrumentation().targetContext
            val fixture = FixtureContext(real)
            try {
                val hosts = TransferLanPath.hosts(real)
                assertTrue("No ordinary physical IPv4 address on the single AVD", hosts.isNotEmpty())
                // Prefer a real alternate physical Network when available; the
                // common active-LAN/default case is also legitimate. No route,
                // permission, Wi-Fi or VPN settings are modified by this test.
                val host = hosts.firstOrNull {
                    TransferLanPath.network(real, InetAddress.getByName(it) as Inet4Address) != null
                } ?: hosts.first()
                val overrideAvailable = TransferLanPath.network(real, InetAddress.getByName(host) as Inet4Address) != null
                Log.i("PeerRefreshFixture", "context path: " + if (overrideAvailable) "physical override" else "system default")
                val deviceKey = randomKey()
                FixtureTls().use { trustedTls ->
                    FixtureTls().use { differentTls ->
                        val pin = trustedTls.pin
                        assertTrue("Fixture certs must be independent", pin != differentTls.pin)
                        fixture.getSharedPreferences("transfer-outbound", Context.MODE_PRIVATE)
                            .edit().putString(pin, deviceKey).commit()
                        val label = "QA Same Friendly Name"
                        fixture.getSharedPreferences("transfer-trusted-certificates", Context.MODE_PRIVATE)
                            .edit().putString(label, pin).commit()
                        LegacyPeer(host, trustedTls, deviceKey).use { old ->
                            LegacyPeer(host, trustedTls, deviceKey).use { fresh ->
                                LegacyPeer(host, differentTls, randomKey()).use { wrong ->
                                    assertTrue("Different fixture ports", setOf(old.endpoint, fresh.endpoint, wrong.endpoint).size == 3)
                                    // Initial trusted endpoint and new listener possess exactly the same cert.
                                    assertTrue(TransferClient(old.endpoint).inspect(1500) == pin)
                                    assertTrue(TransferClient(fresh.endpoint).inspect(1500) == pin)
                                    assertTrue(TransferClient(fresh.endpoint, context = fixture).inspect(1500) == pin)
                                    assertTrue(TransferClient(wrong.endpoint, context = fixture).inspect(1500) == differentTls.pin)
                                    // The saved address is stale, while the discovered address moved.
                                    old.close()
                                    val round = statusRound(fixture, pin, old.endpoint, fresh.endpoint, wrong.endpoint)
                                    assertNull(round[old.endpoint]?.pin)
                                    assertTrue(round[fresh.endpoint]?.pin == pin)
                                    assertEquals(TransferPermissionProof.AUTHORIZED, round[fresh.endpoint]?.authenticated)
                                    assertNull(round[wrong.endpoint]?.pin)
                                    val verified = round.values.mapNotNull { r -> r.pin?.let { r.target.address to it } }.toMap()
                                    val visible = listOf(fresh.endpoint, wrong.endpoint)
                                    val rows = transferDeviceRows(mapOf(label to pin), verified, visible, null, "")
                                    assertEquals(1, rows.size)
                                    assertEquals(fresh.endpoint, rows.single().endpoint)
                                    assertEquals(listOf(wrong.endpoint), visible.filterNot { it in verified })
                                    // A user-triggered retry can refresh the discovery candidate, but not widen the pin.
                                    var refreshed = false
                                    val resolved = findTrustedEndpoint(pin,
                                        candidates = { if (refreshed) listOf(old.endpoint, wrong.endpoint, fresh.endpoint) else listOf(old.endpoint) },
                                        refresh = { refreshed = true },
                                        inspect = { TransferClient(it, context = fixture).inspect(1500) },
                                        timeoutMillis = 5500)
                                    assertTrue(refreshed)
                                    assertEquals(fresh.endpoint, resolved?.address)
                                    // Both default and context-aware TLS clients verify this actual old /trust shape.
                                    assertEquals(TransferPermissionProof.AUTHORIZED, TransferClient(fresh.endpoint, pin).checkPermission(fixture))
                                    val client = TransferClient(fresh.endpoint, pin, fixture)
                                    assertEquals(TransferPermissionProof.AUTHORIZED, client.checkPermission(fixture))
                                    client.pairTrusted(fixture, label, automatic = true) { fail("Unexpected manual approval") }
                                    assertTrue(client.trusted && !client.uploadOnly && !client.supportsReciprocal)
                                    assertTrue("Legacy bearer token must be used unchanged", fresh.hasToken(client))
                                    assertEquals(8192L, client.api("/space").getLong("free"))
                                    // Legacy lack of permission endpoint must not erase the proven identity.
                                    fresh.trustWire.set(TrustWire.MISSING)
                                    val legacy = statusRound(fixture, pin, old.endpoint, fresh.endpoint, wrong.endpoint)
                                    assertTrue(legacy[fresh.endpoint]?.pin == pin)
                                    assertEquals(TransferPermissionProof.UNKNOWN, legacy[fresh.endpoint]?.authenticated)
                                    assertEquals(fresh.endpoint, transferDeviceRows(mapOf(label to pin),
                                        legacy.values.mapNotNull { r -> r.pin?.let { r.target.address to it } }.toMap(),
                                        visible, null, "").single().endpoint)
                                    fresh.trustWire.set(TrustWire.MALFORMED)
                                    assertEquals(TransferPermissionProof.UNKNOWN, client.checkPermission(fixture))
                                    // An explicit old /trust denial is distinguishable from an unknown response.
                                    fresh.trustWire.set(TrustWire.DENIED)
                                    assertEquals(TransferPermissionProof.REVOKED, client.checkPermission(fixture))
                                    fresh.expire.set(true)
                                    assertTrue(runCatching { client.api("/space") }.exceptionOrNull() is TransferSessionExpiredException)
                                    fresh.expire.set(false)
                                    fresh.pairWire.set(PairWire.LEGACY_DENIAL)
                                    val legacyDenied = runCatching { client.pairTrusted(fixture, label, automatic = true) }.exceptionOrNull()
                                    assertTrue(legacyDenied is TransferAuthorizationRequiredException && !legacyDenied.explicitPairRequired)
                                    fresh.pairWire.set(PairWire.TYPED_DENIAL)
                                    val typedDenied = runCatching { client.pairTrusted(fixture, label, automatic = true) }.exceptionOrNull()
                                    assertTrue(typedDenied is TransferAuthorizationRequiredException && typedDenied.explicitPairRequired)
                                    // Same friendly label on a different cert cannot receive any protected request.
                                    assertEquals(TransferPermissionProof.UNKNOWN,
                                        TransferClient(wrong.endpoint, pin, fixture).checkPermission(fixture))
                                    assertEquals(0, wrong.requests.get())
                                    assertEquals(0, wrong.pairRequests.get())
                                    assertEquals(0, fresh.badRequests.get())
                                    assertTrue(fixture.getSharedPreferences("transfer-outbound", Context.MODE_PRIVATE)
                                        .getString(pin, null) == deviceKey)
                                    assertTrue(fixture.getSharedPreferences("transfer-trusted-certificates", Context.MODE_PRIVATE)
                                        .getString(label, null) == pin)
                                }
                            }
                        }
                    }
                }
            } finally { fixture.cleanup() }
        }
    }
}
