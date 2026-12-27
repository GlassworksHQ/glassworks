/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.compat.ShortcutDefaults
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.truthyText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.setGuardedClickListener

/**
 * HA 2026's `shortcut` card (`hui-shortcut-card`): a tile with an icon in `--tile-color` (the card's `color`, else
 * `--primary-color`) and no disc, its `label` (else its action's default, [ShortcutDefaults]) and `description`. The
 * whole card runs its actions, and is a button only when it has one.
 */
class ShortcutCardView(ctx: VitroCardContext, private val config: CardConfig) :
    HaTileLikeCardView(ctx, config.raw.optBoolean("vertical", false)) {
    private val raw = config.raw
    private val tap = ActionConfig.parse(raw.actionOf("tap_action"), "none")
    private val hold = ActionConfig.parse(raw.actionOf("hold_action"), "none")
    private val defaults = ShortcutDefaults.of(raw.actionOf("tap_action")) ?: ShortcutDefaults.NONE
    private fun color() = HaStateColor.cssColor(ctx, raw.truthyText("color")) ?: ctx.colorOverride("primary-color") ?: ctx.theme.primaryColor
    private val description = raw.truthyText("description")
    private val interactive: Boolean

    // hui-shortcut-card: `fixedInfoHeight = layout === "grid" && grid_options.rows !== "auto"`.
    override val fixedInfoHeight: Boolean
        get() = ctx.cardLayout == "grid" && raw.optJSONObject("grid_options")?.opt("rows") != "auto"

    init {
        val doubleTap = ActionConfig.doubleTap(raw)
        interactive = tap.action != "none" || hold.action != "none" || doubleTap != null
        bindContent()
        if (interactive) {
            isClickable = true
            applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
            setGuardedClickListener { ctx.performAction(tap, null) }
            bindHoldAction(hold, null)
            bindDoubleTapAction(doubleTap, null)
            VitroAccess.role(this, A11yRole.BUTTON)
        }
        val usesDynamicLabel = raw.truthyText("label") == null && defaults.kind in DYNAMIC_KINDS
        val usesDynamicIcon = raw.truthyText("icon") == null && defaults.kind == "area"
        if (usesDynamicLabel || usesDynamicIcon) observe(EntityStore.DISPLAY_KEY) { bindContent() }
    }

    private fun bindContent() {
        val label = raw.truthyText("label") ?: defaultLabel()
        setLines(label, description)
        paintIcon(raw.truthyText("icon") ?: defaultIcon(), color(), withDisc = false)
        ctx.onColors(iconView) { iconView.tintColor = color() }
        if (interactive) contentDescription = label
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        if (vertical) snapVerticalIcon()
    }

    private fun defaultLabel(): String = when (defaults.kind) {
        "area" -> HaDisplay.areaName(defaults.label) ?: defaults.label
        "device" -> HaDisplay.deviceName(defaults.label) ?: defaults.label
        "key" -> HaText.ui(defaults.label).ifEmpty { defaults.fallback }
        else -> defaults.label
    }

    private fun defaultIcon(): String =
        if (defaults.kind == "area") HaDisplay.areaIcon(defaults.label) ?: defaults.icon else defaults.icon

    private companion object {
        val DYNAMIC_KINDS = setOf("key", "area", "device")
    }
}

// ---------------------------------------------------------------------------------------------
// alert
// ---------------------------------------------------------------------------------------------

internal object ShortcutCardSpec : CardSpec(
    type = "shortcut",
    build = { ShortcutCardView(ctx, card) },
    masonry = MasonrySize.Static { if (raw.optBoolean("vertical", false)) 2 else 1 },
    // hui-toggle-group-card, hui-shortcut-card, hui-alert-card: one row, two vertical.
    gridDefaults = { HaGridSize(6, if (raw.optBoolean("vertical", false)) 2 else 1) },
    // hui-shortcut-card's `getGridOptions`: at least 6 columns and a row, or 3 and two vertical.
    gridMinimums = { if (raw.optBoolean("vertical", false)) HaGridSize(3, 2) else HaGridSize(6, 1) },
    // tileCardStyle: `ha-card { height: 100% }`, which a card pinned with card-mod's `position: fixed` resolves against
    // the viewport (a grid cell already stretches every card).
    fullHeight = true,
)
