package io.personal.filemanager.data.transfer

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

class TrustedPeerProbeTest {
    private val known = (0..31).joinToString(":") { "%02X".format(it) }
    private val otherKnown = (32..63).joinToString(":") { "%02X".format(it) }
    private val unknown = (64..95).joinToString(":") { "%02X".format(it) }
    private fun address(i: Int) = "https://192.168.77." + i + ":40000"

    @Test fun anOldDeviceWithTheSameNameDoesNotHideTheNewPinnedDevice() = runBlocking {
        val tv = address(1)
        val untrusted = address(2)
        val targets = deviceStatusProbeTargets(
            listOf(PeerProbeTarget(tv, known), PeerProbeTarget(untrusted)),
            listOf(PeerProbeTarget(tv, otherKnown)), emptyList(),
        )
        val results = mutableListOf<PeerProbeResult<String>>()
        probeTrustedEndpoints(targets, setOf(known, otherKnown),
            inspect = { if (it == tv) otherKnown else unknown },
            authenticate = { _, pin -> pin },
            onResult = { results.add(it) })
        assertEquals(listOf(tv, untrusted), targets.map { it.address })
        assertEquals(listOf(otherKnown), results.mapNotNull { it.authenticated })
    }

    @Test fun staleEndpointRefreshAcceptsOnlySavedCertificate() = runBlocking {
        val stale=address(1);val wrong=address(2);val replacement=address(3)
        var available=listOf(stale,wrong)
        var refreshed=0
        val found=findTrustedEndpoint(known,{available},{refreshed++;available=listOf(wrong,replacement)},
            inspect={it->when(it){wrong->unknown;replacement->known;else->null}},timeoutMillis=1500)
        assertEquals(replacement,found?.address)
        assertEquals(known,found?.expectedPin)
        assertEquals(1,refreshed)
        assertNull(findTrustedEndpoint(known,{listOf(wrong)},{},inspect={unknown},timeoutMillis=400))
    }

    /**
     * Same ordered fixture, no real network in this scheduler test. One fast
     * known identity completes; the rest block on a controlled barrier, so
     * correctness does not depend on clock resolution or CPU load.
     */
    private class BarrierProbe(val fast: String, val known: String, val unrelated: String) {
        val fastDone = CompletableDeferred<Unit>()
        val slowEntered = CompletableDeferred<Unit>()
        val parallelEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        suspend fun inspect(address: String): String? {
            val count = active.incrementAndGet()
            maximum.updateAndGet { maxOf(it, count) }
            if (count >= 2) parallelEntered.complete(Unit)
            try {
                if (address == fast) {
                    fastDone.complete(Unit)
                    return known
                }
                slowEntered.complete(Unit)
                release.await()
                return unrelated
            } finally {
                active.decrementAndGet()
            }
        }
    }

    /**
     * Replay only the old scheduling barrier from ff3b4df1
     * TransferPeerPanel.kt 217–231: chunked(3), awaitAll in each chunk,
     * publish the aggregate only after all chunks. The production new
     * scheduler below is NOT copied into the test.
     */
    private suspend fun oldBarrier(
        targets: List<PeerProbeTarget>,
        trusted: String,
        inspect: suspend (String) -> String?,
    ): Map<String, String> = coroutineScope {
        val checked = linkedMapOf<String, String>()
        for (batch in targets.chunked(3)) {
            val hits = batch.map { candidate ->
                async { inspect(candidate.address)?.takeIf { it == trusted }?.let { candidate.address to it } }
            }.awaitAll().filterNotNull()
            checked.putAll(hits)
        }
        checked
    }

