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
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Space
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.showRelativeOr
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.HaWeatherSvg
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.HaGridSize

/**
 * Native HA `tile` card + Tier 2 HACS fast-path for `custom:mushroom-entity-card`,
 * `custom:mushroom-light-card`, `custom:mushroom-fan-card`, `custom:mushroom-cover-card`,
 * `custom:mushroom-person-card`, and `custom:mushroom-template-card`.
 */
class TileCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), CssMinContent {
    // HA's tile and Mushroom's cards lay their content out from the card's outer edge.
    override val contentInsideBorder: Boolean get() = false
    /** Live state binders for the inline features added by [addExtraFeatures]. */
    private val featureBinders = ArrayList<(EntityState?) -> Unit>()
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
    private val verticalInfo = config.raw.optBoolean("vertical", false) || config.raw.optString("layout") == "vertical"
    private val titleView = cutTextView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM)
    private val stateView = cutTextView(ctx, 12f, ctx.theme.primaryTextColor, Inter.REGULAR)

    /** The 20% oval behind the badge icon, kept so its tint can cross-fade instead of being replaced. */
    private val badgeOval = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private var badgeColor: Int? = null
    private var badgeAnimator: ValueAnimator? = null

    /** The last real `brightness` (1..255) this tile saw, so an optimistic `on` restores it instead of 100%. */
    private var lastBrightness: Int? = null

    /** The Mushroom template card's views, when this tile renders `custom:mushroom-template-card`. */
    internal var mushroom: MushroomTemplateViews? = null
        private set

    /** HA's `ha-tile-badge`: a 16 px disc with a 12 px white icon, over the icon's top-right ([renderTileBadge]). */
    // Made the first time a state shows them ([badge]), as most tiles never do.
    private val tileBadgeFill = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFF9800.toInt()) }
    private var tileBadgeIcon: MdiIconView? = null
    private var unavailableBadge: FrameLayout? = null

    /** `show_entity_picture`: the entity's picture in the icon's place (a 36 px rounded square), once it has loaded. */
    private var pictureView: ImageView? = null
    private var pictureUrl: String? = null

    /** The box the icon, the picture and the badge share; null for a Mushroom template card, which has neither. */
    private var iconFrame: FrameLayout? = null

    /** The badge, made (hidden, over the icon's top-right) the first time it shows. */
    private fun badge(): FrameLayout = unavailableBadge ?: FrameLayout(ctx.context).apply {
        visibility = GONE
        background = tileBadgeFill
        val icon = MdiIconView(ctx.context).apply { setIcon("mdi:exclamation-thick", Color.WHITE) }
        tileBadgeIcon = icon
        addView(icon, LayoutParams(ctx.px(12f), ctx.px(12f), Gravity.CENTER))
        // Last in the box, over the icon and the picture.
        iconFrame?.addView(this, LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.TOP or Gravity.END).apply {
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

    /**
     * The tile's state line when it changes on its own (a relative time, a timer counting down), for [TimestampText] to
     * draw again each second while on screen; null when it doesn't (or the state is hidden).
     */
    private val tileStateTicking: (EntityState, Long) -> String? = { s, now ->
        if (config.raw.optBoolean("hide_state", false)) null
        else HaStateDisplay.of(s, HaStateDisplay.contentOf(config.raw.opt("state_content")), now, ctx.haConfig()).takeIf { it.tickMs != null }?.text
    }

    /** HA draws the tile icon's tinted shape only when the icon has an action. */
    private var iconInteractive = true

    /** The icon's action is HA's toggle (its default for the domains that have one). */
    private var iconToggles = false

    /** HA's `hui-warning` while the tile's entity doesn't exist ([showEntityNotFound]), else null. */
    internal val missingWarning: View? get() = entityNotFoundView

    /** The tile's primary sits in HA's 32 px fixed-info-height box ([buildTile]). */
    private var fixedInfoTitle = false

    /** HA's tile's `ha-tile-container` (its info row and features), placed against the card's edge in [measureCard]. */
    private var tileContainer: View? = null

    /** A Mushroom card's content column, where mushroom-card's host is ([exactInfoBoxes]); null for a tile. */
    private var mushroomColumn: View? = null

    /** The features slot beside the info (`features_position: inline`), sized to HA's half-card width. */
    private var inlineFeatures: View? = null

    private var minContentPx = -1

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
                val lines = listOf(titleView, stateView).filter { it.visibility != GONE }.maxOfOrNull {
                    it.measure(unspecified, unspecified)
                    it.measuredWidth
                } ?: 0
                w += (lines - info.measuredWidth).coerceAtLeast(0)
            }
            minContentPx = w
        }
        return minContentPx
    }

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
    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        spillIcon()
        val row = mushroom?.row ?: return
        val lp = row.layoutParams as? FrameLayout.LayoutParams ?: return
        if (row.visibility == GONE || lp.gravity and Gravity.VERTICAL_GRAVITY_MASK != Gravity.CENTER_VERTICAL) return
        val free = (bottom - top) - paddingTop - paddingBottom - row.measuredHeight - lp.topMargin - lp.bottomMargin
        val want = paddingTop + kotlin.math.floor(free / 2f + 0.5f).toInt() + lp.topMargin
        if (want != row.top) row.offsetTopAndBottom(want - row.top)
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
        if (!isTile || mushroom != null) return
        val frame = iconFrame ?: return
        val spills = reachesPastEdge(frame) || unavailableBadge?.let { reachesPastEdge(it) } == true
        if (spills == iconSpills) return
        iconSpills = spills
        if (spills) clipToPaddingBeforeIconSpill = clipToPadding
        contentSpills = spills
        if (!spills) {
            clipChildren = true
            // As unspillContent puts it back: the setter above took the padding box's clip off with the spill.
            clipToPadding = clipToPaddingBeforeIconSpill
        }
        // The tile's column (its features' and the info row's) clips nothing then either: the row is its child.
        (tileContainer as? ViewGroup)?.clipChildren = !spills
        // The view's layer budget: a card that spills has no hardware layer, one that doesn't any more may have one.
        layerHostSpillChanged()
    }

    /** What [spillIcon] measures each layout, kept: the card's layout runs for every card on every pass. */
    private val spillRect = Rect()
    private var clipToPaddingBeforeIconSpill = true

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
        mushroom?.row?.let { row ->
            // Mushroom 5's `.container { margin: calc(-1 * var(--ha-card-border-width, 1px)) }` (template-card.ts): the
            // variable, not the border GeckoView draws (floored to whole device px, 1.5 -> 1 at density 1.5). The
            // content runs half a px past each edge of the card (with `border: none`, 1.5 px), and GeckoView snaps its
            // edges to the nearest px, half up, as ha-tile-container's below: a card whose height is its content's is
            // that much shorter than its content (device parity run: 83 px for a 56 px row, 81 px with `border:
            // none` in the S1's alarm row, where whole px gave 84 and 82).
            val over = drawnBorderPx - ctx.theme.cardBorderWidthDp * ctx.dp
            val near = kotlin.math.floor(over + 0.5f).toInt()
            val far = -kotlin.math.floor(-over + 0.5f).toInt()
            val lp = row.layoutParams as MarginLayoutParams
            if (lp.topMargin != near || lp.leftMargin != near || lp.bottomMargin != far || lp.rightMargin != far) {
                lp.setMargins(near, near, far, far)
            }
        }
        tileContainer?.let { container ->
            // ha-tile-container's `.container { margin: calc(-1 * var(--ha-card-border-width, 1px)) }` takes the
            // variable, while GeckoView draws the border floored to whole device px (1.5 -> 1 at density 1.5). The
            // container then runs half a px past each edge of the card, and GeckoView snaps its boxes' edges to the
            // nearest px (half up): from 0 to one px past the far edge. A tile with features is a px taller inside
            // than the card, so its info and features sit a px lower than they would from the card's edge, and the
            // info and the features are a px wider (device parity run: tile-cover, tile-number at every width).
            val over = drawnBorderPx - ctx.theme.cardBorderWidthDp * ctx.dp
            val near = kotlin.math.floor(over + 0.5f).toInt()
            val far = -kotlin.math.floor(-over + 0.5f).toInt()
            val lp = container.layoutParams as MarginLayoutParams
            if (lp.topMargin != near || lp.leftMargin != near || lp.bottomMargin != far || lp.rightMargin != far) {
                lp.setMargins(near, near, far, far)
            }
        }
        inlineFeatures?.let { slot ->
            if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                // hui-card-features beside the content: calc(50% - var(--column-gap) / 2 - 12px), 12 px end padding.
                val w = (MeasureSpec.getSize(widthMeasureSpec) / 2 - ctx.px(16f)).coerceAtLeast(0)
                if (slot.layoutParams.width != w) slot.layoutParams.width = w
            }
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        // A box that changed asks for a layout of the lines: they measure again with it.
        if (exactInfoBoxes(widthMeasureSpec)) super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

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
        val delta = card - paddingLeft - paddingRight - 2 * drawnBorderPx + 2 * ctx.theme.cardBorderWidthDp * ctx.dp - container.measuredWidth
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

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        val sp = mod.fontSizeSp ?: return
        val scaled = ctx.scaledSp(sp)
        val sub = ctx.scaledSp((sp * 0.75f).coerceAtLeast(12f))
        // Mushroom 5's tile info sets its own font sizes; a font-size on ha-card doesn't reach it.
        if (mushroom == null) {
            titleView.textSize = scaled
            titleView.cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, scaled)
            stateView.textSize = sub
            stateView.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, sub)
            // The line boxes grow with the text (line-height 1.6 and 1.2).
            titleView.layoutParams?.let {
                // A fixed info height keeps its 32 px primary box (`min-height`) unless the line outgrows it.
                val line = (scaled * 1.6f * ctx.dp).roundToInt()
                it.height = if (fixedInfoTitle) maxOf(line, ctx.px(32f)) else line
                titleView.layoutParams = it
            }
            stateView.layoutParams?.let { it.height = (sub * 1.2f * ctx.dp).roundToInt(); stateView.layoutParams = it }
        }
    }

    private fun buildTile() {
        val pad = ctx.px(10f)
        val vertical = verticalInfo
        // HA's own vertical tile (ha-tile-container `.vertical`), not a Mushroom card drawn with the tile's parts.
        val tileVertical = vertical && isTile
        // hui-tile-card's `fixedInfoHeight` (`layout === "grid" && grid_options.rows !== "auto"`, HA 2026.8+): a vertical
        // tile in a sections grid reserves its info block (`.vertical.fixed-info-height`): a 2 px gap, a 48 px info
        // block (`--ha-space-12`) and a 32 px primary line box (`--ha-space-8`), so sibling tiles line up.
        val fixedInfo = tileVertical && ctx.cardLayout == "grid" && haAtLeast(2026, 8) &&
            config.raw.optJSONObject("grid_options")?.opt("rows") != "auto"
        val row = LinearLayout(ctx.context).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (vertical) Gravity.CENTER else Gravity.CENTER_VERTICAL
            // hui-tile-card's `.content`: `min-height: 56px; padding: 0 10px`, children centred, so the 36.8 px info
            // column fits in 56 px (a 10 px top and bottom padding would make the tile 56.8). `.vertical`:
            // `padding: 10px var(--ha-space-2)`.
            when {
                tileVertical -> setPadding(ctx.px(8f), pad, ctx.px(8f), pad)
                vertical -> setPadding(pad, pad, pad, pad)
                else -> setPadding(pad, 0, pad, 0)
            }
            minimumHeight = ctx.px(56f)
        }

        val badgeSize = ctx.px(36f)
        val iconPad = ctx.px(8f)
        iconWrap.apply {
            gravity = Gravity.CENTER
            setPadding(iconPad, iconPad, iconPad, iconPad)
            addView(iconBadge, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        // ha-tile-badge: a 16 px orange disc with a 12 px exclamation over the shape's top-right while unavailable.
        // The picture and the badge join it when first shown ([picture], [badge]).
        val iconFrame = FrameLayout(ctx.context).apply {
            clipChildren = false
            clipToPadding = false
            addView(iconWrap, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        this.iconFrame = iconFrame
        row.clipChildren = false
        row.clipToPadding = false
        row.addView(iconFrame, LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
            // The content's `gap`: 10 px, or 2 px with a fixed info height.
            when {
                tileVertical -> bottomMargin = ctx.px(if (fixedInfo) 2f else 10f)
                vertical -> bottomMargin = ctx.px(8f)
                else -> marginEnd = ctx.px(10f)
            }
        })

        val labels = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START
            titleView.maxLines = 1
            titleView.ellipsize = TextUtils.TruncateAt.END
            stateView.maxLines = 1
            stateView.ellipsize = TextUtils.TruncateAt.END
            // ha-tile-info: 14 px / 500 on a 22.4 px line over 12 px on a 14.4 px line, both centered in their box.
            titleView.gravity = Gravity.CENTER_VERTICAL or (if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START)
            stateView.gravity = titleView.gravity
            titleView.setCssLetterSpacing(0.1f / 14f)
            stateView.setCssLetterSpacing(0.4f / 12f)
            // ha-tile-info's fixed-height cell: the primary centred in its 32 px box, 2 px over the secondary, the
            // block at least 48 px tall and centred (`justify-content: center`), so a hidden state keeps the height.
            if (fixedInfo) {
                gravity = Gravity.CENTER
                minimumHeight = ctx.px(48f)
            }
            addView(titleView, LinearLayout.LayoutParams(if (vertical) WRAP_CONTENT else MATCH_PARENT,
                if (fixedInfo) ctx.px(32f) else (22.4f * ctx.dp).roundToInt()))
            // With hide_state, hui-tile-card still renders an empty `<span slot="secondary">` (lit's `nothing` is
            // truthy): in a fixed info height it keeps its 2 px gap at 0 px, so the 32 px primary sits 7 px down the
            // 48 px block, not 8.
            val emptySecondary = fixedInfo && config.raw.optBoolean("hide_state", false)
            addView(stateView, LinearLayout.LayoutParams(if (vertical) WRAP_CONTENT else MATCH_PARENT,
                if (emptySecondary) 0 else (14.4f * ctx.dp).roundToInt()).apply {
                if (fixedInfo) topMargin = ctx.px(2f)
            })
        }
        fixedInfoTitle = fixedInfo
        row.addView(labels, LinearLayout.LayoutParams(if (vertical) WRAP_CONTENT else 0, WRAP_CONTENT, if (vertical) 0f else 1f))

        val entityId = config.entity
        val features = buildFeatures(row, entityId, pad, vertical) {
            row.setPadding(pad, pad, 0, pad)
            (labels.layoutParams as LinearLayout.LayoutParams).marginEnd = pad
        }
        val rootCol = features.rootCol
        addView(rootCol, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // Mushroom's cards drawn here keep their own container: mushroom-card's host runs past the card's border as
        // ha-tile-container does, but laid out so, a stack of them ends a px shorter than HA's (host harness,
        // `s1/d-mushroom-dense`). Their info lines take the box it gives instead ([exactInfoBoxes]).
        if (isTile) tileContainer = rootCol else mushroomColumn = rootCol

        // HA's `hui-tile-card`: the body opens more-info; the icon toggles what can be toggled.
        val tapAction = ActionConfig.parse(config.raw.optJSONObject("tap_action"), "more-info")
        // HA's tile icon acts (and draws its tinted shape) only when it has an action: its icon_tap_action, or a
        // toggle / press for the domains that have one. Otherwise a tap on it is a tap on the card.
        val iconDefault = if (entityId?.substringBefore('.') in ICON_TOGGLE_DOMAINS || entityId?.substringBefore('.') in PRESS_DOMAINS) "toggle" else "none"
        val iconTapAction = ActionConfig.parse(config.raw.optJSONObject("icon_tap_action"), iconDefault)
        // The tile icon's own hold and double tap (getTileIconActionConfig); a Mushroom card drawn here has neither.
        val iconHoldAction = if (isTile) ActionConfig.parse(config.raw.optJSONObject("icon_hold_action"), "none") else ActionConfig("none")
        val iconDoubleTap = if (isTile) ActionConfig.doubleTap(config.raw, "icon_double_tap_action") else null
        // hasTileIconAction: any of the icon's three.
        iconInteractive = iconTapAction.action != "none" || iconHoldAction.action != "none" || iconDoubleTap != null
        iconToggles = iconTapAction.action == "toggle"
        // getTileActionDefaults gives the tile no hold action (a Mushroom card drawn here keeps Vitro's more-info). With
        // none, HA's action handler takes a long press as a tap, as a click without a long-click listener does here.
        val holdAction = if (isTile) ActionConfig.parse(config.raw.optJSONObject("hold_action"), "none") else holdActionFor(config.raw, entityId)
        val doubleTap = ActionConfig.doubleTap(config.raw)
        // hasTileCardAction: with no tap, hold or double tap, ha-tile-container has no button role and its ripple is off.
        val cardInteractive = !isTile || tapAction.action != "none" || holdAction.action != "none" || doubleTap != null
        val actions = TileActions(tapAction, holdAction, doubleTap, iconTapAction, iconHoldAction, iconDoubleTap)

        builtActions = { bindTileActions(cardInteractive, actions, entityId) }
        bindTileActions(cardInteractive, actions, entityId)
        if (entityId != null) {
            observe(entityId) { s ->
                val missing = s == null && ctx.store.isMissing(entityId)
                if (isTile) {
                    // hui-tile-card renders hui-warning instead of itself while its entity doesn't exist.
                    if (showEntityNotFound(missing)) return@observe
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
                ?: ActionConfig.parse(config.raw.optJSONObject("icon_tap_action"), "none").action.replace('-', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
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
            setOnClickListener { ctx.performAction(tapAction, entityId) }
            applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
        }
        bindHoldAction(holdAction, entityId)
        bindDoubleTapAction(if (cardInteractive) actions.doubleTap else null, entityId)
        if (iconInteractive) {
            iconWrap.isClickable = true
            applyHaRipple(iconWrap, 999f, ctx.theme.dark)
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
            iconWrap.setOnClickListener { ctx.performAction(iconTap, entityId) }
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

    /**
     * The views `hui-card-features` draws under [row] (or the first one beside it, `features_position: inline`) for the
     * card's `features` of [entityId]'s entity: the tile's, and Mushroom 5's template card's, which uses HA's own
     * features with its `color` as their `--feature-color`. [onInline] lays [row] out for a feature beside it.
     * Returns the column of [row] and the features, which [bindFeatures] keeps current.
     */
    private fun buildFeatures(row: LinearLayout, entityId: String?, pad: Int, vertical: Boolean, onInline: () -> Unit): TileFeatureViews {
        val featuresArr = config.raw.optJSONArray("features")
        val featureTypes = if (featuresArr != null) {
            (0 until featuresArr.length()).mapNotNull { featuresArr.optJSONObject(it)?.optString("type", "")?.takeIf(String::isNotEmpty) }
        } else {
            emptyList()
        }
        // HA's tile: the info row takes the height the features leave (centered in it), the features sit at the bottom.
        val rootCol = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        }
        var brightnessSlider: HaHorizontalSliderView? = null
        var selectBox: TextView? = null
        var selectArrow: MdiIconView? = null
        if ("light-brightness" in featureTypes && entityId != null) {
            // HA's brightness feature is a 1..100 slider of brightness_pct.
            brightnessSlider = HaHorizontalSliderView(
                ctx = ctx,
                accentColor = ctx.theme.activeColor("light"),
                haGeometry = true,
                onCommit = { frac ->
                    val pct = (1f + frac * 99f).roundToInt().coerceIn(1, 100)
                    ctx.callService("light", "turn_on", JSONObject().put("entity_id", entityId).put("brightness_pct", pct), null)
                },
            )
            brightnessSlider.tag = FEATURE_TAG + "light-brightness"
            rootCol.addView(brightnessSlider, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(42f)).apply {
                leftMargin = ctx.px(12f); rightMargin = ctx.px(12f); bottomMargin = ctx.px(12f)
            })
        }
        if ("select-options" in featureTypes && entityId != null) {
            // HA 2026's select feature: a filled dropdown box showing the current option; tap for the list.
            // ha-control-select-menu: the value (p.value) is 14 px, 20 px in, centered; a 20 px arrow 10 px from the end.
            // `.content p`: `overflow: hidden; white-space: nowrap; text-overflow: ellipsis` (ha-control-select-menu.ts:216-223).
            val current = cutTextView(ctx, 14f, ctx.theme.primaryTextColor, Inter.REGULAR).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setCssLetterSpacing(HaSelectMenuBox.VALUE_LETTER_SPACING_EM)
            }
            val box = HaSelectMenuBox(ctx.context, featureFill(ctx)).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.px(20f), 0, ctx.px(10f), 0)
                applyHaRipple(this, 10f * ctx.dp, ctx.theme.dark)
                isClickable = true
                addView(current, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(MdiIconView(ctx.context).apply { setIcon("mdi:menu-down", ctx.theme.primaryTextColor) }.also { selectArrow = it },
                    LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginStart = ctx.px(10f) })
                setOnClickListener { v -> if (ctx.store[entityId]?.state != "unavailable") showSelectMenu(v, entityId) }
                // HA's visually hidden "Option" label, for TalkBack.
                contentDescription = "Option"
            }
            selectBox = current
            box.tag = FEATURE_TAG + "select-options"
            rootCol.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(42f)).apply {
                leftMargin = ctx.px(12f); rightMargin = ctx.px(12f); bottomMargin = ctx.px(12f)
            })
        }
        if ("cover-open-close" in featureTypes && entityId != null) {
            // hui-cover-open-close-card-feature: an ha-control-button-group of the open, stop and close buttons the
            // cover supports, 12 px apart, each disabled while it can't act (canOpen, canStop, canClose).
            val coverRow = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(ctx.px(12f), 0, ctx.px(12f), ctx.px(12f))
            }
            class CoverButton(val bit: Int, val service: String, val view: LinearLayout, val icon: MdiIconView)
            val buttons = listOf(
                Triple(COVER_OPEN, "open_cover", "ui.card.cover.open_cover"),
                Triple(COVER_STOP, "stop_cover", "ui.card.cover.stop_cover"),
                Triple(COVER_CLOSE, "close_cover", "ui.card.cover.close_cover"),
            ).map { (bit, service, label) ->
                val icon = MdiIconView(ctx.context).apply { alpha = 0.95f }
                val btn = LinearLayout(ctx.context).apply {
                    gravity = Gravity.CENTER
                    background = featureFill(ctx)
                    applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                    contentDescription = HaText.ui(label)
                    addView(icon, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)))
                    // A disabled ha-control-button sends nothing.
                    setOnClickListener { v -> if (v.isEnabled) ctx.callService("cover", service, JSONObject().put("entity_id", entityId), null) }
                }
                coverRow.addView(btn, LinearLayout.LayoutParams(0, ctx.px(42f), 1f))
                CoverButton(bit, service, btn, icon)
            }
            coverRow.tag = FEATURE_TAG + "cover-open-close"
            rootCol.addView(coverRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            featureBinders += { s ->
                val features = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
                val supported = s != null && s.domain == "cover" && (features and (COVER_OPEN or COVER_CLOSE)) != 0
                coverRow.visibility = if (supported) VISIBLE else GONE
                var first = true
                for (b in buttons) {
                    val shown = supported && (features and b.bit) != 0
                    b.view.visibility = if (shown) VISIBLE else GONE
                    if (!shown || s == null) continue
                    // Set through setLayoutParams: a start margin changed in place isn't resolved into the left margin
                    // LinearLayout reads, so a stop button that appears on an update would sit flush with open.
                    b.view.layoutParams = (b.view.layoutParams as LinearLayout.LayoutParams).apply { marginStart = if (first) 0 else ctx.px(12f) }
                    first = false
                    val enabled = when (b.bit) {
                        COVER_OPEN -> CoverState.canOpen(s, HaRelease.is202612(ctx.haConfig()))
                        COVER_CLOSE -> CoverState.canClose(s)
                        else -> s.state != "unavailable"
                    }
                    b.view.isEnabled = enabled
                    b.view.isClickable = enabled
                    val iconName = when (b.bit) {
                        COVER_OPEN -> CoverState.openIcon(s, HaRelease.is202612(ctx.haConfig()))
                        COVER_CLOSE -> CoverState.closeIcon(s, HaRelease.is202612(ctx.haConfig()))
                        else -> "mdi:stop"
                    }
                    // ha-control-button:disabled: the icon in --disabled-text-color on the same fill.
                    b.icon.setIcon(iconName, if (enabled) ctx.theme.primaryTextColor else ctx.theme.disabledTextColor)
                }
                coverRow.requestLayout()
            }
        }
        if (entityId != null) {
            addExtraFeatures(rootCol, featuresArr, featureTypes, entityId, pad)
        }
        // `features_position: inline`: HA shows the first feature beside the info, 36 px tall and centered, and the
        // others below it in up to two columns (frontend 20261125.1's computeCardFeatureLayout).
        if (!vertical && config.raw.optString("features_position") == "inline" && rootCol.childCount > 1) {
            val built = (1 until rootCol.childCount).map { rootCol.getChildAt(it) }
            val first = featureTypes.firstNotNullOfOrNull { t -> built.firstOrNull { it.tag == FEATURE_TAG + t } } ?: built.first()
            // The rest in config order.
            val order = { v: View -> featureTypes.indexOfFirst { v.tag == FEATURE_TAG + it }.let { if (it < 0) Int.MAX_VALUE else it } }
            val rest = built.filter { it !== first }.sortedBy(order)
            while (rootCol.childCount > 1) rootCol.removeViewAt(1)
            if (rest.size == 1) {
                rootCol.addView(rest[0])
            } else {
                for (pair in rest.chunked(2)) {
                    val line = LinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL }
                    for (v in pair) {
                        val lp = v.layoutParams as? LinearLayout.LayoutParams
                        line.addView(v, LinearLayout.LayoutParams(0, lp?.height ?: WRAP_CONTENT, 1f).apply {
                            if (lp != null) { topMargin = lp.topMargin; bottomMargin = lp.bottomMargin }
                        })
                    }
                    // A lone last one keeps its column's width.
                    if (pair.size == 1) line.addView(Space(ctx.context), LinearLayout.LayoutParams(0, 0, 1f))
                    rootCol.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
            }
            if (first.paddingBottom == ctx.px(12f)) first.setPadding(0, 0, 0, 0)
            val slot = FrameLayout(ctx.context).apply {
                setPadding(0, 0, ctx.px(12f), 0)
                addView(first, LayoutParams(MATCH_PARENT, ctx.px(36f), Gravity.CENTER_VERTICAL))
            }
            onInline()
            row.addView(slot, LinearLayout.LayoutParams(0, ctx.px(36f)))
            inlineFeatures = slot
        }
        return TileFeatureViews(rootCol, brightnessSlider, selectBox, selectArrow)
    }

    /** Keeps [features] ([buildFeatures]) current with [s], the entity's state. */
    private fun bindFeatures(features: TileFeatureViews, s: EntityState?) {
        features.brightnessSlider?.let { sb ->
            // HA draws the feature only for a light that can dim (supportsLightBrightnessCardFeature); without
            // it the info row takes the whole card, centred.
            sb.visibility = if (s != null && lightSupportsBrightness(s)) VISIBLE else GONE
            // HA's feature color: the tile's (`--feature-color: var(--tile-color)`).
            sb.setAccentColor(if (tintsFeatures) featureColor(s) else s?.lightTintColor() ?: ctx.theme.activeColor("light"))
            sb.inactiveColor = if (s?.state == "unavailable") ctx.theme.disabledTextColor else ctx.theme.stateInactiveColor
            val on = s?.isActive == true
            sb.showHandle = on
            val bri = (s?.attributes?.get("brightness") as? Number)?.toInt()?.takeIf { it in 1..255 }
            when {
                !on -> sb.setValue(0f, active = false)
                bri != null -> {
                    lastBrightness = bri
                    sb.setValue(brightnessFraction(bri), active = true)
                }
                // An optimistic `on` before HA reports `brightness`: restore the last level, or hold
                // still until the real value lands, never flash to 100%.
                else -> sb.setValue(lastBrightness?.let { brightnessFraction(it) } ?: sb.value, active = true)
            }
        }
        // ha-control-select-menu, `disabled` while unavailable: no option matches the state, so it shows none,
        // its arrow in `--disabled-color`, and it opens nothing.
        val selectOff = s?.state == "unavailable"
        features.selectBox?.setTextIfChanged(if (selectOff) "" else s?.let { HaDisplay.stateLabel(it) ?: it.state } ?: "…")
        features.selectArrow?.setIcon("mdi:menu-down", if (selectOff) {
            ThemeResolver.parseColor(ctx.theme.vars["disabled-color"]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) })
                ?: if (ctx.theme.dark) 0xFF464646.toInt() else 0xFFBDBDBD.toInt()
        } else ctx.theme.primaryTextColor)
        (features.selectBox?.parent as? View)?.let { it.isEnabled = !selectOff; it.isClickable = !selectOff }
        featureBinders.forEach { it(s) }
        // A feature the entity doesn't support draws nothing; with none shown, HA's features box stays, empty,
        // with its 12 px bottom padding, and the info centres above it.
        if (inlineFeatures == null && features.rootCol.childCount > 1) {
            val anyShown = (1 until features.rootCol.childCount).any { features.rootCol.getChildAt(it).visibility == VISIBLE }
            // The top inset is the template card's (`feature-only`, [buildMushroomTemplate]): kept as it is.
            features.rootCol.setPadding(0, features.rootCol.paddingTop, 0, if (anyShown) 0 else ctx.px(12f))
        }
    }

    /**
     * HA 2026's other inline tile features: `climate-hvac-modes`, `target-temperature`, `fan-speed`,
     * `cover-position`, `light-color-temp`, `media-player-volume-slider`, `toggle`, `media-player-playback`,
     * `light-color-favorites`, `numeric-input` and `vacuum-commands`, in the order the card lists them.
     */
    private fun addExtraFeatures(
        rootCol: LinearLayout,
        featuresArr: JSONArray?,
        featureTypes: List<String>,
        entityId: String,
        pad: Int,
    ) {
        // hui-card-features: 42 px features, 12 px in from the sides and the bottom.
        fun lp() = LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(42f)).apply {
            leftMargin = ctx.px(12f); rightMargin = ctx.px(12f); bottomMargin = ctx.px(12f)
        }
        fun data() = JSONObject().put("entity_id", entityId)
        fun featureConfig(type: String): JSONObject? = featuresArr?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.firstOrNull { it.optString("type") == type }
        }
        fun num(s: EntityState?, key: String): Double? = (s?.attributes?.get(key) as? Number)?.toDouble()

        fun segmentBar() = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.px(3f), ctx.px(3f), ctx.px(3f), ctx.px(3f))
            background = GradientDrawable().apply {
                cornerRadius = 10f * ctx.dp
                setColor(if (ctx.theme.dark) SEGMENT_DARK else SEGMENT_LIGHT)
            }
        }
        /** One icon segment of a bar: `paint(selected, color)` fills it like HA's selected segment. */
        class Segment(val button: LinearLayout, val icon: MdiIconView) {
            fun paint(selected: Boolean, color: Int, textColor: Int) {
                icon.tintColor = if (selected) Color.WHITE else textColor
                button.background = if (selected) GradientDrawable().apply {
                    cornerRadius = 8f * button.resources.displayMetrics.density
                    setColor(color)
                } else null
            }
        }
        fun segment(bar: LinearLayout, iconName: String, label: String, onTap: () -> Unit): Segment {
            val icon = MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) }
            val btn = LinearLayout(ctx.context).apply {
                gravity = Gravity.CENTER
                isClickable = true
                applyHaRipple(this, 8f * ctx.dp, ctx.theme.dark)
                contentDescription = label
                addView(icon, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)))
                setOnClickListener { onTap() }
            }
            bar.addView(btn, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            return Segment(btn, icon)
        }
        val domain = entityId.substringBefore('.')

        for (type in featureTypes.distinct()) {
            val before = rootCol.childCount
            when (type) {
                "climate-hvac-modes" -> {
                    val configured = featureConfig(type)?.optJSONArray("hvac_modes")
                        ?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.filter(String::isNotEmpty) }
                    val bar = LinearLayout(ctx.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(ctx.px(3f), ctx.px(3f), ctx.px(3f), ctx.px(3f))
                        background = GradientDrawable().apply {
                            cornerRadius = 10f * ctx.dp
                            setColor(if (ctx.theme.dark) SEGMENT_DARK else SEGMENT_LIGHT)
                        }
                    }
                    var shownModes: List<String> = emptyList()
                    val buttons = ArrayList<Pair<String, Pair<LinearLayout, MdiIconView>>>()
                    rootCol.addView(bar, lp())
                    featureBinders += { s ->
                        val modes = configured?.takeIf { it.isNotEmpty() }
                            ?: (s?.attributes?.get("hvac_modes") as? List<*>)?.mapNotNull { it?.toString() }?.takeIf { it.isNotEmpty() }
                            ?: DEFAULT_HVAC_MODES
                        if (modes != shownModes) {
                            shownModes = modes
                            bar.removeAllViews()
                            buttons.clear()
                            modes.forEach { mode ->
                                val icon = MdiIconView(ctx.context)
                                val btn = LinearLayout(ctx.context).apply {
                                    gravity = Gravity.CENTER
                                    isClickable = true
                                    applyHaRipple(this, 8f * ctx.dp, ctx.theme.dark)
                                    contentDescription = mode.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
                                    // ha-control-select: a radio per mode, checked on the current one.
                                    VitroAccess.role(this, A11yRole.RADIO) { ctx.store[entityId]?.state == mode }
                                    addView(icon, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)))
                                    setOnClickListener {
                                        ctx.callService("climate", "set_hvac_mode", data().put("hvac_mode", mode), null)
                                    }
                                }
                                bar.addView(btn, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                                buttons += mode to (btn to icon)
                            }
                        }
                        buttons.forEach { (mode, views) ->
                            val (btn, icon) = views
                            val selected = s?.state == mode
                            icon.setIcon(ThermostatCardView.modeIcon(mode), if (selected) Color.WHITE else ctx.theme.primaryTextColor)
                            btn.background = if (selected) GradientDrawable().apply {
                                cornerRadius = 8f * ctx.dp
                                setColor(hvacModeColor(mode))
                            } else null
                        }
                    }
                }
                "target-temperature" -> {
                    // hui-target-temperature-card-feature: ha-control-number-buttons for the target, or two side by
                    // side (12 px apart) for a heat/cool range, each kept on its side of the other. Each is the value
                    // centered across its whole width with 35 px − and + over its ends; at 100 px or less the unit
                    // goes (`@container (max-width: 100px)`), so narrow tiles keep both numbers.
                    val unit = ThermostatCardView.temperatureUnit(ctx)
                    fun step(handle: ClimateHandle?, sign: Int) {
                        val st = ctx.store[entityId] ?: return
                        val t = ClimateTargets.of(st.attributes)
                        val stepSize = ClimateTargets.stepOf(st.attributes, unit)
                        val min = num(st, "min_temp") ?: 7.0
                        val max = num(st, "max_temp") ?: 35.0
                        // Written through the shared optimistic path: every view of the entity shows the new value at
                        // once, the next press steps from it, and a refusal puts HA's value back everywhere.
                        if (handle == null) {
                            val cur = t.value ?: return
                            // Rounded to the step's decimals, then kept within the device's limits.
                            val next = ClimateTargets.roundToStep(Math.round((cur + sign * stepSize) / stepSize) * stepSize, stepSize).coerceIn(min, max)
                            if (next == cur) return
                            ctx.callOptimistic(ClimateTargets.withValue(st, next), "climate", "set_temperature", data().put("temperature", next))
                        } else {
                            if (!t.isRange) return
                            val (lo, hi) = ClimateTargets.stepped(handle, sign * stepSize, t.low ?: return, t.high ?: return, min, max)
                            if (lo == t.low && hi == t.high) return
                            ctx.callOptimistic(ClimateTargets.withRange(st, lo, hi), "climate", "set_temperature", ClimateTargets.rangeData(entityId, lo, hi))
                        }
                    }
                    /** One ha-control-number-buttons: its value view, and whether it's narrow enough to drop the unit. */
                    class NumberButtons(val root: FrameLayout, val value: TextView) {
                        var narrow = false
                    }
                    var show: () -> Unit = {}
                    fun numberButtons(handle: ClimateHandle?): NumberButtons {
                        val value = textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
                            gravity = Gravity.CENTER
                            fontFeatureSettings = "tnum"
                            maxLines = 1
                        }
                        fun stepButton(iconName: String, sign: Int) = FrameLayout(ctx.context).apply {
                            isClickable = true
                            isFocusable = true
                            applyHaRipple(this, 10f * ctx.dp, ctx.theme.dark)
                            contentDescription = ThermostatCardView.stepperLabel(sign, handle)
                            addView(MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) },
                                FrameLayout.LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.CENTER))
                            setOnClickListener { step(handle, sign) }
                        }
                        var group: NumberButtons? = null
                        val root = object : FrameLayout(ctx.context) {
                            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                                super.onSizeChanged(w, h, oldw, oldh)
                                val narrow = w <= ctx.px(100f)
                                group?.let { g -> if (g.narrow != narrow) { g.narrow = narrow; post { show() } } }
                            }
                        }.apply {
                            background = GradientDrawable().apply {
                                cornerRadius = 10f * ctx.dp
                                setColor(if (ctx.theme.dark) SEGMENT_DARK else SEGMENT_LIGHT)
                            }
                            addView(value, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                            addView(stepButton("mdi:minus", -1), FrameLayout.LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.START))
                            addView(stepButton("mdi:plus", 1), FrameLayout.LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.END))
                        }
                        return NumberButtons(root, value).also { group = it }
                    }
                    val single = numberButtons(null)
                    val low = numberButtons(ClimateHandle.LOW)
                    val high = numberButtons(ClimateHandle.HIGH)
                    val rangeRow = LinearLayout(ctx.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(low.root, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                        addView(high.root, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = ctx.px(12f) })
                    }
                    val holder = FrameLayout(ctx.context).apply {
                        addView(single.root, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                        addView(rangeRow, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    }
                    rootCol.addView(holder, lp())
                    show = {
                        val st = ctx.store[entityId]
                        val t = st?.let { ClimateTargets.of(it.attributes) }
                        val digits = ClimateTargets.decimalsOf(st?.let { ClimateTargets.stepOf(it.attributes, unit) } ?: 0.5)
                        val range = t?.isRange == true
                        single.root.visibility = if (range) GONE else VISIBLE
                        rangeRow.visibility = if (range) VISIBLE else GONE
                        // HA's number: the step's decimals, then the unit unless the buttons are narrow.
                        fun fill(g: NumberButtons, v: Double?, name: String) {
                            val number = v?.let { HaDisplay.formatFixed(it, digits) }
                            g.value.setTextIfChanged(number?.let { if (g.narrow) it else "$it $unit" } ?: "–")
                            // HA's spin button, named after the target, with its unit always.
                            g.value.contentDescription = "$name, " + (number?.let { "$it $unit" } ?: "–")
                        }
                        fill(single, t?.value, ClimateTargets.VALUE_NAME)
                        fill(low, t?.low, ClimateTargets.LOW_NAME)
                        fill(high, t?.high, ClimateTargets.HIGH_NAME)
                    }
                    featureBinders += { _ -> show() }
                }
                "fan-speed" -> {
                    // hui-fan-speed-card-feature: a slider of `percentage` on the fan's `percentage_step`, or, for a fan
                    // with 6 speeds or fewer (off included), an ha-control-select of them. Only for a fan that can
                    // set its speed.
                    fun step(st: EntityState?) = num(st, "percentage_step")?.takeIf { it > 0 } ?: 1.0
                    fun setPercentage(pct: Double) {
                        val v: Any = if (pct % 1.0 == 0.0) pct.toLong() else pct
                        ctx.callService("fan", "set_percentage", data().put("percentage", v), null)
                    }
                    val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("fan"), haGeometry = true) { frac ->
                        // ha-control-slider's steppedValue: snapped to the step, then kept in 0..100. A fan that went
                        // unavailable during the drag gets nothing, as HA's disabled slider sends nothing.
                        val cur = ctx.store[entityId]
                        if (cur == null || cur.state == "unavailable") return@HaHorizontalSliderView
                        val st = step(cur)
                        setPercentage((Math.round(frac * 100.0 / st) * st).coerceIn(0.0, 100.0))
                    }
                    val select = HaControlSelect(ctx)
                    val holder = FrameLayout(ctx.context).apply {
                        addView(slider, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                        addView(select, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    }
                    rootCol.addView(holder, lp())
                    var lastPct: Double? = null
                    var shownSpeeds: List<String>? = null
                    var bound: EntityState? = null
                    val bind: (EntityState?) -> Unit = { s ->
                        bound = s
                        val features = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
                        val supported = s != null && s.domain == "fan" && (features and FAN_SET_SPEED) != 0
                        holder.visibility = if (supported) VISIBLE else GONE
                        if (s != null && supported) {
                            val color = if (tintsFeatures) featureColor(s) else ctx.theme.activeColor("fan")
                            val active = HaStateActive.of(s)
                            // HA 2026.12: the slider instead when the buttons don't fit the feature's width at 24 px each
                            // (WCAG's target size); before the first measure, the buttons.
                            val speeds = FanSpeeds.speeds(step(s))?.takeIf { sp ->
                                holder.width == 0 || !HaRelease.is202612(ctx.haConfig()) ||
                                    holder.width / ctx.dp >= sp.size * FanSpeeds.BUTTON_MIN_WIDTH
                            }
                            slider.visibility = if (speeds == null) VISIBLE else GONE
                            select.visibility = if (speeds == null) GONE else VISIBLE
                            // HA disables both while the fan is unavailable (off, it still sets a speed).
                            slider.isEnabled = s.state != "unavailable"
                            if (speeds != null) {
                                if (speeds != shownSpeeds) {
                                    shownSpeeds = speeds
                                    select.setOptions(speeds.map { sp ->
                                        HaControlSelect.Option(sp, FanSpeeds.icon(sp, speeds), if (FanSpeeds.numbered(sp)) HaFormat.formatNumber(sp) else null,
                                            FanSpeeds.label(s, sp)) { v ->
                                            // One state for the whole tap: the option means a speed of the steps it was
                                            // built for. A step changed since (the buttons not redrawn yet) sends nothing.
                                            val cur = ctx.store[entityId] ?: return@Option
                                            val st = step(cur)
                                            if (cur.state == "unavailable" || FanSpeeds.speeds(st) != speeds) return@Option
                                            setPercentage(FanSpeeds.toPercentage(v, speeds, st).toDouble())
                                        }
                                    })
                                }
                                val pct = if (active) num(s, "percentage") ?: 0.0 else 0.0
                                select.bind(FanSpeeds.fromPercentage(pct, speeds, step(s)), color, s.state == "unavailable")
                            } else {
                                slider.setAccentColor(color)
                                val pct = num(s, "percentage")?.takeIf { it > 0.0 }
                                when {
                                    !active -> slider.setValue(0f, active = false)
                                    pct != null -> {
                                        lastPct = pct
                                        slider.setValue(pct.toFloat() / 100f, active = true)
                                    }
                                    // Optimistic `on` before HA reports `percentage`: no flash to 100%.
                                    else -> slider.setValue(lastPct?.let { it.toFloat() / 100f } ?: slider.value, active = true)
                                }
                            }
                        }
                    }
                    featureBinders += bind
                    // A new width can change whether the buttons fit: bind the same state again, after this layout.
                    holder.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
                        if (r - l != or - ol) ctx.main.post { bind(bound) }
                    }
                }
                "cover-position" -> {
                    val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("cover")) { frac ->
                        val pos = (frac * 100f).roundToInt().coerceIn(0, 100)
                        ctx.callService("cover", "set_cover_position", data().put("position", pos), null)
                    }
                    rootCol.addView(slider, lp())
                    featureBinders += { s ->
                        val pos = num(s, "current_position") ?: if (s?.state == "open") 100.0 else 0.0
                        slider.setValue(pos.toFloat() / 100f, active = pos > 0)
                    }
                }
                "light-color-temp" -> {
                    val bar = HaColorTempBarView(ctx) { kelvin ->
                        ctx.callService("light", "turn_on", data().put("color_temp_kelvin", kelvin), null)
                    }
                    rootCol.addView(bar, lp())
                    featureBinders += { s ->
                        val minK = num(s, "min_color_temp_kelvin")?.toInt() ?: HaColorTempBarView.DEFAULT_MIN_K
                        val maxK = num(s, "max_color_temp_kelvin")?.toInt() ?: HaColorTempBarView.DEFAULT_MAX_K
                        bar.bind(minK, maxK, num(s, "color_temp_kelvin")?.toInt(), s?.state == "on")
                    }
                }
                "media-player-volume-slider" -> {
                    // HA's feature: the slider in the player's state color, then a 36 px mute button 12 px after it.
                    val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("media_player"), haGeometry = true) { frac ->
                        val vol = (frac * 100f).roundToInt() / 100.0
                        ctx.callService("media_player", "volume_set", data().put("volume_level", vol), null)
                    }
                    val muteIcon = MdiIconView(ctx.context)
                    val mute = FrameLayout(ctx.context).apply {
                        background = featureFill(ctx)
                        applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                        isClickable = true
                        contentDescription = HaText.ui("ui.card.media_player.volume_mute")
                        addView(muteIcon, LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
                        setOnClickListener {
                            val muted = ctx.store[entityId]?.attributes?.get("is_volume_muted") == true
                            ctx.callService("media_player", "volume_mute", data().put("is_volume_muted", !muted), null)
                        }
                    }
                    val bar = LinearLayout(ctx.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(slider, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                        addView(mute, LinearLayout.LayoutParams(ctx.px(36f), MATCH_PARENT).apply { marginStart = ctx.px(12f) })
                    }
                    rootCol.addView(bar, lp())
                    featureBinders += { s ->
                        val vol = num(s, "volume_level")
                        val live = s != null && s.state != "off" && !s.isUnavailable && vol != null
                        slider.setValue(vol?.toFloat() ?: 0f, active = live)
                        val muted = s?.attributes?.get("is_volume_muted") == true
                        muteIcon.setIcon(if (muted) "mdi:volume-off" else "mdi:volume-high", ctx.theme.primaryTextColor)
                    }
                }
                "toggle" -> {
                    // HA's `ha-control-switch` as two halves; the half matching the state fills with its color.
                    val (offLabel, onLabel) = when (domain) {
                        "lock" -> HaText.ui("ui.card.lock.lock") to HaText.ui("ui.card.lock.unlock")
                        "cover", "valve" -> "Close" to "Open"
                        else -> "Off" to "On"
                    }
                    fun service(on: Boolean): Pair<String, String> = when (domain) {
                        "lock" -> "lock" to if (on) "unlock" else "lock"
                        "cover" -> "cover" to if (on) "open_cover" else "close_cover"
                        "valve" -> "valve" to if (on) "open_valve" else "close_valve"
                        in TOGGLE_FEATURE_DOMAINS -> domain to if (on) "turn_on" else "turn_off"
                        else -> "homeassistant" to if (on) "turn_on" else "turn_off"
                    }
                    // ha-control-switch: the state color at 20% under a half-width knob in that color, holding the
                    // white 20 px icon of the state it shows (the domain's icon, not the entity's own).
                    val knob = FrameLayout(ctx.context).apply {
                        background = GradientDrawable().apply { cornerRadius = 12f * ctx.dp }
                    }
                    val bar = object : FrameLayout(ctx.context) {
                        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                            knob.layoutParams.width = MeasureSpec.getSize(widthMeasureSpec) / 2
                            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                        }
                    }
                    val track = GradientDrawable().apply { cornerRadius = 12f * ctx.dp }
                    bar.background = track
                    val knobIcon = MdiIconView(ctx.context)
                    knob.addView(knobIcon, LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
                    bar.addView(knob, LayoutParams(0, MATCH_PARENT))
                    val hits = LinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL }
                    bar.addView(hits, LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    val halves = listOf(false to offLabel, true to onLabel).map { (on, label) ->
                        val half = LinearLayout(ctx.context).apply {
                            isClickable = true
                            applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                            contentDescription = label
                        }
                        // ha-control-switch's two states as TalkBack choices, the one it shows checked.
                        VitroAccess.role(half, A11yRole.RADIO) { half.isSelected }
                        hits.addView(half, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                        on to half
                    }
                    fun paint(on: Boolean) {
                        val st = ctx.store[entityId]
                        val color = when {
                            domain == "lock" -> if (on) UNLOCKED_RED else LOCKED_GREEN
                            tintsFeatures -> featureColor(st)
                            on -> st?.lightTintColor() ?: ctx.theme.activeColor(domain)
                            else -> ctx.theme.stateInactiveColor
                        }
                        track.setColor(withAlpha(color, 0.2f))
                        (knob.background as GradientDrawable).setColor(color)
                        (knob.layoutParams as LayoutParams).gravity = if (on) Gravity.END else Gravity.START
                        knob.requestLayout()
                        knobIcon.setIcon(toggleFeatureIcon(domain, on, st), Color.WHITE)
                        // ha-control-switch `disabled` while unavailable: the whole switch at half opacity, no taps.
                        val disabled = st?.state == "unavailable"
                        bar.alpha = if (disabled) 0.5f else 1f
                        halves.forEach { (isOn, half) ->
                            half.isSelected = isOn == on
                            half.isEnabled = !disabled
                            half.isClickable = !disabled
                        }
                    }
                    halves.forEach { (on, half) ->
                        half.setOnClickListener {
                            // A tap that reaches a switch gone unavailable since: HA's disabled switch sends nothing.
                            if (ctx.store[entityId]?.state == "unavailable") return@setOnClickListener
                            paint(on)
                            val (d, svc) = service(on)
                            ctx.callService(d, svc, data(), null)
                        }
                    }
                    rootCol.addView(bar, lp())
                    featureBinders += { s -> paint(s?.isActive == true) }
                }
                "media-player-playback" -> {
                    val bar = segmentBar()
                    segment(bar, "mdi:skip-previous", "Previous") {
                        ctx.callService("media_player", "media_previous_track", data(), null)
                    }
                    val playPause = segment(bar, "mdi:play", "Play") {
                        ctx.callService("media_player", "media_play_pause", data(), null)
                    }
                    segment(bar, "mdi:skip-next", "Next") {
                        ctx.callService("media_player", "media_next_track", data(), null)
                    }
                    segment(bar, "mdi:stop", "Stop") {
                        ctx.callService("media_player", "media_stop", data(), null)
                    }
                    rootCol.addView(bar, lp())
                    featureBinders += { s ->
                        val playing = s?.state == "playing"
                        playPause.icon.setIcon(if (playing) "mdi:pause" else "mdi:play")
                        playPause.button.contentDescription = if (playing) "Pause" else "Play"
                        playPause.paint(playing, ctx.theme.primaryColor, ctx.theme.primaryTextColor)
                    }
                }
                "light-color-favorites" -> {
                    val cfg = featureConfig(type)
                    val configured = (cfg?.optJSONArray("favorites") ?: cfg?.optJSONArray("favorite_colors")
                        ?: cfg?.optJSONArray("color_favorites"))
                        ?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) } }
                        ?.takeIf { it.isNotEmpty() }
                    val row = LinearLayout(ctx.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    var shown: List<JSONObject>? = null
                    rootCol.addView(row, lp())
                    featureBinders += { s ->
                        val favs = configured ?: defaultFavorites(s)
                        if (favs.map { it.toString() } != shown?.map { it.toString() }) {
                            shown = favs
                            row.removeAllViews()
                            favs.take(MAX_FAVORITES).forEachIndexed { i, fav ->
                                val swatch = View(ctx.context).apply {
                                    background = GradientDrawable().apply {
                                        shape = GradientDrawable.OVAL
                                        setColor(favoriteColor(fav))
                                        setStroke(ctx.px(1f).coerceAtLeast(1), ctx.theme.dividerColor)
                                    }
                                    isClickable = true
                                    applyHaRipple(this, 999f, ctx.theme.dark)
                                    contentDescription = "Favorite color ${i + 1}"
                                    setOnClickListener {
                                        val d = data()
                                        for (key in FAVORITE_KEYS) if (fav.has(key)) d.put(key, fav.get(key))
                                        ctx.callService("light", "turn_on", d, null)
                                    }
                                }
                                val cell = FrameLayout(ctx.context).apply {
                                    addView(swatch, FrameLayout.LayoutParams(ctx.px(32f), ctx.px(32f), Gravity.CENTER))
                                }
                                row.addView(cell, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                            }
                        }
                        row.alpha = if (s?.state == "on") 1f else 0.6f
                    }
                }
                "numeric-input" -> {
                    val isCounter = domain == "counter"
                    fun lowOf(st: EntityState?) = num(st, if (isCounter) "minimum" else "min") ?: if (isCounter) null else 0.0
                    fun highOf(st: EntityState?) = num(st, if (isCounter) "maximum" else "max") ?: if (isCounter) null else 100.0
                    fun stepOf(st: EntityState?) = num(st, "step")?.takeIf { it > 0 } ?: 1.0
                    fun clamp(v: Double, st: EntityState?): Double {
                        var out = v
                        lowOf(st)?.let { out = out.coerceAtLeast(it) }
                        highOf(st)?.let { out = out.coerceAtMost(it) }
                        return out
                    }
                    // HA's ha-control-number-buttons: formatNumber with the registry's precision, no decimals for a
                    // whole step and value, else up to two with trailing zeros dropped ("1 x", "0.9").
                    fun format(v: Double, st: EntityState?): String {
                        val dp = HaDisplay.displayPrecision(entityId)
                        val n = when {
                            dp != null -> HaDisplay.formatState(v.toBigDecimal().toPlainString(), dp, null)
                            stepOf(st) % 1.0 == 0.0 && v % 1.0 == 0.0 -> HaDisplay.formatValue(v, 0)
                            else -> HaDisplay.formatValue(v)
                        }
                        // `${blankBeforeUnit(unit, locale)}${unit}`: none before "°", and before "%" only where the
                        // language puts one ("40%", "40 %" in German).
                        return st?.unit?.let { "$n${HaFormat.blankBeforeUnit(it)}$it" } ?: n
                    }
                    fun setValue(v: Double) {
                        ctx.callService(domain, "set_value", data().put("value", if (v % 1.0 == 0.0) v.toLong() else v), null)
                    }
                    if (featureConfig(type)?.optString("style") == "slider" && !isCounter) {
                        val slider = HaHorizontalSliderView(ctx, ctx.theme.primaryColor) { frac ->
                            val st = ctx.store[entityId]
                            val lo = lowOf(st) ?: 0.0
                            val hi = highOf(st) ?: 100.0
                            val step = stepOf(st)
                            setValue(clamp(lo + Math.round(frac * (hi - lo) / step) * step, st))
                        }
                        rootCol.addView(slider, lp())
                        featureBinders += { s ->
                            val v = s?.state?.toDoubleOrNull()
                            val lo = lowOf(s) ?: 0.0
                            val hi = highOf(s) ?: 100.0
                            slider.setValue(if (v != null && hi > lo) ((v - lo) / (hi - lo)).toFloat() else 0f, active = v != null)
                        }
                    } else {
                        val value = textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
                            gravity = Gravity.CENTER
                            fontFeatureSettings = "tnum"
                        }
                        var pending: Double? = null
                        fun step(sign: Int) {
                            val st = ctx.store[entityId]
                            // ha-control-number-buttons is `disabled` while the entity is unavailable: nothing is sent.
                            if (st?.state == "unavailable") return
                            if (isCounter) {
                                ctx.callService("counter", if (sign > 0) "increment" else "decrement", data(), null)
                                val cur = pending ?: st?.state?.toDoubleOrNull() ?: return
                                pending = clamp(cur + sign * stepOf(st), st)
                                value.setTextIfChanged(format(pending!!, st))
                                return
                            }
                            val cur = pending ?: st?.state?.toDoubleOrNull() ?: return
                            val step = stepOf(st)
                            // The same grid as the slider: steps counted from the minimum (min 0.5, step 1: 1.5 -> 2.5).
                            val lo = lowOf(st) ?: 0.0
                            val next = clamp(lo + Math.round((cur + sign * step - lo) / step) * step, st)
                            pending = next
                            value.setTextIfChanged(format(next, st))
                            setValue(next)
                        }
                        val stepIcons = ArrayList<Pair<MdiIconView, String>>()
                        // The glyph centred in the button as GeckoView snaps it, half a px down and right rounded up
                        // (19.5 -> 20 in the 63 px button at density 1.5; Android's gravity floors it).
                        fun stepButton(iconName: String, sign: Int, label: String) = CssCenterBox(ctx.context).apply {
                            isClickable = true
                            applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                            contentDescription = label
                            addView(MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) }.also { stepIcons += it to iconName },
                                LayoutParams(ctx.px(16f), ctx.px(16f)))
                            setOnClickListener { step(sign) }
                        }
                        // ha-control-number-buttons: 35 px buttons with 16 px glyphs on the feature fill.
                        val stepper = LinearLayout(ctx.context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = featureFill(ctx)
                            addView(stepButton("mdi:minus", -1, "Decrease"), LinearLayout.LayoutParams(ctx.px(35f), MATCH_PARENT))
                            addView(value, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                            addView(stepButton("mdi:plus", 1, "Increase"), LinearLayout.LayoutParams(ctx.px(35f), MATCH_PARENT))
                        }
                        rootCol.addView(stepper, lp())
                        val disabledColor = ThemeResolver.parseColor(ctx.theme.vars["disabled-color"]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) })
                            ?: if (ctx.theme.dark) 0xFF464646.toInt() else 0xFFBDBDBD.toInt()
                        featureBinders += { s ->
                            pending = null
                            // ha-control-number-buttons: the value as HA formats it, nothing without one (an unavailable
                            // number), then the unit. Disabled while unavailable: `--disabled-color` for the text and the
                            // glyphs, the buttons at 40% and no taps.
                            val v = s?.state?.toDoubleOrNull()
                            value.setTextIfChanged(when {
                                v != null -> format(v, s)
                                s?.state == "unavailable" -> s.unit.orEmpty()
                                else -> "–"
                            })
                            val disabled = s?.state == "unavailable"
                            val fg = if (disabled) disabledColor else ctx.theme.primaryTextColor
                            value.setTextColor(fg)
                            for ((icon, name) in stepIcons) {
                                icon.setIcon(name, fg)
                                (icon.parent as? View)?.apply {
                                    alpha = if (disabled) 0.4f else 1f
                                    isEnabled = !disabled
                                    isClickable = !disabled
                                }
                            }
                        }
                    }
                }
                "vacuum-commands" -> {
                    val commands = featureConfig(type)?.optJSONArray("commands")
                        ?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.filter { it in VACUUM_COMMANDS } }
                        ?.takeIf { it.isNotEmpty() }
                        ?: VACUUM_COMMANDS.keys.toList()
                    val bar = segmentBar()
                    var startPause: Segment? = null
                    commands.forEach { cmd ->
                        val (iconName, label) = VACUUM_COMMANDS.getValue(cmd)
                        val seg = segment(bar, iconOr(iconName, VACUUM_FALLBACK_ICONS[cmd] ?: "mdi:robot-vacuum"), label) {
                            val svc = when (cmd) {
                                "start_pause" -> if (ctx.store[entityId]?.state == "cleaning") "pause" else "start"
                                "return_home" -> "return_to_base"
                                else -> cmd
                            }
                            ctx.callService("vacuum", svc, data(), null)
                        }
                        if (cmd == "start_pause") startPause = seg
                    }
                    rootCol.addView(bar, lp())
                    featureBinders += { s ->
                        val cleaning = s?.state == "cleaning"
                        startPause?.let { seg ->
                            seg.icon.setIcon(if (cleaning) "mdi:pause" else "mdi:play")
                            seg.button.contentDescription = if (cleaning) "Pause" else "Start"
                            seg.paint(cleaning, ctx.theme.activeColor("vacuum"), ctx.theme.primaryTextColor)
                        }
                    }
                }
            }
            // Tag what this feature added, so `features_position: inline` can pick the first configured one.
            for (c in before until rootCol.childCount) rootCol.getChildAt(c).tag = FEATURE_TAG + type
        }
    }

    /** HA's default favorites when the light has none: color temperatures for white-only lights, else six hues. */
    private fun defaultFavorites(s: EntityState?): List<JSONObject> {
        val modes = (s?.attributes?.get("supported_color_modes") as? List<*>)?.map { it.toString() }.orEmpty()
        val colorModes = setOf("hs", "rgb", "rgbw", "rgbww", "xy")
        val hasColor = modes.isEmpty() || modes.any { it in colorModes }
        if (!hasColor && "color_temp" in modes) {
            val lo = (s?.attributes?.get("min_color_temp_kelvin") as? Number)?.toInt() ?: HaColorTempBarView.DEFAULT_MIN_K
            val hi = (s?.attributes?.get("max_color_temp_kelvin") as? Number)?.toInt() ?: HaColorTempBarView.DEFAULT_MAX_K
            return (0 until 6).map { i -> JSONObject().put("color_temp_kelvin", lo + (hi - lo) * i / 5) }
        }
        return DEFAULT_RGB_FAVORITES.map { (r, g, b) -> JSONObject().put("rgb_color", JSONArray(listOf(r, g, b))) }
    }

    private fun favoriteColor(fav: JSONObject): Int {
        fun ints(key: String) = fav.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optDouble(it) } }
        ints("rgb_color")?.takeIf { it.size >= 3 }?.let { return dev.glassworks.engine.vitro.data.LightColor.pack(it[0].toInt(), it[1].toInt(), it[2].toInt()) }
        ints("rgbw_color")?.takeIf { it.size >= 3 }?.let { return dev.glassworks.engine.vitro.data.LightColor.pack(it[0].toInt(), it[1].toInt(), it[2].toInt()) }
        ints("rgbww_color")?.takeIf { it.size >= 3 }?.let { return dev.glassworks.engine.vitro.data.LightColor.pack(it[0].toInt(), it[1].toInt(), it[2].toInt()) }
        ints("hs_color")?.takeIf { it.size >= 2 }?.let {
            return dev.glassworks.engine.vitro.data.LightColor.hsvToArgb(it[0].toFloat(), (it[1] / 100.0).toFloat(), 1f)
        }
        if (fav.has("color_temp_kelvin")) return dev.glassworks.engine.vitro.data.LightColor.kelvinToArgb(fav.optInt("color_temp_kelvin"))
        return ctx.theme.stateInactiveColor
    }

    /** [preferred] when [MdiIcons] knows it, else [fallback] (an unknown name would draw the home glyph). */
    private fun iconOr(preferred: String, fallback: String): String {
        val key = preferred.removePrefix("mdi:")
        return if (key != "home" && MdiIcons.pathDataFor(preferred) == MdiIcons.pathDataFor("home")) fallback else preferred
    }

    private fun hvacModeColor(mode: String): Int = when (mode) {
        "heat" -> HVAC_HEAT
        "cool" -> HVAC_COOL
        "off" -> HVAC_OFF
        "dry" -> HVAC_DRY
        "fan_only" -> ctx.theme.activeColor("fan")
        else -> ctx.theme.primaryColor
    }

    private fun formatTemp(t: Double, unit: String): String =
        "${HaDisplay.formatFixed(t, if (t % 1.0 == 0.0) 0 else 1)} $unit"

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
    private fun buildMushroomTemplate() {
        val raw = config.raw
        // migrateTemplateCardConfig: `layout` sets `vertical` only when `vertical` isn't set.
        val vertical = if (raw.has("vertical") && !raw.isNull("vertical")) raw.optBoolean("vertical", false) else raw.optString("layout") == "vertical"
        val multiline = raw.optBoolean("multiline_secondary", false)
        // Mushroom 5's `fixed-info-height` (HA 2026.8+, a card straight in a sections grid whose rows aren't "auto"):
        // a vertical card's primary sits on a 16 px line in a 32 px box, with 2 px gaps. Anywhere else (in a stack,
        // a grid card) the vertical info keeps ha-tile-info's own lines, 10 px under the icon.
        val fixedInfo = vertical && ctx.cardLayout == "grid" && haAtLeast(2026, 8) &&
            raw.optJSONObject("grid_options")?.opt("rows") != "auto"
        val shapeBox = ctx.px(48f)
        val shapeSize = ctx.px(36f)
        val primaryText = ctx.theme.primaryTextColor
        // Mushroom 5's default icon action: toggle for an entity of a toggling domain, else none.
        val iconAction = ActionConfig.parse(raw.optJSONObject("icon_tap_action"), mushroomIconDefault(config.entity))
        // `icon_hold_action` (no default): the icon is interactive with either (`_hasIconAction`).
        val iconHold = ActionConfig.parse(raw.optJSONObject("icon_hold_action"), "none")
        val iconDoubleTap = ActionConfig.doubleTap(raw, "icon_double_tap_action")
        val interactiveIcon = iconAction.action != "none" || iconHold.action != "none" || iconDoubleTap != null
        // With nothing to show (no icon, picture or text: the row is GONE) the `ha-card` is still there, as tall as its
        // top and bottom border, and holds its grid slot.
        minimumHeight = 2 * borderPx(ctx.theme.cardBorderWidthDp, ctx.dp)

        val avatarBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = mushIconRadiusPx(ctx) ?: (shapeSize / 2f)
            setColor(Color.TRANSPARENT)
        }
        val icon = MdiIconView(ctx.context)
        // The shape crops the picture to a circle (`border-radius: 9999px; overflow: hidden`): drawn so, whatever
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
        // `badge_text`: ha-tile-badge's `<span>` instead of the icon, 0.8rem bold on a 16 px line, in the badge's
        // white (`--tile-badge-icon-color`).
        val badgeText = TextView(ctx.context).apply {
            val size = ctx.scaledSp(12.8f)
            textSize = size
            setTextColor(Color.WHITE)
            cssTypeface = VitroFonts.typeface(ctx.context, 700, size)
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
            visibility = GONE
        }
        val badge = FrameLayout(ctx.context).apply {
            background = badgeOvalBg
            visibility = GONE
            clipChildren = false
            addView(badgeIcon, LayoutParams(ctx.px(12f), ctx.px(12f), Gravity.CENTER))
            addView(badgeText, LayoutParams(WRAP_CONTENT, ctx.px(16f), Gravity.CENTER))
        }
        val avatarFrame = FrameLayout(ctx.context).apply {
            clipChildren = false
            clipToPadding = false
            addView(avatar, LayoutParams(shapeSize, shapeSize, Gravity.CENTER))
            // ha-tile-badge: top right of the shape, hanging over its edge.
            addView(badge, LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.TOP or Gravity.END).apply {
                topMargin = ctx.px(3f)
                rightMargin = ctx.px(3f)
            })
        }
        val dp = ctx.dp
        fun infoStyle(size: Float, weight: Int, lh: Float, ls: Float) = MdStyle().apply {
            fontSize = size; fontWeight = weight; lineHeight = lh; letterSpacing = ls; color = primaryText
        }
        // `fixed-info-height`: the primary sits on a 16 px line, centered in a 32 px box.
        val primary = MarkdownRenderer.cssLine(ctx.context, dp, "", infoStyle(14f, 500, if (fixedInfo) 16f else 22.4f, 0.1f)).apply {
            ellipsize = TextUtils.TruncateAt.END
        }
        val secondary = MarkdownRenderer.cssLine(ctx.context, dp, "", infoStyle(12f, 400, 14.4f, 0.4f)).apply {
            maxLines = if (multiline) Int.MAX_VALUE else 1
            ellipsize = if (multiline) null else TextUtils.TruncateAt.END
        }
        if (vertical) {
            primary.gravity = Gravity.CENTER_HORIZONTAL
            secondary.gravity = Gravity.CENTER_HORIZONTAL
            primary.textAlignment = TEXT_ALIGNMENT_CENTER
            secondary.textAlignment = TEXT_ALIGNMENT_CENTER
        }
        // A vertical card's height is its content's: GeckoView stacks the 22.4 and 14.4 px lines at their fractional
        // tops (55.2 device px at 1.5x), where each TextView's own box rounds up (56) ([CssLinesColumn]).
        val labels = (if (vertical && !fixedInfo && !multiline) CssLinesColumn(ctx.context).apply {
            line(primary, 22.4f * dp)
            line(secondary, 14.4f * dp)
        } else LinearLayout(ctx.context)).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START
            if (fixedInfo) {
                addView(FrameLayout(ctx.context).apply {
                    addView(primary, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
                }, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(32f)).apply { bottomMargin = ctx.px(2f) })
            } else {
                addView(primary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            addView(secondary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val gap = ctx.px(4f)
        val row = LinearLayout(ctx.context).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (vertical) Gravity.CENTER_HORIZONTAL or Gravity.TOP else Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            // HA's tile content: vertical is a centered column with 10 / 8 px padding and 2 px gaps.
            if (vertical) setPadding(ctx.px(8f), ctx.px(10f), ctx.px(8f), ctx.px(10f)) else setPadding(gap, 0, ctx.px(10f), 0)
            minimumHeight = ctx.px(56f)
            addView(avatarFrame, LinearLayout.LayoutParams(shapeBox, shapeBox).apply {
                when {
                    fixedInfo -> bottomMargin = ctx.px(2f)
                    // ha-tile-icon's 6 px padding is taken back by a -6 px margin: the column lays out the 36 px
                    // shape, then the content's 10 px gap.
                    vertical -> { topMargin = -ctx.px(6f); bottomMargin = ctx.px(10f - 6f) }
                    else -> marginEnd = gap
                }
            })
            addView(labels, LinearLayout.LayoutParams(if (vertical) MATCH_PARENT else 0, WRAP_CONTENT, if (vertical) 0f else 1f))
            // HA's vertical tile draws its info 6 px into the icon's 48 px box (measured in HA's DOM: the info
            // starts 44 px under the icon box's top while the column is centered as if it didn't).
            if (fixedInfo) labels.translationY = -6f * ctx.dp
        }
        // `features`: HA's own card features under the content (or the first beside it, `features_position: inline`,
        // never on a vertical card), for the card's `entity`, in its color ([buildFeatures], [featureColor]).
        val hasFeatures = (raw.optJSONArray("features")?.length() ?: 0) > 0
        var inlineFeature = false
        val features = if (!hasFeatures) null else buildFeatures(row, config.entity, ctx.px(10f), vertical) {
            // `.container.horizontal .features-inline`: the content gives up its end padding to the feature beside it.
            inlineFeature = true
            row.setPaddingRelative(row.paddingStart, 0, 0, 0)
            (labels.layoutParams as LinearLayout.LayoutParams).marginEnd = ctx.px(10f)
        }
        // Mushroom 5's horizontal content (`.content`, min-height 56 px) starts at the card's padding: card-mod padding
        // moves it, it doesn't shrink it (HA's DOM: `padding: 8px` puts it 8 px lower and lets it run 8 px past the
        // bottom). A 56 px card with that padding has 40 px inside, so the height is set, not left to the content.
        val fixedHeight = !vertical && !multiline && features == null
        // The container runs into the card's bottom padding: drawn there, as HA's overflow shows it.
        if (fixedHeight) clipToPadding = false
        if (features != null) {
            // `.row { flex: 1 }` over the features: the content takes the height they leave, centered in it.
            addView(features.rootCol, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            addView(row, LayoutParams(MATCH_PARENT, if (fixedHeight) ctx.px(56f) else WRAP_CONTENT, if (fixedHeight) Gravity.TOP else Gravity.CENTER_VERTICAL))
        }
        mushroom = MushroomTemplateViews(row, avatar, icon, picture, badge, badgeIcon, primary, secondary)
        if (interactiveIcon) {
            avatar.isClickable = true
            avatar.setOnClickListener { if (iconAction.action != "none") ctx.performAction(iconAction, config.entity) }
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
            setOnClickListener { ctx.performAction(tapAction, entityId) }
            applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
        }
        bindHoldAction(holdAction, entityId)
        bindDoubleTapAction(doubleTap, entityId)

        var iconName = ""
        var iconColor: Int? = null
        var pictureUrl = ""
        /**
         * The card's `picture` as rendered. HA keeps `ha-tile-icon` (and its badge and icon action) for any truthy
         * picture, even one that fails to load, so the icon box follows this, not [pictureUrl], which a failed load
         * clears so the next delivery asks again.
         */
        var pictureValue = ""
        /** The picture of [pictureUrl] has loaded: until then (or when it fails) the icon shows. */
        var pictureLoaded = false
        var badgeIconName = ""
        var badgeTextValue = ""
        var badgeColorValue: Int? = null
        /**
         * template-card.ts's render: the row only with an icon, a picture or text (`icon || picture || primary ||
         * secondary`), and, on a vertical card in a fixed info height, the info's 6 px pull into the icon's box only
         * when there is one. Unnamed text (no primary or secondary) leaves a clickable card nothing to read: it's
         * named after its entity, or what a tap does, for TalkBack.
         */
        fun refreshContent() {
            val noIcon = iconName.isBlank() && pictureValue.isBlank()
            val noText = primary.text.isNullOrBlank() && secondary.text.isNullOrBlank()
            // With an inline feature the row stays: it holds the feature beside the (empty) content.
            mushroom?.row?.visibility = if (noIcon && noText && !inlineFeature) GONE else VISIBLE
            // `.container.feature-only`: no content, the features at the bottom with `--ha-space-3` all around.
            if (features != null && !inlineFeature) {
                features.rootCol.gravity = if (noIcon && noText) Gravity.BOTTOM else Gravity.NO_GRAVITY
                features.rootCol.setPadding(0, if (noIcon && noText) ctx.px(12f) else 0, 0, features.rootCol.paddingBottom)
            }
            if (fixedInfo) labels.translationY = if (noIcon) 0f else -6f * ctx.dp
            contentDescription = if (!noText || !isClickable) null
                else config.entity?.let { ctx.store[it]?.displayName ?: it } ?: tapActionLabel
        }
        fun refreshAvatar() {
            // template-card.ts renders `ha-tile-icon` only for `icon || picture`: with neither, no shape at all.
            val noIcon = iconName.isBlank() && pictureValue.isBlank()
            avatarFrame.visibility = if (noIcon) GONE else VISIBLE
            refreshContent()
            // The content's own `padding: 0 10px`: the icon box's 6 px (taken back by its -6 px margin) sits in it, so
            // without the icon the text starts at 10 px.
            mushroom?.row?.let { r -> if (!vertical) r.setPaddingRelative(if (noIcon) ctx.px(10f) else gap, 0, if (inlineFeature) 0 else ctx.px(10f), 0) }
            val showPicture = pictureUrl.isNotBlank() && pictureLoaded
            picture.visibility = if (showPicture) VISIBLE else GONE
            icon.visibility = if (showPicture) GONE else VISIBLE
            // getWeatherSvgIcon: an icon `weather-<condition>` draws Mushroom's weather picture, 36 px, with no shape
            // (`ha-tile-icon.weather`: `--tile-icon-opacity: 0`, square corners).
            val weather = iconName.trim().takeIf { it.startsWith("weather-") }?.removePrefix("weather-")
                ?.takeIf { it in MUSHROOM_WEATHER_SVGS }
                ?.let { HaWeatherSvg.forCondition(it, night = true, vars = ctx.theme.vars, mushroom = true) }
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
                renewing { ctx.subscribeTemplate(sent) { rendered -> ctx.main.post { apply(rendered.trim()) } } }
            } else {
                apply(tpl)
            }
        }
        fun TextView.setLine(v: String) {
            val old = text as? android.text.Spanned
            val span = old?.getSpans(0, old.length, CssLineBoxSpan::class.java)?.firstOrNull()
            val sb = android.text.SpannableStringBuilder(v)
            if (span != null) sb.setSpan(span, 0, sb.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            text = sb
            visibility = if (v.isEmpty()) GONE else VISIBLE
        }
        // template-card.ts reads `primary` alone: a `name` is not its text.
        bindTpl("primary", "") { v -> primary.setLine(v); refreshContent() }
        bindTpl("secondary", "") { v -> secondary.setLine(v); refreshContent() }
        bindTpl("icon", config.icon ?: "") { v -> iconName = v; refreshAvatar() }
        // migrateTemplateCardConfig: `icon_color` is the old name of `color`, which wins when both are set.
        bindTpl(if (raw.has("color") || !raw.has("icon_color")) "color" else "icon_color", "") { v ->
            // template-card.ts's computeCssColor: a theme color name is the theme's `--<name>-color`, anything else a CSS color.
            iconColor = templateCssColor(v); refreshAvatar()
        }
        bindTpl("picture", "") { v ->
            val valueChanged = v != pictureValue
            pictureValue = v
            if (v == pictureUrl) {
                // Same URL, but after a failed load `pictureUrl` is blank while the value wasn't: a value that now
                // goes blank still drops the icon box, as Mushroom does as soon as `picture` is empty.
                if (valueChanged) refreshAvatar()
                return@bindTpl
            }
            // A new picture: the old one goes at once, and the icon shows until this one loads (or if it fails).
            pictureUrl = v
            pictureLoaded = false
            picture.setImageDrawable(null)
            refreshAvatar()
            if (v.isNotBlank()) ctx.loadImage(v, this) { bmp ->
                if (pictureUrl != v) return@loadImage
                if (bmp != null) {
                    picture.setImageDrawable(CircleCropDrawable(bmp))
                    pictureLoaded = true
                    refreshAvatar()
                } else {
                    // Failed: the icon stays, and the next delivery of the same picture asks again.
                    pictureUrl = ""
                }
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

    /**
     * Mushroom's `computeCssColor` (`ha/common/color/compute-color.ts`), as the template card reads `color` and
     * `badge_color`: a theme color name (`red`, `primary`, `disabled`, ...) is the theme's `--<name>-color`, so a theme
     * that redefines it wins; anything else is a CSS color. Blank or unreadable: null (the card's default).
     */
    private fun templateCssColor(v: String): Int? =
        v.trim().takeIf { it.isNotEmpty() && it != "none" }?.let { HaStateColor.cssColor(ctx, it) ?: MushroomColors.parse(it, ctx.theme) }

    /** True when the HA this card shows is [year].[month] or later (or doesn't say: the current one). */
    private fun haAtLeast(year: Int, month: Int): Boolean = HaRelease.atLeast(ctx.haConfig(), year, month)

    private fun renderState(s: EntityState?) {
        // HA's tile names an entity on a device "<device> <entity>" (the device alone for its main entity).
        titleView.setTextIfChanged(config.name(s) ?: config.entity?.let(HaDisplay::deviceEntityName) ?: s?.friendlyName ?: config.entity.orEmpty())
        // `name: ""` (or `[]`): ha-tile-info's empty primary (Mushroom's state-info `.primary`) is an element with no
        // text and no height, so the state sits alone in the middle; a fixed info height still reserves the primary's
        // 32 px.
        if (config.type != MUSHROOM_TEMPLATE) titleView.visibility = if (titleView.text.isNotEmpty()) VISIBLE else if (fixedInfoTitle) INVISIBLE else GONE
        val hideState = config.raw.optBoolean("hide_state", false)
        // A fixed info height keeps the empty secondary in the layout (0 px tall, its 2 px gap): see [buildTile].
        stateView.visibility = if (!hideState) VISIBLE else if (fixedInfoTitle) INVISIBLE else GONE
        when {
            // HA's <state-display>: the `state_content` parts (or the domain's own), joined by " · ". A relative time
            // ("In 3 hours") or a running timer is drawn again each second, while on screen.
            isTile && s != null -> ctx.showRelativeOr(
                stateView, s,
                HaStateDisplay.of(s, HaStateDisplay.contentOf(config.raw.opt("state_content")), ctx.now(), ctx.haConfig()).text,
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

    /** The pulse runs only while it's drawn: attached, shown (not a hidden cached view) and not culled. */
    private fun syncPulse() {
        if (pulsing && isAttachedToWindow && isShown && !culled) startPulse() else stopPulse()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (pulsing || pulseAnimator != null) syncPulse()
    }

    override fun onCulledChanged(culled: Boolean) {
        super.onCulledChanged(culled)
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
        val error = ThemeResolver.parseColor(ctx.theme.vars["error-color"]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) })
            ?: 0xFFDB4437.toInt()
        var showingError = false
        timerBlink = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val on = it.animatedFraction < 1f && timerBlinkShowsError((it.animatedValue as Float) * 1000f)
                if (on == showingError) return@addUpdateListener
                showingError = on
                paintTileIcon(if (on) error else null)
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
        if (shape) badgeOval.setColor(withAlpha(color, 0.2f))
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
        val inset = ctx.px(6f)
        iconWrap.setPadding(inset, inset, inset, inset)
        iconBadge.setIcon("mdi:help", iconBadge.tintColor)
        tintBadge(mushroomDisabled)
        val badge = badge()
        badge.visibility = VISIBLE
        tileBadgeFill.setColor(mushroomDanger)
        tileBadgeIcon?.let { it.visibility = VISIBLE; it.setIcon("mdi:exclamation-thick", Color.WHITE) }
    }

    /** This view draws HA's `tile` card (not a Mushroom card drawn with the tile's parts). */
    private val isTile: Boolean get() = config.type == "tile"

    /** The features take the card's color (`--feature-color: var(--tile-color)`): the tile's and the template card's. */
    private val tintsFeatures: Boolean get() = isTile || config.type == MUSHROOM_TEMPLATE

    /** The Mushroom template card's `--tile-color`: its `color` as rendered, else `--state-inactive-color` ([buildMushroomTemplate]). */
    private var templateTileColor: Int? = null

    /** `--feature-color`: the tile's [tileColor], or the template card's own color. */
    private fun featureColor(s: EntityState?): Int =
        if (config.type == MUSHROOM_TEMPLATE) templateTileColor ?: ctx.theme.stateInactiveColor else tileColor(s)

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
        config.raw.optString("color", "").takeIf { it.isNotEmpty() }?.let { c ->
            return if (active) HaStateColor.cssColor(ctx, c) ?: fallback else fallback
        }
        if (s.domain == "person" || s.domain == "device_tracker") return fallback
        if (s.domain == "light") {
            val rgb = (s.attributes["rgb_color"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
            if (rgb != null && rgb.size >= 3) return contrastLightColor(rgb[0], rgb[1], rgb[2])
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
            s.state == "unavailable" -> show("mdi:exclamation-thick", HaStateColor.property(ctx, "orange-color") ?: 0xFFFF9800.toInt())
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
                show(HaDisplay.attributeIcon(s, attribute, action, HaRelease.is202612(ctx.haConfig())), HaStateColor.of(ctx, s, mode ?: s.state))
                // role="img", named by the action ("Heating").
                badge().contentDescription = HaDisplay.attributeLabel(s, attribute, action, HaRelease.is202612(ctx.haConfig())) ?: action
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
     * in a 36 px box with HA's picture corners (`--ha-border-radius-lg`; square for an update, 4 px for a media
     * player), with no tinted shape. The icon stays until the picture has loaded, or when there is none.
     */
    private fun renderPicture(s: EntityState?) {
        val raw = if (config.raw.optBoolean("show_entity_picture", false) && s != null) {
            ((s.attributes["entity_picture_local"] as? String)?.takeIf { it.isNotEmpty() } ?: s.entityPicture)
        } else null
        val url = raw?.let { if (s?.domain == "camera") cameraUrl(it, 80) else it }
        if (url == pictureUrl) return
        pictureUrl = url
        pictureView?.setImageDrawable(null)
        showPicture(false)
        if (url == null) return
        ctx.loadImage(url, this) { bmp ->
            if (pictureUrl != url) return@loadImage
            // A failed load (HA's image server down) isn't remembered: the next draw with this picture asks again.
            if (bmp == null) { pictureUrl = null; return@loadImage }
            val radius = when (s?.domain) {
                "update" -> 0f
                "media_player" -> 4f
                else -> 12f
            } * ctx.dp
            picture().setImageDrawable(RoundedCoverDrawable(bmp, radius))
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
            val inset = ctx.px(6f)
            iconWrap.setPadding(inset, inset, inset, inset)
            iconBadge.setIcon(iconName, iconBadge.tintColor)
            tintBadge(mushroomIconColor(config.type, config.raw, s, ctx.theme) ?: mushroomDisabled)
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

    /** HA's select dropdown: a popup with every option; picking one calls `select.select_option`. */
    private fun showSelectMenu(anchor: View, entityId: String) {
        val opts = (ctx.store[entityId]?.attributes?.get("options") as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
        if (opts.isEmpty()) return
        val menu = PopupMenu(ctx.context, anchor)
        opts.forEachIndexed { i, opt -> menu.menu.add(0, i, i, opt) }
        menu.setOnMenuItemClickListener { item ->
            val opt = opts.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
            // `input_select.select_option` for an input_select, `select.select_option` for a select, as HA's feature does.
            ctx.callService(entityId.substringBefore('.'), "select_option", JSONObject().put("entity_id", entityId).put("option", opt), null)
            true
        }
        menu.show()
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
        var iconColor: Int = 0
        var badgeColor: Int = 0
    }

    /** What [buildFeatures] made: the card's column, and the features [bindFeatures] keeps current itself. */
    private class TileFeatureViews(
        val rootCol: LinearLayout,
        val brightnessSlider: HaHorizontalSliderView?,
        val selectBox: TextView?,
        val selectArrow: MdiIconView?,
    )

    companion object {
        const val MUSHROOM_TEMPLATE = "custom:mushroom-template-card"

        /** Mushroom's `weatherSVGs` (`utils/icons/weather-icon.ts`): the conditions an icon `weather-<name>` draws. */
        private val MUSHROOM_WEATHER_SVGS = setOf(
            "clear-night", "cloudy", "fog", "lightning", "lightning-rainy", "partlycloudy", "pouring", "rainy", "hail",
            "snowy", "snowy-rainy", "sunny", "windy", "windy-variant",
        )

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
        /**
         * The toggle feature's knob icon: hui-toggle-card-feature's `DOMAIN_ICONS` (a siren, a light and a fan have their
         * own), `mdi:power` / `mdi:power-off` for the rest of its domains. A lock, cover or valve (not HA's feature's
         * domains) keeps the domain's icon.
         */
        internal fun toggleFeatureIcon(domain: String, on: Boolean, st: EntityState?): String = when (domain) {
            "siren" -> if (on) "mdi:volume-high" else "mdi:volume-off"
            "light" -> if (on) "mdi:lightbulb-on" else "mdi:lightbulb-off"
            "fan" -> if (on) "mdi:fan" else "mdi:fan-off"
            "lock", "cover", "valve" -> HaDisplay.domainIcon(EntityState(st?.entityId ?: "$domain.x", if (on) "on" else "off",
                st?.attributes?.filterKeys { it == "device_class" } ?: emptyMap())) ?: toggleIcon(domain, on)
            else -> if (on) "mdi:power" else "mdi:power-off"
        }

        /** The knob's icon for a domain without HA's icon data (a lock's padlock): [toggleFeatureIcon]'s fallback. */
        fun toggleIcon(domain: String, on: Boolean): String = when (domain) {
            "siren" -> if (on) "mdi:volume-high" else "mdi:volume-off"
            "light" -> if (on) "mdi:lightbulb-on" else "mdi:lightbulb-off"
            "fan" -> if (on) "mdi:fan" else "mdi:fan-off"
            "lock" -> if (on) "mdi:lock-open-variant" else "mdi:lock"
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

        /**
         * `hui-tile-card`'s light color: the light's `rgb_color` with a pale one lifted for contrast (HSV saturation
         * under 0.1 drawn at value 225, under 0.4 raised to 0.4), as `rgb2hex(hsv2rgb(...))` rounds it.
         */
        internal fun contrastLightColor(r: Double, g: Double, b: Double): Int {
            val v = maxOf(r, g, b)
            val c = v - minOf(r, g, b)
            val h0 = if (c == 0.0) 0.0 else when (v) { r -> (g - b) / c; g -> 2 + (b - r) / c; else -> 4 + (r - g) / c }
            val h = 60 * (if (h0 < 0) h0 + 6 else h0)
            var sat = if (v == 0.0) 0.0 else c / v
            var value = v
            if (sat < 0.4) { if (sat < 0.1) value = 225.0 else sat = 0.4 }
            fun f(n: Int): Double {
                val k = (n + h / 60) % 6
                return value - value * sat * maxOf(minOf(k, 4 - k, 1.0), 0.0)
            }
            fun ch(x: Double) = Math.round(x.coerceIn(0.0, 255.0)).toInt()
            return dev.glassworks.engine.vitro.data.LightColor.pack(ch(f(5)), ch(f(3)), ch(f(1)))
        }

        /** HA's `cameraUrlWithWidthHeight`: the size appended to the proxy URL's query (it always has a token). */
        private fun cameraUrl(url: String, width: Int): String = "$url&width=$width&height=$width"

        /** `CoverEntityFeature` and `FanEntityFeature` bits the features read. */
        private const val COVER_OPEN = 1
        private const val COVER_CLOSE = 2
        private const val COVER_STOP = 8
        private const val FAN_SET_SPEED = 1

        /** View tag prefix naming the feature type a feature view was built for. */
        private const val FEATURE_TAG = "tile-feature:"

        /** HA's `DOMAINS_TOGGLE`: the domains whose tile icon toggles by default (not covers or locks). */
        private val ICON_TOGGLE_DOMAINS = ActionConfig.DOMAINS_TOGGLE

        /** Domains whose tile icon presses by default (`toggle` on them presses / activates). */
        private val PRESS_DOMAINS = setOf("button", "input_button", "scene")
        const val LOCKED_GREEN = 0xFF4CAF50.toInt()
        const val UNLOCKED_RED = 0xFFF44336.toInt()
        /** HA's default `--warning-color`. */
        const val WARNING_ORANGE = 0xFFFFA600.toInt()
        private const val SEGMENT_LIGHT = 0xFFF0F0F0.toInt()
        private const val SEGMENT_DARK = 0xFF2A2A2A.toInt()
        private const val HVAC_HEAT = 0xFFFF6F22.toInt()
        private const val HVAC_COOL = 0xFF2196F3.toInt()
        private const val HVAC_OFF = 0xFF757575.toInt()
        private const val HVAC_DRY = 0xFFEFBD07.toInt()
        private val DEFAULT_HVAC_MODES = listOf("off", "heat", "cool")
        private val TOGGLE_FEATURE_DOMAINS = setOf(
            "light", "switch", "fan", "input_boolean", "automation", "siren", "humidifier", "climate",
            "media_player", "remote", "water_heater", "script",
        )
        private const val MAX_FAVORITES = 8
        private val FAVORITE_KEYS = listOf("rgb_color", "rgbw_color", "rgbww_color", "hs_color", "xy_color", "color_temp_kelvin")

        /** HA's six default favorite hues, as `rgb_color`. */
        private val DEFAULT_RGB_FAVORITES = listOf(
            Triple(127, 172, 255), Triple(215, 150, 255), Triple(255, 158, 243),
            Triple(255, 110, 84), Triple(255, 202, 84), Triple(184, 255, 84),
        )

        /** HA's vacuum commands, in its order: icon and label. */
        private val VACUUM_COMMANDS = linkedMapOf(
            "start_pause" to ("mdi:play" to "Start"),
            "stop" to ("mdi:stop" to "Stop"),
            "clean_spot" to ("mdi:target-variant" to "Clean spot"),
            "locate" to ("mdi:map-marker" to "Locate"),
            "return_home" to ("mdi:home-map-marker" to "Return home"),
        )
        private val VACUUM_FALLBACK_ICONS = mapOf("clean_spot" to "mdi:robot-vacuum", "locate" to "mdi:bell", "return_home" to "mdi:home")
        private const val BADGE_FADE_MS = 180L

        /** The 10 dp rounded fill under HA 2026's tile features (dropdowns, cover buttons). */
        /** HA's feature controls' fill: `--disabled-color` (#464646 dark, #bdbdbd light) at 20%, 12 px corners. */
        fun featureFill(ctx: VitroCardContext) = GradientDrawable().apply {
            cornerRadius = 12f * ctx.dp
            val base = ThemeResolver.parseColor(ctx.theme.vars["disabled-color"]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) })
                ?: if (ctx.theme.dark) 0xFF464646.toInt() else 0xFFBDBDBD.toInt()
            setColor(withAlpha(base, 0.2f))
        }
    }
}

/** A bitmap center-cropped into the circle that fills its bounds, as CSS `object-fit: cover` in a round box. */
internal class CircleCropDrawable(private val bitmap: android.graphics.Bitmap) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = android.graphics.BitmapShader(bitmap, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
    }
    private val matrix = android.graphics.Matrix()

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val scale = maxOf(w / bitmap.width, h / bitmap.height)
        matrix.setScale(scale, scale)
        matrix.postTranslate(bounds.left + (w - bitmap.width * scale) / 2f, bounds.top + (h - bitmap.height * scale) / 2f)
        paint.shader.setLocalMatrix(matrix)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), minOf(b.width(), b.height()) / 2f, paint)
    }

    override fun getIntrinsicWidth() = bitmap.width
    override fun getIntrinsicHeight() = bitmap.height
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable API") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** A picture covering its bounds (`object-fit: cover`, centered), cut to a rounded rectangle of [radius] px. */
internal class RoundedCoverDrawable(private val bitmap: android.graphics.Bitmap, private val radius: Float) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = android.graphics.BitmapShader(bitmap, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
    }
    private val matrix = android.graphics.Matrix()
    private val rect = RectF()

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
        if (radius <= 0f) canvas.drawRect(rect, paint) else canvas.drawRoundRect(rect, radius, radius, paint)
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

internal object MushroomPersonCardSpec : CardSpec(
    type = "custom:mushroom-person-card",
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
    build = { if (card.entity != null) TileCardView(ctx, card) else HaErrorCardView(ctx, "Specify an entity") },
    // hui-tile-card's getCardSize: 1, one more when vertical, and the feature rows below the info.
    // Without an entity, hui-error-card's 1.
    masonry = MasonrySize.Static {
        if (card.entity == null) 1 else 1 + (if (raw.optBoolean("vertical", false)) 1 else 0) +
            dev.glassworks.engine.vitro.ui.HaGridSize.tileFeatureLayout(raw).second
    },
    // hui-tile-card's getGridOptions: `min_columns` 6 (12 with inline features, 3 when vertical) and `min_rows`
    // its own rows, so a smaller `grid_options` is clamped up to them.
    // A tile without an entity is HA's error card (setConfig threw): hui-error-card's minimums.
    gridMinimums = {
        if (card.entity == null) HaGridSize(6, 1) else {
            val (inline, rows) = tileFeatureLayout(card.raw)
            val vertical = card.raw.optBoolean("vertical", false)
            HaGridSize(if (vertical) 3 else if (inline) 12 else 6, 1 + rows + if (vertical) 1 else 0)
        }
    },
    // A tile without an entity is HA's error card: hui-error-card's 6 x 1.
    gridDefaults = {
        if (card.entity == null) HaGridSize(6, 1) else {
            val vertical = raw.optBoolean("vertical", false)
            // Inline, the first feature sits beside the info; the others go below in up to two columns. HA's
            // `columns` stays 6, and its `min_columns` of 12 clamps it ([minimums]).
            val (_, featureRows) = tileFeatureLayout(raw)
            HaGridSize(6, 1 + featureRows + if (vertical) 1 else 0)
        }
    },
    fullHeight = true,
)
