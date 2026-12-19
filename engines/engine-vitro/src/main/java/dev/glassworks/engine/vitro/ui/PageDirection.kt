/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.text.TextDirectionHeuristics
import android.view.View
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
