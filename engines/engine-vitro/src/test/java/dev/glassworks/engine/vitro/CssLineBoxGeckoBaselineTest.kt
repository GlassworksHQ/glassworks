/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Paint
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * GeckoView stacks a block's line boxes unrounded and snaps each line's baseline to the device px nearest its exact
 * place. A 150 px media control's name, "Living Room" over "Speaker" (14 px Roboto on 22.4 px lines, 33.6 device px at
 * 1.5x, its baseline 23.8 px under each line's top), has its baselines at 24 and 57: 33 px apart. The device run's HA
 * drew them so (run 46932897871, `w150/media-control`), where Vitro's lines of 34 px each put the second a px lower and
 * everything under it too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CssLineBoxGeckoBaselineTest {
    private val text = "Living Room\nSpeaker"

    /** The ascent and height [span] gives each line (first char at 0, the second at 12), in a layout pass. */
    private fun lines(span: CssLineBoxSpan): List<Pair<Int, Int>> = listOf(0 to 12, 12 to text.length).map { (start, end) ->
        val fm = Paint.FontMetricsInt()
        span.chooseHeight(text, start, end, 0, 0, fm)
        -fm.ascent to fm.descent - fm.ascent
    }

    @Test
    fun `each baseline lands on the px nearest its exact place, the lines stacked unrounded`() {
        val span = CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, 24f, 9.6f), cumulative = true, baselineAbove = 23.8f)
        val (first, second) = lines(span)
        // 0 + 23.8 is 24; 33.6 + 23.8 = 57.4 is 57, 23 under the second line's top at 34.
        assertEquals(24 to 34, first)
        assertEquals(23 to 33, second)
        // The baselines 33 px apart and the block 67 px tall (2 x 33.6 = 67.2), not 34 and 68.
        assertEquals(33, 34 - first.first + second.first)
        assertEquals(67, first.second + second.second)
    }

    @Test
    fun `a layout pass from the first line again starts over`() {
        val span = CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, 24f, 9.6f), cumulative = true, baselineAbove = 23.8f)
        val once = lines(span)
        assertEquals(once, lines(span))
    }

    @Test
    fun `without Gecko's split each line keeps its own rounded one, as before`() {
        // The logbook's dates (cumulative only): the box's edges stack unrounded, each baseline at the line's rounded split.
        val span = CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, 24f, 9.6f), cumulative = true)
        assertEquals(listOf(24 to 34, 24 to 33), lines(span))
    }
}
