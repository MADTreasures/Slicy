package io.github.madtreasures.slicy.printerlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SsdpTest {
    private fun notify(
        location: String = "192.168.1.50",
        usn: String = "094TEST000000001",
        nt: String = "urn:bambulab-com:device:3dprinter:1",
        extra: String = "",
    ) = "NOTIFY * HTTP/1.1\r\n" +
        "HOST: 239.255.255.250:1990\r\n" +
        "Server: UPnP/1.0\r\n" +
        "Location: $location\r\n" +
        "NT: $nt\r\n" +
        "USN: $usn\r\n" +
        "Cache-Control: max-age=1800\r\n" +
        "DevModel.bambu.com: O1D\r\n" +
        "DevName.bambu.com: Werkstatt H2D\r\n" +
        "DevSignal.bambu.com: -48\r\n" +
        "DevConnect.bambu.com: lan\r\n" +
        "DevBind.bambu.com: free\r\n" +
        "DevVersion.bambu.com: 01.02.00.00\r\n" +
        extra +
        "\r\n"

    @Test
    fun announcementOfAnH2d() {
        val printer = Ssdp.parse(notify(), "192.168.1.50")!!
        assertEquals(DiscoveredPrinter("094TEST000000001", "192.168.1.50", "O1D", "Werkstatt H2D", "lan", "01.02.00.00"), printer)
    }

    @Test
    fun searchResponseIsAccepted() {
        val response = "HTTP/1.1 200 OK\r\nST: urn:bambulab-com:device:3dprinter:1\r\nUSN: 094TEST000000001\r\nLocation: 10.0.0.9\r\n\r\n"
        assertEquals("10.0.0.9", Ssdp.parse(response, "10.0.0.9")!!.ip)
    }

    @Test
    fun otherDevicesAreIgnored() {
        assertNull(Ssdp.parse(notify(nt = "urn:schemas-upnp-org:device:MediaRenderer:1"), "192.168.1.50"))
        assertNull(Ssdp.parse("M-SEARCH * HTTP/1.1\r\nST: urn:bambulab-com:device:3dprinter:1\r\n\r\n", "192.168.1.50"))
        assertNull(Ssdp.parse("garbage", "192.168.1.50"))
        assertNull(Ssdp.parse("", "192.168.1.50"))
        assertNull(Ssdp.parse(notify(extra = "NTS: ssdp:byebye\r\n"), "192.168.1.50"))
    }

    @Test
    fun onlyLocalAddressesAreUsed() {
        // an address outside the local network in the packet: the sender's address is used instead
        assertEquals("192.168.1.77", Ssdp.parse(notify(location = "8.8.8.8"), "192.168.1.77")!!.ip)
        assertEquals("192.168.1.77", Ssdp.parse(notify(location = "evil.example.com"), "192.168.1.77")!!.ip)
        assertNull(Ssdp.parse(notify(location = "8.8.8.8"), "8.8.4.4"))
        assertNull(Ssdp.parse(notify(location = "evil.example.com"), null))
        // a URL as location
        assertEquals("192.168.1.50", Ssdp.parse(notify(location = "http://192.168.1.50:80/desc.xml"), null)!!.ip)
    }

    @Test
    fun implausibleSerialNumbersAreRefused() {
        assertNull(Ssdp.parse(notify(usn = ""), "192.168.1.50"))
        assertNull(Ssdp.parse(notify(usn = "../../etc/passwd"), "192.168.1.50"))
        assertNull(Ssdp.parse(notify(usn = "A".repeat(65)), "192.168.1.50"))
        assertEquals("ABC123", Ssdp.parse(notify(usn = "uuid:ABC123"), "192.168.1.50")!!.serial)
    }
}
