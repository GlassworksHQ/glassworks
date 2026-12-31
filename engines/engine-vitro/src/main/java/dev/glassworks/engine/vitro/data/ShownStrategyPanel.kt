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
 * While Home Assistant is in NOT_RUNNING, keep the panel already on screen across reconnects.
 * A cold open hands off immediately with `"starting"` so Vitro can take it back on `panels_updated`.
 *
 * Callers synchronize access under their own lock.
 */
internal class ShownStrategyPanel {
    private var shown: String? = null
    private var awaiting = false

    fun showing(panel: String) = shown == panel

    /** Nothing is shown any more, and nothing waits to take its place. */
    fun clear() {
        shown = null
        awaiting = false
    }

    fun starting(panel: String?) {
        if (panel != shown) shown = null
        awaiting = false
    }

    fun stop() = clear()

    fun delivered(panel: String?) {
        if (panel != null) shown = panel
    }

    fun isShown(panel: String): Boolean = shown == panel

    /** This generation can't go on before Home Assistant's config says more. */
    fun awaitConfig() {
        awaiting = true
    }

    fun failed(panel: String?) {
        if (panel != null) clear()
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
     * HA's partial-panel-resolver waits only in NOT_RUNNING. Keep an existing panel while waiting
     * for HA or its config. On a cold open, let HA wait for the panel list on its own page.
     */
    fun unlistedError(panel: String, coreAnswer: JSONObject?, sameEpoch: Boolean): String? {
        val waiting = coreAnswer?.optString("state") == "NOT_RUNNING"
        val onScreen = shown == panel && (waiting || coreAnswer == null)
        if (onScreen && sameEpoch) awaiting = true
        return when {
            onScreen -> null
            waiting -> "starting"
            else -> HaDashboardClient.CONFIG_NOT_FOUND
        }
    }
}
