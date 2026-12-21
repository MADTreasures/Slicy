package io.github.madtreasures.slicy.printerlink

import java.net.InetAddress
import java.net.Socket

/**
 * Makes the socket of every connection to a printer: MQTT, the control and data connections of
 * the file server, the camera and the certificate probe.
 *
 * A phone can be in several networks at once, and its system sends a socket through the default
 * one unless the socket is bound to another. A Wi-Fi without internet is not the default while
 * mobile data is on, so a plain socket does not reach a printer in that Wi-Fi. Choosing a network
 * needs the phone's system, which this module does not know: the app sets [beforeConnect] and
 * binds the socket there. [LanGuard] and the certificate check apply as before; this only decides
 * which network of the phone carries the connection.
 */
object LanSockets {
    /**
     * Called with every new socket before it connects, and with the printer's address. It may
     * bind the socket to a network; it must not connect or close it. If it throws, the socket it
     * was given is thrown away and the connection is made with an untouched one, exactly as
     * without a hook. The default does nothing.
     *
     * It runs on the thread that opens the connection, and several threads may call it at once.
     */
    @Volatile
    var beforeConnect: (socket: Socket, address: InetAddress) -> Unit = { _, _ -> }

    /** A new, unconnected socket for a connection to [address], after [beforeConnect] has seen it. */
    internal fun create(address: InetAddress): Socket {
        val socket = Socket()
        try {
            beforeConnect(socket, address)
            return socket
        } catch (e: Exception) {
            // A hook that failed may have left this socket half prepared. A fresh one connects
            // exactly as every socket did before there was a hook.
            runCatching { socket.close() }
            return Socket()
        }
    }
}
