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
    private val row = controlRow()
    private val slider = if (config.raw.optBoolean("show_percentage_control")) mushroomSlider(GREEN) { frac ->
        val pct = (frac * 100f).roundToInt()
        // fan-percentage-control.ts: mushroom-slider keeps the dropped percentage (callShowing).
        val shown = { s: EntityState -> s.copy(state = if (pct == 0) "off" else "on", attributes = s.attributes + ("percentage" to pct)) }
        if (pct == 0) callShowing(shown, "fan", "turn_off") else callShowing(shown, "fan", "set_percentage") { it.put("percentage", pct) }
    } else null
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
        listOfNotNull(oscillate, direction).forEach { b ->
            row.addView(b, LinearLayout.LayoutParams(if (slider == null) 0 else ctx.px(42f), ctx.px(42f), if (slider == null) 1f else 0f).apply {
                if (row.childCount > 0) marginStart = ctx.px(12f)
            })
        }
        start()
    }

    override fun render(s: EntityState?) {
        val on = s?.isActive == true
        val icon = MdiIcons.resolveIconName(null, s)
        if (on) setShape(icon, GREEN, true) else setShapeDisabled(icon)
        val pct = (s?.attributes?.get("percentage") as? Number)?.toDouble()
        setSecondary(s?.let { mushroomStateLine(config.type, it) } ?: "…")
        slider?.setValue(if (on && pct != null) (pct / 100.0).toFloat() else 0f, active = on)
        // fan-percentage-control.ts: `.disabled=${!isAvailable(entity)}`.
        slider?.isEnabled = s != null && s.state != "unavailable"
        collapseWhen(!on)
    }

    private companion object {
        /** `--rgb-state-fan`: Mushroom's green. */
        val GREEN = 0xFF4CAF50.toInt()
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
