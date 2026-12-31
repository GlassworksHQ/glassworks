/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import org.json.JSONObject
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.showRelativeOr
import dev.glassworks.engine.vitro.ui.styleVars
import kotlin.math.roundToInt

/** Mushroom's state separator in a secondary line ("Open ⸱ 100%"). */
internal const val MUSH_SEPARATOR = " \u2E31 "

/** Mushroom 5.3.0's `isActive` (`qo`): what its cards draw in color rather than with the disabled look. */
internal fun mushroomActive(s: EntityState): Boolean {
    if (s.domain in setOf("button", "input_button", "scene")) return s.state != "unavailable"
    if (s.state in setOf("unavailable", "unknown", "off")) return false
    return when (s.domain) {
        "cover", "valve" -> s.state != "closed" && s.state != "closing"
        "device_tracker", "person" -> s.state != "not_home"
        "media_player" -> s.state != "standby"
        "vacuum" -> s.state !in setOf("idle", "docked", "paused")
        "plant" -> s.state == "problem"
        else -> true
    }
}

/**
 * The icon color of Mushroom 5.3.0's entity, light, fan and cover cards (their `renderIcon`), or null for Mushroom's
 * `--rgb-disabled`: the entity card `--rgb-state-entity` (blue) while active, the light card `--rgb-state-light`
 * (orange, or the light's own color with `use_light_color`) while on, the fan card `--rgb-state-fan` (green) while on,
 * the cover card `--rgb-state-cover-open` (blue) while open or opening, else `--rgb-state-cover-closed`.
 */
internal fun mushroomIconColor(type: String, raw: org.json.JSONObject, s: EntityState?, ctx: VitroCardContext): Int? {
    if (s == null) return null
    return when (type) {
        // cover-card.ts `renderIcon`: `getStateColor`, a theme's color for closed too; only unavailable has the disabled look.
        "custom:mushroom-cover-card" -> if (s.state == "unavailable") null else mushroomCoverColor(ctx, s.state)
        "custom:mushroom-light-card" -> if (mushroomActive(s)) mushroomLightTint(ctx, raw, s) else null
        "custom:mushroom-fan-card" -> if (mushroomActive(s)) mushroomFanColor(ctx) else null
        else -> if (mushroomActive(s)) mushroomIconOption(ctx, raw) ?: mushroomEntityColor(ctx) else null
    }
}

/** Mushroom's `getEntityPicture` (`ha/data/entity.ts`): `entity_picture_local`, else `entity_picture`. */
internal fun mushroomPicture(s: EntityState): String? =
    (s.attributes["entity_picture_local"] as? String)?.ifEmpty { null } ?: s.entityPicture

/** The entity and light cards' `icon_color` (`computeRgbColor`), null when it's unset, empty or no color. */
private fun mushroomIconOption(ctx: VitroCardContext, raw: JSONObject): Int? =
    (raw.opt("icon_color") as? String)?.ifEmpty { null }?.let { mushroomRgbColor(ctx, it) }

/**
 * A light card's icon and brightness slider while on (light-card.ts `renderIcon`, `renderActiveControl`): the light's
 * own color with `use_light_color`, when it has one, else `icon_color`, else `--rgb-state-light`.
 */
internal fun mushroomLightTint(ctx: VitroCardContext, raw: JSONObject, s: EntityState?): Int =
    (if (raw.optBoolean("use_light_color", false)) s?.mushroomOwnColor() else null) ?: mushroomIconOption(ctx, raw) ?: mushroomLightColor(ctx)

/**
 * Whether [TileCardView] draws an entity, light, fan or cover card: one that asks for no control, with its icon, and its
 * name first. Every other look of `computeAppearance` is [MushroomShellCardView]'s, and so is a card with a control its
 * entity doesn't support now: a lamp that was unavailable as the page was built dims once it's back, and the tile
 * couldn't add its slider then.
 */
