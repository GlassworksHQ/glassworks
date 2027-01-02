/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import dev.glassworks.raop.DacpRemote
import java.net.InetAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The AirPlay sender's remote control, as the halo's buttons use it: the receiver names it ([DacpRemote]), [find] looks
 * up where it listens over mDNS (`iTunes_Ctrl_<DACP-ID>._dacp._tcp`), and [send] asks it to pause or skip. Until it's
 * found there are no buttons; a send the sender refuses or doesn't answer drops them again, and the sheet goes back to
 * saying where to pause and skip. One remote at a time: a new sender's replaces the last. Thread-safe.
 *
 * Only the sender gets the session's `Active-Remote` token: a lookup that resolves to another host is ignored
 * ([DacpRemote.isSender]), and [DacpRemote.send] connects to the address the AirPlay session came from.
 *
 * Each run of the receiver owns the remote while it runs ([open], [close]): a sender a stopped run named can't come
 * back, however late its callback.
 *
 * @param find Looks up [DacpRemote.serviceName] and returns its port and address, or null: blocking, from a thread of
 *   this class. [mdns] in the app; a fake in tests.
 * @param onChanged [ready] changed. Called on any thread, never under a lock of this class.
 * @param sends Where [send] carries out commands: a queue of their own, so a sender slow to answer never holds up the
 *   pane's switches or its stop.
 */
