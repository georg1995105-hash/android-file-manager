package io.personal.filemanager.data.transfer

import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class TransferLanPathTest {
    private fun v4(value: String) = InetAddress.getByName(value) as Inet4Address
    private fun net(name: String, ip: String, length: Int) = TransferLanPath.Prefix(name, v4(ip), length)
    private val wifi = net("wifi", "192.168.10.65", 26)
    private val ether = net("ethernet", "10.0.0.4", 24)

    @Test fun physicalPeerWithoutDefaultInternetAndPrefixBoundaries() {
        val links = listOf(wifi, ether)
        assertEquals("wifi", TransferLanPath.choose(v4("192.168.10.126"), false, "cellular", links))
        assertEquals("ethernet", TransferLanPath.choose(v4("10.0.0.55"), false, "wifi", links))
        assertNull(TransferLanPath.choose(v4("192.168.10.128"), false, "wifi", links))
        assertFalse(net("bad", "10.0.0.4", 0).contains(v4("192.168.1.1")))
    }

    @Test fun vpnNeverReturnsPhysicalOverrideAndReconnectReevaluates() {
        val host = v4("192.168.10.66")
        assertNull(TransferLanPath.choose(host, true, "vpn", listOf(wifi)))
        assertNull(TransferLanPath.choose(host, false, "ethernet", listOf(ether)))
        assertEquals("wifi", TransferLanPath.choose(host, false, "wifi", listOf(wifi)))
        // A newly attached network with an overlapping prefix must not win by enumeration order.
        val other = net("ethernet", "192.168.10.67", 26)
        assertNull(TransferLanPath.choose(host, false, "cellular", listOf(other, wifi)))
        assertEquals("wifi", TransferLanPath.choose(host, false, "wifi", listOf(other, wifi)))
        assertEquals("wifi", TransferLanPath.choose(host, false, "ethernet",
            listOf(net("ethernet", "192.168.10.4", 24), wifi)))
    }

    @Test fun dualStackUsesDirectIPv4NotFirstResultOrOffLinkAddress() {
        val v6 = InetAddress.getByName("2001:db8::1")
        val direct = v4("192.168.10.68")
        val unrelated = v4("10.99.0.2")
        assertEquals("192.168.10.68", TransferLanPath.resolved(listOf(v6, unrelated, direct), listOf(wifi)))
        assertNull(TransferLanPath.resolved(listOf(v6, unrelated), listOf(wifi)))
        assertNull(TransferLanPath.resolved(listOf(direct), listOf(ether)))
    }

    @Test fun matchingDefaultLanStaysOnAndroidRouting() {
        val peer = v4("192.168.10.66")
        val alternateNarrower = net("ethernet", "192.168.10.67", 28)
        // Do not change the default merely because a different physical LAN
        // has a more-specific overlapping prefix.
        assertNull(TransferLanPath.chooseOverride(peer, false, "wifi", listOf(wifi, alternateNarrower)))
        assertNull(TransferLanPath.chooseOverride(peer, false, "wifi", listOf(wifi)))
    }

    @Test fun overrideOnlyForOtherReachablePhysicalLanAndNeverVpn() {
        val peer = v4("192.168.10.66")
        assertEquals("wifi", TransferLanPath.chooseOverride(peer, false, "cellular", listOf(wifi)))
        assertEquals("wifi", TransferLanPath.chooseOverride(peer, false, "ethernet", listOf(wifi, ether)))
        // Local LAN may be usable even without an Internet/default network.
        assertEquals("wifi", TransferLanPath.chooseOverride(peer, false, null, listOf(wifi)))
        assertNull(TransferLanPath.chooseOverride(peer, true, "vpn", listOf(wifi)))
        assertNull(TransferLanPath.chooseOverride(peer, true, null, listOf(wifi)))
        assertNull(TransferLanPath.chooseOverride(peer, false, "ethernet", listOf(ether)))
        assertNull(TransferLanPath.chooseOverride(peer, false, "cellular",
            listOf(wifi, net("other", "192.168.10.67", 26))))
    }
}
