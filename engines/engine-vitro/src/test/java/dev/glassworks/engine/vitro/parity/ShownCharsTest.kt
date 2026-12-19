/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.device.ShownChars
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The device run's rule for a character on a clip's edge ([ShownChars]): its advance's middle inside the clip, as the
 * web probe reads HA's, with half a px of slack at a whole-px edge and none at an exact one.
 */
class ShownCharsTest {
    @Test
    fun aWholePxClipGetsHalfAPxOfSlack() {
        val edge = ShownChars.rightEdge(143, null)
        assertEquals(143.5f, edge)
        // The last "l" of "Hall" at Gecko's advances, from 140.5 to 145.6: its middle at 143.05, past a 143 px clip, still
        // passes under the slack (the dump's "Hall" against HA's "Hal", #1305).
        assertTrue(ShownChars.shows(140.5f, 145.6f, 109, edge))
        assertFalse(ShownChars.shows(143.1f, 145f, 109, edge))
    }

    @Test
    fun anExactEdgeGetsNone() {
        val edge = ShownChars.rightEdge(143, 143f)
        assertEquals(143f, edge)
        assertFalse("Gecko's last \"l\" of \"Hall\", its middle at 143.05", ShownChars.shows(140.5f, 145.6f, 109, edge))
        assertTrue("Gecko's \"i\" of \"Pati\", its middle at 142.975", ShownChars.shows(140.425f, 145.525f, 109, edge))
        assertTrue("a middle on the edge is inside, as the probe's <= has it", ShownChars.shows(141f, 145f, 109, edge))
        // An exact edge past the whole-px clip doesn't widen it beyond the slack.
        assertEquals(143.5f, ShownChars.rightEdge(143, 150f))
    }

    @Test
    fun theEdgeBandIsHalfAPxEitherSideOfTheClipsOwnEdges() {
        // A whole-px clip from 100 to 143 (#3089): what shows reaches the slack, 99.5 to 143.5, but the edge band is
        // built on the clip's own edges, as the web probe's is. A middle shows for sure strictly inside 100.5 to 142.5,
        // and may show from 99.5 to 143.5, both ends in.
        val whole = ShownChars.Edges(100, 143, null)
        fun at(f: (Float, Float) -> Boolean, mid: Float) = f(mid, mid)
        assertTrue(at(whole::shows, 143.5f))
        assertFalse(at(whole::shows, 143.6f))
        assertTrue(at(whole::shows, 99.5f))
        assertFalse(at(whole::shows, 99.4f))
        assertTrue(at(whole::sure, 142.4f))
        assertFalse(at(whole::sure, 142.5f))
        assertTrue(at(whole::sure, 100.6f))
        assertFalse(at(whole::sure, 100.5f))
        assertTrue(at(whole::may, 143.5f))
        assertFalse(at(whole::may, 143.6f))
        assertTrue(at(whole::may, 99.5f))
        assertFalse(at(whole::may, 99.4f))
        // An exact edge at 142.75 is the band's right edge: sure under 142.25, may to 143.25. The left keeps its own.
        val exact = ShownChars.Edges(100, 143, 142.75f)
        assertTrue(at(exact::sure, 142.2f))
        assertFalse(at(exact::sure, 142.25f))
        assertTrue(at(exact::may, 143.25f))
        assertFalse(at(exact::may, 143.3f))
        assertFalse(at(exact::sure, 100.5f))
        assertTrue(at(exact::may, 99.5f))
        // An ancestor clips at 143, short of an exact edge at 150: the band is built on 143, not on the 143.5 of the
        // slack (Codacy's review of #3089).
        val clipped = ShownChars.Edges(100, 143, 150f)
        assertTrue(at(clipped::shows, 143.5f))
        assertTrue(at(clipped::sure, 142.4f))
        assertFalse(at(clipped::sure, 142.5f))
        assertTrue(at(clipped::may, 143.5f))
        assertFalse(at(clipped::may, 143.6f))
    }
}
