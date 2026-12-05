/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Space
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import java.util.Locale
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.View.MeasureSpec
import android.widget.FrameLayout.LayoutParams
import dev.glassworks.engine.vitro.ui.CardSurface.Companion.withAlpha
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.MUSHROOM_TEMPLATE
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.LOCKED_GREEN
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.UNLOCKED_RED
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.featureFill
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.toggleFeatureIcon
import dev.glassworks.engine.vitro.ui.guardedRunnable

// The features hui-card-features draws under (or beside) a TileCardView's content, for the tile and Mushroom's
// template card: extensions of TileCardView, moved from TileCard.kt.

/** The card's [VitroCardContext] ([TileCardView.cardContext]), under the name the bodies here use. */
private val TileCardView.ctx: VitroCardContext get() = cardContext

/** [TileCardView.trackHandle], under the name the bodies here use. */
private fun TileCardView.track(unsub: () -> Unit) = trackHandle(unsub)

/** `CoverEntityFeature` and `FanEntityFeature` bits the features read. */
private const val COVER_OPEN = 1
private const val COVER_CLOSE = 2
private const val COVER_STOP = 8
private const val FAN_SET_SPEED = 1

/** View tag prefix naming the feature type a feature view was built for. */
private const val FEATURE_TAG = "tile-feature:"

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

/**
 * The views `hui-card-features` draws under [row] (or the first one beside it, `features_position: inline`) for the
 * card's `features` of [entityId]'s entity: the tile's, and Mushroom 5's template card's, which uses HA's own
 * features with its `color` as their `--feature-color`. [onInline] lays [row] out for a feature beside it.
 * Returns the column of [row] and the features, which [bindFeatures] keeps current.
 */
