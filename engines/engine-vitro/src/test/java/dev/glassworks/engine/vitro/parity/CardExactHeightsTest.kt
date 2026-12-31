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
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridLayout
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
import java.util.Locale

/**
 * Each card as tall as GeckoView lays it out, before rounding (#3469, #3470): a corpus case's card, with its reference's
 * states and answers, in cells of the comparison screens' widths at 1.5x. The heights in `card-heights.json` are the boxes
 * those screens recorded from HA. What stands under the card starts where they put it, in whole px.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class CardExactHeightsTest {
    /** The exact and the measured height of [card] in a [css] px cell, and the top of what's [GAP] px under it. */
    private fun heights(activity: Activity, card: View, css: Int, ha: Double): Triple<Double, Int, Int> {
        (card.parent as? ViewGroup)?.removeView(card)
        // A third of a wide view's three columns is 497.8 CSS px, not a whole one.
        val (cols, px) = if (css == 498) 3 to 2240 else 1 to css * 3 / 2
        val under = object : View(activity), ExactHeight {
            override val exactHeightPx = 60f
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 60)
        }
        val grid = HaGridLayout(activity, cols, 0, GAP, false).apply {
            addView(card, HaGridLayout.LayoutParams(1))
            addView(under, HaGridLayout.LayoutParams(cols))
        }
        activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(px, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        // A statistics graph samples its chart again for a new width, on another thread.
        var passes = 0
        while (passes < 4 || (passes < 100 && Math.abs(card.measuredHeight - ha) >= 1)) {
            if (passes++ >= 4) Thread.sleep(10)
            ShadowLooper.idleMainLooper()
            grid.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        }
        val out = Triple(ExactHeight.of(card, card.measuredHeight), card.measuredHeight, under.top)
        grid.removeView(card)
        return out
    }

    @Test fun everyCardReportsGeckoViewsHeightAndTheRowUnderItFollows() {
        val wanted = JSONObject(javaClass.getResource("card-heights.json")!!.readText())
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        val shared = ParityShared.load(root)
        val cases = ParityCase.loadAll(root).associateBy { it.id }
        val locale = Locale.getDefault()
        val off = ArrayList<String>()
        try {
            Locale.setDefault(Locale.US)
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            for (id in wanted.keys()) {
                if (id == "_from") continue
                val case = cases[id] ?: error("no corpus case $id")
                val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
                val render = ParityRenderer(activity, frame, root, shared).render(case, ParityReference.find(root, frame, case), drawBitmap = false)
                val card = render.slotViews.first()
                val byWidth = wanted.getJSONObject(id)
                for (css in byWidth.keys()) {
                    val ha = byWidth.getDouble(css)
                    val (exact, measured, top) = heights(activity, card, css.toInt(), ha)
                    if (!(Math.abs(exact - ha) <= 0.06) || top != Math.floor(ha + GAP + 0.5).toInt()) {
                        off += "$id w$css: HA $ha, exact ${"%.3f".format(exact)}, measured $measured, the row under it at $top"
                    }
                }
                activity.finish()
            }
        } finally {
            Locale.setDefault(locale)
        }
        assertEquals("${off.size} off:\n${off.joinToString("\n")}", emptyList<String>(), off)
    }

    private val store = dev.glassworks.engine.vitro.data.EntityStore()

    private fun entity(id: String, state: String, vararg attributes: Pair<String, Any>) =
        store.putLocal(dev.glassworks.engine.vitro.data.EntityState(id, state, mapOf(*attributes)))

    private fun <T : View> T.at(activity: Activity, px: Int, cols: Int = 1): T {
        val grid = HaGridLayout(activity, cols, 0, 0, false).apply { addView(this@at, HaGridLayout.LayoutParams(1)) }
        activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(px, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        repeat(3) {
            ShadowLooper.idleMainLooper()
            grid.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        }
        return this
    }

    private fun exact(card: View) = ExactHeight.of(card, card.measuredHeight)

    private fun context(activity: Activity, fontScale: Float = 1f, version: String? = null) = dev.glassworks.engine.vitro.testContext(activity, store,
        theme = dev.glassworks.engine.vitro.testTheme().copy(fontScale = fontScale), cardLayout = "grid",
        session = dev.glassworks.engine.vitro.testSession(store, haConfig = { JSONObject().put("version", version) }))

    private fun config(json: String) = dev.glassworks.engine.vitro.model.LovelaceParser.parseCard(JSONObject(json))

    private fun screen(): Activity {
        RuntimeEnvironment.setQualifiers(ParityFrame.load().first { it.id == "s1" }.qualifiers)
        return Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @Test fun aPictureReachesTheBottomOfACardLaidOutAPxTaller() {
        // Under a block a fraction of a px tall, a card's own fraction can round it a px taller than it measured.
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        val cases = ParityCase.loadAll(root).associateBy { it.id }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val off = ArrayList<String>()
        for (id in listOf("picture-svg-floorplan-large", "picture-data-png", "mini-graph-card", "s-mini-media-player-artwork-cover")) {
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val case = cases.getValue(id)
            val card = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ParityReference.find(root, frame, case), drawBitmap = false).slotViews.first()
            var seen = 0
            // The widths of the comparison screens and some between them, till one rounds it up.
            for ((px, tenths) in (listOf(486, 225, 1008) + (430..530 step 7)).flatMap { w -> listOf(4, 1, 8).map { w to it } }) {
                if (seen > 0) break
                (card.parent as? ViewGroup)?.removeView(card)
                val block = object : View(activity), ExactHeight {
                    override val exactHeightPx = 10f + tenths / 10f
                    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 10)
                }
                val grid = HaGridLayout(activity, 1, 0, 0, true).apply { addView(block, HaGridLayout.LayoutParams(1)); addView(card, HaGridLayout.LayoutParams(1)) }
                activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(px, FrameLayout.LayoutParams.WRAP_CONTENT)) })
                repeat(3) {
                    ShadowLooper.idleMainLooper()
                    grid.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                    grid.layout(0, 0, px, grid.measuredHeight)
                }
                if (card.height != card.measuredHeight + 1) continue
                seen++
                val drawn = android.graphics.Bitmap.createBitmap(card.width, card.height, android.graphics.Bitmap.Config.ARGB_8888).also { card.draw(android.graphics.Canvas(it)) }
                // The last row inside the 1 px border goes on from the one over it.
                val last = card.height - 2
                val jump = (card.width / 4 until card.width * 3 / 4).map { x ->
                    val (a, b) = drawn.getPixel(x, last) to drawn.getPixel(x, last - 2)
                    maxOf(Math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)), Math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)), Math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b)))
                }.sorted().let { it[it.size / 2] }
                if (jump > 6) off += "$id: the last row is $jump off the ones over it"
            }
            assertTrue("$id was laid out a px taller at some fraction", seen > 0)
        }
        assertEquals(emptyList<String>(), off)
    }

    @Test fun aPictureKeepsItsHeightHoweverOftenItsCardIsLaidOut() {
        // A card above changes height: this one moves, laid out again without a measure, a px taller or not.
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        val cases = ParityCase.loadAll(root).associateBy { it.id }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        fun rendered(id: String): View {
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val card = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(cases.getValue(id), ParityReference.find(root, frame, cases.getValue(id)), drawBitmap = false).slotViews.first()
            (card.parent as? ViewGroup)?.removeView(card)
            return card.at(activity, 486)
        }
        val floorplan = """{"type":"picture-elements","image":"/local/none.png","aspect_ratio":"16:9","elements":[]}"""
        val cards = listOf("picture-data-png", "mini-graph-card", "s-mini-media-player-artwork-cover").map { it to rendered(it) } +
            ("picture-elements" to screen().let { dev.glassworks.engine.vitro.cards.PictureElementsCardView(context(it), config(floorplan)).at(it, 486) })
        val off = ArrayList<String>()
        for ((id, card) in cards) {
            fun heights(top: Int, extra: Int): List<Int> {
                card.layout(0, top, card.measuredWidth, top + card.measuredHeight + extra)
                return ParityViews.all(card).drop(1).filter { it.isShown && it.width > 0 }.map { it.height }.toList()
            }
            val own = heights(0, 0)
            val taller = heights(10, 1)
            assertTrue("$id: its picture reaches the bottom, and nothing else grows: $own $taller", taller != own && taller.zip(own).all { (t, o) -> t - o in 0..1 })
            val then = listOf("again" to heights(20, 1), "a third time" to heights(30, 1))
            for ((what, h) in then) if (h != taller) off += "$id $what: $taller became $h"
            val back = heights(40, 0)
            if (back != own) off += "$id at its own height: $own became $back"
        }
        assertEquals(emptyList<String>(), off)
    }

    /**
     * A titled stack of buttons is 287.75 px. 0.4 px down, its title's bottom rounds up and its row stays 185 whole px: 289.
     * What's under it still starts where GeckoView has it.
     */
    @Test fun aTitledStackThatRoundsAPxTallerStillTellsItsHeight() {
        for ((down, tall) in listOf(0f to 288, 0.2f to 288, 0.4f to 289, 0.45f to 289)) {
            val stack = drawnCase("horizontal-stack-title")
            (stack.parent as? ViewGroup)?.removeView(stack)
            fun block(exact: Float) = object : View(stack.context), ExactHeight {
                override val exactHeightPx = exact
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), exact.toInt())
            }
            val under = block(60f)
            val grid = HaGridLayout(stack.context, 1, 0, 0, false).apply { for (v in listOf(block(100f + down), stack, under)) addView(v, HaGridLayout.LayoutParams(1)) }
            repeat(4) {
                ShadowLooper.idleMainLooper()
                grid.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            }
            assertEquals("$down px down", tall, stack.measuredHeight)
            assertEquals("$down px down", 287.75, exact(stack), 0.01)
            assertEquals("$down px down, what's under it", Math.floor(100.0 + down + 287.75 + 0.5).toInt(), under.top)
        }
    }

    @Test fun aButtonInAGridRowOfItsOwnHeightIsAsTallAsTheRow() {
        // The row is 48.5 CSS px, the icon cell in it 48.2: 72.75 px and the 2 of border, not 74.3.
        val card = dev.glassworks.engine.vitro.cards.CustomButtonCardView(context(screen()), config("""{"type":"custom:button-card","icon":"mdi:home","show_name":false,
            "styles":{"card":[{"padding":"0"}],"img_cell":[{"height":"48.2px"}],"grid":[{"grid-template-areas":"\"i\""},{"grid-template-rows":"48.5px"}]}}""")).at(screen(), 486)
        assertEquals(75, card.measuredHeight)
        assertEquals(74.75, exact(card), 0.001)
    }

    @Test fun aClockWeatherCardsErrorIsAsTallWhetherItDrewBeforeOrNot() {
        // In a cell 225.33 px wide its header's height follows the fraction; the error in its place doesn't.
        fun View.inAThird() = also { (it.parent as? ViewGroup)?.removeView(it) }.at(screen(), 676, cols = 3)
        val drawn = drawnCase("clock-weather-card").inAThird() as dev.glassworks.engine.vitro.cards.ClockWeatherCardView
        val before = exact(drawn)
        val ctx = field<dev.glassworks.engine.vitro.ui.VitroCardContext>(drawn, "ctx")
        val clock = JSONObject(ParityFiles.committed.resolve("corpus/clock-weather-card.json").readText()).getJSONObject("card")
        ctx.store.applyCompressedEvent(JSONObject().put("r", org.json.JSONArray().put(clock.getString("entity"))))
        repeat(3) { ShadowLooper.idleMainLooper() }
        val after = exact(drawn.inAThird())
        val fresh = exact(dev.glassworks.engine.vitro.cards.ClockWeatherCardView(ctx, config(clock.toString())).inAThird())
        assertTrue("it drew the weather first: $before, then $fresh", before > fresh + 50)
        val header = field<Any>(drawn, "header")
        assertTrue("its header follows the width here", field<Float>(header, "heightPerPx") > 0f)
        assertEquals(fresh, after, 0.001)
    }

    /**
     * An alert or a shortcut card is as tall as a tile: 56 CSS px less what ha-tile-container's margin takes over the border
     * drawn, 83 device px at 1.5x. In a stack each one a px too tall put the cards under it a px lower (#4141).
     */
    @Test fun anAlertAndAShortcutInAStackAreAsTallAsATile() {
        val activity = screen()
        entity("cover.blinds", "open", "friendly_name" to "Blinds")
        val ctx = context(activity)
        val alert = { dev.glassworks.engine.vitro.cards.AlertCardView(ctx, config("""{"type":"alert","entity":"cover.blinds"}""")) }
        val shortcut = dev.glassworks.engine.vitro.cards.ShortcutCardView(ctx, config("""{"type":"shortcut","label":"Lights"}"""))
        val date = dev.glassworks.engine.vitro.cards.DateCardView(ctx, config("""{"type":"date"}"""))
        val tile = dev.glassworks.engine.vitro.cards.TileCardView(ctx, config("""{"type":"tile","entity":"cover.blinds"}"""))
        val stack = dev.glassworks.engine.vitro.ui.ExactStackColumn(activity).apply {
            for (v in listOf(alert(), shortcut, date, alert(), tile)) addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }.at(activity, 486)
        // 6 px of padding, a 24 px line and the borders: 54 device px and the two drawn ones.
        assertEquals(listOf(0, 83, 166, 222, 305), (0 until stack.childCount).map { stack.getChildAt(it).top })
        assertEquals(83 * 4 + 56.0, exact(stack), 0.01)
        // From 2027.1 a vertical alert fills fixed rows, as a tile does: only `rows: auto` leaves it its own height.
        for ((version, rows) in listOf("2026.12.0" to "2", "2026.12.0" to "\"auto\"", "2027.1.0" to "\"auto\"")) {
            val vertical = dev.glassworks.engine.vitro.cards.AlertCardView(context(activity, version = version),
                config("""{"type":"alert","entity":"cover.blinds","vertical":true,"grid_options":{"rows":$rows}}""")).at(activity, 486)
            // 10 + 36 + 10 + 22.4 + 14.4 + 10 CSS px, less the same 1 px.
            assertEquals("$version $rows", 102.8 * 1.5 - 1, exact(vertical), 0.01)
        }
    }

    @Test fun aLightsBrightnessAndNameKeepTheirRootEmSizeAcrossThemes() {
        entity("light.a", "on", "friendly_name" to "Lamp", "brightness" to 128, "supported_color_modes" to listOf("brightness"))
        val activity = screen()
        // hui-light-card sets both sizes to 1.2rem. The root stays 14px when --ha-font-size-m changes.
        val line = 1.2f * 14 * 1.6f * activity.resources.displayMetrics.density
        for (scale in listOf(1f, 1.25f, 1.5f, 20f / 14, 0.8f)) {
            val card = dev.glassworks.engine.vitro.cards.LightCardView(context(activity, scale), config("""{"type":"light","entity":"light.a"}""")).at(activity, 486)
            assertEquals("at $scale", card.measuredHeight.toDouble(), exact(card), 0.99)
            val name = ParityViews.all(card).filterIsInstance<TextView>().single { it.text.toString() == "Lamp" }
            val brightness = (name.parent as ViewGroup).getChildAt(0)
            assertEquals("name starts at $scale", Math.round(line), name.top - brightness.top)
            assertEquals("name ends at $scale", Math.round(2 * line), name.bottom - brightness.top)
        }
    }

    /** [id]'s card as its case draws it, in a cell 486 px wide, and laid out again [extra] px taller. */
    private fun drawnCase(id: String): View {
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val case = ParityCase.parse(id, JSONObject(root.resolve("corpus/$id.json").readText()))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val card = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ParityReference.find(root, frame, case), drawBitmap = false).slotViews.first()
        (card.parent as? ViewGroup)?.removeView(card)
        return card.at(activity, 486)
    }

    private fun View.laidOutTaller(extra: Int) = layout(0, 0, measuredWidth, measuredHeight + extra)

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(v: Any, name: String): T = generateSequence<Class<*>>(v.javaClass) { it.superclass }
        .firstNotNullOf { c -> c.declaredFields.firstOrNull { it.name == name } }.apply { isAccessible = true }.get(v) as T

    @Test fun aGraphsFillReachesTheBottomWithoutLeavingItsLine() {
        val card = drawnCase("mini-graph-card")
        val chart = ParityViews.all(card).first { it is dev.glassworks.engine.vitro.cards.MiniGraphChart }
        // Every y the curve goes through, as the paths hold them: the fill is the line, then its two bottom corners.
        fun ys(name: String): List<Float> {
            chart.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(chart.width, chart.height, android.graphics.Bitmap.Config.ARGB_8888)))
            val path = field<List<android.graphics.Path?>>(chart, name).first()!!
            val at = path.approximate(0.001f)
            return (0 until at.size / 3).map { at[3 * it + 2] }
        }
        for (extra in 0..1) {
            card.laidOutTaller(extra)
            val fill = ys("fillPaths")
            val line = ys("linePaths")
            assertEquals("$extra px taller: the curve", line.min(), fill.min(), 0.04f)
            assertEquals("$extra px taller: where the line ends", line.last(), fill.zipWithNext().first { (_, b) -> b >= chart.height - 1 }.first, 0.04f)
            if (extra == 1) assertEquals("the fill's edge", chart.height.toFloat(), fill.max(), 1e-3f)
        }
    }

    @Test fun aReadingOnTheGraphsBottomStaysOnItsLineInTheFill() {
        // `height: 100`, `line_width: 5` and bounds of 10 and 70 put 2.5 right on the SVG's bottom, 96.8 px down at 484.
        val graph = dev.glassworks.engine.vitro.cards.MiniGraphGraph(hours = 3.0, points = 1.0, aggregate = "avg", smoothing = false, marginX = 0.0, marginY = 5.0, svgHeight = 100.0)
        val hour = 3_600_000.0
        graph.update(doubleArrayOf(0.5 * hour, 1.5 * hour, 2.5 * hour), doubleArrayOf(40.0, 2.5, 40.0), 3 * hour)
        graph.min = 10.0
        graph.max = 70.0
        val coords = graph.drawnCoords()
        assertEquals(100.0, coords.y[1], 1e-9)
        val line = graph.path(coords)
        val chart = dev.glassworks.engine.vitro.cards.MiniGraphChart(screen(), 0)
        chart.setGraph(listOf(dev.glassworks.engine.vitro.cards.MiniGraphChart.Series(line, graph.fill(line, coords), null, -1, null, null)), 100.0, 5.0, filled = true, fade = false)
        chart.layout(0, 0, 484, 98)
        chart.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(484, 98, android.graphics.Bitmap.Config.ARGB_8888)))
        fun points(name: String) = field<List<android.graphics.Path?>>(chart, name).first()!!.approximate(0.001f).let { at -> (0 until at.size / 3).map { at[3 * it + 1] to at[3 * it + 2] } }
        val drawn = points("linePaths")
        assertEquals("the reading on its line", 96.8f, drawn.maxOf { it.second }, 1e-3f)
        assertEquals("the fill's curve", drawn, points("fillPaths").take(drawn.size))
        assertEquals("its closing edge", listOf(98f, 98f), points("fillPaths").drop(drawn.size).map { it.second }.take(2))
    }

    @Test fun aGraphsLowerLabelStaysAtItsBottom() {
        val card = drawnCase("mini-graph-card-icon-thresholds-hard")
        fun fromBottom(): List<Int> = ParityViews.all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.MiniGraphLayout.Labels>().filter { it.isShown }.map { l ->
            card.height - (card as ViewGroup).let { c -> android.graphics.Rect().also { r -> l.getChildAt(1).getDrawingRect(r); c.offsetDescendantRectToMyCoords(l.getChildAt(1), r) } }.bottom
        }.toList()
        card.laidOutTaller(0)
        val own = fromBottom()
        assertTrue("it has labels", own.isNotEmpty())
        for (extra in listOf(1, 1, 0)) { card.laidOutTaller(extra); assertEquals("$extra px taller", own, fromBottom()) }
    }

    @Test fun aFullCoversShadeReachesAsFarAsItsArtwork() {
        val card = drawnCase("mini-media-player-full-cover-movie")
        val art = ParityViews.all(card).first { it.javaClass.simpleName == "MmpArtView" }
        for (extra in listOf(0, 1, 1, 0)) {
            card.laidOutTaller(extra)
            assertEquals("$extra px taller", art.height.toFloat(), field<Float>(art, "playerBottom"), 0.75f)
        }
        card.laidOutTaller(1)
        val taller = field<Float>(art, "playerBottom")
        card.laidOutTaller(0)
        assertEquals(1f, taller - field<Float>(art, "playerBottom"), 1e-3f)
    }

    @Test fun aFloorplanReachesTheBottomOfACardLaidOutAPxTaller() {
        val activity = screen()
        val card = dev.glassworks.engine.vitro.cards.PictureElementsCardView(context(activity), config("""{"type":"picture-elements","image":"/local/none.png","aspect_ratio":"16:9","elements":[]}"""))
        // 484 px inside its border: 272.25 px of picture and 2 of border.
        val block = object : View(activity), ExactHeight {
            override val exactHeightPx = 10.4f
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 10)
        }
        val grid = HaGridLayout(activity, 1, 0, 0, true).apply { addView(block, HaGridLayout.LayoutParams(1)); addView(card, HaGridLayout.LayoutParams(1)) }
        repeat(3) {
            grid.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, 486, grid.measuredHeight)
        }
        assertEquals(274 to 275, card.measuredHeight to card.height)
        val plan = card.getChildAt(0) as ViewGroup
        assertEquals("the floorplan and its picture", listOf(274, 273), listOf(plan.bottom, plan.getChildAt(0).height))
    }

    @Test fun aMiniGraphsHeaderIsNoTallerWithLargerText() {
        // Upstream's sizes are plain px: HA's icon line stays 36.25 px at 1.5x.
        entity("sensor.t", "21.5", "friendly_name" to "T", "unit_of_measurement" to "°C")
        val activity = screen()
        val heights = listOf(1f, 1.25f).map { scale ->
            exact(dev.glassworks.engine.vitro.cards.MiniGraphCardView(context(activity, scale), config("""{"type":"custom:mini-graph-card","entities":["sensor.t"]}""")).at(activity, 486))
        }
        assertEquals(heights[0], heights[1], 0.02)
    }

    @Test fun aLightsDialFollowsItsCellsExactWidth() {
        entity("light.a", "on", "friendly_name" to "Lamp", "brightness" to 128, "supported_color_modes" to listOf("brightness"))
        val activity = screen()
        // 240.5 px: 2 of border, 24 + 24 + 190.5 of dial, 24 + 24 and two 40.32 px lines, 84 up.
        val card = dev.glassworks.engine.vitro.cards.LightCardView(context(activity), config("""{"type":"light","entity":"light.a"}""")).at(activity, 481, cols = 2)
        assertEquals(285.14, exact(card), 0.06)
    }

    @Test fun barsAFractionOfAPxTallAddUpToWhatTheyAre() {
        for (i in 1..4) entity("sensor.b$i", "${i * 20}", "friendly_name" to "B$i", "unit_of_measurement" to "%")
        val activity = screen()
        val card = dev.glassworks.engine.vitro.cards.BarCardView(context(activity),
            config("""{"type":"custom:bar-card","height":25,"positions":{"icon":"off","name":"inside","value":"inside"},"entities":["sensor.b1","sensor.b2","sensor.b3","sensor.b4"]}""")).at(activity, 486)
        // 25 CSS px is 37.5 at 1.5x: 2 + 24 + 4 x 37.5 + 3 x 12 + 24.
        assertEquals(236.0, exact(card), 0.01)
        assertEquals(236, card.measuredHeight)
        assertEquals(listOf(38, 37, 38, 37), card.rows.map { (it.fill.parent as View).height })
    }

    @Test fun aPlantsReadingWithoutAUnitHasNoLineForIt() {
        entity("plant.fern", "ok", "friendly_name" to "Fern", "moisture" to 12, "sensors" to emptyMap<String, String>())
        val activity = screen()
        val card = dev.glassworks.engine.vitro.cards.PlantStatusCardView(context(activity), config("""{"type":"plant-status","entity":"plant.fern"}""")).at(activity, 486)
        // 277.05 with a unit's 33.6 px line.
        assertEquals(243.45, exact(card), 0.06)
        assertEquals(243, card.measuredHeight)
    }

    @Test fun aCardThatFailedIsNotAskedAgain() {
        val activity = screen()
        var asked = 0
        val card = object : dev.glassworks.engine.vitro.ui.CardSurface(context(activity)), ExactHeight {
            override val exactHeightPx: Float get() { asked++; error("again") }
            override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) = error("the card's own measure")
        }.at(activity, 486)
        assertTrue(card.failure != null && exact(card).isNaN())
        assertEquals(0, asked)
    }

    @Test fun hasWarningInACardsPlaceIsAsTallAsItsErrorCard() {
        // 84.25 px, as `tile-no-entity`'s error card on the device run's b726 (#3496).
        val activity = screen()
        store.markSnapshot(emptySet())
        for (card in listOf("""{"type":"plant-status","entity":"plant.gone"}""", """{"type":"gauge","entity":"sensor.gone"}""", """{"type":"light","entity":"light.gone"}""")) {
            val view = when (config(card).type) {
                "gauge" -> dev.glassworks.engine.vitro.cards.GaugeCardView(context(activity), config(card))
                "light" -> dev.glassworks.engine.vitro.cards.LightCardView(context(activity), config(card))
                else -> dev.glassworks.engine.vitro.cards.PlantStatusCardView(context(activity), config(card))
            }
            assertEquals(card, 84.25, exact(view.at(activity, 486)), 0.001)
        }
        assertEquals(84.25, exact(dev.glassworks.engine.vitro.cards.HaErrorCardView(context(activity), "No entity").at(activity, 486)), 0.001)
    }

    /** What decides the height of a card in a slot is the slot. */
    @Test fun aCardSizedBySomethingElseReportsNone() {
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        val cases = ParityCase.loadAll(root).associateBy { it.id }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        for (id in listOf("picture-entity-rows-3", "statistics-graph-rows")) {
            val case = cases.getValue(id)
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val card = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ParityReference.find(root, frame, case), drawBitmap = false).slotViews.first()
            assertTrue(id, heights(activity, card, 324, 0.0).first.isNaN())
        }
    }

    private companion object {
        const val GAP = 36
    }
}
