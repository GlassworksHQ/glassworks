/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.content.Context
import dev.glassworks.KioskPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The panel's own name on its Manage page (#5463): what Home Assistant calls it, and only while it's that home's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GivenPanelNameTest {
    private val app = RuntimeEnvironment.getApplication()
    private val model = "Aqara S1 Plus"

    @Before fun clean() {
        app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun aNameSomebodyGaveIt() {
        assertEquals("Kitchen", givenPanelName("Kitchen", model))
        assertEquals("Kitchen", givenPanelName(" Kit\u0000chen\n", model))
        assertEquals(PanelScreen.MAX_NAME, givenPanelName("k".repeat(500), model)!!.length)
    }

    @Test fun nobodyNamedIt() {
        for (name in listOf(null, "", "  \n", model)) assertNull(givenPanelName(name, model))
    }

    @Test fun aNameStaysWithItsHome() {
        val prefs = KioskPrefs(app)
        assertNull(prefs.nameInHome)
        prefs.setHaUrl("http://192.0.2.10:8123", "manual")
        prefs.nameInHome = "Kitchen"
        assertEquals("kept over a restart", "Kitchen", KioskPrefs(app).nameInHome)
        prefs.setHaUrl("http://192.0.2.20:8123", "manual")
        assertNull("another home never shows it", prefs.nameInHome)
        prefs.nameInHome = null // the new home's list has no such panel
        prefs.setHaUrl("http://192.0.2.10:8123", "manual")
        prefs.nameInHome = "Hall"
        assertEquals("Hall", prefs.nameInHome)
        prefs.nameInHome = null // removed from Home Assistant
        assertNull(prefs.nameInHome)
    }
}
