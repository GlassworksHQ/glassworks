/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.SmallPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing

/**
 * Mushroom 5.3.0's `computeAppearance` (`utils/appearance.ts`): `layout ?? (vertical ? "vertical" : "default")`,
 * `fill_container ?? false`, and the two infos and the icon type `||` their defaults (`hide_name`, `hide_state`,
 * `hide_icon`, `use_entity_picture` / `use_media_artwork`). A JSON null is nullish, as in JavaScript.
 */
internal data class MushroomAppearance(
    val layout: String,
    val fillContainer: Boolean,
    val primaryInfo: String,
    val secondaryInfo: String,
    val iconType: String,
) {
    /** `mushroom-card`'s `no-info`: neither info line. */
    val noInfo: Boolean get() = primaryInfo == "none" && secondaryInfo == "none"

    /** `mushroom-card`'s `no-content`: no info and no icon, so the state item isn't drawn at all. */
    val noContent: Boolean get() = noInfo && iconType == "none"

    /** The infos as Mushroom draws them by default: the name over the state. */
    val defaultInfos: Boolean get() = primaryInfo == "name" && secondaryInfo == "state"

    companion object {
        /** JavaScript truthiness of a config value: null, false, 0 and "" are false. */
        private fun truthy(v: Any?): Boolean = when (v) {
            null, JSONObject.NULL, false -> false
            is String -> v.isNotEmpty()
            is Number -> v.toDouble() != 0.0 && !v.toDouble().isNaN()
            else -> true
        }

        fun of(raw: JSONObject): MushroomAppearance {
            fun nullish(k: String) = !raw.has(k) || raw.isNull(k)
            fun text(k: String): String? = raw.opt(k)?.takeIf { truthy(it) }?.toString()
            return MushroomAppearance(
                layout = if (nullish("layout")) (if (truthy(raw.opt("vertical"))) "vertical" else "default") else raw.opt("layout").toString(),
                fillContainer = !nullish("fill_container") && truthy(raw.opt("fill_container")),
                primaryInfo = text("primary_info") ?: if (truthy(raw.opt("hide_name"))) "none" else "name",
                secondaryInfo = text("secondary_info") ?: if (truthy(raw.opt("hide_state"))) "none" else "state",
                iconType = text("icon_type") ?: when {
                    truthy(raw.opt("hide_icon")) -> "none"
                    truthy(raw.opt("use_entity_picture")) || truthy(raw.opt("use_media_artwork")) -> "entity-picture"
                    else -> "icon"
                },
            )
        }
    }
}

/**
 * The Mushroom card shell every control card shares, at Mushroom's sizes: `--spacing` (10 px) around a 36 px
 * (`--icon-size`) tinted shape, the primary (14 px / 500 on a 20 px line) and secondary (12 px on 16 px, also in
 * the primary text color) lines, and a row of 42 px (`--control-height`) rounded buttons under them. With
 * `layout: horizontal` the buttons sit beside the info instead, at the icon's size and aligned to the end. `name`, `icon`, `hide_name`, `hide_state`, `hide_icon`,
 * `fill_container`, `tap_action`, `hold_action` and `icon_tap_action` read as in Mushroom. Subclasses build their
 * controls in their own `init`, then call [start].
 */
