/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.tileRowHeightCss

/**
 * HA's `ha-tile-container` with an `ha-tile-icon` and `ha-tile-info`, as the toggle-group, shortcut and alert cards
 * use it: a 56 px row (`padding: 0 10px`, 10 px gap), or a centered column when [vertical], with the 36 px icon (a
 * 24 px glyph, on a 20% disc of `--tile-color` when the icon has its own action) and the 14 px primary line over the
 * 12 px secondary one. The same geometry as Vitro's tile card ([TileCardView]).
 */
abstract class HaTileLikeCardView(ctx: VitroCardContext, protected val vertical: Boolean) : CardSurface(ctx), ExactHeight {
    override val contentInsideBorder: Boolean get() = false

    protected val iconView = MdiIconView(ctx.context)
    protected val iconFrame = FrameLayout(ctx.context)
    internal val style = TileInfoStyle(ctx)
    protected val primary: TextView = style.primary.let { smallText(ctx, it.size, it.color, it.weight) }
    protected val secondary: TextView = style.secondary.let { smallText(ctx, it.size, it.color, it.weight) }
    private val disc = CornerShape(ctx.dp) { ctx.tileIconCorners() }
    protected val row: LinearLayout = MirrorLinearLayout(ctx.context)
    private val info = LinearLayout(ctx.context)

    /** ha-tile-info's lines, CSS px: the primary's 14 px on `--ha-line-height-normal` (1.6), the secondary's 12 px on
     *  `--ha-line-height-condensed` (1.2), both at the dashboard's font scale as the text is. */
    private val primaryLine: Float get() = style.primary.line * ctx.theme.fontScale
    private val secondaryLine: Float get() = style.secondary.line * ctx.theme.fontScale
    private var fixedInfoApplied = false

