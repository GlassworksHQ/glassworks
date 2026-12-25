/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartStretch
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.ChartZoomSlider
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.data.HaText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlin.math.abs

/** Two fingers on [host], a chart of [card] that moves its lines or bars in a layer of their own meanwhile (#4221). */
internal class ChartPinches(private val card: View, private val host: ZoomableChart, private val name: String, private val idle: () -> Unit) {
    private val chart = host.chart
    private var down = 0L

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    val layer: ChartStretch? get() = (0 until host.childCount).map(host::getChildAt).filterIsInstance<ChartStretch>().singleOrNull()

    private fun send(action: Int, vararg xs: Float) {
        if (action == MotionEvent.ACTION_DOWN) down = SystemClock.uptimeMillis()
        val props = Array(xs.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(xs.size) { i -> MotionEvent.PointerCoords().apply { x = xs[i]; y = 90f; pressure = 1f; size = 1f } }
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, xs.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0x1002, 0).let { chart.dispatchTouchEvent(it); it.recycle() }
        idle()
    }

    /** From [from] to [to], px, in [steps]; [each] after each. The fingers stay. */
    fun move(from: Pair<Float, Float>, to: Pair<Float, Float>, steps: Int = 10, each: () -> Unit = {}) {
        send(MotionEvent.ACTION_DOWN, from.first)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), from.first, from.second)
        for (i in 1..steps) {
            send(MotionEvent.ACTION_MOVE, from.first + (to.first - from.first) * i / steps, from.second + (to.second - from.second) * i / steps)
            each()
        }
        last = to
    }

    private var last = 0f to 0f

    fun lift() {
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), last.first, last.second)
        send(MotionEvent.ACTION_UP, last.first)
        repeat(3) { idle() }
    }

    fun picture(): Bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); host.draw(Canvas(it)) }

    private fun bounds(v: View) = Rect(0, 0, v.width, v.height).also { (card as ViewGroup).offsetDescendantRectToMyCoords(v, it) }
    private fun places() = Triple(card.height, host.height, all(card).filterIsInstance<ChartLegendView>().filter { it.isShown }.map(::bounds))

    private fun layAgain() {
        all(card).forEach { it.forceLayout() }
        card.requestLayout()
        idle()
    }

    /** The layer, cut and all, draws only in the plot (and [EDGE] px around it), and is as high as the plot is now. */
    private fun staysInThePlot(l: ChartStretch, step: String) {
        val with = picture()
        l.alpha = 0f
        val without = picture()
        l.alpha = 1f
        val dp = host.resources.displayMetrics.density
        fun px(r: RectF) = RectF(r.left * dp, r.top * dp, r.right * dp, r.bottom * dp)
        val plot = px(chart.builtScene!!.plot!!)
        val edge = EDGE * dp
        val out = ArrayList<String>()
        for (y in 0 until with.height) for (x in 0 until with.width) {
            if (with.getPixel(x, y) != without.getPixel(x, y) && !(x >= plot.left - edge && x <= plot.right + edge && y >= plot.top - edge && y <= plot.bottom + edge)) out += "$x,$y"
        }
        assertTrue("$name, $step: ${out.size} px outside $plot: ${out.take(3)}", out.isEmpty())
        val lines = l.getChildAt(0)
        val drawn = px(l.drawnPlot!!)
        assertEquals("$name, $step: the plot's top", plot.top, drawn.top * lines.scaleY + lines.translationY, 0.5f)
        assertEquals("$name, $step: the plot's bottom", plot.bottom, drawn.bottom * lines.scaleY + lines.translationY, 0.5f)
    }

    /** From its middle out to all of it, where the slider goes and the plot gets higher: the layer goes along and never past the plot. */
    fun checkOut() {
        host.show(40.0, 60.0)
        repeat(3) { idle() }
        var step = 0
        var heights = emptySet<Float>()
        move(60f to 420f, 236f to 244f, steps = 24) {
            step++
            val l = layer?.takeIf { it.shows } ?: return@move
            staysInThePlot(l, "step $step, ${host.zoom}")
            heights = heights + chart.builtScene!!.plot!!.height()
        }
        assertEquals("$name: all of it", ChartZoom.WHOLE, host.zoom)
        assertEquals("$name: the slider went with fingers on it: $heights", 2, heights.size)
        lift()
        assertFalse("$name: the layer is gone", layer!!.shows)
    }

    /**
     * In and out: the legend, the slider and the reset button stay and work, TalkBack hears of the chart and never of the
     * layer, and once the fingers are gone the chart is just what it would be without them.
     */
    fun check() {
        val before = places()
        for ((from, to) in listOf((200f to 260f) to (100f to 360f), (140f to 340f) to (180f to 290f))) {
            var moved = 0
            move(from, to) {
                val l = layer?.takeIf { it.shows } ?: return@move
                moved++
                assertEquals("$name: TalkBack doesn't see it", View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, l.importantForAccessibility)
                val scene = chart.builtScene!!
                assertEquals("$name: the chart says what it shows", scene.said ?: scene.texts.joinToString(", ") { it.text }, chart.contentDescription)
                assertTrue("$name: a layer with something in it", l.drawings > 0)
            }
            assertTrue("$name: moved in a layer ($moved)", moved >= 7)
            layAgain()
            assertEquals("$name: fingers down", before, places())
            lift()
            layAgain()
            assertFalse("$name: the layer is gone", layer!!.shows)
            assertEquals("$name: the fingers gone", before, places())
            val zoom = host.zoom
            assertTrue("$name: $zoom", zoom.isZoomed)
            val pinched = picture()
            host.show(0.0, 100.0)
            repeat(3) { idle() }
            host.show(zoom.start, zoom.end)
            repeat(3) { idle() }
            assertEquals("$name: the same window without fingers, px that differ", 0, differ(pinched, picture()))
        }
        val slider = all(host).single { it is ChartZoomSlider && it.isShown }
        val reset = all(host).single { it.isShown && it.contentDescription == HaText.ui("ui.components.history_charts.zoom_reset") }
        for (v in listOf(slider, reset)) assertTrue("$name: in the chart: ${v.top}..${v.bottom} of ${host.height}", v.height > 0 && v.bottom <= host.height)
        reset.performClick()
        repeat(3) { idle() }
        assertEquals("$name: the button shows all of it", ChartZoom.WHOLE, host.zoom)
        checkOut()
    }

    companion object {
        /** A line's own width, and what antialiasing adds. */
        private const val EDGE = 2.5f

        /** How many px of [a] and [b] differ by more than [by] in a channel. */
        fun differ(a: Bitmap, b: Bitmap, by: Int = 8): Int {
            assertEquals(a.width to a.height, b.width to b.height)
            val x = IntArray(a.width * a.height).also { a.getPixels(it, 0, a.width, 0, 0, a.width, a.height) }
            val y = IntArray(x.size).also { b.getPixels(it, 0, a.width, 0, 0, a.width, a.height) }
            return x.indices.count { i -> listOf(0, 8, 16).any { s -> abs((x[i] shr s and 0xFF) - (y[i] shr s and 0xFF)) > by } }
        }
    }
}
