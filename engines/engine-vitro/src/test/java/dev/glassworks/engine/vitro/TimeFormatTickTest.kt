/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.EntityRowSupport.RowMode
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.EntityRowConfig
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A row's `time_format` (#1658): only `relative` and `total` change with the clock, so only they tick, each second, as
 * `hui-timestamp-display` re-renders them. `date`, `time` and `datetime` are fixed: a ticker for them would redraw a
 * text that never changes, every second, for as long as the row is on screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TimeFormatTickTest {
    @After fun forget() = HaDisplay.reset()

    private val now = 1_794_499_680_000L
    private val ticking = mapOf("relative" to 1_000L, "total" to 1_000L, "date" to null, "time" to null, "datetime" to null)

    private fun row(json: String) = EntityRowConfig.parse(JSONObject(json))!!

    @Test fun aTimestampRowTicksOnlyForTheFormatsThatChangeWithTheClock() {
        val boot = EntityState("sensor.boot", "2026-11-12T09:30:00+00:00", mapOf("device_class" to "timestamp", "friendly_name" to "Boot"))
        for ((fmt, tick) in ticking) {
            val d = EntityRowSupport.rowStateDisplay(RowMode.PLAIN_STATE, row("""{"entity": "sensor.boot", "time_format": "$fmt"}"""), boot, now, JSONObject())
            assertEquals("a timestamp row in $fmt (\"${d.text}\")", tick, d.tickMs)
        }
    }

    @Test fun aSecondaryLineTicksOnlyForTheFormatsThatChangeWithTheClock() {
        val boot = EntityState("sensor.boot", "2026-11-12T09:30:00+00:00", mapOf("device_class" to "timestamp", "friendly_name" to "Boot"))
        for ((fmt, tick) in ticking) {
            val d = EntityRowSupport.secondaryDisplay(boot, "state", now, timeFormat = fmt)
            assertNotNull("a secondary line in $fmt", d)
            assertEquals("a secondary line in $fmt (\"${d!!.text}\")", tick, d.tickMs)
        }
    }

    @Test fun anAttributeRowTicksOnlyForTheFormatsThatChangeWithTheClock() {
        val alarm = EntityState("sensor.phone", "ok", mapOf("next_alarm" to "2026-11-13T06:45:00+00:00", "friendly_name" to "Phone"))
        for ((fmt, tick) in ticking) {
            val cfg = row("""{"type": "attribute", "entity": "sensor.phone", "attribute": "next_alarm", "time_format": "$fmt"}""")
            val d = EntityRowSupport.rowStateDisplay(RowMode.ATTRIBUTE, cfg, alarm, now, JSONObject())
            assertEquals("an attribute row in $fmt (\"${d.text}\")", tick, d.tickMs)
        }
    }
}
