/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

/**
 * A text's ink on HA's page without its neighbour's edge ([SharedEdge]). The boxes and the brightest px of each column are CI run
 * 51436899347's, `rtl-he-mini-graph-card-several-states` at 672 px: "°C" ends and "19.8" starts at 639.5 device px, and
 * column 639 holds the edge of the "°".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SharedEdgeTest {
    private val w = 720
    private val h = 40
    private val paper = grey(28)
    private fun grey(v: Int) = (0xff shl 24) or (v shl 16) or (v shl 8) or v

    /**
     * The screen: the right half of the "°", its last column at [edge], and strokes 2 px wide from [digits]' first px to its
     * last in place of the digits. [joined]: a stroke of the number's own begins in the column of the edge.
     */
    private fun screen(edge: Int, digits: IntRange, joined: Boolean = false): IntArray {
        val px = IntArray(w * h) { paper }
        for ((row, line) in DEGREE.withIndex()) for ((k, v) in line.withIndex()) px[(15 + row) * w + edge - line.size + 1 + k] = grey(v)
        val strokes = (digits.first until digits.last step 6) + (digits.last - 1)
        for (x in strokes) for (y in 8..28) for (k in 0..1) px[y * w + x + k] = grey(225)
        if (joined) for (y in 8..28) px[y * w + edge] = grey(225)
        return px
    }

    private fun run(web: Boolean, unit: Pair<Double, Double>, number: Pair<Double, Double>): List<ParityGates.Run> {
        val k = if (web) 1.5 else 1.0
        fun text(t: String, at: Pair<Double, Double>) = JSONObject().put("slot", 0).put("text", t).put("visible", t).put("size", 20).put("color", "#ffe1e1e1")
            .put("box", JSONObject().put("x", at.first / k).put("y", 4 / k).put("w", (at.second - at.first) / k).put("h", 32 / k))
        val dump = JSONObject().put("texts", JSONArray().put(text("°C", unit)).put(text("19.8", number)))
        if (web) dump.put("dpr", k).put("viewX", 0).put("viewY", 0)
        return DeviceTextRuns.read(dump, 0, emptyList()) { o ->
            intArrayOf((o.getDouble("x") * k).roundToInt(), (o.getDouble("y") * k).roundToInt(), (o.getDouble("w") * k).roundToInt(), (o.getDouble("h") * k).roundToInt())
        }
    }

    private fun width(webPx: IntArray, web: List<ParityGates.Run>, vitroPx: IntArray, vitro: List<ParityGates.Run>): Pair<Int, Int> {
        val (a, b) = ParityGates.pairedProfiles(ParityGates.TextPair(web[1], vitro[1], emptyList()), webPx, w, h, vitroPx, w, h, 1.5f, web, vitro)!!
        return a!!.width to b!!.width
    }

    @Test
    fun aNeighboursEdgeInTheSharedColumnIsntTheRunsInk() {
        val web = run(true, 621.4 to 639.5, 639.49997 to 697.05)
        assertEquals("the crop still starts there", listOf(639, 4, 58, 32), web[1].box!!.toList())
        val vitro = run(false, 621.0 to 640.0, 640.0 to 698.0)
        assertNull("Vitro's end on whole px", vitro[1].shared)
        assertEquals(54 to 54, width(screen(639, 642..695), web, screen(638, 643..696), vitro))
        // The same px with the unit's box somewhere else: read whole, 3 px too wide, as the run failed.
        val apart = run(true, 600.0 to 630.5, 639.49997 to 697.05)
        assertNull("no text ends there", apart[1].shared)
        assertEquals(57 to 54, width(screen(639, 642..695), apart, screen(638, 643..696), vitro))
    }

    @Test
    fun itsOwnInkInThatColumnStays() {
        val web = run(true, 621.4 to 639.5, 639.49997 to 697.05)
        val vitro = run(false, 621.0 to 640.0, 640.0 to 698.0)
        assertEquals("a stroke from the first px on", 57 to 57, width(screen(639, 640..695, joined = true), web, screen(638, 640..696), vitro))
    }

    @Test
    fun theOtherEndIsReadTheSameWay() {
        // Left to right: the number ends, and its unit starts, in the middle of px 57.
        val dump = JSONObject().put("dpr", 1.0).put("viewX", 0).put("viewY", 0).put("texts", JSONArray()
            .put(JSONObject().put("slot", 0).put("box", JSONObject().put("x", 0).put("y", 0).put("w", 57.5).put("h", 10)))
            .put(JSONObject().put("slot", 0).put("box", JSONObject().put("x", 57.5).put("y", 0).put("w", 20).put("h", 10))))
        val sides = SharedEdge.of(dump, 0, intArrayOf(0, 0, 58, 10))!!
        assertEquals(false to true, sides.left to sides.right)
        val on = BooleanArray(6 * 3).also { on -> for (i in listOf(0, 1, 5, 6, 12, 16, 17)) on[i] = true }
        SharedEdge.drop(on, 6, sides)
        // Row 0's px 5 touches nothing of the run's and goes; row 2's touches px 4.
        assertEquals(listOf(0, 1, 6, 12, 16, 17), on.indices.filter { on[it] })
    }

    private companion object {
        /** The "°" of the page's "°C", its five right columns: only the 61 is bright enough to count as ink. */
        val DEGREE = listOf(
            listOf(101, 117, 79, 28, 28),
            listOf(125, 94, 140, 66, 47),
            listOf(72, 28, 113, 93, 61),
            listOf(125, 94, 140, 66, 47),
            listOf(101, 117, 79, 28, 28),
        )
    }
}
