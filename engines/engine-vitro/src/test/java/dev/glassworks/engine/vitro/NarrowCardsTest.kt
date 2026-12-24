/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLine
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.GlanceBar
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.GlanceGrid
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.LineChartSpec
import dev.glassworks.engine.vitro.cards.PlantStatusCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Cards 44 and 64 CSS px wide: a part of a stack or a grid in a 150 px column (#3712, #3765, #4123, #4124). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class NarrowCardsTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val now = 1_794_470_400_000L

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun <T : View> T.laidOut(css: Float): T = apply {
        measure(View.MeasureSpec.makeMeasureSpec((css * 1.5f).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun names(card: View): List<TextView> = all(card).filterIsInstance<TextView>().filter { it.text.startsWith("Lamp") }

    private fun top(v: View, card: View) = generateSequence(v) { it.parent as? View }.takeWhile { it !== card }.sumOf { it.top }

    @Test fun glanceEntitiesGoUnderEachOtherWhereTheirPaddingAloneIsTooWide() {
        val ctx = chartTestContext(now)
        for (i in 1..3) ctx.store.putLocal(EntityState("light.l$i", "on", mapOf("friendly_name" to "Lamp $i")))
        val card = GlanceCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "glance", "entities": ["light.l1", "light.l2", "light.l3"]}""")))
        fun rows() = names(card).map { top(it, card) }.distinct().size
        card.laidOut(324f)
        assertEquals("side by side", 1, rows())
        val one = card.height
        // 44 less its border and 32 px of padding leaves 10: one entity of 8 px a line.
        card.laidOut(44f)
        assertEquals("under each other", 3, rows())
        assertEquals("two rows of 112.8 px more", one + 2 * 112.8f * 1.5f, card.height.toFloat(), 1.5f)
        // 18 px hold two.
        card.laidOut(52f)
        assertEquals("two on the first line", listOf(2, 1), names(card).groupBy { top(it, card) }.values.map { it.size })
        card.laidOut(324f)
        assertEquals("and side by side again", 1 to one, rows() to card.height)
    }

    /** Where a line's last entity goes under: a column of just under the 8 px, whatever the card shows, from either side. */
    @Test fun theyWrapAtTheSameWidthWhateverTheyShow() {
        try {
            for (language in listOf("en", "he")) for (shows in listOf("", """, "show_name": false""", """, "show_name": false, "show_state": false""")) {
                HaLocale.set(FrontendLocale(language = language), notify = false)
                val ctx = chartTestContext(now)
                val what = "$language$shows"
                val five = List(5) { """{"entity": "light.l$it"}""" }.joinToString()
                for (i in 0..4) ctx.store.putLocal(EntityState("light.l$i", "on", mapOf("friendly_name" to "Lamp $i")))
                val card = GlanceCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "glance", "columns": 5, "entities": [$five]$shows}""")))
                val grid = all(card).filterIsInstance<GlanceGrid>().single()
                fun rows() = (0 until grid.childCount).map { (grid.getChildAt(it) as ViewGroup).childCount }
                // 32 px of padding and the 1 px border (1 device px) each side: 40 px are left at 74, 39.3 at 72.67.
                card.laidOut(74f)
                assertEquals("$what: 40 px hold five", listOf(5), rows())
                val item = grid.cells[4].view!!
                card.laidOut(72.67f)
                assertEquals("$what: less doesn't", listOf(4, 1), rows())
                val first = grid.cells[0].view!!
                assertEquals("$what: the last starts a line where the first one did", first.left, item.left)
                assertEquals("$what: from the page's side", language == "he", first.left > grid.cells[1].view!!.left)
                // Settled: the same width again measures nothing and moves nothing.
                val passes = grid.columnPasses
                val row = item.parent
                card.laidOut(72.67f)
                assertEquals("$what: measured once", passes, grid.columnPasses)
                assertSame(row, item.parent)
            }
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
        }
    }

    @Test fun aPictureGlancesIconRunsOverTheBarsPadding() {
        val bar = GlanceBar(activity).apply {
            setPadding(24, 6, 12, 6)
            addView(View(activity).apply { setBackgroundColor(Color.WHITE); minimumWidth = 60; minimumHeight = 60 }, ViewGroup.LayoutParams(60, 60))
        }
        bar.laidOut(44f)
        val drawn = Bitmap.createBitmap(66, 72, Bitmap.Config.ARGB_8888).also { bar.draw(Canvas(it)) }
        assertEquals("up to the card's edge", Color.WHITE, drawn.getPixel(63, 30))
    }

    @Test fun aPlantsNameKeepsItsWordsWhole() {
        val ctx = chartTestContext(now)
        for (picture in listOf("", "/local/fern.png")) {
            val more = if (picture.isEmpty()) emptyMap() else mapOf("entity_picture" to picture)
            ctx.store.putLocal(EntityState("plant.fern", "ok", mapOf<String, Any>("friendly_name" to "Wintergarden Fern", "moisture" to 12) + more))
            val card = PlantStatusCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "plant-status", "entity": "plant.fern"}"""))).laidOut(64f)
            val title = all(card).filterIsInstance<TextView>().single { "Fern" in it.text }
            assertEquals(listOf("Wintergarden", "Fern"), title.text.toString().split('\n'))
        }
    }

    /** A view that's kept comes back at the same size, with nothing in it measured again: it must still run past the card. */
    @Test fun aPlantCardThatComesBackStillRunsPastItsEdge() {
        val ctx = chartTestContext(now)
        val readings = mapOf("moisture" to 12, "temperature" to 21.5, "brightness" to 1830)
        // One spills at a time: a readings row past the card under a short name, and a long name over no readings.
        for ((name, shown) in listOf("Fern" to readings, "Wintergarden Fern" to emptyMap())) {
            ctx.store.putLocal(EntityState("plant.fern", "ok", mapOf<String, Any>("friendly_name" to name) + shown))
            val card = PlantStatusCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "plant-status", "entity": "plant.fern"}""")))
            val page = FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(96, ViewGroup.LayoutParams.WRAP_CONTENT)) }
            activity.setContentView(page)
            shadowOf(Looper.getMainLooper()).idle()
            val column = card.getChildAt(0) as ViewGroup
            assertFalse("$name: runs past", column.clipChildren)
            page.removeView(card)
            assertTrue("$name: lets go", column.clipChildren)
            page.addView(card)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("$name: runs past again", column.clipChildren)
        }
    }

    private fun chart(css: Float): ChartScene {
        val times = DoubleArray(9) { now + it * 3_600_000.0 }
        val line = ChartLine(times, DoubleArray(9) { 1012.0 + it }, Color.BLUE)
        return HaLineChart.scene(LineChartSpec(listOf(line), now, now + 8 * 3_600_000L, "hPa", 250f, containLabel = false), css, chartTestContext(now))
    }

    /** state-history-chart-line's grid (15, the labels, 1, 20) in a chart narrower than its labels. */
    @Test fun aHistoryGraphWithNoRoomLeftIsALineBesideItsLabels() {
        val scene = chart(30.67f)
        val plot = scene.plot!!
        assertEquals("no width left", 0f, plot.width(), 0.01f)
        assertTrue("past its labels: ${plot.left}", plot.left > 30.67f)
        assertEquals("the unit lies beside the top label, which leaves the grid's own 15 px", 15f, plot.top, 0.01f)
        assertFalse(scene.timeAt(plot.left).isNaN())
        // A hair wider than its labels, as in a 150 px column's two: a quarter of what's left, not its sides turned over.
        val tight = chart(38f).plot!!
        assertTrue("still a line: $tight", tight.width() in 0f..1f && tight.left > 30f && tight.right <= 38f)
        val wide = chart(300f).plot!!
        assertEquals("over it in an ordinary one", 17.9f, wide.top, 0.01f)
        assertTrue(wide.width() > 200f)
    }
}
