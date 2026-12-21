package io.github.madtreasures.slicy.core

import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * On which network interfaces of the phone printers are searched for
 * ([PrinterRepository.searchesOn]): on those of the local network, and not on the interface of
 * a tunnel, although Linux gives that one the same properties but one (a VPN's "tun0" is up,
 * takes multicast and usually has a private address).
 */
class PrinterSearchInterfacesTest {
    private fun inet(vararg texts: String): List<InetAddress> = texts.map { InetAddress.getByName(it) }

    /** An interface that is up and takes multicast, as all the ones that count do. */
    private fun searched(pointToPoint: Boolean = false, vararg addresses: String): Boolean =
        PrinterRepository.searchesOn(up = true, loopback = false, multicast = true, pointToPoint = pointToPoint, addresses = inet(*addresses))

    @Test
    fun theTunnelOfAVpnIsLeftOut() {
        // tun0 of a VPN: POINTOPOINT, MULTICAST, NOARP, UP
        assertFalse(searched(pointToPoint = true, "10.8.0.2"))
        assertFalse(searched(pointToPoint = true, "172.16.0.2", "fe80::1"))
        assertFalse(searched(pointToPoint = true, "192.168.200.6"))
        // only being a tunnel keeps it out: the same without that is an adapter of the local network
        assertTrue(searched(pointToPoint = false, "10.8.0.2"))
    }

    @Test
    fun theAdaptersOfTheLocalNetworkAreSearched() {
        // Wi-Fi, with the IPv6 address every interface has
        assertTrue(searched(pointToPoint = false, "fe80::a00:27ff:fe4e:66a1", "192.168.1.5"))
        // cable
        assertTrue(searched(pointToPoint = false, "10.0.0.17"))
        assertTrue(searched(pointToPoint = false, "172.20.3.4"))
        // USB network adapter
        assertTrue(searched(pointToPoint = false, "192.168.42.129"))
        // the phone's own hotspot, with the printer as its guest
        assertTrue(searched(pointToPoint = false, "192.168.43.1"))
        // a cable straight to the printer, without anyone who hands out addresses
        assertTrue(searched(pointToPoint = false, "169.254.17.3"))
    }

    @Test
    fun anInterfaceWithoutAnAddressOfALocalNetworkIsLeftOut() {
        // mobile data and the like: a public address, or the shared address of a provider
        assertFalse(searched(pointToPoint = false, "203.0.113.7"))
        assertFalse(searched(pointToPoint = false, "100.72.4.9"))
        // IPv6 only
        assertFalse(searched(pointToPoint = false, "fe80::1", "fd00::5"))
        assertFalse(searched(pointToPoint = false))
    }

    @Test
    fun anInterfaceThatIsDownOrTakesNoMulticastOrIsTheLoopbackIsLeftOut() {
        val local = inet("192.168.1.5")
        assertTrue(PrinterRepository.searchesOn(up = true, loopback = false, multicast = true, pointToPoint = false, addresses = local))
        assertFalse(PrinterRepository.searchesOn(up = false, loopback = false, multicast = true, pointToPoint = false, addresses = local))
        assertFalse(PrinterRepository.searchesOn(up = true, loopback = true, multicast = true, pointToPoint = false, addresses = local))
        assertFalse(PrinterRepository.searchesOn(up = true, loopback = false, multicast = false, pointToPoint = false, addresses = local))
    }
}
