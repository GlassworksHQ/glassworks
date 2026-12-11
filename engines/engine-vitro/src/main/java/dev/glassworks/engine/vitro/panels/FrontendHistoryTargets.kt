/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import android.content.Context

/**
 * The History targets HA's frontend has shown (#1736), kept between app starts: where HA's stored source filters may
 * apply, so the native panel leaves them to it.
 *
 * HA's History panel keeps its last targets and its Type and Integrations filters in the page's storage
 * (`historySourceFilters`, `ha-panel-history.ts` `willUpdate`), and narrows a URL's targets by those filters when they
 * equal the stored targets (`historyLogbookTargetsEqual`: each key's list, in order). Vitro can't read that storage. It
 * can see the targets, though: HA stores them only as the user picks them, and the panel then writes them into its URL
 * (`_updatePath`), which the fallback page reports ([NativePanels.sawFrontend]). Targets never in such a URL can't be the
 * stored ones, so no stored filter applies to them; any that were, Vitro hands to HA's frontend.
 *
 * Storage the page kept from before this record began isn't in it: a known gap, noted where the panel ships.
 */
internal class FrontendHistoryTargets(private val memory: Memory) {
    /** Where the record lives: the app's preferences, or a test's map. */
    interface Memory {
        fun load(): List<String>
        fun save(keys: List<String>)
    }

    private val lock = Any()

    /** HA's frontend is at [url]: the History panel's targets, if any, are recorded (the newest last). */
    fun saw(url: String) {
        if (!HistoryQuery.isHistory(url)) return
        val key = key(HistoryQuery.of(url, 0L)) ?: return
        synchronized(lock) {
            val keys = memory.load().filter { it != key } + key
            memory.save(keys.takeLast(MAX))
        }
    }

    /**
     * True when HA's stored sources may apply to [query]: HA's frontend has shown its targets (its stored filters may
     * narrow them), or, for a URL without targets (HA opens it on its stored targets), it has shown any.
     */
    fun shown(query: HistoryQuery): Boolean {
        val keys = synchronized(lock) { memory.load() }
        val key = key(query) ?: return keys.isNotEmpty()
        return key in keys
    }

    companion object {
        /** Enough for every target set a user goes back to; the oldest go first. */
        const val MAX = 64

        private const val PREFS = "vitro_native_panels"
        private const val KEY = "history_frontend_targets"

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

        /** The record in [context]'s app preferences. */
        fun of(context: Context): FrontendHistoryTargets {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return FrontendHistoryTargets(object : Memory {
                override fun load(): List<String> = prefs.getString(KEY, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
                override fun save(keys: List<String>) { prefs.edit().putString(KEY, keys.joinToString("\n")).apply() }
            })
        }
    }
}
