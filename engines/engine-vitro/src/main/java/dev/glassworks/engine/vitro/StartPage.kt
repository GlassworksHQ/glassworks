/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.auth.OAuth
import dev.glassworks.engine.vitro.model.LovelaceParser

/** The dashboard the panel is set to, and the way back to it from a page HA's frontend draws. Main thread. */
internal class StartPage(
    /** The address in the settings. */
    private val setting: () -> String?,
    /** Where Home Assistant's `/` leads ([RootPanel]). */
    private val root: RootPanel,
    /** The native view the page showed last. */
    private val lastNative: () -> String?,
    /** Whether HA's frontend draws an address. */
    private val isWebDashboard: (String) -> Boolean,
    /** Whether an address opens what the page shows now. */
    private val shows: (String) -> Boolean,
) {
    /** The origin whose Home Assistant sent Overview to its Home panel ([homeInstead]): Back and Reload go there. */
    var overviewHome: String? = null

    private fun address(): String? = setting()?.let { root.at(it) ?: it }

    /**
     * The dashboard the panel is set to, when it's one Vitro draws. Not on a host java.net.URI reads none from
     * (`home_assistant`): a load sends those to HA's frontend.
     */
    private fun configured(): String? =
        address()?.takeIf { LovelaceParser.isDashboardUrl(it) && OAuth.origin(it) != null && !isWebDashboard(it) }

    /** That dashboard as it opens: Overview HA sends to its Home panel is that panel. */
    fun native(): String? = configured()?.let { homeInstead(it, overviewHome) }

    /**
     * The native dashboard a fallback page returns to with no history to go back through, else the dashboard the
     * panel is set to even when HA's frontend draws it (no config: a strategy, an auto-generated Overview), so Back
     * never strands the panel on another of HA's pages. Not once that is the page: Back has nowhere else to go
     * ([orThePage]: Reload's, a native view or dashboard, the page itself too, which it tries again natively; else
     * Reload reloads HA's page). Overview HA sends to its Home panel is that panel ([homeInstead], [landsOn]).
     */
    fun returnTarget(orThePage: Boolean = false): String? =
        if (orThePage) lastNative()?.takeUnless(isWebDashboard) ?: native()
        else listOf(lastNative()?.takeUnless(isWebDashboard), configured(), address())
            .mapNotNull { it?.let { t -> homeInstead(t, overviewHome) } }.firstOrNull { !shows(it) }
}