abstract class MushroomShellCardView(ctx: VitroCardContext, protected val config: CardConfig) : CardSurface(ctx) {
    // HA's tile and Mushroom's cards lay their content out from the card's outer edge.
    override val contentInsideBorder: Boolean get() = false
    /** Mushroom 5.3.0 `--mush-*` theme sizes read while the card is built (#3802). */
    internal val sizes = MushroomSizes(ctx)
    protected val eid: String? = config.entity
    /** Mushroom's off color, from the card scope in force while the card is built. */
    protected val mushroomDisabled = mushroomDisabledColor(ctx)
    /** Mushroom's `--rgb-warning`, for the unavailable badge ([renderShell]). */
    private val mushroomWarning = mushroomWarningColor(ctx)
    /** Mushroom's `--rgb-danger`, for the not-found badge ([renderNotFound]). */
    private val mushroomDanger = mushroomDangerColor(ctx)
    protected val shape = FrameLayout(ctx.context)
    /** The card's icon (its `mushroom-shape-icon`), for tests. */
    internal val iconView: View get() = shape
    protected val shapeIcon = MdiIconView(ctx.context)
    private val smallPicture = SmallPicture(ctx, this) { shapePicture.width to shapePicture.height }
    protected val shapePicture = ImageView(ctx.context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = GONE
    }
    // mushroom-state-info's spans (`text-overflow: ellipsis; overflow: hidden; white-space: nowrap`, Mushroom 5.3.0
    // src/shared/state-info.ts:43-61), in every layout: cut where GeckoView cuts them, and where not even the first
    // letter fits before the ellipsis, the first letters cut at the span's box, not a lone "…" ([CutNameText]).
    private val cutInfo = true
    protected val primary = sizes.primary.let { l ->
        mushroomLabel(ctx, l.size, l.color, l.weight, cut = cutInfo).apply {
            gravity = Gravity.CENTER_VERTICAL; setCssLetterSpacing(l.spacingEm)
        }
    }
    protected val secondary = sizes.secondary.let { l ->
        mushroomLabel(ctx, l.size, l.color, l.weight, cut = cutInfo).apply {
            gravity = Gravity.CENTER_VERTICAL; setCssLetterSpacing(l.spacingEm)
        }
    }
    /** mushroom-badge-icon: `--badge-size` (16 px) disc with a white `--badge-icon-size` (12 px) icon on the shape's top right ([setBadge]). */
    protected val badge = FrameLayout(ctx.context).apply { visibility = GONE }
    private val badgeIcon = MdiIconView(ctx.context).also {
        val sz = ctx.px(sizes.badgeIconSizeDp)
        badge.addView(it, FrameLayout.LayoutParams(sz, sz, Gravity.CENTER))
    }
    /** Mushroom's `computeAppearance` of the config: the layout, the two infos and the icon type. */
    internal val appearance = MushroomAppearance.of(config.raw)
    /** `layout: horizontal`: the controls share the info's row. */
    protected val horizontal = appearance.layout == "horizontal"
    /** `layout: vertical` (or `vertical: true`): the state item stacks the icon over centered info. */
    protected val vertical = appearance.layout == "vertical"
    /**
     * `--control-height`: `--mush-control-height` (42 px), or `--icon-size` (36 px) beside the info and in a card
     * with no content (`no-content`, no icon and no info), whose actions alone fill it with `--spacing` all around.
     */
    protected val controlHeight = sizes.effectiveControlHeight(horizontal || appearance.noContent)
    /** `--control-spacing`, the gap between the controls: `--mush-control-spacing` (12 px), or `--spacing` where [controlHeight] is the icon's. */
    protected val controlGap = sizes.effectiveControlSpacing(horizontal || appearance.noContent)
    /** `calc(var(--control-height) * var(--control-button-ratio))`: the non-fill button width, dp. */
    protected val controlButtonWidth = sizes.effectiveButtonWidth(horizontal || appearance.noContent)
    /** `--control-icon-size`, resolved against effective [controlHeight], dp. */
    protected val controlIconDp = sizes.effectiveControlIconSize(horizontal || appearance.noContent)
    /** The control rows, stacked under the header. */
    private val controlRows = CssColumn(ctx.context)
    protected val controls: LinearLayout = controlRows
    private val hideName = appearance.primaryInfo == "none"
    private val hideState = appearance.secondaryInfo == "none"
    private var pictureUrl: String? = null
    /** The state text the card last gave [setSecondary], for an info other than the default ([applyInfos]). */
    private var stateText: String = ""
    /** The state the card last drew ([renderShell]). */
    private var shownState: EntityState? = null
    /** mushroom-card's host, which holds everything the card draws, placed against the card's edge in [measureCard]. */
    private lateinit var container: View

