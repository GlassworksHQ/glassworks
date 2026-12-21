/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText

/**
 * A device screen's strings (#2882): Vitro's start installs HA's strings from the cache of the frontend build this
 * origin served last, and after the run's fake switched HA releases (tools/vitro-parity/lib/fakerelease.mjs) that is
 * the other release's build. A screen of that release counts only once Vitro holds the strings of the build its HA
 * serves now (the batch's `frontendApp`, HaFrontend.appliedApp).
 */
object FrontendStringsGate {
    /** A recorder panel keeps the labels it reads on mount. The cached device language can arrive
     * before the profile, and the profile before its translated strings. Wait for all three to agree. */
    fun panelReady(profile: String?): Boolean {
        val language = HaLocale.current.language
        val expected = profile?.let { HaLocale.findAvailableLanguage(it) } ?: language
        return language == expected && HaText.language == expected &&
            !HaText.installed()["ui.panel.history.sources"].isNullOrEmpty()
    }

    /**
     * Null once [applied] names [want] (at once without one), polling every [stepMs]; else, after [timeoutMs], why not.
     */
    fun await(want: String?, applied: () -> String?, now: () -> Long, sleep: (Long) -> Unit, timeoutMs: Long, stepMs: Long = 100): String? {
        if (want == null) return null
        val t0 = now()
        while (true) {
            val got = applied()
            if (got == want) return null
            if (now() - t0 >= timeoutMs) return "Vitro's strings are frontend ${got ?: "none"}'s, not $want's (the build its HA serves) after $timeoutMs ms"
            sleep(stepMs)
        }
    }
}