internal fun mushroomOnTile(card: CardConfig): Boolean = !HaGridSize.mushroomHasControls(card.type, card.raw) &&
    MushroomAppearance.of(card.raw).let { it.iconType == "icon" && it.primaryInfo == "name" }

/**
 * The state line Mushroom 5.3.0 writes under a card's name: HA's `formatEntityState` (no tile extras), except that
 * its light card shows the brightness whenever the light reports one, its fan card the percentage of a fan that is
 * on, and its cover card the state and a position that isn't 0 ("Open ⸱ 50%", "Closing ⸱ 30%").
 */
internal fun mushroomStateLine(type: String, s: EntityState): String {
    fun percent(n: Int) = "${HaFormat.formatNumber(n)}${HaFormat.blankBeforePercent(HaLocale.current)}%"
    val plain = s.plainState()
    return when (type) {
        "custom:mushroom-light-card" -> s.brightnessPct?.let { percent(it) } ?: plain
        "custom:mushroom-fan-card" -> (s.attributes["percentage"] as? Number)?.toDouble()?.takeIf { s.state == "on" }
            ?.let { percent(it.roundToInt()) } ?: plain
        "custom:mushroom-cover-card" -> (s.attributes["current_position"] as? Number)?.toDouble()?.roundToInt()
            ?.takeIf { it != 0 }?.let { plain + MUSH_SEPARATOR + percent(it) } ?: plain
        else -> plain
    }
}

/**
 * How opaque an icon's disc is: 20%, or 25% on Mushroom's light card in the light's own color (its `renderIcon`, with
 * `use_light_color` and an `rgb_color`).
 */
internal fun mushroomDisc(type: String, raw: JSONObject, s: EntityState?): Float =
    if (type == "custom:mushroom-light-card" && s?.attributes?.get("rgb_color") != null && raw.optBoolean("use_light_color", false)) 0.25f else 0.2f

/** Mushroom's `--rgb-state-light` (`--mush-rgb-state-light`, else its orange): a light that is on. */
internal fun mushroomLightColor(ctx: VitroCardContext): Int =
    mushroomRgb(ctx, listOf("mush-rgb-state-light", "mush-rgb-orange"), MUSH_ORANGE)

/**
 * `use_light_color` in Mushroom's light card and chip: the light's `rgb_color` through `improveColorContrast`
 * (`cards/light-card/utils.ts`), which draws a pale color at 40% saturation and a nearly white one at a value of 225, so
 * it stands out on a light card. Null without an `rgb_color`, whatever else the light reports.
 */
internal fun EntityState.mushroomOwnColor(): Int? {
    val (r, g, b) = (attributes["rgb_color"] as? List<*>)?.mapNotNull { (it as? Number)?.toFloat() }?.takeIf { it.size >= 3 } ?: return null
    val max = maxOf(r, g, b)
    val chroma = max - minOf(r, g, b)
    val saturation = if (max == 0f) 0f else chroma / max
    if (saturation >= 0.4f) return LightColor.pack(r.roundToInt(), g.roundToInt(), b.roundToInt())
    val value = if (saturation < 0.1f) 225f else max
    val s = if (saturation < 0.1f) saturation else 0.4f
    // hsv2rgb with the hue kept: each channel's share of the chroma stays the same.
    fun channel(c: Float) = (value * (1f - s * (if (chroma == 0f) 0f else (max - c) / chroma))).roundToInt()
    return LightColor.pack(channel(r), channel(g), channel(b))
}

/**
 * Shows the value under the finger in the card's text, as Mushroom's cards do on `mushroom-slider`'s `current-change`:
 * [show] gets the entity as [at] has it with the slider there, and the entity as it is once the drag ends.
 */
internal fun HaHorizontalSliderView.showWhileSliding(state: () -> EntityState?, at: (EntityState, Float) -> EntityState, show: (EntityState) -> Unit) {
    onSliding = { fraction -> state()?.let { show(if (fraction == null) it else at(it, fraction)) } }
}

