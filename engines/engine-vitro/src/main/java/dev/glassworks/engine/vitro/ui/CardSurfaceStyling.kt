/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.MushroomAppearance
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.CardModBorderSides
import dev.glassworks.engine.vitro.theme.CardModClasses
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import kotlin.math.roundToInt

/** One built card surface: its background drawable, whether its corners ask to clip, and each side's border width (px). */
internal class SurfaceAppearance(
    val background: Drawable?,
    val outlineClip: Boolean,
    val borderWidths: IntArray,
    /** The sides the card_mod sets apart. */
    val ownSides: CardModBorderSides? = null,
)

/**
 * Each side's border as the card's card_mod and HA's own `ha-card` rule leave it, device px and colors, left, top,
 * right, bottom; null when the card_mod sets no side apart ([CardModStyle.borderSides]). A side no declaration sets is
 * HA's: [theme]'s width and color, solid. A `none` or `hidden` style is no border (CSS: its width computes to 0); any
 * other draws solid (the checker keeps a card with a dashed one off this path).
 */
internal fun sideBorders(mod: CardModStyle, theme: ResolvedTheme, dp: Float): Pair<IntArray, IntArray>? {
    val sides = mod.borderSides ?: return null
    val widths = IntArray(4)
    val colors = IntArray(4)
    // CSS order (top, right, bottom, left) to the view's (left, top, right, bottom).
    for ((css, view) in intArrayOf(1, 2, 3, 0).withIndex()) {
        val s = sides.sides[css]
        val style = s.style ?: "solid"
        widths[view] = if (style == "none" || style == "hidden") 0 else if (s.initialWidth) (3f * dp).roundToInt() else s.widthDp?.let { CardSurface.borderPx(it, dp) } ?: theme.drawnBorderPx(dp)
        colors[view] = s.color ?: theme.cardBorderColor
    }
    return widths to colors
}

/**
 * The color of `--card-background-color` itself: what Home Assistant gives a menu, a chart's tooltip or a gauge's needle.
 * [ResolvedTheme.cardBackgroundColor] is `--ha-card-background`, a card's own surface, which a theme can make see-through,
 * and a card_mod can set for one card.
 */
internal val ResolvedTheme.plainCardColor: Int get() = solidCardColor ?: color("card-background-color")

internal fun CardModStyle.stylesSurface() = backgroundGradient != null || backgroundLayers != null || backgroundColor != null ||
    borderColor != null || borderWidthDp != null || borderRadiusDp != null || borderRadiusCss != null || borderSides != null

/** Whether two card_mod styles come to the same: a gradient is compared as the layers it was read as. */
internal fun CardModStyle.sameAs(other: CardModStyle): Boolean =
    (backgroundGradient == null || backgroundLayers != null) && (backgroundGradient == null) == (other.backgroundGradient == null) &&
        textColorInherits == other.textColorInherits &&
        fontSizeResets == other.fontSizeResets && fontSizeResetBeatsCard == other.fontSizeResetBeatsCard &&
        copy(backgroundGradient = null) == other.copy(backgroundGradient = null)

/** The border `ha-card` draws where no property sets one: its variable's width, or what the browser makes of one that isn't a length. */
internal val ResolvedTheme.drawnBorderDp: Float get() = cardBorderDrawnDp ?: cardBorderWidthDp

/**
 * [drawnBorderDp] in device px. GeckoView floors a width as it computes one that is written (`snap_as_border_width`, border.rs),
 * `medium` too. The one an invalid value leaves is the property's initial 3 px (`kMediumBorderWidth`, nsStyleStruct.cpp), which
 * no one computes: WebRender rounds it to the nearest px as it paints (`snap_width`, prim_store/borders.rs), so 4.5 is 5.
 */
internal fun ResolvedTheme.drawnBorderPx(dp: Float): Int = if (cardBorderInitial) (drawnBorderDp * dp).roundToInt() else CardSurface.borderPx(drawnBorderDp, dp)

/** True when [sides] ([sideBorders]) are one width and one color all round: one border, drawn as before. */
internal fun uniformBorders(sides: Pair<IntArray, IntArray>): Boolean =
    sides.first.all { it == sides.first[0] } && sides.second.all { it == sides.second[0] }

