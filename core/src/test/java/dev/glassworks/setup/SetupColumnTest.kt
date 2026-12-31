/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.ui.DetailRow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a step has to keep in sight, and what goes for it ([SetupColumn.inSight], [SetupColumn.spare]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h480dp-mdpi")
class SetupColumnTest {
    private val a: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    /** [high] px, and how often it was laid out. */
    private inner class Block(private val high: Int) : View(a) {
        var layouts = 0
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else high)
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { layouts++ }
    }

    private fun under(top: Int, bottom: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = top; bottomMargin = bottom }
    private fun list(vararg v: View) = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 11, 0, 7); v.forEach { addView(it, it.layoutParams ?: under(3, 2)) } }

    private fun lay(column: SetupColumn, high: Int) {
        val w = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        column.measure(w, View.MeasureSpec.makeMeasureSpec(high, View.MeasureSpec.EXACTLY))
        column.layout(0, 0, 400, high)
    }

    @Test fun itKnowsWhereAViewEndsBeforeAnythingIsLaidOut() {
        val first = Block(20)
        val address = Block(30)
        val gone = Block(500).apply { visibility = View.GONE }
        val framed = Block(16)
        val frame = FrameLayout(a).apply { addView(framed, FrameLayout.LayoutParams(-1, -2, Gravity.TOP)); minimumHeight = 60 }
        val row = DetailRow(list(first, gone, address), Block(90), 5, stackBelow = 200, align = Gravity.TOP)
        val stacked = Block(25)
        val below = DetailRow(list(stacked), Block(40), 5, stackBelow = 9999, align = Gravity.TOP, companionFirst = true, wordsLead = true)
        val step = list(Block(33), row, below, frame)
        val column = SetupColumn(a, listOf(Block(44), step.apply { layoutParams = under(18) }), listOf(Block(30)))
        lay(column, 2000)
        val rows = step.parent as ViewGroup
        for (v in listOf(first, address, stacked, step)) {
            val at = Rect(0, 0, v.width, v.height).also { rows.offsetDescendantRectToMyCoords(v, it) }
            assertEquals(at.bottom, column.end(v))
        }
        assertEquals("another kind of group: its own end", column.end(frame), column.end(framed))
        assertEquals(null, column.end(View(a)))
    }

    private class Page(val column: SetupColumn, val strip: View, val address: View, val told: List<Boolean>)

    private fun page(foot: Int, high: Int = 50): Page {
        val strip = Block(high)
        val address = Block(30)
        val told = ArrayList<Boolean>()
        val column = SetupColumn(a, listOf(strip.apply { layoutParams = under(0) }, address, Block(400)), listOf(Block(foot)))
        column.fromTop = true
        column.spare = strip
        column.inSight = address
        column.onSpare = { told += it }
        return Page(column, strip, address, told)
    }

    /** The address ends at 130, and the edge fades the last 40. With a button of 30 and its gap of 10 that takes 210. */
    @Test fun theSpareLineGoesOnlyWhereItHidesTheAddress() {
        for ((high, stays) in listOf(211 to true, 210 to true, 209 to false, 200 to false)) {
            val p = page(30, 100)
            lay(p.column, high)
            assertEquals("$high high", stays, p.strip.height > 0)
        }
    }

    /** The buttons scroll along when they'd leave too little: the address, which ends at 80, has the whole height then. */
    @Test fun buttonsThatScrollAlongLeaveTheirRoom() {
        for ((high, stays) in listOf(130 to true, 120 to true, 119 to false, 100 to false)) {
            val p = page(foot = 60)
            lay(p.column, high)
            assertEquals("$high high", stays, p.strip.height > 0)
        }
    }

    @Test fun nothingIsLaidOutWhileItMeasures() {
        val p = page(30)
        val w = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        p.column.measure(w, View.MeasureSpec.makeMeasureSpec(119, View.MeasureSpec.EXACTLY))
        assertEquals(0, (p.address as Block).layouts)
        assertEquals(listOf(true), p.told)
        assertEquals(0, p.strip.measuredHeight)
    }
}
