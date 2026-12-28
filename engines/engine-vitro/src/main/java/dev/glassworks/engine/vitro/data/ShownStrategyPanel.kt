/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.EnergyPanel
import org.json.JSONObject

/**
 * Tracks which strategy panel is currently drawn on screen and whether a generation is waiting on Home Assistant's
 * panel list (and core config for Energy).
 *
 * Kept across reconnects of the same strategy panel so a reconnect while Home Assistant is still starting holds the
 * already-drawn native panel instead of sending it to HA's web page, while a cold open of an unlisted panel while HA
 * is starting hands off immediately with `"starting"` so Vitro can take it back on `panels_updated`.
 *
 * Callers synchronize access under their own lock.
 */
internal class ShownStrategyPanel {
    private var shown: String? = null
    private var awaiting = false

    fun clear() {
        shown = null
    }

    fun starting(panel: String?) {
        if (panel != shown) shown = null
        awaiting = false
    }

    fun stop() {
        shown = null
        awaiting = false
    }

    fun delivered(panel: String?) {
        if (panel != null) shown = panel
    }

    fun failed(panel: String?) {
        if (panel != null) shown = null
    }

    private fun inputsKnown(panel: String?, panelsKnown: Boolean, coreKnown: Boolean): Boolean =
        panelsKnown && (panel != EnergyPanel.PANEL || coreKnown)

    fun takeWait(panel: String?, panelsKnown: Boolean, coreKnown: Boolean): Boolean {
        val ready = awaiting && inputsKnown(panel, panelsKnown, coreKnown)
        if (ready) awaiting = false
        return ready
    }

    /**
     * Checks whether [panel]'s required panel/config inputs are known; if not, invokes [beforeWait] and marks this
     * generation as waiting when [sameEpoch] is true.
     */
    fun checkKnown(
        panel: String,
        panelsKnown: Boolean,
        coreKnown: Boolean,
        sameEpoch: Boolean,
        beforeWait: (() -> Unit)?,
    ): Boolean {
        val known = inputsKnown(panel, panelsKnown, coreKnown)
        if (!known) {
            beforeWait?.invoke()
            if (sameEpoch) awaiting = true
        }
        return known
    }

    /**
     * Decides what to do when [panel] is not in Home Assistant's current panel list.
     * Returns `null` to wait silently (only when [panel] is already on screen while HA is starting or its config has
     * not arrived yet), `"starting"` when HA is starting on a cold open, or [HaDashboardClient.CONFIG_NOT_FOUND].
     */
    fun unlistedError(panel: String, coreAnswer: JSONObject?, sameEpoch: Boolean): String? {
        val starting = coreAnswer?.optString("state", "RUNNING")?.let { it != "RUNNING" } ?: false
        val onScreen = shown == panel && (starting || coreAnswer == null)
        if (onScreen && sameEpoch) awaiting = true
        return when {
            onScreen -> null
            starting -> "starting"
            else -> HaDashboardClient.CONFIG_NOT_FOUND
        }
    }
}
