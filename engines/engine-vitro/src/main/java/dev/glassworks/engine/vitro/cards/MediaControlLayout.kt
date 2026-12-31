/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.MeasuresFromOriginY
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext

internal const val PLAYER_PADDING_CSS = 16f

/** `.media-info` in GeckoView, app units (1/60 CSS px): the marquee's 20.16 px line (1210), 4 px, the 22.4 px line (1344). [scale]: `--ha-font-size-m` over its 14 px. */
private fun mediaTitleHeightCss(artist: Boolean, scale: Float): Float {
    val marquee = Math.round(MediaControlCardView.MARQUEE_CSS * scale * 60f) + 240
    val description = if (artist) Math.round(MediaControlCardView.DESCRIPTION_LINE_CSS * scale * 60f) else 0
    return (marquee + description) / 60f
}

/** The name's 14 px strut reaches above the icon by 0.25 device px at 1.5x, but fits inside it at 1x.
 * Measure it once for both the row and the exact height passed to the next card. */
internal class MediaNameRow(name: TextView, dp: Float, val textScale: Float = 1f) : MirrorLinearLayout(name.context), MeasuresFromOriginY {
    val exactLinePx = SpecialRows.haIconLinePx(name.paint, dp)
    private val inset = PLAYER_PADDING_CSS.toDouble() * dp
    private val nameEnd = inset + exactLinePx
    private val titleStart = nameEnd + inset
    var lineHeightPx = 0
        private set
    var insetRemainderPx = 0f
        private set

    /** Both the player's top padding and the padding before the title are 16 CSS px.
     * At 216 dpi each is 21.6 px. Place them as margins before the player measures its children. */
    fun snapInsets(hasLower: Boolean) {
        val fy = ExactOrigin.ofY(this)
        val margins = layoutParams as LayoutParams
        margins.topMargin = ExactOrigin.snap(fy, inset)
        val bottom = ExactOrigin.snap(fy, nameEnd)
        lineHeightPx = bottom - margins.topMargin
        margins.bottomMargin = if (hasLower) ExactOrigin.snap(fy, titleStart) - bottom else 0
        val exact = if (hasLower) inset * 2 else inset
        insetRemainderPx = (exact - margins.topMargin - margins.bottomMargin).toFloat()
    }

    fun titleOffsetPx(offset: Float): Int {
        val fy = ExactOrigin.ofY(this)
        return ExactOrigin.snap(fy, titleStart + offset) - ExactOrigin.snap(fy, titleStart)
    }

    override fun getSuggestedMinimumHeight(): Int = maxOf(super.getSuggestedMinimumHeight(), lineHeightPx)
}

/**
 * Snap the two edges of the title block from the same origin (#2203). At 1.5x and +0.3 px the name rounds
 * up to 37 px but the controls still start after 106 px, so the title and artist take 69 px instead of 70.
 * Measuring the block at that height also places the track and the card bottom in the same pass.
 */