/** Zeroes corner rounding on a kept background drawable (`stack-in-card` with `keep: { background: true, border_radius: false }`). */
internal fun stripDrawableRadius(drawable: Drawable?) {
    when (drawable) {
        is GradientDrawable -> (drawable.mutate() as GradientDrawable).cornerRadius = 0f
        is CssBackgroundDrawable -> drawable.clearCornerRadius()
        is CardPictureDrawable -> drawable.clearCornerRadius()
        is LayerDrawable -> for (i in 0 until drawable.numberOfLayers) stripDrawableRadius(drawable.getDrawable(i))
    }
}

/**
 * A card's own no-surface reset (`.text-only`, `.no-background`, `.content-only`, `ha-card.hide-background`,
 * `ha-card.--group`), with `border-style: none` spelled out so the border reader cascades width, style and color.
 */
internal const val NO_SURFACE_CSS = "ha-card{background:none;border:none;border-style:none;box-shadow:none}"

/**
 * Places [NO_SURFACE_CSS] in [style] at the card's adopted-sheet specificity so plain `ha-card` rules lose unless
 * `!important` beats it. When [classOnly] is true (a single-class adopted rule like `.text-only` / `.no-background` /
 * `.content-only`, specificity `(0,1,0)`), matched `ha-card.<class>` rules (`(0,1,1)`) still win by specificity; when
 * false (`ha-card.hide-background`, `ha-card.--group`, specificity `(0,1,1)`), only `!important` wins.
 */
internal fun withNoSurfaceCss(style: String?, classOnly: Boolean = true): String? {
    if (style == null) return null
    if (!classOnly) return "$style\n$NO_SURFACE_CSS"
    var split = -1
    ThemeResolver.forEachRule(style) { selector, _, start, _ ->
        if (split < 0 && CardModClasses.CLASS_CARD_SELECTOR in selector) {
            split = style.lastIndexOf('}', start - 1) + 1
        }
    }
    return if (split < 0) "$style\n$NO_SURFACE_CSS"
    else "${style.substring(0, split)}\n$NO_SURFACE_CSS\n${style.substring(split)}"
}

/**
 * Builds the transparent surface for a card held by `stack-in-card` (`keep.background == false`): `background: transparent`
 * inline beats `card_mod`'s normal fill, while `!important` background or border-radius overrides the inline reset, as in CSS.
 * When [keepRadius] is true (`keep.border_radius == true`), the card also keeps its rounded border instead of squaring
 * corners to `0px`. A card whose own style has no border (a text-only Markdown card's `.text-only`) stays without one
 * ([surfaceDropped]) unless `!important` brought one back.
 */
internal fun buildSeamlessSurface(
    mod: CardModStyle,
    theme: ResolvedTheme,
    dp: Float,
    surfaceDropped: Boolean,
    keepRadius: Boolean,
    css: String? = null,
): SurfaceAppearance {
    val effectiveKeepRadius = keepRadius || hasImportantProp(css, "border-radius")
    if (hasImportantProp(css, IMPORTANT_BG_PROPS)) {
        return buildCardModSurface(mod, theme, dp, cardModSurfaceOnly = false, stripRadius = !effectiveKeepRadius)
    }
    val radiusPx = if (effectiveKeepRadius) (mod.borderRadiusDp ?: theme.cardBorderRadiusDp) * dp else 0f
    val sides = if (surfaceDropped) null else sideBorders(mod, theme, dp)
    if (sides != null && !uniformBorders(sides)) {
        val (widths, colors) = sides
        val drawable = HaCardDrawable().apply {
            setColor(Color.TRANSPARENT)
            if (radiusPx > 0f) cornerRadius = radiusPx
            setBorderSides(widths, colors)
        }
        return SurfaceAppearance(drawable, outlineClip = radiusPx > 0f, borderWidths = widths)
    }
    val strokePx = when {
        surfaceDropped -> 0
        sides != null -> sides.first[0]
        else -> mod.borderWidthDp?.let { CardSurface.borderPx(it, dp) } ?: theme.drawnBorderPx(dp)
    }
    val strokeColor = sides?.second?.get(0) ?: mod.borderColor ?: theme.cardBorderColor
    val drawable = if (strokePx > 0 && Color.alpha(strokeColor) > 0) {
        HaCardDrawable().apply {
            setColor(Color.TRANSPARENT)
            if (radiusPx > 0f) cornerRadius = radiusPx
            setStroke(strokePx, strokeColor)
        }
    } else {
        null
    }
    return SurfaceAppearance(
        background = drawable,
        outlineClip = drawable != null && radiusPx > 0f,
        borderWidths = intArrayOf(strokePx, strokePx, strokePx, strokePx),
    )
}

