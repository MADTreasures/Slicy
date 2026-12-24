package io.github.madtreasures.slicy.printerlink

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Makes every connection to a printer: MQTT, the control and data connections of the file
 * server, the camera, the certificate probe and the search for a printer that has moved.
 *
 * A phone can be in several networks at once, and its system sends a socket through the default
 * one unless the socket is bound to another. A Wi-Fi without internet is not the default while
 * mobile data is on, so a plain socket does not reach a printer in that Wi-Fi. Choosing a network
 * needs the phone's system, which this module does not know: the app sets [chooseNetwork] and
 * binds the socket there. [LanGuard] and the certificate check apply as before; this only decides
 * which network of the phone carries the connection.
 *
 * A chosen network is only ever an addition. If the connection does not come about through it,
 * it is made as the phone itself would make it, which is how every connection was made before
 * there was a choice: no choice can keep the app from a printer that the phone reaches.
 */
object LanSockets {
    /**
     * Called with every new socket before it connects, and with the printer's address. It may
     * bind the socket to a network of the phone, and returns whether it did; it must not connect
     * or close the socket. If it throws, the socket it was given is thrown away and the
     * connection is made with an untouched one, exactly as without a hook. The default leaves
     * the choice to the phone.
     *
     * It runs on the thread that opens the connection, and several threads may call it at once.
     */
    @Volatile
    var chooseNetwork: (socket: Socket, address: InetAddress) -> Boolean = { _, _ -> false }

    /**
     * How long a connection through a chosen network is given before the phone's own choice is
     * tried next to it. In a local network a connection is there within this time, so the
     * second way is normally never taken. Shorter in tests.
     */
    @Volatile
    internal var headStartMs = HEAD_START_MS

    /** Makes the sockets; tests put sockets of their own here. */
    @Volatile
    internal var newSocket: () -> Socket = { Socket() }

    // Addresses that were last reached by the phone's own choice although a network was chosen:
    // there both ways are tried at once, so that no connection waits for the head start.
    private val reachedByOwnChoice = ConcurrentHashMap.newKeySet<InetAddress>()

    /**
     * Connects to [port] of the printer at [address] and returns the connected socket.
     *
     * @param onSocket is shown every socket before it connects (there are two if a network was
     *        chosen and the connection did not come about through it at once): closing them from
     *        another thread ends the attempt
     * @throws IOException if the connection does not come about. If it was tried both ways, this
     *         is the failure in the chosen network, and the other one is attached to it.
     */
    internal fun connect(address: InetAddress, port: Int, timeoutMs: Int, onSocket: (Socket) -> Unit = {}): Socket {
        val target = InetSocketAddress(address, port)
        val shown = newSocket()
        val chosen = try {
            chooseNetwork(shown, address)
        } catch (e: Exception) {
            // A hook that failed may have left this socket half prepared. A fresh one connects
            // exactly as every socket did before there was a hook.
            runCatching { shown.close() }
            return connected(newSocket(), target, timeoutMs, onSocket)
        }
        return if (chosen) connectedEitherWay(shown, target, timeoutMs, onSocket) else connected(shown, target, timeoutMs, onSocket)
    }

    private fun connected(socket: Socket, target: InetSocketAddress, timeoutMs: Int, onSocket: (Socket) -> Unit): Socket {
        try {
            onSocket(socket)
            socket.connect(target, timeoutMs)
            return socket
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    /**
     * Connects [bound], which the hook has bound to a network, and next to it, after the head
     * start or as soon as [bound] has failed, a socket that the phone routes itself. The first
     * of the two that is connected is the connection; the other one is closed.
     */
    private fun connectedEitherWay(bound: Socket, target: InetSocketAddress, timeoutMs: Int, onSocket: (Socket) -> Unit): Socket {
        val address = target.address
        val winner = AtomicReference<Socket?>(null)
        try {
            onSocket(bound)
        } catch (e: Exception) {
            runCatching { bound.close() }
            throw e
        }
        val chosen = Attempt(bound, target, timeoutMs, winner)
        chosen.start()
        if (address !in reachedByOwnChoice) chosen.await(minOf(timeoutMs.toLong(), headStartMs))
        if (winner.get() === bound) {
            reachedByOwnChoice.remove(address)
            return bound
        }

        val own = try {
            newSocket()
        } catch (e: Exception) {
            runCatching { bound.close() }
            throw e
        }
        chosen.rival = own
        var ownFailure: Exception? = null
        if (winner.get() == null) {
            try {
                onSocket(own)
                own.connect(target, timeoutMs)
            } catch (e: Exception) {
                ownFailure = e
            }
            if (ownFailure == null && winner.compareAndSet(null, own)) {
                runCatching { bound.close() }
                reachedByOwnChoice.add(address)
                return own
            }
        }
        // The chosen network has won meanwhile, or the phone's own choice has failed: then the
        // chosen network has the rest of its time.
        runCatching { own.close() }
        chosen.await(timeoutMs + GRACE_MS)
        if (winner.get() === bound) {
            reachedByOwnChoice.remove(address)
            return bound
        }
        runCatching { bound.close() }
        val failure = chosen.failure ?: ownFailure ?: IOException("The connection did not come about")
        if (ownFailure != null && ownFailure !== failure) failure.addSuppressed(ownFailure)
        throw failure
    }

    /** Connects a socket on a thread of its own, so that a second way can be tried meanwhile. */
    private class Attempt(
        private val socket: Socket,
        private val target: InetSocketAddress,
        private val timeoutMs: Int,
        private val winner: AtomicReference<Socket?>,
    ) {
        private val ended = CountDownLatch(1)

        @Volatile
        var failure: Exception? = null
            private set

        /** The socket of the other way, once there is one: it is closed if this one wins. */
        @Volatile
        var rival: Socket? = null

        fun start() {
            Thread({
                try {
                    socket.connect(target, timeoutMs)
                    if (winner.compareAndSet(null, socket)) rival?.let { other -> runCatching { other.close() } } else runCatching { socket.close() }
                } catch (e: Exception) {
                    failure = e
                    runCatching { socket.close() }
                } finally {
                    ended.countDown()
                }
            }, "slicy-connect").apply {
                isDaemon = true
                start()
            }
        }

        /**
         * Waits until the attempt has ended, at most [ms]. Like a connect, the wait does not end
         * because the thread is interrupted; the interruption is kept for what comes after it.
         */
        fun await(ms: Long) {
            val deadline = System.nanoTime() + ms * 1_000_000
            var interrupted = false
            while (true) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) break
                try {
                    if (ended.await(remaining, TimeUnit.NANOSECONDS)) break
                } catch (e: InterruptedException) {
                    interrupted = true
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    /** Forgets by which way addresses were reached, for tests that tell the two ways apart. */
    internal fun forgetWays() = reachedByOwnChoice.clear()

    /** What the system said about a failed connection, with what it said about the second way if both were tried. */
    fun describe(failure: Throwable): String {
        val first = failure.message ?: failure.javaClass.simpleName
        val other = failure.suppressed.firstOrNull() ?: return first
        return first + " | the phone's own route: " + (other.message ?: other.javaClass.simpleName)
    }

    internal const val HEAD_START_MS = 1_500L
    private const val GRACE_MS = 2_000L
}
