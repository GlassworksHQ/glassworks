/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SectionsColumnEdgesTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val densities = listOf(213, 160, 240, 280, 320, 360, 420, 480, 560)

    @Test fun columnCountStillFollowsTheWidthLeftByTheNavigationDock() {
        val dashboard = LovelaceParser.parseDashboard(JSONObject("""
            {"views":[{"type":"sections","max_columns":4,"sections":[
              {"type":"grid","column_span":4,"cards":[{"type":"heading","heading":"Desk"}]}
            ]}]}
        """))
        fun frame(v: View): SectionsViewLayout? {
            if (v is SectionsViewLayout) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) frame(v.getChildAt(i))?.let { return it }
            return null
        }
        for (dpi in densities) {
            RuntimeEnvironment.setQualifiers("w1200dp-h720dp-land-${dpi}dpi")
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            val activity = controller.get()
            for (docked in listOf(false, true)) {
                val page = VitroView(activity, EntityStore(), 0xFF000000.toInt())
                page.useTestSession()
                page.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", !docked))
                page.setDashboard(dashboard, null)
                activity.setContentView(page)
                ShadowLooper.idleMainLooper()
                val w = (1200 * dpi / 160.0).roundToInt()
                val h = (720 * dpi / 160.0).roundToInt()
                // The first layout posts a rebuild when the initial Android viewport differs.
                repeat(2) {
                    page.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                    page.layout(0, 0, w, h)
                    ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
                // Three 320 px columns plus four 32 px gaps fit in 1200, but not in 944.
                assertEquals("$dpi dpi docked=$docked", if (docked) 2 else 3, requireNotNull(frame(page)).columnCount)
            }
            controller.pause().stop().destroy()
        }
    }

    @Test fun fullCardsEndAtTheSamePixelAsTheirSection() {
        // The 4/3 zoom parity page places a two-column section after a four-column section.
        // Android uses 213 dpi and draws the second section from 1058 to 1489. The card
        // inside it lost another pixel when its 24 tracks started over at 431 whole pixels.
        val saved = HaLocale.current
        try {
            RuntimeEnvironment.setQualifiers("+213dpi")
            val context = RuntimeEnvironment.getApplication()
            val dp = 213 / 160f
            for (rtl in listOf(false, true)) {
                HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
                val grid = HaGridLayout(context, 6, 24 * dp, 31, stretch = false)
                val page = SectionsViewLayout(context, 24 * dp, 31, 150 * dp, grid, null, null)
                page.columnCount = 6
                for (span in listOf(4, 2, 3, 1)) {
                    val section = HaGridLayout(context, span * 12, 8 * dp, 10, stretch = true)
                    section.addView(View(context), HaGridLayout.LayoutParams(span * 12, fixedHeight = 70))
                    grid.addView(section, HaGridLayout.LayoutParams(span))
                }
                page.measure(MeasureSpec.makeMeasureSpec(1620, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                page.layout(0, 0, 1620, page.measuredHeight)
                val second = grid.getChildAt(1)
                assertEquals(if (rtl) 131 else 1058, grid.left + second.left)
                assertEquals(431, second.width)
                for (i in 0 until grid.childCount) {
                    val section = grid.getChildAt(i) as HaGridLayout
                    assertEquals(0, section.getChildAt(0).left)
                    assertEquals(section.width, section.getChildAt(0).right)
                }
            }
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    @Test fun eachSpanEndsAtItsOwnEdge() {
        val saved = HaLocale.current
        try {
            for (dpi in densities) {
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
