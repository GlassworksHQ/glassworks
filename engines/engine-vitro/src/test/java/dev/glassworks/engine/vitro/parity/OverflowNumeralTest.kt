/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Run 51681603168, b112, w150/clock-analog-large-roman-date: the dial is wider than its card, and its "IV" runs out of the
 * right side, the I on the card's edge and the V a px or two past it. Vitro's is 0.4 px right of HA's, so one antialiased
 * column more counts as ink in HA. Unscaled crops from (286, 5920), the next card included.
 */
class OverflowNumeralTest {
    private val w = 526
    private val h = 412
    private val right = 245
    private val web = crop("web")
    private val vitro = crop("vitro")
    private val rows = 266..282

    private fun crop(side: String): IntArray =
        ImageIO.read(requireNotNull(javaClass.getResource("numeral-$side.png"))).getRGB(0, 0, w, h, null, 0, w)

    private fun screen(px: IntArray) =
        CardOverflow.Screen(px, w, h, intArrayOf(20, 20, 225, 372), listOf(intArrayOf(281, 20, 225, 372)))

    private fun delta(a: IntArray, b: IntArray): Double {
        val (one, two) = CardOverflow.measurePair(screen(a), screen(b))
        return CardOverflow.worst(one, two, 12).first
    }

    /** Vitro's with its V changed: [edit] gets the px and where the row starts right of the card. */
    private fun changed(edit: (IntArray, Int) -> Unit) = vitro.clone().also { for (y in rows) edit(it, y * w + right) }

    private fun fails(vitro: IntArray) {
        assertTrue(delta(web, vitro) > ParityGates.MAX_OVERFLOW_PX)
        assertTrue(delta(vitro, web) > ParityGates.MAX_OVERFLOW_PX)
    }

    @Test fun aNumberAFractionOfAPxAsideIsTheSameNumber() {
        assertEquals(0.584, delta(web, vitro), 0.001)
        assertEquals(0.584, delta(vitro, web), 0.001)
    }

    @Test fun aNumberCutOffStillFails() = fails(changed { px, at -> px.fill(px[at + 25], at + 13, at + 19) })

    @Test fun aNumberPushedOutStillFails() = fails(changed { px, at ->
        px.copyInto(px, at + 5, at + 2, at + 19)
        px.fill(px[at + 25], at + 2, at + 5)
    })

    @Test fun oneStrokeInTheNumbersPlaceStillFails() = fails(changed { px, at ->
        px.fill(px[at + 25], at + 2, at + 19)
        if (at / w == 270) px.fill(0xffb7b7b7.toInt(), at + 3, at + 18)
    })
}
