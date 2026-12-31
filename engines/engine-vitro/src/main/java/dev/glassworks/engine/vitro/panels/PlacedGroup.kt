/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.mirrorChildren
import kotlin.math.roundToInt

/**
 * A box whose children stand at exact CSS places, each edge on the device px GeckoView snaps it to. [mirrors]: it runs in the
 * page's direction. HA's media browser itself is `direction: ltr`, in any language.
 */
internal abstract class PlacedGroup(protected val ctx: VitroCardContext, private val mirrors: Boolean) : ViewGroup(ctx.context) {
    private class Place(var left: Int = 0, var top: Int = 0) : LayoutParams(0, 0)

    /** Places the children in [width] CSS px, and answers the height, CSS px. */
    protected abstract fun arrange(width: Float): Float

    protected fun at(css: Float) = (css * ctx.dp).roundToInt()

    protected fun <T : View> put(view: T): T = view.also { addView(it, Place()) }

    /** [view]'s box from here on. A left-aligned text keeps its whole box, so a wide word is cut where HA cuts it. */
    protected fun place(view: View, left: Float, top: Float, width: Float, height: Float) {
        val lp = view.layoutParams as Place
        lp.left = at(left)
        lp.top = at(top)
        view.measure(exactly(at(left + width) - lp.left), exactly(at(top + height) - lp.top))
    }

    private fun exactly(px: Int) = MeasureSpec.makeMeasureSpec(px.coerceAtLeast(0), MeasureSpec.EXACTLY)

    /** How wide [view] is by itself, CSS px. */
    protected fun wide(view: View): Float {
        view.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        return view.measuredWidth / ctx.dp
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = at(arrange(width / ctx.dp))
        setMeasuredDimension(width, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val lp = child.layoutParams as Place
            child.layout(lp.left, lp.top, lp.left + child.measuredWidth, lp.top + child.measuredHeight)
        }
        if (mirrors) mirrorChildren(this)
    }
}

/** [text] on GeckoView's line of [line] times [size] CSS px, on the left side or, in a right-to-left row, the right. */
internal fun TextView.setLine(ctx: VitroCardContext, text: String, size: Float, line: Float, right: Boolean = false) {
    this.text = text
    lineBox(ctx, this, size, line, gecko = true)
    gravity = (if (right) Gravity.RIGHT else Gravity.LEFT) or Gravity.CENTER_VERTICAL
}
