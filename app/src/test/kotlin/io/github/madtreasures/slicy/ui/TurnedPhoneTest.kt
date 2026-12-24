package io.github.madtreasures.slicy.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Turned on its side, the phone shows the picture of the camera on the whole screen, and the
 * printer's page again once it is upright.
 */
class TurnedPhoneTest {
    private fun live() = UiState().apply {
        heroMode = HeroMode.LIVE
        turned(false) // the page is shown, the phone is upright
    }

    @Test
    fun turningThePhoneOnItsSideFillsTheScreenWithTheCameraAndTurningItBackShowsThePage() {
        val ui = live()
        assertFalse(ui.heroFullScreen)
        ui.turned(true)
        assertTrue(ui.heroFullScreen)
        ui.turned(false)
        assertFalse(ui.heroFullScreen)
    }

    @Test
    fun theModelDoesNotTakeTheScreenByATurn() {
        val ui = UiState().apply { turned(false) }
        ui.turned(true)
        assertFalse(ui.heroFullScreen)
    }

    @Test
    fun aScreenThatIsWideFromTheStartKeepsItsPage() {
        val ui = UiState().apply { heroMode = HeroMode.LIVE }
        ui.turned(true)
        assertFalse(ui.heroFullScreen)
        // and saying the same again is no turn
        ui.turned(true)
        assertFalse(ui.heroFullScreen)
    }

    @Test
    fun aFullScreenThatWasAskedForStaysWhenThePhoneIsTurned() {
        val ui = live()
        ui.heroFullScreen = true
        ui.turned(true)
        ui.turned(false)
        assertTrue(ui.heroFullScreen)
    }

    @Test
    fun aFullScreenThatWasClosedOnItsSideIsNotClosedAgainLater() {
        val ui = live()
        ui.turned(true)
        ui.heroFullScreen = false // the close button
        ui.heroFullScreen = true // and the button for the full screen
        ui.turned(false)
        assertTrue("the user asked for this full screen", ui.heroFullScreen)
    }

    @Test
    fun whatThePhoneDoesWhileAnotherPageIsShownIsNoTurnOfThePrintersPage() {
        val ui = live()
        ui.pageLeft()
        ui.turned(true) // back on the printer's page, the phone on its side meanwhile
        assertFalse(ui.heroFullScreen)
    }
}