/** What draws the card's border: its surface, or, over gradients, the last of its layers ([buildCardModSurface]). */
internal val CardSurface.borderSurface: HaCardDrawable?
    get() = when (val d = background) {
        is HaCardDrawable -> d
        is LayerDrawable -> d.getDrawable(d.numberOfLayers - 1) as? HaCardDrawable
        else -> null
    }

/** An absolutely positioned child of ha-card extends through the padding up to the inside of the border. */
internal fun CardSurface.coverPadding(child: View) {
    val b = contentInsets
    val lp = child.layoutParams as FrameLayout.LayoutParams
    lp.setMargins(b[0] - paddingLeft, b[1] - paddingTop, b[2] - paddingRight, b[3] - paddingBottom)
    clipToPadding = false
}

/** Outer wrapper holding a card's `card_mod` `margin` inset while exposing [inner] for panel/island routing. */
internal open class MarginCardFrame(context: android.content.Context, val inner: View) : FrameLayout(context)

/** Only a conditional passes its child's box straight through. A stack or another card has its own box. */
internal fun View.outerMarginFrame(visibleOnly: Boolean = true): MarginCardFrame? {
    var item = this
    while (!visibleOnly || item.visibility != View.GONE) {
        if (item !is ConditionalColumn) return item as? MarginCardFrame
        item = item.getChildAt(0) ?: return null
    }
    return null
}

/**
 * [MarginCardFrame] for a card with `height: 100%` in a slot whose height is definite: it's as tall as the slot, margin
 * included, so the margin moves it down and it runs past the slot ([RunsPastSlot]). A stack in a section (`:host { height:
 * 100% }`) has its padding and border, [chrome] px, on top. [anywhere]: a card that isn't only in such slots, so the frame
 * asks as it measures ([HaStack.holdsInDefiniteHeight]).
 */
internal class SlotHeightFrame(context: android.content.Context, inner: View, private val chrome: Int, private val anywhere: Boolean = false) :
    MarginCardFrame(context, inner), SpillsPastEdges, RunsPastSlot {
    private val overrun = SlotOverrun(this)

    /** A masonry column clips what runs past its end, where Home Assistant's page shows it. */
    private val spill by lazy(LazyThreadSafetyMode.NONE) { CardSpill(this) }
    private var spilled = false

    override var runsPastSlotPx = 0
        private set

    init {
        clipChildren = false
        clipToPadding = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fill = (paddingTop != 0 || paddingBottom != 0 || chrome != 0) && (!anywhere || HaStack.holdsInDefiniteHeight(this))
        // Fixed slots already know both dimensions. Auto rows need the natural height including the margins first.
        if (fill && MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        runsPastSlotPx = 0
        if (fill) fillSlot()
        overrun.measured()
        val spills = anywhere && runsPastSlotPx > 0
        if (spills == spilled) return
        spilled = spills
        if (spills) spill.spill() else spill.unspill()
    }

    private fun fillSlot() {
        val width = (measuredWidth - paddingLeft - paddingRight).coerceAtLeast(0)
        if (childCount == 0) return
        val card = getChildAt(0)
        card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(measuredHeight + chrome, MeasureSpec.EXACTLY))
        // A margin below the card moves nothing, and HA's page doesn't scroll on for it.
        runsPastSlotPx = (paddingTop + card.measuredHeight - measuredHeight).coerceAtLeast(0)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        overrun.tell()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        overrun.attached()
    }

    override fun onDetachedFromWindow() {
        overrun.detached()
        super.onDetachedFromWindow()
    }
}

/** These stack hosts have `height: 100%` in a section. Their padding and borders add to that height. */
internal fun sectionStack(type: String, ctx: VitroCardContext) =
    ctx.cardLayout == "grid" && (type == "vertical-stack" || type == "horizontal-stack" || type == "grid")

/** Whether the card's own surface fills a definite slot. A conditional or stack doesn't pass on HA's layout. */
private fun CardConfig.fillsSlot(ctx: VitroCardContext): Boolean = when {
    // Before 2027.1 the alert's block host has no height for its ha-card to resolve 100% against.
    type == "alert" -> HaRelease.has(HaChange.ALERT_GRID_AND_WARNING, ctx.haConfig())
    isFlowCard -> ctx.cardLayout == "grid" || ctx.cardLayout == "panel"
    type == "shopping-list" || type == "custom:mushroom-template-card" -> true
    type in HaGridSize.MUSHROOM_BASE_CARDS -> ctx.cardLayout == "grid" || MushroomAppearance.of(raw).fillContainer
    type == "custom:button-card" -> raw.optBoolean("section_mode", false)
    else -> CardSpecs[type]?.fullHeight == true
}