    @Test fun sameFixtureKnownIdentityPublishesBeforeUnrelatedStallsInsteadOfFinalBarrier() = runBlocking {
        val targets = (1..9).map { PeerProbeTarget(address(it)) }
        val fast = targets.first().address

        val old = BarrierProbe(fast, known, unknown)
        val oldPublished = CompletableDeferred<Map<String, String>>()
        val oldJob = launch {
            oldPublished.complete(oldBarrier(targets, known, old::inspect))
        }
        try {
            withTimeout(3_000) { old.fastDone.await(); old.slowEntered.await(); old.parallelEntered.await() }
            assertFalse("Old batching hides even the fast known endpoint until all blocked probes finish",
                oldPublished.isCompleted)
        } finally {
            old.release.complete(Unit)
        }
        withTimeout(3_000) { oldJob.join() }
        assertEquals(mapOf(fast to known), oldPublished.await())
        assertTrue(old.maximum.get() in 2..3)

        val fresh = BarrierProbe(fast, known, unknown)
        val results = ConcurrentLinkedQueue<PeerProbeResult<String>>()
        val knownPublished = CompletableDeferred<PeerProbeResult<String>>()
        val calls = ConcurrentLinkedQueue<String>()
        val newJob = launch {
            probeTrustedEndpoints<String>(
                targets = targets, trustedPins = setOf(known), parallelism = 4,
                inspect = fresh::inspect,
                authenticate = { endpoint, pin ->
                    assertEquals(known, pin)
                    calls.add(endpoint)
                    "authorized:$endpoint"
                },
                onResult = { result ->
                    results.add(result)
                    if (result.target.address == fast && result.authenticated != null) knownPublished.complete(result)
                },
            )
        }
        try {
            val first = withTimeout(3_000) { knownPublished.await() }
            withTimeout(3_000) { fresh.slowEntered.await(); fresh.parallelEntered.await() }
            assertEquals(known, first.pin)
            assertEquals("authorized:$fast", first.authenticated)
            assertFalse("New scheduler must not wait for unrelated blocked probes", newJob.isCompleted)
            assertTrue("Parallelism must be bounded and genuinely parallel", fresh.maximum.get() in 2..4)
        } finally {
            fresh.release.complete(Unit)
        }
        withTimeout(3_000) { newJob.join() }
        assertEquals(targets.map { it.address }.toSet(), results.map { it.target.address }.toSet())
        assertEquals(targets.size, results.size)
        assertEquals(listOf(fast), calls.toList())
        assertEquals(1, results.count { it.authenticated != null })
    }

    @Test fun currentEndpointPinNotNameDeterminesTrustedAuthenticationAndFailuresStayUnapproved() = runBlocking {
        val oldOffline = address(1)
        val newAddress = address(2)
        val sameNameWrongPin = address(3)
        val unrelated = address(4)
        val duplicate = newAddress
        val inspectError = address(5)
        val authDenied = address(6)
        val authError = address(7)
        val malformed = address(8)
        val discoveredKnown = address(9)
        val targets = listOf(
            PeerProbeTarget(oldOffline, known), PeerProbeTarget(newAddress, known),
            // Even another trusted identity cannot replace this endpoint's expected pin.
            PeerProbeTarget(sameNameWrongPin, known), PeerProbeTarget(unrelated),
            PeerProbeTarget(duplicate, known), PeerProbeTarget(inspectError, known),
            PeerProbeTarget(authDenied, known), PeerProbeTarget(authError, known),
            PeerProbeTarget(malformed), PeerProbeTarget(discoveredKnown),
        )
        val inspections = ConcurrentLinkedQueue<String>()
        val authCalls = ConcurrentLinkedQueue<Pair<String, String>>()
        val results = ConcurrentLinkedQueue<PeerProbeResult<String>>()
        probeTrustedEndpoints<String>(
            targets = targets, trustedPins = setOf(known, otherKnown.replace(":", "").lowercase()),
            parallelism = 4,
            inspect = { endpoint ->
                inspections.add(endpoint)
                when (endpoint) {
                    oldOffline -> null
                    newAddress -> known.replace(":", "").lowercase()
                    sameNameWrongPin -> otherKnown
                    unrelated -> unknown
                    inspectError -> throw IOException("Controlled unavailable endpoint")
                    authDenied, authError -> known
                    malformed -> "not-a-public-fingerprint"
                    discoveredKnown -> otherKnown.lowercase()
                    else -> error("Unexpected endpoint")
                }
            },
            authenticate = { endpoint, pin ->
                authCalls.add(endpoint to pin)
                when (endpoint) {
                    authDenied -> null
                    authError -> throw IOException("Controlled authorization failure")
                    else -> "authorized:$endpoint"
                }
            },
            onResult = { results.add(it) },
        )
        assertEquals(targets.map { it.address }.toSet(), inspections.toSet())
        assertEquals(1, inspections.count { it == duplicate })
        assertEquals(inspections.size, results.size)
        assertEquals(setOf(newAddress, authDenied, authError, discoveredKnown), authCalls.map { it.first }.toSet())
        assertFalse(authCalls.any { it.first == sameNameWrongPin || it.first == unrelated || it.first == oldOffline })
        val byAddress = results.associateBy { it.target.address }
        assertEquals(known, byAddress.getValue(newAddress).pin)
        assertEquals(otherKnown, byAddress.getValue(discoveredKnown).pin)
        assertEquals("authorized:$newAddress", byAddress.getValue(newAddress).authenticated)
        assertEquals("authorized:$discoveredKnown", byAddress.getValue(discoveredKnown).authenticated)
        for (endpoint in listOf(oldOffline, sameNameWrongPin, unrelated, inspectError, authDenied, authError, malformed))
            assertNull("Must not be authenticated: $endpoint", byAddress.getValue(endpoint).authenticated)
    }

