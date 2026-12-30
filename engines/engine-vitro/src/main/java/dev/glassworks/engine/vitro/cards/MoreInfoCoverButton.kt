/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import kotlin.math.min

/**
 * `ha-control-button` as `ha-more-info-cover-buttons` styles it: up to 104 × 64 px, `--ha-border-radius-xl` corners on
 * `--disabled-color` at 20 %, a 22 px icon over its 12 px / 500 label, 4 px apart (`.content`, at 95 %), the label on
 * GeckoView's `normal` line. Disabled, the icon and label take `--disabled-text-color`.
 */
internal class CoverActionButton(private val ctx: VitroCardContext) : FrameLayout(ctx.context) {
    private val icon = MdiIconView(ctx.context)
    private val text = cssText(ctx, ctx.pageSize(PageSize.S), ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
        maxLines = 1
        gravity = Gravity.CENTER
    }

    internal fun fitLabel() {
        val fm = text.paint.fontMetrics
        text.minHeight = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, text.textSize)[0].toInt()
    }
    private var iconName = ""
    var label: String = ""
        private set

    init {
        fitLabel()
        background = GradientDrawable().apply {
            cornerRadius = 16f * ctx.dp
            setColor(CardSurface.withAlpha(disabledColor(ctx), 0.2f))
        }
        val content = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            alpha = 0.95f
            addView(icon, LinearLayout.LayoutParams(ctx.px(22f), ctx.px(22f)).apply { bottomMargin = ctx.px(4f) })
            addView(text, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        addView(content, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        isClickable = true
        isFocusable = true
        applyHaRipple(this, 16f * ctx.dp, ctx.theme.dark)
    }

    /** `flex: 1; max-width: 104px`. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = min(MeasureSpec.getSize(widthMeasureSpec), ctx.px(104f))
        super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
    }

    fun bind(iconName: String, caption: String, label: String, enabled: Boolean) {
        this.label = label
        contentDescription = label
        isEnabled = enabled
        val color = if (enabled) ctx.theme.primaryTextColor else ctx.theme.disabledTextColor
        if (this.iconName != iconName || icon.tintColor != color) {
            this.iconName = iconName
            icon.setIcon(iconName, color)
        }
        if (text.text?.toString() != caption) text.text = caption
        text.setTextColor(color)
    }
}
