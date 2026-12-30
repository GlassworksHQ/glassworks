/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.rtlByHand

/** ha-empty-state inside ha-more-info-unavailable. A short phone scrolls the whole column. */
internal class UnavailableView(host: MoreInfoHost) : LinearLayout(host.ctx.context) {
    private val ctx = host.ctx
    private val theme = ctx.theme

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        if (host.bottomSheet) host.fillHeight() else minimumHeight = ctx.px(400f)
        val x = ctx.px(16f)
        val y = ctx.px(32f)
        setPadding(x, y, x, y)
        host.body.addView(this, LayoutParams(MATCH_PARENT, WRAP_CONTENT, if (host.bottomSheet) 1f else 0f).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = minOf(MeasureSpec.getSize(widthMeasureSpec), ctx.px(500f))
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
    }

    fun clear() = removeAllViews()

    private fun add(item: View, w: Int = WRAP_CONTENT, h: Int = WRAP_CONTENT) {
        addView(item, LayoutParams(w, h).apply { if (childCount > 0) topMargin = ctx.px(16f) })
    }

    private fun label(value: String, heading: Boolean = false, secondary: Boolean = false) =
        cssText(ctx, ctx.pageSize(if (heading) PageSize.XL else PageSize.M),
            if (secondary) theme.secondaryTextColor else theme.primaryTextColor,
            ctx.pageWeight(if (heading) PageWeight.MEDIUM else PageWeight.NORMAL)).apply {
            text = value
            gravity = Gravity.CENTER
            cssWrap()
            lineBox(ctx, this, ctx.pageSize(if (heading) PageSize.XL else PageSize.M), if (heading) 1.2f else 1.6f, cumulative = true)
        }

    fun line(value: String) = add(label(value, secondary = true))

    fun message(icon: String, heading: String, description: String) {
        add(MdiIconView(context).apply { setIcon("mdi:$icon", theme.secondaryTextColor) }, ctx.px(64f), ctx.px(64f))
        add(label(heading, heading = true))
        line(description)
    }

    fun action(name: String, accent: Boolean, busy: Boolean = false, tap: () -> Unit) {
        if (name.isEmpty()) return
        add(HaButton(ctx, accent = accent).apply {
            setLabel(name)
            setState(enabled = !busy, loading = busy)
            setOnGuardedClick { if (isAttachedToWindow && isEnabled) tap() }
        }, h = ctx.px(40f))
    }

    fun error(message: String) = add(HaAlert(ctx).apply { bind(message) }, MATCH_PARENT)

    fun details(reasonLabel: String, reason: String?, history: List<Pair<String, String>>) {
        if (reason == null && history.isEmpty()) return
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            val x = ctx.px(16f)
            val y = ctx.px(12f)
            setPadding(x, y, x, y)
            background = GradientDrawable().apply {
                cornerRadius = theme.cardBorderRadiusDp * ctx.dp
                setColor(theme.cardBackgroundColor)
                setStroke(ctx.px(1f), theme.dividerColor)
            }
        }
        if (reason != null) {
            val start = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            card.addView(label(reasonLabel, secondary = true).apply { gravity = start }, MATCH_PARENT, WRAP_CONTENT)
            card.addView(label(reason).apply { gravity = start }, MATCH_PARENT, WRAP_CONTENT)
        }
        for ((key, value) in history) {
            val row = LinearLayout(context)
            val rtl = pageRtl(this)
            val title = label(key, secondary = true).apply { maxWidth = ctx.px(180f) }
            val detail = label(value).apply { gravity = if (rtl) Gravity.LEFT else Gravity.RIGHT }
            val space = LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (rtlByHand(this@UnavailableView)) rightMargin = ctx.px(16f) else leftMargin = ctx.px(16f)
            }
            if (rtlByHand(this)) row.addView(detail, space)
            row.addView(title, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            if (!rtlByHand(this)) row.addView(detail, space)
            card.addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (card.childCount > 0) topMargin = ctx.px(8f) })
        }
        add(card, MATCH_PARENT)
    }
}
