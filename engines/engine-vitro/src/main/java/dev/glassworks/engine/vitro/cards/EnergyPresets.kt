/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import dev.glassworks.engine.vitro.energy.EnergyRanges
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.auth.OAuth

/**
 * The preset last picked in the energy date picker, per collection, which the collection starts from the next time (HA's
 * `localStorage["energy-default-period-_<key>"]`): the one picked in Vitro, else the one Home Assistant's web UI holds on
 * this panel ([VitroCardContext.pageStorage], which Vitro reads and never writes), else none.
 */
internal class EnergyPresets(private val ctx: VitroCardContext) {
    private val prefs = ctx.context.getSharedPreferences("vitro-energy-presets", Context.MODE_PRIVATE)

    /** Per Home Assistant, by its origin: never with a URL's credentials in it. */
    private fun at(key: String): String? = OAuth.origin(ctx.haBase)?.let { "$it/$key" }

    fun get(key: String): String? = at(key)?.let { prefs.getString(it, null) }
        ?: (runCatching { ctx.pageStorage() }.getOrNull()?.opt("energy-default-period-_$key") as? String)?.ifEmpty { null }

    fun put(key: String, preset: EnergyRanges.Preset) {
        at(key)?.let { prefs.edit().putString(it, preset.key).apply() }
    }
}
