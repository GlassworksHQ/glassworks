/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import dev.glassworks.i18n.Language
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * The setup screen's words (onboarding/en.json) in German, its draft de.json, and back: they follow the language at
 * the next draw, and English reads as it did before the catalog.
 */
class OnboardingLanguageTest {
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
        assertEquals("Das WLAN ist aus", OfflineText.WIFI_OFF_TITLE)
        assertEquals("Als Startbildschirm festlegen", ThisDeviceStep.MAKE_HOME)

        Language.setProfile(null)
        assertEquals("Wi-Fi is off", OfflineText.WIFI_OFF_TITLE)
    }

    @Test
    fun anUnsupportedProfileUsesAndroidEnglish() {
        Language.setProfile("qaa") // Reserved for private use, so adding a translation cannot change this test.
        assertEquals("Set as home screen", ThisDeviceStep.MAKE_HOME)
    }
}