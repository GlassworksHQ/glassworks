/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt

/**
 * Native `custom:mushroom-humidifier-card`: the humidity and target, a toggle on the icon, and with
 * `show_target_humidity_control` a target slider (`humidifier.set_humidity`, within `min_humidity`..`max_humidity`).
 */
class MushroomHumidifierCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    private var slider: HaHorizontalSliderView? = null

    init {
        shape.isClickable = true
        shape.contentDescription = HaText.ui("ui.card.common.toggle")
        if (!config.raw.has("icon_tap_action")) shape.setOnClickListener { call("humidifier", "toggle") }
        if (config.raw.optBoolean("show_target_humidity_control", false)) {
            val row = controlRow()
            val s = HaHorizontalSliderView(ctx, ctx.theme.activeColor("humidifier")) { frac ->
                val st = eid?.let { ctx.store[it] }
                val (min, max) = range(st)
                // humidifier-humidity-control.ts: mushroom-slider keeps the dropped humidity (callShowing).
                val h = (min + frac * (max - min)).roundToInt()
                callShowing({ it.copy(attributes = it.attributes + ("humidity" to h)) }, "humidifier", "set_humidity") { it.put("humidity", h) }
            }
            slider = s
            addCell(row, s, fill = true)
        }
        start()
    }

    private fun range(s: EntityState?): Pair<Float, Float> {
        val min = (s?.attributes?.get("min_humidity") as? Number)?.toFloat() ?: 0f
        val max = (s?.attributes?.get("max_humidity") as? Number)?.toFloat() ?: 100f
        return min to if (max > min) max else min + 1f
    }

    override fun render(s: EntityState?) {
        val on = s?.state == "on"
        val action = s?.attributes?.get("action") as? String
        setShape(if (action == "drying") iconOr("mdi:air-humidifier-off", "mdi:water") else iconOr("mdi:air-humidifier", "mdi:water"),
            ctx.theme.activeColor("humidifier"), on)
        val target = (s?.attributes?.get("humidity") as? Number)?.toInt()
        val currentH = (s?.attributes?.get("current_humidity") as? Number)?.toInt()
        val parts = listOfNotNull(
            s?.let { titleCase(it.state) },
            currentH?.let { "$it%" },
            target?.let { "Target $it%" }.takeIf { on },
        )
        setSecondary(parts.joinToString(" · ").ifEmpty { "…" })
        if (target != null) {
            val (min, max) = range(s)
            slider?.setValue(((target - min) / (max - min)).coerceIn(0f, 1f), active = on)
        }
        // humidifier-humidity-control.ts: `.disabled=${!isAvailable(entity)}`.
        slider?.isEnabled = s != null && s.state != "unavailable"
        collapseWhen(!on)
    }
}

// ---------------------------------------------------------------------------------------------------------------
// custom:mushroom-number-card
// ---------------------------------------------------------------------------------------------------------------

internal object MushroomHumidifierCardSpec : CardSpec(
    type = "custom:mushroom-humidifier-card",
    build = { MushroomHumidifierCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
