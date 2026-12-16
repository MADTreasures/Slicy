package io.github.madtreasures.slicy.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which part of the app is shown, what is open above it, and the way back. */
class NavigatorTest {
    @Test
    fun theAppStartsOnThePrintersPage() {
        val navigator = Navigator()
        assertEquals(Tab.PRINTER, navigator.tab)
        assertNull(navigator.current)
        assertFalse(navigator.canGoBack)
        // the bar at the bottom shows the four parts in this order
        assertEquals(listOf(Tab.PRINTER, Tab.FILES, Tab.HISTORY, Tab.PROFILE), Tab.entries)
    }

    @Test
    fun screensOpenAboveAPartAndCloseInTurn() {
        val navigator = Navigator(Tab.PROFILE)
        navigator.open(Screen.Filaments)
        navigator.open(Screen.FilamentSettings(1))
        assertEquals(Screen.FilamentSettings(1), navigator.current)
        assertTrue(navigator.canGoBack)
        assertEquals("the part below stays", Tab.PROFILE, navigator.tab)
        navigator.back()
        assertEquals(Screen.Filaments, navigator.current)
        navigator.back()
        assertNull(navigator.current)
        assertFalse(navigator.canGoBack)
        // nothing is open: the way back of the screens ends here
        navigator.back()
        assertNull(navigator.current)
        assertEquals(Tab.PROFILE, navigator.tab)
    }

    @Test
    fun aSecondTapDoesNotOpenAScreenTwice() {
        val navigator = Navigator()
        navigator.open(Screen.PrinterSettings)
        navigator.open(Screen.PrinterSettings)
        navigator.back()
        assertNull(navigator.current)
        // two forms are two screens
        navigator.open(Screen.PrinterForm(null))
        navigator.open(Screen.PrinterForm("a"))
        navigator.back()
        assertEquals(Screen.PrinterForm(null), navigator.current)
    }

    @Test
    fun choosingAPartClosesWhatIsOpen() {
        val navigator = Navigator()
        navigator.select(Tab.FILES)
        navigator.open(Screen.Send)
        navigator.select(Tab.PRINTER)
        assertEquals(Tab.PRINTER, navigator.tab)
        assertNull(navigator.current)
        assertFalse(navigator.canGoBack)
    }

    @Test
    fun aFileFromAnotherAppBringsThePlateToTheFront() {
        val ui = UiState()
        ui.navigator.select(Tab.PROFILE)
        ui.navigator.open(Screen.About)
        ui.heroFullScreen = true
        ui.heroMode = HeroMode.LIVE
        ui.showFiles()
        assertEquals(Tab.FILES, ui.navigator.tab)
        assertNull(ui.navigator.current)
        assertFalse(ui.heroFullScreen)
        assertEquals("what the printer's page shows stays as it was chosen", HeroMode.LIVE, ui.heroMode)
    }
}
