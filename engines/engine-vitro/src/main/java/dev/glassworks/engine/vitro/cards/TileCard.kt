/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.showRelativeOr
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.SmallPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.ui.StateDraws

/**
 * Native HA `tile` card + Tier 2 HACS fast-path for `custom:mushroom-entity-card`, `custom:mushroom-light-card`,
 * `custom:mushroom-fan-card`, `custom:mushroom-cover-card` and `custom:mushroom-template-card`.
 *
 * [config] is internal for the features (TileCardFeatures.kt) and the Mushroom template layout (MushroomTileLayout.kt).
 */
class TileCardView(ctx: VitroCardContext, internal val config: CardConfig) : CardSurface(ctx), CssMinContent, dev.glassworks.engine.vitro.ui.ExactHeight, dev.glassworks.engine.vitro.ui.LaysOutFromOriginY {
    // HA's tile and Mushroom's cards lay their content out from the card's outer edge.
    override val contentInsideBorder: Boolean get() = false
    /**
     * [ctx], [observe], [renewing] and [track] for the features (TileCardFeatures.kt) and the Mushroom template layout
     * (MushroomTileLayout.kt): their extensions can't reach a protected member.
     */
    internal val cardContext: VitroCardContext get() = ctx
    internal fun observeState(entityId: String, onState: (EntityState?) -> Unit) = observe(entityId, onState)
    internal fun renewingSubscription(subscribe: () -> (() -> Unit)) = renewing(subscribe)
    internal fun trackHandle(unsub: () -> Unit) = track(unsub)
    /** Live state binders for the inline features added by [addExtraFeatures]. */
    internal val featureBinders = ArrayList<(EntityState?) -> Unit>()
    internal var refreshFeatureLayout: (() -> Unit)? = null

    /** Features that wait while the card does ([paused]: culled, hidden, the screen off): a trend graph's minute redraw. */
    internal val featurePausers = ArrayList<(Boolean) -> Unit>()
    /**
     * What a feature forgets while HA's not-found warning stands in for the tile (a trend graph's or a forecast's
     * subscription that was refused): hui-tile-card renders `hui-warning` alone then and drops its features, so the
     * feature it renders when the entity comes back is a new one. Internal for TileCardFeatures.kt.
     */
    internal val featureResets = ArrayList<() -> Unit>()
    /** Mushroom's off color, from the card scope in force while the card is built. */
    private val mushroomDisabled = mushroomDisabledColor(ctx)
    /** Mushroom's warning color, for its unavailable badge (read while built: the card scope is the build's). */
    private val mushroomWarning = if (config.type.startsWith("custom:mushroom-")) mushroomWarningColor(ctx) else 0
    /** Mushroom's danger color, for its entity-not-found badge. */
    private val mushroomDanger = if (config.type.startsWith("custom:mushroom-")) mushroomDangerColor(ctx) else 0
    private val iconBadge = MdiIconView(ctx.context)
    private val iconWrap = LinearLayout(ctx.context)

    /**
     * [v] is the tile's icon (HA's `ha-tile-icon`), whose action HA keeps while the entity is unavailable: it isn't one
     * of the card's controls (`ha-control-*`), which HA disables then. Tests (the parity harness's disabled-control taps).
     */
    internal fun isIconView(v: View): Boolean = v === iconWrap
    // ha-tile-info's spans (`text-overflow: ellipsis; overflow: hidden; white-space: nowrap`, ha-tile-info.ts:130-138, the
    // same in a vertical tile; Mushroom's state-info the same, src/shared/state-info.ts:43-61): cut where GeckoView cuts
    // them, and at their box, not ellipsized, where not even the first letter fits before the ellipsis ([CutNameText]).
    internal val verticalInfo = config.raw.optBoolean("vertical", false) || config.raw.optString("layout") == "vertical"
    /** Mushroom 5.3.0 `--mush-*` theme sizes for non-template Mushroom cards drawn here (#3802). */
    internal val mushroomSizes: MushroomSizes? =
        if (config.type.startsWith("custom:mushroom-") && config.type != MUSHROOM_TEMPLATE) MushroomSizes(ctx) else null
    internal val infoStyle = TileInfoStyle(ctx, own = config.type == "tile", mushroom = mushroomSizes)
    // Each line box is `line-height`, whatever font draws it: a Hebrew name stands on a Latin one's baseline (#4232).
    internal val titleView = infoStyle.primary.let { cutTextView(ctx, it.size, it.color, it.weight) }.also { it.ownFontLineHeight() }
    internal val stateView = infoStyle.secondary.let { cutTextView(ctx, it.size, it.color, it.weight) }.also { it.ownFontLineHeight() }

    /** The icon's corners where a theme sets them: `--ha-tile-icon-border-radius` on HA's tile, `--mush-icon-border-radius` on Mushroom cards drawn here. */
    private val iconCorners: CssCorners? get() = if (config.type == "tile") ctx.tileIconCorners() else mushroomSizes?.iconCorners

    /** The 20% oval behind the badge icon, kept so its tint can cross-fade instead of being replaced. */
    private val badgeOval = CornerShape(ctx.dp) { iconCorners }
    private var badgeColor: Int? = null
    private var badgeAnimator: ValueAnimator? = null

    /** The last real `brightness` (1..255) this tile saw, so an optimistic `on` restores it instead of 100%. */
    // Internal for TileCardFeatures.kt.
    internal var lastBrightness: Int? = null

    /** The Mushroom template card's views, when this tile renders `custom:mushroom-template-card`. */
    // Set by buildMushroomTemplate (MushroomTileLayout.kt).
    internal var mushroom: MushroomTemplateViews? = null

    /** HA's `ha-tile-badge` / Mushroom's `mushroom-badge-icon` over the icon's top-right ([renderTileBadge]). */
    // Made the first time a state shows them ([badge]), as most tiles never do.
    private val tileBadgeFill: GradientDrawable by lazy {
        (if (mushroomSizes != null) CornerShape(ctx.dp) { mushroomSizes.badgeCorners } else GradientDrawable().apply { shape = GradientDrawable.OVAL })
            .apply { setColor(0xFFFF9800.toInt()) }
    }
    private var tileBadgeIcon: MdiIconView? = null
    private var unavailableBadge: FrameLayout? = null

    /** `show_entity_picture`: the entity's picture in the icon's place (a 36 px rounded square), once it has loaded. */
    private var pictureView: ImageView? = null
    private var pictureUrl: String? = null
    private val smallPicture = SmallPicture(ctx, this) { (pictureView?.width ?: 0) to (pictureView?.height ?: 0) }
    /** The picture the card wants, one that failed too: it may still come, once Home Assistant is back. */
    private var pictureWanted: String? = null

    /** The box the icon, the picture and the badge share; null for a Mushroom template card, which has neither. */
    internal var iconFrame: FrameLayout? = null

    /** The badge, made (hidden, over the icon's top-right) the first time it shows. */
    private fun badge(): FrameLayout = unavailableBadge ?: FrameLayout(ctx.context).apply {
        visibility = GONE
        background = tileBadgeFill
        val icon = MdiIconView(ctx.context).apply { setIcon("mdi:exclamation-thick", Color.WHITE) }
        tileBadgeIcon = icon
        val badgeIconPx = ctx.px(mushroomSizes?.badgeIconSizeDp ?: 12f)
        val badgePx = ctx.px(mushroomSizes?.badgeSizeDp ?: 16f)
        addView(icon, LayoutParams(badgeIconPx, badgeIconPx, Gravity.CENTER))
        // Last in the box, over the icon and the picture.
        iconFrame?.addView(this, LayoutParams(badgePx, badgePx, Gravity.TOP or Gravity.END).apply {
            topMargin = -ctx.px(3f); rightMargin = -ctx.px(3f)
        })
        unavailableBadge = this
    }

