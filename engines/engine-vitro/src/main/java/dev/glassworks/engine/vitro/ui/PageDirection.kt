/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Rect
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.text.method.TransformationMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaLocale

/**
 * Whether HA's page reads right to left at [view], or by language alone for a chart scene without a view.
 * HA sets the page's CSS `direction` from the language (`computeRTLDirection`), so text inherits the page's
 * direction even when its first strong letter reads the other way (#2828). A view laid out right to left also
 * selects that direction. On a panel no app declares
 * `supportsRtl`, so Android lays every view out left to right: there only the language tells.
 */
internal fun pageRtl(view: View? = null): Boolean =
    view?.layoutDirection == View.LAYOUT_DIRECTION_RTL || HaFrontend.isRtl(HaLocale.current.language)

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

/** Use the cut view's own direction handling so ellipses and clips stay at the inline end. */
internal fun TextView.followPageParagraph() {
    if (this is GeckoCutText) pageParagraph = true
    else if (rtlByHand(this)) transformationMethod = PageParagraph
}

/**
 * Override the layout's paragraph direction, never the editable or password transformation. A
 * direction mark would become part of the search query or code. Android 6 consults getTextDirection
 * directly for ordinary text, later versions also let us direct the masked line.
 */
internal fun pageTypingField(context: Context): TypingField =
    if (!pageRtl()) TypingField(context) else object : TypingField(context) {
        override fun getTextDirection(): Int = TEXT_DIRECTION_RTL
        override fun getTextDirectionHeuristic(): TextDirectionHeuristic = TextDirectionHeuristics.RTL
    }

/** ha-input aligns to the page. Leave the editable, selection and password transformation alone. */
internal fun EditText.alignPageStart() {
    if (rtlByHand(this)) gravity = (gravity and Gravity.VERTICAL_GRAVITY_MASK) or Gravity.RIGHT
}

/**
 * Gives a plain TextView's text the page's paragraph direction, as CSS's inherited `direction: rtl` gives HA's line in a
 * right-to-left page: "21.0 °C" reads from the right there, as "C° 21.0" (#3104). It shows the text behind the mark
 * [directionMark] picks, only where Android lays the view out left to right ([rtlByHand]); the text itself, and
 * everything in a left-to-right page, stays as it is. A [GeckoCutText] has this built in ([GeckoCutText.pageParagraph]).
 */
internal object PageParagraph : TransformationMethod {
    override fun getTransformation(source: CharSequence?, view: View?): CharSequence? {
        if (source.isNullOrEmpty() || view == null || !rtlByHand(view)) return source
        // Android starts direction detection again after each explicit newline.
        if ('\n' in source) {
            var result: SpannableStringBuilder? = null
            var end = source.length
            while (end > 0) {
                val start = source.lastIndexOf('\n', end - 1) + 1
                if (end > start && directionMark(view, true, source, start, end) != null) {
                    if (result == null) result = SpannableStringBuilder(source)
                    result.insert(start, "\u200F")
                }
                end = start - 1
            }
            return result ?: source
        }
        val mark = directionMark(view, rtl = true, text = source) ?: return source
        return if (source is Spanned) SpannableStringBuilder(source).insert(0, mark.toString()) else mark + source.toString()
    }

    override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) = Unit
}

/** `ha-icon-next`'s icon where [view] is: it points to the inline end, a left chevron in a right-to-left page (#3104). */
internal fun nextChevron(view: View): String = if (pageRtl(view)) "mdi:chevron-left" else "mdi:chevron-right"
