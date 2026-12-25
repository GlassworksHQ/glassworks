/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.SignInNotStored
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.StoredAuth
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.discovery.HaDiscovery

/**
 * What [PocketSetupActivity] ends with: a home, and how the app gets in. [save] is the one place that writes it down, so
 * whoever keeps homes changes this and nothing else.
 */
internal class SetupHome(
    /** Its origin: "http://homeassistant.local:8123". */
    val url: String,
    /** How it was found: [HaDiscovery.SOURCE_MDNS] or [HaDiscovery.SOURCE_MANUAL]. */
    val source: String,
    /** Its own name, "" while nobody has said. */
    val name: String = "",
    /** The sign-in made in the setup, or null before that. */
    val auth: StoredAuth? = null,
    /** The dashboard that opens, by its path. Null: Home Assistant's default. */
    val dashboard: String? = null,
) {
    fun with(name: String = this.name, auth: StoredAuth? = this.auth, dashboard: String? = this.dashboard) = SetupHome(url, source, name, auth, dashboard)

    companion object {
        /**
         * Keeps [home]. On a first run it's called after each step with what's known by then, so that the setup goes on
         * where it was left. The install stays a fresh one until [dev.glassworks.pocket.FirstRun] says otherwise. False
         * when the sign-in couldn't be stored (Android's key store is out).
         */
        fun save(context: Context, home: SetupHome): Boolean {
            val prefs = KioskPrefs(context)
            HaAuth.init(context)
            val before = prefs.auth
            if (before != null && before != home.auth) end(context, prefs)
            prefs.setHaUrl(home.url, home.source)
            prefs.urlSetting = home.dashboard?.let { "${home.url}/$it" } ?: KioskPrefs.AUTO
            if (home.auth != null && home.auth != before) {
                try { prefs.auth = home.auth } catch (_: SignInNotStored) { return false }
                HaAuth.signInStored("setup-in")
            }
            return true
        }

        /** What a setup that was left has kept so far, or null. */
        fun saved(context: Context): SetupHome? {
            val prefs = KioskPrefs(context)
            val url = prefs.haUrl.ifEmpty { return null }
            return SetupHome(url, prefs.haUrlSource.ifEmpty { HaDiscovery.SOURCE_MANUAL }, auth = prefs.auth?.takeIf { it.isFor(url) })
        }

        /** Forgets it all, and ends its sign-in at Home Assistant too. */
        fun forget(context: Context) {
            val prefs = KioskPrefs(context)
            if (prefs.hasAuth) {
                HaAuth.init(context)
                end(context, prefs)
            }
            if (prefs.haUrl.isNotEmpty()) prefs.setHaUrl("", "")
            if (!prefs.isAutoUrl) prefs.urlSetting = KioskPrefs.AUTO
        }

        private fun end(context: Context, prefs: KioskPrefs) {
            val old = prefs.auth
            try { prefs.auth = null } catch (_: SignInNotStored) { return }
            HaAuth.signInStored("setup-out") // drops the token and the dashboards it had
            Dashboards.clear()
            prefs.dashboardsJson = ""
            if (old != null) Thread({ revoke(old) }, "setup-revoke").apply { isDaemon = true }.start()
        }

        /** Tests see it instead of the network. */
        internal var revoke: (StoredAuth) -> Unit = { HaTokenClient(UrlConnectionPoster(timeoutMs = 5_000)).revoke(it) }
    }
}
