/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.MonthScroll
import dev.glassworks.engine.vitro.cards.MonthScroll.Window.FINAL
import dev.glassworks.engine.vitro.cards.MonthScroll.Window.NARROW_NAMES
import dev.glassworks.engine.vitro.cards.MonthScroll.Window.WIDE_HEADER
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Where FullCalendar can leave a month grid that scrolls (#1453), on the windows GeckoView measured in HA's page for
 * `s-calendar-title-living-room` and `s-calendar-base` (docs/research/vitro-device-parity.md, "Inter at 15 px and the
 * calendar's scroll", and run 47303335908's web dumps), CSS px: the weeks at their least are 210.33 tall, today's week
 * the second, at 30.87, so FullCalendar aims at 31.87.
 */
class MonthScrollTest {
    private val content = 210.33f
    private val target = 31.87f

    /** The untitled card's windows are the titled one's and the 44.81 px its title takes (HA's page: 177.98 against 133.17 at 150 px). */
    private val noTitle = 44.81f

    private fun assertOutcomes(expect: Map<MonthScroll.Window, Float>, settled: MonthScroll.Window, got: Map<MonthScroll.Window, Float>) {
        assertEquals(expect.keys, got.keys)
        for ((k, v) in expect) assertEquals("$k", v, got.getValue(k), 0.01f)
        assertEquals(settled, MonthScroll.settled(got))
    }

    @Test
    fun aTitledMonthAt150AndAt324EndsAtEitherHeadersLimit() {
        // 150 px: the wide header (97.77, its h1 on two lines) leaves 207.17, which the weeks already overflow; the
        // narrow one 133.17. HA's page ended at 3.17 in 3 runs of 5 and at 31.87 (today's week) in 2, and CI's run at
        // 31.87. The weekday names are micro there: no names window.
        assertOutcomes(mapOf(WIDE_HEADER to 3.16f, FINAL to 31.87f), WIDE_HEADER, MonthScroll.outcomes(content, 133.17f, target, 207.17f, null))
        // 324 px: the same wide window, the narrow one 198.97. 3.17 in five runs of five, 11.37 in CI's run 47303335908.
        assertOutcomes(mapOf(WIDE_HEADER to 3.16f, FINAL to 11.36f), WIDE_HEADER, MonthScroll.outcomes(content, 198.97f, target, 207.17f, null))
    }

    @Test
    fun aTitledMonthAt498EndsAtTheNarrowWindowsLimitAlone() {
        // The wide header is one line (68.97), its 236 px window holds the weeks stretched: no wide outcome.
        assertOutcomes(mapOf(FINAL to 11.36f), FINAL, MonthScroll.outcomes(content, 198.97f, target, 236f, null))
    }

    @Test
    fun aTitledMonthAt672EndsAtTheNarrowWindowsLimitOrUnderTheNarrowNames() {
        // The wide window (233) holds the weeks; the narrow one is 195.6 under the wide weekday names, 198.97 under the
        // narrow ones (3.37 less): HA's page ended at 14.73, and at 11.37 in run 47303335908's first attempt.
        assertOutcomes(mapOf(FINAL to 14.73f, NARROW_NAMES to 11.36f), FINAL, MonthScroll.outcomes(content, 195.6f, target, 233f, 198.97f))
    }

    @Test
    fun anUntitledMonthScrollsToTodaysWeekAt150AndNotWider() {
        // 150 px: 177.98 under the narrow header, and the wide header's window holds the weeks: today's week, 31.87.
        assertOutcomes(mapOf(FINAL to 31.87f), FINAL, MonthScroll.outcomes(content, 133.17f + noTitle, target, 207.17f + noTitle, null))
        // 324, 498 and 672 px: the weeks fit, nothing scrolls.
        for ((visible, wide, names) in listOf(Triple(198.97f, 207.17f, null), Triple(198.97f, 236f, null), Triple(195.6f, 233f, 198.97f))) {
            assertOutcomes(mapOf(FINAL to 0f), FINAL, MonthScroll.outcomes(content, visible + noTitle, target, wide + noTitle, names?.plus(noTitle)))
        }
    }

    @Test
    fun aGridWithoutTodayStaysAtTheTop() {
        assertOutcomes(mapOf(FINAL to 0f), FINAL, MonthScroll.outcomes(content, 133.17f, null, 207.17f, null))
    }

    @Test
    fun anEarlierWindowNoLargerThanTheLastOneAddsNothing() {
        assertOutcomes(mapOf(FINAL to 11.36f), FINAL, MonthScroll.outcomes(content, 198.97f, target, 198.97f, 190f))
    }
}
