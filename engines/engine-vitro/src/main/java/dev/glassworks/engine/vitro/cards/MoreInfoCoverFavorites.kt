/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.inlineLeft
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import kotlin.math.min

/** The cover dialog's `ha-icon-button-group` ([HaIconToggleGroup]): position, then tilt. */
internal class CoverModeGroup(ctx: VitroCardContext) : HaIconToggleGroup<CoverMode>(ctx, listOf(
    Triple("mdi:arrow-up-down", HaText.ui("ui.card.cover.position"), CoverMode.POSITION),
    Triple("mdi:angle-acute", HaText.ui("ui.card.cover.tilt_position"), CoverMode.TILT),
))

/**
 * `ha-more-info-favorites` of `ha-more-info-cover-favorite-positions`: 72 × 36 px pill buttons ("25%", 14 px / 500),
 * 16 px apart, wrapped and centred; the one the cover is at in `--state-cover-active-color` (at 20 %). A tap sets the
 * value; a hold is [onHold]'s (HA's edit mode, for an admin).
 */
internal class CoverFavoritesView(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    var onApply: ((Double) -> Unit)? = null
    var onHold: (() -> Unit?)? = null
    var values: List<Double> = emptyList()
        private set
    private var mode = CoverMode.POSITION

    fun bind(favorites: List<Double>, current: Double?, disabled: Boolean, mode: CoverMode) {
        this.mode = mode
        if (favorites != values) {
            values = favorites
            removeAllViews()
            favorites.forEach { addView(pill(it)) }
        }
        val active = ctx.theme.activeColor("cover")
        for (i in 0 until childCount) {
            val v = values[i]
            val pill = getChildAt(i) as TextView
            val on = current != null && current == v
            // Its fill, a positioned `::before`, paints over the bare text too (#4466).
            val tint = if (on && !disabled) active else disabledColor(ctx)
            (pill.background as GradientDrawable).setColor(CardSurface.withAlpha(tint, 0.2f))
            pill.isEnabled = !disabled
            pill.setTextColor(ButtonCardColors.mixColors(if (disabled) ctx.theme.disabledTextColor else ctx.theme.primaryTextColor, tint, 20f))
            pill.contentDescription = HaText.ui(
                if (mode == CoverMode.TILT) "ui.dialogs.more_info_control.cover.favorite_tilt_position.set"
                else "ui.dialogs.more_info_control.cover.favorite_position.set",
                "value" to "${MoreInfoCoverView.jsNumber(v)}%",
            )
        }
    }

    private fun pill(v: Double): TextView = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
        // `${favorite}%`: JavaScript's number, a fraction kept ("33.5%").
        text = "${MoreInfoCoverView.jsNumber(v)}%"
        maxLines = 1
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { cornerRadius = 18f * ctx.dp }
        isClickable = true
        isFocusable = true
        applyHaRipple(this, 18f * ctx.dp, ctx.theme.dark)
        setOnGuardedClick { onApply?.invoke(v) }
        setOnGuardedLongClick {
            // No hold for anyone else: a long press is a tap, as HA's action handler without a hold.
            if (onHold?.invoke() == null) onApply?.invoke(v)
            true
        }
    }

    private val itemW get() = ctx.px(72f)
    private val itemH get() = ctx.px(36f)
    private val gap get() = ctx.px(16f)

    /** The rows: as many 72 px items as fit with 16 px gaps. */
    private fun perRow(width: Int): Int = maxOf(1, (min(width, ctx.px(384f)) + gap) / (itemW + gap))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        for (i in 0 until childCount) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(itemW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(itemH, MeasureSpec.EXACTLY))
        }
        val rows = if (childCount == 0) 0 else (childCount + perRow(width) - 1) / perRow(width)
        setMeasuredDimension(width, if (rows == 0) 0 else rows * itemH + (rows - 1) * gap)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val n = perRow(width)
        val rtl = pageRtl(this)
        var i = 0
        var y = 0
        while (i < childCount) {
            val count = min(n, childCount - i)
            val rowW = count * itemW + (count - 1) * gap
            var x = (width - rowW) / 2
            for (k in 0 until count) {
                val left = inlineLeft(rtl, width, x, itemW)
                getChildAt(i + k).layout(left, y, left + itemW, y + itemH)
                x += itemW + gap
            }
            i += count
            y += itemH + gap
        }
    }
}
