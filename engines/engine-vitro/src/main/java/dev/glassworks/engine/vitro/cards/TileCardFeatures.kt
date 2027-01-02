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
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.MUSHROOM_TEMPLATE
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.featureFill
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.toggleFeatureIcon
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.filledErrorCard
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import kotlin.math.roundToInt

// The features `hui-card-features` draws under (or beside) a TileCardView's content, for the tile and Mushroom's
// template card. Mode/command features live in TileCardModeFeatures.kt; numeric/temperature/fan features in
// TileCardNumericFeatures.kt; shared controls & tables in TileFeatureControls.kt and TileFeatures.kt.

private val TileCardView.ctx: VitroCardContext get() = cardContext

internal const val FEATURE_HEIGHT_CSS = 42f
internal const val FEATURE_BOTTOM_PAD_CSS = 12f
internal const val FEATURE_SIDE_PAD_CSS = 12f
private const val COVER_BUTTON_GAP_CSS = 12f

/** `CoverEntityFeature` bits read by `cover-open-close`. */
private const val COVER_OPEN = 1
private const val COVER_CLOSE = 2
private const val COVER_STOP = 8

/** View tag prefix naming the feature type a feature view was built for. */
private const val FEATURE_TAG = "tile-feature:"

/**
 * The only domains hui-toggle-card-feature draws for (`supportsToggleCardFeatureFromState`, the same in HA 2026.10 to
 * 2026.12). A lock, a cover, a valve or any other entity gets nothing there: a tap on it could open a door.
 */
