/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

/** The Wi-Fi around the panel, as its own setup screen lists it. */
data class Networks(
    /** Strongest first when they were first seen; after that each keeps its place ([NetworksHere]). */
    val list: List<WifiNetwork> = emptyList(),
    /** The first scan is still out: nothing is known yet. */
    val looking: Boolean = false,
    /** Wi-Fi is switched off, so there's nothing to list. */
    val off: Boolean = false,
)

/**
 * Lists the networks around the panel for its own setup screen, where somebody picks theirs and types the password.
 * [seen] is null where the app can't join a network by itself or may not read the scan: there Android's own page does it.
 *
 * [tick] comes with every refresh of the setup screen (every second or two). While the list is wanted it scans, and again
 * every [AGAIN_MS]: Android gives an app four scans in two minutes. A network that stays keeps its place in the list, so
 * nothing moves under a finger. Main thread.
 */
class NetworksHere(
    /** The app may join a network somebody typed the password for, and read the scan. */
    private val can: () -> Boolean,
    /** The Wi-Fi switch is off. */
    private val off: () -> Boolean,
    /** Starts a fresh scan; false when it can't yet. */
    private val scan: (done: (List<WifiNetwork>) -> Unit) -> Boolean,
    private val clock: () -> Long,
    private val onChange: () -> Unit = {},
) {
    var seen: Networks? = null
        private set

    private var scanning = false
    private var lastScan: Long? = null
    private var known = emptyList<WifiNetwork>()
    private var answered = false

    /** True when that changed [seen]. */
    fun tick(wanted: Boolean): Boolean {
        if (!wanted) return false
        val before = seen
        seen = when {
            !can() -> null
            off() -> { forget(); Networks(off = true) }
            else -> { look(); Networks(known, looking = !answered) }
        }
        return seen != before
    }

    private fun look() {
        val last = lastScan
        if (scanning || (last != null && clock() - last < AGAIN_MS)) return
        scanning = true
        val asked = scan { found ->
            scanning = false
            answered = true
            known = merged(known, WifiNetwork.list(found))
            if (seen?.off == false) { seen = Networks(known); onChange() }
        }
        if (asked) lastScan = clock() else scanning = false
    }

    /** Wi-Fi went off: what comes after it is a new list. A scan still out may answer; it has nothing to say then. */
    private fun forget() { known = emptyList(); answered = false; lastScan = null }

    companion object {
        const val AGAIN_MS = 35_000L

        /** [now], with the networks that were in [before] where they were, and the new ones after them. */
        fun merged(before: List<WifiNetwork>, now: List<WifiNetwork>): List<WifiNetwork> {
            val byName = now.associateBy { it.ssid }
            val stay = before.mapNotNull { byName[it.ssid] }
            val names = stay.mapTo(HashSet()) { it.ssid }
            return stay + now.filter { it.ssid !in names }
        }
    }
}
