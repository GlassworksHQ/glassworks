/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Paint
import dev.glassworks.engine.vitro.cards.HaHistory
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.HistoryState
import dev.glassworks.engine.vitro.cards.TimelineRow
import dev.glassworks.engine.vitro.cards.TimelineState
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The two chart modes HA's history panel draws its charts in (#1736), which a history graph card asks for with
 * `split_device_classes` and `label_position: below`: `computeHistory`'s group key and `mergeHistoryResults`
 * (`src/data/history.ts`), and `state-history-chart-timeline`'s `inside-labels` (frontend 20261125.1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HistorySplitInsideTest {
    private fun sensor(id: String, unit: String, deviceClass: String?) =
        EntityState(id, "1", buildMap { put("unit_of_measurement", unit); deviceClass?.let { put("device_class", it) } })

    private val humidity = sensor("sensor.humidity", "%", "humidity")
    private val battery = sensor("sensor.battery", "%", "battery")
    private val store = mapOf(humidity.entityId to humidity, battery.entityId to battery)
    private val history = mapOf(
        humidity.entityId to listOf(HistoryState("40", 5000.0)),
        battery.entityId to listOf(HistoryState("90", 5000.0)),
    )
    private val ids = listOf(humidity.entityId, battery.entityId)

    @Test
    fun oneChartPerUnitUnlessDeviceClassesAreSplit() {
        val together = HaHistory.compute({ store[it] }, history, ids, null)
        assertEquals(listOf("%"), together.line.map { it.unit })
        assertNull(together.line.single().deviceClass)
        assertEquals(ids, together.line.single().data.map { it.entityId })

        // `${unit}_${device_class}`: the same unit, two device classes, two charts, each knowing its class.
        val split = HaHistory.compute({ store[it] }, history, ids, null, splitDeviceClasses = true)
        assertEquals(listOf("%", "%"), split.line.map { it.unit })
        assertEquals(listOf("humidity", "battery"), split.line.map { it.deviceClass })
        assertEquals(listOf(listOf(humidity.entityId), listOf(battery.entityId)), split.line.map { u -> u.data.map { it.entityId } })
    }

    @Test
    fun aDomainsOwnClassGroupsItWithTheSensorsOfThatClass() {
        // SPECIAL_DOMAIN_CLASSES: a climate charts as a temperature, whatever its attributes say, beside a °C sensor.
        val climate = EntityState("climate.hall", "heat", mapOf("current_temperature" to 20.5, "device_class" to "other"))
        val temp = sensor("sensor.hall_temperature", "°C", "temperature")
        val noClass = sensor("sensor.hall_other", "°C", null)
        val s = mapOf(climate.entityId to climate, temp.entityId to temp, noClass.entityId to noClass)
        val h = s.keys.associateWith { listOf(HistoryState(if (it == climate.entityId) "heat" else "20", 5000.0)) }
        val split = HaHistory.compute({ s[it] }, h, s.keys.toList(), "°C", splitDeviceClasses = true)
        assertEquals(listOf("temperature", null), split.line.map { it.deviceClass })
        assertEquals(listOf(listOf(climate.entityId, temp.entityId), listOf(noClass.entityId)), split.line.map { u -> u.data.map { it.entityId } })
    }

    @Test
    fun groupsComeInTheOrderAnObjectListsItsKeys() {
        // lineChartDevices is an object: a key that is an array index comes first, then the rest as they were added.
        val w = sensor("sensor.power", "W", null)
        val ten = sensor("sensor.count", "10", null)
        val two = sensor("sensor.pair", "2", null)
        val s = listOf(w, ten, two).associateBy { it.entityId }
        val h = s.keys.associateWith { listOf(HistoryState("3", 5000.0)) }
        assertEquals(listOf("2", "10", "W"), HaHistory.compute({ s[it] }, h, s.keys.toList(), null).line.map { it.unit })
        // Split, every key has a "_" and stays where it was added.
        assertEquals(listOf("W", "10", "2"), HaHistory.compute({ s[it] }, h, s.keys.toList(), null, splitDeviceClasses = true).line.map { it.unit })
    }

    @Test
    fun aUnitWithAnUnderscoreIsCutWhereHaCutsIt() {
        // processLineChartEntities takes the unit back from the key with key.split("_"): "m_s" charts as "m".
        val odd = sensor("sensor.odd", "m_s", null)
        val res = HaHistory.compute({ if (it == odd.entityId) odd else null }, mapOf(odd.entityId to listOf(HistoryState("1", 5000.0))), listOf(odd.entityId), null)
        assertEquals("m", res.line.single().unit)
        assertEquals("s", res.line.single().deviceClass)
    }

    @Test
    fun unitsThatCutToTheSameUnitMergeAsHaMergesThem() {
        // HA's own collapse, kept: "m" and "m_" are two groups in computeHistory, and both come back as unit "m" with
        // no device class (`splitKey.slice(1).join("_") || undefined`, history.ts:703-705). mergeHistoryResults keys
        // both "m_" (history.ts:764-772), so the second overwrites the first once there are statistics to merge, even
        // none (`{ line: [], timeline: [] }` is truthy, history.ts:752); with no statistics at all both charts stay.
        val m = sensor("sensor.m", "m", null)
        val mu = sensor("sensor.mu", "m_", null)
        val s = mapOf(m.entityId to m, mu.entityId to mu)
        val h = s.keys.associateWith { listOf(HistoryState("1", 5000.0)) }
        val res = HaHistory.compute({ s[it] }, h, s.keys.toList(), null)
        assertEquals(listOf("m", "m"), res.line.map { it.unit })
        assertEquals(listOf<String?>(null, null), res.line.map { it.deviceClass })
        assertEquals(2, HaHistory.merge(res, null).line.size)
        val merged = HaHistory.merge(res, dev.glassworks.engine.vitro.cards.HistoryResult(emptyList(), emptyList()))
        assertEquals(listOf(listOf(mu.entityId)), merged.line.map { u -> u.data.map { it.entityId } })
    }

    @Test
    fun statisticsJoinTheLineOfTheirUnitAndDeviceClass() {
        val split = HaHistory.compute({ store[it] }, history, ids, null, splitDeviceClasses = true)
        val stats = JSONObject().put(battery.entityId, JSONArray().put(JSONObject().put("start", 0).put("end", 3_600_000).put("mean", 95.0)))
        val lts = HaHistory.statisticsToHistory({ store[it] }, stats, listOf(battery.entityId), splitDeviceClasses = true)
        assertEquals(listOf("battery"), lts.line.map { it.deviceClass })
        val merged = HaHistory.merge(split, lts)
        assertEquals(listOf("humidity", "battery"), merged.line.map { it.deviceClass })
        assertNull(merged.line[0].data.single().statistics)
        assertEquals(listOf("95"), merged.line[1].data.single().statistics!!.map { it.state })
    }

    @Test
    fun unitlessStatisticsTakeTheClassOfTheirEntitysLine() {
        // Fetched before the entity had a state: no unit, so the statistics join the line their entity is in, class and all.
        val split = HaHistory.compute({ store[it] }, history, ids, null, splitDeviceClasses = true)
        val stats = JSONObject().put(battery.entityId, JSONArray().put(JSONObject().put("start", 0).put("end", 3_600_000).put("mean", 95.0)))
        val lts = HaHistory.statisticsToHistory({ null }, stats, listOf(battery.entityId), splitDeviceClasses = true)
        val merged = HaHistory.merge(split, lts)
        assertEquals(2, merged.line.size)
        assertEquals(listOf("95"), merged.line.single { it.deviceClass == "battery" }.data.single().statistics!!.map { it.state })
    }

    private val rows = listOf(
        TimelineRow("binary_sensor.door", "Front door", listOf(TimelineState("off", "Closed", 0.0))),
        TimelineRow("binary_sensor.motion", "Hall motion", listOf(TimelineState("on", "Detected", 0.0))),
    )

    @Test
    fun insideLabelsMakeRowsTallerAndTakeNoNameColumn() {
        assertEquals(2 * 30f + 30f, HaTimelineChart.height(2))
        assertEquals(2 * 64f + 30f, HaTimelineChart.height(2, insideLabels = true))
        // `insideLabels && (chunked || showNames)`: without names the rows stay 30 px.
        assertEquals(2 * 30f + 30f, HaTimelineChart.height(2, insideLabels = true, showNames = false))
        assertTrue(HaTimelineChart.labelWidth(rows, emptyMap()) > 0f)
        assertEquals(0f, HaTimelineChart.labelWidth(rows, emptyMap(), insideLabels = true))
    }

    @Test
    fun insideNamesSitUnderEachBarAtTheSharedAxisWidth() {
        val end = 1_794_499_200_000L
        val start = end - 3_600_000L
        val ctx = chartTestContext(end)
        val dated = rows.map { r -> TimelineRow(r.entityId, r.name, r.data.map { TimelineState(it.state, it.label, start.toDouble()) }) }
        val scene = HaTimelineChart.scene(dated, emptyMap(), start, end, 40f, 600f, ctx, insideLabels = true)
        val names = scene.texts.filter { it.text == "Front door" || it.text == "Hall motion" }
        assertEquals(2, names.size)
        // The grid starts at the shared y-axis width (40), each name 2 px into it, left-aligned, its 12 px line 18 px
        // under its row's middle: rows of (2 × 64 − 10) / 2 = 59 px from the grid's top at 10.
        assertEquals(listOf(42f, 42f), names.map { it.x })
        assertEquals(listOf(Paint.Align.LEFT, Paint.Align.LEFT), names.map { it.align })
        assertEquals(listOf(10f + 29.5f + 24f, 10f + 88.5f + 24f), names.map { it.cy })
        // Each bar is in its row, 20 px tall, from the grid's left.
        val bars = scene.rects.map { it.rect }
        assertEquals(listOf(40f, 40f), bars.map { it.left })
        assertEquals(listOf(10f + 29.5f - 10f, 10f + 88.5f - 10f), bars.map { it.top })

        // Names on the side, with no axis width to share: right-aligned 5 px left of a grid that starts past them (their
        // box and its 5 px margin, whatever the host's font measures them at), where inside names leave it at 0.
        val side = HaTimelineChart.scene(dated, emptyMap(), start, end, 0f, 600f, ctx)
        val sideName = side.texts.single { it.text == "Front door" }
        assertEquals(Paint.Align.RIGHT, sideName.align)
        assertEquals(side.rects.first().rect.left - 5f, sideName.x)
        assertTrue(side.rects.first().rect.left >= 8f)
        val insideAtZero = HaTimelineChart.scene(dated, emptyMap(), start, end, 0f, 600f, ctx, insideLabels = true)
        val insideName = insideAtZero.texts.single { it.text == "Front door" }
        assertEquals(insideAtZero.rects.first().rect.left + 2f, insideName.x)

        // Inside but without names: no names drawn.
        val bare = HaTimelineChart.scene(dated, emptyMap(), start, end, 40f, 600f, ctx, showNames = false, insideLabels = true)
        assertTrue(bare.texts.none { it.text == "Front door" })
    }
}