/** [this] with [value] as its attribute [name]. */
internal fun EntityState.with(name: String, value: Any): EntityState = copy(attributes = attributes + (name to value))

/** An alarm's color in Mushroom's alarm card and chip (`alarm-control-panel-card/const.ts`), by its state's first word. */
internal fun mushroomAlarmColor(ctx: VitroCardContext, state: String): Int = when (state.substringBefore('_')) {
    "disarmed" -> mushroomRgb(ctx, listOf("mush-rgb-state-alarm-disarmed", "mush-rgb-info", "mush-rgb-blue"), MUSH_BLUE)
    "armed" -> mushroomRgb(ctx, listOf("mush-rgb-state-alarm-armed", "mush-rgb-success", "mush-rgb-green"), MUSH_GREEN)
    "triggered" -> mushroomRgb(ctx, listOf("mush-rgb-state-alarm-triggered", "mush-rgb-danger", "mush-rgb-red"), MUSH_RED)
    "unavailable" -> mushroomWarningColor(ctx)
    else -> mushroomRgb(ctx, listOf("mush-rgb-grey"), MUSH_GREY)
}

/** Mushroom's `shouldPulse` (`alarm-control-panel-card/utils.ts`). */
internal fun mushroomAlarmPulses(state: String): Boolean = state in setOf("arming", "triggered", "pending", "unavailable")

/**
 * How long a `mushroom-input-number` waits after the last press of − or + before it sends, ms: `--input-number-debounce` as
 * `card_mod` sets it on the card, else the theme's `--mush-input-number-debounce`; 2 s without a number, and 0 is at once.
 */
internal fun mushroomInputWait(ctx: VitroCardContext, raw: JSONObject): Long {
    val css = cardModVar(raw, ctx.styleVars(), "input-number-debounce") ?: ctx.styleVars()["mush-input-number-debounce"]
    return AutoEntitiesFilter.jsParseFloat(css).takeUnless { it.isNaN() }?.toLong()?.coerceAtLeast(0) ?: 2_000L
}

/**
 * `mushroom-slider`'s `--slider-threshold`, CSS px: what `card_mod` sets on the card itself, else the theme's
 * `--mush-slider-threshold`, which Mushroom's `:host` reads it from (theme.ts); 10 without a number.
 */
internal fun mushroomSlideAfter(ctx: VitroCardContext, raw: JSONObject): Float {
    val css = cardModVar(raw, ctx.styleVars(), "slider-threshold") ?: ctx.styleVars()["mush-slider-threshold"]
    return AutoEntitiesFilter.jsParseFloat(css).toFloat().takeUnless { it.isNaN() } ?: SliderTouch.PAN
}

private val NO_MUSHROOM_RELATIVE: (EntityState, Long) -> String? = { _, _ -> null }

/**
 * Mushroom 5.3.0 `computeInfoDisplay` (`utils/info.ts`) for the `secondary_info` of a [type] card on [TileCardView]: `name`, `state`, `last-changed`, `last-updated`, or `none`.
 */
internal fun bindMushroomSecondary(
    ctx: VitroCardContext,
    type: String,
    view: TextView,
    info: String,
    s: EntityState?,
    name: String,
) {
    val relative = when (info) {
        "state" -> TimestampText.MUSHROOM
        "last-changed" -> TimestampText.LAST_CHANGED
        "last-updated" -> TimestampText.LAST_UPDATED
        else -> NO_MUSHROOM_RELATIVE
    }
    val otherwise = when (info) {
        "name" -> name
        "state" -> s?.let { mushroomStateLine(type, it) } ?: "…"
        else -> ""
    }
    ctx.showRelativeOr(view, s, otherwise, relative)
    view.visibility = if (info == "none" || view.text.isNullOrEmpty()) View.GONE else View.VISIBLE
}
