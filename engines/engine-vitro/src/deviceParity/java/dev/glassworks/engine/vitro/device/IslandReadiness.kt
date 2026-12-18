/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.json.JSONObject

/**
 * When the device parity run (DeviceParityRun's waitForIslands, src/androidTest) counts a Vitro island's page as done
 * with its card, from the page's report (the parity extension's islandReport, POST /island/state): apart so a unit
 * test on the computer checks it too (src/deviceParity is in both source sets).
 */
object IslandReadiness {
    /** How long an island page's Lit updates or undefined elements may hold one count before they count as kept. */
    const val KEPT_MS = 3_000L

    /**
     * Whether island page [id] is done with its card, from its last report [st]: HA's error card or a page that handed
     * its card to HA's frontend has nothing more to draw; otherwise the page isn't hidden (a hidden page paints
     * nothing), its card has settled, none of its icons is still loading, no mini-media-player in it is still
     * measuring its card (`mediaPending`: it keeps a wide layout at 150 px until it does, #1701) or still without its
     * art (`mediaArtPending`: fetched, decoded, its colors in and drawn, #2939). Those wait as long as the island wait
     * does. Lit updates queued and elements not defined yet count as the web probe's do: a count that has held for
     * [KEPT_MS] is what the page keeps (a card's code the fake doesn't serve stays undefined). So is a card that ticks
     * (#2560: a playing mini-media-player's progress, a Lit update about each second, which on a loaded emulator flips
     * the update count between reports): its undefined count held [KEPT_MS], and a report of no update pending within
     * the last [KEPT_MS]. A page whose update count keeps changing and never drops to none waits on (one that holds
     * still, an update that never lands, is kept by the first rule, as the web probe's). [held] keeps when each page's
     * counts last changed, its undefined count alone (`<id>#undefined`), and its last report with no update pending
     * (`<id>#idle`), as of [now], each refreshed on every report, a kept one's too (CodeRabbit r4980433226). A report
     * with nothing pending clears them all: a count that comes back starts its hold again (Codacy r4980073553).
     */
    fun done(id: String, st: JSONObject?, held: MutableMap<String, Pair<String, Long>>, now: Long): Boolean {
        if (st == null) return false
        if (st.optBoolean("error") || st.optBoolean("waiting") || st.optBoolean("needsFrontend")) return true
        // A hidden page paints nothing, whatever its DOM holds: its island shows an older frame (Vitro asks it to show
        // again, WebIslandCardView.showPageAgain).
        if (st.optBoolean("hidden")) return false
        if (!st.optBoolean("card") || !st.optBoolean("settled") || st.optInt("iconsPending") > 0) return false
        if (st.optInt("mediaPending") > 0 || st.optInt("mediaArtPending") > 0) return false
        val updating = st.optInt("updating")
        val undefined = st.optInt("undefinedElements")
        val key = "$updating/$undefined"
        if (key == "0/0") {
            held.remove(id)
            held.remove("$id$UNDEFINED")
            held.remove("$id$IDLE")
            return true
        }
        if (updating == 0) held["$id$IDLE"] = "" to now
        val undefinedSince = held["$id$UNDEFINED"]?.takeIf { it.first == "$undefined" }?.second
            ?: now.also { held["$id$UNDEFINED"] = "$undefined" to it }
        val since = held[id]?.takeIf { it.first == key }?.second ?: now.also { held[id] = key to it }
        if (now - since >= KEPT_MS) return true
        val idleAt = held["$id$IDLE"]?.second ?: return false
        return now - undefinedSince >= KEPT_MS && now - idleAt < KEPT_MS
    }

    // [held]'s other entries for a page: page ids are letters and digits only (device.mjs), so these never clash.
    private const val UNDEFINED = "#undefined"
    private const val IDLE = "#idle"
}
