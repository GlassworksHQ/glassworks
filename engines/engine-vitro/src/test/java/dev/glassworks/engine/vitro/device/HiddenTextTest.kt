/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What Vitro's reader calls covered: a whole text under one opaque shape drawn above it, and nothing else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34], application = android.app.Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HiddenTextTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun pill(color: Int, radius: Float = 24f) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

    /** "12" at (100, 100), and [shape] over a box of [w] by 48 at ([x], 90), under the text with [below]. */
    private fun covered(shape: Drawable, x: Int = 60, w: Int = 120, below: Boolean = false, over: View.() -> Unit = {}): Boolean {
        val root = FrameLayout(activity)
        val text = TextView(activity).apply { text = "12"; textSize = 12f }
        val top = View(activity).apply { background = shape; over() }
        fun add(v: View, left: Int, y: Int, width: Int, height: Int) = root.addView(v, FrameLayout.LayoutParams(width, height).apply { leftMargin = left; topMargin = y })
        if (below) add(top, x, 90, w, 48)
        add(text, 100, 100, 30, 20)
        if (!below) add(top, x, 90, w, 48)
        activity.setContentView(root)
        root.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 400, 300)
        val texts = JSONArray()
        VitroDump.appendTextsAndDescribed(root, 0, 1f, texts, JSONArray())
        assertEquals("the text itself stays", "12", texts.getJSONObject(0).getString("visible"))
        return texts.getJSONObject(0).optBoolean("covered")
    }

    @Test fun aTextWhollyUnderAnOpaqueShapeIsCovered() {
        assertEquals(true, covered(pill(Color.BLUE)))
        assertEquals(true, covered(ColorDrawable(Color.BLUE)))
    }

    @Test fun oneThatShowsAtAllIsNot() {
        assertEquals("half", false, covered(pill(Color.BLUE), x = 108))
        assertEquals("a pixel", false, covered(ColorDrawable(Color.BLUE), x = 101))
        assertEquals("in the round corner", false, covered(pill(Color.BLUE), x = 98))
        assertEquals("drawn over the shape", false, covered(pill(Color.BLUE), below = true))
    }

    @Test fun oneUnderAnythingSeeThroughIsNot() {
        assertEquals("a half-clear color", false, covered(pill(0x800000FF.toInt())))
        assertEquals("a faded view", false, covered(pill(Color.BLUE)) { alpha = 0.5f })
        assertEquals("a faded drawable", false, covered(pill(Color.BLUE).apply { alpha = 128 }))
        assertEquals("a gradient", false, covered(GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.BLUE, Color.TRANSPARENT))))
        assertEquals("an outline", false, covered(GradientDrawable().apply { setStroke(2, Color.BLUE) }))
        assertEquals("hidden", false, covered(pill(Color.BLUE)) { visibility = View.INVISIBLE })
    }
}
