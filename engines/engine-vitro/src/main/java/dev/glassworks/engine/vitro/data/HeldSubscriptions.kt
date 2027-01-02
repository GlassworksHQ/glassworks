/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The subscriptions cards hold for as long as they show, whatever happens to the connection: HA's frontend
 * (home-assistant-js-websocket, `resubscribe`) sends every live subscription again on a new connection, and so does
 * [HaDashboardClient], on sign-in and as Home Assistant finishes starting ([resend]). One that several parts ask for alike goes
 * out once ([SharedSubscriptions]).
 */
internal class HeldSubscriptions(
    private val store: EntityStore,
    private val transport: HaWsTransport,
    private val closed: AtomicBoolean,
    private val shared: SharedSubscriptions,
    private val core: HaCoreConfig,
) {
    /**
     * [wireId] and [gen] are its id on the connection ([HaWsTransport.generation]) it was last sent on; -1 while it waits for one,
     * or for Home Assistant to load what it [needs] ([failed]). Guarded by the object's own lock.
     */
    private class Held(
        val message: () -> JSONObject,
        val onEvent: (JSONObject, Boolean) -> Unit,
        val onError: (JSONObject?) -> Unit,
    ) {
        /** Its monitor: one of the client's locks ([OrderedLock.CLIENT]), taken before the transport's queue lock. */
        val monitor = OrderedLock(OrderedLock.CLIENT, "held subscription")
        var wireId = -1
        var gen = -1
        var ended = false

        /** [HaCoreConfig.starts] when it was sent: another one since means Home Assistant was still starting then. */
        var starts = 0

        /** The entity it's about, whose state comes once its integration is set up, or its command's integration. */
        var needs = ""

        /** That entity's newest state when it was sent ([EntityStore.deliveredVersion]): an older connection's may still be there. */
        var seen = 0L
    }

    /** Every held subscription not ended yet, sent or waiting for a connection. */
    private val held: MutableSet<Held> = Collections.newSetFromMap(ConcurrentHashMap<Held, Boolean>())

    /** How many are live (tests). */
    val count: Int get() = held.size + shared.heldCount()

    /**
     * Holds the subscription [message] makes, until the returned handle is called. [message] is asked as it goes out, on each
     * connection: a history window ends then, not when the card was made.
     */
    fun hold(
        message: () -> JSONObject,
        onEvent: (JSONObject, Boolean) -> Unit,
        onError: (JSONObject?) -> Unit,
    ): () -> Unit {
        val now = runCatching(message).getOrNull()
        if (now != null && SharedSubscriptions.keyOf(now) != null) return shared.subscribeHeld(now, onEvent, onError)
        val h = Held(message, onEvent, onError)
        if (closed.get()) return {}
        held += h
        send(h, now)
        return { end(h) }
    }

    /**
     * Sends [h] on the connection there is now, unless it is already on it; without one it waits for the next. [now]: its message,
     * if it was made just now.
     */
    private fun send(h: Held, now: JSONObject? = null) {
        h.monitor.locked {
            if (h.ended || closed.get() || !transport.isAuthenticated) return
            val gen = transport.generation
            if (h.wireId > 0 && h.gen == gen) return
            val msg = now ?: runCatching { h.message() }.getOrElse { return }
            val need = msg.optString("entity_id").ifEmpty { msg.optString("type").substringBefore('/') }
            val seen = store.deliveredVersion(need)
            val starts = core.starts
            val first = AtomicBoolean(true)
            // Sent only on connection [gen], checked under the lock a dropped connection takes to end (expectedGen):
            // [h] is on the connection it names, or on none.
            val id = transport.subscribeWithId(msg, onError = { err -> failed(h, err) }, expectedGen = gen) { _, ev ->
                h.onEvent(ev, first.getAndSet(false))
            }
            if (id > 0) {
                // Refused again on this connection, it waits until Home Assistant runs.
                h.needs = if (h.gen == gen) "" else need
                h.seen = seen
                h.starts = starts
                h.wireId = id
                h.gen = gen
            }
        }
    }

    /**
     * Home Assistant turned [h] down: it ends, and its owner hears it once. A lost connection only sends it again. So does a
     * refusal while Home Assistant starts, whatever its reason: an integration may not be loaded yet, an entity not set up, or
     * the recorder not ready. It goes out again once what it [Held.needs] is there ([resendWaiting]), and at the latest when
     * Home Assistant runs, whose answer then counts.
     */
    private fun failed(h: Held, error: JSONObject?) {
        val code = error?.optString("code")
        if (code in LOST) return
        val waits = h.monitor.locked {
            if (h.ended) return
            (core.starting || h.starts != core.starts).also { if (it) h.wireId = -1 else h.ended = true }
        }
        if (waits) {
            // Sent while it started, answered only after [resend] had passed it by.
            if (!core.starting) send(h)
            return
        }
        held -= h
        h.onError(error)
    }

    private fun end(h: Held) {
        val wire = h.monitor.locked {
            h.ended = true
            h.wireId.takeIf { it > 0 && h.gen == transport.generation }
        }
        held -= h
        wire?.let(transport::unsubscribe)
    }

    /** Integration [component] is loaded: what waited for it goes out again. */
    fun resendFor(component: String) = resendWaiting { needs, _ -> needs == component }

    /**
     * While Home Assistant starts: the held subscriptions it didn't know whose need is [there] since they were sent go out again.
     * [there] gets what it needs, and that entity's newest state as it was sent.
     */
    fun resendWaiting(there: (needs: String, seen: Long) -> Boolean) {
        if (!core.starting) return
        for (h in ArrayList(held)) if (h.monitor.locked { h.wireId < 0 && h.needs.isNotEmpty() && there(h.needs, h.seen) }) send(h)
    }

    /** A new connection, or Home Assistant runs: every held subscription that isn't on the connection goes out on it. */
    fun resend() {
        // Copied through toArray, not toList(): a card may stop its subscription on another thread meanwhile, and toList()
        // of a one-element set throws when that element goes between its size and next() (#1132).
        for (h in ArrayList(held)) send(h)
        shared.resend()
    }

    fun clear() = held.clear()

    companion object {
        /** The client's own words for a lost connection: it goes out again on the next. */
        val LOST = setOf(HaDashboardClient.DISCONNECTED, HaDashboardClient.SEND_FAILED)
    }
}
