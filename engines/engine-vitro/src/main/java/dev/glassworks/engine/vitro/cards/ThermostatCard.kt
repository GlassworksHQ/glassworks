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
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import java.util.Locale
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.cssNoOptionalLigatures
import dev.glassworks.i18n.Catalog

private val T = Catalog("vitro")

/**
 * Native HA `thermostat` (`hui-thermostat-card`), and through [HumidifierCardView] `humidifier`
 * (`hui-humidifier-card`, laid out the same): a 270° dial, and HA's card features under it ([CardFeaturesBox]).
 */
open class ThermostatCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx), LaysOutFromOriginY, CssMinContent {
    /** `ha-state-control-climate-temperature` sizes its circular slider to 320 px + 2x8 px container padding (338 px with 1 px ha-card borders). */
    override fun minContentWidthPx(): Int = if (header.visibility == GONE) 0 else ctx.px(336f) + paddingLeft + paddingRight
    override fun minContentExactPx(): Float = if (header.visibility == GONE) 0f else 336f * ctx.dp + paddingLeft + paddingRight
    /** A humidifier's card: HA's humidity control in the dial, humidifier.set_humidity. */
    private val humid = config.entity?.startsWith("humidifier.") == true
    /** `.title`: `--ha-font-size-l` on a line twice as high (`--ha-line-height-expanded`), 8 px over and under it. */
    private val titleCss = ctx.pageCssPx(PageSize.L)
    private val titleRowCss = 2f * titleCss + 16f

    // The thermostat's and humidifier's `.title`: `overflow: hidden; text-overflow: ellipsis; white-space: nowrap`
    // (hui-thermostat-card.ts:226-236, hui-humidifier-card.ts:216-226), in the page's direction: an English name too long
    // for its line on a Hebrew page keeps its end, "…hermostat" (#3027).
    private val titleView = graphLabel(ctx, titleCss, ctx.cardInk, cut = true).apply {
        (this as GeckoCutText).pageParagraph = true
        // GeckoView sets it with "fi" as two letters, as it does a glance card's lines. Joined they're a px narrower, and a
        // cut title kept the space before its "…" (w150/rtl-he-humidifier-features: "… Humidifier", #3586).
        cssNoOptionalLigatures()
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private var dialUnit = if (humid) "%" else temperatureUnit(ctx)
    private val dial = ThermostatDialView(ctx, dialUnit)
    /** What each of the card's `features` does on a new state. */
    private val featureBinders = ArrayList<(EntityState?) -> Unit>()

    /** `hui-card-features`, only with `features` in the config (`features?.length`). */
    private val features: CardFeaturesBox? = config.entity?.let { cardFeaturesBox(stateControlFeatureHost(ctx, featureBinders) { sub -> renewing(sub) }, config, it) }

    private var steppers: View? = null
    private var stepButtons: Pair<View, View>? = null
    private var hasTarget = false

    /** The dial's size class at the card's last width: HA shows the − and + only at the large size. */
    private var dialSize = DialSize.LG

    private fun showSteppers() {
        val v = if (hasTarget && dialSize == DialSize.LG) VISIBLE else GONE
        if (steppers?.visibility != v) steppers?.visibility = v
    }

    private val dialFrame = FrameLayout(ctx.context).apply {
        // Let the dial's radial glow fill .container's 8 dp padding; col clips cleanly at dialFrame's edges.
        clipChildren = false
        clipToPadding = false
    }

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
        val above = 8f * ctx.dp + CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, titleView.textSize, 2f * titleCss * ctx.dp)
        val row = titleRowCss * ctx.dp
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
        val rowPx = if (name.isEmpty()) ctx.px(16f) else ctx.px(titleRowCss)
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
            val start = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            val titleGravity = if (titleView.paint.measureText(titleView.text.toString()) > titleRoom) start or Gravity.CENTER_VERTICAL
                else Gravity.CENTER
            if (titleGravity != shownTitleGravity) {
                shownTitleGravity = titleGravity
                titleView.gravity = titleGravity
            }
            val fixed = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
            // As the features show now: a binder that hides one asks for this measure.
            val bar = features?.heightNow ?: 0
            val containerH = if (fixed) {
                val titleRow = (header.layoutParams as? LinearLayout.LayoutParams)?.height ?: ctx.px(titleRowCss)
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

    /** The features' icons round from the card's exact top ([ReadsTileOriginY]), here and for a new fraction alone. */
    override fun layOutFromOriginY() { features?.readTrendGraphOrigins(this) }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        layOutFromOriginY()
    }