    init {
        // Beside the info (horizontal), the card is one padded row. Under it, as mushroom-card lays it out: the state
        // item (10 px around) takes the height the actions leave, its content centered; the actions are 0 12 12 px
        // around 42 px controls.
        val column = MushroomShellColumn(ctx.context).apply {
            // Beside the controls, or with no content: the content centered in mushroom-card's box ([measureCard]).
            if (horizontal || appearance.noContent) gravity = Gravity.CENTER_VERTICAL
            // Beside the controls (horizontal): the state item's `--spacing` above and below. Its sides are the state
            // item's own padding and the actions' end padding (below), as in Mushroom.
            if (horizontal) cssPadding(ctx, 0, sizes.spacingDp, 0, sizes.spacingDp)
            // Beside the controls (horizontal), the badge's overflow lands in this padding instead.
            clipChildren = false
            clipToPadding = false
        }
        // `--icon-symbol-size` (default 0.667em of `--icon-size`, 24 px at 36 px).
        val symbol = ctx.px(sizes.iconSymbolSizeDp)
        shape.addView(shapeIcon, FrameLayout.LayoutParams(symbol, symbol, Gravity.CENTER))
        shape.addView(shapePicture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        shape.clipToOutline = true
        val texts = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            // `--card-primary-line-height` / `--card-secondary-line-height` (20 / 16 px default; exact height when
            // customized via theme so both larger and smaller line heights match CSS).
            primary.minHeight = ctx.px(sizes.primary.line)
            secondary.minHeight = ctx.px(sizes.secondary.line)
            // `.container.vertical .info { text-align: center }`.
            if (vertical) {
                primary.gravity = Gravity.CENTER
                secondary.gravity = Gravity.CENTER
                (primary as? GeckoCutText)?.centreExactly = true
                (secondary as? GeckoCutText)?.centreExactly = true
            } else if (rtlByHand(primary)) {
                primary.gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
                secondary.gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
            }
            val primaryH = if (sizes.primary.ha) WRAP_CONTENT else Math.round(ctx.scaledSp(sizes.primary.line) * ctx.dp)
            val secondaryH = if (sizes.secondary.ha) WRAP_CONTENT else Math.round(ctx.scaledSp(sizes.secondary.line) * ctx.dp)
            addView(primary, LinearLayout.LayoutParams(MATCH_PARENT, primaryH))
            addView(secondary, LinearLayout.LayoutParams(MATCH_PARENT, secondaryH))
        }
        // mushroom-state-item: the shape and the info. With `layout: horizontal` it and the actions are flex: 1
        // halves of the row, so a long title truncates at the middle as in HA. `layout: vertical` stacks the shape
        // over the info (`.container.vertical { flex-direction: column }`), both centered, `--spacing` apart, as an icon alone is.
        val spacingPx = ctx.px(sizes.spacingDp)
        val iconPx = ctx.px(sizes.iconSizeDp)
        val badgePx = ctx.px(sizes.badgeSizeDp)
        val stateItem = object : MirrorLinearLayout(ctx.context) {
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                // mushroom-state-item's `.container` has `justify-content: center`: when the icon and its gap
                // overflow a narrow horizontal half (e.g. a wide `--mush-icon-size`/`--mush-spacing` at 150 px),
                // CSS centers the overflowing icon+gap instead of pinning the icon to paddingStart.
                if (!vertical && !appearance.noInfo && appearance.iconType != "none" && childCount >= 1) {
                    val inner = (r - l) - paddingLeft - paddingRight
                    val contentW = getChildAt(0).measuredWidth + spacingPx
                    if (contentW > inner) {
                        val shift = Math.floorDiv(inner - contentW + 1, 2)
                        val dx = if (rtlByHand(this)) -shift else shift
                        for (i in 0 until childCount) getChildAt(i).offsetLeftAndRight(dx)
                    }
                }
            }
        }.apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            clipChildren = false
            // Its own end padding (horizontal) mustn't cut the badge either.
            clipToPadding = false
            gravity = if (vertical || appearance.noInfo) Gravity.CENTER else Gravity.CENTER_VERTICAL
            // `icon_type: none`: mushroom-state-item draws no icon box.
            if (appearance.iconType != "none") {
                // The shape, and Mushroom's badge on its top right (`--badge-size`, 3 px past the shape's edge).
                addView(MirrorFrameLayout(ctx.context).apply {
                    clipChildren = false
                    clipToPadding = false
                    addView(shape, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    addView(badge, FrameLayout.LayoutParams(badgePx, badgePx, Gravity.TOP or Gravity.END).apply {
                        topMargin = -ctx.px(3f); rightMargin = -ctx.px(3f)
                    })
                }, LinearLayout.LayoutParams(iconPx, iconPx).apply {
                    // The gap to the info, which a card with no info doesn't have.
                    if (!appearance.noInfo) { if (vertical) bottomMargin = spacingPx else marginEnd = spacingPx }
                })
            }
            // Neither info line: mushroom-state-item draws no info box.
            if (!appearance.noInfo) {
                addView(texts, if (vertical) LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT) else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            // mushroom-state-item's container keeps its `--spacing` on both sides inside its half.
            if (horizontal) setPadding(spacingPx, 0, spacingPx, 0)
        }
        val header = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // mushroom-badge-icon sits 3 px past the shape (`top: -3px; right: -3px`), into this padding: drawn there,
            // as the card's padding holds it in Mushroom, not cut at the state item's edge.
            clipChildren = false
            clipToPadding = false
            // `.container.horizontal.no-info > mushroom-state-item { flex: none }`: the icon alone, the actions take the rest.
            addView(stateItem, if (horizontal && appearance.noInfo) LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            // The state item's own `--spacing` end padding is the gap: a slider starts right after it (mushroom-light-horizontal).
            if (horizontal) addView(controls, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (rtlByHand(controls)) leftMargin = spacingPx else marginEnd = spacingPx })
        }
        if (hideName) primary.visibility = GONE
        if (hideState) secondary.visibility = GONE
        val controlPadPx = ctx.px(controlGap)
        if (horizontal) {
            column.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else if (appearance.noContent) {
            // `.container.no-content`: the state item isn't drawn, and the actions sit `--spacing` in on every side.
            controlRows.cssPadding(ctx, spacingPx, sizes.spacingDp, spacingPx, sizes.spacingDp)
            column.addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            header.setPadding(spacingPx, spacingPx, spacingPx, spacingPx)
            column.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            controlRows.cssPadding(ctx, controlPadPx, 0f, controlPadPx, controlGap)
            column.addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        column.knowHeader(header) { mushroomHeaderPx(ctx, sizes, appearance, primary, secondary, controlRows) }
        container = column

        // Standard Mushroom `--mush-icon-border-radius`: circular by default, rounded square when a px/dp value is set.
        val iconRadius = sizes.iconCorners?.even?.let { it * ctx.dp } ?: mushIconRadiusPx(ctx)
        if (iconRadius != null) {
            shape.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, iconRadius)
            }
        }

