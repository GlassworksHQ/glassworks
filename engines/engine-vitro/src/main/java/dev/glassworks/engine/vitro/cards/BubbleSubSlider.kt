/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.PopupWindow
import dev.glassworks.engine.showForPanel
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.BubbleSubButtons
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Bubble 3.4.3 components/sub-button/types/slider: a main slider covers the card's top row; a bottom-group slider
 * covers only its owning group (`overlayAtCardLevel = false`, `styles.css:482-486,622-627`). Its document listener
 * consumes an outside press through UP. Even a press on another slider only closes this one. A focusable window gives
 * the dashboard the same boundary.
 */
internal class BubbleSubSlider(
    private val ctx: VitroCardContext, private val anchor: View, private val layer: BubbleSubButtonLayer,
    colors: BubbleColors, val slider: BubbleSliderFrame, radius: Float,
    private val group: BubbleSubButtons.Group? = null,
) : FrameLayout(ctx.context), View.OnAttachStateChangeListener {
    private var popup: PopupWindow? = null
    private fun px(css: Float) = (css * ctx.dp).roundToInt()
    private fun snap(css: Float) = floor(css * ctx.dp + 0.5f).toInt()
    private val close = FrameLayout(context).apply {
        val icon = MdiIconView(context).apply { setIcon("mdi:close", ctx.theme.primaryTextColor) }
        addView(icon, LayoutParams(px(20f), px(20f), Gravity.CENTER))
        background = GradientDrawable().apply {
            cornerRadius = colors.mediaButtonRadius(layer.rowHeight) * ctx.dp
            setColor(colors.mediaButtonBackground())
        }
        setOnClickListener { dismiss() }
        VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.common.close"))
    }

    init {
        slider.background = GradientDrawable().apply { cornerRadius = radius; setColor(colors.subSliderBackground()) }
        slider.clipToOutline = true
        addView(slider)
        addView(close)
        isMotionEventSplittingEnabled = false
        // Outside the controls the transparent window is a dismiss target.
        setOnClickListener { dismiss() }
        VitroAccess.notAControl(this)
    }

    fun show() {
        val toHide = if (group != null) layer.groupViews(group) else layer.atEnd + listOfNotNull(layer.row) + layer.extraHidden()
        val hidden = toHide.associateWith { it.alpha }
        val keyboard = anchor.hasFocus()
        val spoken = anchor.isAccessibilityFocused
        val window = PopupWindow(context)
        window.contentView = this
        window.asksForInput(context)
        window.width = ViewGroup.LayoutParams.MATCH_PARENT
        window.height = ViewGroup.LayoutParams.MATCH_PARENT
        window.isFocusable = true
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setOnDismissListener {
            anchor.removeOnAttachStateChangeListener(this)
            slider.cancel()
            hidden.forEach { (view, alpha) -> view.alpha = alpha }
            popup = null
            layer.openSlider = null
            if (anchor.isAttachedToWindow && anchor.visibility == VISIBLE) {
                if (keyboard) anchor.requestFocus()
                if (spoken) anchor.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
        window.showForPanel(context) { showAtLocation(anchor, Gravity.NO_GRAVITY, 0, 0) }
        popup = window
        layer.openSlider = this
        for (v in hidden.keys) v.alpha = 0f
        anchor.addOnAttachStateChangeListener(this)
        OpenWindows.add(OpenWindows.Window(context, anchor, menu = true, showing = { window.isShowing }, close = ::dismiss))
        if (keyboard) slider.track.requestFocus()
        if (spoken) slider.track.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    fun belongsTo(view: View) = anchor === view
    fun dismiss() { popup?.dismiss() }
    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = dismiss()

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_ESCAPE) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) dismiss()
        return true
    }

    private var lastSpan: IntArray? = null

    /** Re-measures and repositions the overlay when its target group or card bounds changed (no-op when unchanged). */
    fun followLayout() {
        val cur = spanPx()
        val prev = lastSpan
        if (prev != null && prev[0] == cur[0] && prev[1] == cur[1] && prev[2] == cur[2] && prev[3] == layer.width && prev[4] == layer.height) return
        if (!isLayoutRequested) requestLayout()
    }

    private fun spanPx(): IntArray {
        val box = group?.let(layer::groupBox)
        if (box != null) {
            val start = snap(box.x)
            val end = snap(box.x + box.w)
            // display-column has flex-direction: column (static top = box.y); display-inline centers vertically (styles.css:162,432,473).
            val top = snap(if (group.column) box.y else box.y + (box.h - 36f) / 2f)
            return intArrayOf(start, end, top)
        }
        val start = px(8f)
        val end = layer.width - px(8f)
        val top = layer.sliderTop?.let(::px) ?: ((layer.height - px(36f)) / 2f).roundToInt()
        return intArrayOf(start, end, top)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        fun exact(n: Int) = MeasureSpec.makeMeasureSpec(n.coerceAtLeast(0), MeasureSpec.EXACTLY)
        val side = exact(px(36f))
        val sliderWidth = if (group != null) {
            val span = spanPx()
            (span[1] - span[0] - px(44f))
        } else {
            layer.width - px(60f)
        }
        close.measure(side, side)
        slider.measure(exact(sliderWidth), side)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val here = IntArray(2).also(::getLocationOnScreen)
        val card = IntArray(2).also(layer::getLocationOnScreen)
        val rtl = pageRtl(layer)
        val x = card[0] - here[0]
        val span = spanPx()
        val start = span[0]
        val end = span[1]
        lastSpan = intArrayOf(start, end, span[2], layer.width, layer.height)
        val top = card[1] - here[1] + span[2]
        val sliderLeft = x + if (rtl) layer.width - start - slider.measuredWidth else start
        val closeLeft = x + if (rtl) layer.width - end else end - close.measuredWidth
        slider.layout(sliderLeft, top, sliderLeft + slider.measuredWidth, top + slider.measuredHeight)
        close.layout(closeLeft, top, closeLeft + close.measuredWidth, top + close.measuredHeight)
    }
}
