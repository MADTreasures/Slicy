package io.github.madtreasures.slicy.journey

import org.robolectric.annotation.Config

/**
 * The ways through the app on a small phone (360 × 640 dp), where the room is short: what each
 * screen shows has to fit, and each ⓘ has to be in reach.
 */
@Config(sdk = [36], qualifiers = "de-rDE-w360dp-h640dp-xhdpi")
class SmallShellJourneyTest : ShellJourneyTest()

/** The same with the font of the phone 1.3 times as large. */
@Config(sdk = [36], qualifiers = "de-rDE-w360dp-h640dp-xhdpi", fontScale = 1.3f)
class SmallLargeFontShellJourneyTest : ShellJourneyTest()

/** The same with the font twice as large, the most that Android offers. */
@Config(sdk = [36], qualifiers = "de-rDE-w360dp-h640dp-xhdpi", fontScale = 2.0f)
class SmallHugeFontShellJourneyTest : ShellJourneyTest() {
    override val roomForTheLineOfTheEmptyPlate = false
}

/**
 * Half of the screen of a phone, beside another app (411 × 420 dp): too narrow for the panel to
 * stand beside the plate. The plate keeps a part of the little height, and the panel scrolls.
 */
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h420dp-xhdpi")
class SplitScreenShellJourneyTest : ShellJourneyTest() {
    override val roomForTheLineOfTheEmptyPlate = false
}
