package io.github.madtreasures.slicy.ui

import org.robolectric.annotation.Config

// The printer's page on the screens that make it hard: a small phone (720 x 1280 pixels), large
// fonts, the oldest Android that the app supports, English words, and a phone held sideways.

@Config(sdk = [36], qualifiers = "de-rDE-w360dp-h640dp-xhdpi")
class SmallDashboardLookTest : DashboardLook() {
    override val size = "small-"
}

@Config(sdk = [36], qualifiers = "de-rDE-w360dp-h640dp-xhdpi", fontScale = 1.3f)
class SmallLargeFontDashboardLookTest : DashboardLook() {
    override val size = "small-font13-"
}

/** The largest font that Android offers (from version 14 on). */
@Config(sdk = [36], qualifiers = "de-rDE-w360dp-h640dp-xhdpi", fontScale = 2.0f)
class SmallHugeFontDashboardLookTest : DashboardLook() {
    override val size = "small-font20-"
}

/** Android 9 scales fonts in a straight line: large texts grow more than on newer versions. */
@Config(sdk = [28], qualifiers = "de-rDE-w360dp-h640dp-xhdpi", fontScale = 1.3f)
class Android9DashboardLookTest : DashboardLook() {
    override val size = "api28-font13-"
}

@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h640dp-xhdpi")
class EnglishDashboardLookTest : DashboardLook() {
    override val size = "en-small-"
}

@Config(sdk = [36], qualifiers = "de-rDE-w640dp-h360dp-land-xhdpi", fontScale = 1.3f)
class SidewaysDashboardLookTest : DashboardLook() {
    override val size = "sideways-font13-"
    override val sideways = true
}
