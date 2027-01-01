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
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.SidebarColumn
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

    private val densities = listOf(213, 160, 240, 280, 320, 360, 420, 480, 520, 560)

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

    @Test fun innerTracksUseTheFractionalSectionWidth() {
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
                val grid = HaGridLayout(context, 6, 24 * dp, 31f, stretch = false)
                val page = SectionsViewLayout(context, 24 * dp, 31f, 150 * dp, grid, null, null)
                page.columnCount = 6
                for (span in listOf(4, 2, 1, 3)) {
                    val section = HaGridLayout(context, span * 12, 8 * dp, 10f, stretch = true)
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
                    val card = section.getChildAt(0)
                    if (i == 3) {
                        // GeckoView measures the 36 tracks at 6.05 CSS px at 213 and 420 dpi.
                        val lp = card.layoutParams as HaGridLayout.LayoutParams
                        assertEquals(497.8f, lp.exactWidthCss, .001f)
                        assertEquals(662, card.width)
                    } else {
                        assertEquals(0, card.left)
                        assertEquals(section.width, card.right)
                    }
                }
            }
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    private fun View.drawAt(width: Int) {
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layout(0, 0, width, measuredHeight)
    }

    @Test fun partialCardsInTheSidebarUseItsActualEdges() {
        RuntimeEnvironment.setQualifiers("+213dpi")
        val context = RuntimeEnvironment.getApplication()
        val dp = 213 / 160f
        val saved = HaLocale.current
        try {
            for (rtl in listOf(false, true)) {
                HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
                for (mode in listOf("docked", "stacked", "tabs")) {
                    val side = SidebarColumn(context, 8f)
                    val grid = HaGridLayout(context, 12, 8 * dp, 8f, stretch = true)
                    for (span in listOf(6, 6, 6, 3)) grid.addView(View(context), HaGridLayout.LayoutParams(span, fixedHeight = 40))
                    side.addView(grid, ViewGroup.LayoutParams(-1, -2))
                    val page = SectionsViewLayout(context, 32 * dp, 8f, 500 * dp, View(context), null, side, mode == "tabs")
                    page.singleColumn = mode != "docked"
                    page.columnCount = if (page.singleColumn) 1 else 4
                    page.sidebarTab = mode == "tabs"
                    page.drawAt(if (page.singleColumn) 437 else 1620)
                    // 1620 − 5 × 42.6 leaves four 351.75 px columns. One starts at 1225.65.
                    // The stacked and tabbed section starts at 42.6 and spans 351.8 px.
                    assertEquals(mode, if (rtl) 0 else 181, grid.getChildAt(1).left)
                    assertEquals(mode, 170, grid.getChildAt(1).width)
                    assertEquals(mode, 80, grid.getChildAt(3).width)
                }
            }
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    @Test fun resizingATabCanChangeOnlyTheGridFraction() {
        RuntimeEnvironment.setQualifiers("+213dpi")
        val context = RuntimeEnvironment.getApplication()
        val dp = 213 / 160f
        val grid = HaGridLayout(context, 1, 8 * dp, 8f, stretch = false)
        val section = HaGridLayout(context, 12, 8 * dp, 8f, stretch = true)
        section.addView(View(context), HaGridLayout.LayoutParams(6, fixedHeight = 40))
        grid.addView(section, HaGridLayout.LayoutParams(1))
        val page = SectionsViewLayout(context, 8 * dp, 8f, 480 * dp, grid, null, View(context), true)
        page.singleColumn = true
        page.columnCount = 1
        for (w in listOf(700, 701, 700)) {
            page.drawAt(w)
            assertEquals(639, grid.width)
            val lp = section.layoutParams as HaGridLayout.LayoutParams
            assertEquals("width=$w", if (w == 700) -.5f else 0f, lp.originFraction, .001f)
        }
    }

    @Test fun hiddenSidebarSectionsWaitForTheirNextVisibleWidth() {
        RuntimeEnvironment.setQualifiers("+213dpi")
        val context = RuntimeEnvironment.getApplication()
        val dp = 213 / 160f
        val side = SidebarColumn(context, 8f)
        val section = HaGridLayout(context, 12, 8 * dp, 8f, stretch = true)
        section.addView(View(context), HaGridLayout.LayoutParams(6, fixedHeight = 40))
        side.addView(section, ViewGroup.LayoutParams(-1, -2))
        val page = SectionsViewLayout(context, 32 * dp, 8f, 500 * dp, View(context), null, side)
        page.columnCount = 4
        page.drawAt(1620)
        assertEquals(351, section.measuredWidth)
        side.visibility = View.GONE
        page.drawAt(1280)
        assertEquals(351, section.measuredWidth)
        side.visibility = View.VISIBLE
        page.drawAt(1280)
        assertEquals(266, section.measuredWidth)
        section.visibility = View.GONE
        section.drawAt(266)
        page.drawAt(1620)
        assertEquals(false, section.isLayoutRequested)
        section.visibility = View.VISIBLE
        page.drawAt(1620)
        assertEquals(351, section.width)
    }

    @Test fun sidebarTabRecalculatesItsFractionWithoutAnIntegerWidthChange() {
        RuntimeEnvironment.setQualifiers("+213dpi")
        val context = RuntimeEnvironment.getApplication()
        val dp = 213 / 160f
        val side = SidebarColumn(context, 8f)
        val section = HaGridLayout(context, 12, 8 * dp, 8f, stretch = true)
        val cell = HaGridLayout.LayoutParams(6, fixedHeight = 40)
        section.addView(View(context), cell)
        side.addView(section, ViewGroup.LayoutParams(-1, -2))
        val page = SectionsViewLayout(context, 8 * dp, 8f, 480 * dp, View(context), null, side, true)
        page.singleColumn = true
        page.columnCount = 1
        page.sidebarTab = true
        for (w in listOf(700, 701, 700)) {
            page.drawAt(w)
            assertEquals(639, section.width)
            assertEquals("width=$w", if (w == 700) -.5f else 0f, cell.originFraction, .001f)
        }
    }

    @Test fun roundedTracksKeepTheirWidthAtTheLastEdge() {
        val saved = HaLocale.current
        try {
            for (rtl in listOf(false, true)) {
                HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
                fun check(dpi: Int, width: Int, cols: Int, span: Int, expectedWidth: Int) {
                    RuntimeEnvironment.setQualifiers("+${dpi}dpi")
                    val context = RuntimeEnvironment.getApplication()
                    val dp = dpi / 160f
                    val grid = HaGridLayout(context, cols, 32 * dp, 8f, stretch = false)
                    val tracks = span * 12
                    val section = HaGridLayout(context, tracks, 8 * dp, 8f, stretch = true)
                    for (n in listOf(tracks, tracks / 2, tracks / 2, 1, tracks - 2, 1)) {
                        section.addView(View(context), HaGridLayout.LayoutParams(n, fixedHeight = 40))
                    }
                    grid.addView(section, HaGridLayout.LayoutParams(span))
                    val page = SectionsViewLayout(context, 32 * dp, 8f, 500 * dp, grid, null, null)
                    page.columnCount = cols
                    page.drawAt(width)
                    val card = section.getChildAt(0)
                    val id = "$dpi dpi width=$width rtl=$rtl"
                    assertEquals(id, expectedWidth, card.width)
                    assertEquals(id, if (rtl) section.width - expectedWidth else 0, card.left)
                    val exact = (card.layoutParams as HaGridLayout.LayoutParams).exactWidthCss * dp
                    assertEquals(id, exact, requireNotNull(ExactOrigin.exactWidthOf(card, card.measuredWidth)), .001f)
                    if (dpi == 420 && width == 4258) {
                        for (i in 1..2) assertEquals(id, 1513, section.getChildAt(i).width)
                        for (i in listOf(3, 5)) assertEquals(id, 64, section.getChildAt(i).width)
                    }
                }
                check(213, 1044, 2, 2, 959)
                check(420, 4250, 4, 3, 3041)
                check(420, 4258, 4, 3, 3047)
                check(560, 4263, 4, 4, 4040)
            }
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    @Test fun halfAnAppUnitRoundsUpBeforeTheCardEdgesAreSnapped() {
        // At 560 dpi the 3-column section is 1331.75 px. After 35 gaps of 28 px
        // its tracks are 167.5 app units each. A Float loses the tie (167.49999455).
        RuntimeEnvironment.setQualifiers("+560dpi")
        val context = RuntimeEnvironment.getApplication()
        val grid = HaGridLayout(context, 4, 112, 8, stretch = false)
        val section = HaGridLayout(context, 36, 28, 8, stretch = true)
        val lp = HaGridLayout.LayoutParams(36, fixedHeight = 40)
        section.addView(View(context), lp)
        grid.addView(section, HaGridLayout.LayoutParams(3))
        val page = SectionsViewLayout(context, 112f, 8f, 1750f, grid, null, null)
        page.columnCount = 4
        page.drawAt(2037)
        assertEquals(380.8f, lp.exactWidthCss, .001f)
    }

    @Test fun eachSpanEndsAtItsOwnEdge() {
        val saved = HaLocale.current
        try {
            for (dpi in densities) {
                RuntimeEnvironment.setQualifiers("+${dpi}dpi")
                for (rtl in listOf(false, true)) {
                    HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
                    for (cols in 1..4) for (sidebar in listOf(false, true)) {
                        for (capped in listOf(true, false)) {
                            checkEdges(dpi, rtl, cols, sidebar, capped, 24, 150)
                            checkEdges(dpi, rtl, cols, sidebar, capped, 32, 500)
                        }
                    }
                }
            }
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    private fun checkEdges(dpi: Int, rtl: Boolean, cols: Int, sidebar: Boolean, capped: Boolean, spacing: Int, limit: Int) {
        val context = RuntimeEnvironment.getApplication()
        val dp = dpi / 160.0
        val gap = spacing * dp
        val max = limit * dp
        val count = cols + if (sidebar) 1 else 0
        val width = ((if (capped) count * (limit + spacing) + 101 else count * (limit - 39) + spacing) * dp).roundToInt() + 1
        val grid = HaGridLayout(context, cols, gap.toFloat(), 8f, stretch = false)
        val side = if (sidebar) View(context) else null
        val page = SectionsViewLayout(context, gap.toFloat(), 8f, max.toFloat(), grid, null, side)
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
        val id = "$dpi dpi rtl=$rtl columns=$cols sidebar=$sidebar capped=$capped width=$width gap=$spacing"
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
