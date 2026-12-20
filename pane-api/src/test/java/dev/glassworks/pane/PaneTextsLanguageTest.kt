/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import dev.glassworks.i18n.Language
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** pane-api's own words (pane/en.json): a pane's state, a refused change, the Blueprints card, in German and back. */
class PaneTextsLanguageTest {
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
        assertEquals("Läuft", PaneState(PaneState.Kind.RUNNING, "").chipWord)
        assertEquals("Das wurde nicht gespeichert: x.", SettingsChange.couldNot(RuntimeException("x")))
        assertEquals("Blueprints für Home Assistant", BLUEPRINTS)
        assertEquals("Nicht verfügbar", UNAVAILABLE)

        Language.setProfile(null)
        assertEquals("Running", PaneState(PaneState.Kind.RUNNING, "").chipWord)
        assertEquals("That didn't save: x.", SettingsChange.couldNot(RuntimeException("x")))
        assertEquals("Blueprints for Home Assistant", BLUEPRINTS)
    }
}
