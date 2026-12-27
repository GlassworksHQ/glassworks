/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.dashboard

import java.util.concurrent.CopyOnWriteArrayList

/**
 * The latest Lovelace dashboard list, reported by the HA frontend in the GeckoView
 * (assets/extension/content.js → MainActivity) and consumed by the ESPHome "Dashboard" select
 * (PanelDevice). Process-wide; listeners run on the reporting thread.
 */
object Dashboards {
    @Volatile var latest: List<Dashboard>? = null
        private set

    private val listeners = CopyOnWriteArrayList<(List<Dashboard>) -> Unit>()

    fun addListener(l: (List<Dashboard>) -> Unit) { listeners += l }
    fun removeListener(l: (List<Dashboard>) -> Unit) { listeners -= l }

    fun report(list: List<Dashboard>) {
        latest = list
        notify(list)
    }

    internal fun setLatest(list: List<Dashboard>) {
        latest = list
    }

    internal fun notify(list: List<Dashboard>) {
        listeners.forEach { runCatching { it(list) } }
    }

    /** Notifies listeners only if [list] is still the active [latest] instance (guards deferred delivery after clear). */
    internal fun notifyIfCurrent(list: List<Dashboard>) {
        if (latest === list) notify(list)
    }

    /** Clears the in-memory list (e.g. on sign-out so a new account fetches its own). */
    fun clear() {
        latest = null
    }
}
