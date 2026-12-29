/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.displayHeightDp
import dev.glassworks.engine.vitro.ui.displayWidthDp
import dev.glassworks.engine.vitro.ui.span

/** ha-dialog-header: 48 CSS px of content between two 10 px insets. Either inset can end on a half pixel. */
internal fun View.dialogHeader(ctx: VitroCardContext, side: Int) {
    setPadding(side, ctx.span(0f, 10f), side, ctx.span(58f, 68f))
    minimumHeight = ctx.span(0f, 68f)
}

/** Center the title's 1.2em line within the 48 px minimum. A taller line grows the header. */
internal fun VitroCardContext.dialogTitleInset(title: TextView): Int {
    val leading = (48f - 1.2f * title.textSize / dp).coerceAtLeast(0f) / 2f
    return span(10f, 10f + leading)
}

/** A navigation button before a single title. The alert variant has only a title. */
internal class DialogHeader(private val ctx: VitroCardContext) : MirrorLinearLayout(ctx.context) {
    private val inset = if (resources.displayWidthDp >= 450 && resources.displayHeightDp >= 500) 8f else 4f
    private val closeWidth = ctx.span(0f, 48f)
    private val closeHeight = ctx.span(10f, 58f)
    private val titleGap = ctx.span(0f, inset + 52f) - ctx.span(0f, inset) - closeWidth

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        dialogHeader(ctx, ctx.span(0f, inset))
    }

    fun addClose(button: View) = addView(button, LinearLayout.LayoutParams(closeWidth, closeHeight))

    fun addTitle(title: TextView, end: Int = ctx.span(0f, 8f)) {
        addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            gravity = Gravity.TOP
            topMargin = ctx.dialogTitleInset(title)
            leftMargin = titleGap
            rightMargin = end
        })
    }
}

/** ha-dialog-footer: 12 px over the 40 px buttons and 16 px below, with a 12 px gap between them. */
internal open class DialogFooter(
    ctx: VitroCardContext, private val first: HaButton, private val last: HaButton, top: Float = 0f,
) : MirrorLinearLayout(ctx.context) {
    private val side = ctx.span(0f, 16f)
    private val gap = ctx.span(0f, 12f)

    // ha-button uses 16 px padding plus a border snapped to whole device pixels. The label
    // of the first button is inset by both sides of the last button and the gap as well.
    private val insetError = last.paddingRight - (16f * ctx.dp + CardSurface.borderPx(1f, ctx.dp))
    private val endError = side - 16f * ctx.dp + insetError
    private val betweenError = gap - 12f * ctx.dp + 2f * insetError

    init {
        orientation = HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        setPadding(side, ctx.span(top, top + 12f), side, ctx.span(top + 52f, top + 68f))
        val h = ctx.span(top + 12f, top + 52f)
        addView(first, LinearLayout.LayoutParams(WRAP_CONTENT, h))
        addView(last, LinearLayout.LayoutParams(WRAP_CONTENT, h).apply { marginStart = gap })
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        first.alignFooterLabel(last.alignFooterLabel(endError) + betweenError)
    }
}
