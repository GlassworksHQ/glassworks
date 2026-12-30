/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt

/**
 * `custom:mushroom-fan-card` with controls: the percentage under the name, and the percentage slider (green), the
 * oscillate and the direction buttons Mushroom shows for `show_percentage_control`, `show_oscillate_control` and
 * `show_direction_control`.
 */
class MushroomFanCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    private val color = mushroomFanColor(ctx)
    private val iconAnimation = config.raw.optBoolean("icon_animation", false)
    /** `icon_animation: true` spins [shapeIcon] while active; created on first active state. */
    internal var spin: MushroomSpin? = null
        private set
    private val row = controlRow().apply {
        // card-styles.ts `.actions`: `justify-content: flex-start` in both default and horizontal layouts.
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
    }
    private val slider = if (config.raw.optBoolean("show_percentage_control")) mushroomSlider(color) { frac -> setPercentage(frac * 100.0) } else null

    /** The slider let go at [at] percent, or moved there by a key or TalkBack. */
    private fun setPercentage(at: Double) {
        // fan-percentage-control.ts: in the fan's speeds (`computePercentageStep`), and `set_percentage` at 0 too: a fan
        // that sets its speed may not support `turn_off`. Kept to 100, all Home Assistant takes, where Mushroom's isn't.
        val step = stepOf(eid?.let { ctx.store[it] })
        val to = (Math.round(at / step) * step).coerceAtMost(100.0)
        val pct: Number = if (to % 1.0 == 0.0) to.toInt() else to
        // mushroom-slider keeps the dropped percentage (callShowing).
        callShowing({ s -> s.copy(state = if (to == 0.0) "off" else "on", attributes = s.attributes + ("percentage" to pct)) }, "fan", "set_percentage") {
            it.put("percentage", pct)
        }
    }

    /** `computePercentageStep`. */
    private fun stepOf(s: EntityState?): Double = (s?.attributes?.get("percentage_step") as? Number)?.toDouble()?.takeIf { it > 0.0 } ?: 1.0

    private val oscillate = if (config.raw.optBoolean("show_oscillate_control")) mushroomButton("mdi:arrow-oscillating-off", HaText.ui("ui.card.fan.oscillate")) {
        val on = eid?.let { ctx.store[it] }?.attributes?.get("oscillating") == true
        call("fan", "oscillate") { it.put("oscillating", !on) }
    } else null
    private val direction = if (config.raw.optBoolean("show_direction_control")) mushroomButton("mdi:rotate-right", "") {
        // fan-direction-control.ts: `currentDirection === "forward" ? "reverse" : "forward"` (null sends "forward").
        val forward = eid?.let { ctx.store[it] }?.attributes?.get("direction") == "forward"
        call("fan", "set_direction") { it.put("direction", if (forward) "reverse" else "forward") }
    } else null

    init {
        val gapPx = ctx.px(controlGap)
        slider?.let { s ->
            if (row is GapRow) row.gapBefore[s] = gapPx
            row.addView(s, LinearLayout.LayoutParams(0, ctx.px(controlHeight), 1f))
            s.showWhileSliding({ eid?.let { ctx.store[it] } }, { st, at ->
                val step = stepOf(st)
                st.with("percentage", (Math.round(at * 100.0 / step) * step).coerceAtMost(100.0))
            }) { setSecondary(mushroomStateLine(config.type, it)) }
        }
        // mushroom-button: `width: calc(var(--control-height) * var(--control-button-ratio)); flex: none`.
        listOfNotNull(oscillate, direction).forEach { b ->
            if (row is GapRow) row.gapBefore[b] = gapPx
            row.addView(b, LinearLayout.LayoutParams(ctx.px(controlButtonWidth), ctx.px(controlHeight)))
        }
        start()
    }

    override fun render(s: EntityState?) {
        val on = s?.isActive == true
        val icon = MdiIcons.resolveIconName(null, s)
        if (on) setShape(icon, color, true) else setShapeDisabled(icon)
        val spins = iconAnimation && s != null && mushroomActive(s)
        if (spins && spin == null) spin = MushroomSpin(shapeIcon, paused)
        spin?.let {
            if (spins) it.durationMs = fanSpinDurationMs(s)
            it.on = spins
        }
        // `getPercentage`: whole.
        val pct = (s?.attributes?.get("percentage") as? Number)?.toDouble()?.roundToInt()
        setSecondary(s?.let { mushroomStateLine(config.type, it) } ?: "…")
        // FanEntityFeature: SET_SPEED 1, OSCILLATE 2, DIRECTION 4 (fan-card/utils.ts).
        val features = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
        val showPct = slider != null && (features and FEATURE_SET_SPEED) != 0
        val showOsc = oscillate != null && (features and FEATURE_OSCILLATE) != 0
        val showDir = direction != null && (features and FEATURE_DIRECTION) != 0
        slider?.let { sl ->
            sl.visibility = if (showPct) VISIBLE else GONE
            sl.contentDescription = s?.let { HaDisplay.attributeName(it, "percentage") } ?: ""
            // TalkBack and keys move it one speed; a tenth of the track could round back to where it was.
            sl.scale = SliderScale(0.0, 100.0, stepOf(s), "%", if (on) pct?.toDouble() else 0.0, whole = true, set = ::setPercentage)
            sl.setValue(if (on && pct != null) (pct / 100.0).toFloat() else 0f, active = on)
            // fan-percentage-control.ts: `.disabled=${!isAvailable(entity)}`.
            sl.isEnabled = s != null && s.state != "unavailable"
        }
        oscillate?.let { b ->
            b.visibility = if (showOsc) VISIBLE else GONE
            b.contentDescription = HaText.ui("ui.card.fan.oscillate")
            val oscillating = s?.attributes?.get("oscillating") == true
            val iconName = if (oscillating) "mdi:arrow-oscillating" else "mdi:arrow-oscillating-off"
            bindOscillateButton(b, iconName, enabled = on, active = oscillating)
        }
        direction?.let { b ->
            b.visibility = if (showDir) VISIBLE else GONE
            b.contentDescription = s?.let { HaDisplay.attributeName(it, "direction") } ?: ""
            val reverse = s?.attributes?.get("direction") == "reverse"
            val iconName = if (reverse) "mdi:rotate-left" else "mdi:rotate-right"
            (b.getChildAt(0) as? MdiIconView)?.setIcon(iconName, if (on) ctx.theme.primaryTextColor else mushroomDisabled)
            setMushroomButtonEnabled(b, on)
        }
        val anyShown = showPct || showOsc || showDir
        val collapse = config.raw.optBoolean("collapsible_controls", false) && !on
        controls.visibility = if (anyShown && !collapse) VISIBLE else GONE
    }

    override fun onNotFound() {
        spin?.on = false
    }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        spin?.paused = paused
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        spin?.sync()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        spin?.sync()
    }

    /** `fan-oscillate-control.ts`: active tint when oscillating, overridden by disabled when `!isActive`. */
    private fun bindOscillateButton(button: FrameLayout, iconName: String, enabled: Boolean, active: Boolean) {
        button.isEnabled = enabled
        val iconColor = when {
            !enabled -> mushroomDisabled
            active -> color
            else -> ctx.theme.primaryTextColor
        }
        val bgColor = when {
            !enabled -> CardSurface.withAlpha(mushroomDisabled, 0.2f)
            active -> CardSurface.withAlpha(color, 0.2f)
            else -> CardSurface.withAlpha(ctx.theme.primaryTextColor, 0.05f)
        }
        (button.background as? GradientDrawable)?.setColor(bgColor)
        (button.getChildAt(0) as? MdiIconView)?.setIcon(iconName, iconColor)
    }

    private companion object {
        const val FEATURE_SET_SPEED = 1
        const val FEATURE_OSCILLATE = 2
        const val FEATURE_DIRECTION = 4
    }
}

internal object MushroomFanCardSpec : CardSpec(
    type = "custom:mushroom-fan-card",
    build = { if (HaGridSize.mushroomHasControls(card.type, card.raw, stateForBuild(card))) MushroomFanCardView(ctx, card) else TileCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
