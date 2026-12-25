/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.HaGridSize

/**
 * `custom:mushroom-fan-card` with controls: the percentage under the name, and the percentage slider (green), the
 * oscillate and the direction buttons Mushroom shows for `show_percentage_control`, `show_oscillate_control` and
 * `show_direction_control`.
 */
class MushroomFanCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    private val color = mushroomFanColor(ctx)
    private val row = controlRow()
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

    private val oscillate = if (config.raw.optBoolean("show_oscillate_control")) mushroomButton("mdi:arrow-oscillating", "Oscillate") {
        val on = eid?.let { ctx.store[it] }?.attributes?.get("oscillating") == true
        call("fan", "oscillate") { it.put("oscillating", !on) }
    } else null
    private val direction = if (config.raw.optBoolean("show_direction_control")) mushroomButton("mdi:rotate-right", "Direction") {
        val forward = eid?.let { ctx.store[it] }?.attributes?.get("direction") != "reverse"
        call("fan", "set_direction") { it.put("direction", if (forward) "reverse" else "forward") }
    } else null

    init {
        slider?.let { addCell(row, it, fill = true) }
        slider?.showWhileSliding({ eid?.let { ctx.store[it] } }, { s, at ->
            val step = stepOf(s)
            s.with("percentage", (Math.round(at * 100.0 / step) * step).coerceAtMost(100.0))
        }) { setSecondary(mushroomStateLine(config.type, it)) }
        listOfNotNull(oscillate, direction).forEach { b ->
            row.addView(b, LinearLayout.LayoutParams(if (slider == null) 0 else ctx.px(controlButtonWidth), ctx.px(controlHeight), if (slider == null) 1f else 0f).apply {
                if (row.childCount > 0) marginStart = ctx.px(controlGap)
            })
        }
        start()
    }

    override fun render(s: EntityState?) {
        val on = s?.isActive == true
        val icon = MdiIcons.resolveIconName(null, s)
        if (on) setShape(icon, color, true) else setShapeDisabled(icon)
        // `getPercentage`: whole.
        val pct = (s?.attributes?.get("percentage") as? Number)?.toDouble()?.roundToInt()
        setSecondary(s?.let { mushroomStateLine(config.type, it) } ?: "…")
        // TalkBack and keys move it one speed; a tenth of the track could round back to where it was.
        slider?.scale = SliderScale(0.0, 100.0, stepOf(s), "%", if (on) pct?.toDouble() else 0.0, whole = true, set = ::setPercentage)
        slider?.setValue(if (on && pct != null) (pct / 100.0).toFloat() else 0f, active = on)
        // fan-percentage-control.ts: `.disabled=${!isAvailable(entity)}`.
        slider?.isEnabled = s != null && s.state != "unavailable"
        collapseWhen(!on)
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
