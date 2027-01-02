/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.auth.HaSocket
import dev.glassworks.auth.HaThreadClient
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.DISCONNECTED
import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.NO_ANSWER
import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.SEND_FAILED
import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.isTransportError
import dev.glassworks.net.HappyEyeballs
import dev.glassworks.net.SocketConnector
import dev.glassworks.platform.HttpsTrust
import dev.glassworks.pocket.EarlySocket
import dev.glassworks.pocket.HomeConnection
import dev.glassworks.sendspin.WsClient
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The WebSocket under [HaDashboardClient]: one long-lived connection to Home Assistant over [HaSocket], kept up for as
 * long as the client lives. It connects, greets and authenticates, reconnects with a backoff that a network coming up
 * cuts short ([networkAvailable]), checks a live connection ([keepAlive]), numbers and queues every message, and hands
 * each `result` and `event` to the callback its request or subscription left. What the messages mean (dashboards,
 * entities, registries, the user) is the client's: this knows only ids, generations and the wire.
 *
 * Each connection is a generation ([generation]), bumped when it ends ([failOutstanding]): what was asked on an earlier
 * one can tell. [request] and [subscribeWithId] take an `expectedGen`, checked under [queueLock] as the id is taken, so
 * a caller that decided on generation N sends nothing once N has ended.
 *
 * ## Locks
 *
 * The transport has four: [queueLock] (an id taken and its message queued, in order; the generation ending),
 * [sendLock] (one socket write at a time, on the writer thread alone), [backoffLock] (the reconnect's wait) and
 * [timerLock] (the timer made or stopped). Nothing is ever taken inside [queueLock], [sendLock] or [backoffLock], and
 * no callback runs under any of them. The transport never takes a lock of the client's.
 *
 * Before this class was split out of [HaDashboardClient], the one nesting across concerns was the end of a connection
 * taking `registryLock`, then [queueLock]:
 *
 * ```
 * before: failOutstanding:  registryLock → queueLock   (generation bumped, socket and entity subscriptions dropped)
 *                           [callbacks fail with `disconnected`, no lock]
 *                           registryLock               (display counters reset)
 *         schedule:         registryLock               (the timer made; close() stopped it under registryLock too)
 * after:  failOutstanding:  queueLock                  (generation bumped, socket dropped)
 *                           [Events.onGenerationEnded, no lock] → registryLock  (client: entity subscriptions dropped)
 *                           [callbacks fail with `disconnected`, no lock]
 *                           [Events.onConnectionEnded, no lock] → registryLock  (client: display counters reset)
 *         schedule:         timerLock                  (a leaf; close() stops the timer under it)
 * ```
 *
 * Every other order is the client's and unchanged: `registryLock`, `pathLock`, `entitySubLock`, `storeWriteLock` and
 * a held subscription's own monitor are each taken before [queueLock] (they send), never inside it; `accessLock` and a
 * subscription's state monitor are leaves. So [queueLock] stays the innermost lock and there is no cycle. Since the
 * client's later split, `registryLock`, `pathLock` and `accessLock` are [HaBootstrapMetadata]'s and `entitySubLock` is
 * [HaEntitySync]'s, the order unchanged; [HaBootstrapMetadata]'s KDoc has it whole.
 *
 * Every lock here is an [OrderedLock] whose rank says this order ([OrderedLock.QUEUE] for [queueLock], a leaf; the others
 * and a subscription's state monitor [OrderedLock.LEAF] leaves), and the tests that drive the client check it
 * ([LockOrder]), with no transport lock held as a callback of the client's runs.
 *
 * What the old nesting guaranteed still holds: a registry refetch can't raise the client's `displayPending` after the
 * connection it was for has ended. The refetch checks the generation and sends (with `expectedGen`) while it holds
 * `registryLock`; the reset in [Events.onConnectionEnded] takes `registryLock` after the generation is bumped. So a
 * refetch that saw the old generation has counted and sent (or been refused, and uncounted) before the reset, and one
 * after the bump sees the new generation and sends nothing. The reader thread makes no new connection (and so no
 * authenticated socket a stale request could reach) before [Events.onConnectionEnded] has returned.
 */
internal class HaWsTransport(
    private val haBase: String,
    private val tokenProvider: (force: Boolean, done: (HaToken) -> Unit) -> Unit,
    private val connect: (url: String) -> HaSocket,
    /**
     * The client's own: set by it (under its store lock) before it calls [close], and read here before anything goes
     * on the wire or the timer.
     */
    private val closed: AtomicBoolean,
    private val authTimeoutMs: Long,
    /** How long a handshake waits for its token ([awaitToken]): longer than the panel's own token request may take. */
    private val tokenWaitMs: Long,
    private val keepAliveMs: Long,
    private val pongTimeoutMs: Long,
    private val scheduler: ((delayMs: Long, block: () -> Unit) -> Boolean)?,
    private val events: Events,
) {
    /** What happens to the connection, on the reader thread, for the client. */
    interface Events {
        /**
         * `auth_ok` came ([authOk], the message as Home Assistant sent it): the connection is up and [isAuthenticated].
         * The client sends its startup requests here, in order, before the keep-alive starts. A throw drops the
         * connection.
         */
        fun onAuthenticated(authOk: JSONObject)

        /**
         * The panel isn't signed in ([HaToken.SignedOut]), or Home Assistant refused its token, also a freshly refreshed
         * one: the reader stops. A token that couldn't be had for now ([HaToken.Transient]) never ends here: the
         * reader waits it out and tries again, as after a lost connection.
         */
        fun onAuthRequired()

        /** The connection failed or ended ([reason]), or the URL is invalid. */
        fun onDisconnected(reason: String)

        /**
         * Connection [gen] has ended: the generation is bumped ([generation] is `gen + 1`) and the socket is gone, and
         * the requests still waiting haven't heard yet. Runs on the reader thread, right after the transport's queue lock
         * is released and before any of their failure callbacks, so the client drops what it held for [gen] before a
         * callback can see it (as it did when this was one locked step). No new connection, and so no `auth_ok`, can
         * come before it returns.
         */
        fun onGenerationEnded(gen: Int)

        /**
         * Connection [gen] has ended, and every request it left waiting has failed with `disconnected`
         * ([onGenerationEnded] ran first). Runs on the reader thread with no transport lock held, before the reader
         * connects again: no `auth_ok` of the next connection can come before it returns.
         */
        fun onConnectionEnded(gen: Int)
    }

    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, (JSONObject) -> Unit>()
    private val subscriptions = ConcurrentHashMap<Int, (JSONObject) -> Unit>()
    private val sendLock = OrderedLock(OrderedLock.LEAF, "sendLock", leaf = true)

    /** Held while an id is taken and its message queued, so ids reach the wire in order (HA rejects a lower id later). */
    private val queueLock = OrderedLock(OrderedLock.QUEUE, "queueLock", leaf = true)

    /**
     * Every post-auth write goes through this one daemon thread: cards call [HaDashboardClient.callService],
     * [HaDashboardClient.fetchHistory] and the rest from the UI thread, where a socket write throws
     * `NetworkOnMainThreadException`. One thread also keeps strict FIFO order between the reader thread's startup
     * requests and the UI thread's.
     */
    private val sendExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "vitro-ha-send").apply { isDaemon = true } }

    @Volatile private var socket: HaSocket? = null

    /** True between `auth_ok` and the end of the connection; nothing but `auth` may be written before it. */
    @Volatile private var authenticated = false
    @Volatile private var readerThread: Thread? = null

    /** Bumped when a connection ends: callbacks of an earlier one can tell. */
    private val connectionGen = AtomicInteger(0)

    /** The current connection's generation ([connectionGen]). */
    val generation: Int get() = connectionGen.get()

    /** True between `auth_ok` and the end of the connection. */
    val isAuthenticated: Boolean get() = authenticated

    /** True while a socket is open (from the connect, before auth, until the connection ends or [close]). */
    val hasSocket: Boolean get() = socket != null

    /** Guards making and stopping [timer]; a leaf. */
    private val timerLock = OrderedLock(OrderedLock.LEAF, "timerLock", leaf = true)

    /** The transport's timer ([schedule]): the client's timed work and [keepAlive]. Made on first use, stopped by close(). */
    @Volatile private var timer: ScheduledExecutorService? = null

    /** Starts the reader thread, which connects and reconnects until [close]. */
    fun start() {
        val thread = Thread({ loop() }, "vitro-ha-ws").apply { isDaemon = true }
        readerThread = thread
        thread.start()
    }

    /** Ends the connection and stops every thread; the client has set [closed] first. */
    fun close() {
        // A reader waiting out its backoff ends now rather than when the wait runs out.
        backoffLock.locked { backoffLock.wakeAll() }
        runCatching { socket?.close() }
        socket = null
        sendExecutor.shutdownNow()
        timerLock.locked { timer?.shutdownNow() }
    }

    private fun loop() {
        var backoffMs = 1_000L
        // A token a forced refresh returned after `auth_invalid`: the next handshake uses it, once.
        var refreshed: HaToken? = null
        // The token Home Assistant last refused: never sent again, a forced refresh is asked for first.
        var rejected: String? = null
        while (!closed.get()) {
            val wsUrl = HaThreadClient.websocketUrl(haBase)
            if (wsUrl == null) {
                events.onDisconnected("Invalid Home Assistant URL: $haBase")
                return
            }
            var ws: HaSocket? = null
            var connection: HomeConnection? = null
            var watchdog: Thread? = null
            try {
                // A token no Home Assistant has refused yet. One that can't be had for now throws (an IOException,
                // waited out below as a lost connection is); no sign-in at all ends in the sign-in (NoSignIn).
                var fresh = refreshed != null
                var given = refreshed ?: awaitToken(force = false)
                // No token for this server (Withheld): it connects with none, and the server decides.
                val withheld = given is HaToken.Withheld
                var token = usable(given)
                refreshed = null
                if (token == rejected) {
                    // The plain provider still has the token HA refused: the refresh after it failed for a while.
                    given = awaitToken(force = true)
                    token = usable(given)
                    fresh = true
                    if (token == rejected) throw NoSignIn("the refreshed token is the refused one")
                }
                connection = (given as? HaToken.Ok)?.connection
                if (closed.get()) return
                connection?.checkSocket(wsUrl)
                ws = if (connection == null) connect(wsUrl)
                else connectLongLived(wsUrl, HaDashboardClient.UPGRADE_TIMEOUT_MS, connection)
                socket = ws
                // close() may have run while connect() was in flight and found no socket to close: close this one.
                if (closed.get()) return
                watchdog = authWatchdog(ws)
                val hello = ws.receive()?.let(::JSONObject) ?: throw IOException("Closed before greeting")
                if (hello.optString("type") != "auth_required") throw IOException("Unexpected greeting: ${hello.optString("type")}")

                // Auth is written inline, before the first receive: nothing else may be on the wire until auth_ok.
                connection?.check()
                ws.send(JSONObject().put("type", "auth").put("access_token", token).toString())
                val auth = ws.receive()?.let(::JSONObject) ?: throw IOException("Closed during auth")
                when (auth.optString("type")) {
                    "auth_ok" -> {
                        watchdog.interrupt()
                        backoffMs = 1_000L
                        rejected = null
                        // A network that came up before this connection is no reason to skip the next one's backoff.
                        backoffLock.locked {
                            networkBack = false
                            authenticated = true
                        }
                        lastHeard = System.nanoTime()
                        callingOut("auth_ok")
                        events.onAuthenticated(auth)
                        keepAlive(ws, connectionGen.get())
                    }
                    "auth_invalid" -> {
                        rejected = token
                        // Try once with a forced refresh token before reporting auth required. The refreshed token
                        // itself goes into the next handshake: the plain provider may still hand out the old one. A
                        // refresh that fails for a reason that may pass (no network, a slow Home Assistant) throws,
                        // and is waited out as a lost connection: the panel is still signed in, and its sign-in
                        // screen never shows, so nothing else would ever connect this page again.
                        // No token was sent: a refresh would withhold it again, so the sign-in it is, once.
                        if (!fresh && !withheld) {
                            val next = awaitToken(force = true)
                            if (usable(next) != token) {
                                refreshed = next
                                runCatching { ws.close() }
                                continue
                            }
                        }
                        if (!closed.get()) events.onAuthRequired()
                        return
                    }
                    else -> throw IOException("Unexpected auth reply: ${auth.optString("type")}")
                }

                while (!closed.get()) {
                    // A clean close by HA (or its proxy) is still a lost connection: the panel shows it and retries.
                    val raw = ws.receive() ?: throw IOException("Closed by Home Assistant")
                    lastHeard = System.nanoTime()
                    handleIncoming(JSONObject(raw))
                }
            } catch (_: AccessDenied) {
                return
            } catch (e: NoSignIn) {
                if (!closed.get()) events.onAuthRequired()
                return
            } catch (e: Exception) {
                if (!closed.get()) contained("disconnect") { callingOut("a disconnect"); events.onDisconnected(whyEnded(ws, e)) }
            } finally {
                watchdog?.interrupt()
                connection?.closePreconnected() // taken by now, or never
                runCatching { ws?.close() }
                // A throw while a connection ends is reported, never the reader's end: a reader that dies here never
                // reconnects, and the panel stays offline until the app restarts (#1132).
                contained("connection end") { failOutstanding() }
            }
            if (closed.get()) break
            val woken = try {
                backoffWait(backoffMs)
            } catch (_: InterruptedException) {
                break
            }
            // Woken by a network that came back: the next wait starts over at a second, as on a fresh start.
            backoffMs = if (woken) 1_000L else (backoffMs * 2).coerceAtMost(10_000L)
        }
    }

    /** Guards [networkBack]; [networkAvailable] and [close] notify it to cut [backoffWait] short. */
    private val backoffLock = OrderedLock(OrderedLock.LEAF, "backoffLock", leaf = true)

    /** A network came up since the last connection was made ([networkAvailable]). Under [backoffLock]. */
    private var networkBack = false

    /**
     * Waits [ms] before the next connection attempt, or less: true when [networkAvailable] cut it short (a network
     * that came up while the connection was down, or during the wait). [close] ends it too.
     */
    private fun backoffWait(ms: Long): Boolean = backoffLock.locked {
        val end = System.nanoTime() + ms * 1_000_000L
        while (!networkBack && !closed.get()) {
            val leftMs = (end - System.nanoTime()) / 1_000_000L
            if (leftMs <= 0) break
            backoffLock.await(leftMs)
        }
        networkBack.also { networkBack = false }
    }

    /** A network came up ([HaDashboardClient.networkAvailable]): a reconnect waiting out its backoff tries again now. */
    fun networkAvailable() {
        backoffLock.locked {
            networkBack = true
            backoffLock.wakeAll()
        }
    }

    /**
     * Ends the connection's state. Every request still waiting for its result fails once, with `disconnected`, so a
     * caller (an island's `callWS` promise) settles. Nothing is replayed: HA may have run it already. The client hears
     * the generation that ended twice, with no transport lock held: before the callbacks ([Events.onGenerationEnded])
     * and after them ([Events.onConnectionEnded]). Both on the reader thread, before it can connect again.
     */
    private fun failOutstanding() {
        val orphaned: List<Int>
        val ended: Int
        queueLock.locked {
            // Requests of this connection settle no more: their callbacks (below, or a late send_failed) see an older
            // generation than the next connection's, and a request that names this one (`expectedGen`) isn't sent.
            ended = connectionGen.getAndIncrement()
            authenticated = false
            socket = null
            // Copied through toArray: the writer (a failed send) and the pong check remove from `pending` without
            // this lock, and toList() of a one-entry key set reads its size, then next(), which throws when that
            // entry went in between (#1132).
            orphaned = ArrayList(pending.keys)
            subscriptions.clear()
        }
        val end = "the end of a connection"
        // Outside queueLock, before the callbacks: what the client held for the ended connection goes first.
        callingOut(end)
        events.onGenerationEnded(ended)
        for (id in orphaned) {
            // Claimed with remove: the writer's send_failed path may have taken it already, and only one may call it.
            val cb = pending.remove(id) ?: continue
            runCatching {
                cb(
                    JSONObject().put("id", id).put("type", "result").put("success", false)
                        .put("error", JSONObject().put("code", DISCONNECTED).put("message", "Connection to Home Assistant lost")),
                )
            }
        }
        // After the callbacks, outside queueLock: the client resets what it counted for this connection.
        callingOut(end)
        events.onConnectionEnded(ended)
    }

    /** When the reader last got a message from Home Assistant ([System.nanoTime]). */
    @Volatile private var lastHeard = 0L

    /** The socket a write failed on, and how: its reader only sees that it was closed, as if Home Assistant had. */
    @Volatile private var brokenSend: Pair<HaSocket, Exception>? = null

    private fun whyEnded(ws: HaSocket?, e: Exception): String {
        // However its read ended: a socket closed under its reader throws "Socket closed".
        if (ws != null && silent === ws) return NO_ANSWER
        val send = brokenSend?.takeIf { it.first === ws }?.second ?: return e.message ?: e.javaClass.simpleName
        return "Sending failed: ${send.javaClass.simpleName}: ${send.message}"
    }

    /** The socket [keepAlive] gave up on: its reader reports the drop as [NO_ANSWER]. */
    @Volatile private var silent: HaSocket? = null

    /**
     * Every [keepAliveMs] while connection [gen] lasts on [ws]: the token is asked for again, so its consumers (images,
     * the island proxy, an island's `hass.auth`) get a fresh one before HA's 30-minute token expires (the provider
     * hands out its cached one until then); and a `ping` goes out. When neither its `pong` nor anything else comes back
     * within [pongTimeoutMs], the connection is dead without having said so (HA's host lost power, a router dropped
     * it): the socket is closed and the reader reconnects. HA's frontend pings in the same way.
     */
    private fun keepAlive(ws: HaSocket, gen: Int) {
        fun live() = !closed.get() && gen == connectionGen.get() && socket === ws
        schedule(keepAliveMs) {
            if (!live()) return@schedule
            // The next check is due whatever this one finds; a dead connection ends the chain (live() fails).
            keepAlive(ws, gen)
            refreshToken(force = false) {}
            val sentAt = System.nanoTime()
            val answered = AtomicBoolean(false)
            val pingId = request(JSONObject().put("type", "ping")) { res -> if (!isTransportError(res)) answered.set(true) }
            if (pingId <= 0) return@schedule
            schedule(pongTimeoutMs) {
                // The check is the ping's end: a pong that never came (the connection lived on other traffic) leaves no
                // callback behind in [pending], one per check for as long as the connection lasts.
                pending.remove(pingId)
                // A pong held up behind a big message still counts: anything heard since the ping means it lives.
                if (!live() || answered.get() || lastHeard - sentAt > 0) return@schedule
                silent = ws
                runCatching { ws.close() }
            }
        }
    }

    /** [HaDashboardClient.refreshToken]: the provider's token now ([force]: a refreshed one); none once closed. */
    fun refreshToken(force: Boolean, done: (HaToken) -> Unit) {
        if (closed.get()) { done(HaToken.SignedOut("closed")); return }
        tokenProvider(force, done)
    }

    /**
     * Runs [block] after [delayMs] on the transport's timer (or its [scheduler]); false (and nothing runs) once the
     * client is closed.
     */
    fun schedule(delayMs: Long, block: () -> Unit): Boolean {
        scheduler?.let { s -> return !closed.get() && s(delayMs) { if (!closed.get()) runCatching(block) } }
        val t = timerLock.locked {
            // Checked under the lock close() takes to stop the timer: a closed client starts no new one.
            if (closed.get()) return false
            timer ?: Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "vitro-ha-timer").apply { isDaemon = true }
            }.also { timer = it }
        }
        return try {
            t.schedule({ callingOut("a timer task"); runCatching(block) }, delayMs, TimeUnit.MILLISECONDS)
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    /** Closes [ws] if Home Assistant hasn't greeted and accepted the token within [authTimeoutMs]. */
    private fun authWatchdog(ws: HaSocket): Thread = Thread({
        try {
            Thread.sleep(authTimeoutMs)
            if (!authenticated || socket !== ws) runCatching { ws.close() }
        } catch (_: InterruptedException) {
        }
    }, "vitro-ha-auth-timeout").apply {
        isDaemon = true
        start()
    }

    private fun handleIncoming(msg: JSONObject) {
        callingOut("a result or event")
        val id = msg.optInt("id", -1)
        when (msg.optString("type")) {
            "result" -> pending.remove(id)?.let { cb -> contained("result") { cb(msg) } }
            // The answer to a `ping` (an island's callWS can send one): settle it as a result, or its promise hangs.
            "pong" -> pending.remove(id)?.let { cb ->
                contained("result") { cb(JSONObject().put("id", id).put("type", "result").put("success", true).put("result", JSONObject.NULL)) }
            }
            // An event that is a list (`config_entries/flow/subscribe`'s messages) comes as `{"items": [...]}`.
            "event" -> (msg.optJSONObject("event") ?: msg.optJSONArray("event")?.let { JSONObject().put("items", it) })
                ?.let { ev -> subscriptions[id]?.let { cb -> contained("event") { cb(ev) } } }
        }
    }

    /**
     * Sends [msg] as a request: [onResult] gets its `result` (or a made-up `disconnected` / `send_failed` one), once.
     * The wire id, or -1 when it wasn't queued: no connection, or [expectedGen] (when given) has ended.
     */
    fun request(msg: JSONObject, expectedGen: Int? = null, onResult: (JSONObject) -> Unit): Int = queueLock.locked {
        if (expectedGen != null && expectedGen != connectionGen.get()) return -1
        val id = nextId.getAndIncrement()
        msg.put("id", id)
        pending[id] = onResult
        if (!send(msg)) {
            pending.remove(id)
            return -1
        }
        id
    }

    /** [subscribeWithId] for a callback that needs only the event. */
    fun subscribe(msg: JSONObject, expectedGen: Int? = null, onEvent: (JSONObject) -> Unit): Int =
        subscribeWithId(msg, expectedGen = expectedGen) { _, ev -> onEvent(ev) }

    /**
     * Subscribes [msg]: [onEvent] gets each event with the subscription's own id, valid even for an event that beats the
     * return. [onError] runs once if Home Assistant rejects it or the connection drops before it starts, never after a
     * cancel ([unsubscribe]); [onStarted] once Home Assistant accepted it, unless cancelled first. The wire id, or -1
     * when it wasn't queued (as [request]).
     */
    fun subscribeWithId(
        msg: JSONObject,
        onError: ((JSONObject?) -> Unit)? = null,
        onStarted: (() -> Unit)? = null,
        expectedGen: Int? = null,
        onEvent: (id: Int, event: JSONObject) -> Unit,
    ): Int = queueLock.locked {
        if (expectedGen != null && expectedGen != connectionGen.get()) return -1
        val id = nextId.getAndIncrement()
        msg.put("id", id)
        subscriptions[id] = { ev -> onEvent(id, ev) }
        val state = SubscriptionState()
        subscriptionStates[id] = state
        pending[id] = { res ->
            // The result and a cancel decide under the subscription's own lock, so neither can slip past the other.
            var started = false
            val report = state.monitor.locked {
                state.settled = true
                subscriptionStates.remove(id)
                if (res.optBoolean("success", false)) {
                    started = !state.cancelled
                    false
                } else {
                    subscriptions.remove(id)
                    // Only an explicit cancel keeps it quiet: a rejection or a lost connection (which clears the
                    // subscriptions before it answers this) is reported once.
                    !state.cancelled
                }
            }
            if (report) onError?.invoke(res.optJSONObject("error"))
            if (started) onStarted?.invoke()
        }
        if (!send(msg)) {
            subscriptions.remove(id)
            subscriptionStates.remove(id)
            pending.remove(id)
            return -1
        }
        id
    }

    /** One subscription until its result: whether it was cancelled first, and whether the result has settled it. */
    private class SubscriptionState {
        /** Its monitor: a leaf ([OrderedLock.LEAF]). */
        val monitor = OrderedLock(OrderedLock.LEAF, "subscription state", leaf = true)
        var cancelled = false
        var settled = false
    }

    /** Subscriptions waiting for their result; each leaves the map when it settles, so nothing outlives a subscription. */
    private val subscriptionStates = ConcurrentHashMap<Int, SubscriptionState>()

    /** Ends subscription [subscriptionId]: no more events, and its error (if its result is still to come) stays quiet. */
    fun unsubscribe(subscriptionId: Int) {
        subscriptionStates[subscriptionId]?.let { st -> st.monitor.locked { if (!st.settled) st.cancelled = true } }
        subscriptions.remove(subscriptionId)
        val msg = JSONObject().put("type", "unsubscribe_events").put("subscription", subscriptionId)
        request(msg) {}
    }

    /** How many requests wait for their result (tests). */
    fun pendingCount(): Int = pending.size

    /** A callback of the client's ([where]) is about to run: no transport lock may be held ([LockOrder], tests only). */
    private fun callingOut(where: String) {
        if (OrderedLock.checking) LockOrder.assertNotHeld(where, listOf(queueLock, sendLock, backoffLock, timerLock))
    }

    /**
     * Queues [msg] for the writer thread. True means it was accepted, not that it is on the wire: a write that
     * fails there answers the request with a `send_failed` error and drops the connection, so the caller's
     * callback still fires.
     */
    private fun send(msg: JSONObject): Boolean {
        if (closed.get() || !authenticated) return false
        val ws = socket ?: return false
        val payload = msg.toString()
        val id = msg.optInt("id", -1)
        return try {
            sendExecutor.execute {
                try {
                    sendLock.locked { ws.send(payload) }
                } catch (e: Exception) {
                    if (!closed.get()) {
                        callingOut("a failed send")
                        pending.remove(id)?.invoke(
                            JSONObject().put("id", id).put("type", "result").put("success", false)
                                .put("error", JSONObject().put("code", SEND_FAILED).put("message", e.message ?: "Send failed")),
                        )
                        subscriptions.remove(id)
                        // Closed already: that ended the connection, and this write only came after it.
                        if (!ws.isClosed) brokenSend = ws to e
                        runCatching { ws.close() } // a dead write ends the connection; the reader loop reconnects
                    }
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    /**
     * The provider's token for a handshake, waiting up to [tokenWaitMs]. A provider that doesn't answer by then is
     * [HaToken.Transient], never a sign-in that ended: the panel's token request may be only slow.
     */
    private fun awaitToken(force: Boolean): HaToken {
        val latch = java.util.concurrent.CountDownLatch(1)
        val got = java.util.concurrent.atomic.AtomicReference<HaToken?>(null)
        // For a connection that's opened with it at once, and for no other ask ([refreshToken]).
        HaToken.toConnect { tokenProvider(force) { t ->
            got.compareAndSet(null, t)
            latch.countDown()
        } }
        latch.await(tokenWaitMs, TimeUnit.MILLISECONDS)
        return got.get() ?: HaToken.Transient("no token within ${tokenWaitMs / 1_000} s")
    }

    /**
     * [token]'s own token, or none (empty) when it is withheld from this server; one to be had later throws an
     * [IOException], no sign-in a [NoSignIn].
     */
    private fun usable(token: HaToken): String = when (token) {
        is HaToken.Ok -> token.token
        is HaToken.Withheld -> ""
        is HaToken.Transient -> throw IOException("No Home Assistant token for now: ${token.reason}")
        is HaToken.SignedOut -> throw NoSignIn(token.reason)
        is HaToken.Denied -> throw AccessDenied(token.reason)
    }

    /** The panel has no sign-in for this Home Assistant ([HaToken.SignedOut]): the reader stops and hands off. */
    private class NoSignIn(reason: String) : Exception(reason)

    /** Home Assistant returned 403 ([HaToken.Denied]): stop the reader without opening sign-in. */
    private class AccessDenied(reason: String) : Exception(reason)

    companion object {
        /**
         * Runs one result or event callback on the reader thread. A throw in it (a parser edge case, a card's callback)
         * is that callback's alone: it is reported ([VitroFailures]) and the connection carries on. Left to the reader's
         * loop, it would drop the connection, and a config that throws every time would reconnect forever.
         */
        internal inline fun contained(where: String, block: () -> Unit) {
            try {
                block()
            } catch (e: Exception) {
                VitroFailures.report("socket $where", null, e)
            } catch (e: StackOverflowError) {
                VitroFailures.report("socket $where", null, e)
            }
        }

        /** [HaDashboardClient.connectLongLived]. */
        fun connectLongLived(url: String, upgradeTimeoutMs: Int, connector: SocketConnector = HappyEyeballs()): HaSocket {
            return inOneDeadline(upgradeTimeoutMs, { claimPreconnected(url, it, connector) }) { left, pre -> upgradeLongLived(url, left, connector, pre) }
        }

        /** Takes the early connection or makes one: [totalMs] for all of it, the wait for the early one and a second try included. */
        internal fun <T> inOneDeadline(
            totalMs: Int,
            claim: (leftMs: Int) -> EarlySocket.Open?,
            clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
            upgrade: (leftMs: Int, pre: EarlySocket.Open?) -> T,
        ): T {
            val end = clockMs() + totalMs
            fun left(): Int = (end - clockMs()).toInt().also { if (it <= 0) throw java.net.SocketTimeoutException("upgrade took too long") }
            val pre = claim(left())
            if (pre != null) {
                try {
                    return upgrade(left(), pre)
                } catch (e: IOException) {
                    pre.close()
                    if (e is java.net.SocketTimeoutException) throw e
                    // Fall back once to a fresh TCP/TLS dial if the preconnected socket was closed idle by the peer.
                }
            }
            return upgrade(left(), null)
        }

        private fun claimPreconnected(url: String, upgradeTimeoutMs: Int, connector: SocketConnector): EarlySocket.Open? {
            val hc = connector as? HomeConnection ?: return null
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            val secure = uri.scheme == "wss"
            if (!secure && uri.scheme != "ws") return null
            val host = uri.host?.removeSurrounding("[", "]") ?: return null
            val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
            return hc.takePreconnected(host, port, secure, minOf(8_000, upgradeTimeoutMs))
        }

        private fun upgradeLongLived(
            url: String,
            upgradeTimeoutMs: Int,
            connector: SocketConnector,
            pre: EarlySocket.Open?,
        ): HaSocket {
            val lock = Any()
            var tcp: Socket? = pre?.plain
            var expired = false
            var finished = false
            val timer = Thread({
                try {
                    Thread.sleep(upgradeTimeoutMs.toLong())
                    synchronized(lock) {
                        if (!finished) {
                            expired = true
                            runCatching { tcp?.close() }
                        }
                    }
                } catch (_: InterruptedException) {
                }
            }, "vitro-ha-upgrade-timeout").apply { isDaemon = true; start() }
            val tlsFactory = pre?.tls?.let(::singleUseTlsFactory) ?: HttpsTrust.sockets
            val ws = try {
                WsClient.connect(url, connectTimeoutMs = 8_000, readTimeoutMs = 0, tls = tlsFactory) { host, port, timeoutMs ->
                    val s = pre?.plain ?: connector.connect(host, port, timeoutMs)
                    synchronized(lock) {
                        tcp = s
                        if (expired) { runCatching { s.close() }; throw java.net.SocketTimeoutException("upgrade took too long") }
                    }
                    s
                }
            } catch (e: IOException) {
                // The timer closing the socket mid-upgrade surfaces as a closed-socket error: report it as the timeout.
                if (synchronized(lock) { expired }) throw java.net.SocketTimeoutException("upgrade took too long")
                throw e
            } finally {
                synchronized(lock) { finished = true }
                timer.interrupt()
            }
            if (synchronized(lock) { expired }) {
                ws.abort()
                throw java.net.SocketTimeoutException("upgrade took too long")
            }
            HaOversize.limit(ws)
            return object : HaSocket {
                override fun send(text: String) = ws.sendText(text)
                override fun receive(): String? {
                    while (true) {
                        // A message over the limit, read past: its stand-in, and the connection carries on ([HaOversize]).
                        val m = try { ws.receive() } catch (e: WsClient.MessageTooLargeException) { return HaOversize.standIn(e) ?: throw e }
                            ?: return null
                        if (m.text) return m.data.toString(Charsets.UTF_8)
                    }
                }
                override fun close() = ws.abort()
                override val isClosed: Boolean get() = ws.closed
            }
        }

        private fun singleUseTlsFactory(preTls: SSLSocket): SSLSocketFactory {
            val base = HttpsTrust.sockets ?: SSLSocketFactory.getDefault() as SSLSocketFactory
            return object : SSLSocketFactory() {
                override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites
                override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites
                override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket = preTls
                override fun createSocket(host: String?, port: Int): Socket = base.createSocket(host, port)
                override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
                    base.createSocket(host, port, localHost, localPort)
                override fun createSocket(host: InetAddress?, port: Int): Socket = base.createSocket(host, port)
                override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
                    base.createSocket(address, port, localAddress, localPort)
            }
        }
    }
}
