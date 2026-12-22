/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.energy.EnergyRanges
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.web.HaPageStorage

/**
 * What's chosen on the energy cards, under the names Home Assistant's own cards have in `localStorage`: as in Vitro, else as
 * Home Assistant's web UI has it on this panel ([VitroCardContext.pageStorage], which choosing here leaves as it is).
 */
internal class EnergyChoices(private val ctx: VitroCardContext) {
    private val storage by lazy { HaPageStorage.of(ctx.context) }

    operator fun get(name: String): String? = storage.kept(ctx.haBase, name)
        ?: runCatching { ctx.pageStorage() }.getOrNull()?.opt(name)?.toString()?.ifEmpty { null }

    operator fun set(name: String, value: String) = storage.keep(ctx.haBase, name, value)
}

/** The preset last picked in the energy date picker, per collection, which the collection starts from the next time, or none. */
internal class EnergyPresets(ctx: VitroCardContext) {
    private val choices = EnergyChoices(ctx)

    private fun period(key: String) = "energy-default-period-_$key"
    private fun combined(key: String) = "energy-combine-sources-_$key"

    fun get(key: String): String? = choices[period(key)]

    fun put(key: String, preset: EnergyRanges.Preset) { choices[period(key)] = preset.key }

    /** Whether the collection's charts combine a type's sources, null when nobody has chosen. */
    fun combine(key: String): Boolean? = choices[combined(key)]?.toBooleanStrictOrNull()

    fun putCombine(key: String, combine: Boolean) { choices[combined(key)] = combine.toString() }
}
