/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.ui.BadgeScroll
import dev.glassworks.engine.vitro.ui.BadgeWrapRow
import dev.glassworks.engine.vitro.ui.UnroundedWidth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The ends of a scrolling row of badges fade where it goes on (#4438). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class BadgeScrollTest {
    /** How opaque the row is at each px: 100 px wide, holding a red box [content] wide, scrolled to [at]. */
    private fun alphas(content: Int, at: Int): List<Int> {
        val scroll = BadgeScroll(RuntimeEnvironment.getApplication())
        scroll.addView(View(scroll.context).apply { setBackgroundColor(Color.RED); minimumWidth = content }, content, 10)
        scroll.measure(MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(10, MeasureSpec.EXACTLY))
        scroll.layout(0, 0, 100, 10)
        scroll.scrollTo(at, 0)
        val bmp = Bitmap.createBitmap(100, 10, Bitmap.Config.ARGB_8888)
        // As its parent draws it.
        Canvas(bmp).run { translate(-at.toFloat(), 0f); scroll.draw(this) }
        return (0 until 100).map { Color.alpha(bmp.getPixel(it, 5)) }
    }

    private class Badge(context: Context, override val widthRest: Float) : View(context), UnroundedWidth {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(20, 10)
    }

    @Test fun aLongRowAddsUpItsBadgesUnroundedWidths() {
        val row = BadgeWrapRow(RuntimeEnvironment.getApplication(), 5, Gravity.START)
        repeat(9) { row.addView(Badge(row.context, 0.4f)) }
        row.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        assertEquals("9 of 20.4 and 8 gaps of 5: 223.6", 224, row.measuredWidth)
        row.layout(0, 0, 224, 10)
        assertEquals(listOf(0, 25, 51, 76, 102, 127, 152, 178, 203), (0 until 9).map { row.getChildAt(it).left })
    }

    @Test fun aRowThatFitsHasNoFade() {
        assertTrue(alphas(100, 0).all { it == 255 })
        assertTrue("1 px more is none either", alphas(101, 0).all { it == 255 })
    }

    @Test fun eachEndFadesWhereTheRowGoesOn() {
        val start = alphas(300, 0)
        assertEquals("the start is whole", 255, start[0])
        assertEquals(255, start[83])
        assertEquals("half of 16 px in", 128f, start[91].toFloat(), 12f)
        assertTrue("almost nothing at the edge: ${start[99]}", start[99] < 16)
        val middle = alphas(300, 100)
        assertTrue(middle[0] < 16 && middle[99] < 16 && middle[50] == 255)
        val end = alphas(300, 200)
        assertTrue(end[0] < 16)
        assertEquals("the end is whole", 255, end[99])
    }
}
