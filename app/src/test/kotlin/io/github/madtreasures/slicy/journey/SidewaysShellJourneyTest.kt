package io.github.madtreasures.slicy.journey

import org.robolectric.annotation.Config

// The ways through the app on a phone held sideways, where the height is short: the panel of the
// plate stands beside it, so that the plate keeps its height, can be tapped into and shows the
// card of the empty plate whole.

/** A large phone held sideways (891 × 411 dp). */
@Config(sdk = [36], qualifiers = "de-rDE-w891dp-h411dp-land-xhdpi")
class SidewaysShellJourneyTest : ShellJourneyTest()

/** A small phone held sideways (640 × 360 dp). */
@Config(sdk = [36], qualifiers = "de-rDE-w640dp-h360dp-land-xhdpi")
class SmallSidewaysShellJourneyTest : ShellJourneyTest()

/** The same with the font of the phone 1.3 times as large. */
@Config(sdk = [36], qualifiers = "de-rDE-w640dp-h360dp-land-xhdpi", fontScale = 1.3f)
class SmallSidewaysLargeFontShellJourneyTest : ShellJourneyTest()

/**
 * The same with the font twice as large, the most that Android offers: a row of the panel is taller
 * than the room between the panel's top and its button, so the whole panel scrolls.
 */
@Config(sdk = [36], qualifiers = "de-rDE-w640dp-h360dp-land-xhdpi", fontScale = 2.0f)
class SmallSidewaysHugeFontShellJourneyTest : ShellJourneyTest()
