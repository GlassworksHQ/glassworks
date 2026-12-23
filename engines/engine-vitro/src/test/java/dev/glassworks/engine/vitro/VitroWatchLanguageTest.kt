/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.data.HaLocale
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * Vitro tells the panel's own words the HA profile's language (Engine.watchLanguage, docs/i18n.md) with one listener
 * per engine: a second call (an activity made again) replaces the first, and closing it lets go.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroWatchLanguageTest {
    private val savedDevice = HaLocale.deviceLocale
    private val engine = VitroEngine(
        fallback = RecordingEngine(),
        settings = { EngineSettings(secureHosts = emptyList(), zoom = 1f, remoteDebugging = false) },
        enabled = { true },
        testDashboard = { null },
    )

    @Before fun setUp() {
        HaLocale.deviceLocale = { Locale.US }
        HaLocale.reset()
    }

    @After fun tearDown() {
        HaLocale.deviceLocale = savedDevice
        HaLocale.reset()
    }

    @Test
    fun oneListenerPerEngineAndClosingLetsGo() {
        val before = HaLocale.listenerCount
        val first = ArrayList<String>()
        val second = ArrayList<String>()
        engine.watchLanguage { first += it }
        val watch = engine.watchLanguage { second += it }
        assertEquals(before + 1, HaLocale.listenerCount)
        HaLocale.applyUserData(JSONObject().put("language", "de"))
        assertEquals(emptyList<String>(), first)
        assertEquals(listOf("de"), second)
        watch.close()
        assertEquals(before, HaLocale.listenerCount)
    }

    @Test
    fun aProfileThatHasAlreadySaidIsToldAtOnce() {
        HaLocale.applyUserData(JSONObject().put("language", "nl"))
        val heard = ArrayList<String>()
        engine.watchLanguage { heard += it }.close()
        assertEquals(listOf("nl"), heard)
    }
}