    @Test fun cancellingOldDiscoveryEpochCannotPublishLateOrAuthenticate() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val exited = CompletableDeferred<Unit>()
        val results = ConcurrentLinkedQueue<PeerProbeResult<String>>()
        val authCalls = AtomicInteger()
        val job = launch {
            probeTrustedEndpoints<String>(
                targets = listOf(PeerProbeTarget(address(1), known)), trustedPins = setOf(known),
                inspect = {
                    entered.complete(Unit)
                    try { awaitCancellation() } finally { exited.complete(Unit) }
                },
                authenticate = { _, _ -> authCalls.incrementAndGet(); "unexpected" },
                onResult = { results.add(it) },
            )
        }
        withTimeout(3_000) { entered.await() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertTrue(exited.isCompleted)
        assertEquals(0, authCalls.get())
        assertTrue(results.isEmpty())
    }

    @Test fun cancellationExceptionIsNotAnOfflineResult() = runBlocking {
        val results = ConcurrentLinkedQueue<PeerProbeResult<String>>()
        var cancelled = false
        try {
            probeTrustedEndpoints<String>(
                targets = listOf(PeerProbeTarget(address(1), known)), trustedPins = setOf(known),
                inspect = { throw CancellationException("Controlled old-generation cancellation") },
                authenticate = { _, _ -> error("Cancelled inspection must not authenticate") },
                onResult = { results.add(it) },
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("Cancellation must escape the probe, not become a failed endpoint callback", cancelled)
        assertTrue(results.isEmpty())
    }

    private class TlsEndpoint(ssl: SSLContext) : Closeable {
        private val server = ssl.serverSocketFactory.createServerSocket(
            0, 8, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        val address = "https://127.0.0.1:" + server.localPort
        private val connection = AtomicReference<Socket?>()
        private val handshake = CountDownLatch(1)
        private val failure = AtomicReference<Throwable?>()
        private val worker = thread(isDaemon = true, name = "pfm-qa-loopback-tls") {
            try {
                (server.accept() as SSLSocket).use { peer ->
                    connection.set(peer)
                    peer.soTimeout = 3_000
                    peer.startHandshake()
                    handshake.countDown()
                }
            } catch (error: Throwable) {
                if (!server.isClosed) failure.set(error)
            } finally {
                connection.set(null)
            }
        }
        fun assertHandshake() {
            assertTrue("Actual loopback TLS handshake did not finish: " + failure.get(), handshake.await(2, TimeUnit.SECONDS))
            assertNull(failure.get())
        }
        override fun close() {
            server.close()
            connection.getAndSet(null)?.close()
            worker.join(2_000)
            assertFalse("Loopback TLS worker leaked", worker.isAlive)
        }
    }

    /** Accept actual TCP but never return a TLS response until teardown. */
    private class StalledEndpoint : Closeable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val address = "https://127.0.0.1:" + server.localPort
        private val connection = AtomicReference<Socket?>()
        val accepted = CountDownLatch(1)
        private val release = CountDownLatch(1)
        private val worker = thread(isDaemon = true, name = "pfm-qa-loopback-stall") {
            try {
                server.accept().use { peer ->
                    connection.set(peer)
                    accepted.countDown()
                    release.await()
                }
            } catch (_: IOException) {
                // Normal test teardown closes the disposable listener/socket.
            } finally {
                connection.set(null)
            }
        }
        override fun close() {
            release.countDown()
            server.close()
            connection.getAndSet(null)?.close()
            worker.join(2_000)
            assertFalse("Loopback TCP worker leaked", worker.isAlive)
        }
    }

    @Test fun actualLoopbackCertificateAtNewPortAndStalledHandshakeUseBoundedInspection() {
        // No production signing/TLS keys, no external traffic, no extra dependency.
        // Generate a disposable test-only cert under the test runner's temporary
        // directory using its existing JDK. Never commit a private test key.
        val keytool = Path.of(System.getProperty("java.home"), "bin",
            if (System.getProperty("os.name").startsWith("Windows", true)) "keytool.exe" else "keytool")
        assumeTrue("Actual TLS fixture requires the JDK keytool", Files.isRegularFile(keytool))
        val temp = Files.createTempDirectory("pfm-qa-loopback-")
        val keyfile = temp.resolve("disposable.p12")
        val password = "disposable-loopback-qa"
        try {
            val process = ProcessBuilder(
                keytool.toString(), "-genkeypair", "-alias", "qa", "-keyalg", "EC",
                "-groupname", "secp256r1", "-dname", "CN=Disposable Loopback QA",
                "-validity", "2", "-storetype", "PKCS12", "-keystore", keyfile.toString(),
                "-storepass", password, "-keypass", password, "-noprompt",
            ).redirectErrorStream(true).start()
            if (!process.waitFor(8, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                fail("Disposable TLS certificate generation timed out")
            }
            assertEquals("Disposable keytool failed: " + process.inputStream.bufferedReader().use { it.readText() }, 0, process.exitValue())
            val store = KeyStore.getInstance("PKCS12")
            Files.newInputStream(keyfile).use { store.load(it, password.toCharArray()) }
            val keyManager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            keyManager.init(store, password.toCharArray())
            val ssl = SSLContext.getInstance("TLS").apply { init(keyManager.keyManagers, null, null) }
            val pin = MessageDigest.getInstance("SHA-256").digest(store.getCertificate("qa").encoded)
                .joinToString(":") { "%02X".format(it) }
            TlsEndpoint(ssl).use { previous ->
                TlsEndpoint(ssl).use { moved ->
                    StalledEndpoint().use { stalled ->
                        assertNotEquals(previous.address, moved.address)
                        val results = ConcurrentLinkedQueue<PeerProbeResult<String>>()
                        val auth = ConcurrentLinkedQueue<String>()
                        val failures = ConcurrentHashMap<String, Throwable>()
                        val elapsed = ConcurrentHashMap<String, Long>()
                        runBlocking {
                            withTimeout(6_000) {
                                probeTrustedEndpoints<String>(
                                    targets = listOf(PeerProbeTarget(previous.address, pin),
                                        PeerProbeTarget(stalled.address, pin), PeerProbeTarget(moved.address, pin)),
                                    trustedPins = setOf(pin), parallelism = 3,
                                    inspect = { addr -> withContext(Dispatchers.IO) {
                                        val begin = System.nanoTime()
                                        try {
                                            TransferClient(addr).inspect(timeoutMillis = if (addr == stalled.address) 650 else 2_500)
                                        } catch (error: Exception) {
                                            failures[addr] = error
                                            throw error
                                        } finally {
                                            elapsed[addr] = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin)
                                        }
                                    } },
                                    // Sentinel callback verifies actual pin gating only:
                                    // no pair request, no authorization bypass, no upload.
                                    authenticate = { addr, observed ->
                                        assertEquals(pin, observed)
                                        auth.add(addr)
                                        "verified:$addr"
                                    },
                                    onResult = { results.add(it) },
                                )
                            }
                        }
                        previous.assertHandshake()
                        moved.assertHandshake()
                        assertTrue("Stalled fixture must accept a real TCP connection", stalled.accepted.await(1, TimeUnit.SECONDS))
                        assertNotNull("Stalled TLS inspect must fail, not produce a fingerprint", failures[stalled.address])
                        assertTrue("Actual stalled inspect exceeded its bounded test budget: " + elapsed,
                            (elapsed[stalled.address] ?: Long.MAX_VALUE) < 3_500)
                        val byAddress = results.associateBy { it.target.address }
                        assertEquals(pin, byAddress.getValue(previous.address).pin)
                        assertEquals(pin, byAddress.getValue(moved.address).pin)
                        assertNull(byAddress.getValue(stalled.address).authenticated)
                        assertEquals(setOf(previous.address, moved.address), auth.toSet())
                        println("Disposable localhost TLS inspect durations (ms), NOT phone/network performance: " + elapsed)
                    }
                }
            }
        } finally {
            assertTrue("Disposable TLS fixture directory was not removed", temp.toFile().deleteRecursively())
        }
    }
}
