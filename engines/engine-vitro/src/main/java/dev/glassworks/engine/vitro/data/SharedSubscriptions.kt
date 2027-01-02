/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Multiplexes identical Home Assistant WebSocket subscriptions onto one wire subscription per connection:
 * `frontend/subscribe_user_data` (by `key`), `frontend/subscribe_system_data` (by `key`), and
 * `persistent_notification/subscribe`.
 *
 * A late subscriber receives the current cached value immediately (`first = true`) without sending a duplicate command;
 * for `persistent_notification/subscribe`, incremental `added`/`updated`/`removed` events are folded into a live
 * snapshot so late subscribers receive a synthetic `"current"` event. Unsubscribing one subscriber never ends the wire
 * subscription while another subscriber remains active.
 *
 * Each subscriber hears everything in the order it happened. What it missed is handed to it on the thread that subscribes, with
 * no lock held. What Home Assistant sends meanwhile waits behind that, for the same thread ([Subscriber.behind]): dropping either
 * isn't enough, as a notification's event only says what changed.
 */
internal class SharedSubscriptions(
    private val transport: HaWsTransport,
    private val closed: AtomicBoolean,
    private val core: HaCoreConfig,
) {
    private val lock = OrderedLock(OrderedLock.CLIENT, "sharedSubscriptions")
    private val channels = HashMap<String, Channel>()

    private class Subscriber(
        val held: Boolean,
        val connectionGen: Int,
        val onEvent: (JSONObject, Boolean) -> Unit,
        val onError: (JSONObject?) -> Unit,
    ) {
        var active = true
        var delivered = false

        /** What came while the subscriber is handed what it missed, in order; null when it isn't. Under the lock. */
        var behind: ArrayDeque<Pair<JSONObject, Boolean>>? = null
    }

    private class Channel(
        val key: String,
        val message: JSONObject,
        val isNotifications: Boolean,
    ) {
        val subscribers = LinkedHashSet<Subscriber>()
        var wireId = -1
        var wireGen = -1

        /** [HaCoreConfig.starts] when it was sent, as [HeldSubscriptions] keeps it. */
        var starts = 0
        var latestEvent: JSONObject? = null
        var notificationsReady = false
        val notifications = LinkedHashMap<String, Any>()
    }

    /** Subscribes a held (reconnect-surviving) listener for a shareable [msg] (caller verified [keyOf] != null). */
    fun subscribeHeld(
        msg: JSONObject,
        onEvent: (JSONObject, Boolean) -> Unit,
        onError: (JSONObject?) -> Unit,
    ): () -> Unit {
        val key = keyOf(msg) ?: return {}
        if (closed.get()) return {}
        val sub = Subscriber(held = true, connectionGen = -1, onEvent = onEvent, onError = onError)
        val replay = lock.locked {
            if (closed.get()) return {}
            val ch = channels.getOrPut(key) { Channel(key, canonical(msg), key == NOTIFICATIONS_KEY) }
            ch.subscribers += sub
            val gen = transport.generation
            if (transport.isAuthenticated) {
                if (ch.wireGen == gen && ch.wireId > 0) {
                    replayLocked(ch, sub)
                } else {
                    ensureSentLocked(ch, gen)
                    null
                }
            } else null
        }
        replay?.let { catchUp(sub, it) }
        return { unsubscribe(key, sub) }
    }

    /**
     * Subscribes a connection-scoped listener on [expectedGen] for a shareable [msg]. Returns a stop handle, or null
     * if [expectedGen] is not the current authenticated connection (matching [HaWsTransport.subscribeWithId] returning -1).
     */
    fun subscribeOnConnection(
        expectedGen: Int,
        msg: JSONObject,
        onError: (JSONObject?) -> Unit = {},
        onEvent: (JSONObject) -> Unit,
    ): (() -> Unit)? {
        val key = keyOf(msg) ?: return null
        if (closed.get()) return null
        val sub = Subscriber(held = false, connectionGen = expectedGen, onEvent = { ev, _ -> onEvent(ev) }, onError = onError)
        var ok = false
        val replay = lock.locked {
            if (closed.get() || !transport.isAuthenticated || expectedGen != transport.generation) return@locked null
            val ch = channels.getOrPut(key) { Channel(key, canonical(msg), key == NOTIFICATIONS_KEY) }
            ch.subscribers += sub
            if (ch.wireGen == expectedGen && ch.wireId > 0) {
                ok = true
                replayLocked(ch, sub)
            } else {
                ok = ensureSentLocked(ch, expectedGen)
                if (!ok) {
                    ch.subscribers.remove(sub)
                    if (ch.subscribers.isEmpty()) channels.remove(key)
                }
                null
            }
        }
        if (!ok) return null
        replay?.let { catchUp(sub, it) }
        return { unsubscribe(key, sub) }
    }

    /** Hands [sub] what it missed, [first], then what came meanwhile. */
    private fun catchUp(sub: Subscriber, first: JSONObject) {
        var next = first to true
        while (true) {
            val (event, isFirst) = next
            HaWsTransport.contained("sharedReplay") { if (sub.active) sub.onEvent(event, isFirst) }
            next = lock.locked {
                sub.behind?.removeFirstOrNull().also { if (it == null) sub.behind = null }
            } ?: return
        }
    }

    /** Sends every channel with live subscribers that is not yet active on the current authenticated connection. */
    fun resend() {
        lock.locked {
            if (closed.get() || !transport.isAuthenticated) return
            val gen = transport.generation
            for (ch in ArrayList(channels.values)) {
                if (ch.subscribers.isNotEmpty() && (ch.wireGen != gen || ch.wireId <= 0)) {
                    ensureSentLocked(ch, gen)
                }
            }
        }
    }

    /** Resets per-connection wire state and cached snapshots when [gen] ends; held subscribers stay for reconnect. */
    fun connectionEnded(gen: Int) {
        lock.locked {
            val it = channels.values.iterator()
            while (it.hasNext()) {
                val ch = it.next()
                val subs = ch.subscribers.iterator()
                while (subs.hasNext()) {
                    val s = subs.next()
                    if (!s.held && s.connectionGen == gen) {
                        s.active = false
                        subs.remove()
                    } else if (s.held) {
                        s.delivered = false
                    }
                }
                if (ch.wireGen == gen || ch.wireGen < transport.generation) {
                    ch.wireId = -1
                    ch.wireGen = -1
                    ch.latestEvent = null
                    ch.notificationsReady = false
                    ch.notifications.clear()
                }
                if (ch.subscribers.isEmpty()) it.remove()
            }
        }
    }

    fun close() {
        lock.locked {
            for (ch in channels.values) {
                for (s in ch.subscribers) s.active = false
            }
            channels.clear()
        }
    }

    /** Count of live held subscribers across shared channels (for [HaDashboardClient.heldCount]). */
    fun heldCount(): Int = lock.locked {
        var n = 0
        for (ch in channels.values) {
            for (s in ch.subscribers) if (s.held && s.active) n++
        }
        n
    }

    private fun unsubscribe(key: String, sub: Subscriber) {
        val wire = lock.locked {
            if (!sub.active) return
            sub.active = false
            val ch = channels[key] ?: return
            ch.subscribers.remove(sub)
            if (ch.subscribers.isNotEmpty()) return
            channels.remove(key)
            val id = ch.wireId.takeIf { it > 0 && ch.wireGen == transport.generation }
            ch.wireId = -1
            id
        }
        wire?.let(transport::unsubscribe)
    }

    private fun ensureSentLocked(ch: Channel, gen: Int): Boolean {
        if (ch.wireGen == gen && ch.wireId > 0) return true
        ch.latestEvent = null
        ch.notificationsReady = false
        ch.notifications.clear()
        for (s in ch.subscribers) s.delivered = false
        ch.starts = core.starts
        val id = transport.subscribeWithId(
            msg = JSONObject(ch.message.toString()),
            onError = { err -> onChannelError(ch, gen, err) },
            expectedGen = gen,
        ) { wireId, ev -> onChannelEvent(ch, gen, wireId, ev) }
        if (id > 0) {
            ch.wireId = id
            ch.wireGen = gen
            return true
        }
        return false
    }

    private fun onChannelEvent(ch: Channel, gen: Int, wireId: Int, ev: JSONObject) {
        val targets = lock.locked {
            if (closed.get() || channels[ch.key] !== ch || ch.wireGen != gen || ch.wireId != wireId) return
            if (ch.isNotifications) {
                applyNotificationDelta(ch, ev)
            } else {
                ch.latestEvent = JSONObject(ev.toString())
            }
            ch.subscribers.filter { it.active }.mapNotNull { s ->
                val first = !s.delivered
                s.delivered = true
                val behind = s.behind ?: return@mapNotNull s to first
                behind.addLast(JSONObject(ev.toString()) to first)
                null
            }
        }
        for ((s, first) in targets) {
            HaWsTransport.contained("sharedEvent") {
                if (s.active) s.onEvent(JSONObject(ev.toString()), first)
            }
        }
    }

    private fun onChannelError(ch: Channel, gen: Int, err: JSONObject?) {
        val code = err?.optString("code")
        val transportErr = code in HeldSubscriptions.LOST
        val waitStart = !transportErr && (core.starting || ch.starts != core.starts)
        val notify = lock.locked {
            if (channels[ch.key] !== ch || ch.wireGen != gen) return
            ch.wireId = -1
            if (transportErr || waitStart) {
                val dropped = ArrayList<Subscriber>()
                val it = ch.subscribers.iterator()
                while (it.hasNext()) {
                    val s = it.next()
                    if (!s.held && s.connectionGen == gen) {
                        s.active = false
                        it.remove()
                        dropped += s
                    }
                }
                if (ch.subscribers.isEmpty()) channels.remove(ch.key)
                // Sent while it started, answered only after [resend] had passed it by.
                else if (waitStart && !core.starting) ensureSentLocked(ch, gen)
                dropped
            } else {
                val all = ArrayList(ch.subscribers)
                for (s in all) s.active = false
                ch.subscribers.clear()
                channels.remove(ch.key)
                all
            }
        }
        for (s in notify) {
            HaWsTransport.contained("sharedError") { s.onError(err) }
        }
    }

    private fun replayLocked(ch: Channel, sub: Subscriber): JSONObject? {
        val snap = if (ch.isNotifications) {
            if (!ch.notificationsReady) return null
            val map = JSONObject()
            for ((id, value) in ch.notifications) map.put(id, cloneJson(value))
            JSONObject().put("type", "current").put("notifications", map)
        } else {
            ch.latestEvent?.let { JSONObject(it.toString()) } ?: return null
        }
        sub.delivered = true
        sub.behind = ArrayDeque()
        return snap
    }

    private fun applyNotificationDelta(ch: Channel, ev: JSONObject) {
        val type = ev.optString("type")
        val map = ev.optJSONObject("notifications")
        if (type == "current") {
            ch.notifications.clear()
            ch.notificationsReady = true
            if (map != null) for (id in map.keys()) ch.notifications[id] = cloneJson(map.get(id))
        } else if (map != null) {
            ch.notificationsReady = true
            if (type == "removed") {
                for (id in map.keys()) ch.notifications.remove(id)
            } else {
                for (id in map.keys()) ch.notifications[id] = cloneJson(map.get(id))
            }
        }
    }

    companion object {
        private const val NOTIFICATIONS_KEY = "persistent_notification"

        /** Canonical sharing key for [msg], or null when [msg] should use a dedicated subscription. */
        fun keyOf(msg: JSONObject): String? {
            val type = msg.optString("type")
            return when (type) {
                "frontend/subscribe_user_data" -> dataKey("user_data", msg)
                "frontend/subscribe_system_data" -> dataKey("system_data", msg)
                "persistent_notification/subscribe" ->
                    if (onlyKeys(msg, "type", "id")) NOTIFICATIONS_KEY else null
                else -> null
            }
        }

        private fun dataKey(prefix: String, msg: JSONObject): String? {
            if (!onlyKeys(msg, "type", "key", "id")) return null
            val key = msg.optString("key")
            return if (key.isEmpty()) null else "$prefix:$key"
        }

        private fun onlyKeys(msg: JSONObject, vararg allowed: String): Boolean {
            val keys = msg.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k !in allowed) return false
            }
            return true
        }

        private fun canonical(msg: JSONObject): JSONObject = JSONObject(msg.toString()).apply { remove("id") }

        private fun cloneJson(value: Any): Any = when (value) {
            is JSONObject -> JSONObject(value.toString())
            is JSONArray -> JSONArray(value.toString())
            else -> value
        }
    }
}
