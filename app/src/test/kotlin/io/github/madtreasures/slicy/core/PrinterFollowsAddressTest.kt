package io.github.madtreasures.slicy.core

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.printerlink.DiscoveredPrinter
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.standin.StandInBroker
import io.github.madtreasures.slicy.printerlink.standin.StandInIdentity
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A printer that has got another address is found again by itself. The hotspot of an Android
 * phone gives every device a new address after each restart of the phone; the app used to keep
 * asking the old one for good ("Der Drucker antwortet unter 10.205.39.141 nicht").
 *
 * The stand-in printer listens at 127.0.0.2 only. The app has it saved at 127.0.0.1, where
 * nothing answers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PrinterFollowsAddressTest {
    companion object {
        private const val SERIAL = "094TEST000000001"
        private const val ACCESS_CODE = "12345678"
        private const val OLD = "127.0.0.1"
        private const val NEW = "127.0.0.2"

        private val identity: StandInIdentity? by lazy { StandInIdentity.create(SERIAL) }
    }

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val closeables = ArrayList<Closeable>()
    private lateinit var broker: StandInBroker
    private lateinit var repository: PrinterRepository

    @Before
    fun setUp() {
        assumeTrue("needs the keytool of the JDK to make a certificate for the stand-in printer", identity != null)
        LanGuard.allowLoopback = true
        broker = StandInBroker(identity!!.context, InetAddress.getByName(NEW)).also { closeables.add(it) }
        repository = PrinterRepository(app, Prefs(app), PrinterStore(app))
        repository.endpointOf = { it.toEndpoint().copy(mqttPort = broker.port) }
        repository.ownAddressesOf = { emptyList() }
        await("the list of printers") { repository.state.value.loaded }
        repository.setVisible(true)
    }

    @After
    fun tearDown() {
        if (::repository.isInitialized) {
            repository.setVisible(false)
            repository.state.value.active?.let { repository.delete(it.id) }
        }
        for (closeable in closeables.reversed()) runCatching { closeable.close() }
        LanGuard.allowLoopback = false
    }

    private fun await(what: String, seconds: Long = 60, done: () -> Boolean) {
        val start = System.nanoTime()
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(seconds)) fail("Timed out waiting for $what. Link: ${repository.state.value.link}")
            Thread.sleep(10)
        }
    }

    private fun printer(ip: String, pinned: String? = identity!!.fingerprint) =
        SavedPrinter(id = "p1", name = "3DP-094-589", ip = ip, serial = SERIAL, accessCode = ACCESS_CODE, model = "O1D", pinnedCertificate = pinned)

    private fun announcement(serial: String, ip: String) = DiscoveredPrinter(serial, ip, "O1D", "3DP-094-589", "lan", "01.02.00.00")

    private fun unreachable(): Boolean = (repository.state.value.link as? LinkState.Offline)?.problem == LinkProblem.UNREACHABLE

    private fun online(): Boolean = repository.state.value.link is LinkState.Online

    private fun savedAddress(): String? = repository.state.value.active?.ip

    @Test
    fun aPrinterThatAnnouncesItselfAtANewAddressIsFollowed() {
        repository.save(printer(OLD))
        await("the old address not to answer") { unreachable() }

        repository.announced(announcement(SERIAL, NEW))

        await("the printer at its new address") { savedAddress() == NEW && online() }
        assertEquals(1, repository.state.value.printers.size)
        assertEquals("only the address changes", printer(NEW), repository.state.value.active)
        // and it is kept: the app finds the printer at once the next time
        val again = PrinterStore(app).load().single()
        assertEquals(NEW, again.ip)
    }

    @Test
    fun aPrinterThatDoesNotAnnounceItselfIsFoundByAskingTheAddressesOfTheNetwork() {
        // the phone is 127.0.0.4 in a network of six addresses
        repository.ownAddressesOf = { listOf(PrinterAddresses.Own(InetAddress.getByName("127.0.0.4") as Inet4Address, 29)) }
        repository.save(printer(OLD))

        await("the printer at its new address") { savedAddress() == NEW && online() }
    }

    @Test
    fun aPrinterInANetworkThatHasChangedCompletelyIsFoundToo() {
        // the saved address lies outside the phone's network, as after a restart of a hotspot
        repository.ownAddressesOf = { listOf(PrinterAddresses.Own(InetAddress.getByName("127.0.0.4") as Inet4Address, 29)) }
        repository.save(printer("127.0.9.141"))

        await("the printer at its new address") { savedAddress() == NEW && online() }
    }

    @Test
    fun aDeviceThatCannotShowThePrintersCertificateIsNotTakenForIt() {
        // the app knows the printer by another certificate than the one the device at 127.0.0.2 shows
        repository.save(printer(OLD, pinned = "ab".repeat(32)))
        await("the old address not to answer") { unreachable() }
        val before = broker.connections.get()

        repository.announced(announcement(SERIAL, NEW))

        await("the device to be asked for its certificate") { broker.connections.get() > before }
        Thread.sleep(500)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(OLD, savedAddress())
        assertEquals("no login was sent, and with it no access code", 0, broker.count(StandInBroker.CONNECT))
    }

    @Test
    fun theAnnouncementOfAnotherPrinterChangesNothing() {
        repository.save(printer(OLD))
        await("the old address not to answer") { unreachable() }

        repository.announced(announcement("094TEST000000007", NEW))

        Thread.sleep(500)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(OLD, savedAddress())
        assertEquals("the other printer was not even asked", 0, broker.connections.get())
    }

    @Test
    fun aPrinterThatAnswersAtItsAddressIsNotLookedFor() {
        repository.ownAddressesOf = { fail("asked for the networks although the printer answers"); emptyList() }
        repository.save(printer(NEW))
        await("the connection") { online() }
        val connections = broker.connections.get()

        // someone in the network claims to be this printer at another address
        repository.announced(announcement(SERIAL, "127.0.0.3"))

        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(NEW, savedAddress())
        assertTrue(online())
        assertEquals(connections, broker.connections.get())
    }
}
