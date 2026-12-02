/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

/**
 * The wall clock Vitro's cards read: what Home Assistant's frontend reads as `new Date()` (a timer's time left, the clock
 * card's digits, "5 minutes ago", a graph's time axis). It is the system clock, always, in an app.
 *
 * It exists so the parity run can hold time still: a case that shows a running clock (an active timer, a clock with
 * seconds) prints a different text on every draw, so two captures of it never agree and the case never settles. The
 * device run ([tools/vitro-parity/device.mjs]) freezes both sides at the fake Home Assistant's instant for such a case,
 * the page's `Date` through its extension and this clock through [freeze]. Only wall-clock reads go through here:
 * `SystemClock.uptimeMillis()` and the animation clock (what drives a card's marquee, a spinner or a Choreographer frame)
 * are not time of day and are left alone, so a frozen screen still settles as any other.
 *
 * Nothing in the app sets it: [freeze] and [reset] are `internal`, for the engine's own tests and its androidTest.
 */
internal object VitroClock {
    /** The frozen instant (epoch milliseconds), or [UNSET] while the clock is the system's. */
    @Volatile
    private var frozenAt: Long = UNSET

    /** Epoch milliseconds: the frozen instant, else [System.currentTimeMillis]. */
    @JvmStatic
    fun now(): Long = frozenAt.let { if (it == UNSET) System.currentTimeMillis() else it }

    /** The clock stands at [epochMs] until [reset]. */
    fun freeze(epochMs: Long) {
        require(epochMs != UNSET) { "not an instant" }
        frozenAt = epochMs
    }

    /** The system's clock again. */
    fun reset() {
        frozenAt = UNSET
    }

    /** Whether [freeze] holds the clock now. */
    val isFrozen: Boolean get() = frozenAt != UNSET

    private const val UNSET = Long.MIN_VALUE
}
