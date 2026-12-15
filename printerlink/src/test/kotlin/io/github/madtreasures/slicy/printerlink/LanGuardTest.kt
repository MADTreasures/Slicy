package io.github.madtreasures.slicy.printerlink

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LanGuardTest {
    @After
    fun reset() {
        LanGuard.allowLoopback = false
    }

    private fun refused(host: String) {
        try {
            LanGuard.resolve(host)
            fail("$host must be refused")
        } catch (e: LanGuard.NotLocalException) {
            // expected
        }
    }

    @Test
    fun privateAddressesAreAccepted() {
        for (ip in listOf("192.168.1.50", "10.0.0.7", "172.16.0.1", "172.31.255.254", "169.254.10.20", " 192.168.178.23 ")) {
            assertEquals(ip.trim(), LanGuard.resolve(ip).hostAddress)
        }
        assertEquals("192.168.1.50", LanGuard.resolve("192.168.001.050").hostAddress)
    }

    @Test
    fun ipv6AddressRanges() {
        fun v6(first: Int, second: Int) = java.net.InetAddress.getByAddress(ByteArray(16).also { it[0] = first.toByte(); it[1] = second.toByte(); it[15] = 1 })
        assertTrue(LanGuard.isLocal(v6(0xFD, 0x12))) // unique local
        assertTrue(LanGuard.isLocal(v6(0xFE, 0x80))) // link local
        assertFalse(LanGuard.isLocal(v6(0x20, 0x01))) // global
        // in text form only IPv4 addresses are taken
        refused("fd12:3456:789a::1")
        refused("fe80::1")
    }

    @Test
    fun publicAddressesAreRefused() {
        for (ip in listOf("8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.1.1", "100.64.0.1", "1.1.1.1", "2001:4860:4860::8888", "0.0.0.0", "224.0.0.1", "255.255.255.255")) {
            refused(ip)
        }
    }

    @Test
    fun hostNamesAreNeverLookedUp() {
        for (name in listOf("printer.local", "example.com", "localhost", "", "192.168.1", "192.168.1.256", "192.168.1.1.", "1921681050", "a:b", "192.168.1.5/24")) {
            assertFalse(name, LanGuard.isIpLiteral(name))
            refused(name)
        }
    }

    @Test
    fun loopbackOnlyForTests() {
        refused("127.0.0.1")
        refused("::1")
        LanGuard.allowLoopback = true
        assertEquals("127.0.0.1", LanGuard.resolve("127.0.0.1").hostAddress)
    }
}
