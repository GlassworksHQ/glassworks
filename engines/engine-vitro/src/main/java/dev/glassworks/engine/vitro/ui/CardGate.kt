/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Handler
import dev.glassworks.engine.vitro.data.ForecastDay
import org.json.JSONObject

/**
 * Whether a card with conditions of its own shows, for what it and the cards in it load from Home Assistant: hidden by
 * them, they ask for nothing (#3834), as Home Assistant takes such a card out of the page.
 *
 * Only what a card loads by [CardAsks] ([VitroCardContext.whileShown]) goes by it. Everything else a card's context sends
 * goes out at once, whatever hides the card: a write, a dialog's own questions, an answer other cards share.
 *
 * [shown]: whether the card shows as it's built. After that [wrapConditions] says it ([show], [hide]), and ties the gate to
 * the one [outer] around it for as long as the card is on the page ([tie]). It stays open for [KEEP_MS] after the card
 * hides, so a sensor around its limit doesn't end and start everything each time.
 *
 * Shown, hidden and tied on the main thread. Subscriptions start and end on any.
 */
class CardGate internal constructor(
    private val outer: CardGate?,
    shown: Boolean,
    private val onEntity: ((String) -> Unit)? = null,
) {
    private var beforeShow: MutableSet<() -> Unit>? = null

    /** Time conditions need one catch-up before opening. They do not need a timer while waiting. */
    internal fun whenPreparedViewOpens(check: () -> Unit): (() -> Unit)? {
        if (outer != null) return outer.whenPreparedViewOpens(check)
        if (pendingEntities == null) return null
        val checks = beforeShow ?: linkedSetOf<() -> Unit>().also { beforeShow = it }
        checks += check
        return { checks.remove(check) }
    }

    private var pendingEntities = onEntity?.let { linkedSetOf<String>() }
    internal val watchEntity: ((String) -> Unit)? = if (onEntity == null) outer?.watchEntity else ::follow

    /** Only a prepared view owns a queue. A nested card shares the same runtime entity budget. */
    private fun follow(id: String) {
        synchronized(this) {
            pendingEntities?.let {
                if (it.size < dev.glassworks.engine.vitro.MAX_RUNTIME_ENTITIES) it += id
                return
            }
        }
        onEntity?.invoke(id)
    }

    /** One thing that runs while the gate is open: [start] makes it, and [handle] ends it. Its lock is the gate's. */
    private class Held(val start: () -> (() -> Unit)) {
        var handle: (() -> Unit)? = null
        var running = false
        var ended = false

        /** Counts its starts: one that was ended and started again meanwhile isn't the one that comes back. */
        var turn = 0
    }

    private val held = LinkedHashSet<Held>()

    /** The gates of the cards in this one. Main thread. */
    private val inner = LinkedHashSet<CardGate>()
    private var shown = shown
    private var outerOpen = outer?.isOpen != false
    private var open = shown && outerOpen
    private var shelved = false
    private var returning = false
    private var shelvedListeners: MutableSet<() -> Unit>? = null
    private var unshelved: MutableSet<() -> Unit>? = null

    private fun root(): CardGate = outer?.root() ?: this

    /** True while this view sits on [DashboardShelf] with live subscriptions kept open. */
    internal val isShelved: Boolean get() = root().let { r -> synchronized(r) { r.shelved } }

    /** On the shelf, and not on its way back: what's made for it now is for nobody. */
    internal val isAway: Boolean get() = root().let { r -> synchronized(r) { r.shelved && !r.returning } }

    /** Its cards go on now, and still hear that they were on the shelf ([isShelved]). A card made meanwhile is for the screen. */
    internal fun beginReturn() = root().let { r -> synchronized(r) { r.returning = true } }

    internal fun setShelved(value: Boolean) {
        val r = root()
        val was = synchronized(r) {
            val prev = r.shelved
            r.shelved = value
            r.returning = false
            prev
        }
        if (!was && value) {
            r.shelvedListeners?.toList()?.forEach { it() }
        }
        if (was && !value && r.isOpen) {
            r.unshelved?.toList()?.forEach { it() }
        }
    }

    internal fun onShelved(action: () -> Unit): () -> Unit {
        val r = root()
        val listeners = r.shelvedListeners ?: linkedSetOf<() -> Unit>().also { r.shelvedListeners = it }
        listeners += action
        return { listeners.remove(action) }
    }

    internal fun onUnshelved(action: () -> Unit): () -> Unit {
        val r = root()
        val listeners = r.unshelved ?: linkedSetOf<() -> Unit>().also { r.unshelved = it }
        listeners += action
        return { listeners.remove(action) }
    }

    /** What [DashboardShelf] does when [outdated] is said of the view it holds. Main thread. */
    internal var onOutdated: (() -> Unit)? = null

    /**
     * Something in this view has to be made that only a view on screen may have: a browser page, or cards in another text
     * size. True on the shelf, which lets the view go: the next visit builds it with that. Main thread.
     */
    internal fun outdated(): Boolean {
        val r = root()
        if (!r.isAway) return false
        r.onOutdated?.invoke()
        return true
    }

    /** Whether the card itself shows, whatever is around it. */
    internal val isShown: Boolean get() = synchronized(this) { shown }

    /** Whether the card asks Home Assistant now: it shows, and so does every card around it. */
    internal val isOpen: Boolean get() = synchronized(this) { open }

    /** How many subscriptions it holds, and how many gates in it (tests). */
    internal val holds: Int get() = synchronized(this) { held.size }
    internal val within: Int get() = inner.size

    /** Runs prepared-view catch-ups (time/filter checks, runtime entity watches) before opening the gate. */
    internal fun catchUpBeforeShow() {
        val waiting = synchronized(this) { pendingEntities.also { pendingEntities = null } }
        val checks = beforeShow
        beforeShow = null
        checks?.toList()?.forEach { it() }
        if (waiting != null) waiting.forEach(checkNotNull(onEntity))
    }

    internal fun show() {
        catchUpBeforeShow()
        set { shown = true }
    }

    internal fun hide() = set { shown = false }

    /** The grace period only protects a subscription that already started. */
    internal fun follow(visible: Boolean, main: Handler, close: Runnable) {
        main.removeCallbacks(close)
        when {
            visible -> show()
            isOpen -> main.postDelayed(close, KEEP_MS)
            else -> hide()
        }
    }

    /** Follows the gate around it, until what this returns is called: the card left the page, or never came on it. */
    internal fun tie(): () -> Unit {
        val around = outer ?: return {}
        around.inner += this
        val now = around.isOpen
        set { outerOpen = now }
        return { around.inner -= this }
    }

    /** Runs [start] while the gate is open, and what it returned when it closes, until the handle this returns is called. */
    internal fun hold(start: () -> (() -> Unit)): () -> Unit {
        val h = Held(start)
        synchronized(this) { held += h }
        start(h)
        return { end(h) }
    }

    private fun set(change: () -> Unit) {
        val subscriptions = synchronized(this) {
            change()
            val now = shown && outerOpen
            if (now == open) return
            open = now
            held.toList()
        }
        val now = isOpen
        for (h in subscriptions) if (now) start(h) else stop(h)
        for (gate in inner.toList()) gate.set { gate.outerOpen = now }
    }

    private fun start(h: Held) {
        val turn = synchronized(this) {
            if (h.running || h.ended || !open) return
            h.running = true
            ++h.turn
        }
        val handle = h.start()
        // Ended or hidden while it started.
        val late = synchronized(this) { if (h.running && h.turn == turn) { h.handle = handle; false } else true }
        if (late) handle()
    }

    private fun stop(h: Held) {
        val handle = synchronized(this) {
            h.running = false
            h.handle.also { h.handle = null }
        }
        handle?.invoke()
    }

    private fun end(h: Held) {
        synchronized(this) {
            h.ended = true
            held -= h
        }
        stop(h)
    }

    companion object {
        /** How long a card's subscriptions stay after it hid. */
        internal const val KEEP_MS = 5_000L
    }
}

