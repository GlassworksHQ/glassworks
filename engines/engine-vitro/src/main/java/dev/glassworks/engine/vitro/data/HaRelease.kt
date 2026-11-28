/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/**
 * Which Home Assistant release the panel talks to, so Vitro draws what that release's frontend draws: HA's frontend
 * ships with core, so a user on 2026.11 sees 2026.11's cards. Vitro follows the newest frontend (the parity harness's
 * pin), and keeps an older release's look where a change is cheap to keep (see the engine README's "HA 2026.12" notes).
 *
 * The version is `get_config`'s `version` ("2026.12.0", "2026.12.0b2", "2026.12.0.dev…"). A config that doesn't say
 * (not connected yet, a test without one) counts as the newest release.
 */
object HaRelease {
    /** True when [version] is [year].[month] or later, or unknown. A beta of a release counts as that release. */
    fun atLeast(version: String?, year: Int, month: Int): Boolean {
        val parts = version.orEmpty().split('.')
        val y = parts.getOrNull(0)?.toIntOrNull() ?: return true
        val m = parts.getOrNull(1)?.toIntOrNull() ?: return true
        return y > year || (y == year && m >= month)
    }

    /** [atLeast] for HA's config (`get_config`). */
    fun atLeast(haConfig: JSONObject?, year: Int, month: Int): Boolean =
        atLeast(haConfig?.optString("version", ""), year, month)

    /** HA 2026.12's frontend (20261125.x) or later: see the engine README's "HA 2026.12" section for what changed. */
    fun is202612(haConfig: JSONObject?): Boolean = atLeast(haConfig, 2026, 12)
}
