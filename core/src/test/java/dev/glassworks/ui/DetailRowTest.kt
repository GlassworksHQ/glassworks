/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DetailRowTest {
    /** The radio's QR code touched the words beside it: the gap was lost when the row turned from stacked to side by side. */
    @Test fun theGapStaysWhenTheRowTurns() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val words = View(a)
        val code = View(a).apply { layoutParams = LinearLayout.LayoutParams(100, 100) }
        val row = DetailRow(words, code, gap = 20, stackBelow = 400, companionFirst = true)
        a.setContentView(FrameLayout(a).apply { addView(row) })
        for (w in listOf(600, 300, 600)) {
            row.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            row.layout(0, 0, w, 200)
            if (w == 600) assertEquals(20, words.left - code.right) else assertEquals(20, words.top - code.bottom)
        }
    }

    /** On a small screen what's under the code can be out of sight, so words to type off go over it, and keep the focus. */
    @Test fun wordsThatLeadGoOverTheCode() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val words = View(a).apply { isFocusableInTouchMode = true; minimumHeight = 40 }
        val code = View(a).apply { layoutParams = LinearLayout.LayoutParams(100, 100) }
        val turns = ArrayList<Boolean>()
        val row = DetailRow(words, code, gap = 20, stackBelow = 400, companionFirst = true, wordsLead = true) { turns += it }
        a.setContentView(FrameLayout(a).apply { addView(row) })
        words.requestFocus()
        for (w in listOf(600, 300, 300, 600)) {
            row.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            row.layout(0, 0, w, 200)
            if (w == 600) assertEquals(20, words.left - code.right) else assertEquals(20, code.top - words.bottom)
            assertTrue("focus at $w", words.isFocused)
        }
        assertEquals(listOf(true, false), turns.takeLast(2))
        assertEquals("told once for each turn", 1, turns.count { it })
    }

    /** The words are written anew while the row is measured. That's done in one go, on Android 6 too: no more layouts, no old text. */
    @Test @Config(sdk = [23, 27, 34]) fun wordsWrittenAsItTurnsComeToRest() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val words = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val code = View(a).apply { layoutParams = LinearLayout.LayoutParams(100, 100) }
        fun write(stacked: Boolean) {
            words.removeAllViews()
            for (s in if (stacked) listOf("address", "title") else listOf("title", "line", "address")) words.addView(TextView(a).apply { text = s })
        }
        val row = DetailRow(words, code, gap = 20, stackBelow = 340, companionFirst = true, wordsLead = true, onStack = ::write)
        var passes = 0
        val host = object : FrameLayout(a) {
            override fun onMeasure(w: Int, h: Int) { passes++; super.onMeasure(w, h) }
        }
        write(false)
        host.addView(row, FrameLayout.LayoutParams(340, -2))
        a.setContentView(host)
        ShadowLooper.idleMainLooper()
        for (w in listOf(339, 340, 339, 341, 340)) {
            passes = 0
            row.layoutParams = row.layoutParams.apply { width = w }
            ShadowLooper.idleMainLooper()
            assertTrue("$w: $passes passes", passes in 1..2)
            passes = 0
            ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("$w: still measuring", 0, passes)
            val lines = (0 until words.childCount).map { words.getChildAt(it) as TextView }
            assertEquals("$w", if (w < 340) listOf("address", "title") else listOf("title", "line", "address"), lines.map { it.layout.text.toString() })
            for (v in lines + words + code + row) assertTrue("$w: $v asks for a layout", !v.isLayoutRequested && v.height > 0)
        }
    }
}
