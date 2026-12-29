/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.drawnBorderPx
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.HaWeatherSvg
import dev.glassworks.engine.vitro.ui.SmallPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.whileShown
import java.util.Locale
import dev.glassworks.engine.vitro.ui.cssTypeface
import android.view.View.GONE
import android.view.View.INVISIBLE
import android.view.View.VISIBLE
import android.view.View.TEXT_ALIGNMENT_CENTER
import android.widget.FrameLayout.LayoutParams
import dev.glassworks.engine.vitro.ui.CardSurface.Companion.withAlpha
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.mushroomIconDefault
import dev.glassworks.engine.vitro.data.HaChange

// Mushroom 5's template card as TileCardView draws it (its row, avatar, badge and lines): extensions of TileCardView,
// moved from TileCard.kt.

/** The card's [VitroCardContext] ([TileCardView.cardContext]), under the name the bodies here use. */
private val TileCardView.ctx: VitroCardContext get() = cardContext

/** [TileCardView.observeState], under the name the bodies here use. */
private fun TileCardView.observe(entityId: String, onState: (EntityState?) -> Unit) = observeState(entityId, onState)

/** [TileCardView.renewingSubscription], under the name the bodies here use. */
private fun TileCardView.renewing(subscribe: () -> (() -> Unit)) = renewingSubscription(subscribe)

/** Mushroom's getWeatherSvgIcon, shared by template cards and template chips. */
internal fun VitroCardContext.mushroomWeatherIcon(icon: String) =
    if (icon.startsWith("weather-")) HaWeatherSvg.forCondition(icon.removePrefix("weather-"), night = true, vars = theme.vars, mushroom = true)
    else null

/**
 * Mushroom 5's `.content` grows with its lines or fills a fixed slot. Even when card padding leaves
 * less than [line] px in that slot, the horizontal row keeps its CSS minimum and runs past the padding.
 */
private class ContentRow(context: android.content.Context, private val line: Int) : MirrorLinearLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val tooShort = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED && MeasureSpec.getSize(heightMeasureSpec) < line
        super.onMeasure(widthMeasureSpec, if (tooShort) MeasureSpec.makeMeasureSpec(line, MeasureSpec.EXACTLY) else heightMeasureSpec)
    }
}

/**
 * `custom:mushroom-template-card`: a 40 dp shape avatar (icon tinted by `icon_color`, or a round `picture`)
 * with an optional 16 dp `badge_icon` on its bottom-right, then `primary` / `secondary`. Every field can be a
 * live Jinja2 template; `layout: vertical` stacks the avatar over centered text, and `multiline_secondary`
 * lets the secondary line wrap.
 */
/**
 * Mushroom 5's template card, which draws HA's tile parts: an `ha-tile-icon` (a 36 px shape with 6 px around
 * it, the 24 px icon or a round picture inside; the tinted shape only shows when the icon has its own
 * action) and `ha-tile-info` (14 px / 500 primary over a 12 px secondary, both in the primary text color).
 * `layout: vertical` stacks them centered. card-mod padding on `ha-card` adds to this layout's own.
 */
