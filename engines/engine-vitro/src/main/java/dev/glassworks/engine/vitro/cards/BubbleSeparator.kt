/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.BubbleSubButtons
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bubble Card 3.4.3 separator (`cards/separator`: `create.js`, `styles.css`): optional icon, title, horizontal rule,
 * and sub-buttons. Split from [BubbleCardView] to keep `BubbleCard.kt` under the god-file ratchet.
 */
internal fun BubbleCardView.buildSeparator(ctx: VitroCardContext) {
    // `.bubble-container { height: 40px }`; `.large`: `calc(var(--row-height,44px) * var(--row-size,0.8) +
    // var(--row-gap,8px) * (var(--row-size,0.8) - 1))`.
    val height = if (large) {
        val size = rowSize(BUBBLE_SEPARATOR_ROWS)
        ((rowHeightVar ?: 44f) * size + rowGap * (size - 1f)).coerceAtLeast(0f)
    } else {
        40f
    }
    // With a `sub_button` at all, an empty list too, Bubble adds `.bubble-sub-button-container` after the line, whose
    // own margin (8 px, 14 in two rows) is there even when nothing shows in it (sub-button/create.js).
    val end = when {
        raw.opt("sub_button").let { it !is JSONArray && it !is JSONObject } -> 14f
        subGrid == BubbleSubButtons.Grid.TWO_ROWS -> 28f
        else -> 22f
    }
    val row = object : MirrorLinearLayout(ctx.context) {
        // separator/styles.css: overflow visible. Measure the line at its natural height before
        // centering it in the space the grid gives it, even when that is only half a row.
        private var spill: CardSpill? = null
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val room = resolveSize(measuredHeight, heightMeasureSpec)
            if (measuredHeight > room) {
                (spill ?: CardSpill(this).also { spill = it }).spill()
            } else {
                spill?.unspill()
            }
            setMeasuredDimension(measuredWidth, room)
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // The line's `margin-inline-end: 14px` ([end]), as the row's own end padding: the line is the row's last item, so
        // it lands in the same place, and LinearLayout counts it before it measures the name, as CSS's flex does
        // when it shrinks the name (a 150 px card: 90 px for the name, not 104).
        setPaddingRelative(0, 0, dpx(end), 0)
    }
    val iconSize = look.number(BubbleStyles.ICON, "--mdc-icon-size") ?: 24f
    val inherited = look.paint(BubbleStyles.PLAIN_CONTAINER, "color", ctx.theme.primaryTextColor) ?: ctx.theme.primaryTextColor
    val iconColor = look.paint(BubbleStyles.ICON, "color", inherited) ?: inherited
    val icon = MdiIconView(ctx.context).apply { alpha = look.number(BubbleStyles.ICON, "opacity") ?: 1f }
    if (pinned) row.gravity = Gravity.TOP
    row.addView(icon, LinearLayout.LayoutParams(0, 0).apply { marginStart = dpx(8f) })
    val eid = config.entity
    val parts = BubbleSeparatorTitle(raw, eid)
    val set = look.text(BubbleStyles.NAME, 16f, 600, 1f, inherited)
    val title = if (!parts.hasName) null else (bubbleText(ctx, set) as GeckoCutText).apply {
        pageParagraph = true
        maxLines = 1
        // A flex container clips the text. A pinned title is a block and cuts with an ellipsis.
        clip = !pinned
        if (pinned) ellipsize = android.text.TextUtils.TruncateAt.END
        row.addView(this, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dpx(30f) })
    }
    fun renderTitle(): Float {
        val state = eid?.let { ctx.store[it] }
        // tools/icon.js getIcon: the registry wins over the state's own icon, even before a state arrives.
        val iconName = ownIcon?.trim() ?: eid?.let { HaDisplay.registry[it]?.icon }
            ?: state?.let { MdiIcons.resolveIconName(null, it) }.orEmpty()
        // changeName(context, false) writes plain text. A template that resolves to "" stays blank.
        val label = if (parts.useFriendlyName) state?.attributes?.get("friendly_name") as? String ?: "" else answers[parts.name] ?: parts.name
        val empty = iconName.isEmpty()
        icon.setIcon(iconName.ifEmpty { "mdi:blank" }, iconColor)
        icon.layoutParams = (icon.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (empty) 0 else dpx(iconSize)
            this.height = width
            marginEnd = dpx(if (empty) 8f else 22f)
            if (pinned) topMargin = dpx((36f - iconSize) / 2f)
        }
        if (title != null) {
            title.text = set.show(label, ::separatorLocale)
            if (set.size > 0f) geckoLineBox(ctx, title, set.size, if (pinned) 36f / set.size else 1.6f)
        }
        title?.visibility = if (label.isEmpty()) View.GONE else View.VISIBLE
        return (if (empty) 16f else 30f + iconSize) + (if (label.isEmpty()) 0f else 30f) +
            if (subGrid == BubbleSubButtons.Grid.TWO_ROWS) 20f else 14f
    }
    fun refreshTitle() {
        val inset = renderTitle()
        subLayer?.let { layer ->
            if (layer.least != inset) {
                layer.least = inset
                layer.requestLayout()
            }
        }
        row.requestLayout()
    }
    answers = templates.bind(raw, eid, null, ::refreshTitle)
    val inset = renderTitle()
    // `.bubble-line`: 6 px, 6 px corners, 60% opaque, to 14 px before the end.
    val line = object : View(ctx.context) { override fun hasOverlappingRendering(): Boolean = false }.apply {
        background = GradientDrawable().apply {
            cornerRadius = (look.number(BubbleStyles.LINE, "border-radius") ?: 6f) * ctx.dp
            setColor(look.background(BubbleStyles.LINE) ?: palette.lineColor())
        }
        alpha = look.number(BubbleStyles.LINE, "opacity") ?: 0.6f
    }
    row.addView(line, LinearLayout.LayoutParams(0, dpx(look.number(BubbleStyles.LINE, "height") ?: 6f), 1f).apply { if (pinned) topMargin = dpx(15f) })
    val corner = palette.buttonRadius(rowHeightVar ?: 56f) * ctx.dp
    val containerBg = look.background(BubbleStyles.PLAIN_CONTAINER)
    val containerBorder = look.border(BubbleStyles.PLAIN_CONTAINER, null)
    // `.large .bubble-container` sets `border-radius` at 2-class specificity (base-card/styles.css), so on a large
    // separator a 1-class `.bubble-container { border-radius }` needs `!important`.
    val containerRadius = look.number(BubbleStyles.PLAIN_CONTAINER, "border-radius", inline = large)?.times(ctx.dp) ?: corner
    val clearsShadow = look.clearsShadow(BubbleStyles.PLAIN_CONTAINER)
    val blockView: View = if (subs == null) row else withSubButtons(
        row, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT), subs!!,
        subTop = if (pinned) 0f else null, ownEnd = end, subEnd = end,
        least = inset,
    ).also {
        // cards/separator/create.js defines icon/name/line without iconContainer/nameContainer or .bubble-wrapper.fixed-top,
        // so setCardElementsHidden hides only subButtonContainer and a main slider stays vertically centered (styles.css:462).
        subLayer?.row = null
        subLayer?.sliderTop = null
    }
    val wrapped: View = if (containerBg == null && containerBorder == null) {
        blockView
    } else {
        val bg = BubbleCorners(containerRadius).background(containerBg ?: 0, containerBorder, ctx.dp)
        if (containerBorder == null) {
            blockView.background = bg
            blockView
        } else {
            val bw = containerBorder.widthPx(ctx.dp)
            FrameLayout(ctx.context).apply {
                background = bg
                clipChildren = false
                clipToPadding = false
                setPadding(bw, bw, bw, bw)
                addView(blockView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
        }
    }
    addBlock(wrapped, height, containerRadius, clearsShadow)
    if (eid != null && (parts.useFriendlyName || ownIcon == null)) {
        observeEntity(eid) { refreshTitle() }
    }
    if (subs != null) followSubButtons { null }
}
