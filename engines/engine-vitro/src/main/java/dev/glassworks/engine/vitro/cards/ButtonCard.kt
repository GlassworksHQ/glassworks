/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.actionOr
import dev.glassworks.engine.vitro.model.defaultOn
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactTextClip
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.ui.Inter
import kotlin.math.ceil
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.HaStack
import dev.glassworks.engine.vitro.ui.LaysOutInDefiniteHeight

/**
 * Native HA `button` card (`hui-button-card`, frontend 20261125.1), at its CSS: `ha-card` a flex column, centered,
 * `padding: 4% 0` (of the card's width); `ha-state-icon` 40% of the content width, its height the line it sits on
 * (or `icon_height`), at most 80% of the content height; the name 8 px under it (`--ha-font-size-l` on
 * `--ha-line-height-condensed`), then, with `show_state`, the state (`0.9rem`, `--secondary-text-color`). The icon
 * takes `--state-color` (`_computeColor`: `color`, or the state's color; `state_color: false` is `color: none`).
 *
 * GeckoView lays that column out in fractions of a device px and rounds only where it draws. [Column] does the same,
 * so a 120 px card 324 px wide gets HA's 111.3 px icon at 14 px, not the 112 px a whole-px padding gives.
 */
class ButtonCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx), LaysOutInDefiniteHeight, ExactHeight {
    private val icon = MdiIconView(ctx.context)

    /** `--ha-font-size-l`: the card's font, and the name's. */
    private val namePx = ctx.pageSize(PageSize.L)

    // The name and the state are spans in HA's column: a long one wraps onto more lines ("Kitchen / Pendant"),
    // each a 1.2 line box, and the card grows with them where its height isn't fixed (masonry). They wrap as CSS's
    // `white-space: normal` does, greedily and only where a line may break: a word wider than the card stays whole
    // ([Column.spanWidth]).
    private val label = SpanText(ctx, namePx, ctx.cardInk)
    private val state = SpanText(ctx, STATE_PX, ctx.secondaryInk)

    /** Each span's line box, device px: how far it reaches above the baseline, and its height. */
    private val labelLine = FloatArray(2)
    private val stateLine = FloatArray(2)

    private val showName = config.raw.defaultOn("show_name")
    private val showState = config.raw.optBoolean("show_state", false)
    private val showIcon = config.raw.defaultOn("show_icon")

    /**
     * `setConfig`'s `color: config.color ?? (config.state_color === false ? "none" : undefined)`: `none` takes
     * `--state-color` off (the icon stays `--state-icon-color`), and an empty one is no color at all.
     */
    private val colorOption: String? = config.raw.opt("color").let { c ->
        when {
            c != null && c != JSONObject.NULL -> c.toString()
            config.raw.opt("state_color") == false -> "none"
            else -> null
        }
    }

    /** `icon_height` as a CSS length (`px`, `em`, `rem`, `%`, or `0`). A value CSS rejects sets none. */
    private val iconHeightSpec: CssLength.Value? = CssLength.parse(
        config.raw.text("icon_height"),
        allowNegative = false,
        allowPercent = true,
    )

    /**
     * `ha-state-icon` draws nothing: no `icon` and no entity (`render` returns `nothing`). It stays in the column, 0 px
     * tall (or `icon_height` tall), so the name keeps its 8 px margin under it.
     */
    private var iconEmpty = false

    /** A card-mod `padding` on `ha-card`, which replaces the card's own `4% 0`. */
    private var modPadding = false

    private val col = Column()

    /**
     * The card's own height as GeckoView lays it out ([ExactHeight], #3503): its borders, its padding and what it shows, from
     * its cell's exact width. NaN where that width isn't known, and with a card_mod padding. A slot that makes the card
     * taller is a px or more off it, which [ExactHeight.of] leaves out.
     */
    override val exactHeightPx: Float
        get() = if (modPadding) Float.NaN else contentInsets.let { it[1] + it[3] } + col.exactHeight

