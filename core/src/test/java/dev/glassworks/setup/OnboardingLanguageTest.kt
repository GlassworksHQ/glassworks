/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import dev.glassworks.i18n.Language
import dev.glassworks.improv.ImprovState
import dev.glassworks.platform.HotspotNetwork
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * The setup screen's words (onboarding/en.json) in German, its draft de.json, and back: they follow the language at
 * the next draw, plurals included, and English reads as it did before the catalog.
 */
class OnboardingLanguageTest {
    private val net = HotspotNetwork("Example-Setup", "abcdefghjkmn")
    private val ready = HotspotPermission.Step.Ready
    private val on = ImprovFacts(running = true, advertising = true, state = ImprovState.AUTHORIZATION_REQUIRED)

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
        val c = HotspotStep.card(SetupHotspot.View.On(net, 60_000L, asked = false), ready, null)
        assertEquals("Mit dem WLAN des Panels verbinden", c.title)
        assertEquals("WLAN · schließt sich in spätestens 1 Minute", c.label)
        assertEquals("Scanne mit deinem Handy und öffne dann\ndie Adresse, die hier erscheint\nWLAN „Example-Setup“\nPasswort abcdefghjkmn", c.body)
        assertEquals("15 Minuten", HotspotStep.minutes(15 * 60_000L))
        assertEquals("Erlauben", HotspotStep.Action.ALLOW.label)
        assertEquals("Die Bluetooth-Einrichtung ist bereit", WifiStep.improv(on).title)
        assertEquals("Wrong password. Prüfe das Passwort und sende es erneut.", WifiStep.failureText("wrong password"))
        assertEquals("Das WLAN ist aus", OfflineText.WIFI_OFF_TITLE)
        assertEquals("Als Startbildschirm festlegen", ThisDeviceStep.MAKE_HOME)

        Language.setProfile(null)
        assertEquals("Join the panel's Wi-Fi", HotspotStep.card(SetupHotspot.View.On(net, 60_000L, asked = false), ready, null).title)
        assertEquals("Wi-Fi · closes within 1 minute", HotspotStep.card(SetupHotspot.View.On(net, 60_000L, asked = false), ready, null).label)
        assertEquals("Bluetooth setup · ready", WifiStep.improv(on).label)
        assertEquals("Wrong password. Check the password and send it again.", WifiStep.failureText("wrong password"))
        assertEquals("Wi-Fi is off", OfflineText.WIFI_OFF_TITLE)
    }

    @Test
    fun aLanguageOnboardingHasNoCatalogForIsEnglish() {
        Language.setProfile("fr")
        assertEquals("Set as home screen", ThisDeviceStep.MAKE_HOME)
        assertEquals("2 minutes", HotspotStep.minutes(60_001))
    }
}
