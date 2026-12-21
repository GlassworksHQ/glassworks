/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.MeasureSpec
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.LOCKED_GREEN
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.MUSHROOM_TEMPLATE
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.UNLOCKED_RED
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.featureFill
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.toggleFeatureIcon
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CardSurface.Companion.withAlpha
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

// The features `hui-card-features` draws under (or beside) a TileCardView's content, for the tile and Mushroom's
// template card. Mode/command features live in TileCardModeFeatures.kt; numeric/temperature/fan features in
// TileCardNumericFeatures.kt; shared controls & tables in TileFeatureControls.kt and TileFeatures.kt.

private val TileCardView.ctx: VitroCardContext get() = cardContext

internal const val FEATURE_HEIGHT_CSS = 42f
internal const val FEATURE_GAP_CSS = 12f // `hui-card-features`' gap, and its padding under the last
private const val FEATURE_SIDE_PAD_CSS = 12f
private const val COVER_BUTTON_GAP_CSS = 12f

/** `CoverEntityFeature` bits read by `cover-open-close`. */
private const val COVER_OPEN = 1
private const val COVER_CLOSE = 2
private const val COVER_STOP = 8

/** View tag prefix naming the feature type a feature view was built for. */
private const val FEATURE_TAG = "tile-feature:"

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

/**
 * The views `hui-card-features` draws under [row] (or the first one beside it, `features_position: inline`) for the
 * card's `features` of [entityId]'s entity: the tile's, and Mushroom 5's template card's, which uses HA's own
 * features with its `color` as their `--feature-color`. [onInline] lays [row] out for a feature beside it.
 * Returns the column of [row] and the features, which [bindFeatures] keeps current.
 */
