/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import dev.glassworks.frame.FrameRelease
import dev.glassworks.i18n.Language
import dev.glassworks.screen.ScreenRotation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * docs/i18n.md: what Glassworks hands to Home Assistant stays English whatever the panel's language; the same answer on
 * the panel's own screens is in its language. A German panel, both sides of each split.
 */
class HaEnglishPanelTranslatedTest {
    @Before fun setUp() {
        Language.android = { Locale.US }
        Language.reset()
        Language.setProfile("de")
    }

    @After fun tearDown() {
        Language.android = { Locale.getDefault() }
        Language.reset()
    }

    @Test
    fun silentUpdatesSensorEnglishRowGerman() {
        val old = SilentUpdates.OldAndroid("9")
        assertEquals("No: Android 9 asks for a tap on each update", old.state)
        assertEquals(
            "Nein: Android 9 lässt dich jedes Mal auf „Installieren“ tippen. Ohne Tippen geht es nur, wenn die App als Eigentümer des Geräts eingerichtet ist. Dafür muss das Gerät auf die Werkseinstellungen zurückgesetzt sein und darf keine Konten haben",
            old.detail,
        )
        assertEquals("Ja: neue Versionen werden von selbst installiert", SilentUpdates.DeviceOwner.detail)
    }

    @Test
    fun frameUpdateCardEnglishRowsGerman() {
        val m = FrameUpdateModel(FrameRelease("aqara-s1-plus", "1.0.0", null, null), "Frame", installs = true)
        val refused = m.begin(0, FrameInstaller.APP_BUSY) as FrameUpdateModel.Begin.Refused
        assertEquals("an app update is installing. Try again once it's done.", refused.reason)
        assertEquals("Ein App-Update wird gerade installiert. Versuche es erneut, wenn es fertig ist.", refused.why.shown)
        assertEquals("Nicht installiert: Ein App-Update wird gerade installiert. Versuche es erneut, wenn es fertig ist.", m.installLine())
        assertEquals("Not installed: an app update is installing. Try again once it's done.", m.view().releaseSummary.lineSequence().first())
    }

    @Test
    fun rotationSelectOptionsStayEnglish() {
        // Home Assistant's select: its options are its values. The settings picker names them itself (settings catalog).
        assertEquals(
            listOf("Default", "Landscape", "Landscape (flipped)", "Portrait", "Portrait (flipped)"),
            ScreenRotation.labels(autoRotate = false),
        )
        assertEquals(ScreenRotation.LANDSCAPE_FLIPPED, ScreenRotation.fromLabel("Landscape (flipped)"))
    }
}
