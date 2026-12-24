/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.CalendarWeekPacking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checks Vitro's [CalendarWeekPacking] against FullCalendar 7.1.5's own pixel-limited day-grid packer (`xe`) on 304
 * weeks (4 hand-crafted edge cases plus 300 seeded random weeks, #3475), and verifies that every split segment leaves
 * at least one hidden day between any two visible slices (so `<= (span + 1) / 2` piece views always suffice).
 */
class CalendarWeekPackingOracleTest {
    @Test
    fun matchesFullCalendarOnEveryOracleWeek() {
        val raw = javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/calendar/fullcalendar-pack-oracle.json")!!
            .use { it.readBytes().toString(Charsets.UTF_8) }
        val cases = JSONObject(raw).getJSONArray("cases")
        assertTrue("at least 300 weeks checked", cases.length() >= 300)
        var sawTwoLevelSplit = false
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val cols = c.getInt("cols")
            val segHeight = c.getDouble("segHeight")
            val maxHeight = c.getDouble("maxHeight")
            val moreLinkHeight = c.getDouble("moreLinkHeight")
            val segArr = c.getJSONArray("segs")
            val segs = (0 until segArr.length()).map { idx ->
                val o = segArr.getJSONObject(idx)
                CalendarWeekPacking.Seg(idx, o.getInt("start"), o.getInt("end"), o.getBoolean("isStart"), o.getBoolean("isEnd"))
            }
            val got = CalendarWeekPacking.pack(cols, segs, CalendarWeekPacking.Heights(segHeight), maxHeight, moreLinkHeight)
            val exp = c.getJSONObject("expected")
            val expVis = exp.getJSONArray("visible").let { arr ->
                (0 until arr.length()).map { k ->
                    val o = arr.getJSONObject(k)
                    listOf(o.getInt("orderIndex"), o.getInt("start"), o.getInt("end"), o.getBoolean("isStart"), o.getBoolean("isEnd"), o.getInt("level"))
                }
            }
            val gotVis = got.visible.map { s -> listOf(s.sourceSeg.orderIndex, s.start, s.end, s.isStart, s.isEnd, s.level) }
            assertEquals("$name: visible slices", expVis, gotVis)
            val expHidden = exp.getJSONArray("hiddenCounts").let { arr -> (0 until arr.length()).map { arr.getInt(it) } }
            assertEquals("$name: hiddenCounts", expHidden, got.hiddenCounts.toList())
            val expShown = exp.getJSONArray("shownLevels").let { arr -> (0 until arr.length()).map { arr.getInt(it) } }
            assertEquals("$name: shownLevels", expShown, got.shownLevels.toList())

            // Every split separates visible slices by at least one hidden day, so `(span + 1) / 2` pieces always suffice.
            for ((ord, slices) in got.visible.groupBy { it.sourceSeg.orderIndex }) {
                val seg = segs[ord]
                val maxPieces = (seg.end - seg.start + 1) / 2
                assertTrue("$name seg $ord: ${slices.size} pieces > $maxPieces", slices.size <= maxPieces)
                val byCol = slices.sortedBy { it.start }
                for (k in 1 until byCol.size) {
                    assertTrue("$name seg $ord: slices must be separated by a hidden day", byCol[k].start > byCol[k - 1].end)
                }
                if (slices.size >= 2 && slices.map { it.level }.toSet().size >= 2) sawTwoLevelSplit = true
            }
        }
        assertTrue("oracle includes a multi-day bar split across two vertical levels", sawTwoLevelSplit)
    }

    /** HA's narrow month: bars, then dots, in strict order, each as tall as its CSS has it (#3866). */
    @Test
    fun matchesFullCalendarOnEveryNarrowWeek() {
        val raw = javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/calendar/fullcalendar-pack-oracle.json")!!
            .use { it.readBytes().toString(Charsets.UTF_8) }
        val cases = JSONObject(raw).getJSONArray("narrow")
        assertTrue("at least 300 weeks checked", cases.length() >= 300)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val segArr = c.getJSONArray("segs")
            val segs = (0 until segArr.length()).map { k ->
                segArr.getJSONArray(k).let { CalendarWeekPacking.Seg(k, it.getInt(0), it.getInt(1), it.getBoolean(2), it.getBoolean(3), it.getBoolean(4)) }
            }
            val heights = CalendarWeekPacking.Heights(c.getDouble("bar"), dot = 3.0, lastDot = 9.0)
            val got = CalendarWeekPacking.pack(7, segs, heights, c.getDouble("room"), c.getDouble("link"), eventOrderStrict = true)
            fun px(v: Double) = Math.round(v * 1000) / 1000.0
            val exp = c.getJSONObject("expected")
            fun list(key: String) = exp.getJSONArray(key).let { a -> (0 until a.length()).map { a.get(it) } }
            val visible = list("visible").map { v ->
                (v as JSONArray).let { listOf(it.getInt(0), it.getInt(1), it.getInt(2), it.getBoolean(3), it.getBoolean(4), it.getDouble(5)) }
            }
            assertEquals("$name: visible slices", visible, got.visible.map { listOf(it.sourceSeg.orderIndex, it.start, it.end, it.isStart, it.isEnd, px(it.top)) })
            assertEquals("$name: hiddenCounts", list("hiddenCounts").map { (it as Number).toInt() }, got.hiddenCounts.toList())
            assertEquals("$name: contentHeights", list("contentHeights").map { (it as Number).toDouble() }, got.contentHeights.map(::px))
        }
    }
}
