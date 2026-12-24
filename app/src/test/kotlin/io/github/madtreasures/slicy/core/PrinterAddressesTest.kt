package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which addresses are asked for a printer that no longer answers at its own: the other addresses
 * of the networks the phone is in, and nothing outside them.
 */
class PrinterAddressesTest {
    private fun own(address: String, prefix: Int) = PrinterAddresses.Own(InetAddress.getByName(address) as Inet4Address, prefix)

    private fun candidates(own: List<PrinterAddresses.Own>, last: String?) =
        PrinterAddresses.candidates(own, last?.let { InetAddress.getByName(it) }).map { it.hostAddress!! }

    @Test
    fun everyOtherAddressOfAHotspotIsAsked() {
        // the hotspot of an Android phone after a restart: a new range, the printer was at 10.205.39.141
        val asked = candidates(listOf(own("10.118.5.76", 24)), "10.205.39.141")
        assertEquals(253, asked.size)
        assertEquals("the address with the printer's last number comes first", "10.118.5.141", asked[0])
        assertTrue(asked.all { it.startsWith("10.118.5.") })
        assertFalse("the phone itself", "10.118.5.76" in asked)
        assertFalse("the network address", "10.118.5.0" in asked)
        assertFalse("the broadcast address", "10.118.5.255" in asked)
    }

    @Test
    fun theAddressThatDoesNotAnswerIsNotAskedAgain() {
        val asked = candidates(listOf(own("192.168.1.20", 24)), "192.168.1.50")
        assertEquals(252, asked.size)
        assertFalse("192.168.1.50" in asked)
        assertFalse("192.168.1.20" in asked)
    }

    @Test
    fun ofALargeNetworkOnlyTheSurroundingsAreAsked() {
        val asked = candidates(listOf(own("10.0.7.20", 8)), "10.0.9.50")
        assertEquals(253 + 253, asked.size)
        assertTrue(asked.all { it.startsWith("10.0.7.") || it.startsWith("10.0.9.") })

        // the printer's last address lies outside the network: only the surroundings of the phone
        assertEquals(253, candidates(listOf(own("10.0.7.20", 8)), "192.168.1.50").size)
    }

    @Test
    fun aNetworkOfAThousandAddressesIsAskedCompletely() {
        assertEquals(1022 - 1, candidates(listOf(own("172.16.4.9", 22)), null).size)
    }

    @Test
    fun nothingOutsideLocalNetworksIsEverAsked() {
        assertEquals(emptyList<String>(), candidates(listOf(own("8.8.8.8", 24)), "192.168.1.50"))
        assertEquals(emptyList<String>(), candidates(listOf(own("100.64.3.2", 24)), null))
        assertEquals(emptyList<String>(), candidates(emptyList(), "192.168.1.50"))
        // an address without a network around it (a tunnel)
        assertEquals(emptyList<String>(), candidates(listOf(own("192.168.4.1", 32)), null))
        assertEquals(emptyList<String>(), candidates(listOf(own("192.168.4.1", 31)), null))
    }

    @Test
    fun twoNetworksAreBothAskedAndNoAddressTwice() {
        val asked = candidates(listOf(own("192.168.1.20", 24), own("10.118.5.76", 24), own("192.168.1.21", 24)), null)
        assertEquals(asked.size, asked.toSet().size)
        assertEquals(252 + 253, asked.size)
    }

    @Test
    fun addressesOfTheOwnNetworksAreToldFromOthers() {
        val own = listOf(own("10.118.5.76", 24), own("192.168.0.9", 16))
        fun inOwn(address: String) = PrinterAddresses.inOwnNetwork(own, InetAddress.getByName(address))
        assertTrue(inOwn("10.118.5.141"))
        assertTrue(inOwn("192.168.77.3"))
        assertFalse(inOwn("10.205.39.141"))
        assertFalse(inOwn("10.118.6.1"))
        assertFalse(PrinterAddresses.inOwnNetwork(emptyList(), InetAddress.getByName("10.118.5.141")))
    }

    private val endpoint = PrinterEndpoint("192.168.1.50", "094TEST000000001", "12345678")

    @Test
    fun theAddressAtWhichThePrinterAnswersIsFound() {
        val asked = CopyOnWriteArrayList<String>()
        val candidates = PrinterAddresses.candidates(listOf(own("192.168.1.20", 24)), InetAddress.getByName("192.168.1.50"))
        val found = PrinterAddresses.find(endpoint, candidates, stillWanted = { true }) { asking ->
            asked.add(asking.ip)
            // serial number, access code and certificate are those of the printer looked for
            assertEquals(endpoint, asking.copy(ip = endpoint.ip))
            asking.ip == "192.168.1.177"
        }
        assertEquals("192.168.1.177", found)
        assertTrue("192.168.1.177" in asked)
    }

    @Test
    fun whereNothingAnswersNothingIsFound() {
        val asked = CopyOnWriteArrayList<String>()
        val candidates = PrinterAddresses.candidates(listOf(own("192.168.1.20", 24)), null)
        assertNull(PrinterAddresses.find(endpoint, candidates, stillWanted = { true }) { asked.add(it.ip); false })
        assertEquals(candidates.map { it.hostAddress }.toSet(), asked.toSet())
        assertNull(PrinterAddresses.find(endpoint, emptyList(), stillWanted = { true }) { true })
    }

    @Test
    fun aSearchThatIsNotWantedAnyMoreAsksNoFurtherAddress() {
        val asked = CopyOnWriteArrayList<String>()
        val candidates = PrinterAddresses.candidates(listOf(own("192.168.1.20", 24)), null)
        assertNull(PrinterAddresses.find(endpoint, candidates, stillWanted = { false }) { asked.add(it.ip); true })
        assertEquals(emptyList<String>(), asked.toList())
    }
}