private val TOGGLE_FEATURE_DOMAINS = setOf("switch", "input_boolean", "light", "fan", "siren", "automation")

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
    val rootCol = FeatureColumn(ctx.context, row).apply {
        keepsInfoHeight = isTile
        addView(row, LinearLayout.LayoutParams(MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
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

    val inline = !vertical && config.raw.text("features_position") == "inline"
    val fixedHeight = ctx.cardLayout == "grid" && config.raw.optJSONObject("grid_options")?.opt("rows") != "auto"
    val inlinePairs = addFeatureRows(ctx, rootCol, row, built, inline, fixedHeight) { slot ->
        onInline()
        inlineFeatures = slot
    }
    val views = TileFeatureViews(rootCol, inlinePairs)
    if (built.any { it is TileLightColor || it is CoverTiltPositionSlider || (isTile && (it is CoverRow || it is ForecastFeatureView)) }) featureTracks = views
    // Both a tile and a Mushroom template host this column. A CSS answer is not a new HA state.
    if (entityId != null && featureBinders.isNotEmpty()) ctx.onColors(rootCol) { repaintFeatures(ctx.store[entityId]) }
    refreshFeatureLayout = rootCol::syncRows
    return views
}

/** A control that keeps a choice locally until HA answers must distinguish a repaint from a state update. */
internal class PendingFeature(val bind: (EntityState?, colorsOnly: Boolean) -> Unit) : (EntityState?) -> Unit {
    override fun invoke(state: EntityState?) = bind(state, false)
}

internal fun TileCardView.repaintFeatures(state: EntityState?) {
    if (state == null) return
    featureBinders.forEach { if (it is PendingFeature) it.bind(state, true) else it(state) }
}

/** Keeps [features] ([buildFeatures]) current with [s], the entity's state. */
internal fun TileCardView.bindFeatures(features: TileFeatureViews, s: EntityState?) {
    featureBinders.forEach { it(s) }
    features.rootCol.syncRows()
}

/** Snap from the final column origin, after the tile aligns its content. */
internal fun TileCardView.layoutFeatureTracks(features: TileFeatureViews) {
    val container = features.rootCol
    if (container.childCount < 2) return
    val margin = FEATURE_SIDE_PAD_CSS.toDouble() * ctx.dp + containerMarginPx
    val cardWidth = ExactOrigin.exactWidthOf(this) ?: width.toFloat()
    val (moreLeft, moreRight) = borderEndsPastTopPx
    val inset = paddingLeft + margin + moreLeft
    val start = trackOrigin() + inset - container.left
    val track = (cardWidth - paddingRight - margin - moreRight - inset).coerceAtLeast(0.0)
    for (i in 1 until container.childCount) {
        val row = container.getChildAt(i)
        if (row.visibility == GONE || (row !is TileLightColor && row !is CoverTiltPositionSlider && row !is CoverRow && row !is ForecastFeatureView)) continue
        val origin = row.snapTrack(start, track)
        when (row) {
            is CoverRow -> row.layoutButtons(origin, track)
            is TileLightColor -> row.layoutAxes(origin, track)
            is CoverTiltPositionSlider -> row.setTrack(origin, track)
            is ForecastFeatureView -> row.setTrack(origin, track)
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
    val share = ((track - gapPx) / 2).coerceAtLeast(0.0)
    val rtl = pageRtl(line)
    val x = line.snapTrack(start, track)
    if (left is TileLightColor && left.visibility != GONE) {
        val slot = leftWrap.snapTrack(if (rtl) x + track - share else x, share)
        left.layoutAxes(left.snapTrack(slot, share), share)
    }
    if (right is TileLightColor && right.visibility != GONE) {
        val span = (share - dividerW).coerceAtLeast(0.0)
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
        "area-controls" -> View(ctx.context).apply { visibility = GONE }
        "bar-gauge" -> buildBarGaugeFeature(cfg)
        "button" -> buildButtonFeature(cfg, entityId)
        "counter-actions" -> buildCounterActionsFeature(cfg, entityId)
        "date-set" -> buildDateSetFeature(entityId)
        "timer-actions" -> buildTimerActionsFeature(cfg, entityId)
        "time-set" -> if (HaRelease.has(HaChange.TILE_TIME_SET, ctx.haConfig())) buildTimeSet(cfg, entityId) else null
        "timer-progress" -> if (HaRelease.has(HaChange.TILE_TIMER_PROGRESS, ctx.haConfig())) buildTimerProgress() else null
        "timer-presets" -> buildTimerPresetsFeature(cfg, entityId)
        "update-actions" -> buildUpdateActionsFeature(cfg, entityId)
        "lawn-mower-commands" -> buildLawnMowerCommandsFeature(cfg, entityId)
        "light-color-favorites" -> buildLightColorFavoritesFeature(entityId)
        "light-effect" -> buildLightEffectFeature(cfg, entityId)
        "lock-commands" -> buildLockCommandsFeature(entityId)
        "lock-open-door" -> buildLockOpenDoorFeature(entityId)
        "media-player-source" -> buildMediaPlayerSourceFeature(cfg, entityId)
        "media-player-sound-mode" -> buildMediaPlayerSoundModeFeature(cfg, entityId)
        "media-player-volume-buttons" -> buildMediaPlayerVolumeButtonsFeature(cfg, entityId)
        "select-options" -> buildSelectOptionsFeature(cfg, entityId)
        "numeric-input" -> buildNumericInputFeature(cfg, entityId)
        "fan-speed" -> buildFanSpeedFeature(cfg, entityId)
        "fan-direction" -> buildFanDirectionFeature(entityId)
        "fan-oscillate" -> buildFanOscillateFeature(entityId)
        "fan-preset-modes" -> buildFanPresetModesFeature(cfg, entityId)
        "cover-tilt" -> buildCoverTiltFeature(entityId)
        "cover-tilt-position" -> buildCoverTiltPositionFeature(entityId)
        "cover-position-favorite" -> buildCoverPositionFavoriteFeature(entityId)
        "cover-tilt-favorite" -> buildCoverTiltFavoriteFeature(entityId)
        "valve-open-close" -> buildValveOpenCloseFeature(entityId)
        "valve-position" -> buildValvePositionFeature(entityId)
        "valve-position-favorite" -> buildValvePositionFavoriteFeature(entityId)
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
        "temperature-forecast" -> TileTemperatureForecastFeatureView(ctx, cfg, entityId).also { v ->
            featureResets += { v.reset() }
            featureBinders += { s -> v.bind(s) }
        }
        "precipitation-forecast" -> TilePrecipitationForecastFeatureView(ctx, cfg, entityId).also { v ->
            featureResets += { v.reset() }
            featureBinders += { s -> v.bind(s) }
        }
        "light-brightness" -> {
            // HA's brightness feature is a 1..100 slider of brightness_pct.
            fun setBrightness(pct: Int) {
                val light = ctx.store[entityId] ?: return
                if (light.state == "unavailable") return
                val bri = Math.rint(pct * 255.0 / 100.0).toInt()
                ctx.callOptimistic(
                    ctx.proposed(entityId, "on", "brightness" to bri),
                    "light",
                    "turn_on",
                    data().put("brightness_pct", pct),
                )
            }
            val sb = HaHorizontalSliderView(ctx, ctx.theme.activeColor("light"), haGeometry = true) { frac ->
                setBrightness((1f + frac * 99f).roundToInt().coerceIn(1, 100))
            }
            var lastBrightness: Int? = null
            fun bindBrightness(s: EntityState?) {
                // HA draws the feature only for a light that can dim (supportsLightBrightnessCardFeature); without
                // it the info row takes the whole card, centred.
                sb.visibility = if (s != null && s.domain == "light" && lightSupportsBrightness(s)) VISIBLE else GONE
                // HA's feature color: the tile's (`--feature-color: var(--tile-color)`).
                val color = if (tintsFeatures) featureColor(s) else s?.lightTintColor() ?: ctx.theme.activeColor("light")
                sb.setAccentColor(color)
                sb.inactiveColor = when {
                    isTile -> color
                    s?.state == "unavailable" -> ctx.theme.disabledTextColor
                    else -> ctx.theme.stateInactiveColor
                }
                val on = s?.isActive == true
                // HA's `.disabled=${stateObj.state === UNAVAILABLE}`: no drag, nothing sent.
                sb.isEnabled = s?.state != "unavailable"
                sb.contentDescription = HaText.ui("ui.card.light.brightness")
                val reported = (s?.attributes?.get("brightness") as? Number)?.toInt()?.takeIf { it in 0..255 }
                if (on && reported != null) lastBrightness = reported
                // Only a local flip from off may borrow the previous level while HA answers.
                val bri = reported ?: lastBrightness?.takeIf { on && ctx.store.delivered(entityId)?.state == "off" }
                val hideMissing = haHas(HaChange.SLIDER_UNKNOWN_VALUE)
                sb.showHandle = on && (bri != null || !hideMissing)
                val pct = bri?.let { brightnessPercent(it).toDouble() }
                    ?: if (hideMissing) null else 1.0
                sb.scale = SliderScale(1.0, 100.0, 1.0, "%", pct, firstIndex = 1) { setBrightness(it.roundToInt()) }
                sb.setValue(bri?.let(::brightnessFraction) ?: 0f, active = bri != null || sb.showHandle)
            }
            featureBinders += ::bindBrightness
            // An equal snapshot can confirm a local turn-on without delivering a normal state change.
            renewingSubscription {
                ctx.store.subscribeEqualSnapshot(entityId) { state ->
                    if (state?.state == "on" && state.attributes["brightness"] == null) {
                        ctx.main.post { bindBrightness(ctx.store[entityId]) }
                    }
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
                    featureRipple(ctx)
                    contentDescription = HaText.ui(label)
                    addView(icon, LinearLayout.LayoutParams(size, size))
                    setGuardedClickListener { v -> if (v.isEnabled) ctx.callService("cover", service, data(), null) }
                    ActionGestures.guardTap(this)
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
                        COVER_OPEN -> CoverState.canOpen(state, modern, HaRelease.has(HaChange.COVER_OPEN_NO_STOP, ctx.haConfig()))
                        COVER_CLOSE -> CoverState.canClose(state)
                        else -> state.state != "unavailable"
                    }
                    b.view.isEnabled = enabled
                    b.view.isClickable = enabled
                    (b.view.background as GradientDrawable).setColor(inkOpacity(ctx.featureDisabled, 0.2f))
                    val color = if (enabled) ctx.primaryInk else ctx.featureDisabledText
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
            if (!HaRelease.has(HaChange.LIGHT_COLOR_FEATURE, ctx.haConfig())) {
                filledErrorCard(ctx)
            } else {
                val columns = if (ctx.cardLayout == "grid") HaGridSize.of(config, ctx.store[entityId]).columns ?: 12 else 12
                TileLightColor(ctx, entityId, cfg.nullishText("controls") ?: "hue", columns).also { featureBinders += it::bind }
            }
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
                    bar.bind(
                        minK, maxK, num(s, "color_temp_kelvin")?.roundToInt(), HaStateActive.of(s), s.state == "unavailable",
                        dimInactive = haHas(HaChange.LIGHT_COLOR_TEMP_INACTIVE_DIM),
                    )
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
            val mute = ButtonGroup(ctx, guardTap = true, absorbDisabled = true)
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
                                ctx.store[entityId]?.takeIf { it.state != "unavailable" && supports(it, MEDIA_VOLUME_MUTE) }?.let { cur ->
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
            // HA's features box keeps its padding round a feature that draws nothing ([bindFeatures]).
            if (domain !in TOGGLE_FEATURE_DOMAINS) return View(ctx.context).apply { visibility = GONE }
            val knob = FrameLayout(ctx.context).apply {
                background = ctx.featureKnobShape()
            }
            // ha-control-switch's `.switch` is a flex row: off on the right in a right-to-left page, and the checked
            // knob's `translateX(-100%)` (`:dir(rtl)`) puts on on the left (#3104).
            val track = ctx.featureShape()
            var switchChecked = false
            val bar = object : MirrorFrameLayout(ctx.context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    knob.layoutParams.width = MeasureSpec.getSize(widthMeasureSpec) / 2
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                }
            }.apply {
                background = track
                isClickable = true
                isFocusable = true
                featureRipple(ctx)
                contentDescription = HaText.ui("ui.card.common.toggle")
                VitroAccess.role(this, A11yRole.SWITCH) { switchChecked }
            }
            val knobIcon = MdiIconView(ctx.context)
            knob.addView(knobIcon, LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
            bar.addView(knob, LayoutParams(0, MATCH_PARENT))
            val explicitGroup = ButtonGroup(ctx, guardTap = true, absorbDisabled = true, solidActive = true)
            val holder = FrameLayout(ctx.context).apply {
                addView(bar, LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(explicitGroup, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }
            var cancelSwitchGesture: () -> Unit = {}
            var toggleGen = 0
            var detached = false
            var settle: Runnable? = null
            var lastBound: EntityState? = null
            fun cancelSettle() {
                settle?.let { ctx.main.removeCallbacks(it) }
                settle = null
            }
            fun tint(on: Boolean, st: EntityState?) {
                val color = when {
                    tintsFeatures -> featureColor(st)
                    on -> st?.lightTintColor() ?: ctx.theme.activeColor(domain)
                    else -> ctx.theme.stateInactiveColor
                }
                track.setColor(inkOpacity(color, 0.2f))
                (knob.background as GradientDrawable).setColor(color)
            }
            fun paint(on: Boolean) {
                switchChecked = on
                val st = ctx.store[entityId]
                tint(on, st)
                (knob.layoutParams as LayoutParams).gravity = if (on) Gravity.END else Gravity.START
                knob.requestLayout()
                knobIcon.setIcon(toggleFeatureIcon(domain, on), Color.WHITE)
                val disabled = st?.state == "unavailable"
                if (disabled) cancelSwitchGesture()
                bar.alpha = if (disabled) 0.5f else 1f
                bar.isEnabled = !disabled
                // Stay clickable while disabled so touches don't fall through to the tile behind it (#3851).
                bar.isClickable = true
            }
            fun send(on: Boolean) {
                val cur = ctx.store[entityId]
                if (cur == null || cur.state == "unavailable") return
                val gen = ++toggleGen
                cancelSettle()
                if (!isExplicitToggle(cur)) paint(on)
                ctx.callServiceThen(domain, if (on) "turn_on" else "turn_off", data(), null) { ok ->
                    ctx.main.post {
                        if (detached || gen != toggleGen) return@post
                        val latest = ctx.store[entityId] ?: return@post
                        if (isExplicitToggle(latest)) return@post
                        if (!ok) {
                            paint(latest.isActive)
                        } else if (latest === cur) {
                            val revert = Runnable {
                                settle = null
                                if (detached || gen != toggleGen) return@Runnable
                                ctx.store[entityId]?.let { live -> if (!isExplicitToggle(live)) paint(live.isActive) }
                            }
                            settle = revert
                            ctx.main.postDelayed(revert, VitroCardContext.OPTIMISTIC_SETTLE_MS)
                        }
                    }
                }
            }
            bar.setGuardedClickListener { send(!switchChecked) }
            cancelSwitchGesture = installControlSwitchGestures(bar, ctx.dp, vertical = false, reversed = false, tapToken = { switchChecked }, onSwipe = ::send)
            installControlSwitchKeys(bar, vertical = false, reversed = false, arrows = false, isChecked = { switchChecked }, onDirectional = ::send)
            renewingSubscription {
                detached = false
                ({
                    detached = true
                    toggleGen++
                    cancelSettle()
                    cancelSwitchGesture()
                })
            }
            featureBinders += PendingFeature { s, colorsOnly ->
                if (colorsOnly && bar.visibility == VISIBLE) {
                    tint(switchChecked, s)
                    return@PendingFeature
                }
                if (!colorsOnly && s !== lastBound) {
                    lastBound = s
                    toggleGen++
                    cancelSettle()
                }
                holder.visibility = if (s != null) VISIBLE else GONE
                val explicit = s != null && isExplicitToggle(s)
                if (explicit) cancelSwitchGesture()
                bar.visibility = if (explicit) GONE else VISIBLE
                explicitGroup.visibility = if (explicit) VISIBLE else GONE
                if (s != null && explicit) {
                    val onColor = if (tintsFeatures) featureColor(s) else s.lightTintColor() ?: ctx.theme.activeColor(domain)
                    val offColor = HaStateColor.of(ctx, s, "off") ?: ctx.theme.stateInactiveColor
                    val disabled = s.state == "unavailable"
                    explicitGroup.bind(
                        listOf(
                            GroupButton(
                                key = "off",
                                icon = toggleFeatureIcon(domain, false),
                                label = HaText.ui("ui.card.common.turn_off"),
                                disabled = disabled,
                                activeColor = offColor.takeIf { s.state == "off" },
                            ) { send(false) },
                            GroupButton(
                                key = "on",
                                icon = toggleFeatureIcon(domain, true),
                                label = HaText.ui("ui.card.common.turn_on"),
                                disabled = disabled,
                                activeColor = onColor.takeIf { s.state == "on" },
                            ) { send(true) },
                        ),
                    )
                } else {
                    paint(s?.isActive == true)
                }
            }
            holder
        }
        "media-player-playback" -> {
            val controls = cfg.configuredStringList("controls")?.filter { it in MEDIA_CONTROL_FEATURES }
            val hideDisabled = cfg.optBoolean("hide_disabled_controls") == true
            val group = ButtonGroup(ctx, guardTap = true, absorbDisabled = true, forWidth = ::playbackForWidth)
            featureBinders += { s ->
                val supported = s != null && s.domain == "media_player"
                group.visibility = if (supported) VISIBLE else GONE
                if (s != null && supported) {
                    var buttons = (controls ?: defaultMediaControls(s))
                        .filter { c -> MEDIA_CONTROL_FEATURES.getValue(c).any { supports(s, it) } }
                        .map { c -> c to mediaPlaybackButton(s, c) }
                    if (hideDisabled) buttons = buttons.filter { (_, b) -> !b.disabled }
                    group.bind(
                        buttons.map { (c, b) ->
                            GroupButton(b.key, b.icon, mediaControlLabel(b.key), b.disabled) {
                                val cur = ctx.store[entityId]
                                if (cur != null && cur.domain == "media_player" &&
                                    MEDIA_CONTROL_FEATURES.getValue(c).any { supports(cur, it) } &&
                                    mediaPlaybackButton(cur, c).let { it.key == b.key && !it.disabled }
                                ) when (b.key) {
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
        "vacuum-commands" -> {
            val commands = cfg.configuredStringList("commands")?.filter { it in VACUUM_COMMAND_FEATURES }
                ?: VACUUM_DEFAULT_COMMANDS
            val group = ButtonGroup(ctx, guardTap = true, absorbDisabled = true)
            featureBinders += { s ->
                fun supportsCommand(st: EntityState, cmd: String) = VACUUM_COMMAND_FEATURES.getValue(cmd).any { supports(st, it) }
                val supported = s != null && s.domain == "vacuum" && VACUUM_COMMAND_FEATURES.keys.any { supportsCommand(s, it) }
                group.visibility = if (supported) VISIBLE else GONE
                if (s != null && supported) {
                    group.bind(
                        commands.filter { supportsCommand(s, it) }.map { cmd ->
                            val b = vacuumButton(s, cmd)
                            GroupButton(cmd, b.icon, b.label, b.disabled || s.state == "unavailable") {
                                val now = ctx.store[entityId]
                                if (now != null && now.domain == "vacuum" && now.state != "unavailable" && supportsCommand(now, cmd) &&
                                    vacuumButton(now, cmd).let { it.service == b.service && !it.disabled }
                                ) ctx.callService("vacuum", b.service, data(), null)
                            }
                        },
                    )
                }
            }
            group
        }
        else -> featureHost.buildClimateFeature(type, cfg, entityId)
    }
}

/** The features take the card's color (`--feature-color: var(--tile-color)`): the tile's and the template card's. */
private val TileCardView.tintsFeatures: Boolean get() = isTile || config.type == MUSHROOM_TEMPLATE

/** `--feature-color`: the tile's [tileColor], or the template card's own color. */
internal fun TileCardView.featureColor(s: EntityState?): Int =
    if (config.type == MUSHROOM_TEMPLATE) templateTileColor ?: ctx.theme.stateInactiveColor else tileColor(s)

/** [c] as an `rgb_color` attribute: `[r, g, b]`. */
internal fun rgbList(c: Int): List<Int> = listOf(LightColor.red(c), LightColor.green(c), LightColor.blue(c))
