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
 * HA 2026's other inline tile features (frontend 20261125.1's `hui-*-card-feature.ts`): `climate-hvac-modes`,
 * `target-temperature`, `fan-speed`, `cover-position`, `light-color-temp`, `media-player-volume-slider`, `toggle`,
 * `media-player-playback`, `light-color-favorites`, `numeric-input` and `vacuum-commands`, in the order the card lists
 * them. A feature the entity doesn't support (HA's `supports…CardFeature`) draws nothing.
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

    val domain = entityId.substringBefore('.')

    for (type in featureTypes.distinct()) {
        val before = rootCol.childCount
        when (type) {
            "climate-hvac-modes" -> {
                // hui-climate-hvac-modes-card-feature (HuiModeSelectCardFeatureBase, `style: icons`, its default): for a
                // climate, an ha-control-select of its hvac_modes in HA's order reversed (off first), or the card's
                // `hvac_modes` that it has, in the card's order (filterModes); each option its mode icon, named by the
                // mode's state name. `--control-select-color` is the climate's state color; disabled while unavailable.
                val configured = featureConfig(type)?.optJSONArray("hvac_modes")
                    ?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }
                val select = HaControlSelect(ctx)
                rootCol.addView(select, lp())
                var shownModes: List<String>? = null
                var bind: (EntityState?) -> Unit = {}
                bind = { s ->
                    val supported = s != null && s.domain == "climate"
                    select.visibility = if (supported) VISIBLE else GONE
                    if (s != null && supported) {
                        val modes = hvacModeOptions(s, configured)
                        if (modes != shownModes) {
                            shownModes = modes
                            select.setOptions(modes.map { mode ->
                                HaControlSelect.Option(mode, hvacModeIcon(mode), null, HaDisplay.stateLabel(s.copy(state = mode)) ?: mode) { v ->
                                    val cur = ctx.store[entityId] ?: return@Option
                                    // `_valueChanged`: nothing for the mode it's in; otherwise `_currentValue` shows the
                                    // tapped mode at once and goes back to the old one if the call fails (the shared
                                    // optimistic write). A disabled (unavailable) select sends nothing.
                                    if (v == cur.state || cur.state == "unavailable") return@Option
                                    ctx.callOptimistic(cur.copy(state = v), "climate", "set_hvac_mode", data().put("hvac_mode", v))
                                }
                            })
                        }
                        select.bind(s.state, HaStateColor.of(ctx, s) ?: featureColor(s), s.state == "unavailable", background = disabledColor(ctx))
                    }
                }
                featureBinders += { s -> bind(s) }
            }
            "target-temperature" -> {
                // hui-target-temperature-card-feature, `style: buttons` (its default): for a climate that supports a
                // target or a range, or a water heater with a target. With a target (and available), one
                // ha-control-number-buttons; else with both ends of a range, two in an ha-control-button-group (12 px
                // apart), each kept on its side of the other; else one with no value, disabled while unavailable.
                // Each is the value centered across its whole width (the step's decimals, then the unit, which goes at
                // 100 px or less) on the feature fill, with 35 px − and + over its ends, each at 40% and inert at its
                // limit. A press shows the new value at once and is sent a second after the last one (HA's debounce).
                val unit = ThermostatCardView.temperatureUnit(ctx)
                // HA's `_targetTemperature`: what the buttons show, kept from the entity while no change waits.
                var targets = ClimateTargets(null, null, null)
                var waiting = false
                var lastTarget: ClimateHandle? = null
                var show: () -> Unit = {}
                fun supportsTarget(st: EntityState) = (st.domain == "climate" || st.domain == "water_heater") && supports(st, CLIMATE_TARGET_TEMPERATURE)
                fun supportsRange(st: EntityState) = st.domain == "climate" && supports(st, CLIMATE_TARGET_TEMPERATURE_RANGE)
                fun sync(st: EntityState?) {
                    val a = st?.attributes.orEmpty()
                    fun n(key: String) = (a[key] as? Number)?.toDouble()
                    targets = ClimateTargets(n("temperature"), n("target_temp_low"), n("target_temp_high"))
                }
                val send = Runnable {
                    waiting = false
                    val st = ctx.store[entityId] ?: return@Runnable
                    val t = targets
                    if (lastTarget != null) {
                        val lo = t.low ?: return@Runnable
                        val hi = t.high ?: return@Runnable
                        ctx.callOptimistic(ClimateTargets.withRange(st, lo, hi), st.domain, "set_temperature", ClimateTargets.rangeData(entityId, lo, hi))
                    } else {
                        val v = t.value ?: return@Runnable
                        ctx.callOptimistic(ClimateTargets.withValue(st, v), st.domain, "set_temperature", data().put("temperature", v))
                    }
                }
                /** One ha-control-number-buttons: its value, its − and +, and whether it's narrow enough to drop the unit. */
                class NumberButtons(val root: FrameLayout, val value: TextView, val minus: FrameLayout, val plus: FrameLayout) {
                    var narrow = false
                }
                fun press(handle: ClimateHandle?, sign: Int) {
                    val st = ctx.store[entityId] ?: return
                    if (st.state == "unavailable") return
                    val step = ClimateTargets.stepOf(st.attributes, unit)
                    val min = num(st, "min_temp")
                    val max = num(st, "max_temp")
                    val t = targets
                    val (cur, lo, hi) = when (handle) {
                        null -> Triple(t.value, min, max)
                        ClimateHandle.LOW -> Triple(t.low, min, listOfNotNull(max, t.high).minOrNull())
                        ClimateHandle.HIGH -> Triple(t.high, listOfNotNull(min, t.low).maxOrNull(), max)
                    }
                    // No value (the empty buttons HA draws without one, live unless unavailable): HA's buttons step from
                    // 0 there and would send that as the target; Vitro sends nothing, on purpose.
                    val c = cur ?: return
                    // ha-control-number-buttons' `_boundedValue`: snapped to the step, then within its limits.
                    var next = ClimateTargets.roundToStep(Math.round((c + sign * step) / step) * step, step)
                    lo?.let { next = maxOf(next, it) }
                    hi?.let { next = minOf(next, it) }
                    if (next == c) return
                    targets = when (handle) {
                        null -> t.copy(value = next)
                        ClimateHandle.LOW -> t.copy(low = next)
                        ClimateHandle.HIGH -> t.copy(high = next)
                    }
                    lastTarget = handle
                    waiting = true
                    show()
                    ctx.main.removeCallbacks(send)
                    ctx.main.postDelayed(send, TARGET_TEMPERATURE_DEBOUNCE_MS)
                }
                fun numberButtons(handle: ClimateHandle?): NumberButtons {
                    val value = textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
                        gravity = Gravity.CENTER
                        fontFeatureSettings = "tnum"
                        maxLines = 1
                    }
                    fun stepButton(iconName: String, sign: Int) = FrameLayout(ctx.context).apply {
                        isClickable = true
                        isFocusable = true
                        applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                        // HA's `<button>`, named `ui.components.number-buttons.*`.
                        contentDescription = if (sign > 0) HaText.ui("ui.components.number-buttons.increment")
                            else HaText.ui("ui.components.number-buttons.decrement")
                        VitroAccess.role(this, A11yRole.BUTTON)
                        addView(MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) },
                            FrameLayout.LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.CENTER))
                        setOnClickListener { v -> if (v.isEnabled) press(handle, sign) }
                    }
                    var group: NumberButtons? = null
                    val root = object : FrameLayout(ctx.context) {
                        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                            super.onSizeChanged(w, h, oldw, oldh)
                            val narrow = w <= ctx.px(100f)
                            group?.let { g -> if (g.narrow != narrow) { g.narrow = narrow; post { show() } } }
                        }
                    }.apply { background = featureFill(ctx) }
                    root.addView(value, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    val minus = stepButton("mdi:minus", -1)
                    val plus = stepButton("mdi:plus", 1)
                    root.addView(minus, FrameLayout.LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.START))
                    root.addView(plus, FrameLayout.LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.END))
                    return NumberButtons(root, value, minus, plus).also { group = it }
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
                val disabledFg = disabledColor(ctx)
                show = {
                    val st = ctx.store[entityId]
                    val supported = st != null && (supportsTarget(st) || supportsRange(st))
                    holder.visibility = if (supported) VISIBLE else GONE
                    if (st != null && supported) {
                        val t = targets
                        val unavailable = st.state == "unavailable"
                        val digits = ClimateTargets.decimalsOf(ClimateTargets.stepOf(st.attributes, unit))
                        val min = num(st, "min_temp")
                        val max = num(st, "max_temp")
                        val asSingle = supportsTarget(st) && t.value != null && !unavailable
                        val asRange = !asSingle && supportsRange(st) && t.low != null && t.high != null && !unavailable
                        single.root.visibility = if (asRange) GONE else VISIBLE
                        rangeRow.visibility = if (asRange) VISIBLE else GONE
                        // ha-control-number-buttons: the number, then `blankBeforeUnit` and the unit (none at 100 px or
                        // less), nothing for no value; `--disabled-color` while disabled; a button at its limit at 40%.
                        // The spin button's name: `formatEntityAttributeName` of the target it sets.
                        fun fill(g: NumberButtons, v: Double?, attribute: String, lo: Double?, hi: Double?, disabled: Boolean) {
                            val name = HaDisplay.attributeName(st, attribute)
                            val number = v?.let { HaDisplay.formatFixed(it, digits) }
                            val unitPart = "${HaFormat.blankBeforeUnit(unit)}$unit"
                            g.value.setTextIfChanged((number ?: "") + if (g.narrow) "" else unitPart)
                            g.value.contentDescription = number?.let { "$name, $it$unitPart" } ?: name
                            val fg = if (disabled) disabledFg else ctx.theme.primaryTextColor
                            g.value.setTextColor(underNumberFill(ctx, fg))
                            val at = v ?: 0.0
                            for ((button, off) in listOf(g.minus to (disabled || (lo != null && at <= lo)), g.plus to (disabled || (hi != null && at >= hi)))) {
                                button.alpha = if (off) 0.4f else 1f
                                button.isEnabled = !off
                                button.isClickable = !off
                                (button.getChildAt(0) as? MdiIconView)?.tintColor = fg
                            }
                        }
                        when {
                            asSingle -> fill(single, t.value, "temperature", min, max, false)
                            asRange -> {
                                fill(low, t.low, "target_temp_low", min, listOfNotNull(max, t.high).minOrNull(), false)
                                fill(high, t.high, "target_temp_high", listOfNotNull(min, t.low).maxOrNull(), max, false)
                            }
                            // HA's last branch: no value, no limits.
                            else -> fill(single, null, "temperature", null, null, unavailable)
                        }
                    }
                }
                featureBinders += { s ->
                    if (!waiting) sync(s)
                    show()
                }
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
                // hui-cover-position-card-feature: for a cover that can set its position, an ha-control-slider,
                // `inverted` and `show-handle`, of current_position (0 while the cover isn't active): its bar, from the
                // left, is the part the cover still covers. Bar and 20% track in the card's `color`, else the cover's
                // state color, a closed cover's being its open color (`--state-cover-inactive-color`). Disabled while
                // unavailable.
                val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("cover"), haGeometry = true, inverted = true) { frac ->
                    // A cover gone unavailable during the drag gets nothing, as HA's disabled slider sends nothing.
                    val cur = ctx.store[entityId]
                    if (cur == null || cur.state == "unavailable") return@HaHorizontalSliderView
                    val pos = (frac * 100f).roundToInt().coerceIn(0, 100)
                    // ha-control-slider keeps the dropped position until the cover reports another, so it shows at once.
                    // The binder shows current_position only while the cover is active (HA's stateActive), so a drop on
                    // a closed cover also proposes it `opening`: otherwise the proposal would draw 0 again. HA's next
                    // state wins either way.
                    val moving = if (pos > 0 && !HaStateActive.of(cur)) "opening" else null
                    ctx.callOptimistic(ctx.proposed(entityId, moving, "current_position" to pos),
                        "cover", "set_cover_position", data().put("position", pos))
                }.apply {
                    showHandle = true
                    keepBar = true
                }
                rootCol.addView(slider, lp())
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
            }
            "light-color-temp" -> {
                // hui-light-color-temp-card-feature: for a light with the color_temp color mode, an ha-control-slider
                // in cursor mode over HA's Kelvin gradient ([HaColorTempBarView]); the cursor at color_temp_kelvin when
                // the light reports one. Off, `.inactive`; disabled while unavailable.
                val bar = HaColorTempBarView(ctx) { kelvin ->
                    val cur = ctx.store[entityId]
                    if (cur == null || cur.state == "unavailable") return@HaColorTempBarView
                    // ha-control-slider keeps the dropped temperature until the light's state brings another, so it
                    // shows at once (turn_on lights it). `rgb_color` follows, as HA reports it for a white, so the
                    // tile's tint ([EntityState.lightTintColor]) isn't the old color.
                    ctx.callOptimistic(ctx.proposed(entityId, "on", "color_temp_kelvin" to kelvin, "color_mode" to "color_temp",
                        "rgb_color" to rgbList(LightColor.kelvinToArgb(kelvin))),
                        "light", "turn_on", data().put("color_temp_kelvin", kelvin))
                }.apply { contentDescription = HaText.ui("ui.card.light.color_temperature") }
                rootCol.addView(bar, lp())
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
            }
            "media-player-volume-slider" -> {
                // hui-media-player-volume-slider-card-feature: for a player that can set its volume, an
                // ha-control-slider of volume_level in the feature color (its bar whenever there's a volume, the handle
                // while the player is active), then, 12 px after it, a 42 px ha-control-button that mutes it, when the
                // player can mute and `show_mute_button` isn't false. Both disabled while unavailable.
                val showMute = featureConfig(type)?.opt("show_mute_button") != false
                val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("media_player"), haGeometry = true) { frac ->
                    val cur = ctx.store[entityId]
                    if (cur == null || cur.state == "unavailable") return@HaHorizontalSliderView
                    // ha-control-slider keeps the dropped volume until the player reports another, so it shows at once.
                    // The mute button waits for the state (`toggleMediaPlayerMute` is a plain call).
                    val vol = (frac * 100f).roundToInt() / 100.0
                    ctx.callOptimistic(ctx.proposed(entityId, null, "volume_level" to vol),
                        "media_player", "volume_set", data().put("volume_level", vol))
                }.apply { keepBar = true }
                val mute = ButtonGroup(ctx)
                val bar = LinearLayout(ctx.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(slider, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                    addView(mute, LinearLayout.LayoutParams(ctx.px(42f), MATCH_PARENT).apply { marginStart = ctx.px(12f) })
                }
                rootCol.addView(bar, lp())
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
                        mute.bind(listOf(GroupButton(
                            "mute", if (muted) "mdi:volume-off" else "mdi:volume-high",
                            if (muted) HaText.ui("ui.card.media_player.media_volume_unmute") else HaText.ui("ui.card.media_player.media_volume_mute"),
                            unavailable,
                        ) {
                            ctx.store[entityId]?.let { cur ->
                                ctx.callService("media_player", "volume_mute", data().put("is_volume_muted", cur.attributes["is_volume_muted"] != true), null)
                            }
                        }))
                    }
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
                // hui-media-player-playback-card-feature: for a media player, an ha-control-button-group of the card's
                // `controls` (or HA's defaults for the player) that the player supports, each disabled when it doesn't
                // apply now, or left out with `hide_disabled_controls`; on a feature under 200 px, previous and next go
                // when there are more than three. Each press calls the button's service.
                val cfg = featureConfig(type)
                val controls = cfg?.optJSONArray("controls")
                    ?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.filter { it in MEDIA_CONTROL_FEATURES } }
                val hideDisabled = cfg?.optBoolean("hide_disabled_controls") == true
                val group = ButtonGroup(ctx)
                rootCol.addView(group, lp())
                var bound: EntityState? = null
                // `_measureCard`: narrow (under 200 px) or not, decided once, by the width the feature has when it first
                // draws; HA doesn't measure again. Until then (no width yet), not narrow.
                var narrowOnce: Boolean? = null
                val bind: (EntityState?) -> Unit = { s ->
                    bound = s
                    val supported = s != null && s.domain == "media_player"
                    group.visibility = if (supported) VISIBLE else GONE
                    if (s != null && supported) {
                        var buttons = (controls ?: defaultMediaControls(s))
                            .filter { c -> MEDIA_CONTROL_FEATURES.getValue(c).any { supports(s, it) } }
                            .map { mediaPlaybackButton(s, it) }
                        if (hideDisabled) buttons = buttons.filter { !it.disabled }
                        if (narrowOnce == null && group.width > 0) narrowOnce = group.width / ctx.dp < MEDIA_NARROW_WIDTH
                        val narrow = narrowOnce == true
                        if (narrow && buttons.size > 3) buttons = buttons.filter { it.key != "media_previous_track" && it.key != "media_next_track" }
                        group.bind(buttons.map { b ->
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
                        })
                    }
                }
                featureBinders += bind
                // Measured when the feature first has a width: bind the same state again after that layout.
                group.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
                    if (narrowOnce == null && r > l) ctx.main.post { bind(bound) }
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
                        value.setTextColor(underNumberFill(ctx, fg))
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
                // hui-vacuum-commands-card-feature: for a vacuum that supports any command, an ha-control-button-group
                // of the card's `commands` (or start/pause, stop and return home) it supports, in the card's order, each
                // disabled when it can't act now or the vacuum is unavailable.
                val commands = featureConfig(type)?.optJSONArray("commands")
                    ?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.filter { it in VACUUM_COMMAND_FEATURES } }
                    ?: VACUUM_DEFAULT_COMMANDS
                val group = ButtonGroup(ctx)
                rootCol.addView(group, lp())
                featureBinders += { s ->
                    fun supportsCommand(st: EntityState, cmd: String) = VACUUM_COMMAND_FEATURES.getValue(cmd).any { supports(st, it) }
                    val supported = s != null && s.domain == "vacuum" && VACUUM_COMMAND_FEATURES.keys.any { supportsCommand(s, it) }
                    group.visibility = if (supported) VISIBLE else GONE
                    if (s != null && supported) {
                        group.bind(commands.filter { supportsCommand(s, it) }.map { cmd ->
                            val b = vacuumButton(s, cmd)
                            GroupButton(cmd, b.icon, b.label, b.disabled || s.state == "unavailable") {
                                ctx.callService("vacuum", b.service, data(), null)
                            }
                        })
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

/** Whether [s] has [bit] in `supported_features` (HA's `supportsFeature`). */
private fun supports(s: EntityState?, bit: Int): Boolean =
    ((s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0) and bit != 0

/** One `ha-control-button` of a [ButtonGroup]: [key] names it, [onTap] runs unless it's [disabled]. */
private class GroupButton(val key: String, val icon: String, val label: String, val disabled: Boolean, val onTap: () -> Unit)

/**
 * HA's `ha-control-button-group` of `ha-control-button`s as the card features style them (`card-feature-styles.ts`):
 * the buttons side by side, each as wide as the others, 12 px apart, each a 12 px rounded box on `--disabled-color` at
 * 20% with its 20 px icon at 95% in `--primary-text-color`; a disabled one keeps the fill, its icon in
 * `--disabled-text-color`, and sends nothing.
 */
private class ButtonGroup(private val ctx: VitroCardContext) : LinearLayout(ctx.context) {
    private var keys: List<String>? = null
    private val views = ArrayList<Pair<FrameLayout, MdiIconView>>()
    private var current: List<GroupButton> = emptyList()

    init {
        orientation = HORIZONTAL
    }

    fun bind(buttons: List<GroupButton>) {
        current = buttons
        val k = buttons.map { it.key }
        if (k != keys) {
            keys = k
            removeAllViews()
            views.clear()
            buttons.forEachIndexed { i, _ ->
                val icon = MdiIconView(ctx.context).apply { alpha = 0.95f }
                val box = FrameLayout(ctx.context).apply {
                    background = featureFill(ctx)
                    applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                    isFocusable = true
                    // ha-control-button: a `<button>` named by its label.
                    VitroAccess.role(this, A11yRole.BUTTON)
                    addView(icon, FrameLayout.LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
                    setOnClickListener { v -> if (v.isEnabled) current.getOrNull(i)?.takeIf { !it.disabled }?.onTap?.invoke() }
                }
                addView(box, LayoutParams(0, MATCH_PARENT, 1f).apply { if (i > 0) marginStart = ctx.px(12f) })
                views += box to icon
            }
        }
        buttons.forEachIndexed { i, b ->
            val (box, icon) = views[i]
            box.contentDescription = b.label
            box.isEnabled = !b.disabled
            box.isClickable = !b.disabled
            icon.setIcon(b.icon, if (b.disabled) ctx.theme.disabledTextColor else ctx.theme.primaryTextColor)
        }
    }
}

/** `CoverEntityFeature.SET_POSITION`, `ClimateEntityFeature` and `MediaPlayerEntityFeature` bits the features read. */
private const val COVER_SET_POSITION = 4
private const val CLIMATE_TARGET_TEMPERATURE = 1
private const val CLIMATE_TARGET_TEMPERATURE_RANGE = 2
private const val MEDIA_PAUSE = 1
private const val MEDIA_VOLUME_SET = 4
private const val MEDIA_VOLUME_MUTE = 8
private const val MEDIA_PREVIOUS_TRACK = 16
private const val MEDIA_NEXT_TRACK = 32
private const val MEDIA_TURN_ON = 128
private const val MEDIA_TURN_OFF = 256
private const val MEDIA_VOLUME_STEP = 1024
private const val MEDIA_STOP = 4096
private const val MEDIA_PLAY = 16384
private const val MEDIA_SHUFFLE_SET = 32768
private const val MEDIA_REPEAT_SET = 262144

/** The target-temperature feature's debounce (`debounce(…, 1000)`). */
private const val TARGET_TEMPERATURE_DEBOUNCE_MS = 1000L

/** The playback feature drops previous and next under this width (CSS px), with more than three buttons. */
private const val MEDIA_NARROW_WIDTH = 200f

/** HA's `MEDIA_PLAYER_PLAYBACK_CONTROLS_FEATURES` (`media-player-playback-controls.ts`): a control needs any of these. */
private val MEDIA_CONTROL_FEATURES = linkedMapOf(
    "turn_on" to listOf(MEDIA_TURN_ON),
    "turn_off" to listOf(MEDIA_TURN_OFF),
    "power" to listOf(MEDIA_TURN_ON, MEDIA_TURN_OFF),
    "media_play" to listOf(MEDIA_PLAY),
    "media_pause" to listOf(MEDIA_PAUSE),
    "media_play_pause" to listOf(MEDIA_PLAY, MEDIA_PAUSE),
    "media_stop" to listOf(MEDIA_STOP),
    "media_previous_track" to listOf(MEDIA_PREVIOUS_TRACK),
    "media_next_track" to listOf(MEDIA_NEXT_TRACK),
    "volume_down" to listOf(MEDIA_VOLUME_STEP),
    "volume_up" to listOf(MEDIA_VOLUME_STEP),
    "volume_mute" to listOf(MEDIA_VOLUME_MUTE),
    "shuffle" to listOf(MEDIA_SHUFFLE_SET),
    "repeat" to listOf(MEDIA_REPEAT_SET),
)

/** HA's `getDefaultMediaPlayerControls`: an assumed-state player gets separate on, off, play and pause. */
private fun defaultMediaControls(s: EntityState): List<String> =
    if (s.attributes["assumed_state"] == true) {
        listOf("turn_on", "turn_off", "media_previous_track", "media_play", "media_pause", "media_next_track")
    } else {
        listOf("power", "media_previous_track", "media_play_pause", "media_next_track")
    }

/** A playback button: [key] is the service it calls (HA's `action`), which also names it. */
private class MediaButton(val key: String, val icon: String, val disabled: Boolean)

/** HA's `MEDIA_PLAYER_PLAYBACK_CONTROLS_BUTTONS`: the button [control] is for [s] now. */
private fun mediaPlaybackButton(s: EntityState, control: String): MediaButton {
    val active = HaStateActive.of(s)
    val assumed = s.attributes["assumed_state"] == true
    val playing = s.state == "playing"
    // `hasMediaContext`: track controls only while there's something to play.
    val context = playing || s.state == "paused" || assumed
    return when (control) {
        "turn_on" -> MediaButton("turn_on", "mdi:power-on", s.state == "unavailable" || (active && !assumed))
        "turn_off" -> MediaButton("turn_off", "mdi:power-off", !active && !assumed)
        "power" -> MediaButton(if (active) "turn_off" else "turn_on", "mdi:power-standby",
            s.state == "unavailable" || !supports(s, if (active) MEDIA_TURN_OFF else MEDIA_TURN_ON))
        "media_play" -> MediaButton("media_play", "mdi:play", !assumed && (!active || playing))
        "media_pause" -> MediaButton("media_pause", "mdi:pause", !playing && !assumed)
        "media_play_pause" -> {
            val canPause = supports(s, MEDIA_PAUSE)
            when {
                !playing -> MediaButton("media_play", "mdi:play", !active)
                canPause -> MediaButton("media_pause", "mdi:pause", !active)
                else -> MediaButton("media_stop", "mdi:stop", !active)
            }
        }
        "media_stop" -> MediaButton("media_stop", "mdi:stop", !context)
        "media_previous_track" -> MediaButton("media_previous_track", "mdi:skip-previous", !context)
        "media_next_track" -> MediaButton("media_next_track", "mdi:skip-next", !context)
        "volume_down" -> MediaButton("volume_down", "mdi:volume-minus", !active)
        "volume_up" -> MediaButton("volume_up", "mdi:volume-plus", !active)
        "volume_mute" -> MediaButton("volume_mute", if (s.attributes["is_volume_muted"] == true) "mdi:volume-off" else "mdi:volume-high", !active)
        "shuffle" -> MediaButton("shuffle", if (s.attributes["shuffle"] == true) "mdi:shuffle" else "mdi:shuffle-disabled", !context)
        else -> MediaButton("repeat", when (s.attributes["repeat"]) {
            "all" -> "mdi:repeat"
            "one" -> "mdi:repeat-once"
            else -> "mdi:repeat-off"
        }, !context)
    }
}

/** `ui.card.media_player.<action>`, the name HA gives a playback button. */
private fun mediaControlLabel(action: String): String = when (action) {
    "turn_on" -> HaText.ui("ui.card.media_player.turn_on")
    "turn_off" -> HaText.ui("ui.card.media_player.turn_off")
    "media_play" -> HaText.ui("ui.card.media_player.media_play")
    "media_pause" -> HaText.ui("ui.card.media_player.media_pause")
    "media_stop" -> HaText.ui("ui.card.media_player.media_stop")
    "media_previous_track" -> HaText.ui("ui.card.media_player.media_previous_track")
    "media_next_track" -> HaText.ui("ui.card.media_player.media_next_track")
    "volume_down" -> HaText.ui("ui.card.media_player.volume_down")
    "volume_up" -> HaText.ui("ui.card.media_player.volume_up")
    "volume_mute" -> HaText.ui("ui.card.media_player.volume_mute")
    "shuffle" -> HaText.ui("ui.card.media_player.shuffle")
    else -> HaText.ui("ui.card.media_player.repeat")
}

/** `VacuumEntityFeature` bits the commands read. */
private const val VACUUM_PAUSE = 4
private const val VACUUM_STOP = 8
private const val VACUUM_RETURN_HOME = 16
private const val VACUUM_LOCATE = 512
private const val VACUUM_CLEAN_SPOT = 1024
private const val VACUUM_STATE = 4096
private const val VACUUM_START = 8192

/** HA's `VACUUM_COMMANDS_FEATURES`: each command, in HA's order, and the features any of which it needs. */
private val VACUUM_COMMAND_FEATURES = linkedMapOf(
    "start_pause" to listOf(VACUUM_PAUSE, VACUUM_START),
    "stop" to listOf(VACUUM_STOP),
    "clean_spot" to listOf(VACUUM_CLEAN_SPOT),
    "locate" to listOf(VACUUM_LOCATE),
    "return_home" to listOf(VACUUM_RETURN_HOME),
)

/** HA's `VACUUM_DEFAULT_COMMANDS`. */
private val VACUUM_DEFAULT_COMMANDS = listOf("start_pause", "stop", "return_home")

private class VacuumButton(val icon: String, val label: String, val service: String, val disabled: Boolean)

/** HA's `VACUUM_COMMANDS_BUTTONS`: what [command]'s button is for [s] now. */
private fun vacuumButton(s: EntityState, command: String): VacuumButton {
    val cleaning = s.state == "cleaning" || s.state == "on"
    return when (command) {
        "start_pause" -> when {
            // `start_pause`, for an old vacuum with neither STATE nor START.
            !supports(s, VACUUM_STATE) && !supports(s, VACUUM_START) && supports(s, VACUUM_PAUSE) ->
                VacuumButton("mdi:play-pause", HaText.ui("ui.dialogs.more_info_control.vacuum.start_pause"), "start_pause", false)
            cleaning && supports(s, VACUUM_PAUSE) ->
                VacuumButton("mdi:pause", HaText.ui("ui.dialogs.more_info_control.vacuum.pause"), "pause", false)
            // `canStart`.
            else -> VacuumButton("mdi:play", HaText.ui("ui.dialogs.more_info_control.vacuum.start"), "start", s.state == "unavailable" || cleaning)
        }
        "stop" -> VacuumButton("mdi:stop", HaText.ui("ui.dialogs.more_info_control.vacuum.stop"), "stop", s.state in setOf("docked", "off", "idle"))
        "clean_spot" -> VacuumButton("mdi:target-variant", HaText.ui("ui.dialogs.more_info_control.vacuum.clean_spot"), "clean_spot", false)
        "locate" -> VacuumButton("mdi:map-marker", HaText.ui("ui.dialogs.more_info_control.vacuum.locate"), "locate", false)
        // `canReturnHome`.
        else -> VacuumButton("mdi:home-import-outline", HaText.ui("ui.dialogs.more_info_control.vacuum.return_home"), "return_to_base",
            s.state == "unavailable" || s.state == "returning")
    }
}

/** HA's `HVAC_MODES`, the order `compareClimateHvacModes` sorts by. */
private val HVAC_MODE_ORDER = listOf("auto", "heat_cool", "heat", "cool", "dry", "fan_only", "off")

/**
 * The climate-hvac-modes feature's options: the climate's `hvac_modes` sorted by [HVAC_MODE_ORDER] then reversed, or
 * HA's `filterModes`: the card's [configured] modes the climate has, in the card's order.
 */
private fun hvacModeOptions(s: EntityState, configured: List<String>?): List<String> {
    val supported = (s.attributes["hvac_modes"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
    val ordered = supported.sortedBy { HVAC_MODE_ORDER.indexOf(it) }.reversed()
    return configured?.filter { it in ordered } ?: ordered
}

/** HA's `climateHvacModeIcon` (`data/climate.ts`). */
private fun hvacModeIcon(mode: String): String = when (mode) {
    "cool" -> "mdi:snowflake"
    "dry" -> "mdi:water-percent"
    "fan_only" -> "mdi:fan"
    "auto" -> "mdi:thermostat-auto"
    "heat" -> "mdi:fire"
    "off" -> "mdi:power"
    "heat_cool" -> "mdi:sun-snowflake-variant"
    else -> "mdi:thermostat"
}

/**
 * The cover-position feature's color without a card `color`: `stateColorCss(stateObj)` under
 * `--state-cover-inactive-color: stateColorCss(stateObj, "open")`, so a closed cover takes its open color unless the
 * theme colors the closed state itself.
 */
private fun TileCardView.coverPositionColor(s: EntityState): Int {
    val open = HaStateColor.of(cardContext, s, "open") ?: cardContext.theme.activeColor("cover")
    if (s.state == "unavailable" || HaStateActive.of(s)) return HaStateColor.of(cardContext, s) ?: open
    val key = s.state.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_")
    s.deviceClass?.let { dc -> HaStateColor.property(cardContext, "state-cover-$dc-$key-color")?.let { return it } }
    return HaStateColor.property(cardContext, "state-cover-$key-color") ?: open
}

/**
 * hui-card-features' `color`, which some features use instead of `--feature-color`: the tile's `color`
 * (`computeCssColor`), or the template card's rendered one; null without one.
 */
private fun TileCardView.featureCssColor(): Int? = when {
    config.type == MUSHROOM_TEMPLATE -> templateTileColor
    isTile -> config.raw.optString("color", "").takeIf { it.isNotEmpty() }?.let { HaStateColor.cssColor(cardContext, it) }
    else -> null
}

/**
 * The value text of an `ha-control-number-buttons` as HA paints it: `.value::before`, the 20% `--disabled-color` fill,
 * is positioned, so it paints over the value's text (not over the − and +, which sit outside `.value`): [fg] with
 * that fill on top.
 */
private fun underNumberFill(ctx: VitroCardContext, fg: Int): Int = HaMotion.lerpColor(fg, disabledColor(ctx), 0.2f)
