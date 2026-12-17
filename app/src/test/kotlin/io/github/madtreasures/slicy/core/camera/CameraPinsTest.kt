package io.github.madtreasures.slicy.core.camera

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.PrinterRepository
import io.github.madtreasures.slicy.core.PrinterStore
import io.github.madtreasures.slicy.core.SavedPrinter
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class CameraPinsTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val preferences get() = app.getSharedPreferences("camera_pins", Context.MODE_PRIVATE)
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val pins get() = CameraPins(app) { key }
    private val serial = "094ABC12345"
    private val other = "039XYZ12345"
    private val fingerprint = "ac04".repeat(16)
    private val replacement = "767b".repeat(16)

    @Test
    fun encryptedPinsSurviveNewInstancesAndCannotBeMovedToAnotherSerial() {
        assertTrue(pins.accept(serial, fingerprint.uppercase()))
        assertEquals(fingerprint, pins.get(serial.lowercase()))
        val ciphertext = preferences.all.values.single() as String
        assertFalse(ciphertext.contains(fingerprint))
        assertTrue(pins.accept(other, replacement))
        assertEquals(replacement, pins.get(other))
        val foreign = preferences.all.entries.single { it.value != ciphertext }.key
        preferences.edit { putString(foreign, ciphertext) }
        assertNull(pins.get(other))
        preferences.edit { putString(foreign, "broken") }
        assertNull(pins.get(other))
        assertEquals(fingerprint, pins.get(serial))
        pins.remove(serial)
        assertNull(pins.get(serial))
    }

    @Test
    fun onlyAFullSha256ForANamedPrinterMayReplaceThePin() {
        assertFalse(pins.accept("", fingerprint))
        assertTrue(pins.accept(serial, fingerprint))
        assertFalse(pins.accept(serial, "z".repeat(64)))
        assertFalse(pins.accept(serial, replacement.dropLast(1)))
        assertFalse(pins.accept(serial, replacement) { false })
        assertEquals(fingerprint, pins.get(serial))
        assertTrue(pins.accept(serial, replacement))
        assertEquals(replacement, pins.get(serial))
        assertEquals(1, preferences.all.size)
    }

    @Test
    fun aLockedKeystoreNeverWritesPlaintextOrLeavesTheOldPinInPlace() {
        val locked = CameraPins(app) { error("Key unavailable") }
        assertTrue(pins.accept(serial, fingerprint))
        assertNull(locked.get(serial))
        assertEquals(fingerprint, pins.get(serial))
        assertTrue(locked.accept(serial, replacement))
        assertTrue(preferences.all.isEmpty())
        assertEquals(replacement, pins.get(serial))
        pins.remove(serial)
        assertNull(locked.get(serial))
    }

    @Test
    fun closingTheDialogOrRemovingAndReAddingThePrinterDuringEncryptionRevokesApproval() {
        var open = true
        val delayed = CameraPins(app) {
            open = false
            key
        }
        assertFalse(delayed.accept(serial, fingerprint) { open })
        assertNull(pins.get(serial))

        pins.keepOnly(listOf(serial))
        val removed = CameraPins(app) {
            pins.keepOnly(emptyList())
            pins.keepOnly(listOf(serial))
            key
        }
        assertFalse(removed.accept(serial, fingerprint))
        assertNull(pins.get(serial))
    }

    @Test
    fun theLastSavedEntryForASerialOwnsItsPinAcrossEditsAndDeletion() {
        val printer = SavedPrinter("a", "", "192.168.1.30", serial, "", pinnedCertificate = replacement)
        val store = PrinterStore(app)
        store.save(listOf(printer))
        pins.accept(serial, fingerprint)
        pins.accept(other, replacement)
        val repository = PrinterRepository(app, Prefs(app), store)
        await { repository.state.value.loaded }
        assertNull(pins.get(other))
        assertEquals(1, preferences.all.size)
        assertEquals(fingerprint, pins.get(serial))
        assertEquals(replacement, repository.state.value.active?.pinnedCertificate)

        repository.save(printer.copy(name = "Workshop", ip = "192.168.1.31"))
        assertEquals(fingerprint, pins.get(serial))
        repository.save(printer.copy(id = "b"))
        repository.delete("b")
        assertEquals(fingerprint, pins.get(serial))
        repository.save(printer.copy(serial = other))
        assertNull(pins.get(serial))
        assertFalse(pins.accept(serial, fingerprint))
        assertTrue(pins.accept(other, fingerprint))
        repository.delete(printer.id)
        assertNull(pins.get(other))
        assertFalse(pins.accept(other, replacement))
        assertTrue(preferences.all.isEmpty())
        await { store.load().isEmpty() }
    }

    private fun await(done: () -> Boolean) {
        val start = System.nanoTime()
        while (!done()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10))
            Thread.sleep(10)
        }
    }
}
