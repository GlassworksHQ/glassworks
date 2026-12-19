/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.text.TextDirectionHeuristics
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaLocale

/**
 * Whether HA's page reads right to left where [view] is. HA gives its text the page's direction (CSS's inherited
 * `direction`, which `computeRTLDirection` sets from the language), never the text's first strong letter (#2828). The
 * page is right to left in a right-to-left HA language, or in a view laid out right to left. On a panel no app declares
 * `supportsRtl`, so Android lays every view out left to right: there only the language tells.
 */
internal fun pageRtl(view: View): Boolean =
    view.layoutDirection == View.LAYOUT_DIRECTION_RTL || HaFrontend.isRtl(HaLocale.current.language)

/**
 * The left edge, px, of a child [childWidth] px wide that starts [start] px from the inline start of a box [width] px
 * wide: from the left in a left-to-right page, from the right in a right-to-left one ([rtl]). CSS's flex rows, grids
 * and logical insets run from the inline start, which HA's `direction: rtl` puts on the right.
 */
internal fun inlineLeft(rtl: Boolean, width: Int, start: Int, childWidth: Int): Int = if (rtl) width - start - childWidth else start

/**
 * Mirrors [group]'s laid-out children across its width, as a right-to-left page lays out the flex row or the
 * absolutely placed box that Android laid out left to right in [group]: each child's left becomes `width - right`. Call
 * it at the end of [group]'s `onLayout`; it does nothing unless [rtlByHand]. It moves the children with
 * [View.offsetLeftAndRight], so none is laid out again and nothing allocates. What's inside a child stays as the child
 * placed it: a child that has its own direction mirrors itself. Android can't do this for us: in an app that doesn't
 * declare `supportsRtl` (none of ours do), every view resolves its layout direction left to right.
 */
internal fun mirrorChildren(group: ViewGroup, withinPadding: Boolean = false) {
    if (!rtlByHand(group)) return
    mirrorChildrenNow(group, withinPadding)
}

/**
 * Whether [view] reads right to left ([pageRtl]) while Android lays it out left to right: an Android layout
 * (LinearLayout, a gravity's START and END) then needs mirroring by hand ([mirrorChildren]). False in a view Android
 * lays out right to left itself (a test that declares `supportsRtl`), which a second mirror would turn back.
 */
internal fun rtlByHand(view: View): Boolean = view.layoutDirection != View.LAYOUT_DIRECTION_RTL && pageRtl(view)

/**
 * [mirrorChildren] without its check: for a group that placed its children left to right itself, whatever its direction.
 * Across the whole width, as Vitro's paddings stand for CSS's logical ones; [withinPadding] mirrors inside the padding
 * box instead, for a group whose padding is physical (a card-mod `padding` on a stack's `ha-card`).
 */
internal fun mirrorChildrenNow(group: ViewGroup, withinPadding: Boolean = false) {
    val w = group.right - group.left
    val span = if (withinPadding) group.paddingLeft + w - group.paddingRight else w
    for (i in 0 until group.childCount) {
        val c = group.getChildAt(i)
        if (c.visibility == View.GONE) continue
        val left = span - c.right
        if (left != c.left) c.offsetLeftAndRight(left - c.left)
    }
}

/**
 * The zero-width mark (U+200E or U+200F) that makes [text] (chars [start] to [end]) a paragraph of the page's direction
 * ([rtl]) in [view], or null when Android already gives it that direction. Android gives a paragraph its first strong
 * letter's direction, or the view's when it has none. A view's `textDirection` can't change that: Android ignores it in
 * an app that doesn't declare `supportsRtl`, and none of ours do.
 */
internal fun directionMark(view: View, rtl: Boolean, text: CharSequence, start: Int = 0, end: Int = text.length): Char? {
    val android = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) TextDirectionHeuristics.FIRSTSTRONG_RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR
    if (android.isRtl(text, start, end - start) == rtl) return null
    return if (rtl) '\u200F' else '\u200E'
}
