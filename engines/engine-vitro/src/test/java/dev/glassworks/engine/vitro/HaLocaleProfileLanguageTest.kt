/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.HaLocale
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * What Vitro tells the panel's own words (Engine.watchLanguage, docs/i18n.md): the profile's language once the profile
 * has said, never the browser's stand-in before it.
 */
class HaLocaleProfileLanguageTest {
    private val savedDevice = HaLocale.deviceLocale

    @Before fun setUp() {
        HaLocale.deviceLocale = { Locale.US }
        HaLocale.reset()
    }

    @After fun tearDown() {
        HaLocale.deviceLocale = savedDevice
        HaLocale.reset()
    }

    @Test
    fun onlyOnceTheProfileHasSaid() {
        assertEquals("en", HaLocale.current.language)
        assertNull(HaLocale.profileLanguage)
        // Formats alone don't set the language.
        HaLocale.applyUserData(JSONObject().put("time_format", "24"))
        assertNull(HaLocale.profileLanguage)
        HaLocale.applyUserData(JSONObject().put("language", "de"))
        assertEquals("de", HaLocale.profileLanguage)
        // A new connection starts over.
        HaLocale.reset()
        assertNull(HaLocale.profileLanguage)
    }
}
