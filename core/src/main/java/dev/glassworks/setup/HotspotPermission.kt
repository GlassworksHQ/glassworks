/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.Manifest
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.PlatformApi

private val T = Catalog("onboarding")

/**
 * What the setup screen does about Android's permission before it asks for the hotspot (#197). The
 * screen always says why before Android's own dialog shows (the maintainer's call, 2026-11-13), and says
 * where to allow it once Android won't ask again.
 *
 * Android's `shouldShowRequestPermissionRationale` is false both before the first ask and after "Don't ask
 * again", so the screen keeps [askedBefore] itself to tell the two apart.
 */
object HotspotPermission {
    sealed interface Step {
        /** Nothing to ask: start the hotspot. */
        data object Ready : Step

        /** Show [why], with a button that asks Android for [permission]. */
        data class Explain(val permission: String, val why: String) : Step

        /** Android won't ask again: [why] says where to allow it. */
        data class Blocked(val permission: String, val why: String) : Step
    }

    fun step(platform: PlatformApi, granted: (String) -> Boolean, askedBefore: Boolean, androidWouldExplain: (String) -> Boolean): Step {
        val p = platform.hotspotPermission ?: return Step.Ready
        if (granted(p)) return Step.Ready
        return if (!askedBefore || androidWouldExplain(p)) Step.Explain(p, explain(p)) else Step.Blocked(p, blocked(p))
    }

    /**
     * What to ask Android for, for [p]. Fine location alone is ignored on Android 12 for apps targeting it: coarse
     * goes with it (CodeRabbit on #418), and on 8 to 11 asking for both does no harm.
     */
    fun request(p: String): Array<String> =
        if (p == Manifest.permission.ACCESS_FINE_LOCATION) arrayOf(p, Manifest.permission.ACCESS_COARSE_LOCATION) else arrayOf(p)

    private fun explain(p: String) = when (p) {
        Manifest.permission.NEARBY_WIFI_DEVICES ->
            T("onboarding.permission.nearby.explain")
        else -> T("onboarding.permission.location.explain")
    }

    private fun blocked(p: String) = when (p) {
        Manifest.permission.NEARBY_WIFI_DEVICES -> T("onboarding.permission.nearby.blocked")
        else -> T("onboarding.permission.location.blocked")
    }
}
