/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

/**
 * Which Home Assistant is the panel's own, for [VitroEngine]'s page: the one it is set to ([dashboard]), the one a test
 * holds the screen with ([testDashboard]) and the one it is signed in to ([signedInBase]). Each is asked for anew. Any thread.
 */
internal class PanelHome(
    private val dashboard: () -> String?,
    private val testDashboard: () -> String?,
    private val signedInBase: () -> String?,
) {
    /** [origin] is the test hold's dashboard's (Clarity's fake). */
    fun isTest(origin: String) = PanelOrigin.same(runCatching { testDashboard() }.getOrNull(), origin)

    /**
     * Whether the panel's token may go to [origin]: only the Home Assistant it is set to ([PanelOrigin.tokenAllowed]).
     * A test's dashboard gets it only on the Home Assistant the panel is signed in to, whatever address is saved, none
     * too (#4895).
     */
    fun tokenAllowed(origin: String) = (!isTest(origin) || PanelOrigin.same(signedInBase(), origin)) && PanelOrigin.tokenAllowed(dashboard(), origin, signedInBase())

    /**
     * True when [url] is on the panel's own Home Assistant: the one it is set to, or the test hold's fake while a
     * test holds the screen (Clarity's reference dashboards). A panel set to no Home Assistant yet has no outside
     * to tell apart: any origin may be its dashboard, as before it had one. One set to a host java.net.URI reads
     * none from (`home_assistant`) is set to that one, not to none ([PanelOrigin]).
     */
    fun onPanelsHa(url: String): Boolean {
        val own = listOfNotNull(dashboard()?.takeIf { it.isNotBlank() }, runCatching { testDashboard() }.getOrNull())
        return own.isEmpty() || own.any { PanelOrigin.same(url, it) }
    }
}
