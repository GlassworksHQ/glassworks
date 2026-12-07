/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt

/**
 * Native `custom:mushroom-humidifier-card` (Mushroom 5.3.0, `src/cards/humidifier-card/`): the state and the current
 * humidity under the name, a purple icon while on, the action as a badge, a tap that toggles, and with
 * `show_target_humidity_control` a `mushroom-slider` for the target humidity (`humidifier.set_humidity`). Every layout,
 * info and icon type is the shared shell's ([MushroomShellCardView]).
 */
class MushroomHumidifierCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    /** `--rgb-state-humidifier` (`utils/theme.ts:80`), read while the card is built. */
    private val color = mushroomRgb(ctx, listOf("mush-rgb-state-humidifier", "mush-rgb-purple"), MUSH_PURPLE)
    private val showControl = config.raw.optBoolean("show_target_humidity_control", false)
    private var slider: HaHorizontalSliderView? = null

    // humidifier-card.ts:74-84 setConfig: `tap_action: toggle` unless the config sets one.
    override val defaultTapAction: String get() = "toggle"

    init {
        if (showControl) {
            // controls/humidifier-humidity-control.ts:38-51: a mushroom-slider from `min_humidity || 0` to
            // `max_humidity || 100` in steps of 1, in `--rgb-state-humidifier` on its 20 % track.
            val s = mushroomSlider(color) { frac ->
                val (min, max) = range(eid?.let { ctx.store[it] })
                // shared/slider.ts: `Math.round(percentageToValue(percentage) / step) * step`, kept on release.
                val h = (min + frac * (max - min)).roundToInt()
                callShowing({ it.copy(attributes = it.attributes + ("humidity" to h)) }, "humidifier", "set_humidity") { it.put("humidity", h) }
            }
            slider = s
            addCell(controlRow(), s, fill = true)
        }
        start()
    }

    /** `max_humidity || 100` and `min_humidity || 0`: JavaScript's `||`, so a 0 or a missing value takes the default. */
    private fun range(s: EntityState?): Pair<Float, Float> {
        val min = (s?.attributes?.get("min_humidity") as? Number)?.toFloat()?.takeIf { it != 0f } ?: 0f
        val max = (s?.attributes?.get("max_humidity") as? Number)?.toFloat()?.takeIf { it != 0f } ?: 100f
        return min to max
    }

    override fun render(s: EntityState?) {
        val active = s != null && mushroomActive(s)
        // base-card.ts:263-273 renderIcon (`.disabled=${!isActive}`) with humidifier-card.ts:191-194's purple shape.
        val icon = MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:air-humidifier"
        setShape(icon, color, active)
        if (appearance.iconType == "entity-picture") {
            setShapePicture(s?.let { (it.attributes["entity_picture_local"] as? String)?.ifEmpty { null } ?: it.entityPicture })
        }
        setSecondary(s?.let { stateLine(it) } ?: "…")
        // humidifier-card.ts:156-181 renderBadge: while available, the action's badge (`idle` a clock on
        // `--rgb-disabled`, any other action but `off` a water drop on `--rgb-state-humidifier`); the shell draws
        // base-card.ts's `mdi:help` while unavailable.
        val action = s?.attributes?.get("action")?.takeIf { it is String && it.isNotEmpty() } as String?
        if (s != null && s.state != "unavailable" && action != null && action != "off") {
            if (action == "idle") setBadge("mdi:clock-outline", mushroomDisabled) else setBadge("mdi:water-percent", color)
        }
        val sl = slider ?: return
        // humidifier-humidity-control.ts:42-50: `.value=${humidity}`, `.disabled=${!isAvailable}`,
        // `.inactive=${!isActive}` with `showActive`: the filled part in the disabled color while off.
        if (s != null) {
            val (min, max) = range(s)
            val target = (s.attributes["humidity"] as? Number)?.toFloat() ?: 0f
            val span = max - min
            sl.setValue(if (span != 0f) ((target - min) / span).coerceIn(0f, 1f) else 0f, active = active)
        }
        sl.isEnabled = s != null && s.state != "unavailable"
        // humidifier-card.ts:117-119 displayControls: `(!collapsible_controls || isActive(stateObj))`.
        collapseWhen(!active)
    }

    /**
     * humidifier-card.ts:106-113: HA's formatEntityState, then ` ⸱ ` and the current humidity as
     * formatEntityAttributeValue writes it ("41 %"... per the language's percent rule) unless the attribute is `null`.
     * A missing attribute isn't `null` (`undefined !== null`): it's written as HA writes a missing value, "Unknown".
     */
    internal fun stateLine(s: EntityState): String {
        val state = s.plainState()
        if (s.attributes.containsKey("current_humidity") && s.attributes["current_humidity"] == null) return state
        val current = s.attributes["current_humidity"]
        val humidity = if (current == null) HaText.ui("state.default.unknown").ifEmpty { "Unknown" }
            else HaStateDisplay.attributeValue(s, "current_humidity", current, ctx.haConfig())
        return state + MUSH_SEPARATOR + humidity
    }
}

internal object MushroomHumidifierCardSpec : CardSpec(
    type = "custom:mushroom-humidifier-card",
    build = { MushroomHumidifierCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