    /** The picture, made (hidden, over the icon and under the badge) the first time one loads. */
    private fun picture(): ImageView = pictureView ?: ImageView(ctx.context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        visibility = GONE
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        // Right after the icon's box: under a badge made before it.
        iconFrame?.addView(this, 1, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        pictureView = this
    }

    /** The zones this tile follows for its badge ([followZones]); declared before the first draw, in the constructor. */
    private val followedZones = HashSet<String>()

    /** The tile's `time_format`: how its `state-display` shows a timestamp (hui-tile-card.ts:279), or null. */
    private val timeFormat: String? = dev.glassworks.engine.vitro.data.HaTimestamp.format(config.raw.opt("time_format"))

    /**
     * The tile's state line when it changes on its own (a relative time, a timer counting down), for [TimestampText] to
     * draw again each second while on screen; null when it doesn't (or the state is hidden).
     */
    private val tileStateTicking: (EntityState, Long) -> String? = { s, now ->
        if (config.raw.optBoolean("hide_state", false)) null
        else HaStateDisplay.of(s, HaStateDisplay.contentOf(config.raw.opt("state_content")), now, ctx.haConfig(), timeFormat = timeFormat).takeIf { it.tickMs != null }?.text
    }

    /** HA draws the tile icon's tinted shape only when the icon has an action. */
    private var iconInteractive = true

    /** The icon's action is HA's toggle (its default for the domains that have one). */
    private var iconToggles = false

    /** HA's `hui-warning` while the tile's entity doesn't exist ([showEntityNotFound]), else null. */
    internal val missingWarning: View? get() = entityNotFoundView

    /** The tile's primary sits in HA's 32 px fixed-info-height box ([buildTile]). */
    internal var fixedInfoTitle = false

    /** HA's tile's `ha-tile-container` (its info row and features), placed against the card's edge in [measureCard]. */
    internal var tileContainer: LinearLayout? = null
    internal var featureTracks: TileFeatureViews? = null
    internal val containerMarginPx: Float get() = laidBorderPx - cardTheme.cardBorderWidthDp * ctx.dp

    /** A Mushroom card's content column, where mushroom-card's host is ([exactInfoBoxes]); null for a tile. */
    internal var mushroomColumn: View? = null

    /** The features slot beside the info (`features_position: inline`), sized to HA's half-card width. Internal for TileCardFeatures.kt. */
    internal var inlineFeatures: View? = null

    override val exactHeightPx: Float get() = tileExactHeightPx(ctx, tileContainer, verticalInfo, fixedInfoTitle, titleView, stateView)

    private var minContentPx = -1
    private var minContentExact = Float.NaN

    /**
     * The tile's CSS min-content width, what a layout-card grid's `1fr` column never goes below ([CssMinContent]). The
     * lines of ha-tile-info are `white-space: nowrap` (the ellipsis cuts them, they never wrap), so the narrowest the
     * tile lays out without overflowing is its natural width: the icon and the longer of its two lines, with the
     * padding. A horizontal tile's info column takes its width from a weight, which an unspecified measure gives 0, so
     * the lines' own widths are added to what is left. A card that isn't a tile (Mushroom's, whose lines wrap by their
     * own rules) tells nothing (0). Measured once per layout pass.
     */
    override fun minContentWidthPx(): Int {
        if (!isTile || mushroom != null || missingWarning != null) return 0
        if (minContentPx < 0) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            measure(unspecified, unspecified)
            var w = measuredWidth
            val info = titleView.parent as? View
            if (info != null) {
                val lines = listOf(titleView, stateView).filter { it.visibility != GONE }.onEach { it.measure(unspecified, unspecified) }
                w += ((lines.maxOfOrNull { it.measuredWidth } ?: 0) - info.measuredWidth).coerceAtLeast(0)
                minContentExact = tileMinContentExactPx(w, lines)
            }
            minContentPx = w
        }
        return minContentPx
    }

    override fun minContentExactPx(): Float = minContentWidthPx().let { if (it == 0 || minContentExact.isNaN()) it.toFloat() else minContentExact }

    override fun requestLayout() {
        minContentPx = -1
        super.requestLayout()
    }

