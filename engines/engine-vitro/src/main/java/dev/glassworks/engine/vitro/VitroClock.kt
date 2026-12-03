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
    /**
     * How far past a held screen's instant a page's timer reads the clock, and Vitro's own cards with it ([hold]): the
     * end of the instant's second. A page's held clock (the parity extension's `holdClock`, an island's
     * `vitroHoldClock`) creeps 1 ms a read from the instant, so two reads of "now" never fall on one millisecond, and
     * stops 999 ms on. A `setInterval` tick reads it 999 ms on every time: a playing media player redraws its position
     * on one every second, and HA's page, read about ten times a second, had crept on through a capture while Vitro's
     * clock stood still (mini-media-player's bar at 498 px moved a device pixel every half minute, #1297).
     */
    const val HELD_TICK_MS = 999L

    /** The frozen instant (epoch milliseconds), or [UNSET] while the clock is the system's. */
    @Volatile
    private var frozenAt: Long = UNSET

    /** The instant a held screen's pages start their clocks at ([hold]), or [UNSET]. */
    @Volatile
    private var heldInstant: Long = UNSET

    /** Epoch milliseconds: the frozen instant, else [System.currentTimeMillis]. */
    @JvmStatic
    fun now(): Long = frozenAt.let { if (it == UNSET) System.currentTimeMillis() else it }

    /**
     * Where a web page's held clock starts (an island page's, `WebIslandCardView.heldClockScript`): the screen's instant
     * after [hold], the frozen instant after [freeze], else [now].
     */
    fun instant(): Long = heldInstant.let { if (it == UNSET) now() else it }

    /** The clock stands at [epochMs] until [reset]; a page's clock starts there too. */
    fun freeze(epochMs: Long) {
        require(epochMs != UNSET) { "not an instant" }
        frozenAt = epochMs
        heldInstant = epochMs
    }

    /**
     * A parity screen's clock held at [instant] (a whole second): pages start their clocks there, and Vitro's own reads
     * stand at [instant] + [HELD_TICK_MS], where a page's timers read it. Its second, minute and every text printed from
     * them are the instant's; a media player's position is where every side's tick draws it.
     */
    fun hold(instant: Long) {
        require(instant % 1000 == 0L) { "not a whole second: $instant" }
        freeze(instant + HELD_TICK_MS)
        heldInstant = instant
    }

    /** The system's clock again. */
    fun reset() {
        frozenAt = UNSET
        heldInstant = UNSET
    }

    /** Whether [freeze] holds the clock now. */
    val isFrozen: Boolean get() = frozenAt != UNSET

    private const val UNSET = Long.MIN_VALUE
}
