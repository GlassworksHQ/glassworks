/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Handler

/**
 * What a card with conditions of its own asks Home Assistant for goes through here, with everything of the cards inside
 * it ([VitroCardContext] hands it on): hidden by them, it asks for nothing (#3834), as Home Assistant takes such a card
 * out of the page. A card doesn't notice: a subscription ends and starts again as it does when the connection drops and
 * comes back, so a card that shows again draws what it had last at once, and the new answer replaces it. A single
 * question waits until the card shows.
 *
 * [shown]: whether the card shows as it's built. After that [wrapConditions] tells it ([show], [hide]): it stays open
 * for [KEEP_MS] after the card hides, so a sensor around its limit doesn't end and start everything each time. Cards ask
 * from any thread.
 */
class CardGate internal constructor(outer: CardGate?, shown: Boolean) {
    /** One subscription: [start] makes it, and [handle] ends it while it runs. Its lock is the gate's. */
    private class Held(val start: () -> (() -> Unit)) {
        var handle: (() -> Unit)? = null
        var running = false
        /** Counts its starts: one that was ended and started again meanwhile isn't the one that comes back. */
        var turn = 0
        var ended = false
    }

    private val held = LinkedHashSet<Held>()

    /** The questions that wait, the last of each kind. */
    private val waiting = LinkedHashMap<Any, () -> Unit>()
    private var shown = shown
    private var outerOpen = outer == null
    private var open = false

    init {
        // The card this one is in: a subscription of its own there runs exactly while that one is open.
        if (outer == null) settle() else outer.hold {
            set { outerOpen = true }
            return@hold { set { outerOpen = false } }
        }
    }

    /** Whether the card itself shows, whatever is around it. */
    internal val isShown: Boolean get() = synchronized(this) { shown }

    internal val isOpen: Boolean get() = synchronized(this) { open }

    /** How many subscriptions run now (tests). */
    internal val running: Int get() = synchronized(this) { held.count { it.running } }

    internal fun show() = set { shown = true }

    internal fun hide() = set { shown = false }

    /** Runs [start] while the card shows, and what it returns when it doesn't any more, until the handle this returns is called. */
    internal fun hold(start: () -> (() -> Unit)): () -> Unit {
        val h = Held(start)
        val now = synchronized(this) { held += h; open }
        if (now) start(h)
        return { end(h) }
    }

    /** Runs [question] now, or once the card shows. One waiting under the same [key] is dropped: only the latest answer counts. */
    internal inline fun ask(key: () -> Any, crossinline question: () -> Unit) {
        if (isOpen || !keep(key()) { question() }) question()
    }

    /** Keeps [question] until the card shows; false when it does already. */
    internal fun keep(key: Any, question: () -> Unit): Boolean = synchronized(this) {
        if (!open) { waiting.remove(key); waiting[key] = question }
        !open
    }

    private fun set(change: () -> Unit) {
        synchronized(this, change)
        settle()
    }

    private fun settle() {
        val (now, subscriptions, questions) = synchronized(this) {
            val now = shown && outerOpen
            if (now == open) return
            open = now
            Triple(now, held.toList(), if (now) waiting.values.toList().also { waiting.clear() } else emptyList())
        }
        if (now) {
            subscriptions.forEach(::start)
            questions.forEach { it() }
        } else {
            subscriptions.forEach(::stop)
        }
    }

    private fun start(h: Held) {
        val turn = synchronized(this) { if (h.running || h.ended || !open) return else h.running = true; ++h.turn }
        val handle = h.start()
        // Ended or hidden while it started.
        val late = synchronized(this) { if (h.running && h.turn == turn) { h.handle = handle; false } else true }
        if (late) handle()
    }

    private fun stop(h: Held) {
        val handle = synchronized(this) { h.running = false; h.handle.also { h.handle = null } }
        handle?.invoke()
    }

    private fun end(h: Held) {
        synchronized(this) { h.ended = true; held -= h }
        stop(h)
    }

    companion object {
        /** How long a card's subscriptions stay after it hid. */
        internal const val KEEP_MS = 5_000L
    }
}

/**
 * Runs [start] as a card shows, and [stop] once it has been hidden for [CardGate.KEEP_MS]: a card that comes back within
 * that goes on as if it had never been away. Told what `isShown` says each time ([follow]), however often that is. Main thread.
 */
internal class WhileShown(private val main: Handler, private val start: () -> Unit, private val stop: () -> Unit) {
    var running = false
        private set
    private val rest = Runnable { end() }

    fun follow(shown: Boolean) {
        main.removeCallbacks(rest)
        if (shown == running) return
        if (!shown) main.postDelayed(rest, CardGate.KEEP_MS) else {
            running = true
            start()
        }
    }

    /** Stops now: the card left the page or failed. */
    fun end() {
        main.removeCallbacks(rest)
        if (!running) return
        running = false
        stop()
    }
}
