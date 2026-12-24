package io.github.madtreasures.slicy.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket

/**
 * Chooses the network of the phone for a connection to a printer, where the phone's own choice
 * would miss the printer.
 *
 * A socket goes out through the phone's default network. In a Wi-Fi without internet, with
 * mobile data switched on, that is the mobile network: the printer cannot be reached although
 * the phone is in its Wi-Fi. A connection to it has to be bound to that Wi-Fi.
 *
 * Where the phone's own choice works, nothing changes: a socket is only bound if the printer's
 * address lies in the subnet of a Wi-Fi or cable network of the phone and that network is not
 * the default one. While a VPN is the default network, the choice stays with the phone and the
 * VPN, as it was. A network that the phone itself provides, such as its own hotspot, is never
 * bound to either: the phone reaches the devices in it without that.
 *
 * A bound socket is an addition, not a replacement: [io.github.madtreasures.slicy.printerlink.LanSockets]
 * also tries the phone's own choice if the connection does not come about through the network
 * chosen here.
 */
internal class PrinterNetwork(context: Context) {
    private val connectivity: ConnectivityManager? = context.getSystemService(ConnectivityManager::class.java)

    /**
     * For [io.github.madtreasures.slicy.printerlink.LanSockets.chooseNetwork]: binds [socket],
     * which is not connected yet, to the network that [route] names, and returns whether it
     * names one. Whatever this throws (the phone may refuse to bind) makes the connection come
     * about as without it.
     */
    fun bind(socket: Socket, address: InetAddress): Boolean {
        val network = route(address) ?: return false
        network.bindSocket(socket)
        return true
    }

    /**
     * The network that a connection to [address] has to be bound to, or null if the connection
     * is to be made as ever, through the phone's default network.
     */
    fun route(address: InetAddress): Network? {
        val manager = connectivity ?: return null
        val default = manager.activeNetwork
        if (default != null) {
            // What the default network is cannot be told: the choice stays with the phone.
            val capabilities = manager.getNetworkCapabilities(default) ?: return null
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
        }
        // The list of all networks answers at once. Its replacement, a callback, would report
        // the networks one by one and later; asking the phone for a Wi-Fi would need a
        // permission the app does not have.
        @Suppress("DEPRECATION")
        val withPrinter = manager.allNetworks.filter { holds(manager, it, address) }
        return if (default in withPrinter) null else withPrinter.firstOrNull()
    }

    /** True if [network] is a Wi-Fi or cable network of the phone with [address] in its subnet. */
    @Suppress("WrongConstant") // LOCAL_NETWORK has a name only from Android 16 on
    private fun holds(manager: ConnectivityManager, network: Network, address: InetAddress): Boolean {
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        // A VPN also names the network it runs over as a transport.
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        // The phone's own hotspot can be listed as a network too. Its devices are reached by
        // the phone's own routing; a socket bound to it would gain nothing.
        if (capabilities.hasCapability(LOCAL_NETWORK)) return false
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        ) {
            return false
        }
        val link = manager.getLinkProperties(network) ?: return false
        return link.linkAddresses.any { inSubnet(it.address, it.prefixLength, address) }
    }

    companion object {
        /** NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK, which older versions of Android do not name. */
        private const val LOCAL_NETWORK = 36

        /** True if [address] lies in the IPv4 subnet that [own] has with the first [prefixLength] bits. */
        internal fun inSubnet(own: InetAddress, prefixLength: Int, address: InetAddress): Boolean {
            if (own !is Inet4Address || address !is Inet4Address || prefixLength !in 1..32) return false
            val mask = -1 shl (32 - prefixLength)
            return ((bits(own) xor bits(address)) and mask) == 0
        }

        private fun bits(address: InetAddress): Int = address.address.fold(0) { all, byte -> (all shl 8) or (byte.toInt() and 0xFF) }
    }
}
