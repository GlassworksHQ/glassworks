/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TrendGraphFeatureView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * A tile's trend graph and its name under a fractional card top (#3298's device runs). GeckoView snaps the graph's svg
 * origin and each line's baseline to the device grid from the tile's exact top: the w498 tile at 5799.7 device px, whose
 * border sits at 5800, has its line and its name a whole px above a tile at a whole 5800 (GeckoView's line -1.002 px
 * over 167 columns, its name -1.000, its state +0.001), where a sub-px translate moved Vitro's line 0.285.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TrendGraphOriginYTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, haConfig = { JSONObject() },
        store = EntityStore().apply {
            putLocal(EntityState("sensor.lounge", "22.2", mapOf("friendly_name" to "Lounge", "unit_of_measurement" to "°C")))
        },
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** A block [exact] device px tall above the tile: its exact height puts the tile's top where it says. */
    private class Above(context: android.content.Context, var exact: Float) : View(context), ExactHeight {
        override val exactHeightPx get() = exact
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(exact))
    }

    /** Where each path is drawn, device px down from the view's top: the canvas's vertical translation as it draws it. */
    private class Recording(bitmap: Bitmap) : Canvas(bitmap) {
        val ys = ArrayList<Float>()
        private var ty = 0f
        private val saved = ArrayList<Float>()

        override fun save(): Int {
            saved += ty
            return super.save()
        }

        override fun restore() {
            ty = saved.removeAt(saved.lastIndex)
            super.restore()
        }

        override fun translate(dx: Float, dy: Float) {
            ty += dy
            super.translate(dx, dy)
        }

        override fun drawPath(path: Path, paint: Paint) {
            ys += ty
        }
    }

    private class Laid(val grid: HaGridLayout, val above: Above, val tile: TileCardView)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun pass(root: ViewGroup) {
        root.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val deadline = System.nanoTime() + 10_000_000_000L
        do {
            ShadowLooper.idleMainLooper()
            if (GraphWork.pending.get() == 0) break
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        ShadowLooper.idleMainLooper()
    }

    /** A sections column: the block above, then the tile with its graph in two 56 px rows (120 CSS px). */
    private fun laid(aboveExact: Float): Laid {
        val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "tile", "entity": "sensor.lounge", "features": [{"type": "trend-graph"}]}""")))
        val above = Above(activity, aboveExact)
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(above, HaGridLayout.LayoutParams(1))
            addView(tile, HaGridLayout.LayoutParams(1, fixedHeight = Math.round(120 * dp), rowSpan = 2))
        }
        pass(grid)
        return Laid(grid, above, tile)
    }

    /** The graph's paths (fill and line), each where it's drawn in the view. */
    private fun drawn(l: Laid): List<Float> {
        val graph = all(l.tile).filterIsInstance<TrendGraphFeatureView>().single()
        val canvas = Recording(Bitmap.createBitmap(graph.width, graph.height, Bitmap.Config.ARGB_8888))
        graph.draw(canvas)
        assertTrue("the graph draws its line", canvas.ys.isNotEmpty())
        return canvas.ys
    }

    @Test
    fun theGraphFollowsTheTilesExactTop() {
        val whole = laid(5800f)
        val fractional = laid(5799.7f)
        val above = laid(5800.4f)
        // The border is at round_half_up of the exact top for all three: the graph view sits at the same whole px.
        assertEquals(whole.tile.top, fractional.tile.top)
        assertEquals(whole.tile.top, above.tile.top)
        // The graph's exact offset in a 2-row tile at 1.5x: 120 - 1 - 12 - 42 = 65 CSS px, 97.5 device px. At a whole top
        // it's drawn where the view is; at 5799.7, round_half_up(97.2) is 97, a px up; at 5800.4, round_half_up(97.9) is 98.
        drawn(whole).forEach { assertEquals(0f, it, 0.001f) }
        drawn(fractional).forEach { assertEquals(-1f, it, 0.001f) }
        drawn(above).forEach { assertEquals(0f, it, 0.001f) }
    }

    @Test
    fun aTopThatOnlyGetsANewFractionMovesTheGraph() {
        // The block above shrinks by 0.3 px: the tile's whole top stays, only its fraction changes, and the grid lays out
        // again only what reads it as it lays out ([dev.glassworks.engine.vitro.ui.LaysOutFromOriginY]): the tile.
        val l = laid(5800f)
        val top = l.tile.top
        l.above.exact = 5799.7f
        l.above.requestLayout()
        pass(l.grid)
        assertEquals(top, l.tile.top)
        drawn(l).forEach { assertEquals(-1f, it, 0.001f) }
        l.above.exact = 5800f
        l.above.requestLayout()
        pass(l.grid)
        drawn(l).forEach { assertEquals(0f, it, 0.001f) }
    }

    @Test
    fun theNameFollowsTheTilesExactTopAndTheStateStays() {
        // The device run's w498 tile at 5799.7: GeckoView's name a px higher than at a whole 5800, its state where it was.
        fun texts(l: Laid) = all(l.tile).filterIsInstance<android.widget.TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        val whole = texts(laid(5800f))
        val fractional = texts(laid(5799.7f))
        assertEquals(2, fractional.size)
        whole.forEach { assertEquals("${it.text} at a whole top", 0f, it.translationY, 0.001f) }
        assertEquals("the name, a px up", -1f, fractional[0].translationY, 0.001f)
        assertEquals("the state, where it was", 0f, fractional[1].translationY, 0.001f)
    }
}