        isClickable = true
        val actions = MushroomActions.ofCard(config.type, config.raw)
        setGuardedClickListener { ctx.performAction(actions.tap, eid) }
        bindHoldAction(actions.hold, eid)
        bindDoubleTapAction(actions.doubleTap, eid)
        // With its name hidden there's nothing on screen that says which entity this is: TalkBack is told, as it asks.
        if (hideName) VitroAccess.role(this, A11yRole.BUTTON, name = {
            listOfNotNull(nameText(shownState), secondary.text.takeIf { !hideState }).filter { it.isNotBlank() }.joinToString(", ")
        })
        applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
        config.raw.optJSONObject("icon_tap_action")?.let { ActionConfig.parse(it) }?.let { iconTap ->
            shape.isClickable = true
            shape.setGuardedClickListener { ctx.performAction(iconTap, eid) }
        }
    }

    /** Where mushroom-card's host starts in GeckoView, in px from the card's edge (exact, before snapping): [measureCard]. */
    private var hostOver = 0f

    /**
     * How the actions' content box (the default and vertical layouts' `.actions`, `--control-spacing` in) sits in
     * GeckoView against Vitro's whole px: (its exact left minus Vitro's, its exact width minus Vitro's, the exact
     * `--spacing`). GeckoView lays the box out from the host's fractional origin and snaps each edge after, so a filled
     * button group's cells land where these say ([GapRow.geckoBox]). Null beside the info or with no content.
     */
    protected fun actionsExactBox(): DoubleArray? {
        if (horizontal || appearance.noContent) return null
        val over = hostOver.toDouble()
        val near = floor(over + 0.5)
        val far = -floor(-over + 0.5)
        val pad = controlGap.toDouble() * ctx.dp
        val padPx = ctx.px(controlGap).toDouble()
        return doubleArrayOf((over + pad) - (near + padPx), -2 * over + near + far - 2 * pad + 2 * padPx, sizes.spacingDp.toDouble() * ctx.dp)
    }

    /**
     * Mushroom 5.3.0 `utils/card-styles.ts`: `ha-card { height: auto; }`, `ha-card.fill-container { height: 100%; }`,
     * and `:host([layout="grid"]) ha-card { height: 100%; }`. Outside a sections grid (`layout="grid"`), a card
     * without `fill_container: true` (and without a non-`auto` `card_mod` `height`) keeps its own height even in a
     * taller stack or grid row, leaving the empty space below without background, ripple, or tap target (#4234).
     */
    internal val fillsContainer: Boolean
        get() = appearance.fillContainer ||
            ctx.cardLayout == "grid" ||
            activeCardMod.fixedHeight.let { it != null && it != "auto" }

    /** The padding in its column is mushroom-state-item's, which card_mod's comes on top of. */
    override fun clearDefaultInnerPadding() = Unit

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // mushroom-card's `:host { margin: calc(-1 * var(--ha-card-border-width, 1px)) }` takes the variable, while
        // GeckoView draws the card's border floored to whole device px (1.5 -> 1 at density 1.5). The host then runs
        // half a px past each edge of the card, and GeckoView snaps its boxes' edges to the nearest px (half up): from
        // 0 to one px past the far edges. Its content is a px wider and taller than the card's: the info a px wider
        // (where an ellipsis falls), the icon and the controls of a two-row card a px lower, and a card whose height
        // is its content's (in a stack) a px shorter (device parity run, every Mushroom card at every width). The
        // same rule as the tile's `ha-tile-container`.
        val over = laidBorderPx - cardTheme.cardBorderWidthDp * ctx.dp
        hostOver = over
        val (top, bottom) = uncutPaddingsPx(ctx)
        placeInBorder(container, over, top - paddingTop, bottom - paddingBottom)
        val heightSpec = if (fillsContainer) heightMeasureSpec else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        super.measureCard(widthMeasureSpec, heightSpec)
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        if (appearance.noContent) return
        val (over, under) = uncutPaddingsPx(ctx).let { it.first + hostOver to it.second + hostOver }
        val centre = (container as MushroomShellColumn).headerCentre(over, height - borderPastTopPx(BORDER_BOTTOM) - over - under, controlRows, horizontal)
        alignMushroomLines(ctx, sizes, appearance, this, centre, primary, secondary)
        if (!vertical) return
        val slot = shape.parent as? View ?: return
        val item = slot.parent as View
        val header = item.parent as View
        val below = container.height - header.height
        snapMushroomIcon(shapeIcon, badge, ctx.dp, (height + paddingTop - paddingBottom - borderPastTopPx(BORDER_BOTTOM) - below - item.height) / 2f, sizes)
    }

    // mushroom-state-info sets explicit `--card-primary-font-size` (14 px) and `--card-secondary-font-size` (12 px),
    // so `ha-card { font-size }` never scales the card's name or state (#3310). Subclasses with controls that inherit
    // `ha-card`'s font size (`mushroom-input-number`'s `.value`) override `onCardModApplied` themselves.

    /** Subscribes to the card's entity (or renders once without one). Call last in the subclass `init`. */
    protected fun start() {
        // No control rows: no actions block (its padding would add 12 px under the info).
        if (controls.childCount == 0) controls.visibility = GONE
        val id = eid
        if (id != null) observe(id) { s -> renderShell(s) } else renderShell(null)
    }

    /** True while the card draws Mushroom's `renderNotFound` ([renderNotFound]). */
    private var notFound = false

    // `mushroom-state-item disabled`: nothing acts while the entity is missing, a tap, hold or double tap TalkBack or
    // a touch's handler sends included.
    override val actionsBlocked: Boolean get() = notFound || super.actionsBlocked

    /**
     * The card's and its icon's tap and hold as the card set them up (its own defaults included, such as the
     * humidifier's icon toggle), put aside while [notFound] and given back as they were.
     */
    private var actionsAside: BooleanArray? = null

    /**
     * Mushroom's `renderNotFound` (`utils/base-card.ts`), which every one of these cards renders instead of itself
     * while its entity doesn't exist: the state item `disabled` (no tap, hold or icon action) with a disabled
     * `mdi:help` shape, an `mdi:exclamation-thick` badge on `--rgb-danger`, the entity id over "Entity not found"
     * (Mushroom's English; its other languages aren't bundled), and no controls. [missing] false gives the card back.
     */
    private fun renderNotFound(missing: Boolean) {
        if (!missing && !notFound) return
        notFound = missing
        if (missing) {
            if (actionsAside == null) actionsAside = booleanArrayOf(isClickable, isLongClickable, shape.isClickable, shape.isLongClickable)
            isClickable = false
            isLongClickable = false
            shape.isClickable = false
            shape.isLongClickable = false
        } else {
            actionsAside?.let { a ->
                isClickable = a[0]
                isLongClickable = a[1]
                shape.isClickable = a[2]
                shape.isLongClickable = a[3]
            }
            actionsAside = null
        }
        if (!missing) {
            controls.visibility = if (controls.childCount == 0) GONE else VISIBLE
            if (!hideState) secondary.visibility = VISIBLE
            return
        }
        controls.visibility = GONE
        // renderNotFound's own info: the id over "Entity not found", whatever the card hides.
        primary.text = eid.orEmpty()
        primary.visibility = VISIBLE
        secondary.visibility = VISIBLE
        secondary.text = "Entity not found"
        shapePicture.visibility = GONE
        shapeIcon.visibility = VISIBLE
        pictureUrl = null
        shapeIcon.setIcon("mdi:help", mushroomDisabled)
        shape.background = CornerShape(ctx.dp) { sizes.iconCorners }.apply {
            setColor(CardSurface.withAlpha(mushroomDisabled, 0.2f))
        }
        setBadge("mdi:exclamation-thick", mushroomDanger)
    }

    private fun renderShell(s: EntityState?) {
        val id = eid
        if (id != null && s == null && ctx.store.isMissing(id)) {
            renderNotFound(true)
            return
        }
        renderNotFound(false)
        shownState = s
        primary.text = nameText(s)
        // mushroom-state-info's `<span class="primary">` with no text (`name: ""`) is an empty block: no line, so the
        // state sits alone beside the shape, as with `hide_name`.
        primary.visibility = if (hideName || primary.text.isEmpty()) GONE else VISIBLE
        // A card without the default infos ([applyInfos]) puts its state where they say, once [render] has given it.
        // Each render draws the badge afresh, as Mushroom's template does: none unless the card sets one (the climate
        // card's action), so a "?" from an unavailable state goes when the entity comes back.
        setBadge(null, 0)
        render(s)
        // Mushroom's `renderBadge` (utils/base-card.ts), which every one of these cards draws on its icon: an entity
        // that isn't available gets `mdi:help` on --rgb-warning, over any badge of the card's own.
        if (s?.state == "unavailable") setBadge(MUSHROOM_UNAVAILABLE_BADGE, mushroomWarning)
    }

    /** Draws the state: the shape, [secondary] and the controls. */
    protected abstract fun render(s: EntityState?)

    /**
     * Tints the shape icon: [color] at full strength on a disc of it at [disc] while [active], else Mushroom's `.shape.disabled`
     * ([setShapeDisabled]): every card's `renderIcon` sets `.disabled=${!active}` (`isActive`, `isAvailable` for
     * the lock), whose `--icon-color-disabled` and `--shape-color-disabled` no inline color reaches.
     */
    protected fun setShape(iconName: String, color: Int, active: Boolean, disc: Float = 0.2f) {
        if (!active) {
            setShapeDisabled(iconName)
            return
        }
        val tint = color
        shapeIcon.setIcon(shapeIconName(iconName), tint)
        shape.background = CornerShape(ctx.dp) { sizes.iconCorners }.apply {
            setColor(CardSurface.withAlpha(tint, disc))
        }
    }

    /**
     * The shape's colors set inline (`--icon-color: rgb(c)`, `--shape-color: rgba(c, 0.2)`), as a card's `icon_color`
     * does over the shape's own state colors. Null is a color CSS can't read: the icon takes the card's text color
     * and the shape no fill.
     */
    protected fun setShapeColor(color: Int?) {
        shapeIcon.tintColor = color ?: ctx.theme.primaryTextColor
        (shape.background as? GradientDrawable)?.setColor(if (color == null) Color.TRANSPARENT else CardSurface.withAlpha(color, 0.2f))
    }

    /** Shows [url] (an `entity_picture`) in the shape instead of the icon, or the icon again when null. */
    protected fun setShapePicture(url: String?, round: Boolean = true) {
        if (url == pictureUrl) return
        pictureUrl = url
        smallPicture.clear()
        if (url == null) {
            shapePicture.setImageDrawable(null)
            shapePicture.visibility = GONE
            shapeIcon.visibility = VISIBLE
            return
        }
        shape.background = GradientDrawable().apply {
            if (round) shape = GradientDrawable.OVAL else cornerRadius = ctx.px(8f).toFloat()
            setColor(CardSurface.withAlpha(ctx.theme.primaryTextColor, 0.08f))
        }
        // The previous picture (another track's artwork) goes now: the icon shows until this one has loaded.
        shapePicture.setImageDrawable(null)
        shapePicture.visibility = GONE
        shapeIcon.visibility = VISIBLE
        smallPicture.load(url) { bmp ->
            if (pictureUrl != url) return@load
            shapePicture.setImageBitmap(bmp)
            shapePicture.visibility = if (bmp != null) VISIBLE else GONE
            shapeIcon.visibility = if (bmp != null) GONE else VISIBLE
        }
    }

    protected fun setSecondary(text: String) {
        stateText = text
        if (appearance.defaultInfos) secondary.text = text else applyInfos()
    }

    /**
     * The name the card draws: the card's `name`, else the entity's. A card whose name can be something else (the media
     * player card's track title with `use_media_info`) overrides it, for the default infos and any other alike.
     */
    protected open fun nameText(s: EntityState?): String = config.name(s) ?: s?.displayName ?: eid ?: ""

    /**
     * The icon the shape draws for [iconName] (the state's): the card's `icon` over it. A card that picks its icon
     * itself (the media player card's app icon with `use_media_info`, which drops the card's `icon`) overrides it.
     */
    protected open fun shapeIconName(iconName: String): String = config.icon ?: iconName

    /**
     * Mushroom's `renderStateInfo` with `primary_info` and `secondary_info` other than name over state
     * (`utils/info.ts` computeInfoDisplay): each line is the name, the state (a timestamp state, or a button's or a
     * scene's, as a relative time), `last-changed` or `last-updated` as a capitalized relative time (kept current as
     * `ha-relative-time` does), or nothing (`none`). The primary span is always there, an empty one taking no line;
     * the secondary only with text.
     */
    private fun applyInfos() {
        val s = shownState
        showInfo(primary, appearance.primaryInfo, s)
        showInfo(secondary, appearance.secondaryInfo, s)
    }

    private fun showInfo(view: TextView, info: String, s: EntityState?) {
        val relative = when (info) {
            // Mushroom's `state` info: a timestamp sensor's, a button's or a scene's state relative, as its other cards draw it.
            "state" -> dev.glassworks.engine.vitro.ui.TimestampText.MUSHROOM
            "last-changed" -> dev.glassworks.engine.vitro.ui.TimestampText.LAST_CHANGED
            "last-updated" -> dev.glassworks.engine.vitro.ui.TimestampText.LAST_UPDATED
            else -> noRelative
        }
        val otherwise = when (info) {
            "name" -> nameText(s)
            "state" -> stateText
            else -> ""
        }
        dev.glassworks.engine.vitro.ui.TimestampText.show(view, s, otherwise, ctx.now, { ctx.store[it] }, ctx.main, relative)
        view.visibility = if (info == "none" || view.text.isNullOrEmpty()) GONE else VISIBLE
    }

    // One instance, so a line's ticker carries on from one state to the next (TimestampText.show).
    private val noRelative: (EntityState, Long) -> String? = { _, _ -> null }

    /** Shows Mushroom's badge on the shape: [icon] (white) on a [color] disc; null hides it. */
    protected fun setBadge(icon: String?, color: Int) {
        badge.visibility = if (icon == null) GONE else VISIBLE
        if (icon == null) return
        badgeIcon.setIcon(icon, Color.WHITE)
        badge.background = CornerShape(ctx.dp) { sizes.badgeCorners }.apply { setColor(color) }
    }

    /** Mushroom's `.shape.disabled` (an off light, a closed cover): `--rgb-disabled`, its disc at 20%. */
    protected fun setShapeDisabled(iconName: String) {
        val c = mushroomDisabled
        shapeIcon.setIcon(shapeIconName(iconName), c)
        shape.background = CornerShape(ctx.dp) { sizes.iconCorners }.apply {
            setColor(CardSurface.withAlpha(c, 0.2f))
        }
    }

    /** A `mushroom-slider` in [color]: its track at 20%, the fill from the left; off, the disabled color. */
    internal fun mushroomSlider(color: Int, onCommit: (Float) -> Unit): HaHorizontalSliderView =
        HaHorizontalSliderView(ctx, color, onCommit = onCommit).apply {
            mushroom = true
            inactiveColor = mushroomDisabled
            slideAfter = { mushroomSlideAfter(ctx, config.raw) }
        }

    /** A new horizontal control row in [controls]. An icon wider than its squeezed button shows whole, cut at the row's ends alone (`.actions`). */
    protected fun controlRow(): LinearLayout = GapRow(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL; clipChildren = false
        gravity = Gravity.CENTER_VERTICAL or (if (horizontal) Gravity.END else Gravity.START)
        controls.addView(this, ctx.cssRow(MATCH_PARENT, controlHeight, top = if (controls.childCount > 0) controlGap else 0f, least = true))
    }

    /** `--control-icon-size`, px (default half the effective control height). */
    protected val controlIconPx: Int get() = ctx.px(controlIconDp)

    /** A Mushroom control button: `--control-height` tall with `--control-border-radius` corners and one icon. [description] names it for TalkBack and tests. */
    protected fun mushroomButton(icon: String, description: String, onClick: () -> Unit): FrameLayout =
        FrameLayout(ctx.context).apply {
            isClickable = true; clipChildren = false
            contentDescription = description
            background = CornerShape(ctx.dp) { sizes.controlCorners }.apply {
                setColor(CardSurface.withAlpha(ctx.theme.primaryTextColor, 0.05f))
            }
            // `--control-icon-size` (default half the control height) exactly, placed in the button as GeckoView places it.
            addView(MdiIconView(ctx.context).apply { setIcon(icon, ctx.theme.primaryTextColor); glyphPx = controlIconDp * ctx.dp },
                FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            // A disabled `<button>` sends no click ([setMushroomButtonEnabled]).
            setGuardedClickListener { if (isEnabled) onClick() }
            applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark) { sizes.controlCorners }
        }

    /**
     * `mushroom-button`'s `disabled`: `--rgb-disabled` at 20 % behind the icon, the icon in `--rgb-disabled`, and no
     * tap; enabled again, its own look ([mushroomButton]).
     */
    protected fun setMushroomButtonEnabled(button: FrameLayout, enabled: Boolean) {
        if (button.isEnabled == enabled) return
        button.isEnabled = enabled
        (button.background as? GradientDrawable)?.setColor(
            if (enabled) CardSurface.withAlpha(ctx.theme.primaryTextColor, 0.05f) else CardSurface.withAlpha(mushroomDisabled, 0.2f),
        )
        (button.getChildAt(0) as? MdiIconView)?.let { v -> v.setIcon(v.icon, if (enabled) ctx.theme.primaryTextColor else mushroomDisabled) }
    }

    /**
     * Adds [button] to [row]: an equal-width cell, or a fixed square ([weight] squares wide) beside the info. A slider
     * ([fill]) takes the row's free width beside the info too, as `mushroom-slider`'s `flex: 1` does (parity case
     * mushroom-light-horizontal).
     */
    protected fun addCell(row: LinearLayout, button: View, weight: Float = 1f, fill: Boolean = false) {
        val lp = if (horizontal && !fill) LinearLayout.LayoutParams(ctx.px(controlButtonWidth * weight), ctx.px(controlHeight))
        else LinearLayout.LayoutParams(0, ctx.px(controlHeight), weight)
        val gapPx = ctx.px(sizes.spacingDp)
        // mushroom-button-group's `margin-right: var(--spacing)` on all but the last button Mushroom renders: a button
        // Vitro hides for this state (the alarm's arm buttons while it's armed) leaves no gap behind ([GapRow]).
        if (row is GapRow) row.gapBefore[button] = gapPx
        // Beside the info, a button's `flex-basis` is `calc(var(--control-height) * var(--control-button-ratio))` and it may shrink.
        if (row is GapRow && horizontal && !fill) row.flexBasis[button] = lp.width
        row.addView(button, lp.apply { if (row !is GapRow && row.childCount > 0) marginStart = gapPx })
    }

    protected fun call(domain: String, service: String, extra: (JSONObject) -> Unit = {}) {
        val id = eid ?: return
        ctx.callService(domain, service, JSONObject().put("entity_id", id).also(extra), null)
    }

    /**
     * [call] from a control that keeps the value it was set to until the entity reports another: `mushroom-slider`
     * sets its own `value` on release (shared/slider.ts), and the light's color control keeps its `_percent`.
     * [shown] is the entity's state with that value, shown at once, undone if HA turns the call down, and undone
     * if HA accepts it but never reports the entity ([VitroCardContext.callOptimistic]).
     */
    protected fun callShowing(shown: (EntityState) -> EntityState, domain: String, service: String, extra: (JSONObject) -> Unit = {}) {
        val id = eid ?: return
        val cur = ctx.store[id]
        // Defensive: an unavailable entity's slider is disabled (`.disabled=${!isAvailable}`), but a bind can trail the store.
        if (cur?.state == "unavailable") return
        ctx.callOptimistic(cur?.let(shown), domain, service, JSONObject().put("entity_id", id).also(extra))
    }

    /** Hides the controls while the entity is off when `collapsible_controls: true`. */
    protected fun collapseWhen(off: Boolean) {
        val collapse = config.raw.optBoolean("collapsible_controls", false) && off
        controls.visibility = if (collapse) GONE else VISIBLE
    }
}

