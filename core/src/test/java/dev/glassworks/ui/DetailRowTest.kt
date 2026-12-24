/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
}
