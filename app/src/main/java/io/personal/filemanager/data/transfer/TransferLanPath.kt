package io.personal.filemanager.data.transfer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.Inet4Address
import java.net.InetAddress

/** Only directly connected private IPv4 LANs. No Internet/validation requirement.
 * Never bind the process, request a network, or opt out of an active VPN.
 */
internal object TransferLanPath {
    data class Prefix<T>(val network: T, val address: Inet4Address, val length: Int) {
        fun contains(peer: Inet4Address): Boolean {
            if (length !in 1..32) return false
            val a = address.address
            val b = peer.address
            for (i in a.indices) {
                val bits = (length - 8 * i).coerceIn(0, 8)
                if (bits == 0) break
                val mask = (0xff shl (8 - bits)) and 0xff
                if (((a[i].toInt() xor b[i].toInt()) and mask) != 0) return false
            }
            return true
        }
    }

    private fun usable(ip: Inet4Address) = ip.isSiteLocalAddress || ip.isLinkLocalAddress

    /** Ambiguous overlapping LANs without a matching default: leave routing to Android. */
    fun <T> choose(peer: Inet4Address, vpn: Boolean, preferred: T?, prefixes: List<Prefix<T>>): T? {
        if (vpn || !usable(peer)) return null
        val matches = prefixes.filter { it.contains(peer) }
        val longest = matches.maxOfOrNull { it.length } ?: return null
        val candidates = matches.filter { it.length == longest }.map { it.network }.distinct()
        return preferred?.takeIf { it in candidates } ?: candidates.singleOrNull()
    }

    /** Use Android's default routing when the current default LAN already
     * directly reaches the peer, or when VPN routing may apply. Only bind to
     * a distinct available physical LAN that the default cannot address.
     */
    fun <T> chooseOverride(peer: Inet4Address, vpn: Boolean, preferred: T?, prefixes: List<Prefix<T>>): T? {
        if (vpn || !usable(peer)) return null
        if (preferred != null && prefixes.any { it.network == preferred && it.contains(peer) }) return null
        return choose(peer, false, preferred, prefixes)
    }

    fun <T> resolved(addresses: List<InetAddress>, prefixes: List<Prefix<T>>): String? =
        addresses.filterIsInstance<Inet4Address>().firstOrNull { ip ->
            usable(ip) && prefixes.any { it.contains(ip) }
        }?.hostAddress

    fun physical(caps: NetworkCapabilities) =
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
        (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
         caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))

    fun request(): NetworkRequest = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()

    @Suppress("DEPRECATION")
    fun prefixes(cm: ConnectivityManager): List<Prefix<Network>> = cm.allNetworks.flatMap { network ->
        val caps = cm.getNetworkCapabilities(network)
        if (caps == null || !physical(caps)) emptyList()
        else cm.getLinkProperties(network)?.linkAddresses.orEmpty().mapNotNull { address ->
            val ip = address.address as? Inet4Address
            if (ip != null && usable(ip) && address.prefixLength in 1..32)
                Prefix(network, ip, address.prefixLength) else null
        }
    }

    fun hosts(context: Context): List<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val active = cm.activeNetwork
        return prefixes(cm).sortedWith(compareBy<Prefix<Network>> { it.network != active }
            .thenBy { it.address.isLinkLocalAddress }.thenBy { it.address.hostAddress })
            .mapNotNull { it.address.hostAddress }.distinct()
    }

    /** Null means the OS default path, including split-tunnel rules and VPN lockdown. */
    fun network(context: Context?, peer: Inet4Address): Network? {
        if (context == null || !usable(peer)) return null
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val active = cm.activeNetwork
        // VPNs may inherit Wi-Fi/Ethernet transports; never treat one as a physical path.
        val caps = active?.let(cm::getNetworkCapabilities)
        val systemOnly = if (active == null) {
            // A missing default may also mean Android has blocked access
            // under an active VPN. Do not select a physical override then.
            @Suppress("DEPRECATION")
            cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
        } else {
            caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        if (systemOnly) return null
        return chooseOverride(peer, false, active, prefixes(cm))
    }
}
