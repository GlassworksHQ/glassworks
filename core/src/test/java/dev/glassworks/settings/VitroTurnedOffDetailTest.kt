/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.VitroSentinel
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.screen.ScreenHardware
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Settings → Home Assistant & dashboard says why the app turned Vitro off, in the words of what turned it off: two failed starts in a row,
 * or three crashes inside Vitro within ten minutes of starting. And it shows the reason the sentinel recorded, as
 * docs/vitro.md promises (PR #799's review, finding 2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VitroTurnedOffDetailTest {
    private val app = RuntimeEnvironment.getApplication()
    private var now = 1_000_000L
    private val wall = 1_700_000_000_000L

    @Before fun clean() {
        app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun prefs() = KioskPrefs(app)

    private fun start(): VitroSentinel {
        now += 10_000L
        return VitroSentinel(prefs(), clock = { now }, wallClock = { wall }).also { assertTrue(it.start()) }
    }

    private fun vitroCrash(): Throwable = ClassCastException("java.lang.String cannot be cast to java.lang.Number").apply {
        stackTrace = arrayOf(
            StackTraceElement("dev.glassworks.engine.vitro.cards.WeatherCardView", "showMetric", "WeatherCard.kt", 284),
            StackTraceElement("android.os.Looper", "loop", "Looper.java", 1),
        )
    }

    /** The dashboard page's "Vitro was turned off" row, as the panel and the Manage page show it. */
    private fun turnedOffRow(): SettingsItem.Info {
        val core = CoreSettings(
            prefs(), "0.4.3", status = { "" }, deviceSettings = null,
            licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, CoreSettings.LICENCES_DETAIL) {},
            hardware = ScreenHardware(ScreenHardware.Presence.Sensor(ranged = true), light = true, touch = true),
        )
        val row = core.sections().getValue(SettingsPlace.DASHBOARD).items.filterIsInstance<SettingsItem.Info>().single()
        assertEquals(CoreSettings.VITRO_OFF_TITLE, row.title())
        return row
    }

    @Test fun twoFailedStartsSaySoWithTheReason() {
        prefs().vitroEnabled = true
        repeat(VitroSentinel.STRIKES) {
            val s = start()
            now += 2_000L
            s.onCrash(vitroCrash())
        }
        assertFalse(prefs().vitroEnabled)
        val detail = turnedOffRow().detail()
        assertTrue(detail, "twice in a row right after starting" in detail)
        assertTrue(detail, "ClassCastException in WeatherCardView.showMetric" in detail)
    }

    @Test fun threeLateCrashesInVitroSaySoWithTheReason() {
        // A card's minute tick that throws: each start stays up through the start window, then crashes in Vitro.
        prefs().vitroEnabled = true
        repeat(VitroSentinel.LATE_STRIKES) {
            val s = start()
            now += VitroSentinel.WINDOW_MS
            s.onStable()
            now += 3_000L
            s.onCrash(vitroCrash())
        }
        assertFalse(prefs().vitroEnabled)
        val detail = turnedOffRow().detail()
        assertFalse("not the start-strike wording: $detail", "right after starting" in detail)
        assertTrue(detail, "three times in a row" in detail)
        assertTrue(detail, "within ten minutes of starting" in detail)
        assertTrue(detail, "ClassCastException in WeatherCardView.showMetric" in detail)
    }

    @Test fun aFrozenStartSaysWhatTheSentinelRecorded() {
        // A start strike whose reason isn't an exception: the row shows it as recorded.
        prefs().vitroEnabled = true
        prefs().turnVitroOffAfterCrashes("Stopped before the dashboard was drawn", wall)
        val detail = turnedOffRow().detail()
        assertTrue(detail, "twice in a row right after starting" in detail)
        assertTrue(detail, "Stopped before the dashboard was drawn" in detail)
    }
}
