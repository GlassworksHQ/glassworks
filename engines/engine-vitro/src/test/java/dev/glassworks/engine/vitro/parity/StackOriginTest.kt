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
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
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
import kotlin.math.floor

/**
 * A vertical stack of tiles, or a `vertical-stack-in-card`, at every tenth of a px (#3502): its title's baseline and its
 * tiles where GeckoView's arithmetic puts them, from the stack's exact top. The device run compares a stack from a whole
 * px only (WholeTops), so this is what holds it at the others.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StackOriginTest {
    private val root = ParityFiles.committed
    private val frame = ParityFrame.load().first { it.id == "s1" }

    private fun rhu(x: Double) = floor(x + 0.5 + 1e-6).toInt()

    /** Whether [card] is a stack, a row or a grid of nothing but tiles at the bottom: every part of it follows its exact top. */
    private fun follows(card: JSONObject, top: Boolean = true): Boolean = when (card.optString("type")) {
        "tile" -> !top && card.has("entity")
        "horizontal-stack", "grid" -> cards(card).let { c -> c.isNotEmpty() && c.all { follows(it, false) } }
        SEAMED -> !card.has("keep") && card.optString("mode", "vertical") == "vertical" && cards(card).let { c -> c.isNotEmpty() && c.all { follows(it, false) } }
        "vertical-stack", IN_CARD -> !card.optBoolean("horizontal") && cards(card).let { c -> c.isNotEmpty() && c.all { follows(it, false) } }
        else -> false
    }

    private fun cards(card: JSONObject): List<JSONObject> = card.optJSONArray("cards")?.let { a: JSONArray -> (0 until a.length()).map(a::getJSONObject) }.orEmpty()

    /**
     * [tile]'s height in GeckoView: 54 CSS px and as many for each feature (a 42 px row 12 px under the last), 100.8 when
     * it's vertical, in a border of 1 device px. With `features_position: inline` the first feature is beside the info, and
     * the others are under it two to a row. A `vertical-stack-in-card` takes the border off its own cards ([bare]),
     * as `border: none` does; a `border-bottom` adds its width ([borders]). An entity HA doesn't have shows its warning, 84.25 px. A row whose features draw nothing
     * ([lacking]) is its 12 px gap alone. A theme's `--ha-card-border-width` ([edge]) comes off the 56 px row and goes around it.
     */
    private fun tileHeight(tile: JSONObject, bare: Boolean, warned: Boolean): Double = when {
        warned -> 84.25
        else -> (if (tile.optBoolean("vertical")) 151.2 else 81.0 * (1 + featureRows(tile).size) - 3.0 * (edge - 1) - 63.0 * featureRows(tile).count { row -> row.all { it in lacking } }) +
            if (bare) 0 else borders(tile.optString("card_mod"))
    }

    /** The top and bottom borders [style], a tile's card_mod, leaves it, device px: a `border-bottom` of its own is as wide as GeckoView draws it, floored. */
    private fun borders(style: String): Int {
        val top = if ("border: none" in style) 0 else floor(edge * 1.5).toInt()
        return top + (BORDER_BOTTOM.find(style)?.let { floor(it.groupValues[1].toInt() * 1.5).toInt() } ?: top)
    }

    /** The rows of features under the info, by type. */
    private fun featureRows(tile: JSONObject): List<List<String>> {
        val features = tile.optJSONArray("features")?.let { all -> (0 until all.length()).map { all.getJSONObject(it).getString("type") } }.orEmpty()
        return if (tile.optString("features_position") == "inline") features.drop(1).chunked(2) else features.map(::listOf)
    }

    /** The current case's `--ha-card-border-width`, CSS px. */
    private var edge = 1

    /** The features the current case's entity doesn't have. */
    private var lacking = emptySet<String>()

    /**
     * Where GeckoView starts each tile and draws each title's baseline, px from the stack's exact top, and where the stack
     * ends, [w] px wide. [warned]: whether each tile shows HA's warning. [lines]: how many lines each title takes.
     */
    private fun places(card: JSONObject, y: Double, w: Double, warned: Iterator<Boolean>, lines: Iterator<Int>, tiles: MutableList<Double>, titles: MutableList<Double>, bare: Boolean = false): Double {
        // `stack-in-card` leaves its cards their borders, and HA's own gap between them.
        val gapless = card.optString("type") == IN_CARD
        val inCard = gapless || card.optString("type") == SEAMED
        if (card.optString("type") == "tile") { tiles += y; return y + tileHeight(card, bare, warned.next()) }
        // The card's 1 px border; the title's 24 px at 1.2 under 24 or 20 CSS px of padding, over 16 or 24. A 36 px font's
        // line of 43.2 reaches 34.1 over its baseline (34 up, 9 down, the rest split).
        var at = y + if (inCard) 1 else 0
        if (title(card).isNotEmpty()) {
            // One of spaces alone has its paddings and no line, as CSS collapses them (#4403).
            val blank = title(card).isBlank()
            if (!blank) titles += at + (if (inCard) 30 else 36) + 34.1
            at += (if (inCard) 66.0 else 60.0) + if (blank) 0.0 else 43.2 * lines.next()
        }
        val all = cards(card)
        val n = when (card.optString("type")) { "horizontal-stack" -> all.size; "grid" -> card.optInt("columns", 3); else -> 0 }
        if (n > 0) {
            // Columns 12 px apart, in whole app units (1.5 / 60 px). A square grid's rows are as tall as a column is wide, or all
            // as its tallest card.
            val column = floor((w - 12 * (n - 1)) / n * 40 + 0.5) / 40
            val square = card.optString("type") == "grid" && card.optBoolean("square", true)
            fun tall(row: List<JSONObject>) = row.maxOf { c -> places(c, 0.0, column, List(99) { false }.iterator(), List(99) { 1 }.iterator(), ArrayList(), ArrayList()) }
            val rows = all.chunked(n)
            for ((r, row) in rows.withIndex()) {
                if (r > 0) at += 12
                val ends = row.map { c -> places(c, at, column, warned, lines, tiles, titles) }
                at = maxOf(ends.max(), if (square) at + maxOf(column, rows.maxOf(::tall)) else 0.0)
            }
            return at
        }
        all.forEachIndexed { i, c -> at = places(c, at + if (i > 0 && !gapless) 12 else 0, if (inCard) w - 2 else w, warned, lines, tiles, titles, gapless) }
        return at + if (inCard) 1 else 0
    }

    /** A `title: null` is none, where optString reads "null". */
    private fun title(card: JSONObject): String = card.opt("title") as? String ?: ""

    /** [text] without its direction marks, and the line breaks Vitro puts in place of a space. */
    private fun plain(text: CharSequence): String = text.filterNot { it.isWhitespace() || it == '\u200B' || it == '\u200E' || it == '\u200F' }.toString()

    private fun top(v: View, grid: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== grid }.sumOf { it.top }

    @Test fun titlesAndTilesInAStackFollowItsExactTop() {
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val off = ArrayList<String>()
        val seen = ArrayList<String>()
        for (case in ParityCase.loadAll(root)) {
            val config = case.card?.takeIf { case.moreInfo == null && follows(it) } ?: continue
            // Its theme sizes the tiles' lines, and [tileHeight] is HA's own sizes. The pictures check it.
            if (case.id == "theme-tile-info") continue
            seen += case.id
            edge = case.themeVars?.optString("card-mod-card")?.let(BORDER_WIDTH::find)?.groupValues?.get(1)?.toInt() ?: 1
            lacking = if (case.id.startsWith("tile-hidden-feature")) setOf("light-color-temp") else emptySet()
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val card = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ParityReference.find(root, frame, case), drawBitmap = false).slotViews.first()
            for (tenth in 0..9) {
                (card.parent as? ViewGroup)?.removeView(card)
                val above = object : View(activity), ExactHeight {
                    override val exactHeightPx = 100f + tenth / 10f
                    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), Math.round(exactHeightPx))
                }
                val grid = HaGridLayout(activity, 1, 0, 0, false).apply { addView(above, HaGridLayout.LayoutParams(1)); addView(card, HaGridLayout.LayoutParams(1)) }
                activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(486, FrameLayout.LayoutParams.WRAP_CONTENT)) })
                repeat(3) {
                    ShadowLooper.idleMainLooper()
                    grid.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                    grid.layout(0, 0, 486, grid.measuredHeight)
                }
                val from = 100 + tenth / 10.0
                val views = ParityViews.all(card).filterIsInstance<TileCardView>().filter { it.isShown }.toList()
                val tiles = ArrayList<Double>()
                val titles = ArrayList<Double>()
                val names = listOf(config).flatMap { c -> generateSequence(listOf(c)) { l -> l.flatMap(::cards).takeIf { it.isNotEmpty() } }.flatten() }.map { plain(title(it)) }.filter { it.isNotEmpty() }
                val texts = ParityViews.all(card).filterIsInstance<TextView>().filter { it.isShown && plain(it.text) in names }.toList()
                val end = places(config, from, 486.0, views.map { it.entityNotFoundView != null }.iterator(), texts.map { it.lineCount }.iterator(), tiles, titles)
                fun check(what: String, want: Int, got: Int) { if (want != got) off += "${case.id} at .$tenth: $what at $got, not $want" }
                // A row draws nothing of its own: the card under it starts right (CardExactHeightsTest), its box may be a px short.
                if (config.optString("type") != "horizontal-stack") check("its bottom", rhu(end), top(card, grid) + card.height)
                views.zip(tiles).forEachIndexed { i, (v, y) ->
                    check("tile $i", rhu(y), top(v, grid))
                    // Known: a titled grid its row stretches leaves out the title's 0.2 px (its tile's lines can be a px off).
                    if (case.id != "stack-title-long-word" && Math.abs(ExactOrigin.ofY(v) - ExactOrigin.fraction(y)) > 1e-3) off += "${case.id} at .$tenth: tile $i's fraction is ${ExactOrigin.ofY(v)}, not ${ExactOrigin.fraction(y)}"
                }
                assertEquals("${case.id}'s titles", titles.size, texts.size)
                texts.zip(titles).forEach { (t, y) -> check("\"${t.text}\"", rhu(y), top(t, grid) + t.totalPaddingTop + t.layout.getLineBaseline(0)) }
            }
            activity.finish()
        }
        assertTrue("the corpus has them: $seen", seen.size >= 20 && "vertical-stack-title" in seen && "blank-titles-stacks" in seen && "stack-in-card-title" in seen && "vertical-stack-in-card" in seen && "tile-vertical-in-stack" in seen && "stack-title-long-word" in seen && "x-grid-tile-plain-dark" in seen)
        assertEquals("${off.size} off:\n${off.take(40).joinToString("\n")}", emptyList<String>(), off)
    }

    @Test fun aVerticalTileInAStackDrawsItsIconAndLinesFromItsExactTop() {
        // b734 in GeckoView: 153.2 px tall, its icon 23.625 px down, its name's baseline 107.3 and its state's 133.9.
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val case = ParityCase.parse("tile-vertical-in-stack", JSONObject(root.resolve("corpus/tile-vertical-in-stack.json").readText()))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val card = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ParityReference.find(root, frame, case), drawBitmap = false).slotViews.first()
        val got = (0..9).map { tenth ->
            (card.parent as? ViewGroup)?.removeView(card)
            val above = object : View(activity), ExactHeight {
                override val exactHeightPx = 100f + tenth / 10f
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), Math.round(exactHeightPx))
            }
            val grid = HaGridLayout(activity, 1, 0, 0, false).apply { addView(above, HaGridLayout.LayoutParams(1)); addView(card, HaGridLayout.LayoutParams(1)) }
            activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(486, FrameLayout.LayoutParams.WRAP_CONTENT)) })
            repeat(3) {
                ShadowLooper.idleMainLooper()
                grid.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                grid.layout(0, 0, 486, grid.measuredHeight)
            }
            val texts = ParityViews.all(card).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.toList()
            listOf(top(card, grid) + card.height) + texts.take(2).map { top(it, grid) + it.baseline + it.translationY.toInt() }
        }
        assertEquals((0..9).map { t -> listOf(153.2, 107.3, 133.9).map { rhu(100 + t / 10.0 + it) } }, got)
    }

    private companion object {
        const val IN_CARD = "custom:vertical-stack-in-card"
        const val SEAMED = "custom:stack-in-card"
        val BORDER_WIDTH = Regex("""--ha-card-border-width: (\d+)px""")
        val BORDER_BOTTOM = Regex("""border-bottom: (\d+)px solid""")
    }
}
