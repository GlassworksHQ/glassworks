/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * A history graph's title, charts, legend icons, values and chip on the px GeckoView draws them on, from a card's top at
 * every tenth of a px (#3507, #3508): `history-graph.json` has where HA's page puts each, unrounded
 * (CI run 50960957389's b063a), under the readings the host shows. `history-graph-rows` at 324 px isn't in it: the host's
 * longer reading wraps its legend.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryGraphOriginTest {
    private val root = ParityFiles.committed
    private val frame = ParityFrame.load().first { it.id == "s1" }
    private val cards = JSONArray(javaClass.getResource("history-graph.json")!!.readText()).let { a -> (0 until a.length()).map(a::getJSONObject) }

    @Test fun atAWholeTop() = check(0..0)
    @Test fun atTheFirstTenths() = check(1..3)
    @Test fun atTheMiddleTenths() = check(4..6)
    @Test fun atTheLastTenths() = check(7..9)

    @Test fun inAMasonryColumnTheLegendFollowsTheTitlesLines() {
        // The column's exact width isn't known, so the card reports no exact height and starts on a whole px. Its title's
        // 43.2 px lines still move what's under them: HA's 86.2 and 408.7 for one line, at 324 and 150 CSS px alike.
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val off = ArrayList<String>()
        val seen = HashSet<Int>()
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            for (title in listOf("Temperatures", "Temperatures upstairs", "Temperatures upstairs downstairs", "Temperatures upstairs downstairs everywhere")) {
                val json = JSONObject(root.resolve("corpus/history-graph-legend-more.json").readText()).apply { getJSONObject("card").put("title", title) }
                val card = render(activity.get(), ParityCase.parse("history-graph-legend-more", json))
                for (tenth in 0..9) {
                    val column = column(activity.get(), card, 225, tenth)
                    fun top(v: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== column }.sumOf { it.top }
                    val shown = ParityViews.all(card).filter { it.isShown }.toList()
                    val lines = shown.filterIsInstance<TextView>().first { plain(it.text) == title }.lineCount.also(seen::add)
                    val from = top(card) + (lines - 1) * 43.2
                    val got = top(shown.filterIsInstance<ChartView>().single()) to top(ParityViews.all(shown.filterIsInstance<ChartLegendView>().single()).first { it.isShown && it is MdiIconView })
                    val want = ExactOrigin.roundHalfUp(from + 86.2) to ExactOrigin.roundHalfUp(from + 408.7)
                    if (got != want) off += "$lines lines at .$tenth: the chart and the first icon at $got, not $want"
                }
            }
        }
        assertEquals("${off.size} off:\n${off.joinToString("\n")}", emptyList<String>(), off)
        assertTrue("$seen", seen.containsAll(listOf(1, 2, 3)))
    }

    @Test fun aStatisticsGraphsLegendFollowsItsCardsExactTop() {
        // No capture of its own: the history graph's arithmetic. At 486 px its chart is 200 CSS px, right under the title.
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val case = ParityCase.parse("statistics-graph", JSONObject(root.resolve("corpus/statistics-graph.json").readText()))
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val card = render(activity.get(), case)
            val got = (0..9).map { tenth ->
                val grid = place(activity.get(), card, null, 486, tenth)
                val icon = ParityViews.all(ParityViews.all(card).filterIsInstance<ChartLegendView>().single()).first { it is MdiIconView }
                generateSequence(icon) { it.parent as? View }.takeWhile { it !== grid }.sumOf { it.top }
            }
            assertEquals((0..9).map { ExactOrigin.roundHalfUp(100 + it / 10.0 + 1 + 30 + 43.2 + 300 + 18 + 4.5) }, got)
        }
    }

    // The device run's page has a mouse: 24 px legend rows.
    private fun render(activity: Activity, case: ParityCase): View {
        val ref = ParityReference.find(root, frame, case)?.also { it.json.optJSONObject("viewport")?.put("touch", false) }
        return ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ref, drawBitmap = false).slotViews.first()
    }

    private fun check(tenths: IntRange) {
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val off = ArrayList<String>()
        for ((id, sizes) in cards.groupBy { it.getString("case") }) {
            val case = ParityCase.parse(id, JSONObject(root.resolve("corpus/$id.json").readText()))
            val activity = Robolectric.buildActivity(Activity::class.java).setup()
            val card = render(activity.get(), case)
            for (size in sizes) for (tenth in tenths) {
                val grid = place(activity.get(), card, case.card?.optJSONObject("grid_options")?.opt("rows") as? Int, Math.round(size.getInt("width") * 1.5f), tenth)
                val from = 100 + tenth / 10.0
                fun want(exact: Double) = ExactOrigin.roundHalfUp(from + exact)
                fun top(v: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== grid }.sumOf { it.top }
                fun expect(what: String, ha: List<Double>, got: List<Int>) {
                    if (ha.map(::want) != got) off += "$id w${size.getInt("width")} at .$tenth: $what at $got, not ${ha.map(::want)}"
                }
                val shown = ParityViews.all(card).filter { it.isShown }.toList()
                val texts = size.getJSONArray("texts").let { a -> (0 until a.length()).map(a::getJSONArray) }
                val drawn = shown.filterIsInstance<TextView>()
                expect("charts", doubles(size, "charts"), shown.filterIsInstance<ChartView>().map(::top))
                expect("legend icons", doubles(size, "icons"), shown.filterIsInstance<ChartLegendView>().flatMap { l -> ParityViews.all(l).filter { it.isShown && it is MdiIconView } }.map(::top))
                expect("texts", texts.map { it.getDouble(1) }, texts.groupBy { it.getString(0) }.let { same ->
                    val at = same.mapValues { (t, _) -> drawn.filter { plain(it.text) == t }.map { top(it) + it.baseline + it.translationY.toInt() }.iterator() }
                    texts.map { t -> at.getValue(t.getString(0)).let { if (it.hasNext()) it.next() else -1 } }
                })
                expect("its bottom", listOf(size.getDouble("height")), listOf(top(card) + card.height))
            }
            activity.close()
        }
        assertEquals("${off.size} off:\n${off.take(30).joinToString("\n")}", emptyList<String>(), off)
    }

    /** As the page's text reads: plain spaces, no direction marks. */
    private fun plain(t: CharSequence): String = t.filterNot { it == '\u200E' || it == '\u200F' }.map { if (it.isWhitespace()) ' ' else it }.joinToString("")

    private fun doubles(o: JSONObject, key: String): List<Double> = o.getJSONArray(key).let { a -> (0 until a.length()).map(a::getDouble) }

    /** [card] in a column [width] px wide, 100 px and a [tenth] down. */
    private fun column(activity: Activity, card: View, width: Int, tenth: Int): ViewGroup {
        (card.parent as? ViewGroup)?.removeView(card)
        val above = object : View(activity), ExactHeight {
            override val exactHeightPx = 100f + tenth / 10f
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), Math.round(exactHeightPx))
        }
        val column = ExactStackColumn(activity).apply {
            for (v in listOf(above, card)) addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        activity.setContentView(FrameLayout(activity).apply { addView(column, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        repeat(4) {
            do ShadowLooper.idleMainLooper() while (GraphWork.pending.get() > 0)
            column.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            column.layout(0, 0, width, column.measuredHeight)
        }
        return column
    }

    /** [card] [width] px wide in a section's 36 tracks (497.8 CSS px, as HA's, for a 498 one), 100 px and a [tenth] down. */
    private fun place(activity: Activity, card: View, rows: Int?, width: Int, tenth: Int): HaGridLayout {
        (card.parent as? ViewGroup)?.removeView(card)
        val above = object : View(activity), ExactHeight {
            override val exactHeightPx = 100f + tenth / 10f
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), Math.round(exactHeightPx))
        }
        val columns = if (width == 747) 36 else 1
        val grid = HaGridLayout(activity, columns, if (columns == 1) 0 else 12, 0, true).apply {
            addView(above, HaGridLayout.LayoutParams(columns))
            // `rows: 5`: 56 CSS px each, 8 apart.
            addView(card, HaGridLayout.LayoutParams.slot(columns, rows?.let { it * 56f + (it - 1) * 8f }, 1.5f))
        }
        activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        repeat(4) {
            // A new width samples the history again, on the graph thread.
            do ShadowLooper.idleMainLooper() while (GraphWork.pending.get() > 0)
            grid.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, width, grid.measuredHeight)
        }
        return grid
    }
}
