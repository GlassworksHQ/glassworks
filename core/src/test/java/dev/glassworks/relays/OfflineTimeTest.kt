/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.relays

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When the offline screen may show the panel's clock, and its patterns. */
class OfflineTimeTest {
    private var kept = 0L
    private var wall = 1_798_191_660_000L
    private val trust = ClockTrust({ kept }, { kept = it }, { wall })

    @Test fun aClockThatNeverSawHomeAssistantCountsFromThisYearOn() {
        assertEquals(wall, trust.now())
        wall = 1_700_000_000_000L
        assertNull(trust.now())
    }

    @Test fun aClockBehindTheOneKeptIsWrong() {
        trust.seen()
        wall -= 60_000
        assertNull(trust.now())
        wall += 120_000
        assertEquals(wall, trust.now())
    }

    @Test fun aClockSetBackIsKeptOnceHomeAssistantAnswersAgain() {
        kept = wall + 86_400_000 // it was a day ahead
        assertNull(trust.now())
        trust.seen()
        assertEquals(wall, trust.now())
    }

    @Test fun aClockSetBackALittleIsKeptAtOnceToo() {
        trust.seen()
        wall -= 30 * 60_000
        assertNull(trust.now())
        trust.seen()
        assertEquals(wall, trust.now())
        val once = kept
        wall += 30 * 60_000
        trust.seen()
        assertEquals("forward it's written about hourly", once, kept)
    }

    @Test fun theLargeTimeHasNoHalfOfTheDay() {
        assertEquals("h:mm", OfflineTime.withoutHalf("h:mm a"))
        assertEquals("h:mm", OfflineTime.withoutHalf("h:mm\u202fa"))
        assertEquals("h:mm", OfflineTime.withoutHalf("a h:mm"))
        assertEquals("HH:mm", OfflineTime.withoutHalf("HH:mm"))
    }
}
