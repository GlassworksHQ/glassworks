/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import dev.glassworks.engine.EngineSettings

/** Gecko's list of hosts whose plain http pages are secure contexts, so they get the microphone, while Gecko runs. */
internal interface SecureHosts {
    /** Gecko goes by [list] ([listOf]) for every page that loads from then on: [done], with the problem if there is one. */
    fun allow(list: String, done: (problem: Throwable?) -> Unit)

    /** Takes away a list someone saved in Gecko's profile (about:config), which would count for more than the app's. */
    fun clearSaved()

    companion object {
        const val PREF = "dom.securecontext.allowlist"

        /** The one place that writes the list: for the prefs file Gecko starts with, and for [allow]. Gecko's host of an IPv6 address has no brackets. */
        fun listOf(s: EngineSettings): String = s.secureHosts.joinToString(",") { it.removeSurrounding("[", "]") }
    }
}