class AirPlayRemote(
    private val find: (DacpRemote) -> Found?,
    private val onChanged: () -> Unit,
    private val sends: Executor = sendQueue(),
) {
    /** Where mDNS says the remote answers: [port], announced from [host] (null when it gave none). */
    data class Found(val port: Int, val host: InetAddress?)

    private val lock = Any()
    private var owner: Any? = null // guarded by lock
    private var remote: DacpRemote? = null // guarded by lock
    private var found: Found? = null // guarded by lock

    /** The remote is known and answers: the halo can offer its buttons. */
    val ready: Boolean get() = synchronized(lock) { found != null }

    /** A run of the receiver starts: only remotes [owner] names count from now on ([use]); the last run's goes. */
    fun open(owner: Any) = set { this.owner = owner; remote = null; true }

    /** [owner]'s run stopped: its remote goes, and nothing it names later is used. */
    fun close(owner: Any) = set { (this.owner === owner).also { if (it) { this.owner = null; remote = null } } }

    /**
     * [owner]'s session named its remote ([DacpRemote]): look it up on a thread of its own. Null forgets it (the
     * session ended). Ignored unless [owner] is the run [open] named last and hasn't [close]d.
     */
    fun use(owner: Any, r: DacpRemote?) {
        var named = false
        set {
            if (this.owner !== owner || r == remote) return@set false
            remote = r
            named = r != null
            true
        }
        if (named && r != null) lookUp(r)
    }

    /** Changes the remote under the lock with [change] (false: it didn't), drops what was found, then says so. */
    private inline fun set(change: () -> Boolean) {
        val had = synchronized(lock) {
            if (!change()) return
            (found != null).also { found = null }
        }
        if (had) onChanged()
    }

    private fun lookUp(r: DacpRemote) {
        Thread({
            val f = try { find(r) } catch (e: RuntimeException) { Log.w(TAG, "AirPlay: looking up the sender's remote failed", e); null }
            if (f == null) { Log.i(TAG, "AirPlay: the sender's remote control wasn't found; no buttons"); return@Thread }
            // Anyone on the network can announce iTunes_Ctrl_<id>: a port from another host isn't the sender's.
            if (!r.isSender(f.host)) { Log.w(TAG, "AirPlay: the sender's remote control is announced from another address; ignored, no buttons"); return@Thread }
            val now = synchronized(lock) { (remote === r).also { if (it) found = f } }
            if (now) { Log.i(TAG, "AirPlay: the sender's remote control answers on port ${f.port}"); onChanged() }
        }, "airplay-dacp").apply { isDaemon = true }.start()
    }

    /**
     * Queues [command] for the sender's remote, and returns at once. False when there's none ready, or too many are
     * waiting. A queued command goes only to the sender that was current when it was asked; if that sender has gone,
     * it's dropped. When the sender refuses or doesn't answer, the buttons go.
     */
    fun send(command: DacpRemote.Command): Boolean {
        val (r, f) = synchronized(lock) { (remote ?: return false) to (found ?: return false) }
        return try {
            sends.execute { carryOut(r, f, command) }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    private fun current(r: DacpRemote, f: Found) = synchronized(lock) { remote === r && found === f }

    private fun carryOut(r: DacpRemote, f: Found, command: DacpRemote.Command) {
        if (!current(r, f)) { Log.i(TAG, "AirPlay: '${command.path}' dropped: the sender it was for has gone"); return }
        if (r.send(command, f.port)) return
        Log.w(TAG, "AirPlay: the sender didn't take '${command.path}'; no buttons until it plays again")
        val dropped = synchronized(lock) { (remote === r && found === f).also { if (it) found = null } }
        if (dropped) onChanged()
    }

    /** The parts of [NsdManager] the lookup uses, so tests can stand in for it. */
    internal interface Nsd {
        /** Browses [type]: [found] for each service seen, [failed] if browsing couldn't start. Returns how to stop. */
        fun browse(type: String, found: (NsdServiceInfo) -> Unit, failed: () -> Unit): () -> Unit
        /** Resolves [info]: [done] with the resolved service, or with null and the error code. Once. */
        fun resolve(info: NsdServiceInfo, done: (NsdServiceInfo?, Int) -> Unit)
    }

    companion object {
        const val TAG = "Glassworks.AirPlay"
        /** How long the lookup waits for the sender's announcement, retries included. */
        const val FIND_MS = 10_000L
        /** The first wait before resolving again after a refusal; it doubles, up to [RETRY_MAX_MS]. */
        const val RETRY_MS = 250L
        private const val RETRY_MAX_MS = 2_000L
        /** Commands that may wait behind one the sender is slow to answer. */
        private const val QUEUED = 8

        /** One thread, only while there's something to send; at most [QUEUED] commands wait. */
        private fun sendQueue(): Executor = ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(QUEUED)) { r ->
            Thread(r, "airplay-dacp-send").apply { isDaemon = true }
        }

        /**
         * Finds the remote over mDNS with Android's [NsdManager]: browses [DacpRemote.SERVICE_TYPE] for the instance
         * named [DacpRemote.serviceName] (case aside) and resolves it. Null after [FIND_MS].
         */
        fun mdns(context: Context): (DacpRemote) -> Found? = { r ->
            (context.getSystemService(Context.NSD_SERVICE) as? NsdManager)?.let { lookup(AndroidNsd(it), r) }
        }

        /**
         * The lookup [mdns] makes, on [nsd]. Android before 14 resolves one service at a time and refuses another
         * meanwhile (`FAILURE_ALREADY_ACTIVE`): a refused or failed resolve is tried again, waiting [retryMs] and
         * then twice as long each time, until [findMs] is up.
         */
        internal fun lookup(nsd: Nsd, r: DacpRemote, findMs: Long = FIND_MS, retryMs: Long = RETRY_MS): Found? {
            val deadline = System.nanoTime() + findMs * 1_000_000L
            fun left() = (deadline - System.nanoTime()) / 1_000_000L
            val end = NsdServiceInfo()
            val seen = LinkedBlockingQueue<NsdServiceInfo>()
            val stop = nsd.browse(
                DacpRemote.SERVICE_TYPE,
                found = { if (it.serviceName.equals(r.serviceName, ignoreCase = true)) seen.offer(it) },
                failed = { seen.offer(end) },
            )
            try {
                val info = seen.poll(left(), TimeUnit.MILLISECONDS) ?: return null
                if (info === end) return null
                var wait = retryMs
                while (true) {
                    val answer = LinkedBlockingQueue<Pair<NsdServiceInfo?, Int>>()
                    try {
                        nsd.resolve(info) { resolved, code -> answer.offer(resolved to code) }
                    } catch (_: RuntimeException) {
                        answer.offer(null to -1)
                    }
                    val (resolved, code) = answer.poll(left(), TimeUnit.MILLISECONDS) ?: return null
                    if (resolved != null) return if (resolved.port in 1..65535) Found(resolved.port, resolved.host) else null
                    if (left() <= wait) return null
                    Log.i(TAG, "AirPlay: resolving the sender's remote control was refused ($code); trying again")
                    Thread.sleep(wait)
                    wait = (wait * 2).coerceAtMost(RETRY_MAX_MS)
                }
            } catch (_: InterruptedException) {
                return null
            } finally {
                stop()
            }
        }
    }

    private class AndroidNsd(private val nsd: NsdManager) : Nsd {
        override fun browse(type: String, found: (NsdServiceInfo) -> Unit, failed: () -> Unit): () -> Unit {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = failed()
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onServiceLost(info: NsdServiceInfo) {}
                override fun onServiceFound(info: NsdServiceInfo) = found(info)
            }
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
            return { runCatching { nsd.stopServiceDiscovery(listener) } }
        }

        // A listener for each try: Android keeps one in use until its answer comes.
        override fun resolve(info: NsdServiceInfo, done: (NsdServiceInfo?, Int) -> Unit) =
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = done(null, errorCode)
                override fun onServiceResolved(info: NsdServiceInfo) = done(info, 0)
            })
    }
}