internal fun TileCardView.buildMushroomTemplate() {
    val raw = config.raw
    // migrateTemplateCardConfig: `layout` sets `vertical` only when `vertical` isn't set.
    val vertical = if (raw.has("vertical") && !raw.isNull("vertical")) raw.optBoolean("vertical", false) else raw.optString("layout") == "vertical"
    val multiline = raw.optBoolean("multiline_secondary", false)
    // Mushroom 5's `fixed-info-height` (HA 2026.8+, a card straight in a sections grid whose rows aren't "auto"):
    // a vertical card's primary sits on a 16 px line in a 32 px box, with 2 px gaps. Anywhere else (in a stack,
    // a grid card) the vertical info keeps ha-tile-info's own lines, 10 px under the icon.
    val fixedInfo = vertical && ctx.cardLayout == "grid" && haHas(HaChange.TILE_FIXED_INFO_HEIGHT) &&
        raw.optJSONObject("grid_options")?.opt("rows") != "auto"
    val shapeBox = ctx.px(48f)
    val shapeSize = ctx.px(36f)
    // Mushroom 5's default icon action: toggle for an entity of a toggling domain, else none.
    val iconAction = ActionConfig.parse(raw.optJSONObject("icon_tap_action"), mushroomIconDefault(config.entity))
    // `icon_hold_action` (no default): the icon is interactive with either (`_hasIconAction`).
    val iconHold = ActionConfig.parse(raw.optJSONObject("icon_hold_action"), "none")
    val iconDoubleTap = ActionConfig.doubleTap(raw, "icon_double_tap_action")
    val interactiveIcon = iconAction.action != "none" || iconHold.action != "none" || iconDoubleTap != null
    // With nothing to show (no icon, picture or text: the row is GONE) the `ha-card` is still there, as tall as its
    // top and bottom border, and holds its grid slot.
    minimumHeight = 2 * ctx.theme.drawnBorderPx(ctx.dp)

    // It's HA's ha-tile-icon: its corners are HA's variable, not Mushroom's. `ha-tile-icon.weather` is square.
    var weatherIcon = false
    val circle = CssCorners.of(18f)
    val corners = { if (weatherIcon) CssCorners.SQUARE else ctx.tileIconCorners() ?: circle }
    val avatarBg = CornerShape(ctx.dp, corners).apply { setColor(Color.TRANSPARENT) }
    val icon = MdiIconView(ctx.context)
    // The shape crops the picture (`border-radius: 9999px; overflow: hidden`): drawn so, whatever
    // renders it (an outline clip is the GPU's only).
    val picture = ImageView(ctx.context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        visibility = GONE
    }
    val avatar = FrameLayout(ctx.context).apply {
        background = avatarBg
        addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        addView(picture, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    val badgeIcon = MdiIconView(ctx.context)
    val badgeOvalBg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(ctx.theme.primaryColor)
    }
    // `badge_text`: ha-tile-badge's `<span>` instead of the icon, 0.8rem (of HA's 14 px root, unchanged by
    // `--ha-font-size-m`) bold on a 16 px line, in the badge's white (`--tile-badge-icon-color`).
    val badgeText = TextView(ctx.context).apply {
        val size = 0.8f * dev.glassworks.engine.vitro.theme.CssLength.HA_ROOT_FONT_PX
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        setTextColor(Color.WHITE)
        cssTypeface = VitroFonts.typeface(ctx.context, 700, size)
        includeFontPadding = false
        gravity = Gravity.CENTER
        maxLines = 1
        visibility = GONE
    }
    val badge = object : FrameLayout(ctx.context) {
        // Keep the font's full ascent and descent even when they extend past the 16 px badge.
        override fun measureChildWithMargins(
            child: android.view.View,
            parentWidthMeasureSpec: Int,
            widthUsed: Int,
            parentHeightMeasureSpec: Int,
            heightUsed: Int,
        ) {
            super.measureChildWithMargins(
                child,
                parentWidthMeasureSpec,
                widthUsed,
                if (child === badgeText) MeasureSpec.UNSPECIFIED else parentHeightMeasureSpec,
                heightUsed,
            )
        }
    }.apply {
        background = badgeOvalBg
        visibility = GONE
        clipChildren = false
        clipToPadding = false
        addView(badgeIcon, LayoutParams(ctx.px(12f), ctx.px(12f), Gravity.CENTER))
        addView(badgeText, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
    }
    val dp = ctx.dp
    val avatarFrame = object : MirrorFrameLayout(ctx.context) {
        private var aboveSize = Float.NaN
        private var aboveFace: android.graphics.Typeface? = null
        private var aboveAu = 0

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            if (badge.visibility != VISIBLE) return
            // Gecko snaps ha-tile-badge's 3 CSS px (180 au) inset and its 16 CSS px (960 au) text line
            // baseline separately. Both icon and text badges share the snapped top; exact card-origin
            // snapping follows in #4746 once tile vertical geometry lives in one shared function.
            val insetAu = 180
            badge.offsetTopAndBottom(GeckoSnap.snap(insetAu, dp) - badge.top)
            if (badgeText.visibility == VISIBLE) {
                val size = badgeText.textSize
                val face = badgeText.typeface
                if (size != aboveSize || face !== aboveFace) {
                    aboveSize = size
                    aboveFace = face
                    aboveAu = GeckoSnap.baselineInLine(badgeText.paint, 960, dp, face)
                }
                badgeText.baselineAt(GeckoSnap.snap(insetAu + aboveAu, dp) - badge.top)
            }
        }
    }.apply {
        clipChildren = false
        clipToPadding = false
        addView(avatar, LayoutParams(shapeSize, shapeSize, Gravity.CENTER))
        // ha-tile-badge: top right of the shape, hanging over its edge.
        addView(badge, LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.TOP or Gravity.END).apply {
            topMargin = ctx.px(3f)
            rightMargin = ctx.px(3f)
        })
    }
    fun style(line: TileInfoStyle.Line, height: Float) = MdStyle().apply {
        fontSize = ctx.scaledSp(line.size)
        fontWeight = line.weight
        lineHeight = height
        letterSpacing = line.spacingEm * fontSize
        color = line.color
    }
    // `fixed-info-height`: the primary sits on a 16 px line, centered in a 32 px box.
    val primaryHeight = if (fixedInfo) 16f else ctx.scaledSp(infoStyle.primary.line)
    val secondaryHeight = ctx.scaledSp(infoStyle.secondary.line)
    val primary = MarkdownRenderer.cssLine(ctx.context, dp, "", style(infoStyle.primary, primaryHeight)).apply {
        ellipsize = TextUtils.TruncateAt.END
    }
    val secondaryStyle = style(infoStyle.secondary, secondaryHeight)
    val secondary: TextView = if (multiline) manyLines(ctx, secondaryStyle, vertical) else MarkdownRenderer.cssLine(ctx.context, dp, "", secondaryStyle).apply {
        ellipsize = TextUtils.TruncateAt.END
    }
    // Every unwrapped and multiline template outside fixed-info-height uses GeckoView's cumulative line boxes (#4754).
    val stackLines = !fixedInfo
    val primaryLine = if (stackLines) geckoLines(primary, primaryHeight * dp) else null
    val secondaryLine = if (stackLines) geckoLines(secondary, secondaryHeight * dp) else null
    if (vertical) {
        primary.gravity = Gravity.CENTER_HORIZONTAL
        secondary.gravity = Gravity.CENTER_HORIZONTAL
        primary.textAlignment = TEXT_ALIGNMENT_CENTER
        secondary.textAlignment = TEXT_ALIGNMENT_CENTER
        (primary as? GeckoCutText)?.centreExactly = true
        (secondary as? GeckoCutText)?.centreExactly = true
    }
    var rowAvail: () -> Double = { Double.NaN }
    fun linesCss(): Float =
        (if (primary.visibility == GONE) 0f else primaryHeight) +
            (if (secondary.visibility == GONE) 0f else secondaryHeight * secondary.lineCount.coerceAtLeast(1))
    fun lostPadTop(): Float {
        val pad = activeCardMod.paddingInsets?.top ?: activeCardMod.paddingDp
        return if (pad != null && ctx.px(pad) == paddingTop) pad * dp - paddingTop else 0f
    }
    fun lostPadBottom(): Float {
        val pad = activeCardMod.paddingInsets?.bottom ?: activeCardMod.paddingDp
        return if (pad != null && ctx.px(pad) == paddingBottom) pad * dp - paddingBottom else 0f
    }
    fun verticalInnerPx(): Double {
        val hasIcon = avatarFrame.visibility != GONE
        val hasLabels = primary.visibility != GONE || secondary.visibility != GONE
        val infoH = when {
            !hasLabels -> 0.0
            fixedInfo -> maxOf(48.0 * dp, 34.0 * dp + if (secondary.visibility == GONE) 0.0 else secondaryHeight.toDouble() * dp)
            else -> linesCss().toDouble() * dp
        }
        val gapH = if (hasIcon && hasLabels) (if (fixedInfo) 2.0 else 10.0) * dp else 0.0
        return (if (hasIcon) 36.0 * dp else 0.0) + gapH + infoH
    }
    fun contentTopPx(): Double = paddingTop + lostPadTop() + containerMarginPx.toDouble()
    /** Exact shape top in card coordinates (y = 0 at card top), matching Mushroom v5.3.0 `.content` / `.vertical`. */
    fun shapeTopCardPx(): Double {
        val top = contentTopPx()
        val avail = rowAvail()
        return if (!vertical) {
            val lines = linesCss()
            val natural = maxOf(56.0, if (multiline) 20.0 + lines else lines.toDouble()) * dp
            val rowExact = if (avail.isNaN()) natural else maxOf(avail, natural)
            top + (rowExact - 36.0 * dp) / 2.0
        } else {
            val inner = verticalInnerPx()
            val rowExact = if (avail.isNaN()) maxOf(56.0 * dp, 20.0 * dp + inner) else maxOf(56.0 * dp, 20.0 * dp + inner, avail)
            top + 10.0 * dp + (rowExact - 20.0 * dp - inner) / 2.0
        }
    }
    /** Exact info-block top in card coordinates (y = 0 at card top). */
    fun labelTopCardPx(): Double {
        val top = contentTopPx()
        val avail = rowAvail()
        return if (!vertical) {
            val lines = linesCss()
            val natural = maxOf(56.0, if (multiline) 20.0 + lines else lines.toDouble()) * dp
            val rowExact = if (avail.isNaN()) natural else maxOf(avail, natural)
            top + (rowExact - lines * dp) / 2.0
        } else {
            val blockTop = shapeTopCardPx()
            if (avatarFrame.visibility == GONE) blockTop else blockTop + (36.0 + if (fixedInfo) 2.0 else 10.0) * dp
        }
    }
    // GeckoView snaps default multiline template lines from the stack's fractional origin (measured at 1x, 4/3x,
    // 2.625x with borders 0 and 1: at 1x moving ofY from -0.2 to 0.0 shifts line 2 from 58 to 59 px; at 213 dpi
    // c1 matches 0 px on all 3 lines and c3 matches 0 px in stack coords).
    val column = when {
        fixedInfo -> null
        multiline -> CssLinesColumn.FromOrigin(ctx.context)
        else -> CssLinesColumn(ctx.context)
    }
    val labels = (column?.apply {
        // Single lines measure from the card. placeLabels applies the page fraction at layout,
        // so an origin-only move gives the same baselines as a fresh measure (ExactScreensTest).
        // Wrapped lines need it here for each line and remeasure when it changes.
        originPx = { ExactOrigin.fraction(labelTopCardPx() + if (multiline) ExactOrigin.ofY(this).toDouble() else 0.0) }
        line(primary, primaryHeight * dp)
        line(secondary, secondaryHeight * dp)
    } ?: LinearLayout(ctx.context)).apply {
        orientation = LinearLayout.VERTICAL
        gravity = if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START
        if (fixedInfo) {
            // `--ha-tile-info-min-height: 48px`, the lines centered in it: a name alone keeps the height of two.
            gravity = Gravity.CENTER
            minimumHeight = ctx.px(48f)
            addView(FrameLayout(ctx.context).apply {
                addView(primary, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            }, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(32f)).apply { bottomMargin = ctx.px(2f) })
        } else {
            addView(primary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        addView(secondary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    val gap = ctx.px(4f)
    // Match Gravity.CENTER's exact inset inside shapeBox so the 36 px shape doesn't drift +1 px at 213/420 dpi.
    val avatarInsetTop = (shapeBox - shapeSize) / 2
    val avatarInsetBottom = shapeBox - shapeSize - avatarInsetTop
    // `.content:has(.multiline)`: 10 px above and below, which one line's 56 px have room for.
    val linesPad = if (multiline) ctx.px(10f) else 0
    val row = ContentRow(ctx.context, if (!vertical && !multiline && (raw.optJSONArray("features")?.length() ?: 0) == 0) ctx.px(56f) else 0).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        // Mushroom v5.3.0 `.vertical { justify-content: center; }` centers shape, glyph, and labels together.
        gravity = if (vertical) Gravity.CENTER else Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        // HA's tile content: vertical is a centered column with 10 / 8 px padding and 2 px gaps.
        if (vertical) setPadding(ctx.px(8f), ctx.px(10f), ctx.px(8f), ctx.px(10f)) else setPadding(gap, linesPad, ctx.px(10f), linesPad)
        minimumHeight = ctx.px(56f)
        addView(avatarFrame, LinearLayout.LayoutParams(shapeBox, shapeBox).apply {
            when {
                // ha-tile-icon's 6 px padding is taken back by a -6 px margin: the column lays out the 36 px
                // shape, then the content's 10 px gap, or 2 px in a fixed info height.
                vertical -> { topMargin = -avatarInsetTop; bottomMargin = ctx.px(if (fixedInfo) 2f else 10f) - avatarInsetBottom }
                else -> {
                    marginEnd = gap
                    // The same -6 px above and below: with [linesPad], a 36 px icon still fits the 56 px of one line.
                    if (multiline) { topMargin = -ctx.px(6f); bottomMargin = -ctx.px(6f) }
                }
            }
        })
        addView(labels, LinearLayout.LayoutParams(if (vertical) MATCH_PARENT else 0, WRAP_CONTENT, if (vertical) 0f else 1f))
    }
    // `features`: HA's own card features under the content (or the first beside it, `features_position: inline`,
    // never on a vertical card), for the card's `entity`, in its color ([buildFeatures], [featureColor]).
    val hasFeatures = (raw.optJSONArray("features")?.length() ?: 0) > 0
    var inlineFeature = false
    val features = if (!hasFeatures) null else buildFeatures(row, config.entity, ctx.px(10f), vertical) {
        // `.container.horizontal .features-inline`: the content gives up its end padding to the feature beside it.
        inlineFeature = true
        row.setPaddingRelative(row.paddingStart, linesPad, 0, linesPad)
        (labels.layoutParams as LinearLayout.LayoutParams).marginEnd = ctx.px(10f)
    }
    // Mushroom 5's horizontal content (`.content`, min-height 56 px) starts at the card's padding: card-mod padding
    // moves it, it doesn't shrink it (HA's DOM: `padding: 8px` puts it 8 px lower and lets it run 8 px past the
    // bottom). A 56 px card with that padding has 40 px inside.
    val fillRow = !vertical && !multiline && features == null
    // The container runs into the card's bottom padding: drawn there, as HA's overflow shows it.
    if (fillRow) clipToPadding = false
    if (features != null) {
        // `.row { flex: 1 }` over the features: the content takes the height they leave, centered in it.
        addView(features.rootCol, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    } else {
        addView(row, LayoutParams(MATCH_PARENT, if (fillRow) MATCH_PARENT else WRAP_CONTENT, if (fillRow) Gravity.TOP else Gravity.CENTER_VERTICAL))
    }
    rowAvail = {
        val targetH = if (measuringHeightPx >= 0) measuringHeightPx else height
        val cellExact = ExactOrigin.exactCellHeightPx(this, targetH).toDouble()
        val modExact = tileModHeightCss(activeCardMod)?.times(dp.toDouble()) ?: Double.NaN
        val exactCard = when {
            !cellExact.isNaN() -> cellExact
            !modExact.isNaN() -> modExact
            measuringHeightPx >= 0 -> {
                // Stretched by a parent without a known fractional height (horizontal-stack, conditional,
                // or grid cell of unknown exact height). Keep exact natural height when simply re-measured
                // at the card's own rounded height.
                val own = exactHeightPx.toDouble()
                if (!own.isNaN() && ExactOrigin.roundHalfUp(own) == targetH) Double.NaN else targetH.toDouble()
            }
            else -> Double.NaN
        }
        if (exactCard.isNaN()) {
            Double.NaN
        } else {
            val borderNet = containerMarginPx + (laidBorderBottomPx - cardTheme.cardBorderWidthDp * dp)
            val containerAvail = exactCard - (paddingTop + lostPadTop()) - (paddingBottom + lostPadBottom()) - borderNet
            if (features != null) containerAvail - features.rootCol.featuresHeightPx else containerAvail
        }
    }
    mushroom = MushroomTemplateViews(row, avatar, icon, picture, badge, badgeIcon, primary, secondary)
    mushroom?.centerRow = { available, padTop, grown ->
        if (row.visibility != GONE) {
            val lp = row.layoutParams as? LayoutParams
            if (lp != null && lp.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.CENTER_VERTICAL) {
                val want = if (vertical && !rowAvail().isNaN()) {
                    ExactOrigin.snap(ExactOrigin.ofY(this), shapeTopCardPx() - 10.0 * dp)
                } else {
                    val free = available - row.measuredHeight - lp.topMargin - lp.bottomMargin
                    // Pixels restored to the padding and lines at measure time are not free space.
                    val space = if (stackLines) free - grown else free
                    padTop + kotlin.math.floor(space / 2f + 0.5f).toInt() + lp.topMargin
                }
                if (want != row.top) row.offsetTopAndBottom(want - row.top)
            }
        }
    }
    if (stackLines) mushroom?.placeLabels = {
        if (row.visibility != GONE) {
            val labelTop = labelTopCardPx()
            val ofY = ExactOrigin.ofY(this)
            val target = ExactOrigin.snap(ofY, labelTop) - GeckoSnap.topIn(row, this)
            if (labels.top != target) labels.offsetTopAndBottom(target - labels.top)
            if (!multiline) {
                fun snapLine(tv: TextView, lineTop: Double, linePx: Float) {
                    if (tv.visibility != VISIBLE) {
                        tv.translationY = 0f
                        return
                    }
                    val fm = tv.paint.fontMetrics
                    val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.textSize, linePx, tv.typeface)
                    val want = ExactOrigin.snap(ofY, lineTop + above)
                    tv.translationY = (want - (GeckoSnap.topIn(tv, this) + tv.drawnBaseline)).toFloat()
                }
                val pPx = if (primary.visibility == GONE) 0.0 else primaryHeight.toDouble() * dp
                snapLine(primary, labelTop, primaryHeight * dp)
                snapLine(secondary, labelTop + pPx, secondaryHeight * dp)
            }
        }
    }
    mushroom?.placeIcon = {
        if (!weatherIcon && icon.visibility == VISIBLE && avatarFrame.visibility == VISIBLE && row.visibility == VISIBLE) {
            val insetPx = ExactOrigin.tileSvgInsetAu(ctx, ExactOrigin.strutPx(activeCardMod.fontSizeCss, ctx)).toDouble() / GeckoSnap.perPx(dp)
            val at = ExactOrigin.snap(ExactOrigin.ofY(this), shapeTopCardPx() + insetPx) - GeckoSnap.topIn(avatar, this)
            if (icon.top != at) icon.offsetTopAndBottom(at - icon.top)
        }
    }
    if (interactiveIcon) {
        avatar.isClickable = true
        avatar.setGuardedClickListener { if (iconAction.action != "none") ctx.performAction(iconAction, config.entity) }
        avatar.bindHoldAction(ctx, iconHold, config.entity)
        avatar.bindDoubleTapAction(ctx, iconDoubleTap, config.entity)
        // Named for TalkBack like the tile's icon: "Toggle AC" for Mushroom's default toggle, else the card's name.
        VitroAccess.role(avatar, A11yRole.BUTTON, name = {
            val n = primary.text?.toString()?.takeIf { it.isNotBlank() }
                ?: config.entity?.let { ctx.store[it]?.displayName ?: it }
            when {
                iconAction.action == "toggle" && n != null -> "Toggle $n"
                n != null -> n
                // No name to give it: what it does ("Navigate", "Perform action").
                else -> iconAction.action.replace('-', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
            }
        })
    }

    val entityId = config.entity
    // Mushroom 5's setConfig: `tap_action` more-info with an entity, and no hold action (a long press is the tap).
    val tapAction = ActionConfig.parse(raw.optJSONObject("tap_action"), if (entityId != null) "more-info" else "none")
    /** What a tap does, as a name ("Navigate"), for a card with no text and no entity. */
    val tapActionLabel = tapAction.action.replace('-', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
    val holdAction = ActionConfig.parse(raw.optJSONObject("hold_action"), "none")
    val doubleTap = ActionConfig.doubleTap(raw)
    // `_hasCardAction`: without one the background has no button role and its ripple is off.
    val cardAction = tapAction.action != "none" || holdAction.action != "none" || doubleTap != null
    isClickable = cardAction
    if (cardAction) {
        setGuardedClickListener { ctx.performAction(tapAction, entityId) }
        applyCardRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark) { cardRipple(templateTileColor ?: ctx.theme.stateInactiveColor) }
    }
    bindHoldAction(holdAction, entityId)
    bindDoubleTapAction(doubleTap, entityId)

    var iconName = ""
    var iconColor: Int? = null
    /**
     * The card's `picture` as rendered. HA keeps `ha-tile-icon` (and its badge and icon action) for any truthy
     * picture, even one that fails to load, so the icon box follows this.
     */
    var pictureValue = ""
    /** The picture of [pictureValue] has loaded: until then (or when it fails) the icon shows. */
    var pictureLoaded = false
    var badgeIconName = ""
    var badgeTextValue = ""
    var badgeColorValue: Int? = null
    /**
     * template-card.ts's render: the row only with an icon, a picture or text (`icon || picture || primary ||
     * secondary`). Unnamed text (no primary or secondary) leaves a clickable card nothing to read: it's
     * named after its entity, or what a tap does, for TalkBack.
     */
    fun refreshContent() {
        val noIcon = iconName.isBlank() && pictureValue.isBlank()
        val noText = primary.text.isNullOrBlank() && secondary.text.isNullOrBlank()
        // With an inline feature the row stays: it holds the feature beside the (empty) content.
        mushroom?.row?.visibility = if (noIcon && noText && !inlineFeature) GONE else VISIBLE
        // template-card.ts renders `ha-tile-info` only for a primary or a secondary: an icon alone has no gap under it either.
        if (vertical) {
            labels.visibility = if (noText) GONE else VISIBLE
            val lp = avatarFrame.layoutParams as LinearLayout.LayoutParams
            val under = if (noText) -avatarInsetBottom else ctx.px(if (fixedInfo) 2f else 10f) - avatarInsetBottom
            if (lp.bottomMargin != under) {
                lp.bottomMargin = under
                avatarFrame.layoutParams = lp
            }
        }
        // `.container.feature-only`: no content, the features at the bottom with `--ha-space-3` all around.
        if (features != null && !inlineFeature) {
            features.rootCol.gravity = if (noIcon && noText) Gravity.BOTTOM else Gravity.NO_GRAVITY
            features.rootCol.setPadding(0, if (noIcon && noText) ctx.px(12f) else 0, 0, features.rootCol.paddingBottom)
        }
        contentDescription = if (!noText || !isClickable) null
            else config.entity?.let { ctx.store[it]?.displayName ?: it } ?: tapActionLabel
    }
    fun refreshAvatar() {
        // template-card.ts renders `ha-tile-icon` only for `icon || picture`: with neither, no shape at all.
        val noIcon = iconName.isBlank() && pictureValue.isBlank()
        // In the vertical column the icon changes the origin of its sibling, even at the same width.
        if (vertical && (avatarFrame.visibility == GONE) != noIcon) labels.requestLayout()
        avatarFrame.visibility = if (noIcon) GONE else VISIBLE
        refreshContent()
        // The content's own `padding: 0 10px`: the icon box's 6 px (taken back by its -6 px margin) sits in it, so
        // without the icon the text starts at 10 px.
        mushroom?.row?.let { r -> if (!vertical) r.setPaddingRelative(if (noIcon) ctx.px(10f) else gap, linesPad, if (inlineFeature) 0 else ctx.px(10f), linesPad) }
        val showPicture = pictureLoaded
        picture.visibility = if (showPicture) VISIBLE else GONE
        icon.visibility = if (showPicture) GONE else VISIBLE
        // getWeatherSvgIcon: an icon `weather-<condition>` draws Mushroom's weather picture, 36 px, with no shape
        // (`ha-tile-icon.weather`: `--tile-icon-opacity: 0`, square corners).
        val weather = ctx.mushroomWeatherIcon(iconName.trim())
        if (weatherIcon != (weather != null)) {
            weatherIcon = weather != null
            picture.invalidate()
        }
        (icon.layoutParams as? LayoutParams)?.let { lp ->
            val size = ctx.px(if (weather != null) 36f else 24f)
            if (lp.width != size) { lp.width = size; lp.height = size; icon.layoutParams = lp }
        }
        avatar.background = if (showPicture) null else avatarBg
        val tint = iconColor ?: ctx.theme.stateInactiveColor
        // HA's tile icon only draws its tinted shape when the icon is interactive.
        avatarBg.setColor(if (interactiveIcon && weather == null) withAlpha(tint, 0.2f) else Color.TRANSPARENT)
        if (iconName.isNotBlank() && weather == null) icon.setIcon(iconName.trim(), tint)
        // No icon of its own (a picture still loading): nothing in the shape, not the last glyph. A name with no
        // `prefix:` (`weather-foo` outside Mushroom's pictures) is one ha-icon draws nothing for either.
        if ((iconName.isBlank() || (weather == null && ':' !in iconName)) && !showPicture) icon.visibility = INVISIBLE
        // After setIcon, which drops a picture.
        icon.picture = weather
        mushroom?.iconColor = tint
        // `--tile-color`, which the features take as their `--feature-color`: the color, else the inactive color.
        if (templateTileColor != iconColor) {
            templateTileColor = iconColor
            features?.let { f -> bindFeatures(f, config.entity?.let { ctx.store[it] }) }
        }
    }
    fun refreshBadge() {
        // `badgeIcon || badgeText`: the text, when there is one, in the icon's place.
        badge.visibility = if (badgeIconName.isBlank() && badgeTextValue.isEmpty()) GONE else VISIBLE
        badgeText.text = badgeTextValue
        badgeText.visibility = if (badgeTextValue.isEmpty()) GONE else VISIBLE
        badgeIcon.visibility = if (badgeTextValue.isEmpty()) VISIBLE else GONE
        // `--tile-badge-background-color: var(--badge-color, var(--secondary-text-color))`.
        val bg = badgeColorValue ?: ctx.theme.secondaryTextColor
        badgeOvalBg.setColor(bg)
        badgeIcon.setIcon(badgeIconName.trim().ifBlank { "mdi:home" }, Color.WHITE)
        mushroom?.badgeColor = bg
    }

    fun bindTpl(key: String, fallback: String, apply: (String) -> Unit) {
        // Mushroom's `this._config[key] ?? ""`: a missing key or a JSON null is "" (org.json would say "null").
        val tpl = if (raw.isNull(key)) fallback else raw.optString(key, fallback)
        if (isTemplate(tpl)) {
            // Mushroom's variables: `user`, `area` and `config` too, when the template uses them.
            val area = if (raw.isNull("area")) null else raw.opt("area")?.toString()
            val user = ctx.haUser().optString("name", "")
            val sent = withTemplateCardVariables(tpl, entityId, area, user, templateCardConfigVariable(raw))
            renewing { ctx.whileShown.subscribeTemplate(sent, tpl) { rendered -> ctx.main.post { apply(rendered.trim()) } } }
        } else {
            apply(tpl)
        }
    }
    fun TextView.setLine(v: String, own: CssLineBoxSpan? = null) {
        val old = text as? android.text.Spanned
        val span = own ?: old?.getSpans(0, old.length, CssLineBoxSpan::class.java)?.firstOrNull()
        val sb = android.text.SpannableStringBuilder(v)
        if (span != null) sb.setSpan(span, 0, sb.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        text = sb
        visibility = if (v.isEmpty()) GONE else VISIBLE
    }
    // template-card.ts reads `primary` alone: a `name` is not its text.
    bindTpl("primary", "") { v -> primary.setLine(cssOneLine(v), primaryLine); refreshContent() }
    bindTpl("secondary", "") { v -> secondary.setLine(if (multiline) v else cssOneLine(v), secondaryLine); refreshContent() }
    bindTpl("icon", config.icon ?: "") { v -> iconName = v; refreshAvatar() }
    // migrateTemplateCardConfig: `icon_color` is the old name of `color`, which wins unless it's left blank (`color == null`).
    bindTpl(if (raw.isNull("color") && !raw.isNull("icon_color")) "icon_color" else "color", "") { v ->
        // template-card.ts's computeCssColor: a theme color name is the theme's `--<name>-color`, anything else a CSS color.
        iconColor = templateCssColor(v); refreshAvatar()
    }
    val smallPicture = SmallPicture(ctx, this) { picture.width to picture.height }
    bindTpl("picture", "") { v ->
        if (v == pictureValue) return@bindTpl
        // A new picture: the old one goes at once, and the icon shows until this one loads (or if it fails). It's asked for
        // whether or not it just failed on another card ([PictureFallback]): a literal is delivered only once (#1845).
        // One that gets no answer comes from the loader later ([VitroCardContext.loadImage]).
        pictureValue = v
        pictureLoaded = false
        picture.setImageDrawable(null)
        refreshAvatar()
        smallPicture.clear()
        if (v.isBlank()) return@bindTpl
        val gen = PictureFallback.started()
        smallPicture.load(v) { bmp ->
            PictureFallback.ended(v, gen, bmp)
            if (pictureValue != v || bmp == null) return@load
            picture.setImageDrawable(RoundedCoverDrawable(bmp, ctx.dp, corners))
            pictureLoaded = true
            refreshAvatar()
        }
    }
    bindTpl("badge_icon", "") { v -> badgeIconName = v; refreshBadge() }
    bindTpl("badge_text", "") { v -> badgeTextValue = v; refreshBadge() }
    bindTpl("badge_color", "") { v -> badgeColorValue = templateCssColor(v); refreshBadge() }
    refreshAvatar()
    refreshBadge()
    // The entity stays warm for tap actions, and the features follow it.
    entityId?.let { eid -> observe(eid) { s -> features?.let { bindFeatures(it, s) } } }
    if (entityId == null) features?.let { bindFeatures(it, null) }
}

private val CSS_SPACES = Regex("""[ \t\n\r\f]+""")

/** [text] as `white-space: nowrap` shows it: each line break or run of spaces is one space. */
private fun cssOneLine(text: String): String = text.replace(CSS_SPACES, " ")

/**
 * `multiline_secondary`: `white-space: pre-wrap` in ha-tile-info's `overflow: hidden; text-overflow: ellipsis`. A line
 * breaks between words only, and a word wider than the text is cut there.
 */
private fun manyLines(ctx: VitroCardContext, style: MdStyle, centered: Boolean) = GeckoWrapText(ctx.context).apply {
    preLine = true
    breakHyphens = true
    pageParagraph = true
    centerLines = centered
    gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
    setTextSize(TypedValue.COMPLEX_UNIT_PX, style.fontSize * ctx.dp)
    cssTypeface = MdFonts.typeface(ctx.context, style.fontWeight, false, null, style.fontSize)
    setTextColor(style.color)
    includeFontPadding = false
    if (style.fontSize > 0f) setCssLetterSpacing(style.letterSpacing / style.fontSize)
}

/** The line boxes of [tv], each [linePx] tall, stacked and placed as GeckoView does. */
private fun geckoLines(tv: TextView, linePx: Float): CssLineBoxSpan {
    val fm = tv.paint.fontMetrics
    val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.textSize, linePx, tv.typeface)
    return CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, linePx - above), cumulative = true, baselineAbove = above)
}

/**
 * Mushroom's `computeCssColor` (`ha/common/color/compute-color.ts`), as the template card reads `color` and
 * `badge_color`: a theme color name (`red`, `primary`, `disabled`, `disabled-text`, ...) is the theme's
 * `--<name>-color`, a bare RGB triplet (`255, 120, 0`) becomes `rgb(255, 120, 0)`, and anything else is a CSS color.
 * Blank or unreadable: null (the card's default).
 */
private val MUSHROOM_RGB_TRIPLET = Regex("""^[ \t\n\r\f]*(\d{1,3})[ \t\n\r\f]*,[ \t\n\r\f]*(\d{1,3})[ \t\n\r\f]*,[ \t\n\r\f]*(\d{1,3})[ \t\n\r\f]*$""")

private fun TileCardView.templateCssColor(v: String): Int? {
    val s = v.trim().takeIf { it.isNotEmpty() && it != "none" } ?: return null
    // Mushroom's list has one name more than HA's.
    if (s == "disabled-text") return ctx.theme.disabledTextColor
    HaStateColor.cssColor(ctx, s)?.let { return it }
    MUSHROOM_RGB_TRIPLET.matchEntire(s)?.let { m ->
        val r = m.groupValues[1].toInt().coerceIn(0, 255)
        val g = m.groupValues[2].toInt().coerceIn(0, 255)
        val b = m.groupValues[3].toInt().coerceIn(0, 255)
        return android.graphics.Color.rgb(r, g, b)
    }
    return null
}

/** The views of a Mushroom template tile, for live updates and tests. */
internal class MushroomTemplateViews(
    val row: LinearLayout,
    val avatar: FrameLayout,
    val icon: MdiIconView,
    val picture: ImageView,
    val badge: FrameLayout,
    val badgeIcon: MdiIconView,
    val primary: TextView,
    val secondary: TextView,
) {
    var centerRow: ((available: Int, paddingTop: Int, grownPx: Int) -> Unit)? = null
    var placeLabels: (() -> Unit)? = null
    var placeIcon: (() -> Unit)? = null
    var iconColor: Int = 0
    var badgeColor: Int = 0
}
