/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.data.HaText

/**
 * A panel view with more than one card: `hui-panel-view`'s warning over [card], its first (frontend 20261125.5, and the
 * same from 2026.10 on, #3781). Hidden cards count, as they do there, and a hidden first card leaves only the warning.
 *
 * A card that fills the view (`height: 100%`) is as tall as the view all the same, so the page scrolls by the warning's
 * height ([scrolls]). An island page scrolls itself, and gets what the warning leaves of the view.
 */
@SuppressLint("ViewConstructor")
internal class PanelWarning(ctx: VitroCardContext, val card: View, private val scrolls: Boolean) : ViewGroup(ctx.context) {
    private val alert = HaAlert(ctx, "warning").apply { bind(HaText.ui("ui.panel.lovelace.editor.view.panel_mode.warning_multiple_cards")) }

    init {
        addView(alert)
        addView(card)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = View.MeasureSpec.getSize(widthMeasureSpec)
        val h = View.MeasureSpec.getSize(heightMeasureSpec)
        val wide = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
        alert.measure(wide, UNLIMITED)
        val fills = View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.EXACTLY
        var cardHeight = 0
        if (card.visibility != GONE) {
            val room = if (scrolls) h else (h - alert.measuredHeight).coerceAtLeast(0)
            card.measure(wide, if (fills) View.MeasureSpec.makeMeasureSpec(room, View.MeasureSpec.EXACTLY) else UNLIMITED)
            cardHeight = card.measuredHeight
        }
        setMeasuredDimension(w, if (fills && !scrolls) h else alert.measuredHeight + cardHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        alert.layout(0, 0, r - l, alert.measuredHeight)
        if (card.visibility != GONE) card.layout(0, alert.measuredHeight, r - l, alert.measuredHeight + card.measuredHeight)
    }

    private companion object {
        val UNLIMITED = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
    }
}