internal fun TileCardView.buildFeatures(
    row: LinearLayout,
    entityId: String?,
    @Suppress("UNUSED_PARAMETER") pad: Int,
    vertical: Boolean,
    onInline: () -> Unit,
): TileFeatureViews {
    val featuresArr = config.raw.optJSONArray("features")
    val entries = if (featuresArr != null) {
        (0 until featuresArr.length()).mapNotNull { i ->
            val obj = featuresArr.optJSONObject(i) ?: return@mapNotNull null
            val type = obj.optString("type", "").takeIf(String::isNotEmpty) ?: return@mapNotNull null
            obj to type
        }
    } else {
        emptyList()
    }
    // HA's tile: the info row takes the height the features leave (centered in it), the features sit at the bottom.
    val rootCol = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.VERTICAL
        addView(row, LinearLayout.LayoutParams(MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    fun featureLp() = LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(FEATURE_HEIGHT_CSS)).apply {
        leftMargin = ctx.px(FEATURE_SIDE_PAD_CSS)
        rightMargin = ctx.px(FEATURE_SIDE_PAD_CSS)
        bottomMargin = ctx.px(FEATURE_GAP_CSS)
    }

    val built = ArrayList<View>()
    if (entityId != null) {
        for ((cfg, type) in entries) {
            val view = buildFeatureView(type, cfg, entityId)
            if (view != null) {
                view.tag = FEATURE_TAG + type
                built += view
            }
        }
    }

    // `features_position: inline`: HA shows the first feature beside the info (36 px tall, or 42 px with features
    // below in a fixed-height grid), and the rest below it in up to two columns separated by a 1 px divider
    // (`ha-tile-container.ts` `.has-features-below` & `hui-card-features.ts` `.divided`: grid column gap
    // `calc(var(--column-gap, 0px) + 24px)`, divider inset `calc(12px + var(--column-gap, 0px) / 2)` via negative
    // `margin-inline-start` + equal `padding-inline-start` + `border-inline-start: 1px solid` in `border-box`),
    // a lone last feature spanning full width (`.wide { grid-column: 1 / -1 }`).
    val inlinePairs = ArrayList<InlineFeaturePair>()
    if (!vertical && config.raw.optString("features_position") == "inline" && built.isNotEmpty()) {
        val first = built.first()
        // ha-tile-container.ts sets --feature-columns: 2 on the inline slot too.
        if (first is TileLightColor) first.featureColumns = 2
        val rest = built.drop(1)
        val fixedHeight = ctx.cardLayout == "grid" && config.raw.optJSONObject("grid_options")?.opt("rows") != "auto"
        val inlineHeight = ctx.px(if (rest.isNotEmpty() && fixedHeight) 42f else 36f)
        if (rest.size == 1) {
            rootCol.addView(rest[0], featureLp())
        } else if (rest.size >= 2) {
            val colGap = if (ctx.cardLayout == "grid") 8f else 0f
            val gapCss = colGap + 24f
            val gutterW = ctx.px(gapCss)
            val inset = ctx.px(12f + colGap / 2f)
            val gapBefore = (gutterW - inset).coerceAtLeast(0)
            val dividerColor = borderNeutralQuiet(ctx)
            val dividerW = CardSurface.borderPx(1f, ctx.dp)
            for (pair in rest.chunked(2)) {
                if (pair.size == 1) {
                    // `.wide { grid-column: 1 / -1 }`: a lone last feature spans the full width.
                    rootCol.addView(pair[0], featureLp())
                } else {
                    pair.filterIsInstance<TileLightColor>().forEach { it.featureColumns = 2 }
                    val gutter = MirrorFrameLayout(ctx.context).apply {
                        addView(
                            View(ctx.context).apply { setBackgroundColor(dividerColor) },
                            LayoutParams(dividerW, MATCH_PARENT, Gravity.START).apply { marginStart = gapBefore },
                        )
                    }
                    // `.divided` uses `box-sizing: border-box`, so `border-inline-start: 1px solid` shrinks column 2's
                    // content box by `dividerW` and leaves `calc(12px + var(--column-gap, 0px) / 2)` empty on both
                    // sides of the divider (16 px in grid, 12 px in masonry).
                    val rightWrap = MirrorFrameLayout(ctx.context).apply {
                        setPaddingRelative(dividerW, 0, 0, 0)
                        addView(pair[1], LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    }
                    val line = MirrorLinearLayout(ctx.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(pair[0], LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                        addView(gutter, LinearLayout.LayoutParams(gutterW, MATCH_PARENT))
                        addView(rightWrap, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                    }
                    inlinePairs += InlineFeaturePair(line, pair[0], gutter, rightWrap, pair[1], dividerW, gapCss * ctx.dp)
                    rootCol.addView(line, featureLp())
                }
            }
        }
        val slot = MirrorFrameLayout(ctx.context).apply {
            setPaddingRelative(0, 0, ctx.px(12f), 0)
            addView(first, LayoutParams(MATCH_PARENT, inlineHeight, Gravity.CENTER_VERTICAL))
        }
        onInline()
        row.addView(slot, LinearLayout.LayoutParams(0, inlineHeight))
        inlineFeatures = slot
    } else {
        for (v in built) rootCol.addView(v, featureLp())
    }
    val views = TileFeatureViews(rootCol, inlinePairs)
    if (built.any { it is TileLightColor || (isTile && it is CoverRow) }) featureTracks = views
    return views
}

/** Keeps [features] ([buildFeatures]) current with [s], the entity's state. */
internal fun TileCardView.bindFeatures(features: TileFeatureViews, s: EntityState?) {
    featureBinders.forEach { it(s) }
    for (p in features.inlinePairs) {
        // A slot that keeps its room while it draws nothing (an unsupported trend graph, INVISIBLE) holds its place.
        val leftVis = p.left.visibility != GONE
        val rightVis = p.right.visibility != GONE
        val bothVis = leftVis && rightVis
        p.line.visibility = if (leftVis || rightVis) VISIBLE else GONE
        p.gutter.visibility = if (bothVis) VISIBLE else GONE
        p.rightWrap.visibility = if (rightVis) VISIBLE else GONE
        p.rightWrap.setPaddingRelative(if (bothVis) p.dividerW else 0, 0, 0, 0)
    }
    // A feature the entity doesn't support draws nothing; with none shown, HA's features box stays, empty,
    // with its 12 px bottom padding, and the info centres above it.
    if (inlineFeatures == null && features.rootCol.childCount > 1) {
        // A feature that keeps its room while it draws nothing ([View.INVISIBLE], an unsupported trend graph) counts.
        val anyShown = (1 until features.rootCol.childCount).any { features.rootCol.getChildAt(it).visibility != GONE }
        // The top inset is the template card's (`feature-only`, [buildMushroomTemplate]): kept as it is.
        features.rootCol.setPadding(0, features.rootCol.paddingTop, 0, if (anyShown) 0 else ctx.px(12f))
    }
}

/** Snap from the final column origin, after the tile aligns its content. */
internal fun TileCardView.layoutFeatureTracks(features: TileFeatureViews) {
    val container = features.rootCol
    if (container.childCount < 2) return
    val margin = FEATURE_SIDE_PAD_CSS.toDouble() * ctx.dp + containerMarginPx
    val cardWidth = ExactOrigin.exactWidthOf(this) ?: width.toFloat()
    val inset = paddingLeft + margin
    val start = trackOrigin() + inset - container.left
    val track = (cardWidth - paddingRight - margin - inset).coerceAtLeast(0.0)
    for (i in 1 until container.childCount) {
        val row = container.getChildAt(i)
        if (row.visibility == GONE || (row !is TileLightColor && row !is CoverRow)) continue
        val origin = row.snapTrack(start, track)
        when (row) {
            is CoverRow -> row.layoutButtons(origin, track)
            is TileLightColor -> row.layoutAxes(origin, track)
        }
    }
    for (pair in features.inlinePairs) pair.layoutColorAxes(start, track)
}

// Each parent clips its children. Snap every enclosing box to the same edges as its
// contents, carrying only the fractional offset down to the next level.
private fun View.snapTrack(start: Double, track: Double): Double {
    val near = ExactOrigin.roundHalfUp(start)
    val far = ExactOrigin.roundHalfUp(start + track)
    if (left != near || right != far) layout(near, top, far, bottom)
    return start - near
}

// The first inline feature stays in its own slot. Below it the grid divides the exact
// remaining width in half, then takes the divider out of the second column's start.
private fun InlineFeaturePair.layoutColorAxes(start: Double, track: Double) {
    if (line.visibility == GONE || (left !is TileLightColor && right !is TileLightColor)) return
    val both = gutter.visibility != GONE
    val share = if (both) ((track - gapPx) / 2).coerceAtLeast(0.0) else track
    val rtl = pageRtl(line)
    val x = line.snapTrack(start, track)
    if (left is TileLightColor && left.visibility != GONE) {
        val near = if (rtl) x + track - share else x
        left.layoutAxes(left.snapTrack(near, share), share)
    }
    if (right is TileLightColor && right.visibility != GONE) {
        val span = if (both) (share - dividerW).coerceAtLeast(0.0) else share
        val slot = rightWrap.snapTrack(if (rtl) x else x + track - share, share)
        val near = if (rtl) slot else slot + (share - span)
        right.layoutAxes(right.snapTrack(near, span), span)
    }
}

// GeckoView keeps a full row at the grid's left edge even in RTL. The rounded tracks can
// fall short of the grid (746.7 of 747 px), so the right-aligned cell's fraction differs.
private fun TileCardView.trackOrigin(): Float {
    val grid = parent as? HaGridLayout ?: return ExactOrigin.of(this)
    val cell = layoutParams as? HaGridLayout.LayoutParams
    if (cell == null || (!cell.full && cell.span < grid.columns) || !pageRtl(this)) return ExactOrigin.of(this)
    return ExactOrigin.of(grid) + (grid.paddingLeft - left)
}

/**
 * HA shares the space left after the gaps equally. At hdpi the 497.8 CSS px tile is 746.7 device px wide.
 * Its container extends 0.5 px past each edge (the painted border less the CSS border). Snap each button
 * edge and each icon from that same track, before rounding any of the shares (#3121).
 */
private class CoverRow(private val tile: TileCardView) : LinearLayout(tile.context) {
    // Gecko snaps the SVG viewport first, then each edge of the square inside it.
    val iconViewport = ExactOrigin.roundHalfUp(20.0 * tile.cardContext.dp)
    private val stopInset = ExactOrigin.roundHalfUp(5.0 * tile.cardContext.dp)
    val stopSize = ExactOrigin.roundHalfUp(15.0 * tile.cardContext.dp) - stopInset

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        // Inline and paired controls have their own slot.
        if (!tile.isTile || parent.parent !== tile) layoutButtons(0.0, width.toDouble())
    }

    fun layoutButtons(start: Double, track: Double) {
        val count = (0 until childCount).count { getChildAt(it).visibility != GONE }
        if (count == 0) return
        val dp = tile.cardContext.dp
        val gap = COVER_BUTTON_GAP_CSS.toDouble() * dp
        val share = ((track - gap * (count - 1)) / count).coerceAtLeast(0.0)
        val rtl = pageRtl(this)
        var shown = 0
        for (i in 0 until childCount) {
            val button = getChildAt(i) as LinearLayout
            if (button.visibility == GONE) continue
            val column = if (rtl) count - 1 - shown else shown
            shown++
            val x = start + column * (share + gap)
            val left = ExactOrigin.roundHalfUp(x)
            button.layout(left, 0, ExactOrigin.roundHalfUp(x + share), height)
            val icon = button.getChildAt(0)
            var iconLeft = ExactOrigin.roundHalfUp(x + share / 2 - 10.0 * dp)
            if (icon !is MdiIconView) {
                // Centering the square alone puts it a pixel high in the inline row.
                iconLeft += stopInset
                val top = (button.height - iconViewport) / 2 + stopInset
                icon.offsetTopAndBottom(top - icon.top)
            }
            icon.offsetLeftAndRight(iconLeft - left - icon.left)
        }
    }
}

private fun TileCardView.buildFeatureView(
    type: String,
    cfg: JSONObject,
    entityId: String,
): View? {
    fun data() = JSONObject().put("entity_id", entityId)
    fun num(s: EntityState?, key: String): Double? = (s?.attributes?.get(key) as? Number)?.toDouble()
    val domain = entityId.substringBefore('.')

    return when (type) {
        "alarm-modes" -> buildAlarmModesFeature(cfg, entityId)
        "lock-commands" -> buildLockCommandsFeature(entityId)
        "select-options" -> buildSelectOptionsFeature(cfg, entityId)
        "climate-hvac-modes" -> buildClimateHvacModesFeature(cfg, entityId)
        in CLIMATE_MODE_FEATURES -> buildClimateModeFeature(CLIMATE_MODE_FEATURES.getValue(type), cfg, entityId)
        "target-temperature" -> buildTargetTemperatureFeature(cfg, entityId)
        "numeric-input" -> buildNumericInputFeature(cfg, entityId)
        "fan-speed" -> buildFanSpeedFeature(cfg, entityId)
        "trend-graph" -> TrendGraphFeatureView(ctx, cfg, entityId).also { v ->
            featurePausers += { paused -> v.setPaused(paused) }
            // hui-tile-card renders its features anew once a missing entity is back: a fresh graph, no refusal kept.
            featureResets += { v.reset() }
            v.setPaused(paused)
            featureBinders += { s ->
                v.bind(s)
                // `--accent-color: var(--feature-color)`: the tile's color.
                v.color = if (tintsFeatures) featureColor(s) else ctx.theme.accentColor
            }
        }
        "light-brightness" -> {
            // HA's brightness feature is a 1..100 slider of brightness_pct.
            val sb = HaHorizontalSliderView(
                ctx = ctx,
                accentColor = ctx.theme.activeColor("light"),
                haGeometry = true,
                onCommit = { frac ->
                    val pct = (1f + frac * 99f).roundToInt().coerceIn(1, 100)
                    if (ctx.store[entityId]?.state != "unavailable") {
                        val bri = Math.rint(pct * 255.0 / 100.0).toInt()
                        ctx.callOptimistic(
                            ctx.proposed(entityId, "on", "brightness" to bri),
                            "light",
                            "turn_on",
                            JSONObject().put("entity_id", entityId).put("brightness_pct", pct),
                        )
                    }
                },
            )
            featureBinders += { s ->
                // HA draws the feature only for a light that can dim (supportsLightBrightnessCardFeature); without
                // it the info row takes the whole card, centred.
                sb.visibility = if (s != null && lightSupportsBrightness(s)) VISIBLE else GONE
                // HA's feature color: the tile's (`--feature-color: var(--tile-color)`).
                sb.setAccentColor(if (tintsFeatures) featureColor(s) else s?.lightTintColor() ?: ctx.theme.activeColor("light"))
                sb.inactiveColor = if (s?.state == "unavailable") ctx.theme.disabledTextColor else ctx.theme.stateInactiveColor
                val on = s?.isActive == true
                sb.showHandle = on
                // HA's `.disabled=${stateObj.state === UNAVAILABLE}`: no drag, nothing sent.
                sb.isEnabled = s?.state != "unavailable"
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
            sb
        }
        "cover-open-close" -> {
            // hui-cover-open-close-card-feature: an ha-control-button-group of the open, stop and close buttons the
            // cover supports, 12 px apart, each disabled while it can't act (canOpen, canStop, canClose).
            // `ha-control-button-group` is a flex row: open on the right in a right-to-left page (#3104).
            val coverRow = CoverRow(this)
            class CoverButton(val bit: Int, val view: LinearLayout, val icon: View)
            val buttons = listOf(
                Triple(COVER_OPEN, "open_cover", "ui.card.cover.open_cover"),
                Triple(COVER_STOP, "stop_cover", "ui.card.cover.stop_cover"),
                Triple(COVER_CLOSE, "close_cover", "ui.card.cover.close_cover"),
            ).map { (bit, service, label) ->
                // mdi:stop fills the middle half of the 20 px SVG. Gecko snaps its straight edges
                // to whole pixels, so the square has 15 solid pixels across at hdpi.
                val icon = if (bit == COVER_STOP) View(ctx.context) else MdiIconView(ctx.context)
                icon.alpha = 0.95f
                val size = if (bit == COVER_STOP) coverRow.stopSize else coverRow.iconViewport
                val btn = LinearLayout(ctx.context).apply {
                    gravity = Gravity.CENTER
                    background = featureFill(ctx)
                    applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                    contentDescription = HaText.ui(label)
                    addView(icon, LinearLayout.LayoutParams(size, size))
                    setGuardedClickListener { v -> if (v.isEnabled) ctx.callService("cover", service, data(), null) }
                }
                coverRow.addView(btn, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                CoverButton(bit, btn, icon)
            }
            featureBinders += { s ->
                val features = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
                val supported = s != null && s.domain == "cover" && (features and (COVER_OPEN or COVER_CLOSE)) != 0
                coverRow.visibility = if (supported) VISIBLE else GONE
                val modern = HaRelease.has(HaChange.COVER_BUTTONS, ctx.haConfig())
                var first = true
                for (b in buttons) {
                    val shown = supported && (features and b.bit) != 0
                    b.view.visibility = if (shown) VISIBLE else GONE
                    if (!shown) continue
                    val state = s
                    b.view.layoutParams = (b.view.layoutParams as LinearLayout.LayoutParams).apply {
                        marginStart = if (first) 0 else ctx.px(COVER_BUTTON_GAP_CSS)
                    }
                    first = false
                    val enabled = when (b.bit) {
                        COVER_OPEN -> CoverState.canOpen(state, modern)
                        COVER_CLOSE -> CoverState.canClose(state)
                        else -> state.state != "unavailable"
                    }
                    b.view.isEnabled = enabled
                    b.view.isClickable = enabled
                    val color = if (enabled) ctx.theme.primaryTextColor else ctx.theme.disabledTextColor
                    if (b.icon is MdiIconView) {
                        val name = if (b.bit == COVER_OPEN) CoverState.openIcon(state, modern) else CoverState.closeIcon(state, modern)
                        b.icon.setIcon(name, color)
                    } else {
                        b.icon.setBackgroundColor(color)
                    }
                }
                coverRow.requestLayout()
            }
            coverRow
        }
        "cover-position" -> {
            val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("cover"), haGeometry = true, inverted = true) { frac ->
                val cur = ctx.store[entityId]
                if (cur == null || cur.state == "unavailable") return@HaHorizontalSliderView
                val pos = (frac * 100f).roundToInt().coerceIn(0, 100)
                val moving = if (pos > 0 && !HaStateActive.of(cur)) "opening" else null
                ctx.callOptimistic(
                    ctx.proposed(entityId, moving, "current_position" to pos),
                    "cover",
                    "set_cover_position",
                    data().put("position", pos),
                )
            }.apply {
                showHandle = true
                keepBar = true
            }
            featureBinders += { s ->
                val supported = s != null && s.domain == "cover" && supports(s, COVER_SET_POSITION)
                slider.visibility = if (supported) VISIBLE else GONE
                if (s != null && supported) {
                    val color = featureCssColor() ?: coverPositionColor(s)
                    slider.setAccentColor(color)
                    slider.inactiveColor = color
                    slider.isEnabled = s.state != "unavailable"
                    slider.contentDescription = HaDisplay.attributeName(s, "current_position")
                    val pos = if (HaStateActive.of(s)) num(s, "current_position") ?: 0.0 else 0.0
                    slider.setValue(maxOf(Math.round(pos), 0L) / 100f, active = true)
                }
            }
            slider
        }
        "light-color" -> {
            val columns = if (ctx.cardLayout == "grid") HaGridSize.of(config, ctx.store[entityId]).columns ?: 12 else 12
            TileLightColor(ctx, entityId, cfg.nullishText("controls") ?: "hue", columns).also { featureBinders += it::bind }
        }
        "light-color-temp" -> {
            val bar = HaColorTempBarView(ctx) { kelvin ->
                val cur = ctx.store[entityId]
                if (cur == null || cur.state == "unavailable") return@HaColorTempBarView
                ctx.callOptimistic(
                    ctx.proposed(
                        entityId,
                        "on",
                        "color_temp_kelvin" to kelvin,
                        "color_mode" to "color_temp",
                        "rgb_color" to rgbList(LightColor.kelvinToArgb(kelvin)),
                    ),
                    "light",
                    "turn_on",
                    data().put("color_temp_kelvin", kelvin),
                )
            }.apply { contentDescription = HaText.ui("ui.card.light.color_temperature") }
            featureBinders += { s ->
                val modes = (s?.attributes?.get("supported_color_modes") as? List<*>)?.map { it.toString() }.orEmpty()
                val supported = s != null && s.domain == "light" && "color_temp" in modes
                bar.visibility = if (supported) VISIBLE else GONE
                if (s != null && supported) {
                    val minK = num(s, "min_color_temp_kelvin")?.toInt() ?: HaColorTempBarView.DEFAULT_MIN_K
                    val maxK = num(s, "max_color_temp_kelvin")?.toInt() ?: HaColorTempBarView.DEFAULT_MAX_K
                    bar.bind(minK, maxK, num(s, "color_temp_kelvin")?.roundToInt(), HaStateActive.of(s), s.state == "unavailable")
                }
            }
            bar
        }
        "media-player-volume-slider" -> {
            val showMute = cfg.opt("show_mute_button") != false
            val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("media_player"), haGeometry = true) { frac ->
                val cur = ctx.store[entityId]
                if (cur == null || cur.state == "unavailable") return@HaHorizontalSliderView
                val vol = (frac * 100f).roundToInt() / 100.0
                ctx.callOptimistic(
                    ctx.proposed(entityId, null, "volume_level" to vol),
                    "media_player",
                    "volume_set",
                    data().put("volume_level", vol),
                )
            }.apply { keepBar = true }
            val mute = ButtonGroup(ctx)
            // A flex row: the mute button on the left in a right-to-left page (#3104).
            val bar = MirrorLinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(slider, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                addView(mute, LinearLayout.LayoutParams(ctx.px(42f), MATCH_PARENT).apply { marginStart = ctx.px(12f) })
            }
            featureBinders += { s ->
                val supported = s != null && s.domain == "media_player" && supports(s, MEDIA_VOLUME_SET)
                bar.visibility = if (supported) VISIBLE else GONE
                if (s != null && supported) {
                    val unavailable = s.state == "unavailable"
                    val color = if (tintsFeatures) featureColor(s) else ctx.theme.activeColor("media_player")
                    slider.setAccentColor(color)
                    slider.inactiveColor = color
                    slider.isEnabled = !unavailable
                    slider.contentDescription = HaDisplay.attributeName(s, "volume_level")
                    val vol = num(s, "volume_level")
                    slider.showHandle = vol != null && HaStateActive.of(s)
                    slider.setValue(vol?.let { (Math.round(it * 100.0) / 100.0).toFloat() } ?: 0f, active = vol != null)
                    val muted = s.attributes["is_volume_muted"] == true
                    mute.visibility = if (showMute && supports(s, MEDIA_VOLUME_MUTE)) VISIBLE else GONE
                    mute.bind(
                        listOf(
                            GroupButton(
                                "mute",
                                if (muted) "mdi:volume-off" else "mdi:volume-high",
                                if (muted) HaText.ui("ui.card.media_player.media_volume_unmute") else HaText.ui("ui.card.media_player.media_volume_mute"),
                                unavailable,
                            ) {
                                ctx.store[entityId]?.let { cur ->
                                    ctx.callService("media_player", "volume_mute", data().put("is_volume_muted", cur.attributes["is_volume_muted"] != true), null)
                                }
                            },
                        ),
                    )
                }
            }
            bar
        }
        "toggle" -> {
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
            val knob = FrameLayout(ctx.context).apply {
                background = GradientDrawable().apply { cornerRadius = 12f * ctx.dp }
            }
            // ha-control-switch's `.switch` is a flex row: off on the right in a right-to-left page, and the checked
            // knob's `translateX(-100%)` (`:dir(rtl)`) puts on on the left (#3104).
            val bar = object : MirrorFrameLayout(ctx.context) {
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
            val hits = MirrorLinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL }
            bar.addView(hits, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            val halves = listOf(false to offLabel, true to onLabel).map { (on, label) ->
                val half = LinearLayout(ctx.context).apply {
                    isClickable = true
                    applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                    contentDescription = label
                }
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
                val disabled = st?.state == "unavailable"
                bar.alpha = if (disabled) 0.5f else 1f
                halves.forEach { (isOn, half) ->
                    half.isSelected = isOn == on
                    half.isEnabled = !disabled
                    half.isClickable = !disabled
                }
            }
            halves.forEach { (on, half) ->
                half.setGuardedClickListener {
                    if (ctx.store[entityId]?.state == "unavailable") return@setGuardedClickListener
                    if (domain != "lock") paint(on)
                    val (d, svc) = service(on)
                    ctx.callService(d, svc, data(), null)
                }
            }
            featureBinders += { s -> paint(s?.isActive == true) }
            bar
        }
        "media-player-playback" -> {
            val controls = cfg.optJSONArray("controls")
                ?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.filter { it in MEDIA_CONTROL_FEATURES } }
            val hideDisabled = cfg.optBoolean("hide_disabled_controls") == true
            val group = ButtonGroup(ctx)
            var narrowOnce: Boolean? = null
            featureResets += { narrowOnce = null }
            featureBinders += { s ->
                val supported = s != null && s.domain == "media_player"
                group.visibility = if (supported) VISIBLE else GONE
                if (s != null && supported) {
                    var buttons = (controls ?: defaultMediaControls(s))
                        .filter { c -> MEDIA_CONTROL_FEATURES.getValue(c).any { supports(s, it) } }
                        .map { mediaPlaybackButton(s, it) }
                    if (hideDisabled) buttons = buttons.filter { !it.disabled }
                    if (narrowOnce == null) narrowOnce = featureBoxWidth(this, group) / ctx.dp < MEDIA_NARROW_WIDTH
                    val narrow = narrowOnce == true
                    if (narrow && buttons.size > 3) buttons = buttons.filter { it.key != "media_previous_track" && it.key != "media_next_track" }
                    group.bind(
                        buttons.map { b ->
                            GroupButton(b.key, b.icon, mediaControlLabel(b.key), b.disabled) {
                                val cur = ctx.store[entityId]
                                if (cur != null) when (b.key) {
                                    "volume_mute" -> ctx.callService("media_player", "volume_mute", data().put("is_volume_muted", cur.attributes["is_volume_muted"] != true), null)
                                    "shuffle" -> ctx.callService("media_player", "shuffle_set", data().put("shuffle", cur.attributes["shuffle"] != true), null)
                                    "repeat" -> {
                                        val repeat = cur.attributes["repeat"] as? String ?: "off"
                                        ctx.callService("media_player", "repeat_set", data().put("repeat", when (repeat) { "off" -> "one"; "one" -> "all"; else -> "off" }), null)
                                    }
                                    else -> ctx.callService("media_player", b.key, data(), null)
                                }
                            }
                        },
                    )
                }
            }
            group
        }
        "light-color-favorites" -> {
            val configured = (cfg.optJSONArray("favorites") ?: cfg.optJSONArray("favorite_colors") ?: cfg.optJSONArray("color_favorites"))
                ?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) } }
                ?.takeIf { it.isNotEmpty() }
            val favRow = MirrorLinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            var shown: List<JSONObject>? = null
            featureBinders += { s ->
                val favs = configured ?: defaultFavorites(s)
                if (favs.map { it.toString() } != shown?.map { it.toString() }) {
                    shown = favs
                    favRow.removeAllViews()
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
                            setGuardedClickListener {
                                val d = data()
                                for (key in FAVORITE_KEYS) if (fav.has(key)) d.put(key, fav.get(key))
                                ctx.callService("light", "turn_on", d, null)
                            }
                        }
                        val cell = FrameLayout(ctx.context).apply {
                            addView(swatch, LayoutParams(ctx.px(32f), ctx.px(32f), Gravity.CENTER))
                        }
                        favRow.addView(cell, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                    }
                }
                favRow.alpha = if (s?.state == "on") 1f else 0.6f
            }
            favRow
        }
        "vacuum-commands" -> {
            val commands = cfg.optJSONArray("commands")
                ?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.filter { it in VACUUM_COMMAND_FEATURES } }
                ?: VACUUM_DEFAULT_COMMANDS
            val group = ButtonGroup(ctx)
            featureBinders += { s ->
                fun supportsCommand(st: EntityState, cmd: String) = VACUUM_COMMAND_FEATURES.getValue(cmd).any { supports(st, it) }
                val supported = s != null && s.domain == "vacuum" && VACUUM_COMMAND_FEATURES.keys.any { supportsCommand(s, it) }
                group.visibility = if (supported) VISIBLE else GONE
                if (s != null && supported) {
                    group.bind(
                        commands.filter { supportsCommand(s, it) }.map { cmd ->
                            val b = vacuumButton(s, cmd)
                            GroupButton(cmd, b.icon, b.label, b.disabled || s.state == "unavailable") {
                                ctx.callService("vacuum", b.service, data(), null)
                            }
                        },
                    )
                }
            }
            group
        }
        else -> null
    }
}

