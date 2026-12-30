/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.compat.ButtonCardCompat
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.BubbleSlider
import dev.glassworks.engine.vitro.model.BubbleSubButtons
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.SmallPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import kotlin.math.min
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout

/**
 * Bubble Card 3.4.3 (Clooos/Bubble-Card, MIT), the configs Vitro draws as Bubble does (`compat/native-options.json`):
 * the standalone `sub-buttons`, `separator` and the `button` card types `switch`, `state` and `name` with their plain sub-buttons
 * ([BubbleSubButtonLayer]), and of a card's own `styles` what [BubbleLook] reads.
 * Every size, color and rule here is Bubble's own, from its source at v3.4.3: `components/base-card` (structure,
 * `styles.css`, `changes.js`), `cards/button` and `cards/separator`, `tools/icon.js` (`getIconColor`), `tools/utils.js`
 * (`isStateOn`, `getStateSurfaceColor`, `setLayout`, `formatDateTime`), `tools/state-content.js` and
 * `components/base-card/state-line.js` (the state line), `tools/style.js` (`createBubbleDefaultColor`) and
 * `tools/text-scrolling.js` (the marquee). Bubble's modules (global restyles) are ruled out before a card gets here
 * ([dev.glassworks.engine.vitro.data.BubbleModules]).
 */
