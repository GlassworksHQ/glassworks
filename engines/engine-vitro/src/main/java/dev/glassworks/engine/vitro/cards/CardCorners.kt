/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.UnreadCss
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.CardShape
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * The corners a theme or a `card_mod` gives a card's icon, picture and features: each variable read once, when something is
 * first drawn with it, and again only when an answer of the card's `card_mod` template changes it ([takeCorners]). So what
 * draws with them asks each time ([featureCorners]), and never keeps one.
 */
internal class CardCorners {
    private class Read(val value: String?, val corners: CssCorners?)

    private val read = arrayOfNulls<Read>(NAMES.size)

    /** What the card's own template answered, and what one of a card around it did. */
    private var own: Map<String, String> = emptyMap()
    private var around: Map<String, String> = emptyMap()

    /** Whether the card's `card_mod` is a template that may set one ([waits]): only such a card's answers are taken. */
    var templated = false

    /** The variable at [i] of [NAMES], or null for HA's own: nothing sets it, or only a browser can read it, which the log says once. */
    fun of(ctx: VitroCardContext, i: Int): CssCorners? = (read[i] ?: read(ctx, i).also { read[i] = it }).corners

    private fun value(ctx: VitroCardContext, i: Int): String? = NAMES[i].let { ctx.cssVar(it, own[it] ?: around[it]) }

    private fun read(ctx: VitroCardContext, i: Int): Read {
        val value = value(ctx, i) ?: return Read(null, null)
        val corners = CssCorners.parse(value, CssLength.HA_ROOT_FONT_PX * ctx.theme.fontScale)
        if (corners == null) UnreadCss.note(NAMES[i], value)
        return Read(value, corners)
    }

    /** Takes the template's answer. False when it says nothing new. */
    fun answer(answer: Map<String, String>): Boolean = (own != answer).also { own = answer }

    /** For a card in [card]: the answers around it now, where nothing between the two sets the variable. */
    fun inherit(card: CardScope, vars: Map<String, String>) {
        val from = card.corners
        if (from.own.isEmpty() && from.around.isEmpty() && around.isEmpty()) return
        around = (from.around + from.own).filterKeys { vars[it] == card.cardVars[it] }
    }

    /** Whether a variable that something was drawn with has another value now. */
    fun changed(ctx: VitroCardContext): Boolean {
        var changed = false
        for (i in read.indices) {
            val before = read[i] ?: continue
            if (before.value == value(ctx, i)) continue
            read[i] = null
            changed = true
        }
        return changed
    }

    companion object {
        const val ICON = 0
        const val FEATURES = 1
        const val PICTURE = 2
        val NAMES = listOf("ha-tile-icon-border-radius", "ha-card-features-border-radius", "ha-picture-border-radius")

        /** Whether [style], a `card_mod` as written, is a template that may set one of [NAMES]. */
        fun waits(style: String?): Boolean = style != null && ("{{" in style || "{%" in style) && NAMES.any { it in style }
    }
}

/** `--ha-card-features-border-radius`: the corners of a card feature's controls, HA's 12 px without one. */
internal fun VitroCardContext.featureCorners(): CssCorners = scope.corners.of(this, CardCorners.FEATURES) ?: LARGE

/** `--ha-tile-icon-border-radius`: the shape behind a tile's icon, and its picture; null for HA's circle. */
internal fun VitroCardContext.tileIconCorners(): CssCorners? = scope.corners.of(this, CardCorners.ICON)

/** A tile's picture without the icon's variable: `--ha-picture-border-radius`, 12 px, since 2026.11; round before. */
internal fun VitroCardContext.tilePictureCorners(): CssCorners =
    if (HaRelease.has(HaChange.STATE_BADGE_PICTURE_CORNERS, haConfig())) scope.corners.of(this, CardCorners.PICTURE) ?: LARGE else PILL

/** `--ha-border-radius-lg` and `--ha-border-radius-pill`. */
private val LARGE = CssCorners.of(12f)
private val PILL = CssCorners.of(9999f)

/** A shape to fill with the corners [of] gives: null for a circle. It follows them, and its own size. */
internal class CornerShape(private val dp: Float, private val of: () -> CssCorners?) : GradientDrawable() {
    private var shown: CssCorners? = LARGE
    private var width = 0
    private var height = 0

    init {
        follow(first = true)
    }

    fun follow(first: Boolean = false) {
        val c = of()
        val b = bounds
        val same = !first && c === shown
        if (same && (c == null || c.even != null || b.width() == width && b.height() == height)) return
        shown = c
        width = b.width()
        height = b.height()
        if (!same) shape = if (c == null) OVAL else RECTANGLE
        val r = c?.even
        if (r != null) cornerRadius = r * dp else if (c != null) cornerRadii = c.radii(width.toFloat(), height.toFloat(), dp)
    }

    override fun onBoundsChange(r: Rect) {
        super.onBoundsChange(r)
        follow()
    }

    override fun getOutline(outline: Outline) {
        follow()
        super.getOutline(outline)
    }

    override fun draw(canvas: Canvas) {
        follow()
        super.draw(canvas)
    }
}

/** The shape of a card feature's control. */
internal fun VitroCardContext.featureShape(): GradientDrawable = CornerShape(dp) { featureCorners() }

/** The shape of `ha-control-switch`'s knob: `calc(var(--control-switch-border-radius) - 0px)`. */
internal fun VitroCardContext.featureKnobShape(): GradientDrawable = CornerShape(dp) { featureCorners().alone() }

/** [applyHaRipple] for a card feature's control, in its corners. */
internal fun View.featureRipple(ctx: VitroCardContext) = applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark) { ctx.featureCorners() }

/**
 * An answer of this card's `card_mod` template, [own] as its [css] sets them: what is drawn with a corner variable that changed
 * is drawn again, here and in the cards inside. Nothing is built or measured again: corners take no room.
 */
internal fun CardSurface.takeCorners(own: Map<String, String>, css: String) {
    val corners = cardScope.corners
    if (!corners.templated || !corners.answer(CardShape.settled(own, CardCorners.NAMES) { css })) return
    follow(this, cardScope, corners.changed(surfaceContext))
}

private fun follow(v: View, around: CardScope, changed: Boolean) {
    var scope = around
    var redraw = changed
    if (v is CardSurface && v.cardScope.corners !== around.corners) {
        scope = v.cardScope
        scope.corners.inherit(around, scope.cardVars)
        redraw = scope.corners.changed(v.surfaceContext)
    }
    if (redraw) {
        (v.background as? CornerShape)?.follow()
        (v.foreground as? HaRipple)?.renew()
        v.invalidateOutline()
        v.invalidate()
    }
    if (v is ViewGroup) for (i in 0 until v.childCount) follow(v.getChildAt(i), scope, redraw)
}