    /** The card's exact width, device px, when it's [w] px wide in a cell whose exact width is known; else NaN. */
    private fun exactWidth(w: Int): Float =
        (ExactOrigin.exactWidthOf(this, w)?.takeIf { ExactOrigin.knowsWidth(this) } ?: GridCardLayout.knownWidth(this)?.takeIf { kotlin.math.abs(it - w) < 1f })
            ?: Float.NaN

    init {
        if (showIcon) col.addView(icon)
        if (showName) col.addView(label)
        if (showState) col.addView(state)
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))

        val eid = config.entity
        ctx.onColors(this) {
            label.setTextColor(ctx.cardInk)
            state.setTextColor(ctx.secondaryInk)
            if (showIcon) icon.tintColor = iconColor(eid?.let { ctx.store[it] })
        }
        // hui-button-card: `tap_action` defaults to toggle for HA's DOMAINS_TOGGLE, else more-info (a lock, a cover,
        // a script or a siren opens More Info and never runs on a tap nobody configured).
        val tap = config.raw.actionOr("tap_action", ActionConfig.defaultTap(eid))
        isClickable = true
        setGuardedClickListener { ctx.performAction(tap, eid) }
        // `hold_action` is more-info with or without an entity, so a long press never runs the tap (#3663).
        val hold = config.raw.actionOr("hold_action", "more-info")
        val doubleTap = ActionConfig.doubleTap(config.raw)
        bindHoldAction(hold, eid)
        bindDoubleTapAction(doubleTap, eid)
        // `ha-ripple` draws only on a press, a hover or a keyboard focus, never at rest.
        applyCardRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark) { cardRipple(pressColor(eid?.let { ctx.store[it] })) }
        if (eid != null) {
            observe(eid) { s ->
                // hui-button-card: `entity && !stateObj` renders hui-warning instead of the button.
                if (showEntityNotFound(eid, s)) {
                    // The warning names itself: no name of the entity that's gone stays on the card.
                    contentDescription = null
                    return@observe
                }
                icon.setIcon(MdiIcons.resolveIconName(config.icon, s), iconColor(s))
                val name = config.name(s) ?: s?.displayName ?: eid
                label.line(name, namePx, NAME_LINE, labelLine)
                // `show_state && stateObj`: no state, no span.
                state.line(s?.plainState().orEmpty(), STATE_PX, STATE_LINE, stateLine)
                // hui-button-card's `aria-label` is the name, drawn or not (`show_name: false`). An empty name
                // (`name: ""`, `name: []`) draws nothing, but the button keeps the entity's name for TalkBack.
                contentDescription = when {
                    name.isEmpty() -> s?.displayName ?: eid
                    !showName -> name
                    else -> null
                }
            }
        } else {
            // No entity: `ha-state-icon` shows the card's `icon`, and without one nothing at all.
            val iconName = config.icon?.takeIf { it.isNotBlank() }
            if (iconName != null) icon.setIcon(iconName, iconColor(null)) else iconEmpty = true
            val name = config.name(null).orEmpty()
            label.line(name, namePx, NAME_LINE, labelLine)
            nameWithoutEntity(name, iconName, listOfNotNull(tap, hold, doubleTap))
        }
    }

    /**
     * TalkBack's name for a button with no entity: its `name` (HA's `aria-label`, drawn or not), else the words of the
     * icon it shows. HA's page names neither (an empty `aria-label`, an icon with no title). With no name and no icon
     * the card draws nothing, and when its tap, hold and double tap all do nothing or only say in a toast what they
     * lack ([idleWithoutEntity]), it's left out of TalkBack and keyboard focus, as a blank space on the page, and still
     * takes a touch.
     */
    private fun nameWithoutEntity(name: String, iconName: String?, actions: List<ActionConfig>) {
        val spoken = name.ifEmpty { VitroAccess.iconWords(iconName) }
        contentDescription = spoken.takeIf { it.isNotEmpty() && !(showName && name.isNotEmpty()) }
        if (spoken.isEmpty() && actions.all { it.idleWithoutEntity() }) {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            isFocusable = false
        }
    }

    /**
     * HA's `handleAction` (frontend 20261125.1) on a card with no entity, where this action does nothing or only shows
     * a toast: `none`; `toggle` (`no_entity_toggle`); `more-info` with no `entity` of its own; `navigate` with no
     * `navigation_path`; `url` with no `url_path`; `perform-action` / `call-service` with no action. A `confirmation`
     * asks first, whatever follows, so an action with one isn't idle.
     */
    private fun ActionConfig.idleWithoutEntity(): Boolean {
        if (confirmation != null && action != "none") return false
        return when (action) {
            // "": a map or a text with no `action`, which handleAction has no case for.
            "", "none", "toggle" -> true
            "more-info" -> entity == null
            "navigate" -> navigationPath.isNullOrEmpty()
            "url" -> urlPath.isNullOrEmpty()
            "perform-action", "call-service" -> service.isNullOrEmpty()
            else -> false
        }
    }

    /**
     * The icon's color: `color: var(--state-color)`, which `_computeColor` sets unless `color` is `none`, else the
     * card's `--state-icon-color`. A `color` applies while the entity is active (or when there's none); otherwise the
     * state's own color, `rgb_color` before `hvac_action`. `iconColorCSS`'s `[data-state="unavailable"]` rule
     * outranks all of them, and `stateColorBrightness`'s filter dims the result by the light's brightness.
     */
    private fun iconColor(s: EntityState?, dimmed: Boolean = true): Int {
        val c = colorOption
        val base = when {
            s?.state == "unavailable" -> HaStateColor.of(ctx, s) ?: ctx.iconInk
            c == "none" -> ctx.iconInk
            !c.isNullOrEmpty() ->
                if (s == null || HaStateActive.of(s)) {
                    // A `--state-color` that isn't a color leaves `color` to inherit: the card's text color.
                    HaStateColor.cssColor(ctx, c) ?: ctx.cardInk
                } else {
                    ctx.iconInk
                }
            else -> HaStateColor.icon(ctx, s, hvacOverRgb = false)
        }
        return if (s != null && dimmed) stateColorBrightness(s, base) else base
    }

    /** `--ha-ripple-color: var(--state-color)`: `_computeColor`'s color, or `ha-ripple`'s own where it gives none. */
    private fun pressColor(s: EntityState?): Int {
        val c = colorOption
        val none = if (c.isNullOrEmpty()) s == null else c == "none" || s != null && !HaStateActive.of(s)
        return if (none) ctx.secondaryInk else iconColor(s, dimmed = false)
    }

    /**
     * [text] on CSS line boxes of [lineHeight] times [sizeCss], each reaching as far above its baseline as GeckoView
     * puts it ([CssLineBoxSpan.geckoAbove]); [into] gets that and the line's height, unrounded.
     */
    private fun TextView.line(text: String, sizeCss: Float, lineHeight: Float, into: FloatArray) {
        val total = lineHeight * sizeCss * ctx.dp * ctx.theme.fontScale
        val fm = paint.fontMetrics
        val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, textSize, total)
        into[0] = above
        into[1] = total
        if (this.text is android.text.Spanned && TextUtils.equals(this.text, text)) return
        val sb = android.text.SpannableString(text)
        sb.setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, total - above)), 0, sb.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        setText(sb)
    }

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        val has = mod.paddingInsets != null || mod.paddingDp != null
        if (has != modPadding) {
            modPadding = has
            col.requestLayout()
        }
    }

    // The column has no view padding of its own to clear: card-mod's padding is the surface's ([onCardModApplied]).
    override fun clearDefaultInnerPadding() = Unit

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val spec = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) {
            widthMeasureSpec
        } else {
            MeasureSpec.makeMeasureSpec(resolveSize(preferredWidthPx(), widthMeasureSpec), MeasureSpec.EXACTLY)
        }
        val w = MeasureSpec.getSize(spec)
        // `padding: 4% 0` is a share of the card's own width (its containing block's), kept unrounded.
        col.pad = if (modPadding) 0f else 0.04f * w
        col.exactCardWidth = exactWidth(w)
        col.contentHeight = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            (MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom).coerceAtLeast(0)
        } else {
            -1
        }
        super.measureCard(spec, heightMeasureSpec)
    }

    /**
     * CSS `max-content` width for sidebar flex sizing (`hui-sidebar-view` `#main` / `#sidebar`, `flex-basis: auto`,
     * #4360). `ha-card` is a centered flex column over the icon, name and state:
     * - `ha-state-icon` sets `width: 40%; --mdc-icon-size: 100%` over `<svg viewBox="0 0 24 24">`. Without a definite
     *   `icon_height` (unset or `%`), CSS Images 3 §5.3 gives the replaced `<svg>` its 300 px default object width;
     *   with a definite `icon_height`, the 1:1 viewBox gives that width; when hidden or empty, it contributes 0.
     * - The name and state spans contribute their unwrapped single-line widths.
     */
    private fun preferredWidthPx(): Int {
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val iconW = when {
            !showIcon || iconEmpty -> 0f
            iconHeightSpec != null && !iconHeightSpec.isPercent ->
                iconHeightSpec.toDp(emFontDp = namePx * ctx.theme.fontScale) * ctx.dp
            else -> 300f * ctx.dp
        }
        val nameW = if (showName && label.text.isNotEmpty()) {
            label.measure(unspecified, unspecified)
            label.measuredWidth.toFloat()
        } else {
            0f
        }
        val stateW = if (showState && state.text.isNotEmpty()) {
            state.measure(unspecified, unspecified)
            state.measuredWidth.toFloat()
        } else {
            0f
        }
        val contentW = kotlin.math.ceil(maxOf(iconW, nameW, stateW).toDouble()).toInt()
        return maxOf(suggestedMinimumWidth, paddingLeft + paddingRight + contentW)
    }

    /**
     * `ha-card`'s flex column inside its border: the icon, the name and the state, centered as a block in the card's
     * height (spilling evenly above and below when taller, clipped at the padding edge as `overflow: hidden` does),
     * every position kept in fractions and rounded once.
     */
    private inner class Column : ViewGroup(ctx.context) {
        /** The CSS padding above and below, device px. */
        var pad = 0f

        /** The height inside the border when the card's height is fixed (a sections grid), else -1 (masonry). */
        var contentHeight = -1

        /** The card's exact width, borders and all, device px; NaN when it isn't known. */
        var exactCardWidth = Float.NaN

        /** How tall the column is by itself at [exactCardWidth], its padding with it, as the last measure showed it; NaN without one. */
        var exactHeight = Float.NaN
            private set

        /** Where the name's and the state's line boxes start, and the glyph's top and size, device px. */
        private var labelTop = 0f
        private var stateTop = 0f
        private var glyphTop = 0f
        private var glyphSize = 0f

        /** The svg's box where `max-height` cuts it and it's still taller than wide, else 0 tall. */
        private var svgTop = 0f
        private var svgHeight = 0f

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val given = contentHeight >= 0
            // In HA's stack its own height is definite all the same: `max-height: 80%` cuts the icon, and the card stays as tall.
            val fixed = given || HaStack.holdsInDefiniteHeight(this@ButtonCardView)
            val exactWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
            // An empty span (`name: ""`) is a flex item with no line box: 0 px tall.
            fun TextView.measureSpan() = measure(
                MeasureSpec.makeMeasureSpec(spanWidth(this, width), MeasureSpec.EXACTLY),
                if (text.isEmpty()) MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            // `ha-state-icon + span { margin-top: 8px }`: the name, an empty one too, under a shown icon.
            val nameGap = if (showName && showIcon) 8f * ctx.dp else 0f
            var nameH = 0f
            var stateH = 0f
            if (showName) {
                label.measureSpan()
                nameH = spanHeight(label, labelLine)
            }
            if (showState) {
                state.measureSpan()
                stateH = spanHeight(state, stateLine)
            }
            val iconWidth = 0.4f * width
            val fixedIh: Float? = iconHeightSpec?.takeIf { !it.isPercent }
                ?.toDp(emFontDp = namePx * ctx.theme.fontScale)
                ?.times(ctx.dp)
            // The icon's intrinsic height: `icon_height` when non-percentage, else the line its svg sits on.
            val intrinsicIcon = if (!showIcon) 0f else fixedIh ?: if (iconEmpty) 0f else iconLine(iconWidth)[1]
            exactHeight = exactHeight(fixedIh, nameGap + nameH + stateH)
            // A grid card's row as tall as this card alone is its unrounded height in HA, 32.2 px where the view has 32 (or
            // 33, by where the row falls).
            val own = 2 * pad + intrinsicIcon + nameGap + nameH + stateH
            val height = if (!given || kotlin.math.abs(own - contentHeight) < 1f && inGridCard()) own else contentHeight.toFloat()
            // A content box can't be less than nothing: padding past the height leaves it 0.
            val content = if (fixed) (height - 2 * pad).coerceAtLeast(0f) else 0f
            // Percentage `icon_height` resolves against a definite content box; without one, CSS treats it as `auto`.
            val ih: Float? = fixedIh ?: if (fixed && iconHeightSpec?.isPercent == true) {
                iconHeightSpec.toDp(percentBasisDp = content)
            } else {
                null
            }
            val ownIcon = if (!showIcon) 0f else ih ?: if (iconEmpty) 0f else iconLine(iconWidth)[1]
            var total = 0f
            if (showIcon) {
                // `max-height: 80%` of a definite content box; straight in masonry the height isn't, so it doesn't apply there.
                val box = if (iconEmpty && ih == null) 0f else minOf(ownIcon, if (fixed) 0.8f * content else Float.MAX_VALUE)
                // The svg box is `--mdc-icon-size: 100%` of `ha-state-icon`. With `icon_height`, that height is set and
                // the svg fills it; without, the svg is as tall as it is wide and the line it sits on is the height.
                val svg = if (ih != null) box else minOf(iconWidth, box)
                // The glyph is the svg's 24 px view box, fit in the svg box and centered in it.
                glyphSize = if (iconEmpty) 0f else minOf(iconWidth, svg)
                // The height-limited SVG at 1x keeps its fractional viewBox scale inside the snapped
                // viewport. Resolve both percentages before rounding the view that contains it.
                icon.glyphPx = if (ctx.dp == 1f && ih == null && !iconEmpty && box < iconWidth) {
                    val inset = if (modPadding || exactCardWidth.isNaN()) pad else share(exactCardWidth, 0.04)
                    share((height - 2 * inset).coerceAtLeast(0f), 0.8)
                } else 0f
                glyphTop = iconLine(svg)[0] + (svg - glyphSize) / 2f
                // Cut by that max, the svg is `height: 100%` of the box: a narrow icon's is taller than it's wide, its glyph
                // in the middle. The face's own x-height, 12.68 px at 1.5x, as whole px (13) land it on another device px.
                svgHeight = if (ih == null && box < ownIcon && box > iconWidth) box else 0f
                svgTop = if (svgHeight > 0f) iconLine(svgHeight, GeckoMiddleIcon.xHeight(label.paint))[0] else 0f
                total += box
            }
            if (showName) {
                total += nameGap
                labelTop = total
                total += nameH
            }
            if (showState) {
                stateTop = total
                total += stateH
            }
            val start = if (fixed) pad + (content - total) / 2f else pad
            glyphTop += start
            svgTop += start
            labelTop += start
            stateTop += start
            if (showIcon) {
                val pixels = if (icon.glyphPx > 0f) kotlin.math.ceil(icon.glyphPx).toInt() else glyphSize.roundToInt()
                icon.measure(exactWidth, MeasureSpec.makeMeasureSpec(pixels, MeasureSpec.EXACTLY))
            }
            setMeasuredDimension(width, if (given) contentHeight else own.roundToInt())
        }

        private fun share(of: Float, part: Double): Float {
            val au = 60.0 / ctx.dp
            return (kotlin.math.floor(of * au * part + 1e-3) / au).toFloat()
        }

        /**
         * [exactHeight] with [texts] px of name and state under the icon, itself [iconHeight] tall when set. GeckoView floors
         * a percentage to a whole app unit: `padding: 4%` of the card's width, `width: 40%` of what's inside its borders.
         */
        private fun exactHeight(iconHeight: Float?, texts: Float): Float {
            if (exactCardWidth.isNaN()) return Float.NaN
            val insets = this@ButtonCardView.contentInsets
            val icon = when {
                !showIcon -> 0f
                iconHeight != null -> iconHeight
                iconEmpty -> 0f
                else -> iconLine(share(exactCardWidth - insets[0] - insets[2], 0.4), GeckoMiddleIcon.xHeight(label.paint))[1]
            }
            return 2 * share(exactCardWidth, 0.04) + icon + texts
        }

        /** The card fills a cell of a grid card ([GridCardLayout]), whose rows are as tall as their tallest card. */
        private fun inGridCard(): Boolean = GridCardLayout.exactWidth(this@ButtonCardView) != null

        /**
         * `ha-svg-icon`, an inline-flex box [size] tall with `vertical-align: middle`, on a line of the card's font
         * (16 px on 1.2): its middle sits half the font's x-height over the baseline, and the strut reaches
         * [CssLineBoxSpan.geckoAbove] above the baseline and the rest of the line below it. Returns how far under the
         * line's top the box starts (0 for an icon taller than the strut, about 5 px for a 12 px one) and the line's
         * height.
         */
        private fun iconLine(size: Float, xHeight: Float? = null): FloatArray {
            val p = label.paint
            val fm = p.fontMetrics
            val line = NAME_LINE * namePx * ctx.dp * ctx.theme.fontScale
            val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, label.textSize, line)
            val boxTop = -(xHeight ?: android.graphics.Rect().also { p.getTextBounds("x", 0, 1, it) }.height().toFloat()) / 2f - size / 2f
            val top = minOf(-above, boxTop)
            val bottom = maxOf(line - above, boxTop + size)
            return floatArrayOf(boxTop - top, bottom - top)
        }

        /**
         * A span's width, one of `ha-card`'s flex items (`flex-direction: column; align-items: center`,
         * `hui-button-card.ts` lines 284-302): a centered item is as wide as its text on one line, at most the
         * column's [width], but never narrower than its longest word (min-content). So a word wider than the card
         * ("Accent" in a 44 px button) stays on one line and spills evenly past both sides, where `overflow: hidden`
         * cuts it, instead of breaking inside the word as Android would.
         */
        private fun spanWidth(tv: TextView, width: Int): Int =
            maxOf(width, kotlin.math.ceil(PlantReadingsRow.minContent(tv)).toInt() + tv.paddingLeft + tv.paddingRight)

        /** A span's height: its lines' CSS line boxes, unrounded. An empty span has none. */
        private fun spanHeight(tv: TextView, line: FloatArray): Float =
            if (tv.text.isEmpty()) 0f else line[1] * (tv.layout?.lineCount ?: 1)

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val width = r - l
            if (showIcon) {
                val top = glyphTop.roundToInt()
                icon.layout(0, top, width, top + icon.measuredHeight)
                icon.translationX = glyphShift(width, icon.measuredHeight)
                // GeckoView snaps the svg's box to whole px at both edges and centers the glyph in it, at a half px when
                // what's left over is odd (#3465).
                icon.translationY = if (svgHeight == 0f) 0f
                    else (svgTop.roundToInt() + (svgTop + svgHeight).roundToInt()) / 2f - (top + icon.measuredHeight / 2f)
            }
            if (showName) place(label, labelTop, labelLine, width)
            if (showState) place(state, stateTop, stateLine, width)
        }

        /**
         * How far the glyph moves sideways from where [MdiIconView] centers it in the column ([width] wide, its box
         * [size] px tall). GeckoView lays `ha-state-icon` (40% of the card's content, centered) out in app units and
         * snaps its box to the nearest device px at both edges; the svg inside it is as wide as that box and fits its 24
         * unit view box in it, centered, at the height's whole px: so the glyph's left is the box's snapped left plus half
         * of what the snapped width leaves over (w498 of the door-open case, a half px right of Vitro's exact center).
         */
        private fun glyphShift(width: Int, size: Int): Float {
            if (iconEmpty) return 0f
            val card = this@ButtonCardView
            // Each side's border: a card_mod `border-left` is wider than the right's.
            val insets = card.contentInsets
            val cardW = (card.layoutParams as? dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams)?.exactWidthCss
                ?.takeIf { !it.isNaN() }?.let { it * ctx.dp } ?: card.width.toFloat()
            val inner = cardW - insets[0] - insets[2]
            val box = 0.4f * inner
            val left = insets[0] + (inner - box) / 2f
            val snappedLeft = Math.round(left)
            if (icon.glyphPx > 0f) {
                // xMidYMid meet centers the square in the original viewport. MdiIconView floors its own inset.
                val target = snappedLeft + (box - icon.glyphPx) / 2f
                return target - (this.left + kotlin.math.floor((width - icon.glyphPx) / 2f))
            }
            val snappedWidth = Math.round(left + box) - snappedLeft
            val side = minOf(width, size)
            val target = snappedLeft + (snappedWidth - side) / 2f
            return target - (this.left + (width - side) / 2f)
        }

        /**
         * GeckoView draws a line's baseline on the device px nearest its top plus its ascent; the view's first baseline
         * is its top plus that ascent rounded ([CssLineBoxSpan.chooseHeight]), so the view starts that much above.
         */
        private fun place(tv: SpanText, lineTop: Float, line: FloatArray, width: Int) {
            val top = (lineTop + line[0]).roundToInt() - line[0].roundToInt()
            // Centered (`align-items: center`): a span wider than the column spills evenly past both sides.
            var left = ((width - tv.measuredWidth) / 2f).roundToInt()
            left += snapShift(tv, left, width)
            tv.lineShifts = lineShifts(tv, left, width)
            tv.layout(left, top, left + tv.measuredWidth, top + tv.measuredHeight)
        }

        /**
         * How many device px a one-line span moves so its text starts where GeckoView draws it. The span is centered in
         * the column in app units (1/60 CSS px, the division truncated), and the card in a sections grid is a fraction
         * of a px short of the view's whole px ([HaGridLayout.LayoutParams.exactWidthCss]: 497.8 CSS px at 1.5x is
         * 746.7, the view 747). GeckoView draws the run from that exact position rounded to the nearest device px, a
         * half going down (in the device run's 116 button names every start at .5 drew a px left and every one from
         * .55 drew right). [android.text.Layout] centers a line on whole px of its own
         * (`(width - (lineMax & ~1)) >> 1`), which lands a px right of that
         * in most cards (25 of 29 names at 324 and 672 px). 0 outside a grid cell (a masonry column's own fraction isn't
         * carried) and for a span of several lines (each one centers on its own width: [lineShifts]).
         */
        private fun snapShift(tv: TextView, viewLeft: Int, width: Int): Int {
            val layout = tv.layout ?: return 0
            if (layout.lineCount != 1 || tv.gravity and Gravity.HORIZONTAL_GRAVITY_MASK != Gravity.CENTER_HORIZONTAL) return 0
            val card = this@ButtonCardView
            val exactCss = (card.layoutParams as? dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams)?.exactWidthCss
                ?.takeIf { !it.isNaN() } ?: return 0
            return lineShift(tv, layout, 0, viewLeft, width + (exactCss * ctx.dp - card.width))
        }

        /**
         * How far each line of a wrapped span moves to where GeckoView draws it: centered in the column by its own width,
         * as [snapShift] has a single line. Android's own rounding of the span and of the line in it adds up to 1.5 px, and
         * a word cut at both of the card's edges ("December" in a 45 px button) shows other letters. Null for one line.
         */
        private fun lineShifts(tv: SpanText, viewLeft: Int, width: Int): IntArray? {
            val layout = tv.layout?.takeIf { it.lineCount > 1 } ?: return null
            val card = this@ButtonCardView
            val exact = ExactOrigin.exactWidthOf(card) ?: GridCardLayout.exactWidth(card) ?: card.width.toFloat()
            return IntArray(layout.lineCount) { lineShift(tv, layout, it, viewLeft, width + (exact - card.width)) }.takeIf { s -> s.any { it != 0 } }
        }

        /** Where GeckoView draws the start of [line] centered in a column [columnPx] wide, less where [layout] has it. */
        private fun lineShift(tv: TextView, layout: android.text.Layout, line: Int, viewLeft: Int, columnPx: Float): Int {
            val lineMax = layout.getLineMax(line)
            // The column's exact width: the card's fraction goes to the column (its padding is whole px).
            val px = ctx.dp / 60.0
            val columnAu = Math.round(columnPx / px)
            val textAu = Math.round(lineMax / px)
            val target = Math.ceil(this.left + ((columnAu - textAu) / 2) * px - 0.5 - 1e-6).toInt()
            val drawn = this.left + viewLeft + tv.compoundPaddingLeft + ((layout.width - (lineMax.toInt() and 1.inv())) shr 1)
            return target - drawn
        }
    }

    /** The name's or the state's span: centered lines, each drawn its own of [lineShifts] px from where the layout puts it. */
    @SuppressLint("ViewConstructor", "AppCompatCustomView")
    private class SpanText(ctx: VitroCardContext, size: Float, color: Int) : TextView(ctx.context), ExactTextClip {
        var lineShifts: IntArray? = null
            set(v) { if (!field.contentEquals(v)) { field = v; invalidate() } }

        init {
            cssStyle(ctx, size, color, Inter.REGULAR)
            gravity = Gravity.CENTER_HORIZONTAL
            cssWrap()
        }

        override fun onDraw(canvas: Canvas) {
            val shifts = lineShifts
            val lines = layout
            if (shifts == null || lines == null || shifts.size != lines.lineCount) return super.onDraw(canvas)
            for (i in shifts.indices) {
                val save = canvas.save()
                // A line's own band, open above the first and below the last.
                val top = if (i == 0) -height else totalPaddingTop + lines.getLineTop(i)
                val bottom = if (i == shifts.lastIndex) 2 * height else totalPaddingTop + lines.getLineTop(i + 1)
                canvas.clipRect(-width, top, 2 * width, bottom)
                canvas.translate(shifts[i].toFloat(), 0f)
                super.onDraw(canvas)
                canvas.restoreToCount(save)
            }
        }

        override val textShiftPx get() = 0f
        override val clipRightPx: Float? get() = null

        override fun drawnX(offset: Int): Float? {
            val shifts = lineShifts ?: return null
            val lines = layout?.takeIf { it.lineCount == shifts.size } ?: return null
            return totalPaddingLeft + lines.getPrimaryHorizontal(offset) + shifts[lines.getLineForOffset(offset)]
        }
    }

    private companion object {
        /** `--ha-line-height-condensed`. */
        const val NAME_LINE = 1.2f

        /** `.state { font-size: 0.9rem }` (HA's 14 px root), on the card's line height. */
        const val STATE_PX = 12.6f
        const val STATE_LINE = 1.2f
    }
}

