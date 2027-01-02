/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.KioskPrefs
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.screen.ScreenHardware
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Over the Screen page's lamp: "Set by the room" only once the light sensor has read it, and never while it's set by hand. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrightnessByRoomTest {
    private val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
    private var read = false
    private val core = CoreSettings(
        prefs, "1.3", status = { "" }, deviceSettings = null, licences = SettingsItem.Link("", "") {},
        hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true),
        setByRoom = { read },
    )

    @Before fun english() = Language.setProfile("en")
    @After fun reset() = Language.reset()

    private fun label() = ((core.sections().getValue(SettingsPlace.SCREEN).items as LampRows).over as LampDial).label()

    @Test fun theRoomSetsItOnlyAfterAReading() {
        prefs.autoBrightness = true
        assertEquals("no reading yet", "Brightness", label())
        read = true
        assertEquals("Set by the room", label())
        prefs.autoBrightness = false
        assertEquals("by hand", "Brightness", label())
    }
}
