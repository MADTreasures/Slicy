package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.PrinterSession
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Where a printer can be that no longer answers at its address.
 *
 * A network hands out its addresses anew from time to time. The hotspot of an Android phone even
 * chooses another address range at every restart of the phone, so every device in it has another
 * address afterwards. The printer is then still in the same network as the phone: at one of the
 * other addresses of the networks the phone is in. Those are asked, one by one, whether they are
 * the printer ([PrinterSession.isPrinterAt]: the certificate decides, no access code is sent).
 */
internal object PrinterAddresses {
    /** An IPv4 address of the phone, with the length of the prefix of its network. */
    class Own(val address: Inet4Address, val prefixLength: Int)

    /**
     * The addresses to ask: every other address of each network of the phone. Of a network
     * with a prefix shorter than [SHORTEST_PREFIX] bits, which has thousands of addresses, only
     * the 256 around the phone's own address and the 256 around the printer's [last] address.
     */
    fun candidates(own: List<Own>, last: InetAddress?): List<InetAddress> {
        val ownBits = own.map { bits(it.address) }.toSet()
        val lastBits = (last as? Inet4Address)?.let(::bits)
        val result = LinkedHashSet<Int>()
        for (network in own) {
            if (network.prefixLength !in 1..30 || !LanGuard.isLocal(network.address)) continue
            val mask = -1 shl (32 - network.prefixLength)
            val base = bits(network.address) and mask
            val blocks = if (network.prefixLength >= SHORTEST_PREFIX) {
                listOf(base to mask)
            } else {
                // a part of a large network: the surroundings of the phone and of the printer's last address
                val near = listOfNotNull(bits(network.address), lastBits?.takeIf { (it and mask) == base })
                near.map { (it and BLOCK_MASK) to BLOCK_MASK }.distinct()
            }
            for ((start, blockMask) in blocks) {
                for (host in 1 until blockMask.inv()) {
                    val candidate = start or host
                    if (candidate !in ownBits && candidate != lastBits) result.add(candidate)
                }
            }
        }
        // A network that hands out its addresses anew often gives a device the same last number
        // again (the hotspot of an Android phone derives it from the device): those come first.
        val sameEnd = lastBits?.let { it and 0xFF }
        return result.sortedBy { if (it and 0xFF == sameEnd) 0 else 1 }
            .map { InetAddress.getByAddress(byteArrayOf((it ushr 24).toByte(), (it ushr 16).toByte(), (it ushr 8).toByte(), it.toByte())) }
    }

    /** True if [address] lies in one of the networks of [own]: only then can the phone reach it without a router. */
    fun inOwnNetwork(own: List<Own>, address: InetAddress): Boolean {
        if (address !is Inet4Address) return false
        return own.any { network ->
            network.prefixLength in 1..32 && (bits(network.address) xor bits(address)) and (-1 shl (32 - network.prefixLength)) == 0
        }
    }

    /**
     * Asks [candidates] whether they are the printer of [endpoint], many at a time.
     *
     * @param stillWanted asked again and again; the search ends early once it says no
     * @return the address at which the printer answered, or null
     */
    fun find(
        endpoint: PrinterEndpoint,
        candidates: List<InetAddress>,
        stillWanted: () -> Boolean,
        isPrinterAt: (PrinterEndpoint) -> Boolean = { PrinterSession.isPrinterAt(it, CONNECT_TIMEOUT_MS, HANDSHAKE_TIMEOUT_MS) },
    ): String? {
        if (candidates.isEmpty()) return null
        val pool = Executors.newFixedThreadPool(minOf(PARALLEL, candidates.size)) { runnable ->
            Thread(runnable, "slicy-printer-search").apply { isDaemon = true }
        }
        try {
            val answers = ExecutorCompletionService<String?>(pool)
            for (candidate in candidates) {
                answers.submit {
                    val ip = candidate.hostAddress
                    if (ip != null && stillWanted() && isPrinterAt(endpoint.copy(ip = ip))) ip else null
                }
            }
            repeat(candidates.size) {
                // every question ends by itself; the limit only keeps a search from hanging
                val answer = answers.poll(ANSWER_LIMIT_MS, TimeUnit.MILLISECONDS) ?: return null
                runCatching { answer.get() }.getOrNull()?.let { return it }
                if (!stillWanted()) return null
            }
            return null
        } finally {
            pool.shutdownNow()
        }
    }

    private fun bits(address: InetAddress): Int = address.address.fold(0) { all, byte -> (all shl 8) or (byte.toInt() and 0xFF) }

    /** A home network or a hotspot has 254 addresses; a network of up to 1022 is asked completely. */
    const val SHORTEST_PREFIX = 22
    private const val BLOCK_MASK = -1 shl 8
    private const val PARALLEL = 64

    // In a local network a device answers within a moment (a printer whose Wi-Fi saves power
    // takes a few hundred milliseconds), and an address that is not in use never does.
    private const val CONNECT_TIMEOUT_MS = 1_000
    private const val HANDSHAKE_TIMEOUT_MS = 4_000
    private const val ANSWER_LIMIT_MS = 30_000L
}
