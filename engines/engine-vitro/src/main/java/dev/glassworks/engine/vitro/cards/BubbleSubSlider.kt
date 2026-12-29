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
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.roundToInt

/**
 * Bubble 3.4.3 components/sub-button/types/slider: a main slider covers the card's top row.
 * Its document listener consumes an outside press through UP. Even a press on another
 * slider only closes this one. A focusable window gives the dashboard the same boundary.
 */
internal class BubbleSubSlider(
    private val ctx: VitroCardContext, private val anchor: View, private val layer: BubbleSubButtonLayer,
    colors: BubbleColors, val slider: BubbleSliderFrame, radius: Float,
) : FrameLayout(ctx.context), View.OnAttachStateChangeListener {
    private var popup: PopupWindow? = null
    private fun px(css: Float) = (css * ctx.dp).roundToInt()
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
        val hidden = (layer.atEnd + listOfNotNull(layer.row)).associateWith { it.alpha }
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

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        fun exact(n: Int) = MeasureSpec.makeMeasureSpec(n.coerceAtLeast(0), MeasureSpec.EXACTLY)
        val side = exact(px(36f))
        close.measure(side, side)
        slider.measure(exact(layer.width - px(60f)), side)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val here = IntArray(2).also(::getLocationOnScreen)
        val card = IntArray(2).also(layer::getLocationOnScreen)
        val rtl = pageRtl(layer)
        val x = card[0] - here[0]
        val top = card[1] - here[1] + (layer.sliderTop?.let(::px) ?: ((layer.height - close.measuredHeight) / 2f).roundToInt())
        fun place(view: View, offset: Int) {
            val left = x + if (rtl) layer.width - offset - view.measuredWidth else offset
            view.layout(left, top, left + view.measuredWidth, top + view.measuredHeight)
        }
        place(slider, px(8f))
        place(close, layer.width - px(8f) - close.measuredWidth)
    }
}
