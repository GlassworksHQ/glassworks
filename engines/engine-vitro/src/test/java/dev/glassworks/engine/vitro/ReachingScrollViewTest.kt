/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.ReachingScrollView
import dev.glassworks.engine.vitro.ui.RunsPastSlot
import dev.glassworks.engine.vitro.ui.runsPastSlotChanged
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A dashboard view scrolls to the end of its cards, not of their slots (#4240). The screen is 600 px high here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReachingScrollViewTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private class Card(activity: Activity) : View(activity), RunsPastSlot {
        override var runsPastSlotPx = 0
            set(v) { field = v; runsPastSlotChanged() }
    }

    private val first = Card(activity)
    private val last = Card(activity)
    private val row = FrameLayout(activity).apply { addView(last, FrameLayout.LayoutParams(MATCH_PARENT, 100)) }
    private val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ReachingScrollView(activity).apply { isFillViewport = true }

    private fun view(firstHeight: Int) {
        column.addView(first, LinearLayout.LayoutParams(MATCH_PARENT, firstHeight))
        column.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        scroll.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        activity.setContentView(scroll)
        layOut()
    }

    private fun layOut() = repeat(3) {
        shadowOf(Looper.getMainLooper()).idle()
        scroll.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY))
        scroll.layout(0, 0, 300, 600)
    }

    private fun Card.runs(px: Int): Int {
        runsPastSlotPx = px
        layOut()
        return column.height
    }

    @Test fun theContentEndsWhereItsLastCardDoes() {
        view(firstHeight = 900)
        assertEquals("900 and the last slot's 100", 1000, column.height)
        assertEquals(1250, last.runs(250))
        scroll.fullScroll(View.FOCUS_DOWN)
        scroll.scrollTo(0, 5000)
        assertEquals("it scrolls to the card's end", 1250 - 600, scroll.scrollY)
        assertEquals("the slots stay where they were", listOf(0, 900, 100), listOf(first.top, row.top, last.height))
        assertEquals("less", 1050, last.runs(50))
        assertEquals("not at all", 1000, last.runs(0))
    }

    @Test fun aCardAboveCountsOnlyWhereItReachesPastTheOthers() {
        view(firstHeight = 900)
        assertEquals("over the last card, not past it", 1000, first.runs(80))
        assertEquals("past it", 1100, first.runs(200))
        assertEquals("the lower end of the two", 1300, last.runs(300))
        last.visibility = View.GONE
        layOut()
        assertEquals("a hidden card needs no room", 1100, column.height)
        column.removeView(first)
        layOut()
        assertEquals("nor one that left: the screen's height", 600, column.height)
    }

    @Test fun aViewShorterThanTheScreenScrollsOnlyOnceACardReachesPastIt() {
        view(firstHeight = 100)
        assertEquals("ends on the screen", 600, last.runs(300))
        assertEquals("ends 50 px under it", 650, last.runs(450))
        assertEquals(600, last.runs(0))
    }
}
