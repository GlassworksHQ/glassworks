/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.ChartZoomSlider
import dev.glassworks.engine.vitro.cards.DialogShadow
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * The History panel's zoom bar (`.zoom-bar` in `ha-panel-history.ts`, frontend 20261125.5 and the same in 20261028.8,
 * #3783): Reset zoom and [ChartZoomSlider] on a floating card. [onHold] is told whether the slider has a finger or the
 * focus, each time either comes or goes.
 */
@SuppressLint("ViewConstructor")
internal class ChartZoomBar(
    ctx: VitroCardContext, onZoom: (ChartZoom) -> Unit, private val onReset: () -> Unit, onHold: (Boolean) -> Unit,
    // The button is on the page's inline start.
) : MirrorFrameLayout(ctx.context) {
    private val theme = ctx.theme
    private val icon = MdiIconView(ctx.context)
    private val reset = FrameLayout(ctx.context).apply {
        addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        contentDescription = HaText.ui("ui.components.history_charts.zoom_reset")
        isFocusable = true
        setOnClickListener { onReset() }
    }
    internal val slider = ChartZoomSlider(ctx, onZoom, onReset, onHold)
    private val radius = ctx.px(theme.cardBorderRadiusDp).toFloat()
    private val shadow = DialogShadow(theme.dark, ctx.dp, radius, theme.cardBackgroundColor)

    init {
        val border = ctx.px(theme.cardBorderWidthDp)
        background = GradientDrawable().apply {
            cornerRadius = radius
            setColor(theme.cardBackgroundColor)
            if (border > 0) setStroke(border, theme.cardBorderColor)
        }
        setPadding(ctx.px(16f) + border, 0, ctx.px(16f) + border, 0)
        // The button first, 8 px before the slider, which the page's direction doesn't turn: its time runs left to right.
        addView(reset, LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.START or Gravity.CENTER_VERTICAL))
        addView(slider, LayoutParams(LayoutParams.MATCH_PARENT, ctx.px(ChartZoomSlider.HEIGHT), Gravity.CENTER_VERTICAL).apply { marginStart = ctx.px(56f) })
        // The bar takes its own touches, not the charts under it.
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        show(ChartZoom.WHOLE)
    }

    fun show(zoom: ChartZoom) {
        slider.zoom = zoom
        reset.isEnabled = zoom.isZoomed
        icon.setIcon("mdi:restart", if (zoom.isZoomed) theme.primaryTextColor else theme.disabledTextColor)
    }

    /**
     * Not to be seen or touched, but there for the keyboard and TalkBack, whose zooming starts here (`.keyboard-only`).
     * The view it floats in leaves it undrawn.
     */
    var keysOnly = false
        set(value) {
            field = value
            slider.reachable = !value
        }

    /** Once it has a finger, it hears of all of it, hidden meanwhile or not. */
    override fun dispatchTouchEvent(ev: MotionEvent) = !(keysOnly && ev.actionMasked == MotionEvent.ACTION_DOWN) && super.dispatchTouchEvent(ev)
    override fun dispatchHoverEvent(ev: MotionEvent) = !keysOnly && super.dispatchHoverEvent(ev)

    /** Its shadow, drawn by the view it floats in. */
    fun drawShadow(canvas: Canvas) {
        if (visibility == VISIBLE) shadow.draw(canvas, this)
    }
}
