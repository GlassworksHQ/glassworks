/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

/**
 * Give the words the remaining width, or their own line when the companion would crowd them. With [wordsLead] they're on
 * top then, whichever side the companion has beside them: what's under it may be past the end of a small screen.
 */
class DetailRow(
    private val words: View,
    private val companionView: View,
    private val gap: Int,
    private val stackBelow: Int,
    private val companionFirst: Boolean = false,
    private val align: Int = Gravity.CENTER_VERTICAL,
    private val wordsLead: Boolean = false,
    /** Turned from beside to stacked, or back: the words may say things in another order then. */
    private val onStack: (Boolean) -> Unit = {},
) : LinearLayout(words.context) {
    init {
        if (companionFirst) addView(companionView)
        addView(words)
        if (!companionFirst) addView(companionView)
        arrange(false)
    }

    private fun arrange(stack: Boolean) {
        orientation = if (stack) VERTICAL else HORIZONTAL
        gravity = if (stack) Gravity.CENTER_HORIZONTAL else align
        words.layoutParams = if (stack) LayoutParams(-1, -2) else LayoutParams(0, -2, 1f).apply { gravity = align }
        if (companionFirst && wordsLead && (getChildAt(0) === words) != stack) {
            // Only its place changes. Removed and added, it would lose the focus.
            detachViewFromParent(words)
            attachViewToParent(words, if (stack) 0 else -1, words.layoutParams)
        }
        val lp = companionView.layoutParams as LayoutParams
        // Drop any resolved side margins from the previous orientation before centering.
        lp.setMargins(0, 0, 0, 0)
        val first = getChildAt(0) === companionView
        lp.marginStart = if (!stack && !first) gap else 0
        lp.marginEnd = if (!stack && first) gap else 0
        lp.topMargin = if (stack && !first) gap else 0
        lp.bottomMargin = if (stack && first) gap else 0
        // Set again so the view resolves the start/end margins: turned while measuring, they'd stay unresolved and leave no gap.
        companionView.layoutParams = lp
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val stack = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight < stackBelow
        if (stack != (orientation == VERTICAL)) { arrange(stack); onStack(stack) }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
