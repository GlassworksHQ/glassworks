/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView

/**
 * What [PocketLoading] says, over all of its window, and with [whole] (its height, all of it, at a width) more than the
 * window has it scrolls: a question is never half off the screen beside a button that answers it. [PocketLoading] gives
 * [all] their places.
 */
@SuppressLint("ViewConstructor")
internal class LoadingWords(context: Context, private val all: List<View>, private val whole: (width: Int) -> Int) : ScrollView(context) {
    private val side = (2 * PocketLoading.SIDE_DP * resources.displayMetrics.density).toInt()

    private val page = object : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val room = MeasureSpec.makeMeasureSpec((width - side).coerceAtLeast(0), MeasureSpec.AT_MOST)
            for (v in all) {
                v.forceLayout() // back at an earlier width Android knows its size by heart, and its lines would still be the last width's
                v.measure(room, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            }
            setMeasuredDimension(width, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else whole(width))
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) = Unit
    }

    /** [whole] may be another now, with the same words. */
    fun measureAgain() = page.requestLayout()

    init {
        isFillViewport = true
        isFocusable = false // its buttons are the stops for a keyboard
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        // As wide as their words: with a fixed width Android doesn't lay new words out again, and they end up off the middle.
        for (v in all) page.addView(v, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
}
