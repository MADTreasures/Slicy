package io.github.madtreasures.slicy.core

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.journey.PrinterTestKeys
import io.github.madtreasures.slicy.printerlink.PrinterModels
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PrinterStoreTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val file get() = File(context.filesDir, "printers.json")
    private val printer = SavedPrinter("one", "", "192.168.10.25", "094ABC12345", "test-code", "O1D")
    private val legacy = "p:" + Base64.getEncoder().encodeToString(printer.accessCode.toByteArray())

    @After
    fun removeTestProvider() = PrinterTestKeys.uninstall()

    private fun storedCode() = Json.parseToJsonElement(file.readText()).jsonObject.getValue("printers")
        .jsonArray.first().jsonObject.getValue("code").jsonPrimitive.content

    private fun seedLegacy() {
        file.writeText(
            """{"printers":[{"id":"one","ip":"192.168.10.25","serial":"094ABC12345","model":"O1D","code":"$legacy"}]}""",
        )
    }

    @Test
    fun everyKnownModelAndItsAliasesHaveANameAndReachTheSession() {
        for (model in PrinterModels.all) {
            val found = printer.copy(model = model.code)
            assertEquals(model.shortName, modelName(model.code))
            assertEquals(model.shortName, found.title)
            assertEquals(model.shortName, PrinterModels.find(found.toEndpoint().model)?.shortName)
            val manual = found.copy(model = "", serial = model.serialPrefix + "12345")
            assertEquals(model.shortName, manual.title)
            assertEquals(model.shortName, PrinterModels.find(manual.toEndpoint().model)?.shortName)
        }
        assertEquals("X1 Carbon", modelName("3DPrinter-X1-Carbon"))
        assertEquals("H2D", modelName("O1D-V2"))
        assertEquals("A1", printer.copy(model = "", product = "Bambu Lab A1").resolvedModel.shortName)
        assertEquals("N1", printer.withProduct("Bambu Lab A1 mini").toEndpoint().model)
        assertEquals("N1", printer.copy(model = "").withProduct("Bambu Lab A1 mini").toEndpoint().model)
        assertEquals("H2D", printer.copy(model = "NEW").resolvedModel.shortName)
        assertFalse(printer.copy(model = "NEW", serial = "ZZZ123").resolvedModel.known)
        assertFalse(printer.toString().contains(printer.accessCode))
    }

    @Test
    fun unavailableKeyNeverWritesAnUnencryptedCode() {
        val store = PrinterStore(context)
        store.save(listOf(printer))
        assertEquals("", storedCode())
        assertFalse(file.readText().contains(printer.accessCode))
        assertEquals(printer.copy(accessCode = ""), PrinterStore(context).load().single())
        seedLegacy()
        assertEquals(printer, store.load().single())
        assertEquals("", storedCode())
        assertFalse(file.readText().contains(legacy))
    }

    @Test
    fun legacyCodeIsMigratedAndSurvivesATemporarilyUnavailableKey() {
        PrinterTestKeys.install()
        seedLegacy()
        assertEquals(printer, PrinterStore(context).load().single())
        val encrypted = storedCode()
        assertTrue(encrypted.startsWith("k:"))
        assertFalse(file.readText().contains(legacy))
        assertFalse(file.readText().contains(printer.accessCode))

        PrinterTestKeys.uninstall()
        val locked = PrinterStore(context)
        val unreadable = locked.load().single()
        assertEquals("", unreadable.accessCode)
        locked.save(listOf(unreadable.copy(name = "Workshop")))
        assertEquals(encrypted, storedCode())
        PrinterTestKeys.install()
        assertEquals(printer.copy(name = "Workshop"), PrinterStore(context).load().single())
        locked.save(listOf(unreadable.copy(serial = "03012345", model = "N1")))
        assertEquals("", storedCode())
    }
}
