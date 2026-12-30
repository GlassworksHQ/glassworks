/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.StoredAuth
import org.junit.After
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

    private val a = "http://192.0.2.10:8123"
    private val b = "http://192.0.2.20:8123"
    private lateinit var prefs: KioskPrefs

    @Before fun setUp() {
        dev.glassworks.testing.FakeAndroidKeyStore.install()
        for (f in listOf("kiosk", "auth")) app.getSharedPreferences(f, Context.MODE_PRIVATE).edit().clear().commit()
        prefs = KioskPrefs(app)
        prefs.setHaUrl(a, "mdns")
        prefs.auth = StoredAuth(a, "$a/glassworks/", "made-up-token")
    }

    @After fun tearDown() = dev.glassworks.testing.FakeAndroidKeyStore.uninstall()

    @Test fun nobodyNamedIt() {
        for (name in listOf(null, model)) assertNull(givenPanelName(name, model))
        assertEquals("Kitchen", givenPanelName("Kitchen", model))
    }

    @Test fun nothingInvisibleIsInIt() {
        assertEquals("Kitchen", shownName(" Kit\u0000chen\n"))
        for (mark in (0x202A..0x202E) + (0x2066..0x2069) + listOf(0x200B, 0x200C, 0x200D, 0x200E, 0x200F, 0x061C, 0x2028, 0x2029, 0x2060, 0xFEFF)) {
            val m = String(Character.toChars(mark))
            assertEquals("U+%04X".format(mark), "Kitchen", shownName("${m}Kit${m}chen$m"))
        }
        assertEquals("a lone half of a character", "Kitchen", shownName("Kitchen\uD83D"))
        for (whole in listOf("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67 Family", "\uD83D\uDC69\uD83C\uDFFD\u200D\uD83C\uDF73 Cook", "\u2764\uFE0F\u200D\uD83D\uDD25", "K\u00FCche \u00B7 \u53A8\u623F")) {
            assertEquals(whole, whole, shownName(whole))
        }
        assertEquals("a joiner with nothing after it", "\uD83D\uDC68", shownName("\uD83D\uDC68\u200D"))
    }

    @Test fun aLongOneIsCutBetweenCharacters() {
        assertEquals(PanelScreen.MAX_NAME, shownName("k".repeat(500)).length)
        val most = "k".repeat(PanelScreen.MAX_NAME - 1)
        assertEquals("half an emoji", most, shownName("$most\uD83D\uDE00"))
        assertEquals("an accent of its own", most, shownName(most + "e\u0301"))
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        for (left in 1 until family.length) {
            val start = "k".repeat(PanelScreen.MAX_NAME - left)
            assertEquals("$left left for a family", start, shownName(start + family))
        }
        val fits = "k".repeat(PanelScreen.MAX_NAME - family.length)
        assertEquals(fits + family, shownName(fits + family + "k"))
    }

    @Test fun itIsSavedAsShown() {
        prefs.heardNameInHome("\u202E" + "k".repeat(500), a)
        assertEquals("k".repeat(PanelScreen.MAX_NAME), app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).getString("name_in_home", null))
        prefs.heardNameInHome(" \u200B", a)
        assertNull("nothing to show", prefs.nameInHome)
    }

    @Test fun aNameStaysWithItsHome() {
        assertNull(prefs.nameInHome)
        prefs.heardNameInHome("Kitchen", a)
        assertEquals("kept over a restart", "Kitchen", KioskPrefs(app).nameInHome)
        prefs.setHaUrl(b, "mdns")
        assertNull("another home never shows it", prefs.nameInHome)
        prefs.heardNameInHome(null, b)
        prefs.setHaUrl(a, "mdns")
        assertNull("the panel isn't in b's list: gone for good", prefs.nameInHome)
        prefs.heardNameInHome("Hall", a)
        prefs.heardNameInHome(null, a)
        assertNull("removed from Home Assistant", prefs.nameInHome)
    }

    /** Discovery saves the new address at once, and the page follows a moment later: the old one's client still hears lists. */
    @Test fun aLateListFromTheOldHomeNamesNothingAtTheNewOne() {
        prefs.setHaUrl(b, "mdns")
        prefs.heardNameInHome("Kitchen", a)
        assertNull(prefs.nameInHome)
        prefs.heardNameInHome("Hall", b)
        prefs.heardNameInHome("Kitchen", a)
        prefs.heardNameInHome(null, a)
        assertEquals("nor does it take the new one's away", "Hall", prefs.nameInHome)
    }

    /** Before Android 12 a `.local` address is reached by the one discovery found, which is what a page then knows its home by. */
    @Test @Config(sdk = [29]) fun alsoWhereALocalNameIsReachedByItsAddress() {
        prefs.urlSetting = "http://homeassistant.local:8123/lovelace"
        assertEquals(a, prefs.haBase)
        prefs.heardNameInHome("Kitchen", a)
        assertEquals("Kitchen", prefs.nameInHome)
    }
}
