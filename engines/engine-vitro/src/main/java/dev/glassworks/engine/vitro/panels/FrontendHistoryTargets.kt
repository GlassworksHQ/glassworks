/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.content.Context
import dev.glassworks.auth.OAuth
import dev.glassworks.web.HaPageData

/**
 * The History targets HA's frontend has shown (#1736), per Home Assistant, kept between app starts: where HA's stored
 * source filters may apply, so the native panel leaves them to it.
 *
 * HA's History panel keeps its last targets and its Type and Integrations filters in the page's storage
 * (`historySourceFilters`, `ha-panel-history.ts` `willUpdate`), and narrows a URL's targets by those filters when they
 * equal the stored targets (`historyLogbookTargetsEqual`: each key's list, in order). Vitro can't read that storage. It
 * can see the targets, though: HA stores them only as the user picks them, and the panel then writes them into its URL
 * (`_updatePath`), which the fallback page reports ([NativePanels.sawFrontend]). Targets never in such a URL can't be the
 * stored ones, so no stored filter applies to them; any that were, Vitro hands to HA's frontend.
 *
 * Each Home Assistant has its own page storage, so its own record (its origin). The record keeps the newest [MAX] sets
 * of each; once one went out, a set not in the record may be one that did, so every set counts as shown there from
 * then on. The factory reset clears it ([HaPageData.forget]). Storage the page kept from before this record began
 * isn't in it: a known gap, noted where the panel ships.
 */
internal class FrontendHistoryTargets(private val memory: Memory) {
    /** Where the record lives: the app's preferences, or a test's map. Entries are [entry]s and [overflow] marks. */
    interface Memory {
        fun load(): List<String>
        fun save(keys: List<String>)
    }

    private val lock = Any()

    /** HA's frontend is at [url]: the History panel's targets, if any, are recorded for its HA (the newest last). */
    fun saw(url: String) {
        if (!HistoryQuery.isHistory(url)) return
        val origin = originOf(url)
        val entry = key(HistoryQuery.of(url, 0L))?.let { entry(origin, it) } ?: return
        synchronized(lock) {
            val all = memory.load().filter { it != entry }
            val (marks, entries) = all.partition { it.startsWith(MARK) }
            val mine = entries.filter { it.startsWith("$origin|") } + entry
            val kept = mine.takeLast(MAX)
            val overflowed = mine.size > kept.size && overflow(origin) !in marks
            memory.save(marks + listOfNotNull(overflow(origin).takeIf { overflowed }) + entries.filterNot { it.startsWith("$origin|") } + kept)
        }
    }

    /**
     * True when HA's stored sources may apply to [query] on [url]'s HA: its frontend has shown those targets (its stored
     * filters may narrow them), or, for a URL without targets (HA opens it on its stored targets), it has shown any.
     * Once that HA's record overflowed, any.
     */
    fun shown(url: String, query: HistoryQuery): Boolean {
        val origin = originOf(url)
        val all = synchronized(lock) { memory.load() }
        if (overflow(origin) in all) return true
        val key = key(query) ?: return all.any { it.startsWith("$origin|") }
        return entry(origin, key) in all
    }

    companion object {
        /** The target sets kept for each Home Assistant; the oldest go first. */
        const val MAX = 64

        private const val KEY = "history_frontend_targets"

        /** Marks a Home Assistant whose record dropped a set ([overflow]). */
        private const val MARK = "!"

        /** [url]'s Home Assistant, as its page storage is keyed (its origin); "" for a path alone. */
        private fun originOf(url: String): String = OAuth.origin(url).orEmpty()

        private fun entry(origin: String, key: String) = "$origin|$key"

        private fun overflow(origin: String) = "$MARK$origin"

        /** [query]'s targets as HA compares them (each key's list, in order), or null with none. */
        fun key(query: HistoryQuery): String? = HistoryQuery.TARGET_KEYS
            .mapNotNull { k -> query.targets[k]?.takeIf { it.isNotEmpty() }?.let { "$k=" + it.joinToString(",") } }
            .takeIf { it.isNotEmpty() }?.joinToString("&")

        /** A record in memory that starts empty: a fresh app's (the parity harness, tests). */
        fun fresh(): FrontendHistoryTargets = FrontendHistoryTargets(object : Memory {
            private var kept = emptyList<String>()
            override fun load(): List<String> = kept
            override fun save(keys: List<String>) { kept = keys }
        })

        /** The record in [context]'s app preferences ([HaPageData.PANEL_PREFS], which the factory reset clears). */
        fun of(context: Context): FrontendHistoryTargets {
            val prefs = context.applicationContext.getSharedPreferences(HaPageData.PANEL_PREFS, Context.MODE_PRIVATE)
            return FrontendHistoryTargets(object : Memory {
                override fun load(): List<String> = prefs.getString(KEY, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
                override fun save(keys: List<String>) { prefs.edit().putString(KEY, keys.joinToString("\n")).apply() }
            })
        }
    }
}