/** The frame for [card]'s margin in [ctx], with [mod] its card_mod. */
internal fun marginFrame(context: android.content.Context, card: CardConfig, inner: View, mod: CardModStyle, ctx: VitroCardContext): MarginCardFrame {
    if (!sectionStack(card.type, ctx)) {
        // Only an `!important` height of card-mod's own replaces the card's `height: 100%`.
        val ownHeight = mod.heightImportant && mod.fixedHeight != null && mod.fixedHeight != "100%"
        val vertical = mod.marginInsets?.let { it.top != 0f || it.bottom != 0f } == true
        return if (!vertical || ownHeight || mod.positionFixed || !card.fillsSlot(ctx)) MarginCardFrame(context, inner)
        else SlotHeightFrame(context, inner, 0, anywhere = true)
    }
    val pad = mod.paddingInsets?.let { ctx.px(it.top) + ctx.px(it.bottom) } ?: 0
    val border = stackBorders(mod, ctx)
    return SlotHeightFrame(context, inner, pad + border[1] + border[3])
}

/**
 * A stack's own box from its card_mod `:host { }`: its padding, and a fill, a border and corners where it sets them. A stack
 * has none of its own, whatever the theme gives a card.
 */
internal fun applyStackBox(v: android.view.View, mod: CardModStyle, ctx: VitroCardContext) {
    val border = stackBorders(mod, ctx)
    val bordered = border.any { it > 0 }
    if (mod.backgroundColor != null || mod.backgroundLayers != null || bordered) {
        val own = mod.copy(backgroundColor = mod.backgroundColor ?: Color.TRANSPARENT, borderRadiusDp = mod.borderRadiusDp ?: 0f, borderWidthDp = mod.borderWidthDp ?: 0f, borderSides = ownSidesOnly(mod))
        v.background = buildCardModSurface(own, ctx.theme, ctx.dp, cardModSurfaceOnly = false, stripRadius = false).background
    }
    val p = mod.paddingInsets
    if (p != null || bordered) v.setPadding(border[0] + ctx.px(p?.left ?: 0f), border[1] + ctx.px(p?.top ?: 0f), border[2] + ctx.px(p?.right ?: 0f), border[3] + ctx.px(p?.bottom ?: 0f))
}

/** [mod]'s sides for a stack: one no declaration sets has no border, where a card's has the theme's. */
private fun ownSidesOnly(mod: CardModStyle): CardModBorderSides? = mod.borderSides?.let { b ->
    val (top, right, bottom, left) = b.sides.map { it.copy(style = it.style ?: "none") }
    CardModBorderSides(top, right, bottom, left)
}

/** A stack's own borders from its card_mod, device px: left, top, right, bottom. A declaration with a missing variable has none. */
private fun stackBorders(mod: CardModStyle, ctx: VitroCardContext): IntArray =
    sideBorders(mod.copy(borderSides = ownSidesOnly(mod)), ctx.theme, ctx.dp)?.first ?: CardSurface.borderPx(mod.borderWidthDp ?: 0f, ctx.dp).let { w -> IntArray(4) { w } }

/** CSS gradient angle (0 = to top, clockwise) → the nearest of [GradientDrawable]'s eight orientations. */
internal fun orientationFor(angleDeg: Float): GradientDrawable.Orientation {
    val norm = ((angleDeg % 360f) + 360f) % 360f
    return when (Math.round(norm / 45f) % 8) {
        0 -> GradientDrawable.Orientation.BOTTOM_TOP
        1 -> GradientDrawable.Orientation.BL_TR
        2 -> GradientDrawable.Orientation.LEFT_RIGHT
        3 -> GradientDrawable.Orientation.TL_BR
        4 -> GradientDrawable.Orientation.TOP_BOTTOM
        5 -> GradientDrawable.Orientation.TR_BL
        6 -> GradientDrawable.Orientation.RIGHT_LEFT
        else -> GradientDrawable.Orientation.BR_TL
    }
}

/**
 * Builds a restyled card surface from `card_mod` ([mod]) over [theme]. When [stripRadius] is true (`stack-in-card`
 * with `keep.background == true, keep.border_radius == false`), corners stay squared at `0px`.
 */
