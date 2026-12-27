package io.personal.filemanager.data.transfer

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow

/** NSD callbacks are serialized. Legacy resolveService accepts one resolver at
 * a time on many Android versions; never discard all failed parallel resolves. */
@Suppress("DEPRECATION")
class TransferDiscovery(context: Context) {
    data class Peer(val name: String, val address: String)
    val peers = MutableStateFlow<List<Peer>>(emptyList())
    val epoch = MutableStateFlow(0L)
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var listening = false
    private var port: Int? = null
    private var generation = 0L
    private val found = linkedMapOf<String, NsdServiceInfo>()
    private val backlog = linkedMapOf<String, NsdServiceInfo>()
    private val retry = mutableMapOf<String, Int>()
    private var resolving: String? = null
    private var resolveVersion = 0L
    private var lastExplicitRefresh = -5000L
    private var lastForegroundRefresh = -5000L
    private var watching = false
    private val links = mutableMapOf<Network, String>()
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            val signature = linkSignature(properties)
            handler.post {
                if (!watching) return@post
                val old = links.put(network, signature)
                // Also restart after Wi-Fi is restored from an empty link set.
                // An unchanged LinkProperties callback must not churn NSD or proof epochs.
                if (old != signature) networkChanged()
            }
        }
        override fun onLost(network: Network) {
            handler.post { if (watching && links.remove(network) != null) networkChanged() }
        }
    }

    private fun linkSignature(properties: LinkProperties) =
        properties.linkAddresses.map { it.address.hostAddress.orEmpty() }.sorted().joinToString()

    private fun watchNetwork() {
        if (watching) return
        // Seed links already present. The initial callback does not need to
        // restart discovery; a genuinely new/restored Wi-Fi connection does.
        links.clear()
        runCatching {
            for (network in connectivity.allNetworks) {
                val caps = connectivity.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    connectivity.getLinkProperties(network)?.let { links[network] = linkSignature(it) }
                }
            }
        }
        watching = runCatching {
            connectivity.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).build(),
                networkCallback,
            )
        }.isSuccess
    }
    private fun unwatchNetwork() {
        if (!watching) return
        watching = false
        links.clear()
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
    }
    private fun networkChanged() {
        epoch.value++
        clearDiscovery()
        if (listening) startDiscovery()
        port?.let { register(it) }
    }
    private fun register(value: Int, attempt: Int = 0) {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {
                handler.post {
                    if (registration === this) {
                        registration = null
                        if (attempt < 2) handler.postDelayed({ if (port == value && registration == null) register(value, attempt + 1) }, 1000)
                    }
                }
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        registration = listener
        runCatching {
            nsd.registerService(NsdServiceInfo().apply {
                serviceName = "Мои файлы ${android.os.Build.MODEL}"
                serviceType = "_pfmtransfer._tcp."
                setPort(value)
            }, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { registration = null }
    }
    fun advertise(value: Int) {
        handler.post { port = value; watchNetwork(); register(value) }
    }
    fun discover(refreshKnown: Boolean = false) {
        handler.post {
            listening = true
            watchNetwork()
            if (discovery == null) startDiscovery()
            else if (refreshKnown && android.os.SystemClock.elapsedRealtime() - lastForegroundRefresh >= 2000) {
                lastForegroundRefresh = android.os.SystemClock.elapsedRealtime()
                // Foreground re-resolve, without dropping a live proof or advertisement.
                found.forEach { (name, info) -> if (name != resolving) backlog[name] = info }
                resolveNext()
            }
        }
    }

    /** At most one explicit discovery restart within two seconds, only on
     * an unavailable saved LAN endpoint. Keep our receiver advertisement. */
    fun refreshAfterStale() {
        handler.post {
            val now = android.os.SystemClock.elapsedRealtime()
            listening = true
            watchNetwork()
            if (discovery == null) startDiscovery()
            else if (now - lastExplicitRefresh >= 2000L) {
                lastExplicitRefresh = now
                epoch.value++
                clearDiscovery()
                startDiscovery()
            }
        }
    }
    private fun startDiscovery() {
        if (!listening || discovery != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                handler.post {
                    if (discovery === this) {
                        discovery = null
                        handler.postDelayed({ if (listening && discovery == null) startDiscovery() }, 1000)
                    }
                }
            }
            override fun onStopDiscoveryFailed(type: String, error: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {
                handler.post {
                    if (discovery !== this) return@post
                    found.remove(info.serviceName)
                    backlog.remove(info.serviceName)
                    retry.remove(info.serviceName)
                    peers.value = peers.value.filterNot { it.name == info.serviceName }
                }
            }
            override fun onServiceFound(info: NsdServiceInfo) {
                handler.post {
                    val name = info.serviceName
                    if (discovery !== this || found.size >= 32 && name !in found) return@post
                    found[name] = info
                    if (resolving != name) backlog[name] = info
                    resolveNext()
                }
            }
        }
        discovery = listener
        runCatching { nsd.discoverServices("_pfmtransfer._tcp.", NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { discovery = null }
    }
    private fun resolveNext() {
        if (resolving != null || discovery == null || backlog.isEmpty()) return
        val (name, info) = backlog.entries.first()
        backlog.remove(name)
        resolving = name
        val g = generation
        val v = ++resolveVersion
        fun done(data: NsdServiceInfo?) {
            handler.post {
                if (generation != g || resolving != name || resolveVersion != v) return@post
                resolving = null
                if (name in found) {
                    val host = data?.host?.hostAddress
                    if (data != null && host != null && ':' !in host && data.port in 1..65535) {
                        retry.remove(name)
                        peers.value = (peers.value.filterNot { it.name == name } + Peer(name, "https://$host:${data.port}")).take(32)
                    } else if ((retry[name] ?: 0) < 2) {
                        retry[name] = (retry[name] ?: 0) + 1
                        handler.postDelayed({
                            if (generation == g && name in found && resolving != name) {
                                backlog[name] = found.getValue(name)
                                resolveNext()
                            }
                        }, 500)
                    }
                }
                resolveNext()
            }
        }
        runCatching {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, code: Int) = done(null)
                override fun onServiceResolved(info: NsdServiceInfo) = done(info)
            })
        }.onFailure { done(null) }
        handler.postDelayed({ if (generation == g && resolving == name && resolveVersion == v) done(null) }, 3000)
    }
    private fun clearDiscovery() {
        generation++
        val old = discovery
        discovery = null
        old?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        found.clear()
        backlog.clear()
        retry.clear()
        resolving = null
        peers.value = emptyList()
    }
    fun stopDiscovery() {
        handler.post {
            listening = false
            clearDiscovery()
            epoch.value++
            if (port == null) unwatchNetwork()
        }
    }
    fun stop() {
        handler.post {
            port = null
            registration?.let { runCatching { nsd.unregisterService(it) } }
            registration = null
            listening = false
            clearDiscovery()
            unwatchNetwork()
            epoch.value++
        }
    }
}