    init {
        // hui-thermostat-card: a 48 px title row over the 262 px dial, the features under it.
        val col = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(12f), 0, ctx.px(12f), 0)
            // The dial's container spans the card and clips only at the card's edges (`.container { overflow:
            // hidden }`): a small dial's ring and glow reach into the 12 px padding.
            clipToPadding = false
        }
        val eid = config.entity

        // Header: the name centred in `.title`'s 30 px padding (18 px in from the column's 12), under the ⋮ button for
        // more-info, which sits over the card's top-right corner (`.more-info`: `position: absolute; top: 0; right: 0`,
        // in the secondary text color, a 24 px icon in its 48 px), whatever the title row's height.
        header.addView(titleView, LayoutParams(MATCH_PARENT, ctx.px(titleRowCss)).apply {
            leftMargin = ctx.px(18f); rightMargin = ctx.px(18f)
        })
        fun controlIcon(name: String) = MdiIconView(ctx.context).apply {
            setIcon(name, ctx.secondaryInk)
            ctx.onColors(this) { tintColor = ctx.secondaryInk }
        }
        val dots = FrameLayout(ctx.context).apply {
            isClickable = true
            applyHaRipple(this, 999f, ctx.theme.dark)
            contentDescription = HaText.ui("ui.panel.lovelace.editor.action-editor.actions.more-info")
            addView(controlIcon("mdi:dots-vertical"),
                LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            setGuardedClickListener { eid?.let { ctx.performAction(ActionConfig("more-info"), it) } }
        }
        col.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(titleRowCss)))

        // Dial, with the outlined − and + in the opening at its bottom.
        dialFrame.addView(dial, LayoutParams(MATCH_PARENT, ctx.px(262f), Gravity.CENTER_VERTICAL))
        // A flex row: + on the left in a right-to-left page.
        val steppers = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        // ha-outlined-icon-button: 48 px, a 1 px outline and a 24 px icon in the secondary text color.
        fun stepBtn(icon: String, sign: Int) = FrameLayout(ctx.context).apply {
            contentDescription = stepperLabel(sign, null)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(ctx.px(1f).coerceAtLeast(1), stepOutline())
            }
            addView(controlIcon(icon),
                LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            isClickable = true
            applyHaRipple(this, 999f, ctx.theme.dark)
            setGuardedClickListener { dial.nudge(sign) }
        }
        val btn = ctx.px(48f)
        val minus = stepBtn("mdi:minus", -1)
        val plus = stepBtn("mdi:plus", 1)
        stepButtons = minus to plus
        ctx.onColors(this) {
            titleView.setTextColor(ctx.cardInk)
            dial.refreshColors()
            styleSteppers()
        }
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

        // As wide as the card, with its own 12 px at the sides.
        features?.let { col.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { leftMargin = -ctx.px(12f); rightMargin = -ctx.px(12f) }) }
        this.steppers = steppers
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // `top: 0; right: 0` of ha-card's padding box: the card's own corner, inside its border.
        // `inset-inline-end: 0`: the left one in a right-to-left page.
        addView(dots, LayoutParams(ctx.px(48f), ctx.px(48f), (if (pageRtl(this)) Gravity.LEFT else Gravity.RIGHT) or Gravity.TOP))

        if (eid != null) {
            // A water heater sets its tank through its own domain's service, and has no heat/cool range.
            val waterHeater = eid.startsWith("water_heater.")
            dial.waterHeater = waterHeater
            dial.humidifier = humid
            dial.inCard = true
            dial.currentAsPrimary = config.raw.optBoolean("show_current_as_primary")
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
                if (s == null || s.state == "unavailable" || ClimateTargets.of(s.attributes).value == null) return@commit
                ctx.callOptimistic(ClimateTargets.withValue(s, target), domain, "set_temperature",
                    JSONObject().put("entity_id", eid).put("temperature", target))
            }
            dial.onRangeCommit = commit@{ handle, low, high ->
                // Finished against the entity as the store holds it now: HA's newer other end wins.
                val s = ctx.store[eid]
                if (s?.state == "unavailable") return@commit
                ClimateTargets.rangeToSend(handle, low, high, s)?.let { (lo, hi) ->
                    ctx.callOptimistic(ClimateTargets.withRange(s, lo, hi), "climate", "set_temperature", ClimateTargets.rangeData(eid, lo, hi))
                }
            }
            dial.onSelect = { styleSteppers() }
            dial.refresh = { bindDial(ctx.store[eid]) }
            observe(eid) { s ->
                // hui-thermostat-card and hui-humidifier-card: hui-warning instead of the card while the entity doesn't exist.
                // Its features go with it (told there's no entity): they come back on what HA has then.
                if (showEntityNotFound(eid, s)) {
                    dial.clearControl()
                    featureBinders.forEach { it(null) }
                    return@observe
                }
                setTitle(config.name(s) ?: s?.displayName ?: eid)
                featureBinders.forEach { it(s) }
                // HA shows the steppers only while there's a target (or a range) to step, and only at the dial's
                // large size.
                hasTarget = bindDial(s)
                showSteppers()
                styleSteppers()
            }
        }
    }

    /** The dial alone, on [s]; true while it has a target (or a range). */
    private fun bindDial(s: EntityState?): Boolean {
        if (humid) return bindHumidifier(s)
        val unit = temperatureUnit(ctx)
        if (dialUnit != unit) {
            dialUnit = unit
            dial.changeUnit(unit)
        }
        val attrs = s?.attributes.orEmpty()
        val mode = s?.state ?: "off"
        dial.label = if (dial.waterHeater) null else actionLabel(s, "hvac_action")
        val targets = ClimateTargets.of(attrs).let { if (dial.waterHeater) it.copy(low = null, high = null) else it }
        dial.bind(
            min = (attrs["min_temp"] as? Number)?.toDouble() ?: 7.0,
            max = (attrs["max_temp"] as? Number)?.toDouble() ?: 35.0,
            step = ClimateTargets.stepOf(attrs, unit),
            current = (attrs["current_temperature"] as? Number)?.toDouble(),
            target = targets.value,
            mode = mode,
            action = attrs["hvac_action"] as? String,
            // HA's formatEntityState: "Unavailable" and "Unknown" are the frontend's own words.
            stateLabel = s?.let { if (it.isUnavailable) it.formattedState() else HaDisplay.stateLabel(it) }
                ?: mode.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) },
            low = targets.low,
            high = targets.high,
            hvacModes = (attrs["hvac_modes"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty(),
        )
        return s?.state != "unavailable" && (targets.value != null || targets.isRange)
    }

    /**
     * The dial's label while [attribute]'s action runs (off aside), in HA's words for the page's language
     * (`formatEntityAttributeValue`). Null for the dial's own label: no action, or HA's words not there yet.
     */
    private fun actionLabel(s: EntityState?, attribute: String): String? {
        val action = s?.attributes?.get(attribute) as? String ?: return null
        if (action == "off" || s.state == "unavailable") return null
        return HaStateDisplay.attributeValue(s, attribute, action, ctx.haConfig()).takeIf { it != action }
    }

    /**
     * HA's humidity control: `min_humidity`..`max_humidity` (0..100), `target_humidity_step` (1), the target while the
     * humidifier is available, `current_humidity`, and a dehumidifier's slider filling to the end.
     */
    private fun bindHumidifier(s: EntityState?): Boolean {
        val attrs = s?.attributes.orEmpty()
        val state = s?.state ?: "unavailable"
        fun num(key: String) = (attrs[key] as? Number)?.toDouble()
        val target = num("humidity")?.takeIf { state != "unavailable" }
        dial.deviceClass = s?.deviceClass
        dial.label = actionLabel(s, "action")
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
        return target != null
    }

    /**
     * HA's − and + for the target, or for the selected end of a range: named after it ("Increase lower target
     * temperature") and outlined in its color (heat for the low end, cool for the high one) while the thermostat is on.
     */
    private fun styleSteppers() {
        val (minus, plus) = stepButtons ?: return
        if (humid) {
            minus.contentDescription = T("vitro.climate.humidity_down")
            plus.contentDescription = T("vitro.climate.humidity_up")
        }
        val handle = dial.selected.takeIf { dial.isRange }
        val outline = if (handle != null && dial.isActive) dial.handleColor(handle) else stepOutline()
        for ((view, sign) in listOf(minus to -1, plus to 1)) {
            if (!humid) view.contentDescription = stepperLabel(sign, handle)
            (view.background as? GradientDrawable)?.setStroke(ctx.px(1f).coerceAtLeast(1), outline)
        }
    }

    override fun onPausedChanged(paused: Boolean) {
        if (paused) dial.releaseCachedLayers()
    }

    // The older ha-outlined-icon-button declares --md-sys-color-outline on its host from secondary text.
    private fun stepOutline() = if (HaRelease.has(HaChange.OUTLINED_ICON_BUTTON_COLOR, ctx.haConfig())) {
        ctx.componentInk("ha-outlined-icon-button-outline-color") ?: ctx.secondaryInk
    } else ctx.secondaryInk

    companion object {
        /**
         * The names of the − and +: the target, or one end of a range. Vitro's own words rather than HA's
         * (`ui.components.climate-control.*`), which are still English in French and Polish.
         */
        internal fun stepperLabel(sign: Int, handle: ClimateHandle?): String = when (handle) {
            null -> if (sign > 0) T("vitro.climate.temperature_up") else T("vitro.climate.temperature_down")
            ClimateHandle.LOW -> if (sign > 0) T("vitro.climate.increase_low") else T("vitro.climate.decrease_low")
            ClimateHandle.HIGH -> if (sign > 0) T("vitro.climate.increase_high") else T("vitro.climate.decrease_high")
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
