/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.StoredAuth
import dev.glassworks.testing.FakeAndroidKeyStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What Pocket calls the home it connects to, or can't reach. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShownHomeTest {
    private val app = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() {
        app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().clear().commit()
        FakeAndroidKeyStore.uninstall()
    }

    @Test fun itsNameAndItsAddressOnlyWithoutOne() {
        val prefs = KioskPrefs(app)
        prefs.setHaUrl(HOME, "manual")
        prefs.auth = StoredAuth(HOME, "$HOME/glassworks/", "made-up")
        assertEquals("a wall panel has one", "homeassistant.local", prefs.shownHome("$HOME/lovelace"))
        assertTrue(HomesMove.toPocket(prefs))
        val homes = prefs.homes!!
        val id = homes.current!!.id
        homes.change(id) { it.copy(name = "") }
        assertEquals("homeassistant.local", prefs.shownHome("$HOME/lovelace"))
        homes.change(id) { it.copy(name = "Boat House") }
        assertEquals("Boat House", prefs.shownHome("$HOME/lovelace"))
    }

    private companion object { const val HOME = "http://homeassistant.local:8123" }
}
