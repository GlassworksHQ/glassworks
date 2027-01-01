/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import kotlin.math.ceil

/**
 * The filled `ha-assist-chip` that expands a legend ("More (3)") and collapses it again ("Less"), in the charts' legend and the
 * distribution card's: 24 px high, 8 px, the label in 12.25 px medium, 4 px, an 18 px chevron, 8 px, on the primary text color at 15 %
 * (a pill).
 */
internal class LegendChip(private val ctx: VitroCardContext, onTap: () -> Unit) : MirrorLinearLayout(ctx.context) {
    // ha-assist-chip's `.label`: `overflow: hidden; text-overflow: ellipsis; white-space: nowrap` (ha-chip-base.ts:403-407).
    val label: TextView = cssText(ctx, ctx.fixedTextSize(ChartLegendView.CHIP_TEXT), ctx.primaryInk, 500).apply {
        // The page's paragraph in a right-to-left language, as HA's chip label takes it (#3027).
        (this as? GeckoCutText)?.pageParagraph = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        ownFontLineHeight() // `line-height: 1.25rem`
    }
    private val icon = MdiIconView(ctx.context)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Math.round(8f * ctx.dp), 0, Math.round(8f * ctx.dp), 0)
        // The default comes from --rgb-primary-text-color at the root, before a card sets its text.
        fun fill() = ctx.componentInk("ha-assist-chip-filled-container-color")
            ?: CardSurface.withAlpha(ctx.theme.primaryTextColor, 0.15f)
        val pill = GradientDrawable().apply {
            cornerRadius = 12f * ctx.dp
            setColor(fill())
        }
        background = pill
        ctx.onColors(this) {
            label.setTextColor(ctx.primaryInk)
            icon.tintColor = ctx.primaryInk
            pill.setColor(fill())
        }
        isClickable = true
        setGuardedClickListener { onTap() }
        addView(label, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(icon, LayoutParams(Math.round(18f * ctx.dp), Math.round(18f * ctx.dp)).apply { marginStart = Math.round(4f * ctx.dp) })
    }

    fun show(text: String, expanded: Boolean) {
        if (label.text.toString() != text) label.text = text
        icon.setIcon(if (expanded) "mdi:chevron-up" else "mdi:chevron-down", ctx.primaryInk)
    }

    /** Its width with [text] as its label, each part rounded as its views round it, so what a fit counts on is what it measures. */
    fun widthWith(text: String): Int {
        val words = ceil(label.paint.measureText(text).toDouble()).toInt() + label.paddingLeft + label.paddingRight
        return 2 * Math.round(8f * ctx.dp) + words + Math.round(4f * ctx.dp) + Math.round(18f * ctx.dp)
    }

    companion object {
        /** The label in the user's language: `collapse_legend` when [expanded], else `expand_legend` and how many more there are. */
        fun text(expanded: Boolean, more: Int): String =
            if (expanded) HaText.ui("ui.components.history_charts.collapse_legend")
            else "${HaText.ui("ui.components.history_charts.expand_legend")} ($more)"
    }
}
