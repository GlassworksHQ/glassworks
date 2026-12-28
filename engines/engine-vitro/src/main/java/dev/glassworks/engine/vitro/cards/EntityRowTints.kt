/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.text.TextPaint
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.Locale

/** A disabled plain ha-icon-button sets its own color and Web Awesome halves its opacity. */
internal fun VitroCardContext.disabledRowIcon(): Int {
    val color = colorOverride("ha-color-on-disabled-quiet") ?: return LightCardView.disabledButtonColor(theme)
    return CardSurface.withAlpha(color, 0.5f * Color.alpha(color) / 255f)
}

/** Both hui-divider-row and hui-section-row draw the same line. */
internal fun VitroCardContext.rowDivider() = View(context).apply {
    fun tint() = componentInk("entities-divider-color") ?: colorOverride("divider-color") ?: theme.dividerColor
    setBackgroundColor(tint())
    onColors(this) { setBackgroundColor(tint()) }
}

/**
 * state-badge's icon color on a row with a control: `--state-unavailable-color` when unavailable, else HA's
 * `stateColorCss` for the state-colored domains among them (a lock's locked, unlocked and jammed colors, a
 * running script's and an active media player's color), where an inactive state (`--state-inactive-color: initial` in the badge)
 * keeps `--state-icon-color`.
 */
internal fun controlRowTint(ctx: VitroCardContext, s: EntityState?): Int {
    if (s == null) return ctx.iconInk
    if (s.state == "unavailable") return HaStateColor.of(ctx, s) ?: ctx.iconInk
    if (s.domain != "lock" && s.domain != "script" && s.domain != "media_player") return ctx.iconInk
    val key = s.state.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_")
    val activeKey = if (s.isActive) "active" else "inactive"
    val props = buildList {
        s.deviceClass?.let { add("state-${s.domain}-$it-$key-color") }
        add("state-${s.domain}-$key-color")
        add("state-${s.domain}-$activeKey-color")
        if (s.isActive) add("state-active-color")
    }
    for (p in props) HaStateColor.property(ctx, p)?.let { return it }
    return ctx.iconInk
}

/**
 * state-badge's icon color on an entity row: hui-entities-card gives its rows `color: "state"` (its default,
 * the only one the compat rule claims), so the badge takes `stateColorCss` (`--state-unavailable-color` when
 * unavailable, an inactive state keeping `--state-icon-color`), then `rgb_color`, then the climate's
 * `hvac_action`, under the brightness filter (`stateColorBrightness`): a dimmed light's icon is darker.
 */
internal fun rowBadgeTint(ctx: VitroCardContext, s: EntityState?): Int =
    stateColorBrightness(s, HaStateColor.icon(ctx, s, hvacOverRgb = true))

internal fun VitroCardContext.followRowField(value: TextView, arrow: MdiIconView) = onColors(value) {
    value.setTextColor(primaryInk)
    arrow.tintColor = secondaryInk
}

internal inline fun VitroCardContext.followRow(row: EntityRowView, paint: TextPaint, crossinline tint: () -> Int) = onColors(row) {
    paint.color = cardInk
    row.recolor(paint.color, tint())
}

internal inline fun VitroCardContext.followRow(
    row: View, name: TextView, value: TextView?, secondary: TextView?, icon: MdiIconView, crossinline tint: () -> Int,
) = onColors(row) {
    name.setTextColor(cardInk)
    if ((value as? GeckoUnderlineText)?.underlineAll != true) value?.setTextColor(cardInk)
    secondary?.setTextColor(secondaryInk)
    icon.tintColor = tint()
}