internal fun buildCardModSurface(
    mod: CardModStyle,
    theme: ResolvedTheme,
    dp: Float,
    cardModSurfaceOnly: Boolean,
    stripRadius: Boolean,
): SurfaceAppearance {
    val radiusPx = if (stripRadius) 0f else (mod.borderRadiusDp ?: theme.cardBorderRadiusDp) * dp
    val sides = sideBorders(mod, theme, dp)
    val sidesApart = sides?.takeUnless(::uniformBorders)
    val strokePx = when {
        sidesApart != null -> 0
        sides != null -> sides.first[0]
        else -> mod.borderWidthDp?.let { CardSurface.borderPx(it, dp) } ?: theme.drawnBorderPx(dp)
    }
    val strokeColor = sides?.second?.get(0) ?: mod.borderColor ?: theme.cardBorderColor
    val anyBorder = strokePx > 0 || (sidesApart != null && sidesApart.first.any { it > 0 })
    fun border(d: HaCardDrawable) {
        if (sidesApart != null) d.setBorderSides(sidesApart.first, sidesApart.second)
        else if (strokePx > 0) d.setStroke(strokePx, strokeColor)
    }
    // Under an island that paints its own ha-card ([cardModSurfaceOnly]), a fill that lets anything through would
    // be painted twice, once here and once in the page: `rgba(0,0,0,0.3)` over a picture or gradient dashboard
    // came out at about 0.51 (#1102). The frame keeps an opaque solid fill (the same either way, and there before
    // the page draws) and leaves any other to the page.
    val shapeLayers = theme.cardBackgroundLayers?.takeIf { mod.backgroundColor == null && mod.backgroundGradient == null && mod.backgroundLayers == null }
    val frameFill = !cardModSurfaceOnly || (mod.backgroundGradient == null && mod.backgroundLayers == null && shapeLayers == null &&
        Color.alpha(mod.backgroundColor ?: theme.cardBackgroundColor) == 0xFF)
    val gradient = mod.backgroundGradient?.takeIf { frameFill }
    val layers = (mod.backgroundLayers ?: shapeLayers)?.takeIf { frameFill }
    // A gradient without a color of its own (`linear-gradient(…)` alone) has nothing under it.
    val themeColor = theme.cardBackgroundLayers?.let { it.color ?: Color.TRANSPARENT } ?: theme.cardBackgroundColor
    val fillColor = if (frameFill) mod.backgroundColor ?: themeColor else Color.TRANSPARENT
    val invisibleSurface = gradient == null && layers == null && Color.alpha(fillColor) == 0 && !anyBorder
    if (invisibleSurface) {
        // Transparent, borderless card (`background: transparent; border: none;`): drop the rounded
        // outline so Android's clipToOutline never clips text at the card's corners.
        return SurfaceAppearance(background = null, outlineClip = false, borderWidths = IntArray(4))
    }
    val background: Drawable = if (layers != null) {
        // Gradients paint like the browser (angle, stop positions, layers), under the card's border.
        LayerDrawable(arrayOf(
            // The layers lie on the card's resolved fill (a `background-color`, the shorthand's own color, or the
            // theme's card color under a lone `background-image`).
            CssBackgroundDrawable(CssBackground(layers.layers, fillColor), dp, radiusPx),
            HaCardDrawable().apply {
                cornerRadius = radiusPx
                setColor(Color.TRANSPARENT)
                border(this)
            },
        ))
    } else {
        (if (gradient != null) HaCardDrawable(orientationFor(gradient.angleDeg), gradient.colors) else HaCardDrawable()).apply {
            if (gradient == null) setColor(fillColor)
            cornerRadius = radiusPx
            border(this)
        }
    }
    val widths = sidesApart?.first ?: intArrayOf(strokePx, strokePx, strokePx, strokePx)
    return SurfaceAppearance(background = background, outlineClip = !stripRadius, borderWidths = widths, ownSides = mod.borderSides)
}

/**
 * HA's `hui-warning` for a card whose entity doesn't exist: hui-error-card as a warning, "Entity not found" for an
 * administrator and the icon alone for anyone else ([filledErrorCard]). The card's background fills it, covering the
 * card's border, with the wash over it.
 */
internal fun entityNotFoundWarning(ctx: VitroCardContext, said: String = HaText.ui("ui.card.common.entity_not_found")): View =
    filledErrorCard(ctx, HaErrorSeverity.WARNING, said, over = ctx.theme.cardBackgroundColor)

/** HA's `--warning-color` in [ctx]'s theme (#ffa600 by default): hui-warning's and hui-warning-element's. */
internal fun haWarningColor(ctx: VitroCardContext): Int = ctx.theme.color(HaErrorSeverity.WARNING.colorVar)
