/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** #2195's split rule ([GeckoBins]): runs end where a glyph would leave Gecko's subpixel bin, and no more than the cap. */
class GeckoBinsTest {
    /** Starts from per-char advances: n + 1 entries, the last the line's end. */
    private fun starts(advances: FloatArray) = FloatArray(advances.size + 1).also { s -> advances.forEachIndexed { k, a -> s[k + 1] = s[k] + a } }

    /** A cluster is a char and every zero-advance char after it, as GeckoTextRuns groups them: each char's end. */
    private fun clusters(at: FloatArray, n: Int): IntArray = IntArray(n) { i ->
        var j = i + 1
        while (j < n && at[j + 1] == at[j]) j++
        j
    }

    private fun runs(gecko: FloatArray, android: FloatArray, x0: Float, maxRuns: Int = GeckoBins.MAX_RUNS): IntArray? {
        val n = gecko.size - 1
        val ends = IntArray(maxRuns)
        val count = GeckoBins.runs(gecko, android, n, x0, clusters(gecko, n), ends, maxRuns = maxRuns)
        return if (count < 0) null else ends.copyOf(count)
    }

    // Ten chars, Gecko 0.02 px wider each than Android: the drift is 0.08 of a quarter px a char.
    private val android = starts(FloatArray(10) { 10f })
    private val gecko = starts(FloatArray(10) { 10.02f })

    @Test
    fun theBinRoundsToTheNearestQuarter() {
        assertEquals(40L, GeckoBins.of(10.12f))
        assertEquals(41L, GeckoBins.of(10.13f))
        assertEquals(-1L, GeckoBins.of(-0.2f))
    }

    @Test
    fun aTextWithoutDriftIsOneRun() {
        assertArrayEquals(intArrayOf(10), runs(android, android, 0.37f))
    }

    @Test
    fun aRunEndsWhereAGlyphWouldLeaveGeckosBin() {
        // From x0 0, char 7 is the first whose Android start (70) and Gecko's (70.14) round to different quarters; the
        // second run starts on Gecko's 70.14 and its drift stays in the bin to the end.
        assertArrayEquals(intArrayOf(7, 10), runs(gecko, android, 0f))
    }

    @Test
    fun theLinesFractionMovesTheSplit() {
        // 0.12 px further, char 1 already crosses: 10.12 rounds down, 10.14 up.
        assertArrayEquals(intArrayOf(1, 10), runs(gecko, android, 0.12f))
    }

    @Test
    fun aClusterIsNeverSplit() {
        // Char 7 is a mark (no advance): the split that would fall before it falls after it.
        val a = starts(floatArrayOf(10f, 10f, 10f, 10f, 10f, 10f, 10f, 0f, 10f, 10f))
        val g = starts(floatArrayOf(10.02f, 10.02f, 10.02f, 10.02f, 10.02f, 10.02f, 10.02f, 0f, 10.02f, 10.02f))
        val ends = runs(g, a, 0f)
        assertArrayEquals(intArrayOf(8, 10), ends)
    }

    @Test
    fun aGlyphOnABinsEdgeStartsARun() {
        // Char 1: Android puts it on the edge between bins 40 and 41 (10.125), Gecko well inside bin 41 (10.13). Its
        // side of the edge is a float's error, so it starts a run on Gecko's start.
        val android = starts(floatArrayOf(10.125f, 10f))
        val gecko = starts(floatArrayOf(10.13f, 10f))
        assertEquals(GeckoBins.of(10.125f), GeckoBins.of(10.13f))
        assertArrayEquals(intArrayOf(1, 2), runs(gecko, android, 0f))
    }

    @Test
    fun aLongRunOfMarksIsOneCluster() {
        // "a", 2,000 combining marks (no advance), "b": the "a" and its marks are one cluster, the "b" another.
        val t = "a" + "\u0301".repeat(2000) + "b"
        val s = starts(FloatArray(t.length) { if (it == 0 || it == t.length - 1) 10f else 0f })
        val ends = clusterEnds(s, t)
        assertEquals("the a's cluster", 2001, ends[0])
        assertEquals("each mark's", List(2000) { 2001 }, ends.slice(1..2000))
        assertEquals("the b's", 2002, ends[2001])
    }

    @Test
    fun pastTheCapTheTextDrawsWhole() {
        assertArrayEquals("two runs at a cap of two", intArrayOf(7, 10), runs(gecko, android, 0f, maxRuns = 2))
        assertNull("two runs past a cap of one", runs(gecko, android, 0f, maxRuns = 1))
    }
}
