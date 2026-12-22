/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.energy.EnergyRanges
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.web.HaPageStorage

/**
 * The preset last picked in the energy date picker, per collection, which the collection starts from the next time (HA's
 * `localStorage["energy-default-period-_<key>"]`): the one picked in Vitro, else the one Home Assistant's web UI holds on
 * this panel ([VitroCardContext.pageStorage], which picking one here leaves as it is), else none.
 */
internal class EnergyPresets(private val ctx: VitroCardContext) {
    private val storage by lazy { HaPageStorage.of(ctx.context) }

    private fun period(key: String) = "energy-default-period-_$key"
    private fun combined(key: String) = "energy-combine-sources-_$key"

    private fun item(name: String): String? = storage.kept(ctx.haBase, name)
        ?: runCatching { ctx.pageStorage() }.getOrNull()?.opt(name)?.toString()?.ifEmpty { null }

    fun get(key: String): String? = item(period(key))

    fun put(key: String, preset: EnergyRanges.Preset) = storage.keep(ctx.haBase, period(key), preset.key)

    /** Whether the collection's charts combine a type's sources, null when nobody has chosen (`energy-combine-sources-…`). */
    fun combine(key: String): Boolean? = item(combined(key))?.toBooleanStrictOrNull()

    fun putCombine(key: String, combine: Boolean) = storage.keep(ctx.haBase, combined(key), combine.toString())
}
