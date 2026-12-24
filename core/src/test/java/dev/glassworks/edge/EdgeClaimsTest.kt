/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.edge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The edge-light rules' arbitration: one light per stretch of edge, by rank, and everything yields to Spark. */
class EdgeClaimsTest {
    private var seq = 0L
    private fun e(owner: String, rank: Rank, stretch: Stretch) = EdgeClaims.Entry(owner, EdgeClaim(rank, stretch), ++seq)
    private val halo get() = e("music", Rank.HALO, Stretch.HALO)

    @Test fun theDefaultTopBeamAndTheHaloBothShow() {
        val claims = listOf(e("timers", Rank.TIMER, Stretch(Side.TOP)), halo)
        assertEquals(emptySet<String>(), EdgeClaims.yielding(claims, spark = false))
    }

    @Test fun aBeamDockedAtTheBottomTakesTheHalosStretch() {
        val claims = listOf(halo, e("timers", Rank.TIMER, Stretch(Side.BOTTOM)))
        assertEquals(setOf("music"), EdgeClaims.yielding(claims, spark = false))
    }

    @Test fun statusLightBeatsAmbientOnTheWholePerimeter() {
        assertEquals(setOf("music"), EdgeClaims.yielding(listOf(halo, e("timers", Rank.TIMER_HOT, Stretch.PERIMETER)), spark = false))
        assertEquals(setOf("music"), EdgeClaims.yielding(listOf(e("timers", Rank.TIMER_DONE, Stretch.PERIMETER), halo), spark = false))
    }

    @Test fun sparkOutranksEveryLight() {
        val claims = listOf(e("timers", Rank.TIMER_DONE, Stretch.PERIMETER), halo)
        assertEquals(setOf("timers", "music"), EdgeClaims.yielding(claims, spark = true))
    }

    @Test fun twoHalosOnOneStretchGoToTheNewer() {
        val older = e("music", Rank.HALO, Stretch.HALO)
        val newer = e("video", Rank.HALO, Stretch.HALO)
        assertEquals(setOf("music"), EdgeClaims.yielding(listOf(older, newer), spark = false))
    }

    @Test fun stretchesThatOnlyTouchDontOverlap() {
        assertFalse(Stretch(Side.BOTTOM, 0f, 0.2f).overlaps(Stretch.HALO))
        assertTrue(Stretch(Side.BOTTOM, 0f, 0.21f).overlaps(Stretch.HALO))
        assertFalse(Stretch(Side.LEFT).overlaps(Stretch.HALO))
        assertTrue(Stretch.PERIMETER.overlaps(Stretch(Side.RIGHT)))
    }

    @Test fun aLightNeverYieldsToItself() {
        assertEquals(emptySet<String>(), EdgeClaims.yielding(listOf(e("timers", Rank.TIMER, Stretch(Side.BOTTOM))), spark = false))
    }
}
