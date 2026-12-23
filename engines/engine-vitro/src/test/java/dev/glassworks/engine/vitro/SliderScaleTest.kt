/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.SliderScale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A slider's steps as `ha-control-slider` takes them: `boundedValue(value + step)`, from wherever the value is (#3583). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SliderScaleTest {
    private fun scale(min: Double, max: Double, step: Double) = SliderScale(min, max, step, "", null) {}

    /** An arrow key's presses from [from], until the value stays. */
    private fun SliderScale.presses(from: Double, by: Int): List<Double> {
        val out = arrayListOf(from)
        while (out.size < 40) {
            val v = out.last()
            val to = (index(v) + by).coerceIn(0, steps(v))
            if (to == index(v)) break
            out += moved(v, to)
        }
        return out
    }

    @Test fun aValueOffTheStepsMovesByWholeStepsToTheEnd() {
        assertEquals(listOf(7.0, 9.0, 10.0), scale(0.0, 10.0, 2.0).presses(7.0, 1))
        assertEquals(listOf(7.0, 5.0, 3.0, 1.0, 0.0), scale(0.0, 10.0, 2.0).presses(7.0, -1))
        assertEquals("a range that isn't whole steps", listOf(1.0, 11.0, 21.0, 25.0), scale(1.0, 25.0, 10.0).presses(1.0, 1))
        assertEquals("Home and End", listOf(0.0, 10.0), scale(0.0, 10.0, 2.0).let { listOf(it.moved(7.0, 0), it.moved(7.0, it.steps(7.0))) })
    }

    @Test fun aValueOnTheStepsKeepsOneCountOfThem() {
        val s = scale(30.0, 80.0, 5.0)
        assertEquals(List(11) { 10 }, List(11) { s.steps(30.0 + 5 * it) })
        assertEquals(List(11) { it }, List(11) { s.index(30.0 + 5 * it) })
        val tenths = scale(7.0, 35.0, 0.1)
        assertEquals(143, tenths.index(21.3))
        assertEquals("no float noise", 21.4, tenths.moved(21.3, 144), 0.0)
    }

    @Test fun aFineStepMoves() {
        val s = scale(0.0, 1.0, 0.0001)
        assertEquals(0.5001, s.moved(0.5, s.index(0.5) + 1), 0.0)
        assertEquals(0.5001, s.valueAt(s.fractionOf(0.5001)), 0.0)
    }

    @Test fun theValueReadOutIsAMultipleOfTheStepAsInHa() {
        // `steppedValue` is `Math.round(value / step) * step`, wherever the range starts: HA reads a 1 of 1-9 by twos as "2".
        assertEquals("2", scale(1.0, 9.0, 2.0).text(1.0))
        assertEquals("9", scale(1.0, 9.0, 2.0).text(9.0))
    }
}
