/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.OverlayOptions

/**
 * Every card the Intercom shows goes through here, so one place keeps two rules.
 *
 * **Only a person ends, declines or answers a call.** The panel has one card for each shard and takes it down for reasons
 * of its own: another card of the shard's replaces it, its activity is made again, it shows too many a minute (six, and
 * then it refuses). It reports all of them the same way, as it does Back. So a call's card that went away counts as closed
 * only when Back was pressed on it ([CallLayout.closedByBack]). Otherwise the call goes on and its card comes back: at
 * once, or when the panel takes it again, tried every second.
 *
 * **While there's a call nothing else shows.** And what isn't a call's leaves room in the minute for the next one's card.
 *
 * Main thread.
 */
class IntercomCards(
    private val host: () -> OverlayHost,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private class CallCard(var view: CallLayout, var closed: () -> Unit) {
        var overlay: Overlay? = null
        /** Which showing of it is up: a late word about an earlier one means nothing (S1 run, 2026-12-13). */
        var turn = 0
        /** It has been on the screen, and woke it. */
        var seen = false
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var call: CallCard? = null
    private var turns = 0
    private var stopped = false
    private val again = Runnable { call?.let { if (it.overlay?.isShowing != true) put(it) } }

    /** When the last minute's cards came up, a call's and others. */
    private val shown = ArrayDeque<Long>()

    /** Whether a call has the screen, also while its card waits for room. */
    val onCall: Boolean get() = call != null

    /**
     * The call's card is [view] now. [closed]: a person closed it, which ends the call. False when that's what just
     * happened to the card before it: the panel says so a moment later, and a new card mustn't make it forgotten.
     */
    fun call(view: CallLayout, closed: () -> Unit): Boolean {
        if (stopped) return false
        val before = call
        if (before?.overlay?.isShowing == false && before.view.closedByBack) {
            end(before)
            return false
        }
        val up = before ?: CallCard(view, closed).also { call = it }
        up.view = view
        up.closed = closed
        val overlay = up.overlay
        if (overlay != null && overlay.isShowing) overlay.update(view, options(up)) else put(up)
        return true
    }

    /** A person closed [up]. */
    private fun end(up: CallCard) {
        call = null
        up.closed()
    }

    /** The call is over, and its card goes. */
    fun callOver() {
        val up = call ?: return
        call = null
        main.removeCallbacks(again)
        up.overlay?.dismiss()
    }

    /** The shard stops: the call's card goes, and none comes any more, whatever its thread still does. */
    fun stop() {
        stopped = true
        callOver()
    }

    /** A call wakes the screen once, when it's first seen. A card that only comes back leaves it as the person did. */
    private fun options(up: CallCard): OverlayOptions {
        val turn = up.turn
        return OverlayOptions(urgent = true, wakeScreen = !up.seen, ownDismiss = true, onDismissed = { gone(turn) })
    }

    private fun put(up: CallCard) {
        main.removeCallbacks(again)
        up.turn = ++turns
        val overlay = host().show(up.view, options(up))
        if (overlay.isShowing) {
            up.overlay = overlay
            up.seen = true
            count()
        } else {
            // Refused. The panel also reports that as gone, which is then an old turn's.
            up.overlay = null
            up.turn = 0
            main.postDelayed(again, AGAIN_MS)
        }
    }

    private fun gone(turn: Int) {
        val up = call?.takeIf { it.turn == turn } ?: return
        up.overlay = null
        if (up.view.closedByBack) end(up) else put(up)
    }

    /** Shows [title] and [text] for [ms], or nothing (null) during a call or after [most] cards in the last minute. */
    fun say(title: String, text: String, ms: Long, most: Int = ROOM_FOR_A_CALL): Overlay? =
        other(most) { host().showText(title, text, OverlayOptions(timeoutMs = ms)) }

    /** Shows [view] for [ms], as [say] does. */
    fun show(view: View, ms: Long): Overlay? = other(ROOM_FOR_A_CALL) { host().show(view, OverlayOptions(timeoutMs = ms)) }

    private fun other(most: Int, show: () -> Overlay): Overlay? {
        if (onCall || lately() >= most) return null
        // Counted even if the panel holds it back: it can't be told from one that waits for Do not disturb to end.
        count()
        return show()
    }

    private fun count() {
        lately()
        shown.addLast(now())
    }

    private fun lately(): Int {
        while (shown.isNotEmpty() && now() - shown.first() >= MINUTE_MS) shown.removeFirst()
        return shown.size
    }

    companion object {
        private const val MINUTE_MS = 60_000L
        private const val AGAIN_MS = 1_000L
        /** How many cards the last minute may have had for one more that isn't a call's. The panel takes six. */
        const val ROOM_FOR_A_CALL = 5
        /** The same for news nobody asked for. */
        const val ROOM_FOR_MANY = 2
    }
}