    /**
     * A Mushroom template card's content centered as the web centers it: its margin box (the box less `.container`'s
     * -1 px margins, [measureCard]) in the card's padding box. [FrameLayout] centers the box and then shifts it by the
     * top margin less the bottom margin, which at 1.5x (0 and -1) is a whole px down where the web's margin box sits
     * exactly. A vertical card in a grid row, whose padding card-mod sets, drew its icon and info a px low (device
     * parity run: `mushroom-template-vertical-grid`, w498 ink 15.4 %), and its centered neighbor didn't.
     */
    override fun layOutFromOriginY() { if (isTile && mushroom == null) alignTileOriginY(ctx, iconFrame, iconBadge, verticalInfo, fixedInfoTitle, titleView, stateView); readTrendGraphOrigins() }
    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        // The icon over the lines stands in the middle of the card, the lost px over and under it.
        if (verticalInfo && kotlin.math.abs(grownPx) > 1) mushroomColumn?.offsetTopAndBottom(grownPx / 2)
        if (!verticalInfo) tileContainer?.let {
            dev.glassworks.engine.vitro.ui.ExactOrigin.alignTile(this, it, cardTheme.cardBorderWidthDp, 10f)
            dev.glassworks.engine.vitro.ui.ExactOrigin.alignTileText(this, cardTheme.cardBorderWidthDp, 10f, titleView, stateView)
        }
        layOutFromOriginY()
        spillIcon()
        tileContainer?.let { snapTileState(it) }
        featureTracks?.let { layoutFeatureTracks(it) }
        if (verticalInfo && mushroomColumn != null) snapMushroomTileIcon(iconBadge, unavailableBadge, titleView, stateView)
        val row = mushroom?.row ?: return
        val lp = row.layoutParams as? FrameLayout.LayoutParams ?: return
        if (row.visibility == GONE || lp.gravity and Gravity.VERTICAL_GRAVITY_MASK != Gravity.CENTER_VERTICAL) return
        val free = (bottom - top) - paddingTop - paddingBottom - row.measuredHeight - lp.topMargin - lp.bottomMargin
        val want = paddingTop + kotlin.math.floor(free / 2f + 0.5f).toInt() + lp.topMargin
        if (want != row.top) row.offsetTopAndBottom(want - row.top)
    }

    // Outside fixed grid rows, center both lines together before rounding the negative border margins.
    private fun snapTileState(container: View) {
        if (verticalInfo || titleView.visibility != VISIBLE || stateView.visibility != VISIBLE || missingWarning != null) return
        if (!exactFeatureSlot(this).isNaN()) return
        // GeckoCutText already centers tall web fonts inside the line box at draw time.
        if (stateView is GeckoCutText && stateView.lineBoxShiftPx != 0) return
        val labels = stateView.parent as View
        val row = labels.parent as View
        val dp = ctx.dp
        val below = container.height - row.height
        val box = GeckoSnap.au((height - paddingTop - paddingBottom - below - borderPastTopPx(BORDER_BOTTOM)).toFloat(), dp)
        val start = (paddingTop - GeckoSnap.topIn(labels, this)) * GeckoSnap.perPx(dp)
        val primary = infoStyle.primary.boxAu(titleView, 1.6f, dp)
        val secondary = infoStyle.secondary.boxAu(stateView, 1.2f, dp)
        val top = start + (box - primary - secondary) / 2 + primary
        stateView.baselineAt(GeckoSnap.snap(top + GeckoSnap.baselineInLine(stateView.paint, secondary, dp), dp))
    }

    /** Whether the icon (with its badge) runs past the card's edges, and the card lets it show there ([spillIcon]). */
    internal var iconSpills = false
        private set

    /**
     * HA's tile clips nothing at its card's edges: `ha-card` has no `overflow: hidden`, and ha-tile-container's only
     * clip is its `.background` (the ripple's). The 36 px icon doesn't shrink (`flex: none`), so in a cell narrower than
     * the padding and the icon (a grid card's 44 px column at 150 px) the icon's disc and its `ha-tile-badge` (16 px,
     * `top: -3px; right: -3px` round the icon) show past the card's right edge, over the gap to the next card. Vitro's
     * card clipped them at its edge: the badge's right third went (device parity run, `w150/t-grid-available-to-unavailable`,
     * SSIM 0.40). While the icon reaches past an edge the card lets its content spill ([CardSurface.contentSpills]);
     * a tile whose icon fits keeps its clip, as every tile wider than about 50 px does.
     */
    private fun spillIcon() {
        mushroom?.let { return spillTemplate(it) }
        if (!isTile) return
        val frame = iconFrame ?: return
        val spills = reachesPastEdge(frame) || unavailableBadge?.let { reachesPastEdge(it) } == true
        if (spills == iconSpills) return
        iconSpills = spills
        // A row of the tile's buttons may run past the card too ([RowSpill]): what's round both clips again once neither does.
        val spill = iconSpill ?: dev.glassworks.engine.vitro.ui.CardSpill(frame).also { iconSpill = it }
        if (spills) spill.spill() else spill.unspill()
    }

    private var iconSpill: dev.glassworks.engine.vitro.ui.CardSpill? = null
    private var templateSpill: dev.glassworks.engine.vitro.ui.CardSpill? = null

    /** Mushroom's template card clips nothing either: in a row's 56 px, card_mod padding pushes its texts past the card's end. */
    private fun spillTemplate(m: MushroomTemplateViews) {
        val spills = m.primary.text.isNotBlank() && reachesPastEdge(m.primary) || m.secondary.text.isNotBlank() && reachesPastEdge(m.secondary) ||
            reachesPastEdge(m.avatar)
        if (spills) (templateSpill ?: dev.glassworks.engine.vitro.ui.CardSpill(m.row).also { templateSpill = it }).spill() else templateSpill?.unspill()
    }

    /** What [spillIcon] measures each layout, kept: the card's layout runs for every card on every pass. */
    private val spillRect = Rect()

    /** Whether the visible [v] (the icon, its badge) reaches past the card's edges. */
    private fun reachesPastEdge(v: View): Boolean {
        if (v.visibility != VISIBLE || v.width == 0 || !isDescendant(v)) return false
        val r = spillRect
        r.set(0, 0, v.width, v.height)
        offsetDescendantRectToMyCoords(v, r)
        return r.left < 0 || r.top < 0 || r.right > width || r.bottom > height
    }

    private fun isDescendant(v: View): Boolean {
        var p = v.parent
        while (p is View) {
            if (p === this) return true
            p = p.parent
        }
        return false
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        (tileContainer ?: mushroom?.row)?.let { container ->
            // ha-tile-container.ts:118 and Mushroom 5's template-card.ts both subtract the CSS border
            // from the painted (floored) border. At 1.5x the box extends half a pixel past each edge.
            val over = containerMarginPx
            val near = kotlin.math.floor(over + 0.5f).toInt()
            val far = -kotlin.math.floor(-over + 0.5f).toInt()
            placeInBorder(container, over)
            tileContainer?.let { column ->
                // Keep the whole text run at the CSS start edge. The feature track snaps to the
                // view, but the handle inside it snaps independently from the original edges.
                if (!verticalInfo) {
                    val pad = 10f * ctx.dp
                    val afterIcon = (36f * ctx.dp - ctx.px(36f)) + (pad - ctx.px(10f))
                    val start = when {
                        dev.glassworks.engine.vitro.ui.pageRtl(this) -> far - over
                        afterIcon == 0f -> over - near
                        // alignTileText supplies the fraction of the icon's start. When the icon and
                        // gap take fractional space too, carry it from that snapped start (#4339).
                        else -> Math.round(over + pad) - near - ctx.px(10f) + afterIcon
                    }
                    (titleView.parent as TileLabelColumn).startOffsetPx = start
                    if (minContentPx > 0 && MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) giveLinesExactRoom(MeasureSpec.getSize(widthMeasureSpec))
                }
                for (i in 1 until column.childCount) {
                    val slider = column.getChildAt(i) as? HaHorizontalSliderView ?: continue
                    // featureLp truncates each 12 CSS px margin independently of the container.
                    val margins = slider.layoutParams as MarginLayoutParams
                    val inset = 12f * ctx.dp
                    slider.tileEdges(over - near + (inset - margins.leftMargin), far - over - (inset - margins.rightMargin))
                }
            }
        }
        val heightSpec = tileHeightSpec(heightMeasureSpec)
        mushroomColumn?.let { placeColumnInSides(it, containerMarginPx, MeasureSpec.getMode(heightSpec) != MeasureSpec.EXACTLY) }
        val widthSpec = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST) {
            MeasureSpec.makeMeasureSpec(resolveSize(tilePreferredWidthPx(suggestedMinimumWidth), widthMeasureSpec), MeasureSpec.EXACTLY)
        } else {
            widthMeasureSpec
        }
        inlineFeatures?.let { slot ->
            if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
                // ha-tile-container `.container.inline ::slotted([slot=features-inline])`:
                // width: calc(50% - var(--column-gap, 0px) / 2 - 12px); --column-gap is 8px in a sections view, 0px outside.
                val colGap = ctx.featureColumnGapCss
                // Snap the two edges separately. The negative margins extend equally past the card
                // before snapping, so the 50% line still passes through the card's true midpoint.
                val cardW = MeasureSpec.getSize(widthSpec)
                val outer = tileContainer?.layoutParams as? MarginLayoutParams
                // A Mushroom template card's row lies inside a thick border, and inside what a side has more ([placeInBorder]).
                val inside = containerMarginPx
                val far = cardW - (outer?.rightMargin ?: (maxOf(-kotlin.math.floor(-inside + 0.5f).toInt(), 0) + borderEndsPastTopPx.second))
                val start = Math.round((cardW + borderEndsPastTopPx.first - borderEndsPastTopPx.second) / 2f + (colGap / 2f + 12f) * ctx.dp)
                val w = (far - start).coerceAtLeast(0)
                if (slot.layoutParams.width != w) slot.layoutParams.width = w
                keepAtRowEnd(slot, start - (outer?.leftMargin ?: (maxOf(kotlin.math.floor(inside + 0.5f).toInt(), 0) + borderEndsPastTopPx.first)))
            }
        }
        super.measureCard(widthSpec, heightSpec)
        // A box that changed asks for a layout of the lines: they measure again with it. The whole card, not the lines
        // alone: whether a line takes Gecko's cut depends on each measure its row gives it in a pass (an earlier, looser
        // spec sets [GeckoCutText]'s Gecko state, which the last, exact one uses), so a line measured again by itself at
        // its last spec keeps Android's "…" instead (tried 2026-12-04: "Upstairs G…" for GeckoView's "Upstairs Gu…").
        if (exactInfoBoxes(widthSpec)) super.measureCard(widthSpec, heightSpec)
        // Its views stay as measured: only the card takes the px or two its cut sizes lost.
        grownPx = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY) 0 else mushroomLostPx()
        if (grownPx != 0) setMeasuredDimension(measuredWidth, measuredHeight + grownPx)
    }

    /** What the last measure made a Mushroom card taller than its views ([mushroomLostPx]). */
    private var grownPx = 0

    /**
     * Whether a Mushroom card rendered by [TileCardView] fills a taller slot (`ha-card { height: 100% }`), matching
     * Mushroom 5.3.0: `custom:mushroom-template-card` always fills; entity/light/fan/cover cards fill only when
     * `fill_container: true`, inside a sections grid (`layout="grid"`), or given a non-`auto` `card_mod` `height` (#4234).
     */
    internal val mushroomCardFillsContainer: Boolean
        get() = config.type == MUSHROOM_TEMPLATE ||
            !config.type.startsWith("custom:mushroom-") ||
            MushroomAppearance.of(config.raw).fillContainer ||
            ctx.cardLayout == "grid" ||
            activeCardMod.fixedHeight.let { it != null && it != "auto" }

    /**
     * A Mushroom card's info lines cut at the box GeckoView gives them, to a fraction of a px ([GeckoCutText.exactBox]),
     * as GlanceGrid gives its lines theirs. The box is what's left of the card's container (mushroom-card's host, or the
     * template card's `.container`: `margin: calc(-1 * var(--ha-card-border-width, 1px))`, Mushroom 5.3.0
     * src/shared/card.ts:36 and src/cards/template-card/template-card.ts:649) once the padding, icon and gap are
     * taken: the card's exact width, less its padding and the border GeckoView draws, plus the variable on each side. A grid card's
     * cell is a fraction of a px ([GridCardLayout.exactWidth]: 106.5 px where Vitro's cell is 106 or 107), and the
     * template card's container keeps the card's whole px, so the box is the layout's plus what they leave out:
     * "Living …" in a 77.5 px box where Vitro's is 77, "Bedroo…" in 83.5 where it's 82 (device parity run,
     * `w150/mushroom-template-empty-parts` and `-vertical-grid`). Lines that span the info's whole box only: the
     * horizontal layout's, and the template card's (a vertical tile's lines are as wide as their text). True when a
     * box changed.
     */
    private fun exactInfoBoxes(widthMeasureSpec: Int): Boolean {
        if (!config.type.startsWith("custom:mushroom-") || MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) return false
        val m = mushroom
        // The template card's `.container`, else the column a Mushroom card's content fills (its host's place).
        val container = m?.row ?: mushroomColumn ?: return false
        val texts = if (m != null) listOf(m.primary, m.secondary) else if (verticalInfo) return false else listOf(titleView, stateView)
        if (container.measuredWidth <= 0) return false
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val card = GridCardLayout.exactWidth(this)?.takeIf { kotlin.math.abs(it - w) < 1f } ?: w.toFloat()
        // Inside the card's padding (a card-mod `padding` on ha-card: the container sits in it, `padding: 8px 14px`
        // on `mushroom-template-picture`).
        val delta = card - paddingLeft - paddingRight - 2 * containerMarginPx - borderAcrossPastTopPx() - container.measuredWidth
        var changed = false
        for (t in texts) {
            if (t !is GeckoCutText) continue
            val box = if (kotlin.math.abs(delta) < 0.001f) null else t.measuredWidth - t.compoundPaddingLeft - t.compoundPaddingRight + delta
            if (t.exactBox != box) {
                t.exactBox = box
                changed = true
            }
        }
        return changed
    }

    // Declared before `init`: the first render runs while the card is built and sets them.
    /** The state this tile last drew, for [timerJustFinished]. */
    private var lastTileState: EntityState? = null

    /** The icon pulses ([updatePulse]), started while on screen. */
    private var pulsing = false
    private var pulseAnimator: ValueAnimator? = null
    private var timerBlink: ValueAnimator? = null

    /** How many timer blinks this tile started, for tests. */
    internal var blinksStarted = 0
        private set

    /** The pulse is animating now (drawn and pulsing), for tests. */
    internal val isPulseRunning: Boolean get() = pulseAnimator != null

    /**
     * The card's and its icon's actions as built ([buildTile]), turned off while a Mushroom card's entity is missing.
     * Declared before `init`, whose first render sets them.
     */
    private var mushroomActionsOn = true
    private var builtActions: (() -> Unit)? = null

    init {
        if (config.type == MUSHROOM_TEMPLATE) buildMushroomTemplate() else buildTile()
    }

    // Mushroom 5 lays its own padding inside the card: card-mod padding on ha-card adds to it.
    override fun clearDefaultInnerPadding() {
        if (mushroom == null) super.clearDefaultInnerPadding()
    }

    private var modFont: String? = null // card-mod's last `font-size` ([onCardModApplied]); null: none
    private var modSizing = TileModSizing()
    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        // ha-tile-info and Mushroom's mushroom-state-info set their own primary/secondary font sizes (#3310).
        // Only HA's tile card needs a relayout here, for its icon strut (`ExactOrigin.tileSvgInsetAu`) and card_mod
        // height/position (#3481).
        if (!isTile) return
        val resized = mod.tileSizing().let { s -> (s != modSizing).also { modSizing = s } }
        if (mod.fontSizeCss == modFont) return if (resized) requestLayout() else Unit
        modFont = mod.fontSizeCss
        requestLayout()
    }

    private fun buildTile() {
        val mush = mushroomSizes
        val pad = ctx.px(mush?.spacingDp ?: 10f)
        val vertical = verticalInfo
        // HA's own vertical tile (ha-tile-container `.vertical`), not a Mushroom card drawn with the tile's parts.
        val tileVertical = vertical && isTile
        // hui-tile-card's `fixedInfoHeight` (`layout === "grid" && grid_options.rows !== "auto"`, HA 2026.8+): a vertical
        // tile in a sections grid reserves its info block (`.vertical.fixed-info-height`): a 2 px gap, a 48 px info
        // block (`--ha-space-12`) and a 32 px primary line box (`--ha-space-8`), so sibling tiles line up.
        val fixedInfo = tileVertical && ctx.cardLayout == "grid" && haHas(HaChange.TILE_FIXED_INFO_HEIGHT) &&
            config.raw.optJSONObject("grid_options")?.opt("rows") != "auto"
        val row = dev.glassworks.engine.vitro.ui.MirrorLinearLayout(ctx.context).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (vertical) Gravity.CENTER else Gravity.CENTER_VERTICAL
            // hui-tile-card's `.content`: `min-height: 56px; padding: 0 10px`, children centred, so the 36.8 px info
            // column fits in 56 px (a 10 px top and bottom padding would make the tile 56.8). `.vertical`:
            // `padding: 10px var(--ha-space-2)`. Horizontal Mushroom cards keep zero vertical padding and express
            // `padding: var(--spacing)` through `minimumHeight`, so compact themes shrink below 56 px while thick
            // card borders still center the content when the slot is shorter than the natural row height (#3802, #4125).
            when {
                tileVertical -> setPadding(ctx.px(8f), pad, ctx.px(8f), pad)
                vertical -> setPadding(pad, pad, pad, pad)
                else -> setPadding(pad, 0, pad, 0)
            }
            minimumHeight = if (mush != null && !vertical) {
                val app = MushroomAppearance.of(config.raw)
                val iconH = if (app.iconType == "none") 0f else mush.iconSizeDp
                val infoH = (if (app.primaryInfo == "none") 0f else ctx.scaledSp(mush.primary.line)) +
                    (if (app.secondaryInfo == "none") 0f else ctx.scaledSp(mush.secondary.line))
                ctx.px(maxOf(iconH, infoH) + 2f * mush.spacingDp)
            } else if (mush == null) {
                ctx.px(56f)
            } else {
                0
            }
        }

        val badgeSize = ctx.px(mush?.iconSizeDp ?: 36f)
        iconWrap.apply {
            gravity = Gravity.CENTER
            if (mush != null) {
                setPadding(0, 0, 0, 0)
                val sym = ctx.px(mush.iconSymbolSizeDp)
                addView(iconBadge, LinearLayout.LayoutParams(sym, sym))
            } else {
                val iconPad = ctx.px(8f)
                setPadding(iconPad, iconPad, iconPad, iconPad)
                addView(iconBadge, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
        }
        // ha-tile-badge: a 16 px orange disc with a 12 px exclamation over the shape's top-right while unavailable.
        // The picture and the badge join it when first shown ([picture], [badge]).
        val iconFrame = dev.glassworks.engine.vitro.ui.MirrorFrameLayout(ctx.context).apply {
            clipChildren = false
            clipToPadding = false
            addView(iconWrap, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        this.iconFrame = iconFrame
        row.clipChildren = false
        row.clipToPadding = false
        row.addView(iconFrame, LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
            // The content's `gap`: 10 px (or `--spacing` for Mushroom), or 2 px with a fixed info height.
            when {
                tileVertical -> bottomMargin = ctx.px(if (fixedInfo) 2f else 10f)
                vertical -> bottomMargin = pad // mushroom-state-item's `gap: var(--spacing)`
                else -> marginEnd = pad
            }
        })

        val labels = TileLabelColumn(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START
            titleView.maxLines = 1
            titleView.ellipsize = TextUtils.TruncateAt.END
            stateView.maxLines = 1
            stateView.ellipsize = TextUtils.TruncateAt.END
            // ha-tile-info: 14 px / 500 on a 22.4 px line over 12 px on a 14.4 px line, both centered in their box.
            titleView.gravity = Gravity.CENTER_VERTICAL or (if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START)
            stateView.gravity = titleView.gravity
            if (vertical) for (line in listOf(titleView, stateView)) (line as? GeckoCutText)?.centreExactly = true
            titleView.setCssLetterSpacing(infoStyle.primary.spacingEm)
            stateView.setCssLetterSpacing(infoStyle.secondary.spacingEm)
            // ha-tile-info's fixed-height cell: the primary centred in its 32 px box, 2 px over the secondary, the
            // block at least 48 px tall and centred (`justify-content: center`), so a hidden state keeps the height.
            if (fixedInfo) {
                gravity = Gravity.CENTER
                minimumHeight = ctx.px(48f)
            }
            addView(titleView, LinearLayout.LayoutParams(if (vertical) WRAP_CONTENT else MATCH_PARENT,
                tilePrimaryBoxPx(ctx, tileLinePx(ctx, infoStyle).first, fixedInfo)))
            // With hide_state, hui-tile-card still renders an empty `<span slot="secondary">` (lit's `nothing` is
            // truthy): in a fixed info height it keeps its 2 px gap at 0 px, so the 32 px primary sits 7 px down the
            // 48 px block, not 8.
            val emptySecondary = fixedInfo && config.raw.optBoolean("hide_state", false)
            addView(stateView, LinearLayout.LayoutParams(if (vertical) WRAP_CONTENT else MATCH_PARENT,
                if (emptySecondary) 0 else tileSecondaryBoxPx(ctx, infoStyle, tileVertical && !fixedInfo)).apply {
                if (fixedInfo) topMargin = ctx.px(2f)
            })
        }
        fixedInfoTitle = fixedInfo
        row.addView(labels, LinearLayout.LayoutParams(if (vertical) WRAP_CONTENT else 0, WRAP_CONTENT, if (vertical) 0f else 1f))

        val entityId = config.entity
        val features = buildFeatures(row, entityId, pad, vertical) {
            row.setPaddingRelative(pad, 0, 0, 0)
            (labels.layoutParams as LinearLayout.LayoutParams).marginEnd = pad
        }
        val rootCol = features.rootCol
        addView(rootCol, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // Mushroom's cards drawn here keep their own container: mushroom-card's host runs past the card's border as
        // ha-tile-container does, but laid out so, a stack of them ends a px shorter than HA's (host harness,
        // `s1/d-mushroom-dense`). Their info lines take the box it gives instead ([exactInfoBoxes]).
        if (isTile) tileContainer = rootCol else mushroomColumn = rootCol

        // HA's `hui-tile-card`: the body opens more-info; the icon toggles what can be toggled.
        val base = if (isTile) null else MushroomActions.ofCard(config.type, config.raw)
        val tapAction = base?.tap ?: ActionConfig.parse(config.raw.actionOf("tap_action"), "more-info")
        // HA's tile icon acts (and draws its tinted shape) only when it has an action: its icon_tap_action, or a
        // toggle / press for the domains that have one. Otherwise a tap on it is a tap on the card.
        val iconDefault = if (entityId?.substringBefore('.') in ICON_TOGGLE_DOMAINS || entityId?.substringBefore('.') in PRESS_DOMAINS) "toggle" else "none"
        val iconTapAction = if (isTile) ActionConfig.parse(config.raw.actionOf("icon_tap_action"), iconDefault) else ActionConfig("none")
        // The tile icon's own hold and double tap (getTileIconActionConfig); a Mushroom card's icon drawn here has no action.
        val iconHoldAction = if (isTile) ActionConfig.parse(config.raw.actionOf("icon_hold_action"), "none") else ActionConfig("none")
        val iconDoubleTap = if (isTile) ActionConfig.doubleTap(config.raw, "icon_double_tap_action") else null
        // hasTileIconAction: any of the icon's three.
        iconInteractive = iconTapAction.action != "none" || iconHoldAction.action != "none" || iconDoubleTap != null
        iconToggles = iconTapAction.action == "toggle"
        // getTileActionDefaults gives the tile no hold action: HA's action handler takes a long press as a tap.
        val holdAction = base?.hold ?: ActionConfig.parse(config.raw.actionOf("hold_action"), "none")
        val doubleTap = ActionConfig.doubleTap(config.raw)
        // hasTileCardAction: with no tap, hold or double tap, ha-tile-container has no button role and its ripple is off.
        val cardInteractive = !isTile || tapAction.action != "none" || holdAction.action != "none" || doubleTap != null
        val actions = TileActions(tapAction, holdAction, doubleTap, iconTapAction, iconHoldAction, iconDoubleTap)

        builtActions = { bindTileActions(cardInteractive, actions, entityId) }
        bindTileActions(cardInteractive, actions, entityId)
        if (entityId != null) {
            observe(entityId, { isTile && StateDraws.mayWait(config) }) { s ->
                val missing = s == null && ctx.store.isMissing(entityId)
                if (isTile) {
                    // hui-tile-card renders hui-warning instead of itself while its entity doesn't exist, and its
                    // features anew once it does ([featureResets]).
                    if (showEntityNotFound(missing)) {
                        featureBinders.forEach { it(null) }
                        featureResets.forEach { it() }
                        return@observe
                    }
                } else {
                    // renderNotFound's `mushroom-state-item disabled` has no action handler: no tap, hold or icon action
                    // while the entity is missing, and they're back once it appears.
                    setMushroomActions(!missing)
                    if (missing) {
                        // A Mushroom card draws its own `renderNotFound`, not HA's warning.
                        renderMushroomNotFound(entityId)
                        return@observe
                    }
                }
                renderTileBadge(s)
                renderState(s)
                if (isTile) {
                    updatePulse(s)
                    // hui-tile-card's willUpdate: a timer that just finished blinks its icon.
                    // HA blinks at the finish even off screen; a culled or hidden tile catches up later, so a finish
                    // older than a second is past and doesn't blink then.
                    if (s != null && s.domain == "timer" && timerJustFinished(lastTileState, s) &&
                        ctx.now() - (s.lastChanged * 1000).toLong() <= TIMER_BLINK_FRESH_MS) blinkTimerFinished()
                    lastTileState = s
                }
                bindFeatures(features, s)
            }
        } else {
            titleView.text = config.name(null)?.ifEmpty { null } ?: config.title ?: "Tile"
            // No entity: the icon's action still needs a name, the tile's own or what it does.
            if (iconInteractive) iconWrap.contentDescription = config.name(null)?.ifEmpty { null } ?: config.title
                ?: ActionConfig.parse(config.raw.actionOf("icon_tap_action"), "none").action.replace('-', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
            stateView.visibility = GONE
            updateBadge(null, active = false)
        }
    }

    /** The tile's actions and its icon's, as [buildTile] read them. */
    private class TileActions(
        val tap: ActionConfig,
        val hold: ActionConfig,
        val doubleTap: ActionConfig?,
        val iconTap: ActionConfig,
        val iconHold: ActionConfig,
        val iconDoubleTap: ActionConfig?,
    )

    /** The card's tap and hold, and its icon's actions, as [buildTile] decided them. */
    private fun bindTileActions(cardInteractive: Boolean, actions: TileActions, entityId: String?) {
        val tapAction = actions.tap
        val holdAction = actions.hold
        isClickable = cardInteractive
        if (cardInteractive) {
            setGuardedClickListener { ctx.performAction(tapAction, entityId) }
            applyCardRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark) { cardRipple(tileColor(entityId?.let { ctx.store[it] })) }
        }
        bindHoldAction(holdAction, entityId)
        bindDoubleTapAction(if (cardInteractive) actions.doubleTap else null, entityId)
        if (iconInteractive) {
            iconWrap.isClickable = true
            applyHaRipple(iconWrap, 999f, ctx.theme.dark) { iconCorners }
            // ha-tile-icon[interactive]:active { transform: scale(1.2) }, over its 180 ms ease-in-out transition: the
            // icon and its badge grow while pressed.
            if (isTile) {
                // Beside the icon's hold and double tap (ActionGestures holds the view's one touch listener).
                ActionGestures.observe(iconWrap, "press") { _, ev ->
                    val frame = iconFrame
                    when (ev.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> frame?.animate()?.scaleX(1.2f)?.scaleY(1.2f)?.setDuration(180)?.setInterpolator(EASE_IN_OUT)?.start()
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                            frame?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(180)?.setInterpolator(EASE_IN_OUT)?.start()
                    }
                    false
                }
            }
            // hui-tile-card's _handleIconAction: an icon with only a hold or a double tap leaves its tap to the card's
            // tap_action, run at once (the icon's own handler already waited for its double tap).
            val iconTap = if (isTile && actions.iconTap.action == "none") tapAction else actions.iconTap
            iconWrap.setGuardedClickListener { ctx.performAction(iconTap, entityId) }
            if (isTile) {
                // The icon's own hold and double tap; without a hold its long press is its tap.
                iconWrap.bindHoldAction(ctx, actions.iconHold, entityId)
                iconWrap.bindDoubleTapAction(ctx, actions.iconDoubleTap, entityId)
            } else {
                // A Mushroom card drawn here keeps the card's hold and double tap on the icon (its mushroom-state-item).
                iconWrap.bindHoldAction(ctx, holdAction, entityId)
                iconWrap.bindDoubleTapAction(ctx, actions.doubleTap, entityId)
            }
        }
    }

    /** True when the HA this card shows draws [change] (or doesn't say: the current one). */
    // Internal for MushroomTileLayout.kt.
    internal fun haHas(change: HaChange): Boolean = HaRelease.has(change, ctx.haConfig())

    private fun renderState(s: EntityState?) {
        // HA's tile names an entity on a device "<device> <entity>" (the device alone for its main entity).
        titleView.setTextIfChanged((config.name(s) ?: config.entity?.let(HaDisplay::deviceEntityName) ?: s?.friendlyName ?: config.entity.orEmpty()).orNoLine())
        // `name: ""` (or `" "`, or `[]`): ha-tile-info's empty primary (Mushroom's state-info `.primary`) is an element with no
        // text and no height, so the state sits alone in the middle; a fixed info height still reserves the primary's
        // 32 px.
        if (config.type != MUSHROOM_TEMPLATE) titleView.visibility = if (titleView.text.isNotEmpty()) VISIBLE else if (fixedInfoTitle) INVISIBLE else GONE
        val hideState = config.raw.optBoolean("hide_state", false)
        // A fixed info height keeps the empty secondary in the layout (0 px tall, its 2 px gap): see [buildTile].
        stateView.visibility = if (!hideState) VISIBLE else if (fixedInfoTitle) INVISIBLE else GONE
        fitStateLine()
        when {
            // HA's <state-display>: the `state_content` parts (or the domain's own), joined by " · ". A relative time
            // ("In 3 hours") or a running timer is drawn again each second, while on screen.
            isTile && s != null -> ctx.showRelativeOr(
                stateView, s,
                HaStateDisplay.of(s, HaStateDisplay.contentOf(config.raw.opt("state_content")), ctx.now(), ctx.haConfig(), timeFormat = timeFormat).text,
                tileStateTicking,
            )
            // Mushroom's cards write HA's formatEntityState ("On") with their own percentages, and a timestamp
            // sensor's, a scene's or a button's state relative.
            config.type.startsWith("custom:mushroom-") ->
                ctx.showRelativeOr(stateView, s, s?.let { mushroomStateLine(config.type, it) } ?: "…", TimestampText.MUSHROOM)
            else -> stateView.setTextIfChanged(s?.formattedState() ?: "…")
        }
        if (isTile) renderPicture(s)
        updateBadge(s, active = s?.isActive == true)
        // The icon's own action, named for TalkBack as hui-tile-card's _computeIconLabel names it: "Toggle Desk lamp",
        // "Press Doorbell" or "Activate Movie night" for a toggle, else the name.
        if (iconInteractive) iconWrap.contentDescription = if (iconToggles) iconToggleLabel(titleView.text) else titleView.text
    }

    internal val isPulsing: Boolean get() = pulsing

    /**
     * hui-tile-card's `ha-tile-icon[data-domain="alarm_control_panel"][data-state="pending" | "arming" | "triggered"]`
     * and `[data-domain="lock"][data-state="jammed"]`: `animation: pulse 1s infinite`, the icon and its badge fading
     * out and back in each second. HA keeps it under reduced motion too (only the timer's blink has a reduced-motion rule).
     */
    private fun updatePulse(s: EntityState?) {
        val want = s != null && ((s.domain == "alarm_control_panel" && s.state in PULSE_ALARM_STATES) ||
            (s.domain == "lock" && s.state == "jammed"))
        if (want == pulsing) return
        pulsing = want
        syncPulse()
    }

    /** The pulse runs only while it's drawn: attached, shown and not waiting ([paused]: culled, its view hidden, the screen off). */
    private fun syncPulse() {
        if (pulsing && isAttachedToWindow && isShown && !paused) startPulse() else stopPulse()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (pulsing || pulseAnimator != null) syncPulse()
    }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        featurePausers.forEach { it(paused) }
        if (pulsing || pulseAnimator != null) syncPulse()
    }

    private fun startPulse() {
        if (!pulsing || pulseAnimator != null || !isAttachedToWindow) return
        val frame = iconFrame ?: return
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            interpolator = android.view.animation.LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { frame.alpha = pulseAlpha(it.animatedValue as Float) }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        iconFrame?.alpha = 1f
    }

    /**
     * `ha-tile-icon.timer-finished { animation: timer-finished-pulse 0.5s ease-in-out 2 }` with `50% { --tile-icon-color:
     * var(--error-color) }`. `--tile-icon-color` isn't a registered property, so it doesn't blend: it flips halfway
     * through each half of the keyframes, which ease-in-out leaves at 125 ms and 375 ms of each 500 ms run. The icon and
     * its shape are in the error color for those 250 ms, twice. Reduced motion (`--ha-animation-duration-none`) and an
     * animator scale of 0 skip it.
     */
    private fun blinkTimerFinished() {
        if (!isAttachedToWindow) return
        blinksStarted++
        timerBlink?.cancel()
        val error = ctx.theme.color("error-color")
        var showingError = false
        timerBlink = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { a ->
                runGuarded("frame") {
                    val on = a.animatedFraction < 1f && timerBlinkShowsError((a.animatedValue as Float) * 1000f)
                    if (on != showingError) {
                        showingError = on
                        paintTileIcon(if (on) error else null)
                    }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (showingError) paintTileIcon(null)
                    showingError = false
                    if (timerBlink === animation) timerBlink = null
                }
            })
            start()
        }
    }

    /** The tile icon and its shape in [color] for the timer's blink, or back in `--tile-color` (null). */
    internal fun paintTileIcon(color: Int?) {
        blinkColor = color
        val c = color ?: badgeColor ?: config.entity?.let { tileColor(ctx.store[it]) } ?: return
        iconBadge.tintColor = c
        if (iconWrap.background === badgeOval) badgeOval.setColor(withAlpha(c, 0.2f))
    }

    /** The timer's blink color while it shows ([paintTileIcon]): the icon's own tint and its fade wait until it's over. */
    private var blinkColor: Int? = null

    /** The icon's tint and its shape's, unless the timer's blink holds them ([blinkColor]). */
    private fun tintIcon(color: Int, shape: Boolean) {
        if (blinkColor != null) return
        iconBadge.tintColor = color
        if (shape) badgeOval.setColor(withAlpha(color, mushroomDisc(config.type, config.raw, config.entity?.let { ctx.store[it] })))
    }

    /** hui-tile-card's `_computeIconLabel` for an icon whose action is `toggle`. */
    private fun iconToggleLabel(name: CharSequence): String {
        // Formatted once per name: a render that keeps the name keeps the label.
        val n = name.toString()
        iconLabelCache?.let { (forName, label) -> if (forName == n && iconLabelStrings == HaText.version) return label }
        return iconToggleLabelOf(n).also { iconLabelCache = n to it; iconLabelStrings = HaText.version }
    }

    private var iconLabelCache: Pair<String, String>? = null
    private var iconLabelStrings = -1L

    private fun iconToggleLabelOf(name: String): String {
        if (!isTile) return "Toggle $name"
        val key = when (config.entity?.substringBefore('.')) {
            "button", "input_button" -> "ui.card.tile.icon_press"
            "scene" -> "ui.card.tile.icon_activate"
            else -> "ui.card.tile.icon_toggle"
        }
        return HaText.ui(key, "name" to name).ifEmpty { "Toggle $name" }
    }

    /**
     * Mushroom's `renderNotFound` (`utils/base-card.ts`): its usual card with a disabled `mdi:help` shape, an
     * `mdi:exclamation-thick` badge on `--rgb-danger`, the entity id as the primary line and "Entity not found" (Mushroom's
     * English; its other languages aren't bundled) as the secondary.
     */
    private fun setMushroomActions(on: Boolean) {
        if (on == mushroomActionsOn) return
        mushroomActionsOn = on
        if (on) {
            builtActions?.invoke()
        } else {
            isClickable = false
            isLongClickable = false
            foreground = null
            iconWrap.isClickable = false
            iconWrap.isLongClickable = false
            iconWrap.foreground = null
        }
    }

    private fun renderMushroomNotFound(entityId: String) {
        titleView.setTextIfChanged(entityId)
        titleView.visibility = VISIBLE
        stateView.visibility = VISIBLE
        stateView.setTextIfChanged("Entity not found")
        if (mushroomSizes == null) {
            val inset = ctx.px(6f)
            iconWrap.setPadding(inset, inset, inset, inset)
        }
        iconBadge.setIcon("mdi:help", iconBadge.tintColor)
        tintBadge(mushroomDisabled)
        val badge = badge()
        badge.visibility = VISIBLE
        tileBadgeFill.setColor(mushroomDanger)
        tileBadgeIcon?.let { it.visibility = VISIBLE; it.setIcon("mdi:exclamation-thick", Color.WHITE) }
    }

    /** This view draws HA's `tile` card (not a Mushroom card drawn with the tile's parts). */
    internal val isTile: Boolean get() = config.type == "tile"

    /** The Mushroom template card's `--tile-color`: its `color` as rendered, else `--state-inactive-color` ([buildMushroomTemplate]). */
    // Internal for TileCardFeatures.kt and MushroomTileLayout.kt.
    internal var templateTileColor: Int? = null

    /**
     * HA's `--tile-color` (`hui-tile-card`'s `_computeStateColor`, then its CSS defaults): the card's `color` while the
     * entity is active (`--state-inactive-color` otherwise); none for a person or device tracker (their badge has it);
     * a light's own color, lifted for contrast; else the state color, and `--state-icon-color` or
     * `--state-inactive-color` for a domain without one.
     */
    internal fun tileColor(s: EntityState?): Int {
        if (s == null) return ctx.theme.stateInactiveColor
        val active = HaStateActive.of(s)
        val fallback = if (active) ctx.theme.stateIconColor else ctx.theme.stateInactiveColor
        config.raw.text("color")?.let { c ->
            return if (active) HaStateColor.cssColor(ctx, c) ?: fallback else fallback
        }
        if (s.domain == "person" || s.domain == "device_tracker") return fallback
        if (s.domain == "light") {
            val rgb = (s.attributes["rgb_color"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
            if (rgb != null && rgb.size >= 3) return HaStateColor.contrastLightColor(rgb[0], rgb[1], rgb[2])
        }
        return HaStateColor.of(ctx, s) ?: fallback
    }

    /**
     * HA's `renderTileBadge`: an orange `!` while unavailable; a person's or device tracker's zone (its icon, `mdi:home`
     * or `mdi:home-export-outline`) on its state color; a climate's or humidifier's current action on the color of
     * the mode it runs in. Nothing for an unknown state or any other domain.
     */
    private fun renderTileBadge(s: EntityState?) {
        fun show(icon: String?, color: Int?) {
            val badge = badge()
            badge.visibility = VISIBLE
            tileBadgeFill.setColor(color ?: ctx.theme.primaryColor)
            val glyph = tileBadgeIcon!!
            if (icon != null) { glyph.visibility = VISIBLE; glyph.setIcon(icon, Color.WHITE) }
            else glyph.visibility = INVISIBLE
        }
        unavailableBadge?.contentDescription = null
        when {
            s == null || s.state == "unknown" -> unavailableBadge?.visibility = GONE
            // A Mushroom card drawn with the tile's parts takes Mushroom's own badge (`renderBadge`): `?` on --rgb-warning.
            s.state == "unavailable" && !isTile -> show(MUSHROOM_UNAVAILABLE_BADGE, mushroomWarning)
            s.state == "unavailable" -> show("mdi:exclamation-thick", HaStateColor.property(ctx, "orange-color") ?: ctx.theme.color("orange-color"))
            !isTile -> unavailableBadge?.visibility = GONE
            s.domain == "person" || s.domain == "device_tracker" -> {
                followZones(s)
                val zone = if (s.state == "home" || s.state == "not_home") null else zoneOf(s)
                val icon = (zone?.attributes?.get("icon") as? String)?.takeIf { it.isNotEmpty() }
                    ?: if (s.state == "not_home") "mdi:home-export-outline" else "mdi:home"
                show(icon, HaStateColor.of(ctx, s))
            }
            s.domain == "climate" || s.domain == "humidifier" -> {
                val attribute = if (s.domain == "climate") "hvac_action" else "action"
                val action = s.attributes[attribute] as? String
                if (action.isNullOrEmpty() || action == "off") { unavailableBadge?.visibility = GONE; return }
                val mode = (if (s.domain == "climate") CLIMATE_ACTION_MODE else HUMIDIFIER_ACTION_MODE)[action]
                // No mode for the action: HA's `stateColorCss(stateObj, undefined)` is the entity's own state color.
                show(HaDisplay.attributeIcon(s, attribute, action, HaRelease.has(HaChange.GROUP_ATTRIBUTE_VALUES, ctx.haConfig())), HaStateColor.of(ctx, s, mode ?: s.state))
                // role="img", named by the action ("Heating").
                badge().contentDescription = HaDisplay.attributeLabel(s, attribute, action, HaRelease.has(HaChange.GROUP_ATTRIBUTE_VALUES, ctx.haConfig())) ?: action
            }
            else -> unavailableBadge?.visibility = GONE
        }
    }

    /**
     * A person's or device tracker's badge reads its zone's state (`getZone`): the tile follows the zones it may be
     * in, its `in_zones` and the registry's zones, each asked of HA on its own ([VitroCardContext.watchEntity]), never
     * every entity. A zone's change draws the badge again.
     */
    private fun followZones(s: EntityState) {
        val ids = ((s.attributes["in_zones"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()) +
            HaDisplay.registry.keys.filter { it.startsWith("zone.") }
        for (id in ids) {
            if (!followedZones.add(id)) continue
            ctx.watchEntity(id)
            observe(id) { _ -> config.entity?.let { e -> ctx.store[e] }?.let { renderTileBadge(it) } }
        }
    }

    /** HA's person badge `getZone`: the zone whose tracker state (its name; "home" for zone.home) is the person's. */
    private fun zoneOf(s: EntityState): EntityState? {
        val ids = ((s.attributes["in_zones"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()) +
            ctx.store.all().keys.filter { it.startsWith("zone.") }.sorted()
        return ids.asSequence().mapNotNull { ctx.store[it] }.firstOrNull { z ->
            s.state == (if (z.entityId == "zone.home") "home" else z.friendlyName)
        }
    }

    /**
     * `show_entity_picture`: HA's `getTileImageUrl` (`entity_picture_local`, else `entity_picture`; a camera's at 80 px)
     * in a 36 px box with the icon's corners, else HA's for pictures ([tilePictureCorners]; square for an update, 4 px for a media
     * player), with no tinted shape. The icon stays until the picture has loaded, or when there is none.
     */
    private fun renderPicture(s: EntityState?) {
        val raw = if (config.raw.optBoolean("show_entity_picture", false) && s != null) {
            ((s.attributes["entity_picture_local"] as? String)?.takeIf { it.isNotEmpty() } ?: s.entityPicture)
        } else null
        val url = raw?.let { if (s?.domain == "camera") cameraUrl(it, 80) else it }
        pictureWanted = url
        if (url == null) smallPicture.clear()
        if (url == pictureUrl) return
        pictureUrl = url
        pictureView?.setImageDrawable(null)
        showPicture(false)
        // The icon stays for a picture not fetched now ([PictureFallback]): one that failed (or an SVG Vitro doesn't
        // draw) within the minute, which a later render asks for again.
        if (url == null) return
        if (PictureFallback.skip(url)) { pictureUrl = null; return smallPicture.clearUnless(url) }
        val gen = PictureFallback.started()
        smallPicture.load(url) { bmp ->
            PictureFallback.ended(url, gen, bmp)
            if (pictureWanted != url) return@load
            // A failed load (HA's image server down) is tried again by a later render, after the backoff.
            if (bmp == null) { pictureUrl = null; return@load }
            pictureUrl = url
            val corners: () -> CssCorners = when (s?.domain) {
                "update" -> ({ CssCorners.SQUARE })
                "media_player" -> ({ iconCorners?.atMost(4f) ?: MEDIA_PICTURE })
                else -> ({ iconCorners ?: ctx.tilePictureCorners() })
            }
            picture().setImageDrawable(RoundedCoverDrawable(bmp, ctx.dp, corners))
            showPicture(true)
        }
    }

    /**
     * The picture over the icon: the glyph and its tinted shape go (HA's `.container.background` only without an
     * image), but the icon's box stays to take its own actions; the picture takes no touches of its own.
     */
    private fun showPicture(on: Boolean) {
        pictureShown = on
        if (on) picture().visibility = VISIBLE else pictureView?.visibility = GONE
        iconBadge.visibility = if (on) INVISIBLE else VISIBLE
        if (on) {
            badgeAnimator?.cancel()
            badgeAnimator = null
            badgeColor = null
            iconWrap.background = null
        }
    }

    private var pictureShown = false

    /** Not on screen yet since it was built: the first attach finds the state `init` just drew. */
    private var attachedBefore = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncPulse()
        val first = !attachedBefore
        attachedBefore = true
        // The first time, only a line that counts on its own ("5 minutes ago") is drawn again, at the time it shows.
        if (first && !TimestampText.isTicking(stateView)) return
        // Back on screen: the state line catches up and ticks again.
        if (mushroom == null) config.entity?.let { id -> ctx.store[id]?.let { guarded("tick") { renderState(it) } } }
    }

    /**
     * HA's `hui-tile-card`: toggleable and stateful domains get a 36 dp badge tinted at 20% (amber when active,
     * grey when inactive); plain `sensor`, `weather`, `text` and `select` tiles draw a bare 24 dp icon in the
     * steel-blue `--state-icon-color`, with no circle.
     */
    private fun updateBadge(s: EntityState?, active: Boolean) {
        val domain = s?.domain ?: config.entity?.substringBefore('.').orEmpty()
        val iconName = MdiIcons.resolveIconName(config.icon, s)
        if (isTile && s != null) {
            // ha-tile-icon: a 24 px glyph in the 36 px shape, in `--tile-color`; the shape (`.container.background`)
            // only when the icon acts and shows no picture. An unavailable entity keeps it, in the unavailable color:
            // ha-tile-icon's `interactive` follows the config alone (hasTileIconAction), not the state.
            val inset = ctx.px(6f)
            iconWrap.setPadding(inset, inset, inset, inset)
            val color = tileColor(s)
            iconBadge.setIcon(iconName, iconBadge.tintColor)
            if (!iconInteractive || pictureShown) {
                badgeAnimator?.cancel()
                badgeAnimator = null
                badgeColor = null
                iconWrap.background = null
                tintIcon(color, shape = false)
                return
            }
            tintBadge(color)
            return
        }
        if (config.type.startsWith("custom:mushroom-") && config.type != MUSHROOM_TEMPLATE) {
            // Mushroom's shape always shows, in its own colors (not HA's tile colors).
            iconBadge.setIcon(iconName, iconBadge.tintColor)
            tintBadge(mushroomIconColor(config.type, config.raw, s, ctx) ?: mushroomDisabled)
            return
        }
        if (domain in BARE_ICON_DOMAINS) {
            val bare = ctx.px(6f)
            iconWrap.setPadding(bare, bare, bare, bare)
            badgeAnimator?.cancel()
            badgeAnimator = null
            badgeColor = null
            iconWrap.background = null
            iconBadge.setIcon(iconName, ctx.theme.stateIconColor)
            return
        }
        // ha-tile-icon: a 24 px glyph in the 36 px shape.
        val inset = ctx.px(6f)
        iconWrap.setPadding(inset, inset, inset, inset)
        val color = when {
            domain == "lock" && s?.state == "locked" -> LOCKED_GREEN
            domain == "lock" && (s?.state == "unlocked" || s?.state == "open") -> UNLOCKED_RED
            // HA colors a tile only for its state-colored domains; the rest keep --state-icon-color.
            // --state-unavailable-color: the theme's disabled text color.
            s?.state == "unavailable" -> ctx.theme.disabledTextColor
            domain !in STATE_COLORED_DOMAINS -> ctx.theme.stateIconColor
            active -> s?.lightTintColor() ?: ctx.theme.activeColor(domain)
            config.type.startsWith("custom:mushroom-") -> mushroomDisabled
            else -> ctx.theme.stateInactiveColor
        }
        iconBadge.setIcon(iconName, iconBadge.tintColor)
        // No tinted shape while the icon has no action, or the entity is unavailable (HA disables the icon).
        if (!iconInteractive || s?.state == "unavailable") {
            badgeAnimator?.cancel()
            badgeAnimator = null
            badgeColor = null
            iconWrap.background = null
            iconBadge.tintColor = color
            return
        }
        tintBadge(color)
    }

    /**
     * Tints the badge icon and its 20% oval, cross-fading over 180 ms on screen (`hui-tile-card`'s
     * `transition: color 180ms, background-color 180ms`) and snapping before the card is attached.
     */
    private fun tintBadge(color: Int) {
        iconWrap.background = badgeOval
        val from = badgeColor
        if (from == color && badgeAnimator == null) return
        badgeAnimator?.cancel()
        badgeAnimator = null
        badgeColor = color
        if (from == null || !isAttachedToWindow) {
            tintIcon(color, shape = true)
            return
        }
        val start = iconBadge.tintColor
        badgeAnimator = HaMotion.run(this, BADGE_FADE_MS) { t ->
            tintIcon(HaMotion.lerpColor(start, color, t), shape = true)
        }?.apply {
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (badgeAnimator === animation) badgeAnimator = null
                }
            })
        }
    }

    override fun onDetachedFromWindow() {
        // Off screen the pulse stops (the icon shown whole) and starts again on attach; a blink just ends.
        pulseAnimator?.cancel()
        pulseAnimator = null
        iconFrame?.alpha = 1f
        timerBlink?.cancel()
        badgeAnimator?.cancel()
        badgeAnimator = null
        badgeColor?.let { c ->
            iconBadge.tintColor = c
            badgeOval.setColor(withAlpha(c, 0.2f))
        }
        super.onDetachedFromWindow()
    }

    companion object {
        const val MUSHROOM_TEMPLATE = "custom:mushroom-template-card"

        /** The domains whose entity's icon Mushroom's template card toggles by default (its `_e` and buttons). */
        private val MUSHROOM_TOGGLE_DOMAINS = setOf(
            "fan", "input_boolean", "light", "switch", "group", "automation", "humidifier", "valve", "button", "input_button", "scene",
        )

        /** Mushroom 5's template card: `icon_tap_action` defaults to `toggle` for [MUSHROOM_TOGGLE_DOMAINS], else none. */
        internal fun mushroomIconDefault(entity: String?): String =
            if (entity != null && entity.substringBefore('.') in MUSHROOM_TOGGLE_DOMAINS) "toggle" else "none"
        private val BARE_ICON_DOMAINS = setOf("sensor", "weather", "text", "select")
        /** HA's `STATE_COLORED_DOMAIN`: the domains whose tiles take a state color. */
        private val STATE_COLORED_DOMAINS = setOf(
            "alarm_control_panel", "alert", "automation", "binary_sensor", "calendar", "camera", "climate", "cover",
            "device_tracker", "fan", "group", "humidifier", "input_boolean", "lawn_mower", "light", "lock",
            "media_player", "person", "plant", "remote", "schedule", "script", "siren", "sun", "switch", "timer",
            "timer_list", "update", "vacuum", "valve", "water_heater", "weather",
        )
        /** The toggle feature's knob icon: hui-toggle-card-feature's `DOMAIN_ICONS`, or a power sign for its other domains. */
        internal fun toggleFeatureIcon(domain: String, on: Boolean): String = when (domain) {
            "siren" -> if (on) "mdi:volume-high" else "mdi:volume-off"
            "light" -> if (on) "mdi:lightbulb-on" else "mdi:lightbulb-off"
            "fan" -> if (on) "mdi:fan" else "mdi:fan-off"
            else -> if (on) "mdi:power" else "mdi:power-off"
        }

        /** CSS's `ease-in-out`. */
        private val EASE_IN_OUT = PathInterpolator(0.42f, 0f, 0.58f, 1f)

        /** How recent a timer's finish must be for its tile to blink when it draws it ([blinkTimerFinished]). */
        private const val TIMER_BLINK_FRESH_MS = 1500L

        /** CSS's `ease`, each half of `pulse` runs on. */
        private val CSS_EASE = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)

        /** `@keyframes pulse { 0% { opacity: 1 } 50% { opacity: 0 } 100% { opacity: 1 } }` at [t] (0..1 of the second). */
        internal fun pulseAlpha(t: Float): Float =
            if (t < 0.5f) 1f - CSS_EASE.getInterpolation(t * 2f) else CSS_EASE.getInterpolation((t - 0.5f) * 2f)

        /**
         * `timer-finished-pulse` (0.5 s ease-in-out, twice) [ms] after it starts: the unregistered `--tile-icon-color`
         * flips halfway through each half, which ease-in-out leaves at 125 and 375 ms of each run.
         */
        internal fun timerBlinkShowsError(ms: Float): Boolean = ms >= 0f && ms < 1000f && (ms % 500f).let { it >= 125f && it < 375f }

        /** The alarm states whose tile icon pulses (hui-tile-card's styles). */
        private val PULSE_ALARM_STATES = setOf("pending", "arming", "triggered")

        /** HA's `timerJustFinished` (`data/timer.ts`). */
        internal fun timerJustFinished(old: EntityState?, s: EntityState): Boolean =
            old != null && old.state != "idle" && s.state == "idle" && s.attributes["last_transition"] == "finished"

        /** HA's `CLIMATE_HVAC_ACTION_TO_MODE`. */
        private val CLIMATE_ACTION_MODE = mapOf(
            "cooling" to "cool", "defrosting" to "heat", "drying" to "dry", "fan" to "fan_only", "heating" to "heat",
            "idle" to "off", "off" to "off", "preheating" to "heat",
        )

        /** HA's `HUMIDIFIER_ACTION_MODE`. */
        private val HUMIDIFIER_ACTION_MODE = mapOf("drying" to "on", "humidifying" to "on", "idle" to "off", "off" to "off")

        /** HA's `cameraUrlWithWidthHeight`: the size appended to the proxy URL's query (it always has a token). */
        private fun cameraUrl(url: String, width: Int): String = "$url&width=$width&height=$width"

        /** HA's `DOMAINS_TOGGLE`: the domains whose tile icon toggles by default (not covers or locks). */
        private val ICON_TOGGLE_DOMAINS = ActionConfig.DOMAINS_TOGGLE

        /** Domains whose tile icon presses by default (`toggle` on them presses / activates). */
        private val PRESS_DOMAINS = setOf("button", "input_button", "scene")
        const val LOCKED_GREEN = 0xFF4CAF50.toInt()
        const val UNLOCKED_RED = 0xFFF44336.toInt()
        /** HA's default `--warning-color`. */
        const val WARNING_ORANGE = 0xFFFFA600.toInt()
        private const val BADGE_FADE_MS = 180L
        private val MEDIA_PICTURE = CssCorners.of(4f)

        /** HA's feature controls' fill: `--disabled-color` (#464646 dark, #bdbdbd light) at 20%, in [shape]. */
        internal fun featureFill(ctx: VitroCardContext, shape: GradientDrawable = ctx.featureShape()) = shape.apply {
            val base = ctx.theme.color("disabled-color")
            setColor(withAlpha(base, 0.2f))
        }
    }
}

