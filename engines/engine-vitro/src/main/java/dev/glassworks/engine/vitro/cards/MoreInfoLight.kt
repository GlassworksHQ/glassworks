/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.MoreInfoKind
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONArray
import org.json.JSONObject

/** A light's dialog ([MoreInfoLightView]), inside HA's 24 px `.content`, filling the sheet's height. */
internal object MoreInfoLightPresenter : MoreInfoPresenter {
    override val domains = setOf("light")
    override val padding = MoreInfoPadding.CONTENT

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val view = MoreInfoLightView(host, entityId)
        MoreInfoFlex.mount(host, view)
        return object : LateStateBinding {
            override fun bind(state: EntityState?) = view.bind(state)
            override fun release() = view.release()
        }
    }
}

/**
 * `more-info-light` (frontend 20261125.5, #1908, #1897): the state header (the brightness as its state), then
 * `.controls`: a light without brightness gets `ha-state-control-toggle`; any other its main control
 * (`ha-state-control-light-brightness`, `light-color-rgb-picker` or `light-color-temp-picker`, 130 px wide and 45vh
 * tall within 200–320 px), the `ha-icon-button-group` (power, then the brightness, color and color temperature
 * toggles after a separator, and white after another), and the favorite colors (an entity with a registry entry: its
 * own, else HA's defaults for its color modes). Under them, the effect menu in the select container.
 *
 * In a right-to-left language (#3087) the button group's flex row starts at the right (power at the right end), the
 * color picker's eyedropper sits at its `inset-inline-end`, the top left, and each row of favorites runs from the right.
 * Android lays every view out left to right on a panel, so these read the page's direction ([pageRtl]).
 */
