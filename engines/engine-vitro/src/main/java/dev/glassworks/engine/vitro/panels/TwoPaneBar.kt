/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GeckoMiddleIcon
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.baselineAt
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.headerBorder
import dev.glassworks.engine.vitro.ui.headerSurface
import dev.glassworks.engine.vitro.ui.pageRtl

/** ha-top-app-bar-fixed .title uses the viewport breakpoint, even when the pane has less room. */
internal fun View.insetPanelTitle(ctx: VitroCardContext, viewportWidth: Int) {
    val gap = ctx.px(if (viewportWidth / ctx.dp > NativePanels.NARROW_MAX_CSS) 24f else 8f)
    if (pageRtl(this)) setPadding(0, 0, gap, 0) else setPadding(gap, 0, 0, 0)
}

/** The bar's surface with `--app-header-border-bottom` inside its height, along the bottom edge. */
internal class PanelBarSurface(ctx: VitroCardContext) : Drawable() {
    private val fill = Paint().apply { color = ctx.theme.headerSurface() }
    private val rule = headerBorder(ctx.theme.vars["app-header-border-bottom"], ctx.theme.vars["divider-color"])
    private val line = Paint().apply { color = rule.second }
    private val size = CardSurface.borderPx(rule.first, ctx.dp)

    override fun draw(canvas: Canvas) {
        canvas.drawRect(bounds, fill)
        canvas.drawRect(bounds.left.toFloat(), (bounds.bottom - size).toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), line)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** ha-dropdown's trigger is an inline ha-button in the title line, with a chevron in its end slot. */
internal class TwoPanePicker(private val ctx: VitroCardContext, title: TextView, private val label: TextView) :
    MirrorLinearLayout(ctx.context) {
    // Web Awesome's vertical-align: middle puts the button half an x-height above the title baseline.
    private val per = GeckoSnap.perPx(ctx.dp)
    private val middle = GeckoSnap.baselineInLine(title.paint, 56 * 60, ctx.dp) -
        Math.round(GeckoMiddleIcon.xHeight(title.paint)) * per / 2

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = 20f * ctx.dp
            setColor(ctx.theme.primaryColor)
        }
        // The button's 1 px border, 16/8 px padding and the end slot's 4 px gap.
        setPadding(ctx.px(17f), 0, ctx.px(9f), 0)
        addView(label, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 1f))
        val size = ctx.px(24f)
        addView(MdiIconView(context).apply { setIcon("mdi:chevron-down", label.currentTextColor) },
            LayoutParams(size, size).apply { marginStart = ctx.px(4f) })
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val start = middle - height * per / 2
        val y = GeckoSnap.snap(start, ctx.dp)
        offsetTopAndBottom(y - top)
        label.baselineAt(GeckoSnap.centeredBaseline(start, height * per, GeckoSnap.lineAu(label.paint, ctx.dp), label.paint, ctx.dp) - y)
    }
}

/** Both panels put a pill-shaped ha-button with --ha-box-shadow-l above their scrolling content. */
internal class TwoPaneContent(ctx: VitroCardContext, private val fab: View) : MirrorFrameLayout(ctx.context) {
    private val shadow = floatingButtonShadow(ctx)

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child === fab) shadow.draw(canvas, child)
        return super.drawChild(canvas, child, drawingTime)
    }
}
