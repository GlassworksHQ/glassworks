/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Run 50827253902, b003 slot 43. Unscaled crops from (286, 6629) including the gap and the next card. */
class OverflowSeedTest {
    private val w = 526
    private val h = 190
    private val right = 245
    private val web = crop("web")
    private val vitro = crop("vitro")

    private fun crop(side: String): IntArray {
        val image = ImageIO.read(requireNotNull(javaClass.getResource("inline-$side.png")))
        return image.getRGB(0, 0, w, h, null, 0, w)
    }

    private fun screen(px: IntArray) =
        CardOverflow.Screen(px, w, h, intArrayOf(20, 20, 225, 142), listOf(intArrayOf(281, 20, 225, 372)))

    private fun delta(a: IntArray, b: IntArray): Double {
        val (one, two) = CardOverflow.measurePair(screen(a), screen(b))
        return CardOverflow.worst(one.extents, two.extents, 12).first
    }

    @Test fun theSwitchOnePixelUpAndRightIsMeasuredOnBothScreens() {
        for ((a, b) in listOf(web to vitro, vitro to web)) {
            val (one, two) = CardOverflow.measurePair(screen(a), screen(b))
            assertTrue(one.owns(right + 18, 20 + 70))
            assertTrue(two.owns(right + 18, 20 + 70))
            assertEquals(0.975, delta(a, b), 0.001)
        }
    }

    @Test fun aLongerStrokeStillFails() {
        val longer = vitro.clone()
        val start = (20 + 70) * w + right + 20
        longer.fill(longer[start], start, start + 8)
        assertTrue(delta(web, longer) > 7.0)
    }

    @Test fun aMissingSwitchStillFails() {
        val missing = vitro.clone()
        for (y in 57..84) {
            val start = (20 + y) * w + right
            missing.fill(missing[start + 1], start + 3, start + 21)
        }
        assertEquals(7.864, delta(web, missing), 0.001)
    }

    private fun stroke(row: Int, offset: Int): IntArray {
        val px = IntArray(w * h) { 0xff111111.toInt() }
        px[80 * w + right] = -1
        val start = row * w + right + offset
        px.fill(-1, start, start + 18)
        return px
    }

    @Test fun cornersCanMoveOneRowEitherWayButNoFarther() {
        val ref = stroke(80, 2)
        for (dy in listOf(-1, 1)) {
            assertEquals(1.0, delta(ref, stroke(80 + dy, 3)), 0.0)
            assertEquals(8.0, delta(ref, stroke(80 + 2 * dy, 3)), 0.0)
            assertEquals(8.0, delta(ref, stroke(80 + dy, 4)), 0.0)
        }
    }

    @Test fun anEdgeMarkAloneDoesNotPickUpAnUnrelatedStrokeOneRowAway() {
        val bare = stroke(80, 2)
        bare.fill(bare[0], 80 * w + right + 1, 80 * w + right + 20)
        val (_, other) = CardOverflow.measurePair(screen(bare), screen(stroke(79, 3)))
        assertEquals(1.0, other.extents[2], 0.0)
    }
}
