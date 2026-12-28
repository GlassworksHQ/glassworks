/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.ClipsAtBounds
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.InkText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Inter

/**
 * A one-line text cut where GeckoView cuts it ([GeckoCutText]): every one of these is HA's `white-space: nowrap;
 * overflow: hidden; text-overflow: ellipsis` (ha-tile-info.ts:130-138 for the tile-like cards, hui-statistic-card.ts:
 * 454-462 and 477-481), or sets its own lines ([wraps]).
 */
internal fun smallText(ctx: VitroCardContext, cssPx: Float, color: Int, weight: Int = Inter.REGULAR): TextView =
    GeckoCutText(ctx.context).smallStyle(ctx, cssPx, color, weight)

/** [smallText]'s look on any text view: [cssPx] in the theme's scale, one line, ellipsized. */
internal fun <T : TextView> T.smallStyle(ctx: VitroCardContext, cssPx: Float, color: Int, weight: Int = Inter.REGULAR): T =
    apply {
        val sp = ctx.scaledSp(cssPx)
        textSize = sp
        setTextColor(color)
        pageFont(ctx, weight)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

/**
 * A text at [sp]: a [GeckoCutText] when [cut], for an HA element that's `white-space: nowrap; overflow: hidden;
 * text-overflow: ellipsis`, so its one line ends where GeckoView cuts it.
 */
internal fun extLabel(ctx: VitroCardContext, sp: Float, color: Int, weight: Int = Inter.REGULAR, cut: Boolean = false): TextView =
    (if (cut) GeckoCutText(ctx.context) else InkText(ctx.context)).apply { labelStyle(ctx, sp, color, weight) }

/** Like [extLabel], with a CSS size independent of the panel's Android text scale. */
internal fun cssLabel(ctx: VitroCardContext, css: Float, color: Int, weight: Int = Inter.REGULAR, cut: Boolean = false): TextView =
    (if (cut) GeckoCutText(ctx.context) else InkText(ctx.context)).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, css * ctx.theme.fontScale)
        setTextColor(color)
        pageFont(ctx, weight)
        includeFontPadding = false
    }

/** [extLabel]'s look, for a view of another class. */
internal fun TextView.labelStyle(ctx: VitroCardContext, sp: Float, color: Int, weight: Int) {
    textSize = sp
    setTextColor(color)
    pageFont(ctx, weight)
    includeFontPadding = false
}

private fun spToPx(context: Context, sp: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, context.resources.displayMetrics)

/**
 * A text at [sp]: a [GeckoCutText] when [cut], for an HA element that's `white-space: nowrap; overflow: hidden;
 * text-overflow: ellipsis`, so its one line ends where GeckoView cuts it.
 */
internal fun graphLabel(ctx: VitroCardContext, sp: Float, color: Int, weight: Int = Inter.REGULAR, cut: Boolean = false): TextView =
    (if (cut) GeckoCutText(ctx.context) else InkText(ctx.context)).apply {
        textSize = sp
        setTextColor(color)
        pageFont(ctx, weight)
        includeFontPadding = false
    }