    init {
        style.follow(primary, secondary)
        val pad = ctx.px(10f)
        row.apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (vertical) Gravity.CENTER else Gravity.CENTER_VERTICAL
            // `.content`: `padding: 0 10px`, or `.vertical`'s `10px var(--ha-space-2)`; `gap: 10px` either way.
            if (vertical) setPadding(ctx.px(8f), pad, ctx.px(8f), pad) else setPadding(pad, 0, pad, 0)
            minimumHeight = ctx.px(ctx.tileRowHeightCss())
        }
        val inset = ctx.px(6f)
        iconFrame.setPadding(inset, inset, inset, inset)
        iconFrame.addView(iconView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        row.addView(iconFrame, LinearLayout.LayoutParams(ctx.px(36f), ctx.px(36f)).apply {
            if (vertical) bottomMargin = pad else marginEnd = pad
        })
        info.apply {
            orientation = LinearLayout.VERTICAL
            // The snapped baselines can put the last descender past LinearLayout's whole-pixel box.
            if (ctx.dp == 1f) clipChildren = false
            gravity = if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START
            primary.gravity = Gravity.CENTER_VERTICAL or (if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START)
            secondary.gravity = primary.gravity
            for (line in listOf(primary, secondary)) {
                (line as? GeckoCutText)?.pageParagraph = true
                // A Hebrew title stands on the same baseline as a Latin one: its line box is `line-height` (#4232).
                line.ownFontLineHeight()
            }
            primary.setCssLetterSpacing(style.primary.spacingEm)
            secondary.setCssLetterSpacing(style.secondary.spacingEm)
            // Each line as wide as the info, its text centered in it when vertical: Android lays a centered line out at a
            // fraction of a px, where GeckoView centers HA's (`text-align: center`), not at the whole px a view lands on.
            // Their lines grow with the text: 14 px on 1.6 and 12 px on 1.2, at the dashboard's font scale.
            addView(primary, LinearLayout.LayoutParams(MATCH_PARENT, (primaryLine * ctx.dp).roundToInt()))
            addView(secondary, LinearLayout.LayoutParams(MATCH_PARENT, (secondaryLine * ctx.dp).roundToInt()))
        }
        row.addView(info, LinearLayout.LayoutParams(if (vertical) MATCH_PARENT else 0, WRAP_CONTENT, if (vertical) 0f else 1f))
        addView(row, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /**
     * Whether the info lines cut at ha-tile-container's own box ([exactLineBoxes]). The toggle-group card lays its
     * container out itself (its row's margins), so it keeps the box its layout gives.
     */
    protected open val containerLinesExact: Boolean get() = true

    /**
     * How far ha-tile-container's `margin: calc(-1 * var(--ha-card-border-width, 1px))` falls short of the border drawn, px:
     * GeckoView floors that (1.5 to 1 at 1.5x), so the container runs half a px past each edge, and the card is 83 px tall
     * around its 84, as a tile is ([TileCardView]). At 84 every such card in a stack pushed the next one a px down (#4141).
     */
    private val containerOver: Float get() = laidBorderPx - cardTheme.cardBorderWidthDp * ctx.dp

    /** Where that container starts, px from the row's own top: half a px over it at 1.5x. For a text placed by the container's middle. */
    protected val containerStart: Float get() = if (containerLinesExact) containerOver - (row.layoutParams as MarginLayoutParams).topMargin else 0f

    /** Whether the row runs over an ordinary border at its end, as GeckoView's container does: the alert card's text needs the px. */
    protected open val runsOverEnd: Boolean get() = false

    /** Places the row where ha-tile-container's `.container` is: also in by what a side of the border has more than the top's (#4013). */
    protected fun placeContainer() {
        val (moreLeft, moreRight) = borderEndsPastTopPx
        val moreBottom = borderPastTopPx(BORDER_BOTTOM)
        val lp = row.layoutParams as MarginLayoutParams
        val near = kotlin.math.floor(containerOver + 0.5f).toInt()
        val far = -kotlin.math.floor(-containerOver + 0.5f).toInt()
        // In an ordinary border the row keeps the card's own sides, but for the end of a card that [runsOverEnd]. In one thicker or
        // thinner than the variable's, it starts and ends where the container does (#4125).
        val moved = near > 0 || containerOver <= -1f
        val start = (if (moved) near else 0) + moreLeft
        val end = (if (moved || runsOverEnd) far else 0) + moreRight
        val under = far + moreBottom
        if (lp.leftMargin != start || lp.topMargin != near || lp.rightMargin != end || lp.bottomMargin != under) lp.setMargins(start, near, end, under)
    }

    /** The card's exact height at its own: the row's 56 px, or a vertical card's icon and lines. NaN where something else sizes it. */
    override val exactHeightPx: Float
        get() {
            val mod = activeCardMod
            if (!containerLinesExact || fixedInfoApplied || mod.positionFixed || mod.fixedHeight != null || mod.minHeight != null || mod.maxHeight != null) return Float.NaN
            val lines = listOf(primary to primaryLine, secondary to secondaryLine).filter { it.first.visibility != GONE }
            val icon = iconFrame.layoutParams as LinearLayout.LayoutParams
            val laid = if (vertical) row.paddingTop + row.paddingBottom + icon.height + icon.bottomMargin + lines.sumOf { it.first.layoutParams.height } else row.minimumHeight
            if (row.measuredHeight != maxOf(laid, row.minimumHeight)) return Float.NaN
            val rowMinCss = ctx.tileRowHeightCss()
            val content = if (vertical) maxOf(66f + lines.sumOf { it.second.toDouble() }.toFloat(), rowMinCss) else rowMinCss
            // In a slot too low for a thick border the content runs out of the card ([keepMinimumHeight]): the slot sizes it.
            return (paddingTop + paddingBottom + content * ctx.dp + 2 * containerOver + borderPastTopPx(BORDER_BOTTOM)).takeIf { it < measuredHeight + 1.5f } ?: Float.NaN
        }

    // ha-tile-container's .content keeps its own padding inside a padded ha-card.
    override fun clearDefaultInnerPadding() = Unit

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        placeContainer()
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        // A box that changed asks for a layout of the lines: they measure again with it.
        if (exactLineBoxes(widthMeasureSpec)) super.measureCard(widthMeasureSpec, heightMeasureSpec)
        // As [FeatureColumn]'s info.
        row.keepMinimumHeight()
    }

    /**
     * The info lines cut at the box GeckoView gives them, to a fraction of a px ([GeckoCutText.exactBox]).
     * ha-tile-container's `.container { margin: calc(-1 * var(--ha-card-border-width, 1px)) }` takes the variable,
     * while GeckoView draws the border floored to whole device px (1.5 -> 1 at density 1.5): the container runs half a
     * px past each edge of the card, and so does the info's box, which Gecko's text-overflow cuts at in app units
     * (unsnapped). The box is the card's exact width less its padding and the border drawn, plus the variable on each
     * side, less what the row takes round the lines: 127 px in a 150 px alert card at 1.5, where the row gives 126.
     * At 126 "Unavailable · 1 min. ago" kept "Unavailable ·" before its "…"; GeckoView keeps the space too,
     * "Unavailable · …" (device parity run, `w150/t-alert-available-to-unavailable`). The horizontal layout's lines
     * only (a vertical card's are as wide as their text). True when a box changed.
     */
    private fun exactLineBoxes(widthMeasureSpec: Int): Boolean {
        if (!containerLinesExact || vertical || MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) return false
        if (row.measuredWidth <= 0) return false
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val card = dev.glassworks.engine.vitro.ui.GridCardLayout.exactWidth(this)?.takeIf { kotlin.math.abs(it - w) < 1f } ?: w.toFloat()
        val container = card - paddingLeft - paddingRight - 2 * laidBorderPx - borderAcrossPastTopPx() + 2 * cardTheme.cardBorderWidthDp * ctx.dp
        val delta = container - row.measuredWidth
        var changed = false
        for (t in listOf(primary, secondary)) {
            if (t !is GeckoCutText) continue
            val box = if (kotlin.math.abs(delta) < 0.001f) null else t.measuredWidth - t.compoundPaddingLeft - t.compoundPaddingRight + delta
            if (t.exactBox != box) {
                t.exactBox = box
                changed = true
            }
        }
        return changed
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        val dp = ctx.dp
        if (dp != 1f || !containerLinesExact || fixedInfoApplied || secondaryLoading ||
            primary.visibility != VISIBLE || secondary.visibility != VISIBLE) return
        // Center ha-tile-info as one block. At 1x rounding its 22.4 and 14.4 px lines separately and
        // letting LinearLayout floor the remaining half pixel puts the baselines too close together.
        val first = style.primary.boxAu(primary, 1.6f, dp)
        val second = style.secondary.boxAu(secondary, 1.2f, dp)
        val before = if (vertical) iconFrame.height + (iconFrame.layoutParams as LinearLayout.LayoutParams).bottomMargin else 0
        val room = GeckoSnap.au((row.height - row.paddingTop - row.paddingBottom - before).toFloat(), dp)
        val start = GeckoSnap.au(row.paddingTop + before - info.top + containerStart, dp) + (room - first - second) / 2
        primary.baselineAt(GeckoSnap.snap(start + GeckoSnap.baselineInLine(primary.paint, first, dp), dp))
        secondary.baselineAt(GeckoSnap.snap(start + first + GeckoSnap.baselineInLine(secondary.paint, second, dp), dp))
    }

    protected fun snapVerticalIcon() {
        // ha-tile-container centers the icon before snapping. LinearLayout floors a half pixel,
        // but rounding the track first also loses the fraction in a 497.8 CSS px section.
        val dp = ctx.dp
        val track = (layoutParams as? HaGridLayout.LayoutParams)?.exactWidthCss?.times(dp)
            ?.takeIf { kotlin.math.abs(it - width) < 1f } ?: width.toFloat()
        val inner = row.width - row.paddingLeft - row.paddingRight + (track - width)
        val x = row.paddingLeft + GeckoSnap.centeredTop(0, GeckoSnap.au(inner, dp), iconFrame.width, dp)
        iconFrame.offsetLeftAndRight(x - iconFrame.left)
    }

    /** Colors the icon [color]; [disc] draws its 20% shape behind it, as an `interactive` `ha-tile-icon` does. */
    protected fun paintIcon(icon: String, color: Int, withDisc: Boolean) {
        iconView.setIcon(icon, color)
        if (withDisc) {
            disc.setColor(withAlpha(color, 0.2f))
            iconFrame.background = disc
        } else {
            iconFrame.background = null
        }
    }

    /**
     * Whether the card passes ha-tile-container `fixedInfoHeight` on a [vertical] layout, whose
     * `--_tile-info-fixed-primary-min-height` keeps an empty primary's line.
     */
    protected open val fixedInfoHeight: Boolean get() = false

    /**
     * ha-tile-container's `.vertical.fixed-info-height` (frontend 20261125.1): a 2 px gap under the icon instead of
     * 10 px, and ha-tile-info's `--_tile-info-fixed-*` sizes: the info at least `--ha-space-12` (48 px) tall with its
     * lines centered in it (`justify-content: center`) 2 px apart, the primary line at least `--ha-space-8` (32 px)
     * with its text centered (`align-items: center`). Every tile in the grid reserves the same height, so the icon
     * sits where HA's does whatever the lines hold. Applied on the first [setLines], once the subclass has its config.
     */
    private fun applyFixedInfoHeight() {
        fixedInfoApplied = true
        (iconFrame.layoutParams as LinearLayout.LayoutParams).bottomMargin = ctx.px(2f)
        info.minimumHeight = ctx.px(48f)
        info.gravity = Gravity.CENTER
        primary.layoutParams = (primary.layoutParams as LinearLayout.LayoutParams).apply {
            height = maxOf(height, ctx.px(32f))
        }
        secondary.layoutParams = (secondary.layoutParams as LinearLayout.LayoutParams).apply { topMargin = ctx.px(2f) }
    }

    /** Whether the secondary line is HA's loading skeleton ([HaSkeletonTextDrawable]), `secondaryLoading`. */
    internal var secondaryLoading: Boolean = false
        private set

    private val skeleton by lazy {
        val vars = ctx.theme.vars
        HaSkeletonTextDrawable(
            // ha-skeleton.ts: `--ha-color-fill-neutral-normal-resting`, its sheen `--ha-color-fill-neutral-normal-hover`.
            fill = ctx.theme.color("ha-color-fill-neutral-normal-resting"),
            sheen = ctx.theme.color("ha-color-fill-neutral-normal-hover"),
            // `--ha-skeleton-border-radius`, `var(--ha-border-radius-sm)`.
            radius = (vars["ha-border-radius-sm"]?.trim()?.removeSuffix("px")?.toFloatOrNull() ?: 4f) * ctx.dp,
            maxWidth = 140f * ctx.dp,
            // `.indicator { height: 0.75em }` of the secondary line's text.
            barHeight = 0.75f * style.secondary.size * ctx.theme.fontScale * ctx.dp,
            waveWidth = 400f * ctx.dp,
            rtl = { pageRtl(secondary) },
            animating = { AnimatorScale.animating(context) },
        )
    }

    /**
     * The info's two lines: [first] over [second] (none when null), or, while [loading], over HA's skeleton of a line
     * (`secondaryLoading`), which takes the line's height so the text replacing it moves nothing. An empty [first]
     * takes no room, as ha-tile-info's empty `<span slot="primary">` (a flex item with no text) has no height: a
     * shortcut with only a `description`, an alert with `name: ""`, shows its second line alone, centered. A vertical
     * card with a fixed info height keeps the line.
     */
    protected fun setLines(first: String, second: String?, loading: Boolean = false) {
        if (vertical && fixedInfoHeight && !fixedInfoApplied) applyFixedInfoHeight()
        primary.text = first
        primary.visibility = if (first.isNotEmpty()) VISIBLE else if (vertical && fixedInfoHeight) INVISIBLE else GONE
        secondaryLoading = loading
        secondary.foreground = if (loading) skeleton else null
        secondary.text = if (loading) "" else second.orEmpty()
        // With a fixed info height ha-tile-info's empty second line keeps its 2 px gap, as the tile card's does.
        secondary.visibility = if (second != null || loading) VISIBLE else if (fixedInfoApplied) INVISIBLE else GONE
        if (vertical) snapSecondaryLine()
    }

    /**
     * A vertical card's column is centered in the card, so its height places everything in it. GeckoView snaps each
     * line box's edges where they fall, the second line's end at the first's exact height plus its own: the
     * second line is that end, rounded, less where it starts here (22.4 + 14.4 px at 1.5: 55 - 34 = 21, not 22).
     */
    private fun snapSecondaryLine() {
        val lp = secondary.layoutParams as LinearLayout.LayoutParams
        val firstCss = when {
            primary.visibility == GONE -> 0f
            fixedInfoApplied -> maxOf(primaryLine, 32f)
            else -> primaryLine
        }
        val startPx = if (primary.visibility == GONE) 0 else (primary.layoutParams.height + lp.topMargin)
        val startCss = firstCss + if (primary.visibility == GONE) 0f else lp.topMargin / ctx.dp
        val height = if (secondary.visibility == INVISIBLE) 0 else ((startCss + secondaryLine) * ctx.dp).roundToInt() - startPx
        if (lp.height != height) {
            lp.height = height
            secondary.layoutParams = lp
        }
    }
}

// ---------------------------------------------------------------------------------------------
// toggle-group
// ---------------------------------------------------------------------------------------------
