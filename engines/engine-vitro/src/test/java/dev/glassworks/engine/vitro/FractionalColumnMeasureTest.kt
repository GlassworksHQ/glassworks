/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.content.Context
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import dev.glassworks.engine.vitro.cards.FractionalColumn
import dev.glassworks.engine.vitro.cards.FractionalHeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "384dpi")
class FractionalColumnMeasureTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    /** A 64 CSS px field measures 153 px. The column gives some of them 154. Another line adds 48 whole px. */
    private class Row(context: Context) : View(context), FractionalHeight {
        var measures = 0
        var text = "Hall"
            set(value) { field = value; requestLayout() }

        override fun fractionalHeight() = (64 + text.count { it == '\n' } * 20) * resources.displayMetrics.density

        override fun onMeasure(w: Int, h: Int) {
            measures++
            setMeasuredDimension(MeasureSpec.getSize(w), resolveSize(fractionalHeight().toInt(), h))
        }
    }

    private fun FractionalColumn.pass() {
        measure(MeasureSpec.makeMeasureSpec(778, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    }

    @Test fun onlyChangedRowsNeedASecondMeasure() {
        val column = FractionalColumn(context)
        val rows = List(20) { Row(context).also { column.addView(it, MATCH_PARENT, WRAP_CONTENT) } }
        fun count(): Int {
            rows.forEach { it.measures = 0 }
            column.pass()
            return rows.sumOf { it.measures }
        }
        val first = count()
        val second = count()
        val third = count()
        column.layout(0, 0, column.measuredWidth, column.measuredHeight)
        rows.first().text = "Hall\nLight"
        val changed = count()
        val rest = rows.drop(1).sumOf { it.measures }
        assertEquals(3120, column.measuredHeight)
        assertEquals(202, rows.first().measuredHeight)
        // All 20 at their own height, then only the 12 whose 153 px became 154.
        assertEquals(32, first)
        assertTrue("repeated before layout: $second, $third", second <= 20 && third <= 20)
        assertEquals(0, rest)
        assertTrue(changed <= 2)
        assertTrue(count() <= 1)
    }

    @Test fun onlyOneRowMeasuresFreelyAgainBetweenPasses() {
        val column = FractionalColumn(context)
        val rows = List(20) { Row(context).also { column.addView(it, MATCH_PARENT, WRAP_CONTENT) } }
        column.pass()
        rows.first().text = "Hall\nLight"
        column.contentChanged(rows.first())
        repeat(2) { pass ->
            rows.forEach { it.measures = 0 }
            column.pass()
            assertEquals(202, rows.first().measuredHeight)
            assertEquals(3120, column.measuredHeight)
            assertEquals(if (pass == 0) 2 else 1, rows.first().measures)
            assertTrue(rows.drop(1).all { it.measures <= 1 })
        }
    }

    @Test fun aRowTakesItsOwnHeightToTheNextColumn() {
        val first = FractionalColumn(context)
        val row = Row(context)
        first.addView(row, MATCH_PARENT, WRAP_CONTENT)
        first.pass()
        assertEquals(154, row.measuredHeight)
        first.removeView(row)
        assertEquals(WRAP_CONTENT, row.layoutParams.height)
        val next = FractionalColumn(context)
        next.addView(Row(context), MATCH_PARENT, WRAP_CONTENT)
        next.addView(row)
        next.pass()
        assertEquals(153, row.measuredHeight)
        next.removeView(row)
        first.addView(row)
        first.pass()
        assertEquals(154, row.measuredHeight)
        row.layoutParams.height = 190
        first.removeAllViews()
        assertEquals(190, row.layoutParams.height)
    }
}
