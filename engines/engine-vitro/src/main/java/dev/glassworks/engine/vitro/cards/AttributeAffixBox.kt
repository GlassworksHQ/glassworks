/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.ui.Inter

/**
 * An attribute row's `${prefix}`, value and `${suffix}`, each a TextView of its own as HA's DOM nodes are
 * ([EntityRowSupport.buildAttributeControl]).
 */
internal class AttributeAffixBox(
    ctx: VitroCardContext,
    prefixText: String?,
    valView: TextView,
    suffixText: String?,
    inputRow: Boolean,
    spacePx: Int,
) : LinearLayout(ctx.context) {
    val views = ArrayList<TextView>(3)
    private val mirrors = inputRow

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // hui-generic-entity-row.ts:121-125, 221-223: non-input domains sit inside `.value { direction: ltr }`.
        if (!inputRow) layoutDirection = LAYOUT_DIRECTION_LTR
        val body = ctx.pageSize(PageSize.M)
        prefixText?.let { p ->
            val pv = textView(ctx, body, ctx.cardInk, Inter.REGULAR).apply { maxLines = 1; text = p }
            ctx.onColors(pv) { pv.setTextColor(ctx.cardInk) }
            views += pv
            addView(pv, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                if (!inputRow && !p.last().isWhitespace()) marginEnd = spacePx
            })
        }
        views += valView
        addView(valView, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        suffixText?.let { sf ->
            val sv = textView(ctx, body, ctx.cardInk, Inter.REGULAR).apply { maxLines = 1; text = sf }
            ctx.onColors(sv) { sv.setTextColor(ctx.cardInk) }
            views += sv
            addView(sv, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                if (!inputRow && !sf.first().isWhitespace()) marginStart = spacePx
            })
        }
    }

    // An input domain's prefix, value and suffix are flex items of the row's own direction: from the right in a
    // right-to-left page ([mirrorChildren], #3104). The others sit in `.value { direction: ltr }`.
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (mirrors) mirrorChildren(this)
    }
}
