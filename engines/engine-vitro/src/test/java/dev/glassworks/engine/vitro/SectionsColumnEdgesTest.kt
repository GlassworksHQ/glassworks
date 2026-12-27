/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SectionsColumnEdgesTest {
    @Test fun eachSpanEndsAtItsOwnEdge() {
        val saved = HaLocale.current
        try {
            for (dpi in listOf(213, 160, 240, 280, 320, 360, 420, 480, 560)) {
                RuntimeEnvironment.setQualifiers("+${dpi}dpi")
                for (rtl in listOf(false, true)) {
                    HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
                    for (cols in 1..4) for (sidebar in listOf(false, true)) {
                        checkEdges(dpi, rtl, cols, sidebar, true)
                        checkEdges(dpi, rtl, cols, sidebar, false)
                    }
                }
            }
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    private fun checkEdges(dpi: Int, rtl: Boolean, cols: Int, sidebar: Boolean, capped: Boolean) {
        val context = RuntimeEnvironment.getApplication()
        val dp = dpi / 160.0
        val gap = 24 * dp
        val max = 150 * dp
        val count = cols + if (sidebar) 1 else 0
        val width = ((if (capped) 1080 else count * 146 + 24) * dp).roundToInt()
        val grid = HaGridLayout(context, cols, gap.toFloat(), 8, stretch = false)
        val side = if (sidebar) View(context) else null
        val page = SectionsViewLayout(context, gap.toFloat(), 8, max.toFloat(), grid, null, side)
        page.columnCount = count
        val cases = mutableListOf<Pair<Int, Int>>()
        for (span in 1..cols) for (col in 0..cols - span) {
            fun add(column: Int, n: Int) {
                if (n <= 0) return
                grid.addView(View(context), HaGridLayout.LayoutParams(n, fixedHeight = 10))
                cases.add(column to n)
            }
            add(0, col)
            add(col, span)
            add(col + span, cols - col - span)
        }
        page.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        page.layout(0, 0, width, page.measuredHeight)
        val id = "$dpi dpi rtl=$rtl columns=$cols sidebar=$sidebar capped=$capped"
        assertEquals(id, count, page.columnCount)
        val track = minOf(max, (width - (count + 1) * gap) / count)
        val inset = (width - count * track - (count - 1) * gap) / 2
        fun check(col: Int, span: Int, left: Int, right: Int) {
            val a = inset + col * (track + gap)
            val b = a + span * track + (span - 1) * gap
            val key = "$id at $col span $span"
            assertEquals("$key left", (if (rtl) width - b else a).roundToInt(), left)
            assertEquals("$key right", (if (rtl) width - a else b).roundToInt(), right)
        }
        for ((i, cell) in cases.withIndex()) {
            val v = grid.getChildAt(i)
            check(cell.first, cell.second, grid.left + v.left, grid.left + v.right)
        }
        if (side != null) check(cols, 1, side.left, side.right)
    }
}
