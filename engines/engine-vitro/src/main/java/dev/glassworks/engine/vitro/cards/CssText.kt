/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.util.TypedValue
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.cssTypeface

internal fun cssText(ctx: VitroCardContext, sizeCss: Float, color: Int, weight: Int = Inter.REGULAR): TextView = GeckoCutText(ctx.context).apply {
    setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeCss * ctx.theme.fontScale)
    setTextColor(color)
    cssTypeface = VitroFonts.typeface(ctx.context, weight, sizeCss)
    includeFontPadding = false
}

/**
 * Makes [tv]'s text (set before) one CSS line box [lineHeight] times its font size, its leading split as Blink does. With
 * [cumulative] a text of several lines stacks them as GeckoView does, unrounded ([CssLineBoxSpan]). With [gecko] too,
 * each line's baseline goes where GeckoView snaps it: the device px nearest its exact top plus GeckoView's split
 * ([CssLineBoxSpan.geckoAbove]).
 */
internal fun lineBox(ctx: VitroCardContext, tv: TextView, sizeCss: Float, lineHeight: Float, cumulative: Boolean = false, gecko: Boolean = false) {
    val fm = tv.paint.fontMetrics
    val total = lineHeight * sizeCss * ctx.dp * ctx.theme.fontScale
    val above = CssLineBoxSpan.above(-fm.ascent, fm.descent, total, ctx.dp)
    val baseline = if (gecko) CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.textSize, total) else Float.NaN
    val text = android.text.SpannableString(tv.text)
    text.setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, total - above), cumulative || gecko, baseline), 0, text.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    tv.text = text
}