/**
 * What a card loads while it shows ([VitroCardContext.whileShown]): the page's own subscriptions, which end when its
 * conditions, or those of a card around it, hide it, and are asked for again when it shows. The card doesn't notice: it's
 * as when the connection drops and comes back. So a card that shows again draws what it had last at once, and the new
 * answer replaces it.
 *
 * For a card's own data alone. Nothing here may change anything in Home Assistant, belong to a dialog, or be shared with
 * another card: those outlive the card's showing ([VitroCardContext]'s own).
 */
internal class CardAsks(private val session: VitroSession, private val gate: CardGate?) {
    /** Whether the card asks now: false while it's hidden. For one that asks as it shows, or on a timer. */
    val now: Boolean get() = gate?.isOpen != false
    val isShelved: Boolean get() = gate?.isShelved == true
    internal fun onShelved(action: () -> Unit): () -> Unit = gate?.onShelved(action) ?: {}
    internal fun onUnshelved(action: () -> Unit): () -> Unit = gate?.onUnshelved(action) ?: {}

    internal fun hold(start: () -> (() -> Unit)): () -> Unit = gate?.hold(start) ?: start()

    /** [onError] for a subscription Home Assistant refused, which it has ended itself: it isn't asked for again. Null only says there's no connection yet. */
    private fun refusable(onError: (JSONObject?) -> Unit, start: ((JSONObject?) -> Unit) -> (() -> Unit)): () -> Unit {
        if (gate == null) return start(onError)
        val refused = java.util.concurrent.atomic.AtomicBoolean()
        val own = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>()
        val end = gate.hold {
            start { error ->
                if (error != null) {
                    refused.set(true)
                    own.getAndSet(null)?.invoke()
                }
                onError(error)
            }
        }
        own.set(end)
        // Refused before it had its handle.
        if (refused.get()) own.getAndSet(null)?.invoke()
        return end
    }

