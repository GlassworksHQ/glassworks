/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.vitro.energy.EnergyRanges
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.web.HaPageData
import dev.glassworks.web.HaPageStorage
import org.json.JSONArray
import org.json.JSONObject

/**
 * What's chosen on the energy cards, for the next time: in preferences of their own, per Home Assistant, and nothing but the
 * four kinds of value below, each checked as it's written and as it's read. Until something is chosen here it's what Home
 * Assistant's web UI has on this panel ([VitroCardContext.pageStorage]), which choosing here leaves as it is.
 */
internal class EnergyChoices(private val ctx: VitroCardContext) {
    private val prefs by lazy { ctx.context.getSharedPreferences(HaPageData.ENERGY_PREFS, Context.MODE_PRIVATE) }

    /** The preset a collection's period starts from, by HA's key. */
    fun period(collection: String): String? = read("period/$collection", "energy-default-period-_$collection", ::preset)
    fun setPeriod(collection: String, preset: EnergyRanges.Preset) = write("period/$collection", preset.key, ::preset)

    /** Whether a collection's charts combine a type's sources; null when nobody has chosen. */
    fun combine(collection: String): Boolean? = read("combine/$collection", "energy-combine-sources-_$collection", ::yesNo)?.toBooleanStrict()
    fun setCombine(collection: String, combine: Boolean) = write("combine/$collection", combine.toString(), ::yesNo)

    /** The devices chart's shape: `bar` or `pie`. */
    var shape: String?
        get() = read("shape", "energy-devices-graph-chart-type", ::shape)?.let { JSONArray("[$it]").getString(0) }
        set(v) = write("shape", JSONObject.quote(v.orEmpty()), ::shape)

    /** The devices hidden in the donut's legend, by their statistics. */
    var hiddenInPie: Set<String>
        get() = hidden("hidden-pie", "energy-devices-pie-hidden-stats")
        set(v) = write("hidden-pie", JSONArray(v.toList()).toString(), ::statistics)

    /** The devices hidden in the hour-by-hour chart's legend. */
    var hiddenByHour: Set<String>
        get() = hidden("hidden-detail", "energy-devices-hidden-stats")
        set(v) = write("hidden-detail", JSONArray(v.toList()).toString(), ::statistics)

    private fun hidden(name: String, web: String): Set<String> =
        read(name, web, ::statistics)?.let(::JSONArray)?.let { a -> (0 until a.length()).mapTo(LinkedHashSet()) { a.getString(it) } } ?: emptySet()

    /** [name] as it's kept, else as an earlier Vitro kept it under HA's own name [web], else as HA's web UI has it. */
    private fun read(name: String, web: String, check: (String) -> String?): String? {
        val own = own(name) ?: return null
        prefs.getString(own, null)?.let(check)?.let { return it }
        var moved: String? = null
        // Once per choice, so it can wait for the disk: the old one goes only after the new one is there.
        HaPageStorage.of(ctx.context).moveKept(ctx.haBase, web) { old ->
            moved = check(old)
            moved == null || !HaPageStorage.closed && prefs.edit().putString(own, moved).commit()
        }
        return moved ?: runCatching { ctx.pageStorage() }.getOrNull()?.opt(web)?.toString()?.let(check)
    }

    private fun write(name: String, value: String, check: (String) -> String?) {
        // Nothing is kept from a factory reset to the restart, as of the page's copy.
        if (HaPageStorage.closed) return
        prefs.edit().putString(own(name) ?: return, check(value) ?: return).apply()
    }

    private fun own(name: String): String? = OAuth.origin(ctx.haBase)?.let { "$it/$name" }

    private companion object {
        const val MOST = 500
        const val LONGEST = 255

        fun preset(v: String): String? = EnergyRanges.Preset.of(v)?.key
        fun yesNo(v: String): String? = v.toBooleanStrictOrNull()?.toString()
        fun shape(v: String): String? = when (json(v)) { "bar" -> "\"bar\""; "pie" -> "\"pie\""; else -> null }
        fun statistics(v: String): String? = (json(v) as? JSONArray)?.let { a ->
            JSONArray((0 until a.length()).mapNotNull { a.opt(it) as? String }.filter { it.length <= LONGEST }.take(MOST)).toString()
        }

        private fun json(v: String): Any? = runCatching { JSONArray("[$v]").opt(0) }.getOrNull()
    }
}
