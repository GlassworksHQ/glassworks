/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.ui.Inter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * HA's sections view's tab switcher (`hui-sections-view.ts` `.sidebar-tabs`): on a single column, when the view's
 * sidebar labels both tabs (`content_label`, `sidebar_label`), an `ha-control-select` of the two floats 12 px
 * (`--ha-space-3`) over the bottom of the screen, centered (`position: fixed`, the view's overlay). It's
 * `--control-select-thickness` 56 px (`--ha-space-14`) tall, `width: max-content` between 280 px and 90 % of the screen,
 * a pill (`--ha-border-radius-pill`) of the card background, opaque, with 6 px padding between and around its options
 * and `box-shadow: 0 4px 10px rgba(0, 0, 0, 0.3)`. Its options share the width (`flex: 1`); the chosen one is filled
 * with `--primary-color` and its label white, the other's label `--primary-text-color`, 14 px at weight 500 on at
 * most two lines.
 *
 * [onSelect] gets true for the sidebar's tab, false for the content's.
 */
@SuppressLint("ViewConstructor")
class SidebarTabsView internal constructor(
    private val ctx: VitroCardContext,
    contentLabel: String,
    sidebarLabel: String,
    sidebarChosen: Boolean,
    private val onSelect: (Boolean) -> Unit,
) : ViewGroup(ctx.context) {
    private val dp = ctx.dp
    private val pad = 6f * dp
    private val labels = listOf(contentLabel, sidebarLabel)
    private val options = labels.mapIndexed { i, label -> option(label, sidebar = i == 1) }

    /** The sidebar's tab is the chosen one. */
    var sidebarChosen: Boolean = sidebarChosen
        private set

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.theme.plainCardColor }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val outside = Path()

    init {
        setWillNotDraw(false)
        options.forEach { addView(it) }
        paintOptions()
    }

    private fun option(label: String, sidebar: Boolean) = TextView(ctx.context).apply {
        text = label
        contentDescription = label
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(ctx.pageSize(PageSize.M)))
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, ctx.scaledSp(ctx.pageSize(PageSize.M)))
        includeFontPadding = false
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        // --ha-line-height-condensed; `.content`: 2 px padding, 4 px (--ha-space-1) at the sides.
        setLineSpacing(0f, 1.2f)
        setPadding(ctx.px(4f), ctx.px(2f), ctx.px(4f), ctx.px(2f))
        isClickable = true
        isFocusable = true
        applyHaRipple(this, 1000f * dp, ctx.theme.dark)
        VitroAccess.role(this, A11yRole.RADIO) { sidebarChosen == sidebar }
        setGuardedClickListener { choose(sidebar) }
    }

    /** Chooses the sidebar's tab ([sidebar]) or the content's, as a tap on its option does. */
    fun choose(sidebar: Boolean) {
        if (sidebar == sidebarChosen) return
        sidebarChosen = sidebar
        paintOptions()
        onSelect(sidebar)
    }

    private fun paintOptions() {
        options.forEachIndexed { i, o ->
            val on = (i == 1) == sidebarChosen
            o.background = if (on) GradientDrawable().apply { cornerRadius = 1000f * dp; setColor(ctx.theme.primaryColor) } else null
            o.setTextColor(if (on) Color.WHITE else ctx.theme.primaryTextColor)
        }
    }

    /** Pinned at the bottom of the viewport: never ask a parent ScrollView to scroll to its layout position. */
    override fun requestChildRectangleOnScreen(child: View, rectangle: Rect, immediate: Boolean): Boolean = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avail = MeasureSpec.getSize(widthMeasureSpec)
        val height = (56f * dp).roundToInt()
        val inner = (height - 2 * pad).roundToInt()
        // `width: max-content`: each option as wide as the widest needs (they share it equally), with the padding;
        // `min-width: 280px` wins over `max-width: 90%`, as CSS resolves the two.
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        options.forEach { it.measure(unspecified, MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY)) }
        val widest = options.maxOf { it.measuredWidth }
        val maxContent = (options.size * widest + (options.size + 1) * pad).roundToInt()
        val width = max((280f * dp).roundToInt(), if (avail > 0) min(maxContent, (avail * 0.9f).toInt()) else maxContent)
        val each = ((width - (options.size + 1) * pad) / options.size).toInt()
        options.forEach { it.measure(MeasureSpec.makeMeasureSpec(each, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY)) }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var x = pad
        for (o in options) {
            val left = x.roundToInt()
            o.layout(left, pad.roundToInt(), left + o.measuredWidth, pad.roundToInt() + o.measuredHeight)
            x += o.measuredWidth + pad
        }
        // ha-control-select's `display: flex` row: from the right in a right-to-left page.
        mirrorChildren(this)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // The shadow draws past the pill, as CSS draws a box-shadow outside the box.
        (parent as? ViewGroup)?.clipChildren = false
    }

    override fun onDraw(canvas: Canvas) {
        val radius = height / 2f
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        // `box-shadow: rgba(0, 0, 0, 0.3) 0 4px 10px`, only outside the pill. A CSS blur radius is twice the deviation;
        // Android's shadow radius r is a deviation of 0.57735 r + 0.5.
        if (!canvas.isHardwareAccelerated || dev.glassworks.platform.Platform.hasHardwareShapeShadows) {
            canvas.save()
            outside.reset()
            outside.addRoundRect(rect, radius, radius, Path.Direction.CW)
            outside.fillType = Path.FillType.INVERSE_WINDING
            canvas.clipPath(outside)
            val sigma = 10f / 2f * dp
            shadow.color = ctx.theme.plainCardColor
            shadow.setShadowLayer(((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.1f), 0f, 4f * dp, Color.argb(77, 0, 0, 0))
            canvas.drawRoundRect(rect, radius, radius, shadow)
            canvas.restore()
        }
        canvas.drawRoundRect(rect, radius, radius, fill)
    }
}
