/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.cssTypeface

/**
 * A one-line text cut where GeckoView cuts it ([GeckoCutText]): every one of these is HA's `white-space: nowrap;
 * overflow: hidden; text-overflow: ellipsis` (ha-tile-info.ts:130-138 for the tile-like cards, hui-statistic-card.ts:
 * 454-462 and 477-481), or sets its own lines ([wraps]).
 */
internal fun smallText(ctx: VitroCardContext, cssPx: Float, color: Int, weight: Int = Inter.REGULAR): TextView =
    GeckoCutText(ctx.context).smallStyle(ctx, cssPx, color, weight)

/** [smallText]'s look on any text view: [cssPx] in the theme's scale, one line, ellipsized. */
internal fun <T : TextView> T.smallStyle(ctx: VitroCardContext, cssPx: Float, color: Int, weight: Int = Inter.REGULAR): T =
    apply {
        val sp = ctx.scaledSp(cssPx)
        textSize = sp
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, sp)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

/**
 * A text at [sp]: a [GeckoCutText] when [cut], for an HA element that's `white-space: nowrap; overflow: hidden;
 * text-overflow: ellipsis`, so its one line ends where GeckoView cuts it.
 */
internal fun extLabel(ctx: VitroCardContext, sp: Float, color: Int, weight: Int = Inter.REGULAR, cut: Boolean = false): TextView =
    (if (cut) GeckoCutText(ctx.context) else TextView(ctx.context)).apply {
        textSize = sp
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, sp)
        includeFontPadding = false
    }

private fun spToPx(context: Context, sp: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, context.resources.displayMetrics)

/**
 * A text at [sp]: a [GeckoCutText] when [cut], for an HA element that's `white-space: nowrap; overflow: hidden;
 * text-overflow: ellipsis`, so its one line ends where GeckoView cuts it.
 */
internal fun graphLabel(ctx: VitroCardContext, sp: Float, color: Int, weight: Int = Inter.REGULAR, cut: Boolean = false): TextView =
    (if (cut) GeckoCutText(ctx.context) else TextView(ctx.context)).apply {
        textSize = sp
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, sp)
        includeFontPadding = false
    }

internal fun mushroomLabel(ctx: VitroCardContext, sp: Float, color: Int, weight: Int = Inter.REGULAR, cut: Boolean = false): TextView =
    (if (cut) CutNameText(ctx.context) else TextView(ctx.context)).apply {
        val scaled = ctx.scaledSp(sp)
        textSize = scaled
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, scaled)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

/** Inter's semibold weight (the variable font takes any weight; core's [Inter] names only up to medium). */
private const val INTER_SEMIBOLD = 600

/**
 * Sets [text] only when it differs from what [this] shows: [TextView.setText] lays the text out again, and asks for a
 * layout up to the root, even when the words are the same.
 */
internal fun TextView.setTextIfChanged(text: CharSequence) {
    if (!TextUtils.equals(this.text, text)) this.text = text
}

internal fun textView(ctx: VitroCardContext, sp: Float, color: Int, weight: Int = Inter.REGULAR): TextView =
    TextView(ctx.context).apply {
        val scaled = ctx.scaledSp(sp)
        textSize = scaled
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, scaled)
        includeFontPadding = false
    }

/** [textView] as a [CutNameText]: a one-line text GeckoView cuts at its box when no letter fits before its ellipsis. */
internal fun cutTextView(ctx: VitroCardContext, sp: Float, color: Int, weight: Int): TextView =
    CutNameText(ctx.context).apply {
        val scaled = ctx.scaledSp(sp)
        textSize = scaled
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, scaled)
        includeFontPadding = false
    }
