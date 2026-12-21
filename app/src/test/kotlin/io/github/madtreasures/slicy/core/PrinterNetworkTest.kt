// the stand-in for the phone's networks is set up with NetworkInfo, which apps are no longer meant to use
@file:Suppress("DEPRECATION")

package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.LanSockets
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.PrinterSession
import io.github.madtreasures.slicy.printerlink.standin.StandInBroker
import io.github.madtreasures.slicy.printerlink.standin.StandInIdentity
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

/** A phone that refuses to bind a socket to a network, as it does while a VPN blocks everything that does not go through it. */
@Implements(Network::class)
class RefusingNetwork : ShadowNetwork() {
    @Implementation
    public override fun bindSocket(socket: Socket) {
        refused.add(socket)
        throw IOException("Binding socket to network $netId failed: EPERM (Operation not permitted)")
    }

    companion object {
        val refused = CopyOnWriteArrayList<Socket>()
    }
}

/**
 * Which network of the phone a connection to a printer is bound to ([PrinterNetwork]): the Wi-Fi
 * or cable network the printer is in, if the phone itself would use another one. In a normal
 * Wi-Fi, with a VPN, and where the phone refuses, the connection is made as it always was.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36], application = Application::class)
class PrinterNetworkTest {
    companion object {
        private const val SERIAL = "094TEST000000001"
        private const val ACCESS_CODE = "12345678"

        // The stand-in for the phone's networks tells them apart by these numbers, and takes
        // the one of the "active" kind for the default network.
        private const val MOBILE = ConnectivityManager.TYPE_MOBILE
        private const val WIFI = ConnectivityManager.TYPE_WIFI
        private const val CABLE = ConnectivityManager.TYPE_ETHERNET
        private const val VPN = ConnectivityManager.TYPE_VPN

        private val identity: StandInIdentity? by lazy { StandInIdentity.create(SERIAL) }
    }

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val manager: ConnectivityManager get() = app.getSystemService(ConnectivityManager::class.java)
    private val closeables = ArrayList<Closeable>()
    private val hookBefore = LanSockets.beforeConnect
    private val printer: InetAddress = InetAddress.getByName("192.168.77.1")

    @Before
    fun setUp() {
        RefusingNetwork.refused.clear()
    }

    @After
    fun tearDown() {
        for (closeable in closeables.reversed()) runCatching { closeable.close() }
        LanSockets.beforeConnect = hookBefore
        LanGuard.allowLoopback = false
    }

    // ------------------------------------------------------------ the phone's networks

    /** A phone without any network; the tests add theirs with [network]. */
    private fun noNetworks() {
        shadowOf(manager).setActiveNetworkInfo(null)
        shadowOf(manager).clearAllNetworks()
    }

    /**
     * Adds a network to the phone.
     * @param own the phone's address in it, with [prefix] bits of subnet; null for a network whose addresses are not known
     * @param default true for the network the phone sends everything through that is not bound to another one
     */
    private fun network(id: Int, vararg transports: Int, own: String? = null, prefix: Int = 24, default: Boolean = false) {
        val shadow = shadowOf(manager)
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, id, 0, true, true)
        shadow.addNetwork(ShadowNetwork.newInstance(id), info)
        if (default) shadow.setActiveNetworkInfo(info)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        for (transport in transports) shadowOf(capabilities).addTransportType(transport)
        // looked up again: making a network the default one puts another object in its place
        shadow.setNetworkCapabilities(phoneNetwork(id), capabilities)
        if (own != null) shadow.setLinkProperties(phoneNetwork(id), link(own, prefix))
    }

    private fun phoneNetwork(id: Int): Network = manager.allNetworks.single { shadowOf(it).netId == id }

    /** The addresses of a network. An app never makes these itself, so the SDK offers it no way to: the long way round. */
    private fun link(own: String, prefix: Int): LinkProperties {
        val address = LinkAddress::class.java.getConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
            .newInstance(InetAddress.getByName(own), prefix)
        val properties = LinkProperties::class.java.getConstructor().newInstance()
        LinkProperties::class.java.getMethod("addLinkAddress", LinkAddress::class.java).invoke(properties, address)
        return properties
    }

    private fun mobileData(default: Boolean) = network(MOBILE, NetworkCapabilities.TRANSPORT_CELLULAR, own = "10.54.1.7", prefix = 30, default = default)

    private fun route(): Int? = PrinterNetwork(app).route(printer)?.let { shadowOf(it).netId }

    private fun boundSockets(): Int = manager.allNetworks.sumOf { shadowOf(it).boundSocketCount() }

    // ------------------------------------------------------------ the subnet

    private fun inSubnet(own: String, prefix: Int, address: String) =
        PrinterNetwork.inSubnet(InetAddress.getByName(own), prefix, InetAddress.getByName(address))

    @Test
    fun addressesOfTheSameSubnetAreToldFromOthers() {
        assertTrue(inSubnet("192.168.77.23", 24, "192.168.77.1"))
        assertFalse(inSubnet("192.168.77.23", 24, "192.168.78.1"))
        assertTrue(inSubnet("192.168.77.23", 16, "192.168.78.1"))
        assertFalse(inSubnet("192.168.77.23", 16, "192.169.77.1"))
        assertTrue(inSubnet("10.1.2.3", 8, "10.200.0.9"))
        assertFalse(inSubnet("10.1.2.3", 8, "11.1.2.3"))
        assertTrue(inSubnet("172.16.0.1", 12, "172.31.255.254"))
        assertFalse(inSubnet("172.16.0.1", 12, "172.32.0.1"))
        assertTrue(inSubnet("192.168.4.1", 30, "192.168.4.2"))
        assertFalse(inSubnet("192.168.4.1", 30, "192.168.4.5"))
        assertTrue(inSubnet("192.168.4.1", 32, "192.168.4.1"))
        assertFalse(inSubnet("192.168.4.1", 32, "192.168.4.2"))
        assertTrue(inSubnet("192.168.4.1", 1, "128.0.0.1"))
        assertFalse(inSubnet("192.168.4.1", 1, "10.0.0.1"))
        // no subnet at all, or not one of IPv4
        assertFalse(inSubnet("192.168.4.1", 0, "192.168.4.2"))
        assertFalse(inSubnet("192.168.4.1", 33, "192.168.4.1"))
        assertFalse(inSubnet("192.168.4.1", -1, "192.168.4.1"))
        assertFalse(inSubnet("fe80::1", 64, "192.168.4.1"))
        assertFalse(inSubnet("192.168.4.1", 24, "fe80::1"))
    }

    // ------------------------------------------------------------ which network

    @Test
    fun wifiWithoutInternetNextToMobileDataIsChosen() {
        // The phone is in the printer's Wi-Fi, but sends everything over the mobile network,
        // because that Wi-Fi does not lead to the internet.
        noNetworks()
        mobileData(default = true)
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "192.168.77.23")
        assertEquals(WIFI, route())
    }

    @Test
    fun inANormalWifiNothingIsChosen() {
        noNetworks()
        mobileData(default = false)
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "192.168.77.23", default = true)
        assertNull(route())
    }

    @Test
    fun wifiOfAnotherSubnetIsNotChosen() {
        // A printer behind a router, or one that is somewhere else: the phone decides as before.
        noNetworks()
        mobileData(default = true)
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "192.168.1.23")
        assertNull(route())
    }

    @Test
    fun cableNetworkWithThePrinterIsChosenNextToAWifiWithoutIt() {
        noNetworks()
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "192.168.1.23", default = true)
        network(CABLE, NetworkCapabilities.TRANSPORT_ETHERNET, own = "192.168.77.9")
        assertEquals(CABLE, route())
    }

    @Test
    fun withAVpnAsTheDefaultNetworkNothingIsChosen() {
        // The VPN may lead to the printer, e.g. into the network at home from somewhere else,
        // where the Wi-Fi of the place happens to have the same addresses.
        noNetworks()
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "192.168.77.23")
        network(VPN, NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI, own = "10.8.0.2", default = true)
        assertNull(route())
    }

    @Test
    fun aVpnIsNeverChosen() {
        // A VPN that is not the default network for this app, with the printer's subnet.
        noNetworks()
        mobileData(default = true)
        network(VPN, NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI, own = "192.168.77.40")
        assertNull(route())
    }

    @Test
    fun aMobileNetworkIsNeverChosen() {
        noNetworks()
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "192.168.1.23", default = true)
        network(MOBILE, NetworkCapabilities.TRANSPORT_CELLULAR, own = "192.168.77.40")
        assertNull(route())
    }

    @Test
    fun wifiWithThePrinterIsChosenWhileThereIsNoDefaultNetwork() {
        noNetworks()
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "192.168.77.23")
        assertNull(manager.activeNetwork)
        assertEquals(WIFI, route())
    }

    @Test
    fun nothingIsChosenWhileTheDefaultNetworkCannotBeLookedAt() {
        // A default network that is just going: the phone names it but tells nothing about it.
        noNetworks()
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "192.168.77.23")
        val going = 5
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.DISCONNECTING, going, 0, true, false)
        shadowOf(manager).addNetwork(ShadowNetwork.newInstance(going), info)
        shadowOf(manager).setActiveNetworkInfo(info)
        assertEquals(going, manager.activeNetwork?.let { shadowOf(it).netId })
        assertNull(manager.getNetworkCapabilities(manager.activeNetwork))
        assertNull(route())
    }

    @Test
    fun nothingIsChosenWhereTheAddressesOfTheNetworksAreNotKnown() {
        // Also the phone of every other test of the app: a mobile network as the default one
        // and a Wi-Fi, neither with addresses.
        assertNull(route())
        noNetworks()
        mobileData(default = true)
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI)
        assertNull(route())
    }

    // ------------------------------------------------------------ binding

    @Test
    fun socketIsBoundToTheNetworkThatWasChosenAndOnlyThen() {
        noNetworks()
        mobileData(default = true)
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "192.168.77.23")
        val network = PrinterNetwork(app)
        Socket().use { socket ->
            network.bind(socket, printer)
            assertTrue(shadowOf(phoneNetwork(WIFI)).isSocketBound(socket))
            assertFalse(shadowOf(phoneNetwork(MOBILE)).isSocketBound(socket))
            assertFalse("binding must leave the connecting to the caller", socket.isConnected)
        }
        // an address the Wi-Fi does not hold
        Socket().use { socket ->
            network.bind(socket, InetAddress.getByName("192.168.1.50"))
            assertEquals(1, boundSockets())
        }
    }

    // ------------------------------------------------------------ connections of the app

    private fun await(what: String, seconds: Long = 30, done: () -> Boolean) {
        val start = System.nanoTime()
        while (!done()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(seconds)) fail("Timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    /**
     * Starts the part of the app that talks to printers, and connects to a stand-in printer on
     * this machine. Returns the stand-in once the app is connected to it.
     */
    private fun connectToAPrinter(): StandInBroker {
        val identity = identity
        assumeTrue("needs the keytool of the JDK to make a certificate for the stand-in printer", identity != null)
        LanGuard.allowLoopback = true
        val broker = StandInBroker(identity!!.context, InetAddress.getByName("127.0.0.1")).also { closeables.add(it) }
        val repository = PrinterRepository(app, Prefs(app), PrinterStore(app))
        await("the list of printers") { repository.state.value.loaded }
        val session = PrinterSession(
            PrinterEndpoint("127.0.0.1", SERIAL, ACCESS_CODE, pinnedCertificate = identity.fingerprint, mqttPort = broker.port),
        ).also { closeables.add(it) }
        session.start()
        await("the connection: ${session.linkState}") { session.linkState is LinkState.Online }
        assertEquals(1, broker.connections.get())
        return broker
    }

    @Test
    fun printerInAWifiWithoutInternetIsReachedThroughThatWifi() {
        noNetworks()
        mobileData(default = true)
        // this machine stands in for the printer's Wi-Fi: 127.0.0.1 is the printer
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "127.0.0.9", prefix = 8)
        connectToAPrinter()
        assertEquals(1, shadowOf(phoneNetwork(WIFI)).boundSocketCount())
        assertEquals(0, shadowOf(phoneNetwork(MOBILE)).boundSocketCount())
    }

    @Test
    fun inANormalWifiTheConnectionIsMadeAsBefore() {
        noNetworks()
        mobileData(default = false)
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "127.0.0.9", prefix = 8, default = true)
        connectToAPrinter()
        assertEquals("no socket is bound to anything", 0, boundSockets())
    }

    @Test
    fun withAVpnTheConnectionIsMadeAsBefore() {
        noNetworks()
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "127.0.0.9", prefix = 8)
        network(VPN, NetworkCapabilities.TRANSPORT_VPN, NetworkCapabilities.TRANSPORT_WIFI, own = "10.8.0.2", default = true)
        connectToAPrinter()
        assertEquals("no socket is bound to anything", 0, boundSockets())
    }

    @Test
    @Config(shadows = [RefusingNetwork::class])
    fun whereThePhoneRefusesToBindTheConnectionIsMadeAsBefore() {
        noNetworks()
        mobileData(default = true)
        network(WIFI, NetworkCapabilities.TRANSPORT_WIFI, own = "127.0.0.9", prefix = 8)
        connectToAPrinter()
        // the app tried, the phone refused, and the connection came about with another socket
        assertEquals(1, RefusingNetwork.refused.size)
        assertFalse(RefusingNetwork.refused[0].isConnected)
        assertTrue(RefusingNetwork.refused[0].isClosed)
    }
}
