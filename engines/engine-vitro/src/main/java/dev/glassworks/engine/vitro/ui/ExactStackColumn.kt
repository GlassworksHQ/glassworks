/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A vertical stack that keeps its cards' exact heights (#2475): HA's vertical stack (`hui-stack-card`'s `#root`, and
 * the column of its title over it) and vertical-stack-in-card's column. A stack of a heading (38.4 px at 1.5x) and two
 * tiles is 228.4 px in GeckoView, where whole px give 228. It reports the 228.4 ([exactHeightPx]), so the section under
 * it starts where GeckoView draws it, and it moves its cards to their exact tops, rounded from its own
 * ([ExactHeight.stack]). A card in it that reports no exact height makes it report none, as on main.
 *
 * Each card gets the fraction of its own exact top ([ExactOrigin.CarrierY]), which a heading or a grid in it rounds
 * from, as a sidebar's sections do (#3009).
 *
 * Measured again at its own height (`EXACTLY`: a titled stack's weighted `#root`), it keeps what it reported. Stretched
 * to any other height (a horizontal stack's row), it reports none.
 */
internal open class ExactStackColumn(context: Context) : LinearLayout(context), ExactHeight {
    /** A card's params: they carry its exact-top fraction ([ExactOrigin.ofY]). */
    class CardParams : LinearLayout.LayoutParams, ExactOrigin.CarrierY {
        override var originFractionY = 0f

        constructor(source: ViewGroup.LayoutParams) : super(source)
        constructor(source: LinearLayout.LayoutParams) : super(source)
    }

    init {
        orientation = VERTICAL
    }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is CardParams
    override fun generateLayoutParams(p: ViewGroup.LayoutParams?): LayoutParams = when (p) {
        is LinearLayout.LayoutParams -> CardParams(p)
        null -> CardParams(generateDefaultLayoutParams())
        else -> CardParams(p)
    }

    final override var exactHeightPx: Float = Float.NaN
        private set

    final override var mainHeightPx: Int = -1
        private set

    /** The width spec and height of the last measure at its own height; -1 before one. */
    private var naturalWidthSpec = 0
    private var naturalHeight = -1

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // A new fraction measures its card again, so its height follows it in this pass.
        if (ExactHeight.giveFractionsY(this, ExactOrigin.ofY(this))) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            if (widthMeasureSpec != naturalWidthSpec || MeasureSpec.getSize(heightMeasureSpec) != naturalHeight) {
                exactHeightPx = Float.NaN
                mainHeightPx = -1
            }
            return
        }
        val whole = measuredHeight
        val extra = ExactHeight.fractions(this)
        exactHeightPx = if (extra.isNaN()) Float.NaN else (whole + extra).toFloat()
        val grow = ExactHeight.grownBy(this, ExactOrigin.ofY(this))
        if (grow != 0) setMeasuredDimension(measuredWidth, whole + grow)
        val main = whole - ExactHeight.pastMain(this)
        mainHeightPx = if (main != measuredHeight) main else -1
        naturalWidthSpec = widthMeasureSpec
        naturalHeight = measuredHeight
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        ExactHeight.stack(this, ExactOrigin.ofY(this))
    }
}

/**
 * A card header's [text] (one line or more) in a block that reports its exact height (#2475): [padCss] CSS px of
 * padding over and under it, and [linePx] device px a line, as GeckoView stacks them. The stacks' `h1.card-header` has
 * a 28.8 CSS px line (24 px at 1.2), 43.2 device px at 1.5x, where the view's line is 43.
 */
internal class ExactTextBlock(
    context: Context,
    val text: TextView,
    private val padCss: Float,
    private val linePx: Float,
) : FrameLayout(context), ExactHeight {
    init {
        clipChildren = false
        clipToPadding = false
        addView(text, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    override val exactHeightPx: Float
        get() {
            val lines = text.lineCount
            if (text.visibility == View.GONE || lines <= 0) return Float.NaN
            return padCss * resources.displayMetrics.density + lines * linePx
        }
}
