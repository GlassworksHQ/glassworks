/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.LegendItem
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** `ha-chart-base`'s legend: two rows and a "More (N)" chip (`LegendFitController`), which expands it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChartLegendTest {
    private fun ctx(touch: Boolean = false): VitroCardContext {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, touch = touch,
        )
    }

    @Test
    fun fitInRowsIsTheFrontendsOwn() {
        // legend-fit-controller.test.ts
        assertEquals(4, ChartLegendView.fitInRows(floatArrayOf(100f, 100f, 100f, 100f), 60f, 300f, 12f, 2))
        assertEquals(4, ChartLegendView.fitInRows(floatArrayOf(100f, 100f, 100f, 100f, 100f), 60f, 300f, 12f, 2))
        assertEquals(3, ChartLegendView.fitInRows(floatArrayOf(100f, 100f, 100f, 100f, 100f), 100f, 300f, 12f, 2))
        // An item wider than the row still takes a row of its own.
        assertEquals(1, ChartLegendView.fitInRows(floatArrayOf(400f, 400f, 400f), 80f, 300f, 8f, 2))
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun itsIconsAndChipAreCenteredFromItsExactTop() {
        // #3508: a 27 px icon is 4.5 px down a 36 px row (and 16.5 down a 60 px one on touch), under 18 px of padding.
        for (touch in listOf(false, true)) {
            val ctx = ctx(touch)
            val legend = ChartLegendView(ctx).apply { setItems((1..6).map { LegendItem("sensor.room_$it", "Room $it temperature sensor with a long name", 0xFF4269D0.toInt(), "21.$it °C") }) }
            for (tenth in -4..4) {
                legend.origin = { tenth / 10f }
                legend.forceLayout()
                legend.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                legend.layout(0, 0, 486, legend.measuredHeight)
                fun top(v: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== legend }.sumOf { it.top }
                fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
                val shown = all(legend).filter { v -> generateSequence(v) { it.parent as? View }.takeWhile { it !== legend }.all { it.visibility == View.VISIBLE } }
                val icons = shown.filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>()
                val first = 18 + (if (touch) 16.5 else 4.5) + tenth / 10.0
                assertEquals("the first icon at $tenth, touch $touch", Math.floor(first + 0.5 + 1e-6).toInt(), top(icons.first()))
                // The chip's label is centered in the chip's 36 px, its chevron 4.5 px down.
                val label = shown.filterIsInstance<TextView>().last()
                // Two rows of items over it: 48 px each on HA's page (history-graph.json's icons), 60 on touch.
                val exactChip = 18 + 2 * (if (touch) 60 else 48) + tenth / 10.0
                assertEquals("the chip's label at $tenth, touch $touch", Math.floor(exactChip + (36 - label.height) / 2.0 + 0.5 + 1e-6).toInt(), top(label))
                assertEquals("its chevron at $tenth, touch $touch", Math.floor(exactChip + 5.0 + 1e-6).toInt(), top(icons.last()))
            }
        }
    }

    /** The texts the legend shows (laid out and visible), in order. */
    private fun shownTexts(v: ViewGroup): List<String> {
        val out = ArrayList<String>()
        fun walk(x: View) {
            if (x.visibility != View.VISIBLE || x.width == 0) return
            if (x is TextView) out += x.text.toString()
            if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i))
        }
        walk(v)
        return out
    }

    @Test
    fun aLongLegendShowsTwoRowsAndAMoreChipThatExpandsIt() {
        val ctx = ctx()
        // A card holding a chart and its legend, as the history graph stacks them.
        val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        var scenes = 0
        val chart = ChartView(ctx.context, ctx.dp).apply { heightCss = 200f; setScene { scenes++; ChartScene() } }
        val legend = ChartLegendView(ctx)
        col.addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(legend, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        legend.setItems((1..6).map { LegendItem("sensor.room_$it", "Room $it temperature sensor with a long name", 0xFF4269D0.toInt(), "21.$it °C") })
        var reported: Boolean? = null
        legend.onExpandedChange = { reported = it }
        fun layout() {
            col.measure(View.MeasureSpec.makeMeasureSpec(Math.round(466 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            col.layout(0, 0, col.measuredWidth, col.measuredHeight)
        }
        layout()
        val collapsed = shownTexts(legend)
        val shownEntries = collapsed.count { it.startsWith("Room ") }
        assertTrue("two rows hold fewer than six entries: $collapsed", shownEntries in 1..5)
        assertEquals("More (${6 - shownEntries})", collapsed.last())
        val collapsedHeight = legend.height
        // Two rows: 12 px above, 24 px rows 8 px apart.
        assertEquals(Math.round(12 * ctx.dp) + 2 * Math.round(24 * ctx.dp) + Math.round(8 * ctx.dp), collapsedHeight)
        val scenesBefore = scenes

        // The chip expands the legend: every entry and "Less", taller, and the chart keeps its paths.
        val chip = (0 until legend.childCount).map { legend.getChildAt(it) }.last() as ViewGroup
        assertTrue(chip.getChildAt(0).performClick())
        layout()
        val expanded = shownTexts(legend)
        assertEquals(6, expanded.count { it.startsWith("Room ") })
        assertEquals("Less", expanded.last())
        assertTrue(legend.height > collapsedHeight)
        assertEquals(true, reported)
        assertEquals(scenesBefore, scenes)

        // And collapses it again.
        assertTrue(chip.getChildAt(0).performClick())
        layout()
        assertEquals(collapsed, shownTexts(legend))
        assertEquals(false, reported)
    }

    /**
     * A Hebrew profile (#3027): HA's legend `ul` wraps from the right, each entry's toggle sits right of its name, the
     * name and value are right-to-left paragraphs, and the chip reads HA's Hebrew ("עוד (N)", then "פחות").
     */
    @Test
    fun aRightToLeftLegendRunsFromTheRightInItsLanguage() {
        val he = org.json.JSONObject(javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/locale/strings-he.json")!!.readBytes().toString(Charsets.UTF_8))
        dev.glassworks.engine.vitro.data.HaText.install("he", he.keys().asSequence().associateWith { he.getString(it) })
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
        try {
            val ctx = ctx()
            val legend = ChartLegendView(ctx)
            legend.setItems((1..6).map { LegendItem("sensor.room_$it", "Room $it temperature sensor with a long name", 0xFF4269D0.toInt(), "21.$it °C") })
            fun layout() {
                legend.measure(View.MeasureSpec.makeMeasureSpec(Math.round(466 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                legend.layout(0, 0, legend.measuredWidth, legend.measuredHeight)
            }
            layout()
            val entries = (0 until legend.childCount).map { legend.getChildAt(it) }.filterIsInstance<LinearLayout>()
                .filter { it.visibility == View.VISIBLE && (0 until it.childCount).any { i -> (it.getChildAt(i) as? TextView)?.text?.startsWith("Room 1 ") == true || (it.getChildAt(i) as? TextView)?.text?.startsWith("Room 2 ") == true } }
            val first = entries.first { e -> (0 until e.childCount).any { (e.getChildAt(it) as? TextView)?.text?.startsWith("Room 1 ") == true } }
            val second = entries.first { e -> (0 until e.childCount).any { (e.getChildAt(it) as? TextView)?.text?.startsWith("Room 2 ") == true } }
            if (first.top == second.top) assertTrue("the first entry right of the second (${first.left} > ${second.left})", first.left > second.left)
            val name = (0 until first.childCount).map { first.getChildAt(it) }.filterIsInstance<TextView>().first()
            val toggle = first.getChildAt((0 until first.childCount).first { first.getChildAt(it) is dev.glassworks.engine.vitro.ui.MdiIconView })
            assertTrue("the toggle right of the name (${toggle.left} > ${name.left})", toggle.left > name.left)
            assertEquals("the name is right to left", android.text.Layout.DIR_RIGHT_TO_LEFT, name.layout.getParagraphDirection(0))
            val chipText = shownTexts(legend).last()
            assertTrue(chipText, chipText.startsWith(he.getString("ui.components.history_charts.expand_legend") + " ("))
        } finally {
            dev.glassworks.engine.vitro.data.HaText.reset()
            dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(), notify = false)
        }
    }

    /**
     * Laid out right to left by Android itself (an app that declares `supportsRtl`, a view under an RTL parent), the
     * legend still wraps from the right: it places its rows by hand, which Android's direction doesn't flip, so it reads
     * the page's direction ([pageRtl][dev.glassworks.engine.vitro.ui.pageRtl]), not only a right-to-left language's.
     */
    @Test
    fun aLegendLaidOutRightToLeftByAndroidStillRunsFromTheRight() {
        val ctx = ctx()
        val activity = ctx.context as Activity
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val legend = ChartLegendView(ctx)
            legend.setItems(listOf("A", "B", "C").map { LegendItem("sensor.$it", it, 0xFF4269D0.toInt(), "1 °C") })
            val host = android.widget.FrameLayout(activity).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
            activity.setContentView(host)
            host.addView(legend)
            legend.measure(View.MeasureSpec.makeMeasureSpec(Math.round(466 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            legend.layout(0, 0, legend.measuredWidth, legend.measuredHeight)
            assertEquals("Android lays it out right to left", View.LAYOUT_DIRECTION_RTL, legend.layoutDirection)
            fun entry(name: String) = (0 until legend.childCount).map { legend.getChildAt(it) }.filterIsInstance<LinearLayout>()
                .first { e -> (0 until e.childCount).any { (e.getChildAt(it) as? TextView)?.text?.toString() == name } }
            val (a, b, c) = listOf("A", "B", "C").map(::entry)
            assertEquals("one row", listOf(a.top, a.top), listOf(b.top, c.top))
            assertTrue("A right of B right of C (${a.left}, ${b.left}, ${c.left})", a.left > b.left && b.left > c.left)
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    /** Wrapped under Android's own right-to-left direction, each row fills from the right, the second as the first (#3222). */
    @Test
    fun aLegendLaidOutRightToLeftByAndroidWrapsEachRowFromTheRight() {
        val ctx = ctx()
        val activity = ctx.context as Activity
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val names = (1..6).map { "Room $it temperature" }
            val legend = ChartLegendView(ctx)
            legend.setItems(names.mapIndexed { i, n -> LegendItem("sensor.room_$i", n, 0xFF4269D0.toInt(), "21.$i °C") })
            val host = android.widget.FrameLayout(activity).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
            activity.setContentView(host)
            host.addView(legend)
            legend.measure(View.MeasureSpec.makeMeasureSpec(Math.round(466 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            legend.layout(0, 0, legend.measuredWidth, legend.measuredHeight)
            fun entry(name: String) = (0 until legend.childCount).map { legend.getChildAt(it) }.filterIsInstance<LinearLayout>()
                .firstOrNull { e -> e.visibility == View.VISIBLE && (0 until e.childCount).any { (e.getChildAt(it) as? TextView)?.text?.toString() == name } }
            val shown = names.mapNotNull { n -> entry(n) }
            val rows = shown.groupBy { it.top }.toSortedMap().values.toList()
            assertTrue("the entries wrap: ${rows.map { it.size }}", rows.size >= 2 && rows[1].isNotEmpty())
            for ((n, row) in rows.withIndex()) {
                val lefts = row.map { it.left }
                assertTrue("row ${n + 1} runs from the right: $lefts", lefts.zipWithNext().all { (a, b) -> a > b })
            }
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    @Test
    fun aLegendThatFitsHasNoChip() {
        val ctx = ctx()
        val legend = ChartLegendView(ctx)
        legend.setItems(listOf(LegendItem("a", "A", 0, "1"), LegendItem("b", "B", 0, "2")))
        legend.measure(View.MeasureSpec.makeMeasureSpec(Math.round(466 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        legend.layout(0, 0, legend.measuredWidth, legend.measuredHeight)
        val texts = shownTexts(legend)
        assertEquals(listOf("A", "1", "B", "2"), texts)
        assertFalse(texts.any { it.startsWith("More") || it == "Less" })
    }

    @Test
    fun aNarrowCardsEntryKeepsItsValueAndShortensItsName() {
        // A 150 px card's legend is 116 px: `li { overflow: hidden }` lets the entry shrink to it, and only the name
        // gives way (the value is `flex-shrink: 0`), with one entry or several.
        for (items in listOf(listOf(LegendItem("a", "Living room", 0, "1,017 hPa")),
            listOf(LegendItem("a", "Living room", 0, "1,017 hPa"), LegendItem("b", "Bedroom", 0, "1,017 hPa")))) {
            val ctx = ctx()
            val legend = ChartLegendView(ctx)
            legend.setItems(items)
            legend.measure(View.MeasureSpec.makeMeasureSpec(Math.round(116 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            legend.layout(0, 0, legend.measuredWidth, legend.measuredHeight)
            val entry = legend.getChildAt(0) as ViewGroup
            val value = entry.getChildAt(2) as TextView
            assertEquals("1,017 hPa", value.text.toString())
            assertTrue("value ${value.width} px of ${value.paint.measureText("1,017 hPa")}", value.width >= Math.floor(value.paint.measureText("1,017 hPa").toDouble()).toInt())
            assertTrue("entry ${entry.width} px", entry.right <= legend.width)
        }
    }

    @Test
    fun aListUnderFourHundredFiftyPixelsFitsThreeRows() {
        // LegendFitController: NARROW_MAX_ROWS (3) under NARROW_WIDTH (450 px), so a 150 px card's 116 px list shows
        // the statistics graph's three one-entry rows whole, where two rows held one entry and "More (2)".
        val ctx = ctx()
        val legend = ChartLegendView(ctx)
        legend.setItems(listOf("min", "mean", "max").map { LegendItem(it, "Living room ($it)", 0, null) })
        legend.measure(View.MeasureSpec.makeMeasureSpec(Math.round(116 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        legend.layout(0, 0, legend.measuredWidth, legend.measuredHeight)
        val texts = shownTexts(legend)
        assertEquals(listOf("Living room (min)", "Living room (mean)", "Living room (max)"), texts)
        // A fourth entry: two rows of entries, the chip on the third.
        legend.setItems(listOf("min", "mean", "max", "sum").map { LegendItem(it, "Living room ($it)", 0, null) })
        legend.measure(View.MeasureSpec.makeMeasureSpec(Math.round(116 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        legend.layout(0, 0, legend.measuredWidth, legend.measuredHeight)
        assertEquals(listOf("Living room (min)", "Living room (mean)", "More (2)"), shownTexts(legend))
    }

    @Test
    fun aNameShrinksToWhatItsValueLeavesInThreeHundredPixels() {
        val ctx = ctx()
        val legend = ChartLegendView(ctx)
        val long = "Presence Multi-Sensor FP300 ▸ Temperature, with a name longer than any entry"
        legend.setItems(listOf(LegendItem("a", long, 0, "22.0 °C"), LegendItem("b", "B", 0, "2")))
        legend.measure(View.MeasureSpec.makeMeasureSpec(Math.round(466 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val entry = legend.getChildAt(0)
        // The whole entry (sides, toggle, name, value) stays within `li { max-width: 300px }`.
        assertTrue("entry ${entry.measuredWidth / ctx.dp} px", entry.measuredWidth <= Math.round(300 * ctx.dp) + 1)
    }

    @Test
    fun onATouchScreenEntriesAreFortyPixelsHighWithNoRowGap() {
        // HA's `@media (pointer: coarse)`: entries 40 px high, no row gap, no li padding and 11 px before the toggle;
        // the chip's li stays 24 px, centered in its row.
        val ctx = ctx(touch = true)
        val legend = ChartLegendView(ctx)
        legend.setItems((1..6).map { LegendItem("sensor.room_$it", "Room $it temperature sensor with a long name", 0xFF4269D0.toInt(), "21.$it °C") })
        legend.measure(View.MeasureSpec.makeMeasureSpec(Math.round(466 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        legend.layout(0, 0, legend.measuredWidth, legend.measuredHeight)
        val px = { v: Int -> Math.round(v * ctx.dp) }
        assertEquals(px(12) + 2 * px(40), legend.height)
        val first = legend.getChildAt(0) as ViewGroup
        assertEquals(px(40), first.height)
        assertEquals(px(12), first.top)
        assertEquals(px(11), first.getChildAt(0).left)
        // The second row: an entry and the chip, the chip 24 px high in the middle of the 40 px row.
        val second = legend.getChildAt(1)
        assertEquals(px(12) + px(40), second.top)
        val chip = legend.getChildAt(legend.childCount - 1)
        assertEquals(px(24), chip.height)
        assertEquals(second.top + (px(40) - px(24)) / 2, chip.top)
        // The entry, the toggle's 33 px included, still stays within 300 px.
        assertTrue(first.measuredWidth <= px(300) + 1)
    }

    @Test
    @Config(qualifiers = "170dpi")
    fun theFitCountsOnTheWidthTheChipMeasures() {
        // At density 1.0625 the chip's rounded parts add up to more than 42 px times the density: the fit must use
        // what the chip measures, or a chip it puts in row two wraps to a third.
        val ctx = ctx()
        assertEquals(1.0625f, ctx.dp, 0f)
        val legend = ChartLegendView(ctx)
        legend.setItems((1..6).map { LegendItem("sensor.room_$it", "Room $it temperature sensor with a long name", 0xFF4269D0.toInt(), "21.$it °C") })
        legend.measure(View.MeasureSpec.makeMeasureSpec(Math.round(466 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        legend.layout(0, 0, legend.measuredWidth, legend.measuredHeight)
        val chip = legend.getChildAt(legend.childCount - 1) as ViewGroup
        val label = (chip.getChildAt(0) as ViewGroup).getChildAt(0) as TextView
        assertEquals(chip.measuredWidth.toFloat(), legend.chipWidth(label.text.toString()), 0f)
        // Two rows: the chip didn't wrap to a third (68 CSS px rounded once, not part by part).
        assertEquals(Math.round((12 + 2 * 24 + 8) * ctx.dp), legend.height)
    }

    @Test
    fun anExpandedLegendScrollsToItsLessChipInAFixedSlot() {
        // HA's `.chart-legend { max-height: 60%; overflow-y: auto }`: capped by a fixed slot, the legend scrolls, so
        // its last entries and the chip that collapses it stay reachable.
        val ctx = ctx()
        val legend = ChartLegendView(ctx).apply { expanded = true }
        legend.setItems((1..6).map { LegendItem("sensor.room_$it", "Room $it temperature sensor with a long name", 0xFF4269D0.toInt(), "21.$it °C") })
        val box = dev.glassworks.engine.vitro.cards.scrollingLegend(legend)
        val chart = ChartView(ctx.context, ctx.dp).apply { heightCss = 233f; setScene { ChartScene() } }
        val card = object : android.widget.FrameLayout(ctx.context) {
            init {
                val col = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
                col.addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(col, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }

            override fun onMeasure(w: Int, h: Int) = dev.glassworks.engine.vitro.cards.measureInSlot(this,
                listOf(dev.glassworks.engine.vitro.cards.SlotChart(chart, box, 233f)), w, h, ctx.dp) { a, b -> super.onMeasure(a, b) }
        }
        val slot = Math.round(200 * ctx.dp)
        card.measure(View.MeasureSpec.makeMeasureSpec(Math.round(466 * ctx.dp), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(slot, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        // The legend keeps 60 % of the slot and scrolls through the rest of its rows.
        assertEquals(Math.floor(0.6 * slot).toInt(), box.height)
        assertTrue(legend.height > box.height)
        assertTrue(box.canScrollVertically(1))
        val less = legend.getChildAt(legend.childCount - 1)
        box.scrollTo(0, legend.height - box.height)
        assertTrue("the Less chip scrolls into view", less.bottom - box.scrollY <= box.height && less.top - box.scrollY >= 0)
    }

    /** The chip's label has a 20 px line in HA, so its letters stand where they do in English in any language (#4293). */
    @Test
    @Config(qualifiers = "hdpi")
    fun aHebrewChipStandsWhereAnEnglishOneDoes() {
        val (language, before) = HaText.language to HaText.installed()
        fun baseline(word: String): Int {
            HaText.install("he", mapOf("ui.components.history_charts.expand_legend" to word))
            val legend = ChartLegendView(ctx()).apply { setItems((1..6).map { LegendItem("sensor.room_$it", "Room $it temperature sensor with a long name", 0xFF4269D0.toInt(), "21.$it °C") }) }
            legend.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            legend.layout(0, 0, 486, legend.measuredHeight)
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            val label = all(legend).filterIsInstance<TextView>().single { it.text.startsWith(word) }
            return label.baseline + generateSequence<View>(label) { it.parent as? View }.takeWhile { it !== legend }.sumOf { it.top }
        }
        try {
            assertEquals(baseline("More"), baseline("עוד"))
        } finally {
            if (language == null) HaText.reset() else HaText.install(language, before)
        }
    }

    /** By where a finger lands, at an S1's density: 9.25 px are 1 mm there. The name's letters are only 2 mm high (#4220). */
    @Test
    @Config(qualifiers = "hdpi")
    fun aTapBesideTheLettersMeansTheNameAndOnTheCircleTheCircle() {
        for (rtl in listOf(false, true)) {
            val ctx = ctx(touch = true)
            val activity = ctx.context as Activity
            if (rtl) activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            val did = ArrayList<String>()
            val legend = ChartLegendView(ctx).apply {
                onLabel = { did += "open $it" }
                onToggle = { id, solo -> did += (if (solo) "only " else "toggle ") + id }
                setItems(listOf(LegendItem("a", "Living room", -1, "21 °C"), LegendItem("b", "Bedroom", -1, "19 °C"), LegendItem("c", "Untracked", -1, null, opens = false)))
            }
            val host = android.widget.FrameLayout(activity).apply { if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL }
            host.addView(legend, android.widget.FrameLayout.LayoutParams(700, ViewGroup.LayoutParams.WRAP_CONTENT))
            activity.setContentView(host)
            val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            looper.idle()
            fun entry(name: String) = (0 until legend.childCount).map { legend.getChildAt(it) as ViewGroup }.first { (it.getChildAt(1) as? TextView)?.text?.toString() == name }
            fun touch(x: Float, y: Float, ms: Long = 40): List<String> {
                did.clear()
                val t = android.os.SystemClock.uptimeMillis()
                fun send(action: Int, at: Long) = android.view.MotionEvent.obtain(t, at, action, x, y, 0).let { legend.dispatchTouchEvent(it); assertEquals("given back as it came", x, it.x, 0.01f); it.recycle() }
                send(android.view.MotionEvent.ACTION_DOWN, t)
                looper.idleFor(java.time.Duration.ofMillis(ms))
                send(android.view.MotionEvent.ACTION_UP, t + ms)
                looper.idle()
                return did.toList()
            }
            val mm = 9.25f
            val a = entry("Living room")
            val b = entry("Bedroom")
            assertEquals("one row", a.top, b.top)
            assertEquals("side by side", rtl, a.left > b.left)
            fun x(v: View) = (v.parent as View).left + v.x + v.width / 2f
            fun y(v: View) = (v.parent as View).top + v.y + v.height / 2f
            val name = a.getChildAt(1) as TextView
            for (part in listOf(name, a.getChildAt(2))) for (off in listOf(-1.5f, 0f, 1.5f)) {
                val at = y(part) + off * mm
                assertEquals("$off mm from the ${(part as TextView).text}, rtl $rtl", listOf("open a"), touch(x(part), at))
            }
            assertTrue("that's past the letters", 1.5f * mm > name.height / 2f)
            assertEquals("the row's edge", listOf("open a"), touch(x(name), a.top + 1f))
            val circle = a.getChildAt(0)
            for (off in listOf(-1.5f, 0f, 1.5f)) {
                assertEquals("$off mm above or below the circle", listOf("toggle a"), touch(x(circle), y(circle) + off * mm))
                assertEquals("$off mm beside it", listOf("toggle a"), touch(x(circle) + off * mm, y(circle)))
            }
            // The 12 px between two entries: the half at a value's side is its name's, the other one the next circle's.
            val away = if (rtl) -1 else 1
            val end = (if (rtl) a.left else a.right).toFloat()
            val start = (if (rtl) b.right else b.left).toFloat()
            assertEquals(listOf("open a"), touch(end + away * 3, y(name)))
            assertEquals(listOf("toggle b"), touch(start - away * 3, y(name)))
            for (part in listOf(name, circle, a.getChildAt(2))) assertEquals("held", listOf("only a"), touch(x(part), y(part) + 1.5f * mm, 700))
            // A name that opens nothing hides its series wherever it's touched.
            val c = entry("Untracked").getChildAt(1)
            for (off in listOf(0f, 1.5f)) assertEquals(listOf("toggle c"), touch(x(c), y(c) + off * mm))
            touch(x(name), y(name))
            did.clear()
            a.performClick()
            assertEquals("TalkBack's click on the entry", listOf("toggle a"), did)
        }
    }

    /**
     * #4767: each entry's 2, 18, 4 and 2 px were cut to whole px by themselves, 1.4 px lost an entry at 4/3x, so the outer
     * names of a centered row stood up to 4 px too far in. The widths are the ones HA's page gives these names, CSS px.
     */
    @Test
    fun aRowsNamesStandWhereTheirUncutSizesPutThem() {
        val names = listOf("Battery charge" to 77.55, "Grid export" to 59.1, "Solar" to 27.5, "Battery discharge" to 93.45, "Grid low tariff" to 72.45)
        for (dp in listOf(1f, 213f / 160f, 4f / 3f, 1.5f, 2f, 2.625f)) for (touch in listOf(false, true)) for (rtl in listOf(false, true)) {
            org.robolectric.RuntimeEnvironment.setQualifiers("w1200dp-h800dp-${Math.round(dp * 160)}dpi")
            val ctx = ctx(touch)
            val activity = ctx.context as Activity
            activity.resources.displayMetrics.density = dp
            if (rtl) activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            val legend = ChartLegendView(ctx)
            val host = android.widget.FrameLayout(activity).apply { if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL }
            host.addView(legend)
            activity.setContentView(host)
            legend.setItems(names.map { (name, _) -> LegendItem(name, name, 0xFF4269D0.toInt(), null) })
            val width = Math.round(1000 * dp)
            legend.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            legend.layout(0, 0, width, legend.measuredHeight)
            val (before, sides) = if (touch) 33.0 to 33.0 else 24.0 to 26.0
            var x = (1000 - names.sumOf { it.second + sides } - 8 * (names.size - 1)) / 2
            for ((i, entry) in names.withIndex()) {
                val li = legend.getChildAt(i) as ViewGroup
                val label = li.getChildAt(1) as TextView
                assertEquals(entry.first, label.text.toString())
                val left = li.left + label.left + label.translationX
                val drawn = if (rtl) width - left - label.width else left
                assertEquals("${entry.first} at ${dp}x, touch $touch, rtl $rtl", (x + before) * dp, drawn.toDouble(), 1.0)
                x += entry.second + sides + 8
            }
        }
    }

    /** A list narrower than one entry (two cards side by side in 150 px): the entry starts where the list does, and its end is cut off. */
    @Test
    fun aListNarrowerThanAnEntryKeepsItsToggle() {
        for (dp in listOf(1f, 4f / 3f, 1.5f, 2f, 2.625f)) for (touch in listOf(false, true)) for (rtl in listOf(false, true)) {
            org.robolectric.RuntimeEnvironment.setQualifiers("w1200dp-h800dp-${Math.round(dp * 160)}dpi")
            val ctx = ctx(touch)
            val activity = ctx.context as Activity
            activity.resources.displayMetrics.density = dp
            if (rtl) activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            val legend = ChartLegendView(ctx)
            val host = android.widget.FrameLayout(activity).apply { if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL }
            host.addView(legend)
            activity.setContentView(host)
            legend.setItems(listOf(LegendItem("a", "Pressure indoors", 0xFF4269D0.toInt(), "1,017.4 hPa"), LegendItem("b", "Pressure outdoors", 0xFFEFB118.toInt(), "1,013.2 hPa")))
            val width = Math.round(37 * dp)
            legend.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            legend.layout(0, 0, width, legend.measuredHeight)
            for (i in 0..1) {
                val li = legend.getChildAt(i) as ViewGroup
                val toggle = li.getChildAt(0)
                val left = li.left + toggle.left
                val before = if (rtl) width - left - toggle.width else left
                assertEquals("toggle $i at ${dp}x, touch $touch, rtl $rtl", (if (touch) 11.0 else 2.0) * dp, before.toDouble(), 1.0)
            }
        }
    }
}
