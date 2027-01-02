/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.defaultOn
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.enablePressFeedback
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.whileShown
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject

/**
 * Native `custom:modern-circular-gauge`, after modern-circular-gauge 0.15.0 (selvalt7/modern-circular-gauge at
 * v0.15.0; files below are under its `src/`). The options native-options.json lets through: the standard, half and full
 * rings, `min`, `max`, `segments`, `start_from_zero`, the name, the state and its unit, `decimals`, the icon, the actions,
 * and the countdowns ([McgCountdown]). `name`, `min` and `max` may be templates.
 *
 * Like the card, it fills its slot (`ha-card { width: 100%; height: 100%; padding: 10px }`, card/modern-circular-gauge.ts
 * l. 1489-1497): the ring is a 100 x 100 SVG fitted into the content box (`preserveAspectRatio="xMidYMid"`), as tall as
 * it is wide where nothing fixes the card's height (a masonry view), and the name sits at the box's bottom. Every size
 * is the card's in SVG units, so it all scales with the slot ([McgDialView]).
 */
class ModernCircularGaugeCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val shape = McgDialView.Shape.of(config.raw.text("gauge_type"), config.raw.optBoolean("rotate_gauge", false))
    internal val dial = McgDialView(ctx, shape)

    /**
     * The `.header .name` (l. 1597-1608): 14 px on a 20 px line, 0.1 px apart, one line cut with an ellipsis, centered
     * at the bottom of the content box (an absolutely placed `.header`, which a `column-reverse` flex box puts at its
     * main start, the bottom, centered across).
     */
    internal val nameView = graphLabel(ctx, NAME_PX, ctx.theme.primaryTextColor, Inter.REGULAR, cut = true).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setCssLetterSpacing(0.1f / NAME_PX)
    }

    private val showHeader = config.raw.defaultOn("show_header")
    private val showState = config.raw.defaultOn("show_state")
    private val showIcon = config.raw.optBoolean("show_icon", true)
    private val showUnit = config.raw.optBoolean("show_unit", true)
    private val startFromZero = config.raw.optBoolean("start_from_zero", false)
    private val decimals: Int? = config.raw.opt("decimals")?.toString()?.toDoubleOrNull()?.toInt()

    private val showSeconds = config.raw.defaultOn("show_seconds")
    private val timeFormat = config.raw.text("time_format") ?: "digital"

    /** What the templates in `name`, `min` and `max` gave ([renderTemplates]), by key. */
    private val rendered = HashMap<String, String>()

    /** `parseNumericValue(...) ?? DEFAULT_MIN/MAX` (l. 316-317): a template that gives no number has the default. */
    internal val minVal: Double get() = limit("min", 0.0)
    internal val maxVal: Double get() = limit("max", 100.0)
    private fun limit(key: String, default: Double, absent: Double = default): Double =
        if (config.raw.text(key)?.let(::isTemplate) == true) rendered[key]?.let(HaFormat::jsNumber)?.takeIf { !it.isNaN() } ?: default
        else configNumber(config.raw, key, absent)

    /** The gauge's end: without a `max`, a timer goes to its duration (`calculatedMax`). */
    private fun end(s: EntityState): Double = limit("max", 100.0, McgCountdown.duration(s)?.takeIf { !it.isNaN() } ?: 100.0)

    internal val segments: List<Pair<Double, Int>> = parseSegments(config.raw.optJSONArray("segments"))

    // Declared before the init block: its observe() binds the first state at once (CardSurface.observe), and a field
    // declared after it would be initialized later, wiping what that bind set.
    private var actionsOn = false
    private var pressFeedback = false

    /** The state a timestamp sensor's countdown redraws from every second ([McgCountdown]); null otherwise. */
    private var countdown: EntityState? = null

    /** True while a timestamp sensor's countdown runs (for tests). */
    internal val countingDown: Boolean get() = countdown != null
    private val tick = object : Runnable {
        override fun run() {
            val s = countdown ?: return
            val eid = config.entity ?: return
            if (!isAttachedToWindow || paused) return
            bind(eid, s)
            if (McgCountdown.ticks(s)) ctx.main.postDelayed(this, 1_000L)
        }
    }

    /** `setConfig` (l. 117): the config a template reads as `config`, with the card's defaults. */
    private val setConfig: JSONObject by lazy {
        JSONObject().put("min", 0).put("show_header", true).put("show_state", true).also { c -> config.raw.keys().forEach { c.put(it, config.raw.get(it)) } }
    }

    init {
        val body = FrameLayout(ctx.context).apply {
            val pad = Math.round(PADDING * ctx.dp)
            setPadding(pad, pad, pad, pad)
            // The SVGs are `overflow="visible"`: a half ring's round ends reach below its box.
            clipChildren = false
        }
        body.addView(dial, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        body.addView(nameView, FrameLayout.LayoutParams(MATCH_PARENT, Math.round(NAME_LINE * ctx.dp), Gravity.BOTTOM))
        addView(body, LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val eid = config.entity
        frame(warning = false)
        if (eid != null) {
            observe(eid) { s -> bind(eid, s) }
            renderTemplates(eid)
        }
    }

    /** `_tryConnect` (l. 1172-1200): what a template gives is drawn as it comes, and until then the default is (no name). */
    private fun renderTemplates(eid: String) {
        for (key in TEMPLATES) {
            val template = config.raw.opt(key) as? String ?: continue
            if (!isTemplate(template)) continue
            val sent = withTemplateCardVariables(template, null, null, ctx.haUser().optString("name", ""), setConfig)
            renewing {
                ctx.whileShown.subscribeTemplate(sent, template) { text ->
                    ctx.main.post(guardedRunnable("template") {
                        rendered[key] = text.trim()
                        bind(eid, ctx.store[eid])
                    })
                }
            }
        }
    }

    /**
     * `.container.half-gauge` and `.full-gauge` (styles l. 1561-1567): 16 px over and 24 px under the half gauge, 20 px over
     * and under the full one, which has none without its header (l. 380), but for a warning.
     */
    private fun frame(warning: Boolean) {
        val (over, under) = when (shape) {
            McgDialView.Shape.STANDARD -> 0f to 0f
            McgDialView.Shape.HALF -> 16f to 24f
            else -> if (showHeader || warning) 20f to 20f else 0f to 0f
        }
        val lp = dial.layoutParams as FrameLayout.LayoutParams
        val top = Math.round(over * ctx.dp)
        val bottom = Math.round(under * ctx.dp)
        if (lp.topMargin == top && lp.bottomMargin == bottom) return
        lp.topMargin = top
        lp.bottomMargin = bottom
        dial.requestLayout()
    }

    /**
     * The card's tap, hold and double tap while the entity exists, and none while it doesn't: `_renderWarning` binds
     * `@action` only `ifDefined(stateObj ? this._handleAction : undefined)` (l. 459), so a removed entity's warning
     * takes no tap, and its return brings them back. An unavailable entity still has its state object, and its actions.
     */
    private fun setActions(eid: String, on: Boolean) {
        if (actionsOn == on) return
        actionsOn = on
        if (!on) {
            setOnClickListener(null)
            isClickable = false
            bindHoldAction(ActionConfig.parse(JSONObject().put("action", "none")), null)
            bindDoubleTapAction(null, null)
            return
        }
        val tap = ActionConfig.parse(config.raw.optJSONObject("tap_action"))
        val hold = ActionConfig.parse(config.raw.optJSONObject("hold_action"), "none")
        val doubleTap = ActionConfig.doubleTap(config.raw)
        if (tap.action == "none" && hold.action == "none" && doubleTap == null) {
            setOnClickListener(null)
            isClickable = false
            return
        }
        if (!pressFeedback) {
            pressFeedback = true
            enablePressFeedback()
        }
        if (tap.action != "none") {
            setGuardedClickListener { ctx.performAction(tap, eid) }
        } else {
            setOnClickListener(null)
            isClickable = false
        }
        // `hasHold: hasAction(hold_action)` (l. 361): none without one.
        bindHoldAction(hold, eid)
        bindDoubleTapAction(doubleTap, eid)
    }

    private fun syncTick() {
        ctx.main.removeCallbacks(tick)
        if (countdown?.let(McgCountdown::ticks) == true && isAttachedToWindow && !paused) ctx.main.postDelayed(tick, 1_000L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncTick()
    }

    override fun onDetachedFromWindow() {
        ctx.main.removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    // Hidden (another view, HA's page in front, the screen off), the countdown stops; shown again, it redraws at once.
    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        if (!paused) countdown?.let { s -> config.entity?.let { bind(it, s) } }
        syncTick()
    }

    /** `render()` (l. 279-450), and `_renderWarning` (l. 452-503) for a missing, unavailable or non-numeric entity. */
    private fun bind(eid: String, s: EntityState?) {
        val counts = s != null && McgCountdown.counts(s)
        val ticked = countdown?.let(McgCountdown::ticks) == true
        countdown = if (counts) s else null
        if (ticked != (countdown?.let(McgCountdown::ticks) == true)) syncTick()
        if (s == null) {
            setActions(eid, false)
            // `_renderWarning(this._config.entity, undefined, undefined, "mdi:help")`: the entity id over an empty ring.
            warn(eid, "", "mdi:help")
            return
        }
        setActions(eid, true)
        val name = nameOf(eid, s)
        if (s.state == "unavailable") {
            warn(name, HaText.ui("state.default.unavailable"), iconOf(s))
            return
        }
        // A countdown's seconds (`secondsUntil`, l. 297-311), NaN for a state that isn't a date.
        val value = if (counts) McgCountdown.remaining(s, ctx.now()) else HaFormat.jsNumber(s.state)
        if (value == null || value.isNaN()) {
            warn(name, "NaN", iconOf(s))
            return
        }
        frame(warning = false)
        setName(name, showHeader)
        // `processEntityState` (utils/entity-state-processor.ts l. 241-258): HA's number format with the registry's
        // display precision, `decimals` pinning the digits.
        val options = HaFormat.numberOptions(s.state, s.attributes["step"], HaDisplay.displayPrecision(eid)).let { o ->
            if (decimals != null) HaFormat.NumberOptions(decimals, decimals) else o
        }
        val text = if (counts) McgCountdown.text(s, value, showSeconds, timeFormat) else HaFormat.formatNumber(s.state, HaLocale.current, options)
        // `this.unit ?? processedState.unit ?? unit_of_measurement ?? ""` (components/modern-circular-gauge-state.ts l. 114).
        val unit = if (config.raw.has("unit") && !config.raw.isNull("unit")) config.raw.opt("unit").toString() else s.unit.orEmpty()
        val color = segmentColor(segments, value) ?: HaStateColor.property(ctx, "light-blue-color") ?: ctx.theme.color("light-blue-color")
        // The icon in the middle without the state (`iconCenter`, l. 320), else under it (position 2, no secondary).
        val icon = if (showIcon) iconOf(s) else null
        dial.show(
            fraction = McgDialView.Arc.of(value, minVal, end(s), startFromZero, shape),
            color = color,
            text = if (showState) text else null,
            unit = if (showState && showUnit) unit else "",
            icon = icon,
            iconCenter = !showState,
            iconColor = ctx.theme.stateIconColor,
        )
    }

    /**
     * The entity's icon as the card shows it. It takes the drawing out of ha-state-icon's `ha-icon`
     * (components/modern-circular-gauge-icon.ts l. 67-84), and HA draws the icons it falls back to for a domain that has none
     * in core as an `ha-svg-icon`: a timer, a counter and the inputs show none unless one is set.
     */
    private fun iconOf(s: EntityState): String? =
        if (config.icon.isNullOrBlank() && s.icon == null && s.domain in WITHOUT_ICON && HaDisplay.icon(s) == null) null
        else MdiIcons.resolveIconName(config.icon, s)

    /** `_renderWarning`: [name] and [text] with the unavailable color's [icon], and the header whatever `show_header` says. */
    private fun warn(name: String, text: String, icon: String?) {
        frame(warning = true)
        setName(name, true)
        dial.showWarning(text, icon, unavailableColor())
    }

    /** A string `name` as it is, else HA's `formatEntityName(stateObj, name)` (entity-name.ts l. 32-45). */
    private fun nameOf(eid: String, s: EntityState): String {
        val raw = config.raw.opt("name")
        if (raw is String) return if (isTemplate(raw)) rendered["name"].orEmpty() else raw
        HaEntityName.format(raw, eid, s.friendlyName)?.let { return it }
        return HaEntityName.formatDefault(eid, s.friendlyName).ifEmpty { s.friendlyName }
    }

    private fun setName(text: String, shown: Boolean) {
        nameView.visibility = if (shown) VISIBLE else GONE
        if (nameView.text.toString() != text) nameView.text = text
        // Without its header the card shows no text of its own (an icon-only gauge): TalkBack names it by the entity.
        val described = if (shown) null else text.ifEmpty { null }
        if (contentDescription?.toString() != described) contentDescription = described
    }

    private fun unavailableColor(): Int = HaStateColor.property(ctx, "state-unavailable-color") ?: ctx.theme.disabledTextColor

    /** `computeSegments` (utils/gauge.ts l. 207-238), unsmoothed: the color of the segment [value] falls in. */
    private fun segmentColor(segments: List<Pair<Double, Int>>, value: Double): Int? {
        if (segments.isEmpty()) return null
        for (i in segments.indices) {
            val inIt = (value >= segments[i].first || i == 0) && (i == segments.lastIndex || value < segments[i + 1].first)
            if (inIt) return segments[i].second
        }
        return null
    }

    /** Each segment's `from` and color (`computeCssColor`, or `[r, g, b]` as `rgbToHex`), sorted by `from`. */
    private fun parseSegments(arr: JSONArray?): List<Pair<Double, Int>> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val from = configNumber(o, "from", Double.NaN).takeIf { !it.isNaN() } ?: return@mapNotNull null
            val color = when (val c = o.opt("color")) {
                is JSONArray -> configColor(c)
                is String -> HaStateColor.cssColor(ctx, c)
                else -> null
            } ?: return@mapNotNull null
            from to color
        }.sortedBy { it.first }
    }

    // Masonry: the content box is as tall as it's wide (an SVG of a square viewBox at `height: 100%` of an auto height).
    // A sections slot fixes the card's height, and the ring fits in what's left ([McgDialView.onMeasure]).

    companion object {
        /** `ha-card { padding: 10px }`. */
        const val PADDING = 10f
        const val NAME_PX = 14f
        const val NAME_LINE = 20f
        private val TEMPLATES = arrayOf("name", "min", "max")

        /** The card's domains with an icon in the frontend's `FALLBACK_DOMAIN_ICONS` alone. */
        private val WITHOUT_ICON = setOf("timer", "counter", "input_number", "input_button")
    }
}

internal object ModernCircularGaugeCardSpec : CardSpec(
    type = "custom:modern-circular-gauge",
    build = { ModernCircularGaugeCardView(ctx, card) },
    // getCardSize (card/modern-circular-gauge.ts l. 1472-1474).
    masonry = MasonrySize.Static { 4 },
    // getGridOptions (l. 1454-1461): 6 x 4, at least 4 columns and 3 rows, 2 for a half gauge.
    gridDefaults = { HaGridSize(6, 4) },
    gridMinimums = { HaGridSize(4, if (raw.text("gauge_type") == "half") 2 else 3) },
    // `ha-card { height: 100% }` (l. 1491).
    fullHeight = true,
    // setConfig (l. 82-85).
    configError = { if (!truthy("entity")) "Entity must be specified" else null },
)
