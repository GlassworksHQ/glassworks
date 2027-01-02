/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Looper
import dev.glassworks.engine.vitro.cards.DayTurn
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant

/** What a card whose "today" comes from the panel's own clock hears, whichever way the day changes ([DayTurn]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DayTurnTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var now = 0L
    private var turns = 0
    private val day by lazy { DayTurn(testContext(activity, session = testSession(store = EntityStore(), now = { now }))) { turns++ } }

    @Before fun setUp() {
        HaLocale.reset()
        HaLocale.watchDeviceZone(activity.application)
    }

    @After fun tearDown() {
        day.stop()
        HaLocale.deviceZoneChanged(null)
        HaLocale.reset()
    }

    private fun begin(at: String, zone: String) {
        HaLocale.deviceZoneChanged(zone)
        now = Instant.parse(at).toEpochMilli()
        day.start(paused = false)
        idle()
        assertEquals("today is the day it was made on", 0, turns)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun pass(time: Duration) {
        now += time.toMillis()
        shadowOf(Looper.getMainLooper()).idleFor(time)
    }

    /** The user's times are the server's: the page isn't built again for the panel's zone. */
    private fun timesOfTheServer() {
        HaLocale.applyConfig(JSONObject().put("time_zone", "Asia/Tokyo"))
        HaLocale.set(FrontendLocale(language = "en", timeZone = "server"), notify = false)
    }

    @Test fun everyMidnightOnce() {
        begin("2026-11-12T20:00:00Z", "UTC")
        pass(Duration.ofMinutes(239))
        assertEquals(0, turns)
        pass(Duration.ofMinutes(2))
        assertEquals(1, turns)
        pass(Duration.ofDays(1))
        assertEquals(2, turns)
    }

    /** Santiago's clocks went from 00:00 to 01:00 that day, and the next one starts at its own midnight. */
    @Test fun theNightAfterASkippedMidnight() {
        begin("2026-09-06T15:00:00Z", "America/Santiago")
        pass(Duration.ofHours(12))
        assertEquals(1, turns)
    }

    @Test fun aClockThatIsSetToAnotherDay() {
        timesOfTheServer()
        begin("2026-11-12T12:00:00Z", "UTC")
        now += Duration.ofDays(3).toMillis()
        activity.application.sendBroadcast(Intent(Intent.ACTION_TIME_CHANGED))
        idle()
        assertEquals(1, turns)
        // Eleven hours earlier, still that day: nothing to draw, and midnight is as far away as it is now.
        now -= Duration.ofHours(11).toMillis()
        activity.application.sendBroadcast(Intent(Intent.ACTION_TIME_CHANGED))
        pass(Duration.ofHours(22))
        assertEquals(1, turns)
        pass(Duration.ofHours(1))
        assertEquals(2, turns)
    }

    @Test fun anotherZoneOfThePanelsAlsoWithTheServersTimes() {
        timesOfTheServer()
        begin("2026-11-12T20:00:00Z", "UTC")
        var rebuilds = 0
        val rebuild = { rebuilds++; Unit }
        HaLocale.addListener(rebuild)
        activity.application.sendBroadcast(Intent(Intent.ACTION_TIMEZONE_CHANGED).putExtra(Intent.EXTRA_TIMEZONE, "Europe/Helsinki"))
        idle()
        HaLocale.removeListener(rebuild)
        assertEquals(1, turns)
        assertEquals("the page stays", 0, rebuilds)
        pass(Duration.ofHours(2))
        assertEquals("midnight there", 2, turns)
    }

    @Test fun whatCameWhileTheCardWaitedOrWasAway() {
        begin("2026-11-12T20:00:00Z", "UTC")
        day.setPaused(true)
        pass(Duration.ofDays(2))
        assertEquals(0, turns)
        day.setPaused(false)
        assertEquals(1, turns)
        day.stop()
        pass(Duration.ofDays(1))
        assertEquals(1, turns)
        day.start(paused = false)
        assertEquals(2, turns)
    }
}