internal class MediaInfoColumn(
    private val name: MediaNameRow, private val description: View, private val dp: Float,
) : LinearLayout(name.context), MeasuresFromOriginY {
    init {
        orientation = VERTICAL
    }

    // .media-info has overflow: hidden. The artist's own box can extend a pixel
    // below this column after snapping, even when children clip to their own bounds.
    override fun dispatchDraw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.clipRect(0, 0, width, height)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(saved)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (name.measuredHeight != name.lineHeightPx || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return
        val height = name.titleOffsetPx(mediaTitleHeightCss(description.visibility == VISIBLE, name.textScale) * dp)
        setMeasuredDimension(measuredWidth, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (description.visibility != VISIBLE || name.measuredHeight != name.lineHeightPx) return
        val artistTop = name.titleOffsetPx(mediaTitleHeightCss(artist = false, name.textScale) * dp)
        description.offsetTopAndBottom(artistTop - description.top)
    }
}

/**
 * A media control card's exact height, device px ([dev.glassworks.engine.vitro.ui.ExactHeight], #3007): its [measured]
 * height less what its whole-px rows round. The name row ([nameRow], at least [nameRowMin]) is [exactLinePx]
 * before snapping. At 1.5x the title block ([mediaInfo], when [titleShown]) is 69.85 px with the artist
 * and 36.25 without. HA's paused player is 240.1 px tall, an off one 86.25 (#2203). NaN with a wrapped name.
 */
internal fun mediaControlExactHeightPx(
    measured: Int, nameRow: Int, nameRowMin: Int, exactLinePx: Float, titleShown: Boolean, mediaInfo: Int, dp: Float, artist: Boolean = true, textScale: Float = 1f,
): Float {
    if (nameRow != nameRowMin) return Float.NaN
    var h = measured - nameRow + exactLinePx
    if (titleShown) {
        h += mediaTitleHeightCss(artist, textScale) * dp - mediaInfo
    }
    return h
}

/**
 * A FrameLayout whose centered children land where GeckoView draws a centered box: on the device px nearest its exact
 * place, a half px going down and right. Android's FrameLayout drops the half: a narrow card's 36 px play icon in its
 * 50 px button sits 10.5 px in at 1.5x, and the device run (2026-12-02, `media-control` at w324) had HA's a px further
 * right and down than Vitro's.
 */
internal class GeckoCenterFrame(context: android.content.Context) : FrameLayout(context) {
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as LayoutParams
            if (lp.gravity != Gravity.CENTER) continue
            val dx = geckoCenter(paddingLeft, width - paddingRight, c.measuredWidth, lp.leftMargin, lp.rightMargin) - c.left
            val dy = geckoCenter(paddingTop, height - paddingBottom, c.measuredHeight, lp.topMargin, lp.bottomMargin) - c.top
            if (dx != 0) c.offsetLeftAndRight(dx)
            if (dy != 0) c.offsetTopAndBottom(dy)
        }
    }
}

/**
 * A horizontal LinearLayout whose children are centered on its height as GeckoView centers flex items
 * (`align-items: center`): a 40 px button in a narrow card's 50 px row is 7.5 px down at 1.5x, drawn at 8, where
 * `Gravity.CENTER_VERTICAL` puts it at 7.
 */
internal class GeckoCenterRow(context: android.content.Context) : LinearLayout(context) {
    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as android.view.ViewGroup.MarginLayoutParams
            val dy = geckoCenter(paddingTop, height - paddingBottom, c.measuredHeight, lp.topMargin, lp.bottomMargin) - c.top
            if (dy != 0) c.offsetTopAndBottom(dy)
        }
    }
}

/**
 * Where a box [size] px long goes centered between [from] and [to], rounded as GeckoView snaps it (half up). A box with
 * margins is centered with them, its margin box ([before] and [after]), and sits [before] in from that.
 */
internal fun geckoCenter(from: Int, to: Int, size: Int, before: Int = 0, after: Int = 0): Int =
    from + before + Math.round((to - from - size - before - after) / 2f)

internal fun VitroCardContext.playerAccent() = colorOverride("accent-color") ?: theme.accentColor

/** Speaker count, with its own accent colors even when the player uses artwork colors. */
internal fun TextView.showGroupCount(ctx: VitroCardContext, count: Int): TextView = apply {
    text = count.toString()
    gravity = Gravity.CENTER
    minWidth = ctx.px(16f)
    setPadding(ctx.px(4f), 0, ctx.px(4f), 0)
    val fill = android.graphics.drawable.GradientDrawable().apply { cornerRadius = ctx.px(10f).toFloat() }
    background = fill
    fun paintBadge() {
        setTextColor(ctx.componentInk("text-accent-color") ?: ctx.liveColor("text-primary-color"))
        fill.setColor(ctx.playerAccent())
    }
    paintBadge()
    ctx.onColors(this) { paintBadge() }
}
