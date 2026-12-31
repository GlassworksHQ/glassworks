/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.auth.OAuth
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.EnergyRanges
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.web.HaPageData
import dev.glassworks.web.HaPageStorage
import org.json.JSONArray
import org.json.JSONObject

/**
 * What's chosen on the energy cards, for the next time: in preferences of their own, per Home Assistant, and nothing but the
 * four kinds of value below, each checked as it's written and as it's read. Until something is chosen here it's what Home
 * Assistant's web UI has on this panel ([VitroCardContext.pageStorage]), which choosing here leaves as it is. The last one
 * chosen wins, wherever that was: a choice made here has its time beside it, and the web UI's has the one it was seen to
 * change at ([HaPageStorage.changedAt], #3595, #4057). What the device charts remember is apart for each [resource] (2027.1).
 */
internal class EnergyChoices(private val ctx: VitroCardContext, private val resource: String = EnergyPrefs.ELECTRICITY, private val clock: () -> Long = System::currentTimeMillis) {
    private val prefs by lazy { HaPageData.prefs(ctx.context, HaPageData.ENERGY_PREFS) }

    /** The preset a collection's period starts from, by HA's key. */
    fun period(collection: String): String? = read("period/$collection", periodKey(collection), ::preset)
    fun setPeriod(collection: String, preset: EnergyRanges.Preset) = write("period/$collection", preset.key, ::preset)

    /** Whether a collection's charts combine a type's sources; null when nobody has chosen. */
    fun combine(collection: String): Boolean? = read("combine/$collection", combineKey(collection), ::yesNo)?.toBooleanStrict()
    fun setCombine(collection: String, combine: Boolean) = write("combine/$collection", combine.toString(), ::yesNo)

    /** The devices chart's shape: `bar` or `pie`. */
    var shape: String?
        get() = read(named("shape"), web(SHAPE), ::shape)?.let { JSONArray("[$it]").getString(0) }
        set(v) = write(named("shape"), JSONObject.quote(v.orEmpty()), ::shape)

    /** The devices hidden in the donut's legend, by their statistics. */
    var hiddenInPie: Set<String>
        get() = hidden(named("hidden-pie"), web(HIDDEN_PIE))
        set(v) = write(named("hidden-pie"), JSONArray(v.toList()).toString(), ::statistics)

    /** The devices hidden in the hour-by-hour chart's legend. */
    var hiddenByHour: Set<String>
        get() = hidden(named("hidden-detail"), web(HIDDEN_BY_HOUR))
        set(v) = write(named("hidden-detail"), JSONArray(v.toList()).toString(), ::statistics)

    /** `storageKey` (resource-storage.ts): electricity keeps the names it had before there were others. */
    private fun web(name: String) = (if (resource == EnergyPrefs.ELECTRICITY) "energy" else resource) + "-" + name
    private fun named(name: String) = if (resource == EnergyPrefs.ELECTRICITY) name else "$name/$resource"

    private fun hidden(name: String, web: String): Set<String> =
        read(name, web, ::statistics)?.let(::JSONArray)?.let { a -> (0 until a.length()).mapTo(LinkedHashSet()) { a.getString(it) } } ?: emptySet()

    /** The later of [name] as it's kept (or as an earlier Vitro kept it under HA's own name [web]) and as HA's web UI has it. */
    private fun read(name: String, web: String, check: (String) -> String?): String? {
        val own = own(name) ?: return null
        val theirs = theirs(web, check)
        val kept = prefs.getString(own, null)?.let(check) ?: moveKept(own, web, check) ?: return theirs?.ifEmpty { null }
        val seen = if (theirs.isNullOrEmpty()) null else HaPageStorage.of(ctx.context).changedAt(ctx.haBase, web)
        // One nobody saw change was there before this could tell, and one it no longer has isn't a choice.
        return theirs.takeIf { seen != null && seen > prefs.getLong(AT + own, 0L) } ?: kept
    }

    private fun moveKept(own: String, web: String, check: (String) -> String?): String? {
        var moved: String? = null
        // Once per choice, so it can wait for the disk: the old one goes only after the new one is there.
        HaPageStorage.of(ctx.context).moveKept(ctx.haBase, web) { old ->
            moved = check(old)
            moved == null || !HaPageStorage.closed && prefs.edit().putString(own, moved).commit()
        }
        return moved
    }

    /** What HA's web UI has under [web], "" for nothing (or nothing that's a choice), or null when its storage can't be read. */
    private fun theirs(web: String, check: (String) -> String?): String? =
        runCatching { ctx.pageStorage() }.getOrNull()?.let { it.opt(web)?.toString()?.let(check).orEmpty() }

    private fun write(name: String, value: String, check: (String) -> String?) {
        // Nothing is kept from a factory reset to the restart, as of the page's copy.
        if (HaPageStorage.closed) return
        val own = own(name) ?: return
        val checked = check(value) ?: return
        prefs.edit().putString(own, checked).putLong(AT + own, clock()).remove(THEN + own).apply()
    }

    private fun own(name: String): String? = OAuth.origin(ctx.haBase)?.let { "$it/$name" }

    private companion object {
        /** Before a choice's name: when it was made. No name starts so, a collection's key can end in anything. */
        const val AT = "at:"

        /** An earlier Vitro's: what HA's web UI had when the choice was made. */
        const val THEN = "then:"
        const val SHAPE = "devices-graph-chart-type"
        const val HIDDEN_PIE = "devices-pie-hidden-stats"
        const val HIDDEN_BY_HOUR = "devices-hidden-stats"
        fun periodKey(collection: String) = "energy-default-period-_$collection"
        fun combineKey(collection: String) = "energy-combine-sources-_$collection"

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
