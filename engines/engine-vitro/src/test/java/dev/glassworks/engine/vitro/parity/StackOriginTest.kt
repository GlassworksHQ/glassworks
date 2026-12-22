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

    /** Whether [card] is a stack of nothing but tiles at the bottom, not laid out sideways: every part of it follows its exact top. */
    private fun follows(card: JSONObject, top: Boolean = true): Boolean = when (card.optString("type")) {
        "tile" -> !top && card.has("entity")
        "vertical-stack", IN_CARD -> !card.optBoolean("horizontal") && cards(card).let { c -> c.isNotEmpty() && c.all { follows(it, false) } }
        else -> false
    }

    private fun cards(card: JSONObject): List<JSONObject> = card.optJSONArray("cards")?.let { a: JSONArray -> (0 until a.length()).map(a::getJSONObject) }.orEmpty()

    /**
     * [tile]'s height in GeckoView: 54 CSS px and as many for each feature (a 42 px row 12 px under the last), 100.8 when
     * it's vertical, in a border of 1 device px. A `vertical-stack-in-card` takes the border off its own cards ([bare]),
     * as `border: none` does. An entity HA doesn't have shows its warning, 84.25 px.
     */
    private fun tileHeight(tile: JSONObject, bare: Boolean, warned: Boolean): Double = when {
        warned -> 84.25
        else -> (if (tile.optBoolean("vertical")) 151.2 else 81.0 * (1 + (tile.optJSONArray("features")?.length() ?: 0))) +
            if (bare || "border: none" in tile.optString("card_mod")) 0 else 2
    }

    /**
     * Where GeckoView starts each tile and draws each title's baseline, px from the stack's exact top, and where the stack
     * ends. [warned]: whether each tile shows HA's warning.
     */
    private fun places(card: JSONObject, y: Double, warned: Iterator<Boolean>, tiles: MutableList<Double>, titles: MutableList<Double>, bare: Boolean = false): Double {
        val inCard = card.optString("type") == IN_CARD
        if (card.optString("type") == "tile") { tiles += y; return y + tileHeight(card, bare, warned.next()) }
        // The card's 1 px border; the title's 24 px at 1.2 under 24 or 20 CSS px of padding, over 16 or 24. A 36 px font's
        // line of 43.2 reaches 34.1 over its baseline (34 up, 9 down, the rest split).
        var at = y + if (inCard) 1 else 0
        if (card.optString("title").isNotEmpty()) {
            titles += at + (if (inCard) 30 else 36) + 34.1
            at += if (inCard) 109.2 else 103.2
        }
        cards(card).forEachIndexed { i, c -> at = places(c, at + if (i > 0 && !inCard) 12 else 0, warned, tiles, titles, inCard) }
        return at + if (inCard) 1 else 0
    }

    private fun top(v: View, grid: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== grid }.sumOf { it.top }

    @Test fun titlesAndTilesInAStackFollowItsExactTop() {
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val off = ArrayList<String>()
        val seen = ArrayList<String>()
        for (case in ParityCase.loadAll(root)) {
            val config = case.card?.takeIf { case.moreInfo == null && follows(it) } ?: continue
            seen += case.id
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
                val end = places(config, from, views.map { it.entityNotFoundView != null }.iterator(), tiles, titles)
                fun check(what: String, want: Int, got: Int) { if (want != got) off += "${case.id} at .$tenth: $what at $got, not $want" }
                check("its bottom", rhu(end), top(card, grid) + card.height)
                views.zip(tiles).forEachIndexed { i, (v, y) ->
                    check("tile $i", rhu(y), top(v, grid))
                    if (Math.abs(ExactOrigin.ofY(v) - ExactOrigin.fraction(y)) > 1e-3) off += "${case.id} at .$tenth: tile $i's fraction is ${ExactOrigin.ofY(v)}, not ${ExactOrigin.fraction(y)}"
                }
                val names = listOf(config).flatMap { c -> generateSequence(listOf(c)) { l -> l.flatMap(::cards).takeIf { it.isNotEmpty() } }.flatten() }.map { it.optString("title") }.filter { it.isNotEmpty() }
                val texts = ParityViews.all(card).filterIsInstance<TextView>().filter { it.isShown && it.text.toString().trim('\u200E', '\u200F') in names }.toList()
                assertEquals("${case.id}'s titles", titles.size, texts.size)
                texts.zip(titles).forEach { (t, y) -> check("\"${t.text}\"", rhu(y), top(t, grid) + t.baseline) }
            }
            activity.finish()
        }
        assertTrue("the corpus has them: $seen", seen.size >= 20 && "vertical-stack-title" in seen && "vertical-stack-in-card" in seen && "tile-vertical-in-stack" in seen)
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
    }
}
