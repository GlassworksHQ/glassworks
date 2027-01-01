/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.KioskPrefs
import dev.glassworks.auth.OAuth

/**
 * What the settings the app reads only as it starts were then. The menu offers a restart while one is something else now, whoever
 * changed it (the menu, the Manage page, Home Assistant), and not once it's put back.
 */
object AtStart {
    /** Whether this is the one that knows about the row called [name], by its key or its title. */
    internal fun knows(name: String) =
        name == CoreSettings.VITRO_KEY || name == settingsText("settings.dashboard.zoom") || name == settingsText("settings.dashboard.hosts")

    @Volatile private var was: List<Any>? = null
    /** The address setting the dashboard was last loaded with: the browser takes on another one without a restart. */
    @Volatile private var loaded: String? = null

    /** At process start, once it's settled whether Vitro draws. */
    fun take(prefs: KioskPrefs) { was = now(prefs); loaded = null }

    /** The dashboard loads, by the address set now. */
    fun loads(prefs: KioskPrefs) { loaded = address(prefs) }

    /** Which Home Assistant is set: the dashboard within it is picked without a restart, and where an automatic one is found isn't a setting. */
    private fun address(prefs: KioskPrefs) = if (prefs.isAutoUrl) KioskPrefs.AUTO else OAuth.origin(prefs.urlSetting) ?: prefs.urlSetting

    fun changed(prefs: KioskPrefs): Boolean =
        was.let { it != null && it != now(prefs) } || loaded.let { it != null && it != address(prefs) }

    private fun now(prefs: KioskPrefs) = listOf(prefs.zoom, TrustedHosts.saved(prefs.extraSecureHosts).toSet(), prefs.vitroEnabled)
}