/** HA's default favorites when the light has none: color temperatures for white-only lights, else six hues. */
private fun TileCardView.defaultFavorites(s: EntityState?): List<JSONObject> {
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

private fun TileCardView.favoriteColor(fav: JSONObject): Int {
    fun ints(key: String) = fav.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optDouble(it) } }
    ints("rgb_color")?.takeIf { it.size >= 3 }?.let { return LightColor.pack(it[0].toInt(), it[1].toInt(), it[2].toInt()) }
    ints("rgbw_color")?.takeIf { it.size >= 3 }?.let { return LightColor.pack(it[0].toInt(), it[1].toInt(), it[2].toInt()) }
    ints("rgbww_color")?.takeIf { it.size >= 3 }?.let { return LightColor.pack(it[0].toInt(), it[1].toInt(), it[2].toInt()) }
    ints("hs_color")?.takeIf { it.size >= 2 }?.let { return LightColor.hsvToArgb(it[0].toFloat(), (it[1] / 100.0).toFloat(), 1f) }
    if (fav.has("color_temp_kelvin")) return LightColor.kelvinToArgb(fav.optInt("color_temp_kelvin"))
    return ctx.theme.stateInactiveColor
}

/** The features take the card's color (`--feature-color: var(--tile-color)`): the tile's and the template card's. */
private val TileCardView.tintsFeatures: Boolean get() = isTile || config.type == MUSHROOM_TEMPLATE

