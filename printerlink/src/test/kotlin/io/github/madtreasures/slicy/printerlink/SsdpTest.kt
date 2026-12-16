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

    // ---- all printer families ----

    @Test
    fun everyKnownModelIsNamed() {
        for (model in PrinterModels.all) {
            // a later header line replaces the model of the packet above
            val printer = Ssdp.parse(notify(usn = model.serialPrefix + "00A000000001", extra = "DevModel.bambu.com: ${model.code}\r\n"), "192.168.1.50")!!
            assertEquals(model.code, printer.model)
            assertEquals(model.name, printer.modelName)
            assertEquals(model, printer.modelInfo)
            assertEquals(model.name, PrinterModels.bySerial(printer.serial)!!.name)
        }
        assertEquals(17, PrinterModels.all.size)
        assertEquals("Bambu Lab H2D", Ssdp.parse(notify(), "192.168.1.50")!!.modelName)
        assertEquals("Bambu Lab A1 mini", Ssdp.parse(notify(extra = "DevModel.bambu.com: n1\r\n"), "192.168.1.50")!!.modelName)
    }

    @Test
    fun announcementOfAPrinterInCloudMode() {
        val packet = "NOTIFY * HTTP/1.1\r\n" +
            "Host: 239.255.255.250:1990\r\n" +
            "Location: 192.168.1.61\r\n" +
            "NT: urn:bambulab-com:device:3dprinter:1\r\n" +
            "NTS: ssdp:alive\r\n" +
            "USN: 03900A000000002\r\n" +
            "DevModel.bambu.com: N2S\r\n" +
            "DevName.bambu.com: A1 im Keller\r\n" +
            "DevConnect.bambu.com: cloud\r\n" +
            "DevVersion.bambu.com: 01.05.00.00\r\n\r\n"
        val printer = Ssdp.parse(packet, "192.168.1.61")!!
        assertEquals(DiscoveredPrinter("03900A000000002", "192.168.1.61", "N2S", "A1 im Keller", "cloud", "01.05.00.00"), printer)
        assertEquals("Bambu Lab A1", printer.modelName)
        assertEquals(PrinterSeries.A1, printer.modelInfo.series)
        assertEquals(CameraKind.JPEG_STREAM, printer.modelInfo.camera)
    }

    @Test
    fun unknownModelCodeIsShownAsItIs() {
        // a code that is not in the table, from a printer whose serial number does not tell the model either
        val future = Ssdp.parse(notify(usn = "ZZZ00A000000001", extra = "DevModel.bambu.com: Q9Z\r\n"), "192.168.1.50")!!
        assertEquals("Q9Z", future.model)
        assertEquals("Q9Z", future.modelName)
        assertEquals(false, future.modelInfo.known)
        assertEquals(1, future.modelInfo.nozzleCount)
        assertEquals("Bambu Lab Q9Z", future.modelInfo.name)

        // no model at all
        val bare = Ssdp.parse("NOTIFY * HTTP/1.1\r\nNT: urn:bambulab-com:device:3dprinter:1\r\nUSN: ABC123\r\nLocation: 192.168.1.50\r\n\r\n", null)!!
        assertEquals("", bare.model)
        assertEquals("", bare.modelName)
        assertEquals(false, bare.modelInfo.known)

        // nothing that could disturb a screen or a file gets through
        val long = Ssdp.parse(notify(extra = "DevModel.bambu.com: " + "X".repeat(100) + "\r\n"), "192.168.1.50")!!
        assertEquals(24, long.model.length)
        val odd = Ssdp.parse(notify(extra = "DevModel.bambu.com: N\u0007\u001B7\r\n"), "192.168.1.50")!!
        assertEquals("N7", odd.model)
        assertEquals("Bambu Lab P2S", odd.modelName)
    }

    @Test
    fun theX1AnnounceTheTypeOfTheirDescription() {
        // "printer_type" in BL-P001.json and BL-P002.json; Bambu Studio maps these back to the model
        val carbon = Ssdp.parse(notify(usn = "00M00A000000001", extra = "DevModel.bambu.com: 3DPrinter-X1-Carbon\r\n"), "192.168.1.50")!!
        assertEquals("3DPrinter-X1-Carbon", carbon.model)
        assertEquals("Bambu Lab X1 Carbon", carbon.modelName)
        assertEquals("BL-P001", carbon.modelInfo.code)
        val x1 = Ssdp.parse(notify(usn = "00W00A000000001", extra = "DevModel.bambu.com: 3DPrinter-X1\r\n"), "192.168.1.50")!!
        assertEquals("Bambu Lab X1", x1.modelName)
        assertEquals("BL-P002", x1.modelInfo.code)
        // the code alone is enough
        val other = Ssdp.parse(notify(usn = "ZZZ00A000000001", extra = "DevModel.bambu.com: 3DPrinter-X1-Carbon\r\n"), "192.168.1.50")!!
        assertEquals("BL-P001", other.modelInfo.code)
    }

    @Test
    fun serialNumberTellsTheModelWhenTheCodeIsUnknown() {
        val printer = Ssdp.parse(notify(usn = "00M00A000000001", extra = "DevModel.bambu.com: Q9Z\r\n"), "192.168.1.50")!!
        assertEquals("Q9Z", printer.model)
        assertEquals("BL-P001", printer.modelInfo.code)
        assertEquals("Bambu Lab X1 Carbon", printer.modelName)
        assertEquals(StorageKind.SD_CARD, printer.modelInfo.storage)
        // a session for this printer, given the announced code, decides the same way
        val endpoint = PrinterEndpoint(ip = printer.ip, serial = printer.serial, accessCode = "12345678", model = printer.model)
        PrinterSession(endpoint).use { assertEquals("BL-P001", it.capabilities.model.code) }
    }
}
