/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.BubbleMenu
import dev.glassworks.engine.vitro.ui.VitroCardContext

internal interface BubbleSubMenu {
    fun open()
    fun close()
    fun refresh()
    fun selectedIcon(s: EntityState): String?
}

/**
 * A Bubble sub-button's menu while it's open (3.4.3, components/dropdown: create.js and changes.js), under [anchor]. The
 * selected option follows the entity. The menu closes when its options change or the entity goes: what a finger is on
 * then is another option, or none. [opened]: it opened or closed.
 */
internal class BubbleMenuPopup(
    private val ctx: VitroCardContext, private val menu: BubbleMenu, private val anchor: View, private val colors: BubbleColors,
    private val opened: (Boolean) -> Unit,
) : BubbleSubMenu {
    private val popup = HaDropdownPopup()
    private var options = emptyList<Any>()

    override fun open() {
        val s = ctx.store[menu.entity] ?: return
        options = menu.options(s).ifEmpty { return }
        popup.options(
            anchor, ctx.theme, options.map { it to label(s, it) }, options.getOrNull(menu.indexIn(options, menu.selected(s))), colors.menu(),
            icon = { icon(s, it) }, closed = { opened(false) }, pick = ::choose,
        )
        if (popup.isOpen) opened(true)
    }

    override fun close() = popup.dismiss()

    /** The entity changed. */
    override fun refresh() {
        if (!popup.isOpen) return
        val s = ctx.store[menu.entity]
        if (s == null || menu.options(s) != options) return close()
        popup.mark(menu.indexIn(options, menu.selected(s)))
    }

    /** `_handleSelect`: the option it has already sends nothing. */
    private fun choose(option: Any) {
        val s = ctx.store[menu.entity] ?: return
        if (menu.indexIn(listOf(option), menu.selected(s)) == 0 || option !in menu.options(s)) return
        val call = menu.call(option)
        ctx.callOptimistic(null, call.domain, call.service, call.data)
    }

    /** `getTranslatedAttribute`. */
    private fun label(s: EntityState, option: Any): String {
        val text = menu.nameOf?.let { HaStateDisplay.attributeValue(s, it, option, ctx.haConfig()) } ?: HaStateDisplay.formatEntityState(s.copy(state = jsString(option)))
        return if (menu.tidies) text.replace('_', ' ').replaceFirstChar { it.uppercaseChar() } else text
    }

    /** The icon of the option [s] has, which the sub-button shows without an icon of its own (`syncDynamicOptionIcon`). */
    override fun selectedIcon(s: EntityState): String? = menu.selected(s)?.let { icon(s, it) }

    /** `getOptionIcon`. */
    private fun icon(s: EntityState, option: Any): String? =
        if (menu.isHvac) HVAC_ICONS[option] ?: "mdi:fan"
        else menu.iconOf?.let { HaDisplay.attributeIcon(s, it, jsString(option), HaRelease.has(HaChange.GROUP_ATTRIBUTE_VALUES, ctx.haConfig())) }

    private companion object {
        /** `getHvacModeIcon`. */
        val HVAC_ICONS = mapOf(
            "auto" to "mdi:thermostat-auto", "cool" to "mdi:snowflake", "heat" to "mdi:fire", "heat_cool" to "mdi:sun-snowflake-variant",
            "dry" to "mdi:water-percent", "fan_only" to "mdi:fan", "off" to "mdi:power",
        )
    }
}
