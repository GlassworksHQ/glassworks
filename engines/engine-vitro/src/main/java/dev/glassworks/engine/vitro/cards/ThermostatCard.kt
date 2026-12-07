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
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import java.util.Locale
import dev.glassworks.engine.vitro.ui.HaGridSize

private const val HEAT_COLOR = 0xFFFF6F22.toInt()
private const val COOL_COLOR = 0xFF2196F3.toInt()
private const val OFF_COLOR = 0xFF757575.toInt()

/**
 * Native HA `thermostat` (`hui-thermostat-card`), and through [HumidifierCardView] `humidifier`
 * (`hui-humidifier-card`, laid out the same): a 270° dial, and a mode bar for Mushroom's climate card.
 */
open class ThermostatCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx) {
    /** A humidifier's card: HA's humidity control in the dial, humidifier.set_humidity. */
    private val humid = config.entity?.startsWith("humidifier.") == true
    // The thermostat's and humidifier's `.title`: `overflow: hidden; text-overflow: ellipsis; white-space: nowrap`
    // (hui-thermostat-card.ts:226-236, hui-humidifier-card.ts:216-226).
    private val titleView = graphLabel(ctx, 16f, ctx.theme.primaryTextColor, cut = true).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val dial = ThermostatDialView(ctx, if (humid) "%" else temperatureUnit(ctx))
    private val modeBar = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val inset = ctx.px(4f)
        setPadding(inset, inset, inset, inset)
        background = GradientDrawable().apply {
            cornerRadius = 12f * ctx.dp
            setColor(if (ctx.theme.dark) MODE_BAR_DARK else MODE_BAR_LIGHT)
        }
    }
    private var modes: List<String> = emptyList()
    private val modeButtons = ArrayList<Pair<FrameLayout, MdiIconView>>()
    private var currentMode: String? = null
    private var steppers: View? = null
    private var stepButtons: Pair<View, View>? = null
    private var hasTarget = false

    /** The dial's size class at the card's last width: HA shows the − and + only at the large size. */
    private var dialSize = DialSize.LG

    private fun showSteppers() {
        val v = if (hasTarget && dialSize == DialSize.LG) VISIBLE else GONE
        if (steppers?.visibility != v) steppers?.visibility = v
    }

    private val dialFrame = FrameLayout(ctx.context)
    private var showModes = false

    /** The title's gravity now: centered, or from the start while the name overflows ([measureCard]). */
    private var shownTitleGravity = Gravity.CENTER

    /** The title row (`p.title`, 8 px above and below a 32 px line); [setTitle] sizes it. */
    private val header = FrameLayout(ctx.context)

    /**
     * [name] on `p.title`'s 32 px line (`--ha-line-height-expanded` on 16 px), under the row's 8 px of padding, with its
     * baseline where GeckoView puts it: the face's ascent and descent rounded up and the leading split over them
     * ([CssLineBoxSpan.geckoAbove]), so 8 + 23 + (48 - 29) / 2 = 40.5 px under the row's top at 1.5x, the 41 px nearest.
     * A TextView centering its line puts the baseline at 40 (Android's own ascent, 22.3), a px above HA's
     * (w324/thermostat, #1314).
     */
    private fun titleLine(name: String): CharSequence {
        if (name.isEmpty()) return name
        val fm = titleView.paint.fontMetrics
        val above = 8f * ctx.dp + CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, titleView.textSize, 32f * ctx.dp)
        val row = 48f * ctx.dp
        val text = android.text.SpannableString(name)
        text.setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, row - above)), 0, text.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return text
    }

    /**
     * Shows [name] in the title row. HA's `p.title` with an empty name (`name: ""`) has no line box, only its 8 + 8 px
     * of padding, so the dial's container below takes the 32 px back.
     */
    private fun setTitle(name: String) {
        val renamed = titleView.text.toString() != name
        titleView.text = titleLine(name)
        val rowPx = if (name.isEmpty()) ctx.px(16f) else ctx.px(48f)
        val lp = header.layoutParams as? LinearLayout.LayoutParams ?: return
        if (lp.height != rowPx) {
            lp.height = rowPx
            header.requestLayout()
        } else if (renamed) {
            // A new name at the same row height: a fixed-size TextView only redraws, so ask for a measure to let
            // [measureCard] pick the title's gravity for the new name (centered, or from the start if it overflows).
            requestLayout()
        }
    }

    /**
     * hui-thermostat-card's `.container` (flex: 1, at least as tall as it is wide, as wide as what it holds) holding the
     * state control (8 px of padding, a 320 px dial at most, as wide as the container's height, shrunk to the card's
     * width): with no fixed height (a masonry column) the container is a square around the control, the dial 16 px
     * narrower than the card up to 320 px; with one (a sections grid's rows) it's what the title leaves and the dial
     * as tall as it, overflowing its padding.
     */
    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val w = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            // `.title { text-align: center; text-overflow: ellipsis }`: a name that overflows its line isn't centered
            // but starts at the line's start, as any overflowing line does, cut with "…" after the last letter that fits.
            val titleRoom = w - 2 * ctx.px(12f) - 2 * ctx.px(18f)
            val titleGravity = if (titleView.paint.measureText(titleView.text.toString()) > titleRoom) Gravity.START or Gravity.CENTER_VERTICAL
                else Gravity.CENTER
            if (titleGravity != shownTitleGravity) {
                shownTitleGravity = titleGravity
                titleView.gravity = titleGravity
            }
            val fixed = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
            val bar = if (showModes) ctx.px(66f) else 0
            val containerH = if (fixed) {
                val titleRow = (header.layoutParams as? LinearLayout.LayoutParams)?.height ?: ctx.px(48f)
                (MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom - titleRow - bar).coerceAtLeast(0)
            } else {
                minOf(w, ctx.px(336f))
            }
            val dialPx = minOf(ctx.px(320f), w - ctx.px(16f), if (fixed) containerH else w).coerceAtLeast(0)
            (dialFrame.layoutParams as? LinearLayout.LayoutParams)?.let { if (it.height != containerH) it.height = containerH }
            (dial.layoutParams as? LayoutParams)?.let { if (it.height != dialPx) it.height = dialPx }
            // `.buttons` sit 10 px above the dial's bottom, the dial centered in the container.
            (steppers?.layoutParams as? LayoutParams)?.let { lp ->
                val m = ctx.px(10f) + (containerH - dialPx) / 2
                if (lp.bottomMargin != m) lp.bottomMargin = m
            }
            // HA's dial: its size (the container's rounded clientHeight caps it) and its box, which GeckoView draws
            // the ring from rounded to a device px ([GeckoDialBox]).
            val svg = GeckoDialBox.size(w, containerH, fixed, ctx.dp)
            // The container spans the card's content box, as dialFrame does.
            dial.setGeckoBox(svg, GeckoDialBox.left(svg, w), GeckoDialBox.top(svg, containerH, ctx.dp))
            dialSize = DialSize.of(svg / ctx.dp)
            // Below the large size the slider has `margin-bottom: -16px`, so the control HA centers in the container is
            // 16 px shorter than the dial and the dial sits 8 px below the container's middle (FrameLayout's centering
            // adds the top margin as it is).
            (dial.layoutParams as? LayoutParams)?.let { lp ->
                val m = if (dialSize == DialSize.LG) 0 else ctx.px(8f)
                if (lp.topMargin != m) lp.topMargin = m
            }
            showSteppers()
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    init {
        // hui-thermostat-card: a 48 px title row over the 262 px dial; the mode bar only when its feature is set
        // (Mushroom's climate card: when `hvac_modes` is).
        showModes = if (config.type == "thermostat") {
            config.raw.optJSONArray("features")?.let { a -> (0 until a.length()).any { a.optJSONObject(it)?.optString("type") == "climate-hvac-modes" } } == true
        } else {
            config.raw.has("hvac_modes")
        }
        val col = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(12f), 0, ctx.px(12f), if (showModes) ctx.px(12f) else 0)
            // The dial's container spans the card and clips only at the card's edges (`.container { overflow:
            // hidden }`): a small dial's ring and glow reach into the 12 px padding.
            clipToPadding = false
        }
        val eid = config.entity

        // Header: the name centred in `.title`'s 30 px padding (18 px in from the column's 12), under the ⋮ button for
        // more-info, which sits over the card's top-right corner (`.more-info`: `position: absolute; top: 0; right: 0`,
        // in the secondary text color, a 24 px icon in its 48 px), whatever the title row's height.
        header.addView(titleView, LayoutParams(MATCH_PARENT, ctx.px(48f)).apply {
            leftMargin = ctx.px(18f); rightMargin = ctx.px(18f)
        })
        val dots = FrameLayout(ctx.context).apply {
            isClickable = true
            applyHaRipple(this, 999f, ctx.theme.dark)
            contentDescription = HaText.ui("ui.panel.lovelace.editor.action-editor.actions.more-info")
            addView(MdiIconView(ctx.context).apply { setIcon("mdi:dots-vertical", ctx.theme.secondaryTextColor) },
                LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            setGuardedClickListener { eid?.let { ctx.performAction(ActionConfig("more-info"), it) } }
        }
        col.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(48f)))

        // Dial, with the outlined − and + in the opening at its bottom.
        dialFrame.addView(dial, LayoutParams(MATCH_PARENT, ctx.px(262f), Gravity.CENTER_VERTICAL))
        val steppers = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        // ha-outlined-icon-button: 48 px, a 1 px outline and a 24 px icon in the secondary text color.
        fun stepBtn(icon: String, sign: Int) = FrameLayout(ctx.context).apply {
            contentDescription = stepperLabel(sign, null)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(ctx.px(1f).coerceAtLeast(1), ctx.theme.secondaryTextColor)
            }
            addView(MdiIconView(ctx.context).apply { setIcon(icon, ctx.theme.secondaryTextColor) },
                LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            isClickable = true
            applyHaRipple(this, 999f, ctx.theme.dark)
            setGuardedClickListener { dial.nudge(sign) }
        }
        val btn = ctx.px(48f)
        val minus = stepBtn("mdi:minus", -1)
        val plus = stepBtn("mdi:plus", 1)
        stepButtons = minus to plus
        // `.buttons`: 24 px apart, 10 px above the dial's bottom.
        steppers.addView(minus, LinearLayout.LayoutParams(btn, btn).apply { marginEnd = ctx.px(24f) })
        steppers.addView(plus, LinearLayout.LayoutParams(btn, btn))
        dialFrame.addView(steppers, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = ctx.px(10f)
        })
        // The container spans the card's width: the column's 12 px padding doesn't hold it.
        col.addView(dialFrame, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(262f)).apply {
            leftMargin = -ctx.px(12f); rightMargin = -ctx.px(12f)
        })

        if (showModes) col.addView(modeBar, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(46f)).apply { topMargin = ctx.px(8f) })
        this.steppers = steppers
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // `top: 0; right: 0` of ha-card's padding box: the card's own corner, inside its border.
        addView(dots, LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.END or Gravity.TOP))

        if (eid != null) {
            bindHoldAction(holdFor(config.raw, eid), eid)
            // A water heater sets its tank through its own domain's service, and has no heat/cool range.
            val waterHeater = eid.startsWith("water_heater.")
            dial.waterHeater = waterHeater
            dial.humidifier = humid
            dial.onCommit = commit@{ target ->
                if (humid) {
                    // ha-state-control-humidifier-humidity: humidifier.set_humidity with the target, a whole number
                    // when it is one.
                    val s = ctx.store[eid] ?: return@commit
                    // An unavailable humidifier has no target for HA to set (a TalkBack step on a kept edit): nothing sent.
                    if (s.state == "unavailable") return@commit
                    val value: Number = if (target % 1.0 == 0.0) target.toInt() else target
                    ctx.callOptimistic(s.copy(attributes = s.attributes + ("humidity" to value)), "humidifier", "set_humidity",
                        JSONObject().put("entity_id", eid).put("humidity", value))
                    return@commit
                }
                val domain = if (waterHeater) "water_heater" else "climate"
                val s = ctx.store[eid]
                // Only while the store still holds a single target: not after HA moved to a range (its state, not the
                // dial's last bind), and not for an entity the store no longer has.
                if (s == null || ClimateTargets.of(s.attributes).value == null) return@commit
                ctx.callOptimistic(ClimateTargets.withValue(s, target), domain, "set_temperature",
                    JSONObject().put("entity_id", eid).put("temperature", target))
            }
            dial.onRangeCommit = { handle, low, high ->
                // Finished against the entity as the store holds it now: HA's newer other end wins.
                val s = ctx.store[eid]
                ClimateTargets.rangeToSend(handle, low, high, s)?.let { (lo, hi) ->
                    ctx.callOptimistic(ClimateTargets.withRange(s, lo, hi), "climate", "set_temperature", ClimateTargets.rangeData(eid, lo, hi))
                }
            }
            dial.onSelect = { styleSteppers() }
            observe(eid) { s ->
                // hui-thermostat-card and hui-humidifier-card: hui-warning instead of the card while the entity doesn't exist.
                if (showEntityNotFound(eid, s)) return@observe
                setTitle(config.name(s) ?: s?.displayName ?: eid)
                if (humid) {
                    bindHumidifier(s)
                    return@observe
                }
                val attrs = s?.attributes.orEmpty()
                val mode = s?.state ?: "off"
                val action = attrs["hvac_action"] as? String
                val unit = temperatureUnit(ctx)
                val targets = ClimateTargets.of(attrs).let { if (waterHeater) it.copy(low = null, high = null) else it }
                dial.bind(
                    min = (attrs["min_temp"] as? Number)?.toDouble() ?: 7.0,
                    max = (attrs["max_temp"] as? Number)?.toDouble() ?: 35.0,
                    step = ClimateTargets.stepOf(attrs, unit),
                    current = (attrs["current_temperature"] as? Number)?.toDouble(),
                    target = targets.value,
                    mode = mode,
                    action = action,
                    // HA's formatEntityState: "Unavailable" and "Unknown" are the frontend's own words.
                    stateLabel = s?.let { if (it.isUnavailable) it.formattedState() else HaDisplay.stateLabel(it) }
                        ?: mode.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) },
                    low = targets.low,
                    high = targets.high,
                    hvacModes = (attrs["hvac_modes"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty(),
                )
                // HA shows the steppers only while there's a target (or a range) to step, and only at the dial's
                // large size.
                hasTarget = s?.state != "unavailable" && (targets.value != null || targets.isRange)
                showSteppers()
                styleSteppers()
                val list = (attrs["hvac_modes"] as? List<*>)?.mapNotNull { it?.toString() }?.takeIf { it.isNotEmpty() }
                    ?: listOf("off", "heat", "cool")
                renderModes(list, mode, eid)
            }
        }
    }

    /**
     * HA's humidity control: `min_humidity`..`max_humidity` (0..100), `target_humidity_step` (1), the target while the
     * humidifier is available, `current_humidity`, and a dehumidifier's slider filling to the end.
     */
    private fun bindHumidifier(s: EntityState?) {
        val attrs = s?.attributes.orEmpty()
        val state = s?.state ?: "unavailable"
        fun num(key: String) = (attrs[key] as? Number)?.toDouble()
        val target = num("humidity")?.takeIf { state != "unavailable" }
        dial.dehumidifier = attrs["device_class"] == "dehumidifier"
        dial.bind(
            min = num("min_humidity") ?: 0.0,
            max = num("max_humidity") ?: 100.0,
            step = num("target_humidity_step")?.takeIf { it > 0 } ?: 1.0,
            current = num("current_humidity"),
            target = target,
            mode = state,
            action = attrs["action"] as? String,
            stateLabel = s?.formattedState().orEmpty(),
        )
        hasTarget = target != null
        showSteppers()
        stepButtons?.let { (minus, plus) ->
            minus.contentDescription = "Lower target humidity"
            plus.contentDescription = "Raise target humidity"
        }
    }

    /**
     * HA's − and + for the target, or for the selected end of a range: named after it ("Increase lower target
     * temperature") and outlined in its color (heat for the low end, cool for the high one) while the thermostat is on.
     */
    private fun styleSteppers() {
        if (humid) return
        val (minus, plus) = stepButtons ?: return
        val handle = dial.selected.takeIf { dial.isRange }
        val outline = handle?.let { dial.handleColor(it) } ?: ctx.theme.secondaryTextColor
        for ((view, sign) in listOf(minus to -1, plus to 1)) {
            view.contentDescription = stepperLabel(sign, handle)
            (view.background as? GradientDrawable)?.setStroke(ctx.px(1f).coerceAtLeast(1), outline)
        }
    }

    /** HA's segmented hvac-mode bar: one icon per mode, the current one filled in its mode color. */
    private fun renderModes(list: List<String>, current: String, eid: String) {
        if (list != modes) {
            modes = list
            modeBar.removeAllViews()
            modeButtons.clear()
            for (m in list) {
                val icon = MdiIconView(ctx.context)
                val cell = FrameLayout(ctx.context).apply {
                    isClickable = true
                    applyHaRipple(this, 10f * ctx.dp, ctx.theme.dark)
                    contentDescription = m.replace('_', ' ')
                    // ha-control-select: one radio per mode, checked on the current one.
                    VitroAccess.role(this, A11yRole.RADIO) { m == currentMode }
                    addView(icon, LayoutParams(ctx.px(22f), ctx.px(22f), Gravity.CENTER))
                    setGuardedClickListener {
                        ctx.callService("climate", "set_hvac_mode", JSONObject().put("entity_id", eid).put("hvac_mode", m), null)
                    }
                }
                modeBar.addView(cell, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                modeButtons += cell to icon
            }
        }
        currentMode = current
        list.forEachIndexed { i, m ->
            val (cell, icon) = modeButtons[i]
            val active = m == current
            cell.background = if (active) {
                GradientDrawable().apply {
                    cornerRadius = 10f * ctx.dp
                    setColor(modeColor(m))
                }
            } else {
                null
            }
            icon.setIcon(modeIcon(m), if (active) Color.WHITE else ctx.theme.primaryTextColor)
        }
    }

    private fun modeColor(mode: String): Int = when (mode) {
        "heat" -> HEAT_COLOR
        "cool" -> COOL_COLOR
        "off" -> OFF_COLOR
        else -> ctx.theme.primaryColor
    }

    companion object {
        private const val MODE_BAR_LIGHT = 0xFFF4F4F4.toInt()
        private const val MODE_BAR_DARK = 0xFF2A2A2A.toInt()

        /** HA's hvac-mode icons. */
        fun modeIcon(mode: String): String = when (mode) {
            "off" -> "mdi:power"
            "heat" -> "mdi:fire"
            "cool" -> "mdi:snowflake"
            "heat_cool", "auto" -> "mdi:thermostat"
            "dry" -> "mdi:water"
            "fan_only" -> "mdi:fan"
            else -> "mdi:thermostat"
        }

        /** HA's names for the − and + (`ui.components.climate-control.*`): the target, or one end of a range. */
        internal fun stepperLabel(sign: Int, handle: ClimateHandle?): String {
            val verb = if (sign > 0) "Increase" else "Decrease"
            return when (handle) {
                null -> "$verb temperature"
                ClimateHandle.LOW -> "$verb lower target temperature"
                ClimateHandle.HIGH -> "$verb upper target temperature"
            }
        }

        /** `hass.config.unit_system.temperature`, else °C. */
        fun temperatureUnit(ctx: VitroCardContext): String =
            runCatching { ctx.haConfig().optJSONObject("unit_system")?.optString("temperature", "") }.getOrNull()
                ?.ifEmpty { null } ?: "°C"
    }
}

internal object ThermostatCardSpec : CardSpec(
    type = "thermostat",
    build = { ThermostatCardView(ctx, card) },
    masonry = MasonrySize.Static { 7 },
    gridMinimums = { HaGridSize(6, 2 + featureRows(card.raw)) },
    // hui-thermostat-card's and hui-humidifier-card's getGridOptions: 12 columns, 5 rows (and two thirds of
    // a row per feature, rounded up).
    gridDefaults = { HaGridSize(12, 5 + featureRows(raw)) },
    fullHeight = true,
    configError = { inDomain("climate", "water_heater", message = "Specify an entity from within the climate or water_heater domain") },
)
