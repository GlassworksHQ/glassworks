/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.cards.MonthScroll.Window.FINAL
import dev.glassworks.engine.vitro.cards.MonthScroll.Window.NARROW_NAMES
import dev.glassworks.engine.vitro.cards.MonthScroll.Window.WIDE_HEADER
import dev.glassworks.engine.vitro.device.CalendarScrollPick.pick
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Which of FullCalendar's outcomes the device run draws a Vitro month grid at (#1453), for HA's `scrollTop` as run
 * 47303335908's web dumps gave it and Vitro's outcomes as CalendarScrollTest measures them.
 */
class CalendarScrollPickTest {
    /** `s-calendar-title-living-room` at 324 px in Vitro: its own rule's 3.46, and 11.53 at the narrow window's limit. */
    private val at324 = mapOf(WIDE_HEADER to 3.46, FINAL to 11.53)

    @Test
    fun haAtVitrosOwnOutcomeKeepsIt() {
        assertNull(pick(3.167, WIDE_HEADER, at324))
        // Within half a px either way.
        assertNull(pick(3.0, WIDE_HEADER, at324))
        assertNull(pick(3.95, WIDE_HEADER, at324))
        // Today's week first: every outcome is 0, so HA at 0 is Vitro's own and nothing is held (no "held" note on an
        // unchanged grid).
        assertNull(pick(0.0, WIDE_HEADER, mapOf(WIDE_HEADER to 0.0, FINAL to 0.0)))
    }

    @Test
    fun haAtTheOtherOutcomeDrawsVitroThere() {
        // CI's failing captures: 11.367 at 324 px, 31.867 at 150 (Vitro's 3.13 and 31.87).
        assertEquals(FINAL, pick(11.367, WIDE_HEADER, at324))
        assertEquals(FINAL, pick(31.867, WIDE_HEADER, mapOf(WIDE_HEADER to 3.13, FINAL to 31.87)))
        // And the other way round, for a grid whose own rule is the narrow window's.
        assertEquals(WIDE_HEADER, pick(3.167, FINAL, mapOf(WIDE_HEADER to 3.46, FINAL to 11.53)))
        // 672 px: 11.367 under FullCalendar's narrow names, where Vitro's own is 14.90.
        assertEquals(NARROW_NAMES, pick(11.367, FINAL, mapOf(FINAL to 14.90, NARROW_NAMES to 11.53)))
    }

    @Test
    fun haWhereNoOutcomeIsLeavesVitroAlone() {
        // Neither outcome: the gates judge Vitro's own, as before.
        assertNull(pick(7.0, WIDE_HEADER, at324))
        assertNull(pick(12.1, WIDE_HEADER, at324))
        assertNull(pick(0.0, WIDE_HEADER, at324))
        // A grid with one outcome has nothing else to draw.
        assertNull(pick(3.167, FINAL, mapOf(FINAL to 11.53)))
        // No web reading.
        assertNull(pick(null, WIDE_HEADER, at324))
    }

    @Test
    fun theNearestOutcomeWinsWhenTwoAreClose() {
        assertEquals(NARROW_NAMES, pick(11.4, FINAL, mapOf(FINAL to 20.0, WIDE_HEADER to 11.8, NARROW_NAMES to 11.3)))
    }

    @Test
    fun webScrollsReadEachCalendarsTallestScrollerBySection() {
        // The probe's shape (lib/devicepage.mjs, `calendars`): a calendar that scrolls, one that doesn't, and one with
        // a smaller scroller besides its weeks'.
        val dump = JSONObject("""{"calendars": [
            {"section": 9, "scrollers": [{"top": 11.367, "height": 210, "client": 199, "h": 198.97}]},
            {"section": 7, "scrollers": []},
            {"section": 9, "scrollers": [{"top": 4, "height": 40, "client": 20}, {"top": 31.867, "height": 210, "client": 133}]},
            {"scrollers": [{"top": 3.167, "height": 210, "client": 199}]}
        ]}""")
        assertEquals(mapOf(9 to listOf(11.367, 31.867), 7 to listOf(0.0), -1 to listOf(3.167)), CalendarScrollPick.webScrolls(dump))
        assertEquals(emptyMap<Int, List<Double>>(), CalendarScrollPick.webScrolls(JSONObject("{}")))
    }
}