internal object ButtonCardSpec : CardSpec(
    type = "button",
    build = { ButtonCardView(ctx, card) },
    masonry = MasonrySize.Static { (if (raw.defaultOn("show_icon")) 4 else 0) + (if (raw.defaultOn("show_name")) 1 else 0) },
    // hui-button-card: `min_columns` 2, `min_rows` its rows.
    gridMinimums = { HaGridSize(2, if (buttonHasIconAndText(card.raw)) 2 else 1) },
    // hui-button-card's getGridOptions (`entity-button` is the same card).
    gridDefaults = { if (buttonHasIconAndText(raw)) HaGridSize(6, 2) else HaGridSize(3, 1) },
    fullHeight = true,
)

internal object EntityButtonCardSpec : CardSpec(
    type = "entity-button",
    // HA's legacy alias: `hui-entity-button-card` is the button card, and without an entity HA shows its error.
    configError = { if (entity == null) "Entity must be specified" else null },
    build = { ButtonCardView(ctx, card) },
    masonry = MasonrySize.Static { (if (raw.defaultOn("show_icon")) 4 else 0) + (if (raw.defaultOn("show_name")) 1 else 0) },
    // hui-button-card: `min_columns` 2, `min_rows` its rows.
    gridMinimums = { HaGridSize(2, if (buttonHasIconAndText(card.raw)) 2 else 1) },
    // hui-button-card's getGridOptions (`entity-button` is the same card).
    gridDefaults = { if (buttonHasIconAndText(raw)) HaGridSize(6, 2) else HaGridSize(3, 1) },
    fullHeight = true,
)
