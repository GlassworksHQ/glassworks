/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.model.StrategyPanels

/** The dashboards (origin and path) HA's frontend draws, not Vitro, and why, for Settings → Labs. Main thread. */
internal class FrontendDashboards {
    /** Home Assistant has no config for them, Vitro doesn't draw what it has, or this user may not open them. */
    private val kept = HashMap<Pair<String?, String?>, String>()

    /**
     * Those whose config Home Assistant failed to read with an error that may pass (anything but `config_not_found`, after
     * the client's retries): HA's frontend shows them, with its own error, for now. Unlike [kept] they are Vitro's again on
     * the next connection or Reload dashboard ([retryFailed]).
     */
    private val failed = HashMap<Pair<String?, String?>, String>()

    // It's one or the other, whichever came last: a dashboard that failed can turn out to be admin-only.
    fun keep(dashboard: Pair<String?, String?>, why: String) {
        failed -= dashboard
        kept[dashboard] = why
    }

    fun fail(dashboard: Pair<String?, String?>, why: String) {
        kept -= dashboard
        failed[dashboard] = why
    }

    operator fun contains(dashboard: Pair<String?, String?>) = dashboard in kept || dashboard in failed
    fun failed(dashboard: Pair<String?, String?>) = dashboard in failed

    /** Why HA's frontend draws [dashboard], or null when it doesn't. */
    fun why(dashboard: Pair<String?, String?>): String? = failed[dashboard] ?: kept[dashboard]

    /** Vitro draws [dashboard], or asks for its config again on the next visit. */
    operator fun minusAssign(dashboard: Pair<String?, String?>) {
        kept -= dashboard
        failed -= dashboard
    }

    /** [dashboard] was edited, so Vitro may draw it now. Not one HA doesn't let this user open, whatever is in it. */
    fun edited(dashboard: Pair<String?, String?>) {
        if (why(dashboard) != VitroDrawing.ADMIN_ONLY) this -= dashboard
    }

    fun retryFailed() = failed.clear()

    /** Reload: a panel of [origin]'s Home Assistant that had nothing to show and is [listed] may have by now (Energy, set up since). */
    fun reload(origin: String?, listed: (panel: String) -> Boolean) {
        retryFailed()
        kept.entries.removeAll { (key, why) ->
            why == VitroDrawing.NO_CONFIG && key.first == origin && key.second.let { it in StrategyPanels.ALL && listed(it!!) }
        }
    }

    fun clear() {
        kept.clear()
        failed.clear()
    }
}