/**
 * A row of Mushroom controls whose gaps are CSS's: a button registered in [gapBefore] keeps its gap only after another
 * button the row shows, as `mushroom-button-group` spaces the buttons Mushroom renders and no others.
 */
internal class GapRow(context: Context) : MirrorLinearLayout(context) {
    val gapBefore = java.util.WeakHashMap<View, Int>()

    /**
     * The cells laid out as `mushroom-button-group`'s non-fill buttons (beside the info), each with its `flex-basis` in
     * px: when they and their gaps are wider than the row, each shrinks by its share of the overflow (`flex-shrink: 1`,
     * so in proportion to its basis), down to 0 (`width: 0` leaves no automatic minimum). Mushroom 5.3.0
     * shared/button-group.ts: at a 150 px card the lock's two 36 px buttons and their 10 px gap share a 70 px half,
     * and are 30 px each (device parity run, `w150/mushroom-lock-horizontal-unlocked-open`).
     */
    val flexBasis = java.util.WeakHashMap<View, Int>()

    /**
     * Lays out a filled group (every shown cell weighted alike, `flex-grow: 1` from one basis) as GeckoView does: each
     * cell's exact share of the group's exact width, from the group's exact origin, its edges snapped to the nearest px,
     * half up. [geckoBox] gives (exact left minus this row's, exact width minus this row's, the exact gap). LinearLayout's
     * weights truncate each share and give the rest to the last cell instead: at a 324 px card (density 1.5) the four
     * 101.5 px media buttons from a host at -0.5 px start at 0, 116, 233 and 349 in GeckoView and at 0, 116, 232 and 349
     * in LinearLayout (device parity run 47921266114, `w324/s-mushroom-media-player-media_controls-…`, ink 19.5 %).
     */
    var geckoBox: (() -> DoubleArray?)? = null

