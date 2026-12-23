/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ScrollView

/**
 * The view in a built dashboard view that takes the safe area's bottom inset ([SafeAreaHost], #2957): its scroller, or a
 * panel's island frame. Each view a builder makes has exactly one, on the view itself or one of its direct children.
 */
internal interface BottomInsetTarget {
    fun applyBottomInset(px: Int)
}

/**
 * A dashboard view's scroller with HA's bottom inset inside its scroll (`--view-container-inset-bottom` on
 * hui-view-container, #2957): padded by it and not clipped to that padding, so the last card ends above the bar and the
 * cards still scroll under it. Added to the scroller's own bottom padding, which stays.
 */
internal open class InsetScrollView(context: Context) : ScrollView(context), BottomInsetTarget {
    private var inset = 0

    override fun applyBottomInset(px: Int) {
        if (px == inset) return
        setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom - inset + px)
        inset = px
        clipToPadding = px == 0
        if (childCount > 0) (getChildAt(0) as? BottomInsetTarget)?.applyBottomInset(px)
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        if (inset != 0) (child as? BottomInsetTarget)?.applyBottomInset(inset)
    }
}

/** Vertical scroller for a native panel view's single card so tall content scrolls instead of clipping at the viewport. */
internal class PanelScrollView(context: Context) : InsetScrollView(context)

/**
 * A panel view's island card (a WebView that scrolls itself): hui-panel-view's card fills the view container less its
 * bottom inset (#2957), and nothing native scrolls under the bar, so the inset is the frame's bottom padding.
 */
internal class IslandPanelFrame(context: Context) : FrameLayout(context), BottomInsetTarget {
    private var inset = 0

    override fun applyBottomInset(px: Int) {
        if (px == inset) return
        setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom - inset + px)
        inset = px
    }
}

/**
 * The dashboard's view container (#2957): hui-root's `hui-view-container`, which keeps HA's safe area as
 * home-assistant-main passes it on. Its right inset, and its left one where the sidebar reserves nothing ([reservedLeft]
 * is 0: the modal drawer, or no sidebar), are this host's padding (`--view-container-inset-right`,
 * `--safe-area-content-inset-left`); its bottom inset goes inside each view's scroll ([BottomInsetTarget]). With no safe
 * area, nothing changes. The insets are read here and passed on, never consumed.
 */
internal class SafeAreaHost(context: Context, private val reservedLeft: () -> Int) : FrameLayout(context) {
    var safe = SafeArea.NONE
        private set

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val area = SafeArea.of(insets, this)
        if (area != safe) {
            safe = area
            for (i in 0 until childCount) target(getChildAt(i))?.applyBottomInset(safe.bottom)
            requestLayout()
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        // A view built (or a cached one shown again) after the insets came, or since they changed.
        target(child)?.applyBottomInset(safe.bottom)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val left = if (reservedLeft() == 0) safe.left else 0
        if (left != paddingLeft || safe.right != paddingRight) setPadding(left, paddingTop, safe.right, paddingBottom)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    internal companion object {
        /** The [BottomInsetTarget]s of a built view: the view itself, else its direct children (a panel subview's frame). */
        fun targets(view: View): List<BottomInsetTarget> {
            if (view is BottomInsetTarget) return listOf(view)
            val group = view as? ViewGroup ?: return emptyList()
            return (0 until group.childCount).mapNotNull { group.getChildAt(it) as? BottomInsetTarget }
        }

        fun target(view: View): BottomInsetTarget? = targets(view).singleOrNull()
    }
}