class BubbleCardView internal constructor(
    ctx: VitroCardContext,
    private val config: CardConfig,
    private val look: BubbleLook,
    private val showWebCard: (() -> Unit)? = null,
) : CardSurface(ctx), ExactHeight {
    constructor(ctx: VitroCardContext, config: CardConfig) : this(ctx, config, BubbleLook.of(ctx, config))

    /** The card's one block (a separator's row, a button's `.bubble-container`) and its CSS height ([addBlock]). */
    private var block: View? = null
    private var blockCss = Float.NaN

    /**
     * The card's exact height (#3308): its block's CSS height (50 px, a separator's 40, a large card's rows: 1.3 rows
     * are 56 * 1.3 + 8 * 0.3 = 75.2 px) and the whole px around it. A card reporting none left every card under it in a
     * section at a whole px, its fraction lost (#3298's device run, batch b706b). NaN while the block isn't the height
     * it was given. Stretched to a grid's row, it reports its own height, which the grid stretches it from.
     */
    override val exactHeightPx: Float
        get() {
            val b = block ?: return Float.NaN
            if (b.measuredHeight != (blockCss * ctx.dp).roundToInt()) return Float.NaN
            // The paddings and margins from the card down to its block: the card's own height round the block.
            var insets = 0
            var v: View = b
            while (v !== this) {
                val parent = v.parent as? ViewGroup ?: return Float.NaN
                val m = v.layoutParams as? ViewGroup.MarginLayoutParams
                insets += parent.paddingTop + parent.paddingBottom + (m?.topMargin ?: 0) + (m?.bottomMargin ?: 0)
                v = parent
            }
            return insets + blockCss * ctx.dp
        }

    private val frame = BubbleFrame.of(config, ctx.theme, ctx.cardVars)

    /** Draws the theme's shadow round [block]. A pop-up's header leaves it to the sheet, past the header's own edges. */
    internal var castShadow: ((Canvas) -> Unit)? = null
        private set

    override fun dispatchDraw(canvas: Canvas) {
        if (!inPopUp) castShadow?.invoke(canvas)
        super.dispatchDraw(canvas)
    }

    /** Adds [v], the card's block, [css] px tall, its corners [corner] px. */
    private fun addBlock(v: View, css: Float, corner: Float, clearsShadow: Boolean = false) {
        castShadow = if (clearsShadow) null else frame.shadowOf(v, corner, ctx.dp)?.also { contentSpills = true }
        block = v
        blockCss = css
        addView(v, LayoutParams(MATCH_PARENT, (css * ctx.dp).roundToInt()))
    }
    override val contentInsideBorder: Boolean get() = false
    private val raw = config.raw
    private val isMedia = raw.opt("card_type") == "media-player"
    private val inPopUp = raw.opt("card_type") == "pop-up"
    private val palette = BubbleColors(ctx, look.vars, bubbleType(config), popUpHeader = inPopUp)

    private val subs = BubbleSubButtons.of(raw)
    /** `setLayout` counts even an empty bottom group. On standalone cards only bottom items produce a model. */
    private val pinned = if (raw.opt("card_type") == "sub-buttons") subs != null else subs?.bottom?.isNotEmpty() == true

    /** `setLayout`: `card_layout`, else `large` in every view but a masonry one (and outside a view, `normal`). With sub-buttons along the bottom a `normal` one is `large` too. */
    private val subGrid: BubbleSubButtons.Grid? = raw.text("card_layout").let { l -> BubbleSubButtons.Grid.entries.firstOrNull { it.layout == l } }
    private val large: Boolean = subGrid != null || bubbleIsLarge(ctx, raw, pinned)

    /**
     * `--row-height` and `--row-gap` in a sections view: what's in force for the card ([VitroCardContext.cardVars]: the
     * view header's, the view's own `--ha-view-sections-row-height` and `-row-gap`, hui-sections-view.ts:548-549), else
     * the grid section's, from the theme's `--ha-section-grid-row-height` and `-row-gap` (hui-grid-section.ts:227-229,
     * frontend 20261125.5: 56 and 8 px by default). Elsewhere each of Bubble Card's stylesheets keeps its own fallback
     * (#3325).
     */
    private val rowHeightVar: Float? = bubbleRowHeight(ctx)
    private val rowGap: Float = bubbleRowGap(ctx)

    /**
     * `applyRowSize`: `grid_options.rows`, which takes the place of the card's own `rows` (`setConfig`), as `--row-size` (a number; `auto` leaves it). The compat
     * rule admits only sizes that leave the card its content ([BUBBLE_MIN_ROWS]); anything else (`NaN`, 0, a negative
     * or tiny size) keeps the default rather than lay out a card with no height.
     */
    private fun rowSize(default: Float): Float {
        val v = raw.optJSONObject("grid_options")?.takeIf { it.has("rows") }?.opt("rows") ?: raw.opt("rows")
        val n = (v as? Number)?.toFloat() ?: (v as? String)?.toFloatOrNull() ?: return default
        return if (n.isFinite() && n >= BUBBLE_MIN_ROWS) minOf(n, BUBBLE_MAX_ROWS) else default
    }

    private val buttonType: String = if (isMedia) "media-player" else raw.text("button_type") ?: if (config.entity != null) "switch" else "name"
    /** Bubble writes it as HTML: one with a tag is a web card's (`bubbleName`), the characters its references stand for show. */
    private val templates = BubbleTemplates()
    private var answers: Map<String, String> = emptyMap()
    private val ownName get() = raw.text("name")?.let { answers[it] ?: ButtonCardCompat.decodeName(it) }
    private val ownIcon get() = raw.text("icon")?.let { answers[it] ?: it }?.ifEmpty { null }
    private val showName = raw.optBoolean("show_name", true)
    private val showIcon = raw.optBoolean("show_icon", true)

    /** The icon's tap target and the background's (`bubble-action`), null when that part has no action. */
    internal var iconTarget: View? = null
        private set
    internal var buttonTarget: View? = null
        private set

    /** The entity picture shown now (loaded), the one being fetched, and the last one that failed and when. */
    private var pictureShown: String? = null
    private var pictureLoading: String? = null
    /** The picture the card wants, one that failed too: it may still come, once Home Assistant is back. */
    private var pictureWanted: String? = null
    private var pictureFailed: String? = null
    private var pictureFailedAt = 0L

    /** What TalkBack calls a slider button's slider. */
    private var cardLabel: (() -> CharSequence?)? = null

    /** The button's icon and picture views (null for a separator). */
    private var iconView: View? = null
    private var picture: ImageView? = null
    private val smallPicture = SmallPicture(ctx, this) { (picture?.width ?: 0) to (picture?.height ?: 0) }

    internal var subLayer: BubbleSubButtonLayer? = null
        private set

    /** A media player's own parts. */
    internal var media: BubbleMediaPlayer? = null
        private set

    /**
     * [row], the card's own parts, with its sub-buttons over it: the row leaves the end free for the ones there, and
     * [ownEnd] CSS px more (with any, [subEnd]). Those start [subTop] CSS px down, else they're centered, and [least] px from the
     * start at the nearest.
     */
    private fun withSubButtons(row: View, rowParams: FrameLayout.LayoutParams, subs: BubbleSubButtons, subTop: Float?, ownEnd: Float, subEnd: Float, least: Float, after: () -> Float = { 0f }): FrameLayout {
        val layer = BubbleSubButtonLayer(ctx, raw, subs, palette, look, subTop, least, spills = raw.opt("card_type") == "separator", wire, BubbleSubButtonLayer.Grid(subGrid, if (large) rowSize(if (raw.opt("card_type") == "separator") BUBBLE_SEPARATOR_ROWS else 1f) else 1f, rowHeightVar ?: 56f, rowGap), templates).also { subLayer = it; it.after = after; it.row = row }
        // On a card narrower than they are, that room reaches past its own icon, which stays (`flex-shrink` has nothing to take there).
        (row as ViewGroup).clipToPadding = false
        return object : FrameLayout(ctx.context) {
            override fun onMeasure(w: Int, h: Int) {
                val end = layer.endWidth()
                row.setPaddingRelative(row.paddingStart, row.paddingTop, ((after() + if (end > 0f) end + subEnd else ownEnd) * ctx.dp).roundToInt(), row.paddingBottom)
                super.onMeasure(w, h)
            }
        }.apply {
            addView(row, rowParams)
            addView(layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
    }

    private val wire = object : BubbleSubButtonView.Wire {
        override fun act(view: View, tap: ActionConfig, hold: ActionConfig, double: ActionConfig?, entity: String?, radius: Float, label: () -> CharSequence?) =
            wireActions(view, tap, hold, double, entity, oval = false, radius, label)
        override fun menu(view: View, hold: ActionConfig, double: ActionConfig?, entity: String?, radius: Float, label: () -> CharSequence?, open: () -> Unit) =
            wireActions(view, hold, double, entity, oval = false, radius, label, open).also { ActionGestures.style(view, ActionGestures.Style.BUBBLE_MENU) }
        override fun action(raw: JSONObject?, default: String, entity: String?) = bubbleAction(raw, default, entity)
        override fun loadPicture(url: String, view: View, done: (android.graphics.Bitmap?) -> Unit) = ctx.loadImage(url, view, done = done)
    }

    /** Renders the sub-buttons now and as anything they show changes. */
    private fun followSubButtons(cardColor: () -> Int?) {
        val layer = subLayer ?: return
        var built = false // each observer runs once as it's added: they render together below
        (layer.entities + listOfNotNull(config.entity)).forEach { id -> observe(id) { if (built) layer.changed(id, cardColor()) } }
        layer.render(cardColor())
        built = true
    }

    // Declared after every property it reads: Kotlin runs initializers in order.
    init {
        // `ha-card { background: none }`: Bubble draws its own container.
        dropSurface()
        when (raw.opt("card_type")) {
            "separator" -> buildSeparator()
            "sub-buttons" -> buildStandalone()
            else -> buildButton()
        }
        if (templates.active) renewing { templates.start(ctx) }
    }

    private fun dpx(v: Float): Int = (v * ctx.dp).roundToInt()

    // ---- separator (cards/separator/styles.css)

    private fun buildSeparator() {
        // `.bubble-container { height: 40px }`; `.large`: `calc(var(--row-height,44px) * var(--row-size,0.8) +
        // var(--row-gap,8px) * (var(--row-size,0.8) - 1))`.
        val height = if (large) {
            val size = rowSize(BUBBLE_SEPARATOR_ROWS)
            (rowHeightVar ?: 44f) * size + rowGap * (size - 1f)
        } else {
            40f
        }
        // With a `sub_button` at all, an empty list too, Bubble adds `.bubble-sub-button-container` after the line, whose
        // own margin (8 px, 14 in two rows) is there even when nothing shows in it (sub-button/create.js).
        val end = when {
            raw.opt("sub_button").let { it !is org.json.JSONArray && it !is JSONObject } -> 14f
            subGrid == BubbleSubButtons.Grid.TWO_ROWS -> 28f
            else -> 22f
        }
        val row = MirrorLinearLayout(ctx.context).apply {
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
        val name = raw.text("name").orEmpty()
        val set = look.text(BubbleStyles.NAME, 16f, 600, 1f, inherited)
        val title = if (name.isEmpty()) null else (bubbleText(ctx, set) as GeckoCutText).apply {
            pageParagraph = true
            maxLines = 1
            // A flex container clips the text. A pinned title is a block and cuts with an ellipsis.
            clip = !pinned
            if (pinned) ellipsize = android.text.TextUtils.TruncateAt.END
            row.addView(this, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dpx(30f) })
        }
        fun renderTitle(): Float {
            val iconName = ownIcon.orEmpty().trim()
            val label = answers[name] ?: name
            val empty = iconName.isEmpty()
            icon.setIcon(iconName.ifEmpty { "mdi:blank" }, iconColor)
            icon.layoutParams = (icon.layoutParams as LinearLayout.LayoutParams).apply {
                width = if (empty) 0 else dpx(iconSize)
                this.height = width
                marginEnd = dpx(if (empty) 8f else 22f)
                if (pinned) topMargin = dpx((36f - iconSize) / 2f)
            }
            if (title != null) {
                title.text = set.show(label, ::pageLocale)
                if (set.size > 0f) geckoLineBox(ctx, title, set.size, if (pinned) 36f / set.size else 1.6f)
            }
            title?.visibility = if (label.isEmpty()) GONE else VISIBLE
            return (if (empty) 16f else 30f + iconSize) + (if (label.isEmpty()) 0f else 30f) +
                if (subGrid == BubbleSubButtons.Grid.TWO_ROWS) 20f else 14f
        }
        answers = templates.bind(raw, config.entity, null) {
            val inset = renderTitle()
            subLayer?.let { layer ->
                if (layer.least != inset) {
                    layer.least = inset
                    layer.requestLayout()
                }
            }
            row.requestLayout()
        }
        val inset = renderTitle()
        // `.bubble-line`: 6 px, 6 px corners, 60% opaque, to 14 px before the end.
        val line = View(ctx.context).apply {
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
            row, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT), subs,
            subTop = if (pinned) 0f else null, ownEnd = end, subEnd = end,
            least = inset,
        )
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
        if (subs != null) followSubButtons { null }
    }

    // ---- button (components/base-card, cards/button)

    /** The base card's 50 px, or a large card's rows with gaps between them. */
    private fun containerHeight(): Float {
        if (!large) return 50f
        val size = rowSize(1f)
        return (rowHeightVar ?: 56f) * size + rowGap * (size - 1f)
    }

    /** cards/sub-buttons/create.js builds no host controls, actions or feedback. Only the bottom layer remains. */
    private fun buildStandalone() {
        val clear = hidesBubbleFrame(raw)
        val box = FrameLayout(ctx.context).apply { clipChildren = !clear }
        if (subs != null && subs.bottom.isNotEmpty()) {
            val grid = BubbleSubButtonLayer.Grid(null, rowSize(1f), rowHeightVar ?: 56f, rowGap)
            val layer = BubbleSubButtonLayer(ctx, raw, subs, palette, look, top = null, least = 0f, spills = clear, wire, grid, templates)
            subLayer = layer
            box.addView(layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        if (clear) {
            // .no-background also removes the border, shadow and clipping.
            addBlock(box, containerHeight(), 0f, clearsShadow = true)
        } else {
            val selectors = BubbleStyles.PLAIN_CONTAINER
            val corner = (look.number(selectors, "border-radius", inline = large) ?: palette.buttonRadius(rowHeightVar ?: 56f)) * ctx.dp
            val framed = bubbleBox(box, corner, look.background(selectors) ?: palette.mainBackground(), look.border(selectors, frame.border), ctx.dp)
            addBlock(framed, containerHeight(), corner, clearsShadow = look.clearsShadow(selectors))
        }
        followSubButtons { null }
    }

    private fun buildButton() {
        val eid = config.entity
        val height = containerHeight()
        val radius = palette.buttonRadius(rowHeightVar ?: 56f) * ctx.dp
        // `.bubble-container` hits every card; `.bubble-button-card-container` hits buttons and pop-up headers alone.
        val containerSelectors = if (isMedia) BubbleStyles.PLAIN_CONTAINER else BubbleStyles.BUTTON_CONTAINERS
        val corner = look.number(containerSelectors, "border-radius", inline = large && !inPopUp)?.times(ctx.dp) ?: radius
        val border = look.border(containerSelectors, frame.border)
        val slider = if (buttonType == "slider" && eid != null) BubbleSlider(raw, eid, ctx.haConfig().optJSONObject("unit_system")?.optString("temperature") == "°C") else null
        val sliderFrame = slider?.let {
            // The .bubble-range-slider clips to its own radius (cards/button/styles.css:1), and
            // .bubble-container clips again at the padding box. The two boxes share bounds.
            val trackCorner = maxOf(radius, corner - (border?.widthPx(ctx.dp) ?: 0))
            BubbleSliderFrame(ctx, raw, it, palette, trackCorner, eid.orEmpty(), label = { cardLabel?.invoke() }, look = look)
        }
        val container = sliderFrame ?: FrameLayout(ctx.context)
        val player = if (isMedia && eid != null) BubbleMediaPlayer(ctx, raw, eid, palette, large, pinned, showIcon, rowHeightVar ?: 56f, look) else null
        media = player
        val framed = bubbleBox(container, corner, look.background(containerSelectors) ?: palette.mainBackground(), border, ctx.dp)
        // `.bubble-background`: the switch's on color, at the opacity `changeButton` gives it.
        val backgroundLayer = View(ctx.context)
        val layerBorder = if (isMedia) null else look.border(BubbleStyles.BACKGROUND)
        val conditional = raw.text("styles")?.takeIf { !inPopUp && !isMedia && "{%" in it }
        var colors = look
        // tools/init.js sets background: none and a 16 px radius inline on ha-card.
        val surfaceColor = look.background(BubbleStyles.CARD, inline = true)
        val surface = if (conditional != null || surfaceColor != null) {
            BubbleCorners(16f * ctx.dp).fill(surfaceColor ?: 0).also { background = it }
        } else null
        val layerCorners = BubbleCorners(if (isMedia) radius else look.number(BubbleStyles.BACKGROUND, "border-radius")?.times(ctx.dp) ?: radius)
        val layerFill = layerCorners.fill(0)
        if (buttonType != "name" || look.background(BubbleStyles.BACKGROUND) != null || layerBorder != null || conditional != null) {
            backgroundLayer.background = layerBorder?.over(layerFill, ctx.dp, layerCorners) ?: layerFill
        }
        // .bubble-background is a 100% content box, aligned to the start and centered vertically.
        container.addView(backgroundLayer, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
            val edge = layerBorder?.widthPx(ctx.dp) ?: 0
            marginEnd = -2 * edge
            topMargin = -edge
            bottomMargin = -edge
        })
        player?.background?.let { container.addView(it, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }

        val row = BubbleRow(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // `.bubble-icon-container`: 38 px (42 px large, 8 px from the start), 6 px around, round, on the icon
        // background color. The row places it and its glyph as GeckoView snaps them ([BubbleRow]).
        val iconSize = if (large) 42f else 38f
        val givenRadius = look.radius(BubbleStyles.CIRCLE)
        val iconRadius = if (givenRadius == null) palette.iconRadius() else givenRadius.takeIf { it != BubbleLook.ROUND }
        val iconContainer = FrameLayout(ctx.context).apply {
            background = GradientDrawable().apply {
                if (iconRadius == null) shape = GradientDrawable.OVAL else cornerRadius = iconRadius * ctx.dp
                setColor(look.background(BubbleStyles.CIRCLE) ?: palette.iconBackground())
            }
            alpha = look.number(BubbleStyles.CIRCLE, "opacity") ?: 1f
            clipToOutline = true
        }
        val icon = MdiIconView(ctx.context)
        val inheritedSize = look.number(BubbleStyles.CIRCLE, "--mdc-icon-size", inline = large)
        val glyph = dpx(look.number(BubbleStyles.ICON, "--mdc-icon-size") ?: inheritedSize ?: 24f)
        iconContainer.addView(icon, FrameLayout.LayoutParams(glyph, glyph, Gravity.CENTER))
        val picture = ImageView(ctx.context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = GONE
        }
        iconContainer.addView(picture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        player?.iconCover?.let { iconContainer.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        this.picture = picture
        iconView = icon
        row.iconBox = iconContainer
        row.glyph = icon
        if (showIcon) {
            row.addView(iconContainer, LinearLayout.LayoutParams(dpx(iconSize), dpx(iconSize)).apply {
                setMargins(dpx(if (large) 8f else 6f), dpx(6f), dpx(6f), dpx(6f))
            })
        }
        // `.bubble-name-container`: a column centered in the rest, 4 px after the icon (16 px without one) and 16 px
        // before the end. The name is 13 px / 600 (14 px in a pop-up's header) and the state 12 px at 70%, each on an 18 px line.
        val nameColumn = BubbleLines(ctx.context)
        val scrolling = raw.optBoolean("scrolling_effect", true)
        val textColor = look.paint(containerSelectors, "color", ctx.theme.primaryTextColor) ?: ctx.theme.primaryTextColor
        val name = BubbleTextLine(ctx, look.text(BubbleStyles.NAME, if (inPopUp) 14f else 13f, 600, 1f, textColor), scrolling)
        // `.state-without-name`: full opacity at 14 px.
        val stateLine = BubbleTextLine(ctx, look.text(BubbleStyles.STATE, if (showName) 12f else 14f, 400, if (showName) 0.7f else 1f, textColor), scrolling)
        for (line in listOf(name, stateLine)) {
            nameColumn.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = -line.spill; bottomMargin = -line.spill })
            if (line.spill > 0) nameColumn.clipChildren = false
        }
        if (!showName) name.shown = false
        row.addView(nameColumn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = dpx(if (showIcon) 4f else 16f)
            marginEnd = dpx(16f)
        })
        player?.info?.let { row.addView(it, LinearLayout.LayoutParams(nameColumn.layoutParams as LinearLayout.LayoutParams)) }
        // `.fixed-top`: the icon and the text centered in 54 px, 1 px down, the sub-buttons at the end 10 px down.
        val rowParams = if (pinned) FrameLayout.LayoutParams(MATCH_PARENT, (56f * ctx.dp).roundToInt() - 2 * dpx(1f)).apply { topMargin = dpx(1f) } else FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        // Lines that wrap past the 54 px make it taller, and the icon stays in their middle (`min-height: 54px`).
        if (pinned) { row.minimumHeight = rowParams.height; rowParams.height = WRAP_CONTENT }
        fun put(v: View, lp: FrameLayout.LayoutParams) = if (sliderFrame != null) sliderFrame.setContent(v, lp) else container.addView(v, lp)
        if (player != null) {
            val inner = if (subs != null) withSubButtons(row, rowParams, subs, subTop = if (pinned) 10f else null, ownEnd = 0f, subEnd = 0f, least = bubbleRowLeast(pinned, showIcon, large) - 8f, after = player::taken).also { row.clipToPadding = pinned }
            else object : FrameLayout(ctx.context) {
                override fun onMeasure(w: Int, h: Int) {
                    row.setPaddingRelative(0, 0, (player.taken() * ctx.dp).roundToInt(), 0)
                    super.onMeasure(w, h)
                }
            }.apply { row.clipToPadding = false; addView(row, rowParams) }
            put(player.around(inner, { subLayer?.endWidth() ?: 0f }) { listOf<View>(row) + subLayer?.atEnd.orEmpty() }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            player.cover = BubbleMediaCover(ctx, this, raw.optBoolean("force_icon", false), player.iconCover, player.background, iconSize).apply { pictureOf = ::bubbleImage }
        } else if (subs == null) put(row, rowParams)
        else put(withSubButtons(row, rowParams, subs, subTop = if (pinned) 10f else null, ownEnd = 0f, subEnd = 0f, least = bubbleRowLeast(pinned, showIcon, large) - 8f).also { row.clipToPadding = pinned }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addBlock(framed, height, corner, clearsShadow = look.clearsShadow(containerSelectors))

        // Actions (`createStructure`): the icon runs the card's own tap/hold, the background `button_action`, each
        // with the button type's defaults.
        val iconDefaults = when (buttonType) {
            "state" -> Triple("more-info", "none", "none")
            "name" -> Triple("none", "none", "none")
            else -> Triple("more-info", "none", "none")
        }
        val buttonDefaults = when (buttonType) {
            "switch" -> Triple("toggle", "more-info", "none")
            "state" -> Triple("more-info", "more-info", "none")
            "slider" -> Triple(if (eid?.startsWith("sensor.") == true) "more-info" else "toggle", "none", "none")
            else -> Triple("none", "none", "none")
        }
        val iconTap = bubbleAction(raw.optJSONObject("tap_action"), iconDefaults.first, eid)
        val iconHold = bubbleAction(raw.optJSONObject("hold_action"), iconDefaults.second, eid)
        val iconDouble = bubbleDoubleTap(raw.optJSONObject("double_tap_action"), iconDefaults.third, eid)
        // A slider that a tap moves has no actions of its own under it.
        val buttonAction = if (slider != null && raw.optBoolean("tap_to_slide", false)) NO_ACTIONS else raw.optJSONObject("button_action")
        val buttonEntity = buttonAction?.text("entity") ?: eid
        val buttonTap = bubbleAction(buttonAction?.optJSONObject("tap_action"), buttonDefaults.first, buttonEntity)
        // A hold is the slide's, but on a slider nobody moves.
        val buttonHold = bubbleAction(buttonAction?.optJSONObject("hold_action").takeIf { slider == null || raw.optBoolean("read_only_slider", false) }, buttonDefaults.second, buttonEntity)
        val buttonDouble = bubbleDoubleTap(buttonAction?.optJSONObject("double_tap_action"), buttonDefaults.third, buttonEntity)
        // A target's name: the card's name, else its entity's, else what its tap does (an icon-only `name` button).
        fun label(tap: ActionConfig): () -> CharSequence? = {
            name.line.ifEmpty { null } ?: eid?.let { ctx.store[it]?.friendlyName } ?: eid ?: bubbleActionLabel(tap)
        }
        cardLabel = label(buttonTap)
        if (showIcon && wireActions(iconContainer, iconTap, iconHold, iconDouble, eid, oval = iconRadius == null, radius = (iconRadius ?: 0f) * ctx.dp, label(iconTap))) {
            iconTarget = iconContainer
        }
        if (wireActions(backgroundLayer, buttonTap, buttonHold, buttonDouble, buttonEntity, oval = false, radius = radius, label(buttonTap))) buttonTarget = backgroundLayer

        sliderFrame?.holdsAt = { x, y ->
            // Where a press has a hold of its own; where a tap slides, anything that has a tap of its own.
            val own = listOfNotNull(iconContainer.takeIf { showIcon && (iconHold.action != "none" || raw.optBoolean("tap_to_slide", false)) }) +
                subLayer?.views?.values.orEmpty().filter { it.visibility == VISIBLE && (it.holds || raw.optBoolean("tap_to_slide", false)) }
            own.any { v -> Rect(0, 0, v.width, v.height).also { sliderFrame.offsetDescendantRectToMyCoords(v, it) }.contains(x.toInt(), y.toInt()) }
        }

        val content = BubbleStateLine.content(raw, buttonType, eid)
        val ticking: (EntityState, Long) -> String? = { s, now ->
            if (content != null && BubbleStateLine.ages(s, content)) BubbleStateLine.render(s, content, now, ctx.haConfig(), eid, answers) else null
        }
        val render: (EntityState?) -> Unit = { s ->
            val now = ctx.now()
            // Name (`changeName`): the configured name, else the entity's friendly_name attribute (not HA's
            // computed name); a `name` button shows the configured one alone.
            name.setLine(
                if (buttonType == "name") ownName.orEmpty()
                else ownName ?: (s?.attributes?.get("friendly_name") as? String ?: ""),
            )
            // State line (`changeState`).
            if (content == null || content.isEmpty()) {
                stateLine.shown = false
            } else {
                stateLine.shown = true
                val text = BubbleStateLine.render(s, content, now, ctx.haConfig(), eid, answers)
                stateLine.setLine(text)
                // A line that stands still needs no clock, but for one that ticked until now.
                if (s != null && BubbleStateLine.ages(s, content) || dev.glassworks.engine.vitro.ui.TimestampText.isTicking(stateLine)) stateLine.tickWith(ctx, s, ticking)
            }
            // Icon (`changeIcon`) and colors (`changeButton`).
            val on = s != null && palette.isStateOn(s)
            // A pop-up's header without a `button_type` keeps its icon in the text color, on or off (`noColor`).
            val noColor = buttonType == "name" || (inPopUp && raw.text("button_type") == null)
            val iconColor = colors.paint(BubbleStyles.ICON, "color", unset = textColor, inline = true) ?: if (on && !noColor) palette.iconColor(s!!, raw) else textColor
            // Bubble's `getIcon` has no icon for an entity that doesn't exist (no state to take one from): the
            // icon's circle stays empty, unless the card sets one. So it does without any entity.
            val configIcon = ownIcon
            val missing = eid == null || s == null && ctx.store.isMissing(eid)
            val blank = missing && configIcon == null
            if (!blank) icon.setIcon(MdiIcons.resolveIconName(configIcon, s), iconColor)
            if (player == null) showPicture(s?.let { bubbleImage(it) })
            player?.render(s, nameColumn)
            if (blank) icon.visibility = View.INVISIBLE
            // `.is-off .bubble-main-icon { opacity: .6 }`: two classes, so a standalone button needs `!important` while a
            // pop-up header's confined selector has two classes too and wins after it.
            val classed = s != null && s.unit?.contains('°') != true
            icon.alpha = look.number(BubbleStyles.ICON, "opacity", inline = classed && !inPopUp) ?: if (classed && !on) 0.6f else 1f
            sliderFrame?.render(s)
            if (backgroundLayer.background != null) {
                val (color, opacity) = palette.buttonBackground(buttonType, s, raw)
                val layerColor = if (isMedia) null else colors.background(BubbleStyles.BACKGROUND)
                layerFill.setColor(layerColor ?: if (buttonType == "name") 0 else color)
                // Bubble leaves a `name` button's as its stylesheet has it (`handleButton`): opaque, and the card's opacity counts.
                backgroundLayer.alpha = look.number(BubbleStyles.BACKGROUND, "opacity", inline = buttonType != "name") ?: if (buttonType == "name") 1f else opacity
            }
            if (buttonType != "name") {
                // `.is-unavailable { opacity: .5 }` on the card.
                this@BubbleCardView.alpha = if (s?.state == "unavailable") 0.5f else 1f
            }
        }
        // tools/style-processor.js asks HA for the whole sheet when no JavaScript splits it.
        // Repaint the existing controls so an answer cannot interrupt a slider drag or dismiss a menu.
        if (conditional != null) templates.watch(conditional, eid) { css ->
            // Checking the branches at build time cannot validate a particular rendered sheet
            // or a var() that resolves to a gradient in the current theme.
            if ("{%" in css || NativeOptions.defReasons("bubbleButtonColors", css).isNotEmpty()) {
                showWebCard?.invoke()
                return@watch
            }
            val next = BubbleLook.of(BubbleStyles.parse(css), ctx.theme, ctx.cardVars, BubbleUses(raw, eid))
            if (next.unreadable) {
                showWebCard?.invoke()
                return@watch
            }
            colors = next
            surface?.setColor(colors.background(BubbleStyles.CARD, inline = true) ?: 0)
            name.setTextColor(colors.paint(BubbleStyles.NAME, "color", textColor) ?: textColor)
            val stateColor = colors.paint(BubbleStyles.STATE, "color", textColor) ?: textColor
            stateLine.setTextColor(withAlpha(stateColor, if (showName) 0.7f else 1f))
            render(eid?.let { ctx.store[it] })
        }
        answers = templates.bind(raw, eid, content) { render(eid?.let { ctx.store[it] }) }
        if (eid != null) observe(eid) { s -> render(s) } else render(null)
        // `--bubble-button-background-color`, which a button card's sub-buttons step away from: a transparent black while it's off.
        followSubButtons {
            val s = eid?.let { ctx.store[it] }
            if (raw.optString("card_type", "button") != "button" || buttonType == "name") null
            else if (buttonType == "slider") palette.behindOnSlider(s, raw)
            else palette.behindSubButtons(buttonType, s, raw)
        }
    }

    /** Gives [view] Bubble's tap and hold actions (`addActions`), when either does something; false when neither does. */
    /**
     * `changeIcon` with an entity picture: the picture once it has loaded, the icon until then. A picture that fails
     * keeps the icon and is asked for again on a later update, at most every [PICTURE_RETRY_MS].
     */
    private fun showPicture(url: String?) {
        pictureWanted = url
        if (url == null || url != pictureShown) {
            if (url != pictureShown) {
                pictureShown = null
                picture?.setImageDrawable(null)
            }
            picture?.visibility = GONE
            iconView?.visibility = VISIBLE
        }
        if (url == null) {
            pictureLoading = null
            return smallPicture.clear()
        }
        if (url == pictureShown) {
            picture?.visibility = VISIBLE
            iconView?.visibility = GONE
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (url == pictureLoading) return
        if (url == pictureFailed && now - pictureFailedAt < PICTURE_RETRY_MS) {
            pictureLoading = null
            return smallPicture.clearUnless(url)
        }
        pictureLoading = url
        val target = picture ?: return
        // Loaded when the card shows (the picture itself stays hidden until it has loaded).
        smallPicture.load(url) { bmp ->
            if (pictureWanted != url) return@load
            pictureLoading = null
            if (bmp == null) {
                pictureFailed = url
                pictureFailedAt = android.os.SystemClock.uptimeMillis()
                return@load
            }
            pictureShown = url
            target.setImageBitmap(bmp)
            target.visibility = VISIBLE
            iconView?.visibility = GONE
        }
    }

    private fun wireActions(view: View, tap: ActionConfig, hold: ActionConfig, double: ActionConfig?, eid: String?, oval: Boolean, radius: Float, label: () -> CharSequence?): Boolean {
        // `has_action`: any of the three.
        val acts = tap.action != "none" || hold.action != "none" || double != null
        if (!acts) return false
        wireActions(view, hold, double, eid, oval, radius, label) { if (tap.action != "none") ctx.performAction(tap, eid) }
        return true
    }

    /** The same with [onTap] for a tap. */
    private fun wireActions(view: View, hold: ActionConfig, double: ActionConfig?, eid: String?, oval: Boolean, radius: Float, label: () -> CharSequence?, onTap: () -> Unit) {
        view.isClickable = true
        view.setGuardedClickListener { onTap() }
        if (hold.action != "none") view.bindHoldAction(ctx, hold, eid)
        view.bindDoubleTapAction(ctx, double, eid)
        // Timed by Bubble's own handler (tap-actions.js), not HA's: its double-tap window and its slops.
        ActionGestures.style(view, ActionGestures.Style.BUBBLE)
        applyHaRipple(view, if (oval) 999f else radius, ctx.theme.dark)
        VitroAccess.role(view, A11yRole.BUTTON, name = label)
    }

    /** A Bubble double tap ([bubbleAction]), or null with none: Bubble checks `action !== "none"`. */
    private fun bubbleDoubleTap(raw: JSONObject?, default: String, eid: String?): ActionConfig? =
        bubbleAction(raw, default, eid).takeIf { it.action != "none" }

    /** Bubble's `sendActionEvent` replaces a service's literal `target.entity_id: entity` with this control's ID. */
    private fun bubbleAction(raw: JSONObject?, default: String, eid: String?): ActionConfig {
        val action = ActionConfig.parse(raw, default)
        val target = action.target
        if (eid == null || action.service == null || target?.opt("entity_id") != "entity") return action
        return action.copy(target = JSONObject(target.toString()).put("entity_id", eid))
    }

    /** `getImage`: the entity's picture, unless the card names an icon or sets `force_icon`. */
    private fun bubbleImage(s: EntityState): String? {
        if (raw.optBoolean("force_icon", false) || ownIcon != null) return null
        return (s.attributes["entity_picture_local"] as? String)?.takeIf { it.isNotEmpty() } ?: s.entityPicture
    }

    private fun bubbleText(ctx: VitroCardContext, look: BubbleLook.TextLook): TextView =
        GeckoCutText(ctx.context).apply {
            val scaled = ctx.scaledSp(look.size)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, scaled)
            setTextColor(look.color)
            cssTypeface = VitroFonts.typeface(ctx.context, look.weight, scaled)
            if (look.spacingEm != 0f) setCssLetterSpacing(look.spacingEm)
            alpha = look.opacity
            includeFontPadding = false
        }
}

/** What a target's tap does, in HA's words (its action editor's), for a target with no other name. */
internal fun bubbleActionLabel(tap: ActionConfig): String? = when (tap.action) {
    "more-info" -> HaText.ui("ui.panel.lovelace.editor.action-editor.actions.more-info")
    "toggle" -> HaText.ui("ui.panel.lovelace.editor.action-editor.actions.toggle")
    "navigate" -> HaText.ui("ui.panel.lovelace.editor.action-editor.actions.navigate")
    "url" -> HaText.ui("ui.panel.lovelace.editor.action-editor.actions.url")
    "perform-action", "call-service" -> HaText.ui("ui.panel.lovelace.editor.action-editor.actions.perform-action")
    else -> null
}?.ifEmpty { null }

/** `setLayout`, but for the two grids of sub-buttons: `card_layout`, else `large` outside a masonry view. [pinned]: sub-buttons along the bottom, which leave no `normal` one. */
internal fun bubbleIsLarge(ctx: VitroCardContext, raw: JSONObject, pinned: Boolean): Boolean = when (raw.text("card_layout")) {
    "large" -> true
    "normal" -> pinned
    else -> pinned || ctx.viewType != null && ctx.viewType != "masonry"
}

private fun rowVar(ctx: VitroCardContext, name: String, grid: String, default: Float): Float =
    ThemeResolver.parseDimensionDp(ctx.cardVars[name] ?: ctx.theme.vars[grid], default)

/** `--row-height`, which only a sections view sets. */
internal fun bubbleRowHeight(ctx: VitroCardContext): Float? = if (ctx.viewType == "sections") rowVar(ctx, "row-height", "ha-section-grid-row-height", 56f) else null

/** `--row-gap`, which only a sections view sets. */
internal fun bubbleRowGap(ctx: VitroCardContext): Float = if (ctx.viewType == "sections") rowVar(ctx, "row-gap", "ha-section-grid-row-gap", 8f) else 8f

/** The smallest `rows` a large Bubble card keeps its content in: 43 px of a button, for its 42 px icon and its two lines. */
internal const val BUBBLE_MIN_ROWS = 0.8f

/** The most rows the compat rule admits (`bubbleRows`). A card with more, drawn here only without Bubble's script, stops there. */
internal const val BUBBLE_MAX_ROWS = 24f

/** A large separator's `rows`, unless it says. */
internal const val BUBBLE_SEPARATOR_ROWS = 0.8f

/** How long a Bubble picture that failed to load waits before an update asks for it again. */
internal const val PICTURE_RETRY_MS = 30_000L

/** The card type in the names of a theme's variables: a pop-up's header is a button. */
internal fun bubbleType(card: CardConfig): String = card.raw.text("card_type")?.takeIf { it == "separator" || it == "media-player" || it == "sub-buttons" } ?: "button"

/** cards/sub-buttons/styles.css clears the container's background, border, corners and shadow together. */
internal fun hidesBubbleFrame(raw: JSONObject): Boolean = raw.opt("card_type") == "sub-buttons" && raw.optBoolean("hide_main_background", false)

internal object BubbleCardSpec : CardSpec(
    type = "custom:bubble-card",
    // `getGridOptions`: as many rows as the card's own `rows` say; a separator's 0.8, and with its own its height's.
    gridDefaults = {
        val rows = (raw.opt("rows") as? Number)?.toDouble()?.takeIf { it > 0 }
        val asked = if (raw.opt("card_type") == "separator") if (rows == null) 0.8 else null else rows
        HaGridSize(12, asked?.toInt()?.coerceAtLeast(1), asked)
    },
    // A theme can hold a gradient where the card's `styles` name a color, or a border Vitro doesn't draw: a web card then.
    build = {
        val look = BubbleLook.of(ctx, card)
        when {
            look.unreadable || BubbleFrame.of(card, ctx.theme, ctx.cardVars).unreadable -> island()
            card.raw.text("styles")?.contains("{%") == true -> {
                // Keep the slot the parent measured. The web card owns future updates until a rebuild
                // (including a theme change) tries the native card again.
                val slot = FrameLayout(ctx.context)
                slot.addView(BubbleCardView(ctx, card, look) {
                    val native = slot.getChildAt(0) as? BubbleCardView ?: return@BubbleCardView
                    slot.removeView(native)
                    releaseBuildListeners(native)
                    slot.addView(island())
                }, MATCH_PARENT, MATCH_PARENT)
                slot
            }
            else -> BubbleCardView(ctx, card, look)
        }
    },
    optionCheck = { listOfNotNull(BubbleSubButtons.menuReason(raw), BubbleSubButtons.shortReason(raw)).forEach { reasons += it } },
    // Bubble Card 3.4.3 (its messages are translated; these are its English ones).
    configError = {
        when {
            !truthy("card_type") -> "Card type is required"
            raw.opt("card_type") in BUBBLE_ENTITY_TYPES && !truthy("entity") && raw.opt("button_type") != "name" -> "Entity is required"
            else -> null
        }
    },
)

/** `buttonActions: false`: nothing happens on a tap. */
private val NO_ACTIONS = JSONObject("""{"tap_action": {"action": "none"}}""")
