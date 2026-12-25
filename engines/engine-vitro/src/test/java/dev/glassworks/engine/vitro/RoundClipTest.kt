/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import dev.glassworks.engine.vitro.cards.CssCorners
import dev.glassworks.engine.vitro.cards.RoundClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What keeps a slider's or a bar's drawing in its round corners: the view's outline on a panel, a path on a software canvas. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "w800dp-h600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoundClipTest {
    private lateinit var activity: Activity

    @Before fun setUp() { activity = Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** Fills itself with red, clipped as [how] says. */
    private inner class Filled(var how: (RoundClip, Canvas) -> Unit) : View(activity) {
        private val round = RoundClip(this)
        init { layout(0, 0, 100, 40) }
        override fun onDraw(canvas: Canvas) {
            canvas.save()
            how(round, canvas)
            canvas.drawColor(Color.RED)
            canvas.restore()
        }
    }

    /** A canvas that says it's a panel's, and counts what a slow graphics chip pays for. */
    private class PanelCanvas(bitmap: Bitmap) : Canvas(bitmap) {
        var paths = 0
        override fun isHardwareAccelerated() = true
        override fun clipPath(path: Path): Boolean { paths++; return super.clipPath(path) }
    }

    private fun bitmap() = Bitmap.createBitmap(100, 40, Bitmap.Config.ARGB_8888)
    private fun View.outline(): Pair<Rect, Float> = Outline().also { outlineProvider.getOutline(this, it) }.let { o -> Rect().also(o::getRect) to o.radius }

    /** Which of the four corners is cut, from the top left clockwise. */
    private fun cut(v: View): List<Boolean> = bitmap().also { v.draw(Canvas(it)) }.let { b ->
        listOf(0 to 0, 99 to 0, 99 to 39, 0 to 39).map { (x, y) -> b.getPixel(x, y) != Color.RED }
    }

    @Test fun aPanelClipsByTheOutline() {
        val v = Filled { r, c -> r.clip(c, CssCorners.of(12f), 1f) }
        val canvas = PanelCanvas(bitmap())
        v.draw(canvas)
        assertEquals(0, canvas.paths)
        assertTrue(v.clipToOutline)
        assertEquals(Rect(0, 0, 100, 40) to 12f, v.outline())
    }

    @Test fun aRadiusLargerThanTheViewIsAsLargeAsFits() {
        val v = Filled { r, c -> r.clip(c, 9999f) }
        v.draw(PanelCanvas(bitmap()))
        assertEquals(20f, v.outline().second)
    }

    /** The outline goes on above the view, so the corners at the top are square. */
    @Test fun aGraphIsRoundAtTheBottomAlone() {
        val v = Filled { r, c -> r.clipBottom(c, 8f) }
        val canvas = PanelCanvas(bitmap())
        v.draw(canvas)
        assertEquals(0, canvas.paths)
        assertEquals(Rect(0, -8, 100, 40) to 8f, v.outline())
        assertEquals(listOf(false, false, true, true), cut(v))
    }

    /** And the view isn't clipped to an outline with nothing in it, which Android draws nothing of. */
    @Test fun cornersThatDifferTakeAPath() {
        val v = Filled { r, c -> r.clip(c, CssCorners.of(12f), 1f) }
        v.draw(PanelCanvas(bitmap()))
        v.how = { r, c -> r.clip(c, CssCorners.parse("20px 0", 16f)!!, 1f) }
        val canvas = PanelCanvas(bitmap())
        v.draw(canvas)
        assertEquals(1, canvas.paths)
        assertFalse(v.clipToOutline)
        assertEquals(listOf(true, false, true, false), cut(v))
    }

    @Test fun aSoftwareCanvasTakesAPath() {
        assertEquals(listOf(true, true, true, true), cut(Filled { r, c -> r.clip(c, CssCorners.of(12f), 1f) }))
    }

    /** A path cuts in steps on some Androids: the fill under it is a round shape of its own. */
    @Test fun aFillIsRoundByItselfWhereAPathClips() {
        val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.RED }
        fun drawn(corners: CssCorners): List<String> = ArrayList<String>().also { did ->
            val v = object : View(activity) {
                private val round = RoundClip(this)
                init { layout(0, 0, 100, 40) }
                override fun onDraw(canvas: Canvas) = round.fill(canvas, corners, 1f, red)
            }
            v.draw(object : Canvas(bitmap()) {
                override fun isHardwareAccelerated() = true
                override fun drawPath(path: Path, paint: Paint) { did += "shape" }
                override fun drawRect(rect: RectF, paint: Paint) { did += "rect" }
                override fun clipPath(path: Path): Boolean { did += "path"; return true }
            })
        }
        assertEquals(listOf("shape", "path"), drawn(CssCorners.parse("20px 0", 16f)!!))
        assertEquals(listOf("rect"), drawn(CssCorners.of(12f)))
    }

    @Test fun offEndsTheClip() {
        val v = Filled { r, c -> r.clip(c, 8f) }
        v.draw(PanelCanvas(bitmap()))
        v.how = { r, _ -> r.off() }
        v.draw(PanelCanvas(bitmap()))
        assertFalse(v.clipToOutline)
        assertEquals(listOf(false, false, false, false), cut(v))
    }
}