internal fun mushroomLabel(ctx: VitroCardContext, sp: Float, color: Int, weight: Int = Inter.REGULAR, cut: Boolean = false): TextView =
    (if (cut) CutNameText(ctx.context) else TextView(ctx.context)).apply {
        val scaled = ctx.scaledSp(sp)
        textSize = scaled
        setTextColor(color)
        pageFont(ctx, weight)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

/** Inter's semibold weight (the variable font takes any weight; core's [Inter] names only up to medium). */
private const val INTER_SEMIBOLD = 600

/**
 * Sets [text] only when it differs from what [this] shows: [TextView.setText] lays the text out again, and asks for a
 * layout up to the root, even when the words are the same.
 */
internal fun TextView.setTextIfChanged(text: CharSequence) {
    if (!TextUtils.equals(this.text, text)) this.text = text
}

internal fun textView(ctx: VitroCardContext, sp: Float, color: Int, weight: Int = Inter.REGULAR): TextView =
    TextView(ctx.context).apply { cssStyle(ctx, sp, color, weight) }

/** [textView]'s look, for a view of another class. */
internal fun TextView.cssStyle(ctx: VitroCardContext, sp: Float, color: Int, weight: Int) {
    val scaled = ctx.scaledSp(sp)
    textSize = scaled
    setTextColor(color)
    pageFont(ctx, weight)
    includeFontPadding = false
}

/** Keep both lines at the CSS origin without a View transform, which would force an outline clip on every tile. */
internal open class TileLabelColumn(context: Context) : LinearLayout(context), ClipsAtBounds {
    override val clipOffsetX: Float get() = startOffsetPx
    override val clipTopPx: Int get() = if (hasVerticalClip) verticalClipTop else 0
    override val clipBottomPx: Int get() = if (hasVerticalClip) verticalClipBottom else height
    var startOffsetPx = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    private var hasVerticalClip = false
    private var verticalClipTop = 0
    private var verticalClipBottom = 0

    /** Clip vertically to GeckoView's snapped `.info` box in this column's coordinates. */
    fun setVerticalClip(top: Int, bottom: Int) {
        if (hasVerticalClip && verticalClipTop == top && verticalClipBottom == bottom) return
        hasVerticalClip = true
        verticalClipTop = top
        verticalClipBottom = bottom
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (startOffsetPx == 0f && clipChildren) return super.dispatchDraw(canvas)
        val save = canvas.save()
        canvas.translate(startOffsetPx, 0f)
        if (!clipChildren) canvas.clipRect(0, clipTopPx, width, clipBottomPx)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }
}

/** [textView] as a [CutNameText]: a one-line text GeckoView cuts at its box when no letter fits before its ellipsis. */
internal fun cutTextView(ctx: VitroCardContext, sp: Float, color: Int, weight: Int): TextView =
    CutNameText(ctx.context).apply {
        val scaled = ctx.scaledSp(sp)
        textSize = scaled
        setTextColor(color)
        pageFont(ctx, weight)
        includeFontPadding = false
    }

/**
 * Keeps this one-line text's height at its own font's, for a CSS line box with a set `line-height`. Android 9 and later
 * grow a line to fit a fallback font's ascent and descent (a Hebrew title in Roboto), and GeckoView doesn't: such a
 * line box is its `line-height` whatever font draws the glyphs (#3033).
 */
internal fun TextView.ownFontLineHeight() {
    if (Platform.hasFallbackLineSpacing) FallbackSpacing.off(this)
}

private object FallbackSpacing {
    @TargetApi(Build.VERSION_CODES.P)
    fun off(tv: TextView) { tv.isFallbackLineSpacing = false }
}

/** Gecko's TextOverflow keeps no character of [tv]'s line in [boxCss]: its first one and the "…" are wider. */
internal fun noLetterFits(tv: TextView, boxCss: Float, dp: Float): Boolean {
    val t = tv.text
    if (t.isEmpty()) return false
    val first = Character.charCount(Character.codePointAt(t, 0))
    return (tv.paint.measureText(t, 0, first) + tv.paint.measureText("\u2026")) / dp > boxCss
}

/**
 * A name in the logbook or mini-media-player. A [GeckoCutText] that, cut bare at its box ([clipCss]: no letter fits before the "…"), says
 * where GeckoView lays each char out ([GeckoBareCut]), so a reader decides a letter on the edge as the page's does: the
 * device run read HA's "Re" of "Reading Lamp" in the 12 px info of a 150 px card, where Android's advances left only "R"
 * with its middle inside.
 */
internal class ClippedNameText(context: Context, private val density: Float) : GeckoCutText(context),
    dev.glassworks.engine.vitro.ui.ExactTextClip {
    /** The box the name is cut bare at, CSS px; null while it isn't. */
    private var clipCss: Float? = null
        set(v) { if (field != v) { field = v; bare = null } }
    private var bare: GeckoBareCut? = null

    /** Its line's own height, px. */
    val textHeight: Int get() = layout?.height ?: height

    /** Preserve the CSS edge before the parent rounds the view width to a device pixel. */
    fun fitName(boxCss: Float) {
        exactBox = boxCss * density
        val bareClip = noLetterFits(this, boxCss, density)
        if (clip != bareClip) {
            clip = bareClip
            if (!clip) ellipsize = TextUtils.TruncateAt.END
        }
        clipCss = if (bareClip) boxCss else null
    }

    override val textShiftPx: Float get() = 0f
    override val clipRightPx: Float? get() = clipCss?.let { it * density }

    override fun drawnX(offset: Int): Float? = bareCut()?.drawnX(offset)

    override fun drawnSpan(offset: Int): Pair<Float, Float>? = bareCut()?.drawnSpan(offset)

    /** The direction [bare] was laid out in: a page that turns right to left (its language changed) lays it out again. */
    private var bareRtl = false

    private fun bareCut(): GeckoBareCut? {
        val box = clipCss ?: return null
        val rtl = dev.glassworks.engine.vitro.ui.pageRtl(this)
        bare?.takeIf { bareRtl == rtl }?.let { return it }
        bareRtl = rtl
        return GeckoBareCut(text, paint, 0, Math.round(box * density), density, rtl, boxRight = box * density).also { bare = it }
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        bare = null
    }
}