    private data class Cell(val view: View, val left: Int, val right: Int, val center: Double)

    /** Snap the button edges once, retaining the unsnapped center for the glyph. */
    private fun snappedCells(w: Int = measuredWidth): List<Cell>? {
        val box = geckoBox?.invoke() ?: return null
        val cells = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }
        if (cells.isEmpty()) return null
        val weights = cells.map { (it.layoutParams as LayoutParams).let { lp -> if (lp.width == 0) lp.weight else 0f } }
        if (weights.any { it <= 0f } || weights.any { it != weights[0] }) return null
        val origin = box[0]; val gap = box[2]; val rtl = rtlByHand(this)
        val room = (w - paddingLeft - paddingRight + box[1] - gap * (cells.size - 1)).coerceAtLeast(0.0)
        return cells.mapIndexed { i, c ->
            // Adding repeated thirds loses the half-pixel tie at 324 CSS px; mirror fractional edges before snapping.
            val start = origin + i * gap
            val rawL = start + room * i / cells.size; val rawR = start + room * (i + 1) / cells.size
            val left = if (rtl) w - paddingLeft - rawR else rawL
            val right = if (rtl) w - paddingLeft - rawL else rawR
            Cell(c, floor(left + 0.5).toInt(), floor(right + 0.5).toInt(), (left + right) / 2)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var shown = false
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            gapBefore[c]?.let { gap ->
                val lp = c.layoutParams as MarginLayoutParams
                val want = if (shown) gap else 0
                // Through setLayoutParams, which resolves the start margin to a side again.
                if (lp.marginStart != want) c.layoutParams = lp.apply { marginStart = want }
            }
            shown = true
        }
        shrinkToFit(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        snappedCells()?.forEach { (c, left, right) ->
            val w = right - left
            if (c.measuredWidth != w) {
                c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(c.measuredHeight, MeasureSpec.EXACTLY))
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // In a row whose exact edges are a px further apart (or closer) than its controls measured, they end with it, and centre in it (#3493).
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE || c.layoutParams.height <= 0 || abs(b - t - c.measuredHeight) != 1) continue
            c.offsetTopAndBottom(-c.top)
            c.endAt(b - t)
        }
        val rtl = rtlByHand(this)
        snappedCells(r - l)?.forEach { (c, left, right, center) ->
            val lx = if (rtl) left else paddingLeft + left
            c.layout(lx, c.top, lx + right - left, c.bottom)
            c.snapMushroomButtonGlyph(center, if (rtl) lx else left)
        }
    }

    /** [flexBasis]'s cells at their basis, or shrunk by their share of what the row's width can't hold. */
    private fun shrinkToFit(widthMeasureSpec: Int) {
        if (flexBasis.isEmpty()) return
        val cells = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }
        val bases = cells.mapNotNull { c -> flexBasis[c]?.let { c to it } }
        var over = 0
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val used = cells.sumOf { c ->
                val lp = c.layoutParams as MarginLayoutParams
                (flexBasis[c] ?: lp.width.coerceAtLeast(0)) + lp.marginStart + lp.marginEnd
            }
            over = (used - (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)).coerceAtLeast(0)
        }
        val total = bases.sumOf { it.second }.coerceAtLeast(1)
        for ((c, basis) in bases) {
            val want = (basis - over.toFloat() * basis / total).roundToInt().coerceAtLeast(0)
            val lp = c.layoutParams
            if (lp.width != want) c.layoutParams = lp.apply { width = want }
        }
    }
}

/** MdiIconView floors its inset inside the snapped button. Center its glyph on the original
 * fractional box without moving the hit target. [center] and [snappedLeft] share an origin. */
internal fun View.snapMushroomButtonGlyph(center: Double, snappedLeft: Int) {
    val icon = (this as? FrameLayout)?.getChildAt(0) as? MdiIconView ?: return
    if (icon.glyphPx <= 0f) return
    val inset = floor((icon.width - icon.glyphPx) / 2f).toInt()
    val x = (center - icon.glyphPx / 2).roundToInt() - snappedLeft - inset
    icon.offsetLeftAndRight(x - icon.left)
}