internal fun TileCardView.buildFeatures(row: LinearLayout, entityId: String?, pad: Int, vertical: Boolean, onInline: () -> Unit): TileFeatureViews {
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
                // hui-light-brightness-card-feature.ts: ha-control-slider keeps the value it was dropped on until the
                // light's state brings another, so it shows at once (and goes back if HA turns the call down). HA
                // makes brightness_pct round(pct * 255 / 100), Python's round: half to even. A light gone unavailable
                // meanwhile gets nothing, as HA's disabled slider sends nothing (defensive: the slider is disabled
                // then, but a bind can trail the store).
                val pct = (1f + frac * 99f).roundToInt().coerceIn(1, 100)
                if (ctx.store[entityId]?.state != "unavailable") {
                    val bri = Math.rint(pct * 255.0 / 100.0).toInt()
                    ctx.callOptimistic(ctx.proposed(entityId, "on", "brightness" to bri), "light", "turn_on",
                        JSONObject().put("entity_id", entityId).put("brightness_pct", pct))
                }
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
                // A disabled ha-control-button sends nothing. The buttons hold no value: they wait for the cover's
                // state (hui-cover-open-close-card-feature.ts).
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
                    COVER_OPEN -> CoverState.canOpen(s, HaRelease.has(HaChange.COVER_BUTTONS, ctx.haConfig()))
                    COVER_CLOSE -> CoverState.canClose(s)
                    else -> s.state != "unavailable"
                }
                b.view.isEnabled = enabled
                b.view.isClickable = enabled
                val iconName = when (b.bit) {
                    COVER_OPEN -> CoverState.openIcon(s, HaRelease.has(HaChange.COVER_BUTTONS, ctx.haConfig()))
                    COVER_CLOSE -> CoverState.closeIcon(s, HaRelease.has(HaChange.COVER_BUTTONS, ctx.haConfig()))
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
internal fun TileCardView.bindFeatures(features: TileFeatureViews, s: EntityState?) {
    features.brightnessSlider?.let { sb ->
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
private fun TileCardView.addExtraFeatures(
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
                                    // hui-mode-select-card-feature-base.ts `_valueChanged`: nothing for the mode it
                                    // has; otherwise `_currentValue` shows the tapped mode at once and goes back to
                                    // the old one if the call fails. A disabled (unavailable) select sends nothing.
                                    val st = ctx.store[entityId] ?: return@setOnClickListener
                                    if (st.state == mode || st.state == "unavailable") return@setOnClickListener
                                    ctx.callOptimistic(st.copy(state = mode), "climate", "set_hvac_mode", data().put("hvac_mode", mode))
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
                            group?.let { g -> if (g.narrow != narrow) { g.narrow = narrow; post(guardedRunnable("layout") { show() }) } }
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
                    // hui-fan-speed-card-feature.ts: ha-control-slider and ha-control-select keep the value they were
                    // set to until the fan's state brings another, so it shows at once. HA's set_percentage of 0
                    // turns the fan off.
                    ctx.callOptimistic(ctx.proposed(entityId, if (pct > 0.0) "on" else "off", "percentage" to v),
                        "fan", "set_percentage", data().put("percentage", v))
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
                            holder.width == 0 || !HaRelease.has(HaChange.FAN_SPEED_FIT, ctx.haConfig()) ||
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
                    // hui-cover-position-card-feature.ts: ha-control-slider keeps the dropped position until the
                    // cover reports another, so it shows at once. The state (opening, closing) is the cover's to say.
                    // Defensive: the slider is disabled while the entity is unavailable, but a bind can trail the store.
                    if (ctx.store[entityId]?.state == "unavailable") return@HaHorizontalSliderView
                    val pos = (frac * 100f).roundToInt().coerceIn(0, 100)
                    ctx.callOptimistic(ctx.proposed(entityId, null, "current_position" to pos),
                        "cover", "set_cover_position", data().put("position", pos))
                }
                rootCol.addView(slider, lp())
                featureBinders += { s ->
                    val pos = num(s, "current_position") ?: if (s?.state == "open") 100.0 else 0.0
                    slider.setValue(pos.toFloat() / 100f, active = pos > 0)
                    slider.isEnabled = s?.state != "unavailable"
                }
            }
            "light-color-temp" -> {
                val bar = HaColorTempBarView(ctx) { kelvin ->
                    // hui-light-color-temp-card-feature.ts: ha-control-slider keeps the dropped temperature until the
                    // light's state brings another, so it shows at once (turn_on lights it). `rgb_color` follows, as HA
                    // reports it for a white, so the tile's tint ([EntityState.lightTintColor]) isn't the old color.
                    // Defensive: the bar is disabled while the light is unavailable, but a bind can trail the store.
                    if (ctx.store[entityId]?.state == "unavailable") return@HaColorTempBarView
                    ctx.callOptimistic(ctx.proposed(entityId, "on", "color_temp_kelvin" to kelvin, "color_mode" to "color_temp",
                        "rgb_color" to rgbList(LightColor.kelvinToArgb(kelvin))),
                        "light", "turn_on", data().put("color_temp_kelvin", kelvin))
                }
                rootCol.addView(bar, lp())
                featureBinders += { s ->
                    val minK = num(s, "min_color_temp_kelvin")?.toInt() ?: HaColorTempBarView.DEFAULT_MIN_K
                    val maxK = num(s, "max_color_temp_kelvin")?.toInt() ?: HaColorTempBarView.DEFAULT_MAX_K
                    bar.bind(minK, maxK, num(s, "color_temp_kelvin")?.toInt(), s?.state == "on")
                    bar.isEnabled = s?.state != "unavailable"
                }
            }
            "media-player-volume-slider" -> {
                // HA's feature: the slider in the player's state color, then a 36 px mute button 12 px after it.
                val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("media_player"), haGeometry = true) { frac ->
                    // hui-media-player-volume-slider-card-feature.ts: ha-control-slider keeps the dropped volume until
                    // the player reports another, so it shows at once. The mute button below waits for the state.
                    // Defensive: the slider is disabled while the entity is unavailable, but a bind can trail the store.
                    if (ctx.store[entityId]?.state == "unavailable") return@HaHorizontalSliderView
                    val vol = (frac * 100f).roundToInt() / 100.0
                    ctx.callOptimistic(ctx.proposed(entityId, null, "volume_level" to vol),
                        "media_player", "volume_set", data().put("volume_level", vol))
                }
                val muteIcon = MdiIconView(ctx.context)
                val mute = FrameLayout(ctx.context).apply {
                    background = featureFill(ctx)
                    applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                    isClickable = true
                    contentDescription = HaText.ui("ui.card.media_player.volume_mute")
                    addView(muteIcon, LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
                    // common/media-player-mute-button.ts `toggleMediaPlayerMute`: a plain call; the icon waits for the
                    // player's state.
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
                    slider.isEnabled = s?.state != "unavailable"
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
                        // hui-toggle-card-feature.ts: ha-control-switch flips its own `checked` at once and keeps it
                        // until the state brings another. HA draws no toggle for a lock, so a lock's switch here
                        // never shows a result HA hasn't reported: it waits for the lock's state.
                        if (domain != "lock") paint(on)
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
                                // hui-light-color-favorites-card-feature.ts `_handleColorAction`: a plain call; the
                                // light's color follows its state.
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
                // hui-numeric-input-card-feature.ts: ha-control-slider and ha-control-number-buttons keep the value
                // they were set to until the entity reports another, so it shows at once.
                fun setValue(v: Double) {
                    ctx.callOptimistic(ctx.proposed(entityId, EntityRowControls.jsNumberText(v)),
                        domain, "set_value", data().put("value", if (v % 1.0 == 0.0) v.toLong() else v))
                }
                if (featureConfig(type)?.optString("style") == "slider" && !isCounter) {
                    val slider = HaHorizontalSliderView(ctx, ctx.theme.primaryColor) { frac ->
                        val st = ctx.store[entityId]
                        // Defensive: the slider is disabled while the entity is unavailable, but a bind can trail the store.
                        if (st?.state == "unavailable") return@HaHorizontalSliderView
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
                        slider.isEnabled = s?.state != "unavailable"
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
private fun TileCardView.iconOr(preferred: String, fallback: String): String {
    val key = preferred.removePrefix("mdi:")
    return if (key != "home" && MdiIcons.pathDataFor(preferred) == MdiIcons.pathDataFor("home")) fallback else preferred
}

private fun TileCardView.hvacModeColor(mode: String): Int = when (mode) {
    "heat" -> HVAC_HEAT
    "cool" -> HVAC_COOL
    "off" -> HVAC_OFF
    "dry" -> HVAC_DRY
    "fan_only" -> ctx.theme.activeColor("fan")
    else -> ctx.theme.primaryColor
}

private fun TileCardView.formatTemp(t: Double, unit: String): String =
    "${HaDisplay.formatFixed(t, if (t % 1.0 == 0.0) 0 else 1)} $unit"

/** The features take the card's color (`--feature-color: var(--tile-color)`): the tile's and the template card's. */
private val TileCardView.tintsFeatures: Boolean get() = isTile || config.type == MUSHROOM_TEMPLATE

/** `--feature-color`: the tile's [tileColor], or the template card's own color. */
internal fun TileCardView.featureColor(s: EntityState?): Int =
    if (config.type == MUSHROOM_TEMPLATE) templateTileColor ?: ctx.theme.stateInactiveColor else tileColor(s)

/** HA's select dropdown: a popup with every option; picking one calls `select.select_option`. */
private fun TileCardView.showSelectMenu(anchor: View, entityId: String) {
    val opts = (ctx.store[entityId]?.attributes?.get("options") as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
    if (opts.isEmpty()) return
    val menu = PopupMenu(ctx.context, anchor)
    opts.forEachIndexed { i, opt -> menu.menu.add(0, i, i, opt) }
    menu.setOnMenuItemClickListener { item ->
        val opt = opts.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
        // hui-select-options-card-feature.ts on hui-mode-select-card-feature-base.ts `_valueChanged`: nothing for the
        // option it has or one no longer offered; otherwise `_currentValue` shows the picked one at once and goes back
        // if the call fails. `input_select.select_option` for an input_select, `select.select_option` for a select.
        val st = ctx.store[entityId] ?: return@setOnMenuItemClickListener true
        val now = (st.attributes["options"] as? List<*>)?.map { it?.toString() }.orEmpty()
        if (opt == st.state || opt !in now) return@setOnMenuItemClickListener true
        ctx.callOptimistic(st.copy(state = opt), entityId.substringBefore('.'), "select_option",
            JSONObject().put("entity_id", entityId).put("option", opt))
        true
    }
    menu.show()
}

/** [c] as an `rgb_color` attribute: `[r, g, b]`. */
internal fun rgbList(c: Int): List<Int> = listOf(LightColor.red(c), LightColor.green(c), LightColor.blue(c))

/** What [buildFeatures] made: the card's column, and the features [bindFeatures] keeps current itself. */
internal class TileFeatureViews(
    val rootCol: LinearLayout,
    val brightnessSlider: HaHorizontalSliderView?,
    val selectBox: TextView?,
    val selectArrow: MdiIconView?,
)
