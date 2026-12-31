/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.PopupWindow
import dev.glassworks.engine.showForPanel
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import kotlin.math.max
import kotlin.math.min

/**
 * `ha-tooltip` over an energy gauge's information button, on its left where there's room, or over a chart's total
 * ([toggle]'s `above`): 14 px on a 1.2 line in a rounded box 236 px wide at most, 22 px from the button (measured in
 * Firefox). A tap on the button shows it and hides it, and a tap anywhere else hides it. One at a time. Main thread.
 */
internal object EnergyTip {
    private var shown: PopupWindow? = null

    /** What the words on screen were asked for from. */
    private var from: View? = null

    /** Whether there are words on screen (tests). */
    val showing: Boolean get() = shown?.isShowing == true

    fun close() {
        shown?.let { runCatching { it.dismiss() } }
        shown = null
        from = null
    }

    /** Closes the words asked for from something in [parent], which is about to go; another card's stay. */
    fun closeFrom(parent: View) {
        if (generateSequence(from) { it.parent as? View }.any { it === parent }) close()
    }

    /**
     * Where words [width] wide start, for a [button] at that left edge: on its left (`placement="left"`, in a right-to-left
     * page too), on its right when only that has the room, and on the screen in any case. Device px.
     */
    fun left(button: Int, buttonWidth: Int, width: Int, gap: Int, screen: Int): Int {
        val left = button - width - gap
        val right = button + buttonWidth + gap
        return max(0, min(if (left < 0 && screen - right - width > left) right else left, screen - width))
    }

    fun toggle(ctx: VitroCardContext, from: View, words: String, above: Boolean = false) {
        if (shown?.isShowing == true) return close()
        if (!OpenWindows.canOpen(ctx.context, from)) return
        val textColor = ctx.componentInk("ha-tooltip-text-color") ?: ctx.primaryInk
        val surface = ctx.liveColor("ha-color-surface-default")
        val bgOverride = if (ctx.scope.colors == null) ctx.cardVars["ha-tooltip-background-color"] else ctx.scope.colors?.get("ha-tooltip-background-color")
        val bgColor = when {
            bgOverride != null -> ctx.cssVarColor("ha-tooltip-background-color", bgOverride) ?: android.graphics.Color.TRANSPARENT
            else -> ctx.theme.vars["ha-tooltip-background-color"]?.let { ctx.cssVarColor("ha-tooltip-background-color", it) } ?: surface
        }
        val text = TextView(ctx.context).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, ctx.pageCssPx(PageSize.M))
            setTextColor(textColor)
            cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, 14f)
            includeFontPadding = false
            cssWrap()
            transformationMethod = PageParagraph
            gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            this.text = words
            lineBox(ctx, this, ctx.pageSize(PageSize.M), 1.2f, gecko = true)
            setPadding(ctx.px(7f), ctx.px(3.5f), ctx.px(7f), ctx.px(3.5f))
            maxWidth = ctx.px(236f)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 8f * ctx.dp
            }
        }
        text.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val window = PopupWindow(text, WRAP_CONTENT, WRAP_CONTENT, true).apply {
            asksForInput(ctx.context)
            isOutsideTouchable = true
            elevation = 4f * ctx.dp
            setOnDismissListener { shown = null; this@EnergyTip.from = null }
        }
        val at = IntArray(2).also { from.getLocationInWindow(it) }
        val root = from.rootView
        val x = if (above) max(0, min(at[0] + (from.width - text.measuredWidth) / 2, root.width - text.measuredWidth)) else left(at[0], from.width, text.measuredWidth, ctx.px(22f), root.width)
        // Under it where there's no room over it.
        val y = if (!above) at[1] + (from.height - text.measuredHeight) / 2
            else (at[1] - text.measuredHeight - ctx.px(8f)).takeIf { it >= 0 } ?: (at[1] + from.height + ctx.px(8f))
        // Kept on the screen, as the page's popup is.
        runCatching {
            window.showForPanel(ctx.context) { showAtLocation(from, Gravity.TOP or Gravity.LEFT, x, max(0, min(y, root.height - text.measuredHeight))) }
            shown = window
            this.from = from
            OpenWindows.add(OpenWindows.Window(ctx.context, from, showing = { window.isShowing }, close = window::dismiss))
        }
    }
}
