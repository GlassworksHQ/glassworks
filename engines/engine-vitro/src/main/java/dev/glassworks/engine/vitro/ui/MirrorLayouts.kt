/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout

// Android layouts for HA's flex rows and positioned boxes that follow the page's direction (#3065). HA sets
// `direction: rtl` on the page in a right-to-left language, so a flex row starts on the right and an
// `inset-inline-end` box sits on the left. Android would mirror these itself only in an app that declares
// `supportsRtl`, and none of ours do ([pageRtl]), so they mirror their children by hand after laying them out.

/**
 * A [LinearLayout] whose horizontal row runs from the right in a right-to-left page ([mirrorChildren]): HA's
 * `display: flex` rows (a tile's `.content`, a heading's items, its badges). A vertical one lays out as it always did.
 * Paddings and margins mirror with the children, as CSS's logical ones (`padding-inline-start`, `gap`) do.
 */
internal open class MirrorLinearLayout(context: Context) : LinearLayout(context) {
    protected open val mirrors: Boolean get() = orientation == HORIZONTAL

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (mirrors) mirrorChildren(this)
    }
}

/**
 * A [FrameLayout] whose children placed from one side move to the other in a right-to-left page ([mirrorChildren]):
 * a tile's badge at the icon's inline end (`inset-inline-end: 3px`), a feature slot's inline-start padding. A child
 * centered across ([Gravity.CENTER_HORIZONTAL]) stays where it is, as CSS centers it either way.
 */
internal open class MirrorFrameLayout(context: Context) : FrameLayout(context) {
    // A mirrored child moves into the padding on the other side, which a clip to the padding box would cut. Each child
    // is still clipped to its own bounds.
    init { clipToPadding = false }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!rtlByHand(this)) return
        val w = r - l
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val g = (c.layoutParams as? LayoutParams)?.gravity ?: Gravity.NO_GRAVITY
            if (g != Gravity.NO_GRAVITY && g and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.CENTER_HORIZONTAL) continue
            val left = w - c.right
            if (left != c.left) c.offsetLeftAndRight(left - c.left)
        }
    }
}
