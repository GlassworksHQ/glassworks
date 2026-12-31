/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Rect
import android.view.FocusFinder
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The view in a built dashboard view that takes the safe area's bottom inset ([SafeAreaHost], #2957): its scroller, or a
 * panel's island frame. Each view a builder makes has exactly one, on the view itself or one of its direct children.
 */
internal interface BottomInsetTarget {
    fun applyBottomInset(px: Int)

    /** What the app draws over the bottom edge now ([BottomCover]), in the window's px, or null. */
    fun applyBottomCover(area: Rect?) {}
}

/**
 * A dashboard view's scroller with HA's bottom inset inside its scroll (`--view-container-inset-bottom` on
 * hui-view-container, #2957): padded by it and not clipped to that padding, so the last card ends above the bar and the
 * cards still scroll under it. Added to the scroller's own bottom padding, which stays.
 */
internal open class InsetScrollView(context: Context) : RoomyScrollView(context), BottomInsetTarget {
    private var inset = 0
    override val insetPx: Int get() = inset
    private var lastMeasuredHeight = -1
    private var suppressFooterScroll = false

    override fun applyBottomInset(px: Int) {
        if (px == inset) return
        setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom - inset + px)
        inset = px
        clipToPadding = px == 0 && endRoom.px == 0
        if (childCount > 0) (getChildAt(0) as? BottomInsetTarget)?.applyBottomInset(px)
    }

    override fun applyBottomCover(area: Rect?) {
        endRoom.cover(area)
        if (childCount > 0) (getChildAt(0) as? BottomInsetTarget)?.applyBottomCover(area)
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        if (inset != 0) (child as? BottomInsetTarget)?.applyBottomInset(inset)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED && h != lastMeasuredHeight) {
            lastMeasuredHeight = h
            // ScrollView passes UNSPECIFIED height to its child, so a viewport-height-only resize (keyboard,
            // split-screen) would hit View's measure cache and leave the footer's 25dvh cap stale unless forced.
            val sections = (if (childCount > 0) getChildAt(0) else null) as? SectionsViewLayout
            if (sections != null && (sections.footer != null || sections.inlineTabs != null)) {
                sections.forceLayout()
                sections.footer?.forceLayout()
                sections.inlineTabs?.forceLayout()
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun isInStickyChrome(v: View?): Boolean {
        var cur: View? = v
        while (cur != null && cur !== this) {
            if (cur is ViewFooterLayout || cur is SidebarTabsView) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun activeFooter(): Pair<SectionsViewLayout, ViewFooterLayout>? {
        val sections = (if (childCount > 0) getChildAt(0) else null) as? SectionsViewLayout ?: return null
        val footer = sections.footer?.takeIf { it.visibility == View.VISIBLE && it.shown() && it.height > 0 } ?: return null
        return sections to footer
    }

    override fun requestChildFocus(child: View?, focused: View?) {
        if (isInStickyChrome(focused)) {
            suppressFooterScroll = true
            try {
                super.requestChildFocus(child, focused)
            } finally {
                suppressFooterScroll = false
            }
            return
        }
        super.requestChildFocus(child, focused)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (isInStickyChrome(findFocus())) {
            suppressFooterScroll = true
            try {
                super.onSizeChanged(w, h, oldw, oldh)
            } finally {
                suppressFooterScroll = false
            }
            return
        }
        super.onSizeChanged(w, h, oldw, oldh)
    }

    override fun requestChildRectangleOnScreen(child: View, rectangle: Rect, immediate: Boolean): Boolean {
        val footer = activeFooter()?.second
        if (footer != null && rectangle.top >= footer.top) return false
        return super.requestChildRectangleOnScreen(child, rectangle, immediate)
    }

    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int {
        if (suppressFooterScroll) return 0
        val footer = activeFooter()?.second
        if (footer != null && rect.top >= footer.top) return 0
        return super.computeScrollDeltaToGetChildRectOnScreen(rect)
    }

    override fun arrowScroll(direction: Int): Boolean {
        val pair = if (direction == View.FOCUS_DOWN || direction == View.FOCUS_UP) activeFooter() else null
        if (pair != null) {
            val (sections, footer) = pair
            val current = findFocus()
            val visualFooterTop = (footer.top + footer.translationY).roundToInt()
            if (current != null && isInStickyChrome(current)) {
                val inside = FocusFinder.getInstance().findNextFocus(footer, current, direction)
                if (inside != null && inside !== current) {
                    return inside.requestFocus(direction)
                }
                val contentFocusables = ArrayList<View>()
                collectContentFocusables(sections, contentFocusables)
                val curRect = rectInScroll(current)
                if (direction == View.FOCUS_UP) {
                    val above = contentFocusables
                        .map { it to rectInScroll(it) }
                        .filter { (_, r) -> r.bottom <= visualFooterTop && r.bottom > scrollY }
                        .maxWithOrNull(compareBy<Pair<View, Rect>> { it.second.bottom }.thenByDescending { abs(it.second.centerX() - curRect.centerX()) })
                    if (above != null) return above.first.requestFocus(direction)
                } else {
                    val maxScroll = (sections.height + endRoom.px - height).coerceAtLeast(0)
                    if (scrollY < maxScroll) {
                        val below = contentFocusables
                            .map { it to rectInScroll(it) }
                            .filter { (_, r) -> r.bottom > visualFooterTop }
                            .minWithOrNull(compareBy<Pair<View, Rect>> { it.second.top }.thenBy { abs(it.second.centerX() - curRect.centerX()) })
                        val step = below?.let { (it.second.bottom - visualFooterTop + sections.rowGapPx).coerceAtLeast(height / 3) } ?: (height / 2)
                        val targetY = (scrollY + step).coerceAtMost(maxScroll)
                        scrollTo(scrollX, targetY)
                        if (below != null) return below.first.requestFocus(direction)
                        return true
                    }
                    return false
                }
            } else if (direction == View.FOCUS_DOWN) {
                val footerFocusables = ArrayList<View>()
                collectFocusables(footer, footerFocusables)
                val firstFooter = footerFocusables.firstOrNull()
                if (firstFooter != null) {
                    val next = FocusFinder.getInstance().findNextFocus(this, current, View.FOCUS_DOWN)
                    val staysAboveFooter = next != null && !isInStickyChrome(next) && rectInScroll(next).bottom <= visualFooterTop
                    if (!staysAboveFooter) {
                        return firstFooter.requestFocus(View.FOCUS_DOWN)
                    }
                }
            }
        }
        return super.arrowScroll(direction)
    }

    private fun rectInScroll(v: View): Rect = Rect(0, 0, v.width, v.height).also { offsetDescendantRectToMyCoords(v, it) }

    private fun collectContentFocusables(v: View, out: MutableList<View>) {
        if (v.visibility != View.VISIBLE || v is ViewFooterLayout || v is SidebarTabsView) return
        if (v.isFocusable && v.isShown && v.width > 0 && v.height > 0) out += v
        if (v is ViewGroup && v.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
            for (i in 0 until v.childCount) collectContentFocusables(v.getChildAt(i), out)
        }
    }

    private fun collectFocusables(v: View, out: MutableList<View>) {
        if (v.visibility != View.VISIBLE) return
        if (v.isFocusable && v.isShown && v.width > 0 && v.height > 0) out += v
        if (v is ViewGroup && v.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
            for (i in 0 until v.childCount) collectFocusables(v.getChildAt(i), out)
        }
    }
}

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
internal class SafeAreaHost(
    context: Context,
    private val reservedLeft: () -> Int,
    private val reservedRight: () -> Int = { 0 },
) : FrameLayout(context) {
    var safe = SafeArea.NONE
        private set

    /** What the app draws over the bottom edge ([BottomCover]), handed on to each view as the bottom inset is. */
    var cover: Rect? = null
        set(value) {
            field = value
            for (i in 0 until childCount) target(getChildAt(i))?.applyBottomCover(value)
        }

    /** The window's insets as they last came. */
    private var latest: WindowInsets? = null

    /** Views that were hidden as [latest] came. */
    private val missed = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    /**
     * Only for the view on screen: Android would go through every card of the hidden ones too (#4867). One that's hidden now gets
     * them as it's measured to be shown ([onMeasure]), also if they're the same as before: something in it may have asked for them.
     * Its bottom inset it has right away, as it may be laid out before that ([IdleViewPreparer]). A view added later gets the
     * insets that come after it, as in any layout, and reads the ones there are from [safe].
     */
    override fun dispatchApplyWindowInsets(insets: WindowInsets): WindowInsets {
        latest = insets
        val area = SafeArea.of(insets, this)
        if (area != safe) {
            safe = area
            for (i in 0 until childCount) target(getChildAt(i))?.applyBottomInset(safe.bottom)
            requestLayout()
        }
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != GONE) give(child, insets) else missed += child
        }
        return insets
    }

    private fun give(child: View, insets: WindowInsets) {
        missed -= child
        child.dispatchApplyWindowInsets(insets)
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        // A view built (or a cached one shown again) after the insets came, or since they changed.
        target(child)?.run {
            applyBottomInset(safe.bottom)
            if (cover != null) applyBottomCover(cover)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val left = if (reservedLeft() == 0) safe.left else 0
        val right = if (reservedRight() == 0) safe.right else 0
        if (left != paddingLeft || right != paddingRight) setPadding(left, paddingTop, right, paddingBottom)
        val insets = latest
        if (insets != null && missed.isNotEmpty()) {
            for (i in 0 until childCount) getChildAt(i).let { if (it.visibility != GONE && it in missed) give(it, insets) }
        }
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
