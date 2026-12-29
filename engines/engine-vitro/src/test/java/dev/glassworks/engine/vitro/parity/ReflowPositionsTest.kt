/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReflowPositionsTest {
    private fun checkRows(scale: Double, rtl: Boolean, split: Boolean, shift: Int = -1, moveY: Boolean = false): Double {
        val widths = listOf(40.0, 60.0, 40.0)
        // Three items, each a single label. The old layout has different advances.
        val joined = listOf(22.0, 70.0, 138.0)
        val separate = listOf(80.0, 70.0, 80.0)
        val labels = widths.mapIndexed { i, width ->
            val left = (if (split) separate else joined)[i]
            val x = if (rtl) 200 - left - width else left
            fun snap(value: Double) = Math.round(value * scale) / scale
            ReflowPositions.Label(
                i, snap(x) + if (shift == i && !moveY) 24 else 0,
                snap(12.0 + if (split) i * 32 else 0) + if (shift == i && moveY) 24 else 0,
                snap(width), 0.0, 0.0,
            )
        }
        return ReflowPositions.offsets(labels, 100.0, 12.0, if (split) 80.0 else 200.0, rtl).max()
    }

    @Test
    fun aSplitAndAJoinCheckEachLabelInBothDirections() {
        for (density in listOf(1.0, 1.33, 1.5, 2.0, 2.625)) for (rtl in listOf(false, true)) for (split in listOf(false, true)) {
            assertTrue(checkRows(density, rtl, split) <= 1.5)
            for (i in 0..2) for (y in listOf(false, true)) assertTrue(checkRows(density, rtl, split, i, y) > POSITION_LIMIT)
        }
    }

    @Test
    fun anOverlappingOrReorderedJoinCannotPassOnTheRowsCenter() {
        fun worst(vararg x: Int) = ReflowPositions.offsets(
            x.mapIndexed { i, left -> ReflowPositions.Label(i, left.toDouble(), 12.0, 40.0, 0.0, 0.0) },
            100.0, 12.0, 200.0, false,
        ).max()
        assertEquals(0.0, worst(32, 80, 128), 0.01)
        assertTrue(worst(80, 80, 80) > POSITION_LIMIT)
        assertTrue(worst(32, 128, 80) > POSITION_LIMIT)
        assertTrue(worst(32, 73, 135) > POSITION_LIMIT)
    }

    @Test
    fun touchRowsHaveNoVerticalGapAndAChipAloneStaysShort() {
        fun label(i: Int, y: Double) = ReflowPositions.Label(i, 30.0, y, 40.0, 0.0, 0.0, chip = i == 2)
        val row = listOf(label(0, 20.0), label(1, 60.0), label(2, 92.0))
        assertEquals(0.0, ReflowPositions.offsets(row, 50.0, 20.0, 70.0, false, touch = true).max(), 0.01)
        val displaced = row.take(2) + label(2, 108.0)
        assertTrue(ReflowPositions.offsets(displaced, 50.0, 20.0, 70.0, false, touch = true).last() > POSITION_LIMIT)
    }

    @Test
    fun theValueAndTheChipKeepTheirOwnInsetsAndTheNameAndValueWrapTogether() {
        fun label(item: Int, x: Double, w: Double, before: Double, after: Double) =
            ReflowPositions.Label(item, x, 20.0, w, before, after)
        val row = listOf(label(0, 24.0, 80.0, 24.0, 0.0), label(0, 108.0, 36.0, 4.0, 2.0), label(1, 164.0, 30.0, 10.0, 32.0))
        assertEquals(0.0, ReflowPositions.offsets(row, 113.0, 20.0, 240.0, false).max(), 0.01)
        assertTrue(ReflowPositions.offsets(row, 113.0, 20.0, 160.0, false).last() > POSITION_LIMIT)
    }
}
