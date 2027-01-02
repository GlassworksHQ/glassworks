/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.EditText
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.typesIn

/**
 * The to-do card's `ha-input`, 56 px tall: a filled field with 4 px top corners and a 1 px line along the bottom, [input]
 * over its whole width and [plus] at the end of the line in either direction. Its colors follow the card's.
 */
internal fun todoAddField(ctx: VitroCardContext, input: EditText, plus: View): View = MirrorFrameLayout(ctx.context).apply {
    val corner = 4f * ctx.dp
    val fill = GradientDrawable().apply { cornerRadii = floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f) }
    val line = GradientDrawable()
    fun colors() {
        fill.setColor(ctx.formFill(disabled = false))
        line.setColor(ctx.formLine())
    }
    colors()
    ctx.onColors(this) { colors() }
    background = LayerDrawable(arrayOf(fill, line)).apply { setLayerInsetTop(1, ctx.px(56f) - ctx.px(1f).coerceAtLeast(1)) }
    addView(input, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    typesIn(input)
    addView(plus, FrameLayout.LayoutParams(ctx.px(32f), ctx.px(32f), Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = ctx.px(16f) })
}
