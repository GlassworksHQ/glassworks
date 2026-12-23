/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.TimeAxis
import dev.glassworks.engine.vitro.data.HaLocale
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [TimeAxis] gives the ticks and levels ECharts 6.1.0 itself gives, in six time zones, across the nights the clocks change too:
 * `charts/time-axis.json`, which `tools/vitro/time-axis-oracle.mjs` writes (its header says how to run many more axes).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TimeAxisOracleTest {
    private val tz = TimeZone.getDefault()

    @After
    fun restore() {
        TimeZone.setDefault(tz)
        HaLocale.deviceZoneChanged(null)
    }

    @Test
    fun theTicksAreECharts() {
        val zones = JSONObject(javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/charts/time-axis.json")!!.reader().readText())
        val wrong = ArrayList<String>()
        var axes = 0
        for (name in zones.keys()) {
            TimeZone.setDefault(TimeZone.getTimeZone(name))
            HaLocale.deviceZoneChanged(null)
            val zone = ZoneId.of(name)
            fun local(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime()
            val list = zones.getJSONArray(name)
            for (i in 0 until list.length()) {
                val a = list.getJSONObject(i)
                val start = a.getLong("start")
                val end = a.getLong("end")
                val ticks = a.getJSONArray("ticks")
                val want = (0 until ticks.length()).map { ticks.getJSONArray(it) }.map { local(start + it.getLong(0)) to it.getInt(1) }
                val got = TimeAxis.timeTicks(start, end, a.getInt("split"), a.getLong("min").takeIf { it > 0 }).map { local(it.value) to if (it.notNice) -1 else it.level }
                axes++
                if (got != want) wrong += "$name ${local(start)} to ${local(end)}: $got, ECharts $want"
            }
        }
        assertTrue("$axes", axes > 400)
        assertEquals("${wrong.size} of $axes axes:\n${wrong.take(5).joinToString("\n")}", 0, wrong.size)
    }
}
