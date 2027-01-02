/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.View
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartLabels
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.ECharts
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.IntBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.floor
import org.junit.Rule

/**
 * A chart's stretched labels ([ChartView], [ECharts.canvasStretch]) come out byte for byte as they did when each
 * scene rasterized all its labels at its layout. [oracle] is that rasterizer as it was, each label into a bitmap of its own
 * size, and [expected] draws its labels as onDraw drew them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChartLabelReuseTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val density = 1.5f

    @Before
    fun clearSharedLabels() = ChartLabels.drop()

    private fun labels(shift: Float = 0f, extra: List<ChartScene.Text> = emptyList()): List<ChartScene.Text> = listOf(
        ChartScene.Text("8:00 PM", 319.5f + shift, 40f, Paint.Align.CENTER, Color.WHITE, false),
        ChartScene.Text("12:00 AM", 30f, 40f, Paint.Align.CENTER, Color.WHITE, false),
        ChartScene.Text("4:00 AM", 610f, 40f, Paint.Align.CENTER, 0xFF9E9E9E.toInt(), false),
        ChartScene.Text("21.5 °C", 44f, 12.3f, Paint.Align.RIGHT, 0xFFE0E0E0.toInt(), false),
        ChartScene.Text("1,020", 44f, 25.7f, Paint.Align.RIGHT, 0xFFE0E0E0.toInt(), true),
        ChartScene.Text("Living room temperature", 50f, 6f, Paint.Align.LEFT, 0xFF03A9F4.toInt(), true, size = 14f),
        ChartScene.Text("A label too long for its room", 300f, 52f, Paint.Align.LEFT, Color.WHITE, false),
        // The same label twice in a scene: one raster, drawn twice.
        ChartScene.Text("8:00 PM", 319.5f + shift, 40f, Paint.Align.CENTER, Color.WHITE, false),
        ChartScene.Text("", 100f, 30f, Paint.Align.LEFT, Color.WHITE, false),
        ChartScene.Text("jeudi", 200.25f, 33.3f, Paint.Align.LEFT, Color.WHITE, false, size = 11.5f),
    ) + extra

    private fun scene(texts: List<ChartScene.Text>) = ChartScene().apply {
        // A line under the labels, so the label pass isn't drawn on its own.
        val path = android.graphics.Path().apply { moveTo(0f, 30f); lineTo(600f, 20f) }
        stroke(ChartScene.Stroke(path, 0xFF03A9F4.toInt(), 2f, null))
        for (t in texts) text(t)
    }

    private fun chart(widthPx: Int, heightCss: Float, texts: List<ChartScene.Text>): ChartView {
        val v = ChartView(activity, density)
        v.heightCss = heightCss
        v.setSizedScene { _, _ -> scene(texts) }
        layOut(v, widthPx)
        return v
    }

    private fun layOut(v: ChartView, widthPx: Int) {
        val h = Math.round(v.heightCss * density)
        v.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, widthPx, h)
    }

    private fun drawn(v: View): IntArray {
        settleChartLabels()
        return frame(v)
    }

    private fun frame(v: View): IntArray {
        val bmp = Bitmap.createBitmap(v.width + 2, v.height + 2, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return pixels(bmp)
    }

    private fun pixels(bmp: Bitmap) = IntArray(bmp.width * bmp.height).also { bmp.copyPixelsToBuffer(IntBuffer.wrap(it)) }

    /** The old label rasterizer, as it was before this change (HaChart.kt's rasterize), each label in a bitmap of its own. */
    private fun oracle(t: ChartScene.Text, sx: Float, sy: Float): Triple<Bitmap, Int, Int>? {
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        textPaint.cssTypeface = VitroFonts.system(if (t.bold) 700 else 400)
        textPaint.textSize = t.size
        textPaint.color = t.color
        textPaint.textAlign = t.align
        val text = t.text
        if (text.isEmpty()) return null
        val by = ChartView.baselineY(t.cy, t.size, density)
        val width = textPaint.measureText(text)
        val start = when (t.align) { Paint.Align.CENTER -> t.x - width / 2f; Paint.Align.RIGHT -> t.x - width; else -> t.x }
        val fm = textPaint.fontMetrics
        val pad = 2 + ceil(t.size * density * 0.25f).toInt()
        val x0 = floor(start * density).toInt() - pad
        val y0 = floor((by + fm.top) * density).toInt() - pad
        val x1 = ceil((start + width) * density).toInt() + pad
        val y1 = ceil((by + fm.bottom) * density).toInt() + pad
        if (x1 <= x0 || y1 <= y0) return null
        val sw = x1 - x0
        val sh = y1 - y0
        val source = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val c = Canvas(source)
        c.translate(-x0.toFloat(), -y0.toFloat())
        c.scale(density, density)
        c.drawText(text, t.x, by, textPaint)
        val px = IntArray(sw * sh)
        source.getPixels(px, 0, sw, 0, 0, sw, sh)
        val dx0 = floor(x0 * sx).toInt()
        val dy0 = floor(y0 * sy).toInt()
        val dw = ceil((x0 + sw) * sx).toInt() - dx0
        val dh = ceil((y0 + sh) * sy).toInt() - dy0
        val out = IntArray(dw * dh)
        val rgb = t.color and 0xFFFFFF
        fun alpha(x: Int, y: Int): Float = if (x < 0 || y < 0 || x >= sw || y >= sh) 0f else (px[y * sw + x] ushr 24).toFloat()
        for (j in 0 until dh) {
            val v = (dy0 + j + 0.5f) / sy - 0.5f - y0
            val iv = floor(v).toInt()
            val fv = v - iv
            for (i in 0 until dw) {
                val u = (dx0 + i + 0.5f) / sx - 0.5f - x0
                val iu = floor(u).toInt()
                val fu = u - iu
                val a = (alpha(iu, iv) * (1 - fu) + alpha(iu + 1, iv) * fu) * (1 - fv) +
                    (alpha(iu, iv + 1) * (1 - fu) + alpha(iu + 1, iv + 1) * fu) * fv
                val ai = Math.round(a).coerceIn(0, 255)
                out[j * dw + i] = if (ai == 0) 0 else (ai shl 24) or rgb
            }
        }
        return Triple(Bitmap.createBitmap(out, dw, dh, Bitmap.Config.ARGB_8888), dx0, dy0)
    }

    /** The chart [v] as onDraw drew it with [oracle]'s labels: the stroke, then each label on whole device px. */
    private fun expected(v: ChartView, texts: List<ChartScene.Text>): IntArray {
        val bmp = Bitmap.createBitmap(v.width + 2, v.height + 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val w = ECharts.clientSize(v.width / density)
        val h = ECharts.clientSize(v.heightCss)
        canvas.save()
        canvas.clipRect(0f, 0f, floor(w * density + 0.5f + 1e-3f), floor(h * density + 0.5f + 1e-3f))
        val sx = ECharts.canvasStretch(w, density)
        val sy = ECharts.canvasStretch(h, density)
        assertTrue("a stretched canvas: $sx x $sy", sx != 1f || sy != 1f)
        canvas.scale(density * sx, density * sy)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2f; strokeJoin = Paint.Join.BEVEL; strokeCap = Paint.Cap.BUTT; color = 0xFF03A9F4.toInt()
        }
        canvas.drawPath(android.graphics.Path().apply { moveTo(0f, 30f); lineTo(600f, 20f) }, line)
        val filter = Paint(Paint.FILTER_BITMAP_FLAG)
        for (t in texts) {
            val (b, x, y) = oracle(t, sx, sy) ?: continue
            canvas.save()
            canvas.scale(1f / (density * sx), 1f / (density * sy))
            canvas.drawBitmap(b, x.toFloat(), y.toFloat(), filter)
            canvas.restore()
        }
        canvas.restore()
        return pixels(bmp)
    }

    private fun assertSame(what: String, want: IntArray, got: IntArray) {
        val differ = want.indices.count { want[it] != got[it] }
        assertEquals("$what: pixels that differ", 0, differ)
    }

    // Widths and heights whose canvases GeckoView stretches at 1.5x: odd CSS sizes (639 px of 958 device px), and some
    // that land on whole px across but not down.
    private val sizes = listOf(958 to 60f, 701 to 61f, 455 to 133f, 335 to 200f, 1001 to 75f, 960 to 61f)

    @Test
    fun stretchedLabelsDrawByteForByteAsTheyDid() {
        for ((w, h) in sizes) {
            val texts = labels()
            val v = chart(w, h, texts)
            assertSame("$w px x $h CSS px", expected(v, texts), drawn(v))
        }
    }

    @Test
    fun aNewSceneRasterizesOnlyTheLabelsItDoesntShareAndDrawsAsAFreshChart() {
        val (w, h) = 958 to 61f
        val v = chart(w, h, labels())
        drawn(v)
        // Ten labels: one empty, one repeated, so eight rasters.
        assertEquals(8, v.labelsRasterized)
        // New data: one label moves, one is new, the rest stay.
        val next = labels(shift = 3f, extra = listOf(ChartScene.Text("8:30 PM", 400f, 40f, Paint.Align.CENTER, Color.WHITE, false)))
        v.setSizedScene { _, _ -> scene(next) }
        val got = drawn(v)
        assertEquals("the moved 8:00 PM and the new 8:30 PM", 10, v.labelsRasterized)
        assertSame("the next scene", expected(v, next), got)
        assertSame("as a chart drawn fresh", drawn(chart(w, h, next)), got)
        // Drawn again: nothing rasterized.
        drawn(v)
        assertEquals(10, v.labelsRasterized)
    }

    /** Android warns of a bitmap read after its recycling: here the one labels are drawn into, when a larger one comes. */
    @Test
    fun aLargerLabelReadsNothingOfTheBitmapItReplaces() {
        org.robolectric.shadows.ShadowLog.clear()
        val texts = listOf(ChartScene.Text("8", 40f, 20f, Paint.Align.LEFT, Color.WHITE, false), ChartScene.Text("Wednesday, 8:30 PM", 200f, 40f, Paint.Align.LEFT, Color.WHITE, true, size = 20f))
        drawn(chart(958, 61f, texts))
        val warned = org.robolectric.shadows.ShadowLog.getLogs().mapNotNull { it.msg }.filter { "recycle()'d" in it }
        assertEquals(emptyList<String>(), warned)
    }

    @Test
    fun chartsShareLabelsBeforeEitherEntersTheViewport() {
        val v = chart(958, 61f, labels())
        val other = chart(958, 61f, labels())
        settleChartLabels()
        assertEquals(8, v.labelsRasterized)
        assertEquals(0, other.labelsRasterized)
        assertSame("the first draw", expected(other, labels()), frame(other))
        assertEquals(0, other.labelsRasterized)
    }

    private fun <T> whileBusy(block: () -> T): T {
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        GraphWork.labels.execute {
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        return try {
            assertTrue(started.await(10, TimeUnit.SECONDS))
            block()
        } finally {
            release.countDown()
        }
    }

    @Test
    fun firstFrameHasTextAndNeverRasterizesWhileTheWorkerIsBusy() {
        val v = whileBusy {
            val pending = chart(958, 61f, labels())
            val direct = chart(958, 61f, emptyList())
            direct.setSizedScene { _, _ -> scene(labels()).apply { straight = true } }
            assertSame("still draws the text", frame(direct), frame(pending))
            assertEquals(0, pending.labelsRasterized)
            pending
        }
        assertSame("settled", expected(v, labels()), drawn(v))
        assertEquals(8, v.labelsRasterized)
    }

    @Test
    fun droppingTheCacheWhileAJobIsQueuedKeepsItEmptyForTheNextChart() {
        val first = chart(958, 61f, labels())
        ChartLabels.drop()
        val second = chart(958, 61f, labels())
        settleChartLabels()
        assertEquals(8, first.labelsRasterized)
        assertEquals(8, second.labelsRasterized)
        assertSame("a displayed label survives a trim", frame(first), frame(second))
    }

    @Test
    fun anotherDensityDropsThePreviousLabels() {
        val first = chart(958, 61f, labels())
        drawn(first)
        val other = ChartView(activity, 1.25f)
        other.heightCss = 62f
        other.setScene { scene(labels()) }
        other.layout(0, 0, 958, 78)
        drawn(other)
        assertEquals(8, other.labelsRasterized)
        val back = chart(958, 61f, labels())
        assertSame("original density", frame(first), drawn(back))
        assertEquals(8, back.labelsRasterized)
    }

    @Test
    fun changingDataKeepsEveryUnchangedLabelWhileWaiting() {
        val v = chart(958, 61f, labels())
        val before = drawn(v)
        repeat(3) { n ->
            val texts = labels(extra = listOf(ChartScene.Text("$n", 200f, 15f, Paint.Align.LEFT, Color.WHITE, false)))
            val waiting = whileBusy {
                v.setSizedScene { _, _ -> scene(texts) }
                frame(v)
            }
            val unchanged = 32 * (v.width + 2) until before.size
            assertEquals(0, unchanged.count { before[it] != waiting[it] })
            assertSame("refresh $n", expected(v, texts), drawn(v))
            assertEquals(9 + n, v.labelsRasterized)
        }
    }

    @Test
    fun aMovingTimeWindowKeepsItsFinishedTicksUntilTheNewOnesAreReady() {
        fun ticks(shift: Float) = listOf("8:00 PM", "12:00 AM", "4:00 AM").mapIndexed { i, text ->
            ChartScene.Text(text, 96f + i * 210f + shift, 45f, Paint.Align.CENTER, Color.WHITE, false)
        }
        val v = chart(958, 61f, ticks(0f))
        var settled = drawn(v)
        var previous = 0f
        for (shift in listOf(-0.15f, -1.6f, -3.8f, -5.2f)) {
            val next = ticks(shift)
            val waiting = whileBusy {
                v.setSizedScene { _, _ -> scene(next) }
                frame(v)
            }
            val dx = Math.round((shift - previous) * density * ECharts.canvasStretch(639f, density))
            val stride = v.width + 2
            // Below the stroke every pixel must be the finished bitmap moved by whole pixels.
            for (i in 50 * stride until waiting.size) {
                val source = if (i % stride - dx in 0 until stride) settled[i - dx] else 0
                if (source != waiting[i]) assertEquals("moving by $dx at pixel $i", source, waiting[i])
            }
            settled = drawn(v)
            assertSame("settled $shift", expected(v, next), settled)
            for (tick in next) {
                fun center(pixels: IntArray): Double {
                    var mass = 0.0
                    var moment = 0.0
                    val start = Math.round(tick.x * density) - 90
                    for (y in 50 until v.height) for (x in start until start + 180) {
                        val alpha = pixels[y * stride + x] ushr 24
                        mass += alpha
                        moment += x * alpha
                    }
                    assertTrue(mass > 0)
                    return moment / mass
                }
                assertEquals(tick.text, center(settled), center(waiting), 1.0)
            }
            previous = shift
        }
    }

    @Test
    fun aBlockedLabelWorkerDoesNotDelaySampling() = withGraphWork {
        val sampled = CountDownLatch(1)
        whileBusy {
            GraphWork.run(Handler(Looper.getMainLooper()), { sampled.countDown() }) {}
            assertTrue("sampling has its own thread", sampled.await(3, TimeUnit.SECONDS))
        }
    }

    @Test
    fun visibleLabelsPassQueuedOffscreenWorkInOrder() {
        val order = ArrayList<Int>()
        whileBusy {
            GraphWork.render(false) { order.add(1) }
            GraphWork.render(true) { order.add(2) }
            GraphWork.render(true) { order.add(3) }
            GraphWork.render(false) { order.add(4) }
        }
        settleChartLabels()
        assertEquals(listOf(2, 3, 1, 4), order)
    }

    @Test
    fun failedLabelWorkRetriesOnlyOnTheNextLayout() {
        val create = ChartLabels.bitmapOf
        var attempts = 0
        val v = try {
            ChartLabels.bitmapOf = { _, _, _ -> attempts++; throw OutOfMemoryError("test") }
            val failed = chart(958, 61f, labels())
            val direct = chart(958, 61f, emptyList())
            direct.setSizedScene { _, _ -> scene(labels()).apply { straight = true } }
            repeat(3) { assertSame("direct until a layout", frame(direct), drawn(failed)) }
            assertEquals(1, attempts)
            failed
        } finally {
            ChartLabels.bitmapOf = create
        }
        v.forceLayout()
        layOut(v, 958)
        assertSame("the next layout retries", expected(v, labels()), drawn(v))
        assertEquals(8, v.labelsRasterized)
    }

    @Test
    fun eachLetterStaysWithinOnePixelWhenItsBitmapArrives() {
        // Isolate each letter so that the ink of its neighbors cannot hide a shift.
        for ((i, ch) in "8:00PM°C".withIndex()) {
            val x = 12f + i * 86f
            val letter = ChartScene.Text(ch.toString(), x, 45f, Paint.Align.CENTER, Color.WHITE, false)
            val (v, first) = whileBusy {
                val view = chart(958, 61f, listOf(letter))
                view to frame(view)
            }
            fun center(pixels: IntArray, horizontal: Boolean): Double {
                var mass = 0.0
                var moment = 0.0
                for (index in pixels.indices) {
                    val row = index / (v.width + 2)
                    if (row < 50) continue // above the letters is the chart's stroke
                    val ink = (pixels[index] ushr 24).toDouble()
                    moment += ink * if (horizontal) index % (v.width + 2) else row
                    mass += ink
                }
                assertTrue("visible $ch", mass > 0)
                return moment / mass
            }
            val settled = drawn(v)
            for (axis in listOf(true, false)) assertEquals("$ch at $x", center(settled, axis), center(first, axis), 1.0)
        }
    }

    @Test
    fun aFinishedBatchWaitingForTheMainThreadCannotReplaceNewerData() {
        val before = GraphWork.pending.get()
        val v = chart(958, 61f, labels())
        chartWorkerBarrier()
        assertEquals("publishing needs no main callback", before, GraphWork.pending.get())
        assertSame("ready before the redraw post", expected(v, labels()), frame(v))
        val next = labels(shift = 55f)
        v.setSizedScene { _, _ -> scene(next) }
        assertSame("the next scene", expected(v, next), drawn(v))
        assertEquals(1, v.labelsRasterized)
    }

    @Test
    fun anUnstretchedChartDoesNoBitmapWork() {
        val v = chart(960, 60f, labels())
        drawn(v)
        assertEquals(0, v.labelsRasterized)
    }

    @Test
    fun aResizedChartRasterizesItsLabelsForItsNewStretch() {
        val v = chart(958, 61f, labels())
        drawn(v)
        layOut(v, 701)
        assertSame("701 px", expected(v, labels()), drawn(v))
        assertEquals(16, v.labelsRasterized)
    }
}

/** Wait behind the chart work already submitted, leaving the main queue untouched until requested. */
private fun chartWorkerBarrier() {
    val atEnd = CountDownLatch(1)
    GraphWork.labels.execute { atEnd.countDown() }
    assertTrue("label thread reached the barrier", atEnd.await(10, TimeUnit.SECONDS))
}

internal fun settleChartLabels() {
    chartWorkerBarrier()
    shadowOf(Looper.getMainLooper()).idle()
}