/** `--feature-color`: the tile's [tileColor], or the template card's own color. */
internal fun TileCardView.featureColor(s: EntityState?): Int =
    if (config.type == MUSHROOM_TEMPLATE) templateTileColor ?: ctx.theme.stateInactiveColor else tileColor(s)

/** [c] as an `rgb_color` attribute: `[r, g, b]`. */
internal fun rgbList(c: Int): List<Int> = listOf(LightColor.red(c), LightColor.green(c), LightColor.blue(c))

/** A 2-column row under an inline feature so [bindFeatures] can hide the divider or row when children hide. */
internal class InlineFeaturePair(
    val line: LinearLayout,
    val left: View,
    val gutter: View,
    val rightWrap: FrameLayout,
    val right: View,
    val dividerW: Int,
    val gapPx: Float,
)

/** Has every trend graph in this view read the tile's exact top ([TrendGraphFeatureView.readOriginY]), as the tile lays out. */
internal fun View.readTrendGraphOrigins(card: View = this) {
    if (this is TrendGraphFeatureView) readOriginY(card) else if (this is android.view.ViewGroup) for (i in 0 until childCount) getChildAt(i).readTrendGraphOrigins(card)
}

/** What [buildFeatures] made: the card's column and any inline 2-column feature rows. */
internal class TileFeatureViews(
    val rootCol: LinearLayout,
    val inlinePairs: List<InlineFeaturePair>,
)