    /** [VitroSession.subscribeWs]. */
    fun subscribeWs(msg: JSONObject, onEvent: (JSONObject) -> Unit, onError: (JSONObject?) -> Unit): () -> Unit =
        refusable(onError) { failed -> session.subscribeWs(msg, onEvent, failed) }

    /** [VitroSession.subscribeWsFresh]. */
    fun subscribeWsFresh(message: () -> JSONObject, onEvent: (event: JSONObject, first: Boolean) -> Unit, onError: (JSONObject?) -> Unit): () -> Unit =
        refusable(onError) { failed -> session.subscribeWsFresh(message, onEvent, failed) }

    /** [VitroSession.subscribeTemplate]. */
    fun subscribeTemplate(template: String, onRendered: (String) -> Unit): () -> Unit = hold { session.subscribeTemplate(template, onRendered) }

    /** Mushroom and modern-circular-gauge show the original field on refusal, without
     * the variable definitions prepended to the request. A disconnected client keeps waiting. */
    fun subscribeTemplate(template: String, fallback: String, onRendered: (String) -> Unit): () -> Unit =
        refusable({ error -> if (error != null) onRendered(fallback) }) { failed ->
            session.subscribeTemplateWithError(template, onRendered, failed)
        }

    /** [VitroSession.subscribeForecast]. */
    fun subscribeForecast(entityId: String, forecastType: String, onForecast: (List<ForecastDay>) -> Unit): () -> Unit =
        hold { session.subscribeForecast(entityId, forecastType, onForecast) }

    /** Runs [ask], a question with one answer, now or once the card shows, and each time it shows again, until the handle this returns is called. */
    fun eachTime(ask: () -> Unit): () -> Unit = hold {
        ask()
        return@hold {}
    }
}

/**
 * What a card loads for itself while it shows ([CardAsks]). Everything the context sends by itself goes out at once, also from
 * a hidden card: a write, a dialog's questions, an answer cards share.
 */
internal val VitroCardContext.whileShown: CardAsks get() = CardAsks(session, scope.gate)

/**
 * Runs [start] as a card shows, and [stop] once it has been hidden for [CardGate.KEEP_MS]: a card that comes back within
 * that goes on as if it had never been away. Told what `isShown` says each time ([follow]), however often that is. Main thread.
 */
internal class WhileShown(private val main: Handler, private val start: () -> Unit, private val stop: () -> Unit, private val gate: CardGate? = null) {
    var running = false
        private set
    private val rest = Runnable { end() }

    /** It's hidden, and [rest] waits. */
    private var resting = false

    /** On the shelf it goes on for as long as its gate is open: nothing else tells it when a condition hides it there. */
    private var onShelf: (() -> Unit)? = null

    private fun leaveShelf() {
        val hold = onShelf ?: return
        onShelf = null
        hold()
    }

    fun follow(shown: Boolean) {
        val shelved = !shown && gate != null && gate.isOpen && gate.isShelved
        val live = shown || shelved
        if (!shelved) leaveShelf() else if (onShelf == null) onShelf = gate?.hold { { if (onShelf != null) end() } }
        if (!live) {
            // Told again while it waits: the time goes on, or a hidden card that's told often would never stop.
            if (running && !resting) main.postDelayed(rest, CardGate.KEEP_MS)
            resting = running
            return
        }
        main.removeCallbacks(rest)
        resting = false
        if (running) return
        running = true
        start()
    }

    /** Stops now: the card left the page or failed. */
    fun end() {
        leaveShelf()
        main.removeCallbacks(rest)
        resting = false
        if (!running) return
        running = false
        stop()
    }
}
