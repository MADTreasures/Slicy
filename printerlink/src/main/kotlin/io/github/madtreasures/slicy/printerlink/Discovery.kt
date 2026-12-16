package io.github.madtreasures.slicy.printerlink

import java.io.Closeable
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets

/** A printer that announced itself in the local network. */
data class DiscoveredPrinter(
    val serial: String,
    val ip: String,
    /** Model code, e.g. "O1D" for the H2D. */
    val model: String,
    val name: String,
    /** "lan" or "cloud": how the printer is currently set up. */
    val connectType: String,
    val firmware: String,
) {
    /**
     * Product name of the model, e.g. "Bambu Lab H2D"; the model code itself if neither the code
     * nor the serial number tells a known model.
     */
    val modelName: String get() = modelInfo.let { if (it.known) it.name else PrinterModels.displayName(model) }

    /**
     * What is known about the model: by its code, else by the serial number (see
     * [PrinterModels.resolve]); the generic description if neither is known.
     */
    val modelInfo: PrinterModel get() = PrinterModels.resolve(model, serial)
}

/** Bambu Lab's variant of SSDP: printers announce themselves with NOTIFY packets on UDP port 2021. */
object Ssdp {
    const val PORT = 2021
    const val GROUP = "239.255.255.250"
    const val URN = "urn:bambulab-com:device:3dprinter:1"

    val searchRequest: ByteArray = (
        "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: $GROUP:$PORT\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 3\r\n" +
            "ST: $URN\r\n\r\n"
        ).toByteArray(StandardCharsets.US_ASCII)

    /**
     * Parses an announcement (NOTIFY) or a search response.
     * @param sourceIp address the packet came from; used when the packet carries no usable address
     * @return null if the packet is not from a Bambu Lab printer in the local network
     */
    fun parse(packet: String, sourceIp: String?): DiscoveredPrinter? {
        val lines = packet.split("\r\n", "\n")
        if (lines.isEmpty()) return null
        val first = lines[0].trim()
        val isNotify = first.startsWith("NOTIFY ", ignoreCase = true)
        val isResponse = first.startsWith("HTTP/", ignoreCase = true) && first.contains(" 200")
        if (!isNotify && !isResponse) return null

        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val type = headers["nt"] ?: headers["st"] ?: return null
        if (!type.equals(URN, ignoreCase = true)) return null
        if (headers["nts"]?.equals("ssdp:byebye", ignoreCase = true) == true) return null

        val serial = (headers["usn"] ?: return null).removePrefix("uuid:").trim()
        if (serial.isEmpty() || serial.length > 64 || !serial.all { it.isLetterOrDigit() || it == '-' || it == '_' }) return null

        val ip = sequenceOf(locationHost(headers["location"]), sourceIp)
            .filterNotNull()
            .firstOrNull { candidate -> runCatching { LanGuard.resolve(candidate) }.isSuccess }
            ?: return null

        return DiscoveredPrinter(
            serial = serial,
            ip = ip,
            model = clean(headers["devmodel.bambu.com"].orEmpty()).take(24),
            name = clean(headers["devname.bambu.com"].orEmpty()),
            connectType = headers["devconnect.bambu.com"].orEmpty().lowercase(),
            firmware = clean(headers["devversion.bambu.com"].orEmpty()),
        )
    }

    // "Location" is normally the bare IPv4 address, but accept a URL as well.
    private fun locationHost(location: String?): String? {
        if (location.isNullOrBlank()) return null
        var text = location.trim()
        val scheme = text.indexOf("://")
        if (scheme >= 0) text = text.substring(scheme + 3)
        text = text.substringBefore('/')
        if (text.count { it == ':' } == 1) text = text.substringBefore(':')
        return text.ifEmpty { null }
    }

    private fun clean(text: String): String = text.filter { !it.isISOControl() }.take(80)
}

/**
 * Listens for printer announcements until closed.
 *
 * On Android the caller has to hold a WifiManager.MulticastLock while this is running,
 * otherwise the Wi-Fi chip filters the broadcast packets.
 */
class PrinterDiscovery(
    private val interfaces: List<NetworkInterface> = emptyList(),
    private val onPrinter: (DiscoveredPrinter) -> Unit,
) : Closeable {
    @Volatile
    private var socket: MulticastSocket? = null

    @Volatile
    private var closed = false
    private var thread: Thread? = null

    /** @throws java.io.IOException if the port cannot be opened */
    fun start() {
        val s = MulticastSocket(null)
        try {
            s.reuseAddress = true
            s.bind(InetSocketAddress(Ssdp.PORT))
            s.broadcast = true
            s.soTimeout = 3000
        } catch (e: Exception) {
            s.close()
            throw e
        }
        val group = InetSocketAddress(InetAddress.getByName(Ssdp.GROUP), Ssdp.PORT)
        for (nif in interfaces) {
            // Announcements are sent as broadcasts; joining the group is only an extra.
            runCatching { s.joinGroup(group, nif) }
        }
        socket = s
        thread = Thread({ run(s, group) }, "slicy-discovery").apply {
            isDaemon = true
            start()
        }
    }

    private fun run(s: MulticastSocket, group: InetSocketAddress) {
        val buffer = ByteArray(2048)
        var lastSearch = 0L
        while (!closed) {
            val now = System.nanoTime() / 1_000_000
            if (now - lastSearch >= 3000) {
                lastSearch = now
                for (nif in interfaces) {
                    runCatching {
                        s.networkInterface = nif
                        s.send(DatagramPacket(Ssdp.searchRequest, Ssdp.searchRequest.size, group))
                    }
                }
            }
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                s.receive(packet)
                val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                val printer = Ssdp.parse(text, packet.address?.hostAddress) ?: continue
                runCatching { onPrinter(printer) }
            } catch (e: SocketTimeoutException) {
                // time to send the next search request
            } catch (e: SocketException) {
                if (closed) return
                runCatching { Thread.sleep(500) }
            } catch (e: Exception) {
                if (closed) return
            }
        }
    }

    override fun close() {
        closed = true
        socket?.close()
        thread?.interrupt()
    }
}