/** A picture covering its bounds (`object-fit: cover`, centered), cut to the corners [of] gives as it draws. */
internal class RoundedCoverDrawable(private val bitmap: android.graphics.Bitmap, private val dp: Float, private val of: () -> CssCorners) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = android.graphics.BitmapShader(bitmap, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
    }
    private val matrix = android.graphics.Matrix()
    private val rect = RectF()

    /** [of]'s corners when they aren't one length. */
    private val cut = android.graphics.Path()

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val scale = maxOf(w / bitmap.width, h / bitmap.height)
        matrix.setScale(scale, scale)
        matrix.postTranslate(bounds.left + (w - bitmap.width * scale) / 2f, bounds.top + (h - bitmap.height * scale) / 2f)
        paint.shader.setLocalMatrix(matrix)
        rect.set(bounds)
    }

    override fun draw(canvas: Canvas) {
        val corners = of()
        val radius = corners.even?.times(dp)
        when {
            radius == null -> canvas.drawPath(corners.path(rect, dp, cut), paint)
            radius <= 0f -> canvas.drawRect(rect, paint)
            else -> canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }

    override fun getIntrinsicWidth() = bitmap.width
    override fun getIntrinsicHeight() = bitmap.height
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable API") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

internal object MushroomEntityCardSpec : CardSpec(
    type = "custom:mushroom-entity-card",
    build = { TileCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)

internal object MushroomTemplateCardSpec : CardSpec(
    type = "custom:mushroom-template-card",
    build = { TileCardView(ctx, card) },
    masonry = MasonrySize.Live { mushroomTemplateSize(raw).toDouble() },
    gridDefaults = {
        // template-card.ts getGridOptions: a row with any content, and a vertical card one more when it has
        // a primary line (or a secondary and no icon); `multiline_secondary` leaves the rows to the content.
        // A JSON null is no content (org.json's optString would say "null"), as the card itself reads it.
        fun has(k: String) = !raw.isNull(k) && raw.optString(k).isNotBlank()
        val hasContent = has("icon") || has("picture") || has("primary") || has("secondary")
        // migrateTemplateCardConfig: `layout` sets `vertical` only when `vertical` isn't set.
        val vertical = if (raw.has("vertical") && !raw.isNull("vertical")) raw.optBoolean("vertical", false) else raw.optString("layout") == "vertical"
        val extra = vertical && (has("primary") || (has("secondary") && !has("icon")))
        // `features`: each one a row below, or, inline (never on a vertical card), the first beside the
        // content in a 12-column card and the rest below in up to two columns (`_featureRows`).
        val features = raw.optJSONArray("features")?.length() ?: 0
        val inline = !vertical && raw.optString("features_position") == "inline"
        var columns = 6
        var rows = if (hasContent) 1 else 0
        if (features > 0) {
            if (inline) {
                columns = 12
                val below = features - 1
                val perRow = minOf(below, 2).coerceAtLeast(1)
                rows = 1 + (below + perRow - 1) / perRow
            } else {
                rows += features
            }
        }
        if (raw.has("multiline_secondary") && raw.optBoolean("multiline_secondary")) HaGridSize(columns, null)
        // `rows: 0` with nothing to show: a 0 px slot ([of]).
        else HaGridSize(columns, rows + if (extra) 1 else 0)
    },
)

internal object TileCardSpec : CardSpec(
    type = "tile",
    // hui-tile-card's setConfig throws without an entity, and HA shows its error card in the tile's place.
    configError = { if (entity == null) "Specify an entity" else null },
    build = { TileCardView(ctx, card) },
    // hui-tile-card's getCardSize: 1, one more when vertical, and the feature rows below the info.
    masonry = MasonrySize.Static {
        1 + (if (raw.optBoolean("vertical", false)) 1 else 0) +
            dev.glassworks.engine.vitro.ui.HaGridSize.tileFeatureLayout(raw).second
    },
    // hui-tile-card's getGridOptions: `min_columns` 6 (12 with inline features, 3 when vertical) and `min_rows`
    // its own rows, so a smaller `grid_options` is clamped up to them.
    gridMinimums = {
        val (inline, rows) = tileFeatureLayout(card.raw)
        val vertical = card.raw.optBoolean("vertical", false)
        HaGridSize(if (vertical) 3 else if (inline) 12 else 6, 1 + rows + if (vertical) 1 else 0)
    },
    gridDefaults = {
        val vertical = raw.optBoolean("vertical", false)
        // Inline, the first feature sits beside the info; the others go below in up to two columns. HA's
        // `columns` stays 6, and its `min_columns` of 12 clamps it ([minimums]).
        val (_, featureRows) = tileFeatureLayout(raw)
        HaGridSize(6, 1 + featureRows + if (vertical) 1 else 0)
    },
    fullHeight = true,
)
