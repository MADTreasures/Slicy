package io.github.madtreasures.slicy.printerlink

import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Makes sure that the app only ever talks to devices in the local network.
 *
 * Every connection of this module goes through [resolve]: only IPv4 addresses in the usual
 * notation are accepted - never host names, so no name server is ever asked - and addresses
 * outside the private address ranges are refused.
 */
object LanGuard {
    /** For tests against servers on the same machine. Never enabled by the app. */
    @Volatile
    var allowLoopback = false

    private val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    class NotLocalException(message: String) : IOException(message)

    /** True for private (RFC 1918), link-local and IPv6 unique-local addresses. */
    fun isLocal(address: InetAddress): Boolean {
        if (address.isLoopbackAddress) return allowLoopback
        if (address.isAnyLocalAddress || address.isMulticastAddress) return false
        if (address is Inet4Address) return address.isSiteLocalAddress || address.isLinkLocalAddress
        val bytes = address.address
        if (address.isLinkLocalAddress) return true
        return bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC
    }

    private fun parseIpv4(text: String): ByteArray? {
        val match = ipv4.matchEntire(text) ?: return null
        val parts = match.groupValues.drop(1).map { it.toInt() }
        if (parts.any { it > 255 }) return null
        return ByteArray(4) { parts[it].toByte() }
    }

    /** True if the text is an IPv4 address such as "192.168.1.50" (and not a host name). */
    fun isIpLiteral(host: String): Boolean = parseIpv4(host.trim()) != null

    /**
     * Turns an IPv4 address in text form into an address, without any name lookup.
     * @throws NotLocalException if it is not an IP address or not an address of a local network
     */
    fun resolve(host: String): InetAddress {
        val text = host.trim()
        val bytes = parseIpv4(text) ?: throw NotLocalException("Not an IP address: $text")
        // getByAddress only wraps the four bytes; unlike getByName it can never ask a name server
        val address = InetAddress.getByAddress(bytes)
        if (!isLocal(address)) throw NotLocalException("Not an address in the local network: $text")
        return address
    }
}