internal class MoreInfoLightView(private val host: MoreInfoHost, private val entityId: String) : LinearLayout(host.ctx.context) {
    private val ctx: VitroCardContext = host.ctx
    private val header = MoreInfoStateHeader(ctx)
    private val aboveControls: View
    private val belowControls: View
    private val controls = LinearLayout(ctx.context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
    // `ha-state-control-toggle` with the bulb icons (a light without brightness).
    private val toggleLazy = lazy {
        HaStateControlToggle(host, entityId, "mdi:lightbulb-on", "mdi:lightbulb-off")
    }
    private val toggle by toggleLazy
    private val main = FrameLayout(ctx.context)
    private val slider = VerticalSliderPillView(ctx.context, ctx.theme.activeColor("light")).apply {
        contentDescription = HaText.ui("ui.card.light.brightness")
        min = 1f
        bubble = SliderBubble(ctx, this)
        onDragChanged = ::setControlDragging
        // `ha-control-slider` min 1: the slider never turns the light off; `brightness_pct` as HA sends it.
        onRelease = { pct ->
            val p = pct.coerceIn(1, 100)
            val next = ctx.store[entityId]?.let { it.copy(state = "on", attributes = it.attributes + ("brightness" to Math.round(p * 255.0 / 100.0).toInt())) }
            ctx.callOptimistic(next, "light", "turn_on", JSONObject().put("entity_id", entityId).put("brightness_pct", p))
        }
    }
    private var wheel: RgbColorWheelView? = null
    private var colorInput: android.app.AlertDialog? = null
    private var eyedropper: FrameLayout? = null
    private var picker: FrameLayout? = null
    private var whites: LightWhiteSliders? = null

    private fun ensureColorPicker(): FrameLayout = picker ?: run {
        val w = RgbColorWheelView(ctx.context).apply {
            onPreview = { c -> setColor(c, null, hueSat, preview = true) }
            onRelease = { c -> setColor(c, null, hueSat) }
        }
        val eye = iconButton("mdi:eyedropper", HaText.ui("ui.dialogs.more_info_control.light.color") + " (#RRGGBB)") {
            if (!released && mode == LightMode.COLOR && colorInput?.isShowing != true && OpenWindows.canOpen(ctx.context)) {
                colorInput = showLightColorInput(ctx, w.inputColor) { c ->
                    if (!released && mode == LightMode.COLOR) setColor(c, null)
                }.apply { setOnDismissListener { if (colorInput === it) colorInput = null } }
            }
        }
        val p = FrameLayout(ctx.context).apply {
            clipChildren = false
            addView(w, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            // `.native-color-picker`: `top: 0; inset-inline-end: 0` of the picker's `.color-container`.
            val end = if (pageRtl(this)) Gravity.LEFT else Gravity.RIGHT
            addView(eye, FrameLayout.LayoutParams(ctx.px(48f), ctx.px(48f), Gravity.TOP or end))
        }
        wheel = w
        eyedropper = eye
        picker = p
        p
    }

    /** `_colorBrightnessSliderValue`: kept while the light is off, for as long as the picker shows. */
    private var colorBrightness: Int? = null

    /**
     * The channels sent last. A slow light first reports an older change, and the next one sends every channel, so until
     * it reports these (or [VitroCardContext.OPTIMISTIC_SETTLE_MS] pass) they're what the dialog shows and starts from.
     */
    private var sent: EntityState? = null
    private val forgetSent = Runnable {
        sent = null
        if (!released) bind(ctx.store[entityId])
    }
    private var temp: ColorTempSliderView? = null
    private var tempRange: Pair<Int, Int>? = null
    private val bar = LightModeBar(ctx.context, ctx.dp).apply {
        background = GradientDrawable().apply {
            cornerRadius = 28f * ctx.dp
            setColor(0x1A8B9197)
        }
    }
    private val power = iconButton("mdi:power", HaText.ui("ui.dialogs.more_info_control.light.toggle")) {
        val s = ctx.store[entityId] ?: return@iconButton
        forget()
        ctx.callService("light", if (s.state == "on") "turn_off" else "turn_on", JSONObject().put("entity_id", entityId), null)
    }
    private val white = iconButton("mdi:file-word-box", HaText.ui("ui.dialogs.more_info_control.light.set_white")) {
        forget()
        ctx.callService("light", "turn_on", JSONObject().put("entity_id", entityId).put("white", true), null)
    }
    private val modeButtons = LightMode.values().associateWith { LightModeButton(ctx.context, it, ctx.theme) }
    private var favoritesView: FavoriteColorsView? = null
    private fun ensureFavorites(): FavoriteColorsView = favoritesView ?: FavoriteColorsView(ctx).apply {
        onPick = { color ->
            val data = JSONObject().put("entity_id", entityId)
            for (k in color.keys()) data.put(k, color.get(k))
            forget()
            ctx.callService("light", "turn_on", data, null)
        }
        onHold = {
            if (ctx.haUser().optBoolean("is_admin", false)) host.inFrontend(entityId, MoreInfoKind.EDIT_COLORS.key, EDITS_FAVORITES) else null
        }
    }.also { favoritesView = it }
    private var effectMenu: HaControlSelectMenu? = null
    private var effectBox: View? = null
    private fun ensureEffect(): HaControlSelectMenu = effectMenu ?: run {
        val menu = HaControlSelectMenu(ctx, "mdi:creation", "").apply {
            onPick = pick@{ v ->
                val s = ctx.store[entityId] ?: return@pick
                if (v.isEmpty() || s.attributes["effect"]?.toString() == v) return@pick
                forget()
                ctx.callService("light", "turn_on", JSONObject().put("entity_id", entityId).put("effect", v), null)
            }
        }
        val row = LinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            addView(menu, LayoutParams(WRAP_CONTENT, ctx.px(48f)))
        }
        val box = selectContainer(ctx, row)
        addView(box)
        effectMenu = menu
        effectBox = box
        menu
    }
    private var mode = LightMode.BRIGHTNESS
    private var built: String? = null

    /** The registry entry's `options.light.favorite_colors`: unknown until HA answers, then the entry's (or none). */
    private var entryAnswered = false
    private var hasEntry = false
    private var savedFavorites: JSONArray? = null
    private var released = false
    private var wheelRequested = false

    init {
        orientation = VERTICAL
        // The wheel's marker is `svg { overflow: visible }`: a full color's sits on the rim, half of it past the wheel.
        for (group in listOf(main, controls, this)) group.clipChildren = false
        addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // `.controls` (flex: 1): centred between the header and the effect menu ([MoreInfoFlex]).
        aboveControls = MoreInfoFlex.addGap(this)
        addView(controls, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        host.onResize {
            val h = host.controlHeightPx
            for (view in listOfNotNull(toggleLazy.takeIf { it.isInitialized() }?.value, main, slider, temp, picker)) {
                val lp = view.layoutParams ?: continue
                lp.height = h
                if (view === picker) lp.width = minOf(h, host.contentWidthPx)
                view.layoutParams = lp
            }
            whites?.let { it.layoutParams = it.layoutParams.apply { width = whitesWidth() } }
        }
        belowControls = MoreInfoFlex.addGap(this)
        // `.controls:not(:last-child)`: the select container's `<div>` always follows, so 24 px under the controls.
        addView(View(ctx.context), LayoutParams(MATCH_PARENT, ctx.px(24f)))
        modeButtons.forEach { (k, b) ->
            applyHaRipple(b, 999f, ctx.theme.dark)
            b.setOnGuardedClick {
                if (b.isEnabled) {
                    mode = k
                    host.lightMainControl(k)
                    bind(ctx.store[entityId])
                }
            }
        }
        askEntry()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // LinearLayout gives the last weighted gap the odd pixel. Gecko rounds a half-pixel top down the page.
        val centerOffset = (belowControls.height - aboveControls.height) / 2f
        val shift = Math.round(centerOffset)
        controls.offsetTopAndBottom(shift)
        // The brightness fill is translated from the unsnapped track, then snapped independently.
        slider.trackTopRemainder = centerOffset - shift
        if (slider.parent === main && slider.visibility == VISIBLE) {
            slider.trackLeftRemainder = slider.snapCenteredLeft(main.width)
        }
    }

    /** HA's dialog reads the entity's registry entry (`config/entity_registry/get`): its favorite colors. */
    private fun askEntry() {
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, result, _ ->
            ctx.main.post {
                if (released) return@post
                entryAnswered = true
                val entry = (result as? JSONObject)?.takeIf { ok }
                hasEntry = entry != null
                savedFavorites = entry?.optJSONObject("options")?.optJSONObject("light")?.optJSONArray("favorite_colors")
                // `favorite_colors: null` is "the defaults", as a key left out.
                if (entry?.optJSONObject("options")?.optJSONObject("light")?.isNull("favorite_colors") == true) savedFavorites = null
                val cur = ctx.store[entityId]
                val caps = cur?.let(Caps::of)
                if (caps != null && (caps.color || caps.colorTemp)) bind(cur)
            }
        }
    }

    private val releaseDragLayers = Runnable { applyControlDragLayers(false) }

    private fun setControlDragging(active: Boolean) {
        // [release] ends a drag that's still on: the dialog's next page has the header by then.
        if (released) return
        removeCallbacks(releaseDragLayers)
        if (active) applyControlDragLayers(true)
        else postDelayed(releaseDragLayers, CONTROL_DRAG_COOLDOWN_MS)
    }

    private fun applyControlDragLayers(active: Boolean) {
        host.setControlDragging(active)
        for (v in listOfNotNull(header, bar, favoritesView, effectBox)) {
            val want = if (active && v.visibility == VISIBLE && v.width > 0 && v.height > 0 && !hasLayerUnsafeChild(v)) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE
            if (v.layerType != want) v.setLayerType(want, null)
        }
    }

    fun release() {
        released = true
        removeCallbacks(releaseDragLayers)
        applyControlDragLayers(false)
        wheel?.cancelDrag()
        temp?.cancelDrag()
        ctx.main.removeCallbacks(forgetSent)
        colorInput?.dismiss()
    }

    private fun iconButton(icon: String, label: String, onClick: () -> Unit) = FrameLayout(ctx.context).apply {
        addView(MdiIconView(ctx.context).apply { setIcon(icon, ctx.theme.primaryTextColor) }, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        contentDescription = label
        isClickable = true
        applyHaRipple(this, 999f, ctx.theme.dark)
        setOnGuardedClick { if (isEnabled) onClick() }
    }

    /** Builds `.controls` for the light's capabilities, again only when they change. */
    private fun build(caps: Caps, s: EntityState) {
        val key = "$caps ${s.attributes["min_color_temp_kelvin"]} ${s.attributes["max_color_temp_kelvin"]}"
        if (key == built) return
        built = key
        controls.removeAllViews()
        main.removeAllViews()
        bar.removeAllViews()
        val h = host.controlHeightPx
        // `.controls > *:not(:last-child)`: 24 px between its children.
        fun add(v: View, lp: LayoutParams) {
            if (controls.childCount > 0) lp.topMargin = ctx.px(24f)
            controls.addView(v, lp)
        }
        if (!caps.brightness) add(toggle, LayoutParams(MATCH_PARENT, h))
        if (caps.brightness || caps.color || caps.colorTemp) {
            main.addView(slider, FrameLayout.LayoutParams(ctx.px(130f), h, Gravity.CENTER))
            // ha-hs-color-picker keeps its 45vh row and contains the wheel within the padded width.
            if (caps.color) main.addView(ensureColorPicker(), FrameLayout.LayoutParams(minOf(h, host.contentWidthPx), h, Gravity.CENTER))
            if (caps.colorTemp) {
                val minK = (s.attributes["min_color_temp_kelvin"] as? Number)?.toInt() ?: HaColorTempBarView.DEFAULT_MIN_K
                val maxK = (s.attributes["max_color_temp_kelvin"] as? Number)?.toInt() ?: HaColorTempBarView.DEFAULT_MAX_K
                temp = ColorTempSliderView(ctx.context, minK, maxK, ctx.theme.secondaryTextColor).apply {
                    contentDescription = HaText.ui("ui.card.light.color_temperature")
                    bubble = SliderBubble(ctx, this)
                    onDragChanged = ::setControlDragging
                    onPreview = { k -> setColor(LightColor.kelvinToArgb(k), k, preview = true) }
                    onRelease = { k -> setColor(LightColor.kelvinToArgb(k), k) }
                }
                tempRange = minK to maxK
                main.addView(temp, FrameLayout.LayoutParams(ctx.px(130f), h, Gravity.CENTER))
            } else {
                temp = null
            }
            add(main, LayoutParams(MATCH_PARENT, h))
            whites = if (caps.whites == 0) null else LightWhiteSliders(ctx, caps.whites, ::pickChannel).also {
                controls.addView(it, LayoutParams(whitesWidth(), WRAP_CONTENT))
            }
            // `ha-icon-button-group`'s flex row, in HA's order from the start: the right end in RTL. Null: a line.
            val buttons = ArrayList<View?>()
            fun sep() = buttons.add(null)
            fun button(v: View) = buttons.add(v)
            if (caps.brightness) button(power)
            if (caps.color || caps.colorTemp) {
                sep()
                button(modeButtons.getValue(LightMode.BRIGHTNESS))
            }
            if (caps.color) button(modeButtons.getValue(LightMode.COLOR))
            if (caps.colorTemp) button(modeButtons.getValue(LightMode.TEMP))
            if (caps.white) {
                sep()
                button(white)
            }
            for (v in if (pageRtl(bar)) buttons.asReversed() else buttons) if (v != null) bar.addView(v) else bar.addLine(CardSurface.withAlpha(ctx.theme.primaryTextColor, 0.15f))
            add(bar, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
            if (caps.color || caps.colorTemp) add(ensureFavorites(), LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
        }
    }

    /** `light-color-rgb-picker` is as wide as its wheel, a square of the control's height, where there's room. */
    private fun whitesWidth() = minOf(host.controlHeightPx, host.contentWidthPx)

    fun bind(reported: EntityState?) {
        val s = reported?.let(::withSent)
        if (s == null) {
            wheel?.cancelDrag()
            temp?.cancelDrag()
            colorInput?.dismiss()
            return
        }
        val caps = Caps.of(s)
        build(caps, s)
        // `.wheel.color`: HA's own color wheel picture, from its `/static`, the button's CSS background, so only a
        // light with the color button loads it.
        if (caps.color && !wheelRequested) {
            wheelRequested = true
            val button = modeButtons.getValue(LightMode.COLOR)
            ctx.loadImage("/static/images/color_wheel.png", button, public = true) { bmp -> button.wheelImage = bmp }
        }
        val unavailable = s.state == "unavailable"
        // `_stateOverride`: the brightness, as `formatEntityAttributeValue` writes it, while it has one.
        val brightness = s.attributes["brightness"]?.takeIf { it is Number && it.toDouble() != 0.0 }
        header.bind(s, MoreInfoStateHeader.stateOf(s, ctx.now(), brightness?.let { HaStateDisplay.attributeValue(s, "brightness", it, ctx.haConfig()) }))
        if (!caps.brightness) toggle.bind(s)
        // The main control: brightness unless the toggles picked another the light has.
        if (mode == LightMode.COLOR && !caps.color || mode == LightMode.TEMP && !caps.colorTemp) mode = LightMode.BRIGHTNESS
        slider.visibility = if (mode == LightMode.BRIGHTNESS && caps.brightness) VISIBLE else GONE
        if (mode != LightMode.BRIGHTNESS) {
            slider.cancelDrag()
            slider.bubble?.hide()
        }
        picker?.visibility = if (mode == LightMode.COLOR) VISIBLE else GONE
        wheel?.isEnabled = !unavailable
        eyedropper?.isEnabled = !unavailable
        if (unavailable || mode != LightMode.COLOR) {
            wheel?.cancelDrag()
            colorInput?.dismiss()
        }
        temp?.visibility = if (mode == LightMode.TEMP) VISIBLE else GONE
        if (mode != LightMode.TEMP) {
            temp?.cancelDrag()
            temp?.bubble?.hide()
        }
        modeButtons.forEach { (k, b) ->
            b.chosen = k == mode
            b.isEnabled = !unavailable
            b.alpha = if (unavailable) 0.5f else 1f
        }
        // ha-state-control-light-brightness and light-color-temp-picker: `.disabled` while unavailable.
        slider.isEnabled = !unavailable
        temp?.isEnabled = !unavailable
        for (v in listOf(power, white)) {
            v.isEnabled = !unavailable
            v.alpha = if (unavailable) 0.5f else 1f
        }
        // ha-state-control-light-brightness: the state's color, or the light's `rgb_color` lifted for contrast.
        slider.setActiveColor(brightnessColor(s))
        // `.showHandle=${stateActive(stateObj)}`.
        slider.showHandle = s.isActive
        if (!slider.adjusting) slider.setPercent(if (s.state == "on") s.brightnessPct ?: 0 else 0)
        // `_updateSliderValues`: a light that's off has no color to mark, and only one in `color_temp` mode a temperature.
        val on = s.state == "on"
        val channels = currentRgb(s)?.takeIf { on }
        wheel?.setColor(channels?.let { (r, g, b) -> LightColor.pack(r, g, b) })
        if (caps.color) bindWhites(s, channels, unavailable)
        temp?.setKelvin((s.attributes["color_temp_kelvin"] as? Number)?.toInt()?.takeIf { on && s.attributes["color_mode"] == "color_temp" })
        bindFavorites(s, caps, unavailable)
        bindEffect(s, unavailable)
    }

    private fun bindWhites(s: EntityState, channels: List<Int>?, unavailable: Boolean) {
        // Off, a picker that shows keeps it; HA makes another each time Color is chosen, which starts without one.
        if (s.state == "on") colorBrightness = channels?.take(3)?.max()?.let(LightChannels::toPercent)
        else if (mode != LightMode.COLOR) colorBrightness = null
        val colorMode = s.attributes["color_mode"]
        val white = channels?.getOrNull(3)?.takeIf { colorMode == "rgbw" }?.let(LightChannels::toPercent)
        val cold = channels?.getOrNull(3)?.takeIf { colorMode == "rgbww" }?.let(LightChannels::toPercent)
        val warm = channels?.getOrNull(4)?.takeIf { colorMode == "rgbww" }?.let(LightChannels::toPercent)
        fun channel(percent: Int) = percent * 255 / 100.0
        wheel?.tint = LightTint(
            colorBrightness?.let(::channel) ?: 255.0, white?.let(::channel), cold?.let(::channel), warm?.let(::channel),
            (s.attributes["min_color_temp_kelvin"] as? Number)?.toDouble() ?: LightTint.DEFAULT_MIN_KELVIN,
            (s.attributes["max_color_temp_kelvin"] as? Number)?.toDouble() ?: LightTint.DEFAULT_MAX_KELVIN,
        )
        val sliders = whites ?: return
        sliders.visibility = if (mode == LightMode.COLOR) VISIBLE else GONE
        sliders.bind(listOf(colorBrightness) + if (Caps.of(s).whites == 2) listOf(cold, warm) else listOf(white), !unavailable)
    }

    /** [s] with the channels sent last, while the light hasn't reported them ([sent]). */
    private fun withSent(s: EntityState): EntityState {
        val last = sent ?: return s
        val key = "${last.attributes["color_mode"]}_color"
        val reported = s !== last && s.attributes["color_mode"] == last.attributes["color_mode"] && s.attributes[key] == last.attributes[key]
        if (s.state != "on" || reported) {
            forget()
            return s
        }
        return s.copy(attributes = s.attributes + listOf("color_mode", key, "rgb_color").associateWith { last.attributes[it] })
    }

    /** [sent] no longer counts: reported, or another command from here replaces it. */
    private fun forget() {
        sent = null
        ctx.main.removeCallbacks(forgetSent)
    }

    /** `_colorBrightnessSliderChanged` ([slider] 0) and `_wvSliderChanged`: the light's channels with one of them at [percent]. */
    private fun pickChannel(slider: Int, percent: Int) {
        val s = ctx.store[entityId]?.let(::withSent) ?: return
        if (s.state == "unavailable" || released) return
        val count = Caps.of(s).whites
        if (count == 0) return
        val mode = if (count == 2) "rgbww" else "rgbw"
        val current = currentRgb(s)
        val channels = if (slider == 0) {
            // `_setRgbWColor`: the whites from the light's own attribute, whatever its mode.
            val own = s.attributes["${mode}_color"] as? List<*>
            LightChannels.atBrightness(current, colorBrightness, percent) + (3 until 3 + count).map { (own?.getOrNull(it) as? Number)?.toInt() ?: 0 }
        } else LightChannels.withWhite(current, count, slider - 1, percent)
        sendChannels(s, mode, channels)
    }

    /**
     * Sends the light's [channels], which count from now on ([sent]). Under a moving finger ([preview]) the store keeps
     * the light's own state.
     */
    private fun sendChannels(s: EntityState, mode: String, channels: List<Int>, preview: Boolean = false) {
        val next = s.copy(state = "on", attributes = s.attributes - "color_temp_kelvin" +
            mapOf("color_mode" to mode, "${mode}_color" to channels, "rgb_color" to channels.take(3)))
        forget()
        sent = next
        ctx.main.postDelayed(forgetSent, VitroCardContext.OPTIMISTIC_SETTLE_MS)
        val data = JSONObject().put("entity_id", entityId).put("${mode}_color", JSONArray(channels))
        fun answered(ok: Boolean) {
            if (!ok && sent === next) {
                ctx.main.removeCallbacks(forgetSent)
                forgetSent.run()
            }
        }
        if (preview) {
            ctx.callServiceThen("light", "turn_on", data, null) { ok -> ctx.main.post { answered(ok) } }
            bind(ctx.store[entityId])
        } else ctx.callOptimistic(next, "light", "turn_on", data, answered = ::answered)
    }

    /** `showFavoriteColors`: an entry, a light that takes a color or a temperature, and favorites not emptied. */
    private fun bindFavorites(s: EntityState, caps: Caps, unavailable: Boolean) {
        val show = entryAnswered && hasEntry && (caps.color || caps.colorTemp) && (savedFavorites == null || savedFavorites!!.length() > 0)
        if (!show) {
            favoritesView?.visibility = GONE
            return
        }
        val favs = ensureFavorites()
        favs.visibility = VISIBLE
        val list = savedFavorites?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: defaultFavorites(s, caps)
        favs.bind(list, unavailable)
    }

    private fun bindEffect(s: EntityState, unavailable: Boolean) {
        val list = s.attributes["effect_list"]
        val show = s.supports(MoreInfoGaps.LIGHT_EFFECT) && list != null
        if (!show) {
            effectBox?.visibility = GONE
            return
        }
        val effect = ensureEffect()
        effectBox?.visibility = VISIBLE
        effect.setLabel(HaDisplay.attributeName(s, "effect"))
        // `_renderEffectIcon`: the effect's attribute icon (none for an effect without one); the slot's without a value.
        val value = s.attributes["effect"]?.toString()
        effect.setIcon(if (value == null) "mdi:creation" else HaDisplay.attributeIcon(s, "effect", value))
        val options = MoreInfoSheetLists.list(s, "effect_list").map { it to HaStateDisplay.attributeValue(s, "effect", it, ctx.haConfig()) }
        effect.bind(options, s.attributes["effect"]?.toString(), !unavailable)
    }

    /** The light's color for the brightness slider (`ha-state-control-light-brightness`). */
    private fun brightnessColor(s: EntityState): Int {
        val rgb = (s.attributes["rgb_color"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
        if (rgb != null && rgb.size >= 3) return HaStateColor.contrastLightColor(rgb[0], rgb[1], rgb[2])
        return HaStateColor.of(ctx, s) ?: ctx.theme.activeColor("light")
    }

    /** Sets a light's color (and color temperature, when [kelvin] is given) optimistically, then calls HA. */
    private fun setColor(color: Int, kelvin: Int?, hs: Pair<Float, Float>? = null, preview: Boolean = false) {
        val cur = ctx.store[entityId]?.let(::withSent) ?: return
        if (cur.state == "unavailable" || released) return
        val attrs = cur.attributes.toMutableMap()
        val data = JSONObject().put("entity_id", entityId)
        if (kelvin != null) {
            forget()
            attrs["color_temp_kelvin"] = kelvin
            attrs["color_mode"] = "color_temp"
            attrs["rgb_color"] = channels(color)
            data.put("color_temp_kelvin", kelvin)
        } else {
            // light-color-rgb-picker._updateColor. Keep wheel coordinates before RGB quantization.
            val modes = MoreInfoSheetLists.list(cur, "supported_color_modes")
            val mode = listOf("rgbww", "rgbw", "rgb", "hs", "xy").firstOrNull { it in modes } ?: return
            val (hue, sat) = hs ?: LightColor.argbToHueSat(color)
            // A wheel edits hue and saturation. A native RGB input supplies all three channels,
            // including their intensity (black has no hue or saturation to round-trip).
            val rgb = channels(color)
            val peak = if (hs != null && cur.state == "on") currentRgbPeak(cur) else 0
            val pair = listOf(hue, sat * 100)
            attrs.remove("color_temp_kelvin")
            attrs["color_mode"] = mode
            attrs["hs_color"] = pair
            attrs["rgb_color"] = rgb
            when (mode) {
                "rgbww", "rgbw" -> {
                    val key = "${mode}_color"
                    val current = cur.attributes[key] as? List<*>
                    // `_setRgbWColor`: HA applies its color brightness slider only at a nonzero percent.
                    // Off or white-only lights have no color intensity to carry to the new hue.
                    val percent = colorBrightness?.takeIf { hs != null && it != 0 }
                    val value = if (percent != null) LightChannels.adjust(rgb, percent * 255 / 100.0) else rgb
                    val full = value + (3 until mode.length).map { (current?.getOrNull(it) as? Number)?.toInt() ?: 0 }
                    return sendChannels(cur, mode, full, preview)
                }
                "rgb" -> {
                    // _brightnessAdjusted moves a dim RGB peak into brightness, even during a pan.
                    val full = if (hs != null && HaRelease.has(HaChange.LIGHT_RGB_WHEEL, ctx.haConfig())) {
                        // January's hs2rgb keeps fractional channels on the wire. The cursor snaps saturation to 1%.
                        LightTint.hsvToRgb(hue.toDouble(), Math.round(sat * 100) / 100.0, 255.0)
                    } else null
                    if (cur.attributes["color_mode"] == "rgb" && peak in 1..254) {
                        val brightness = (cur.attributes["brightness"] as? Number)?.toDouble() ?: 0.0
                        val pct = Math.round(brightness * peak * 100 / (255.0 * 255)).toInt()
                        // Below the first representable percentage, keep the old RGB peak. Zero
                        // would switch the light off and 1% at full RGB would brighten it (#2271).
                        val adjusted: List<Number> = when {
                            full != null && pct == 0 -> full.map { Math.round(it * (peak / 255.0)).toInt() }
                            full != null -> full
                            pct == 0 -> rgb.map { Math.round(it * peak / 255.0).toInt() }
                            else -> rgb.map { Math.round(it * 255.0 / peak).toInt().coerceAtMost(255) }
                        }
                        data.put("rgb_color", JSONArray(adjusted))
                        // Keep the rounded wheel color for drawing when the service takes fractional channels.
                        if (full == null || pct == 0) attrs["rgb_color"] = adjusted
                        if (pct > 0) {
                            data.put("brightness_pct", pct)
                            attrs["brightness"] = Math.round(pct * 255.0 / 100).toInt()
                        }
                    } else data.put("rgb_color", JSONArray(full ?: rgb))
                }
                else -> data.put("hs_color", JSONArray(pair))
            }
        }
        // Only commit the optimistic state on release. A preview must not replace the reported
        // channel peak that normalizes subsequent picks during the same drag.
        if (preview) ctx.callService("light", "turn_on", data, null)
        else ctx.callOptimistic(cur.copy(state = "on", attributes = attrs), "light", "turn_on", data)
    }

    /** `getLightCurrentModeRgbColor`: the color in the light's own mode, its white channels after the first three. */
    private fun currentRgb(s: EntityState): List<Int>? {
        val key = when (s.attributes["color_mode"]) {
            "rgbww" -> "rgbww_color"
            "rgbw" -> "rgbw_color"
            else -> "rgb_color"
        }
        return (s.attributes[key] as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }?.takeIf { it.size >= 3 }
    }

    private fun currentRgbPeak(s: EntityState): Int = currentRgb(s)?.take(3)?.maxOrNull() ?: 0

    private fun channels(color: Int) = listOf(LightColor.red(color), LightColor.green(color), LightColor.blue(color))

    /** HA's `lightSupports*` (`data/light.ts`), from `supported_color_modes` alone. */
    internal data class Caps(val brightness: Boolean, val color: Boolean, val colorTemp: Boolean, val white: Boolean, val whites: Int = 0) {
        companion object {
            private val COLOR = setOf("hs", "xy", "rgb", "rgbw", "rgbww")
            private val BRIGHTNESS = COLOR + setOf("color_temp", "brightness", "white")

            fun of(s: EntityState): Caps {
                val modes = MoreInfoSheetLists.list(s, "supported_color_modes").toSet()
                return Caps(modes.any { it in BRIGHTNESS }, modes.any { it in COLOR }, "color_temp" in modes, "white" in modes,
                    // The white channels beside the color, which get sliders: rgbww's two before rgbw's one.
                    if ("rgbww" in modes) 2 else if ("rgbw" in modes) 1 else 0)
            }
        }
    }

    companion object {
        /** HA's `DEFAULT_COLORED_COLORS`. */
        private val COLORED = listOf(listOf(127, 172, 255), listOf(215, 150, 255), listOf(255, 158, 243), listOf(255, 110, 84))

        /**
         * HA's `computeDefaultFavoriteColors`: four color temperatures across the light's range (with a temperature),
         * or four whites from 2000 to 6500 K as RGB (a color light without one), then four colors (a color light).
         */
        internal fun defaultFavorites(s: EntityState, caps: Caps): List<JSONObject> {
            val out = ArrayList<JSONObject>()
            if (caps.colorTemp) {
                val min = (s.attributes["min_color_temp_kelvin"] as? Number)?.toDouble() ?: 2000.0
                val max = (s.attributes["max_color_temp_kelvin"] as? Number)?.toDouble() ?: 6500.0
                for (i in 0 until 4) out += JSONObject().put("color_temp_kelvin", Math.round(min + (max - min) / 3 * i).toInt())
            } else if (caps.color) {
                for (i in 0 until 4) {
                    val (r, g, b) = HaColorTempBarView.temperatureToRgb(Math.round(2000 + 4500.0 / 3 * i).toDouble())
                    out += JSONObject().put("rgb_color", JSONArray().put(r).put(g).put(b))
                }
            }
            if (caps.color) COLORED.forEach { (r, g, b) -> out += JSONObject().put("rgb_color", JSONArray().put(r).put(g).put(b)) }
            return out
        }
    }
}

/**
 * `ha-more-info-favorites` of `ha-more-info-light-favorite-colors`: `ha-favorite-color-button`s, 40 px circles 16 px
 * apart, wrapped and centred within 250 px; a light color (luminosity over 0.8) gets a 1 px `--divider-color` border.
 * A tap turns the light on in that color (`_apply`: the favorite's own keys); a hold is [onHold]'s (HA's edit mode, for
 * an admin), and a tap for anyone else, who has none. In RTL each row runs from the right.
 */
internal class FavoriteColorsView(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    var onPick: ((JSONObject) -> Unit)? = null

    /** Null when the user has no hold. */
    var onHold: (() -> Unit?)? = null
    private var shown: List<String> = emptyList()
    private var colors: List<JSONObject> = emptyList()

    fun bind(favorites: List<JSONObject>, disabled: Boolean) {
        val keys = favorites.map { it.toString() }
        if (keys != shown) {
            shown = keys
            colors = favorites
            removeAllViews()
            favorites.forEachIndexed { i, f ->
                val rgb = favoriteRgb(f)
                addView(View(ctx.context).apply {
                    // The color goes on under its border, see-through on a light one and there without a color on the others.
                    background = HaCardDrawable().apply {
                        cornerRadius = size / 2f
                        setColor(rgb)
                        if (luminosity(rgb) > 0.8) setStroke(ctx.px(1f).coerceAtLeast(1), ctx.theme.dividerColor)
                    }
                    contentDescription = HaText.ui("ui.dialogs.more_info_control.light.favorite_color.set", "number" to (i + 1))
                    isClickable = true
                    setOnGuardedClick { if (isEnabled) onPick?.invoke(colors[i]) }
                    setOnGuardedLongClick {
                        if (isEnabled && onHold?.invoke() == null) onPick?.invoke(colors[i])
                        true
                    }
                })
            }
        }
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            v.isEnabled = !disabled
            v.alpha = if (disabled) 0.5f else 1f
        }
    }

    private val size get() = ctx.px(40f)
    private val gap get() = ctx.px(16f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val perRow = ((ctx.px(250f) + gap) / (size + gap)).coerceAtLeast(1)
        val n = childCount
        for (i in 0 until n) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY))
        val cols = minOf(n, perRow)
        val rows = if (n == 0) 0 else (n + perRow - 1) / perRow
        setMeasuredDimension(if (cols == 0) 0 else cols * size + (cols - 1) * gap, if (rows == 0) 0 else rows * size + (rows - 1) * gap)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val perRow = ((ctx.px(250f) + gap) / (size + gap)).coerceAtLeast(1)
        val n = childCount
        // `.container` is a flex row: in RTL its first item is at the right of each line.
        val rtl = pageRtl(this)
        for (i in 0 until n) {
            val row = i / perRow
            val inRow = minOf(perRow, n - row * perRow)
            val rowW = inRow * size + (inRow - 1) * gap
            val x0 = (width - rowW) / 2
            val col = if (rtl) inRow - 1 - i % perRow else i % perRow
            val x = x0 + col * (size + gap)
            val y = row * (size + gap)
            getChildAt(i).layout(x, y, x + size, y + size)
        }
    }
}

/**
 * `ha-state-control-toggle`'s `ha-control-switch`, vertical and reversed (`state-control-styles.ts`: 130 px thick,
 * 45vh tall within 200–320 px, `--ha-border-radius-6xl` corners, 6 px padding, a 24 px icon): the background in the off
 * color, or the on color once checked, at 20 %; the half-height button at the bottom in the off color with [iconOff],
 * at the top in the on color with [iconOn] once checked, its icon white. A tap toggles ([onToggle]); disabled, it's at
 * half opacity and takes none.
 */
internal class HaControlSwitchView(
    private val ctx: VitroCardContext,
    private var iconOn: String,
    private var iconOff: String,
) : FrameLayout(ctx.context) {
    var onToggle: ((Boolean) -> Unit)? = null
    private var checked = false
    private var onColor = ctx.theme.activeColor("light")
    private var offColor = disabledColor(ctx)
    private val background = GradientDrawable().apply { cornerRadius = 36f * ctx.dp }
    private val buttonFill = GradientDrawable().apply { cornerRadius = 30f * ctx.dp }
    private val button = FrameLayout(ctx.context).apply { background = buttonFill }
    val icon = MdiIconView(ctx.context)

    init {
        setBackground(background)
        val pad = ctx.px(6f)
        setPadding(pad, pad, pad, pad)
        button.addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        addView(button)
        SliderAccess.lockSheet(this)
        isClickable = true
        contentDescription = HaText.ui("ui.card.common.toggle")
        setOnGuardedClick { if (isEnabled) onToggle?.invoke(!checked) }
    }

    /** The `icon-on` and `icon-off` slots' icons, for a control whose icons follow its state (a lock's). */
    fun setIcons(on: String, off: String) {
        iconOn = on
        iconOff = off
    }

    fun bind(on: Boolean, onColor: Int, offColor: Int, enabled: Boolean) {
        checked = on
        this.onColor = onColor
        this.offColor = offColor
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.5f
        background.setColor(CardSurface.withAlpha(if (on) onColor else offColor, 0.2f))
        buttonFill.setColor(if (on) onColor else offColor)
        icon.setIcon(if (on) iconOn else iconOff, Color.WHITE)
        requestLayout()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left - paddingLeft - paddingRight
        val h = (bottom - top - paddingTop - paddingBottom) / 2
        // `column-reverse`: off at the bottom; checked, `translateY(-100%)` to the top.
        val y = if (checked) paddingTop else paddingTop + h
        button.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        button.layout(paddingLeft, y, paddingLeft + w, y + h)
        icon.offsetTopAndBottom((h - icon.height + 1) / 2 - icon.top)
    }
}
