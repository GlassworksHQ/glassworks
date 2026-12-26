/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FlowRowTest {
    /** Where views of these widths, each 20 tall, come to stand in [w]: x and row. The last one is the row's end. */
    private fun places(w: Int, vararg wide: Int, centered: Boolean = false): List<Pair<Int, Int>> {
        val row = FlowRow(ApplicationProvider.getApplicationContext(), gap = 10, lines = 5).apply { this.centered = centered }
        wide.forEach { row.addView(object : View(row.context) { override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(it, 20) }) }
        row.last = row.getChildAt(row.childCount - 1)
        row.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        row.layout(0, 0, w, row.measuredHeight)
        return (0 until row.childCount).map { row.getChildAt(it) }.map { it.left to it.top / 25 }
    }

    @Test fun theLastOneStandsAtTheEndOfItsRow() = assertEquals(listOf(0 to 0, 110 to 0, 250 to 0), places(300, 100, 100, 50))

    @Test fun theLastOneIsNeverAloneOnARow() {
        assertEquals("the one before it comes along", listOf(0 to 0, 0 to 1, 200 to 1), places(250, 100, 100, 50))
        assertEquals("not where that has no room beside it", listOf(0 to 0, 40 to 0, 145 to 1), places(250, 30, 140, 105))
        assertEquals("nor from a row of its own", listOf(0 to 0, 200 to 1), places(250, 220, 50))
        assertEquals("nor where every row is in the middle", listOf(20 to 0, 130 to 0, 100 to 1), places(250, 100, 100, 50, centered = true))
    }
}
