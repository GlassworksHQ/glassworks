/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import dev.glassworks.frame.GenericAndroid
import dev.glassworks.i18n.Language
import dev.glassworks.platform.HotspotFailure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * The Wi-Fi done card, the setup Wi-Fi's failures (provisioning/en.json) and the Device page's rows (device/en.json)
 * in German, their draft de.json, and back in English.
 */
class ProvisioningLanguageTest {
    @Before fun setUp() {
        Language.android = { Locale.US }
        Language.reset()
    }

    @After fun tearDown() {
        Language.android = { Locale.getDefault() }
        Language.reset()
    }

    @Test
    fun germanThenEnglishAgain() {
        Language.setProfile("de")
        assertEquals(
            ImprovDone.Card("WLAN-Einrichtung · fertig", "Mit Example verbunden", "Von Kiln auf deinem Computer gesendet.", ImprovDone.Mark.WIFI),
            ImprovDone.card(ImprovDone.Via.COMPUTER, "Example", null),
        )
        assertEquals("Das Einrichtungs-WLAN konnte nicht starten.", HotspotFailure.FAILED.text)
        assertEquals("Startbildschirm", GenericAndroid.HOME_TITLE)
        assertSame(GenericAndroid.FRAME_INSTALL_CONFIRM, GenericAndroid.FRAME_INSTALL_CONFIRM)

        Language.setProfile(null)
        assertEquals("Wi-Fi · connected", ImprovDone.card(ImprovDone.Via.OTHER, null, null).label)
        assertEquals("Panel is online", ImprovDone.card(ImprovDone.Via.OTHER, null, null).title)
        assertEquals("Couldn't start the setup Wi-Fi network.", HotspotFailure.FAILED.text)
        assertEquals("Install the frame update?", GenericAndroid.FRAME_INSTALL_CONFIRM.title)
    }
}
