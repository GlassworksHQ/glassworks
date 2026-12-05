package dev.glassworks.speaker

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import dev.glassworks.raop.DacpRemote
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The AirPlay sender's remote control, as the halo's buttons use it: the receiver names it ([DacpRemote]), [find] looks
 * up where it listens over mDNS (`iTunes_Ctrl_<DACP-ID>._dacp._tcp`), and [send] asks it to pause or skip. Until it's
 * found there are no buttons; a send the sender refuses or doesn't answer drops them again, and the sheet goes back to
 * saying where to pause and skip. One remote at a time: a new sender's replaces the last. Thread-safe.
 *
 * @param find Looks up [DacpRemote.serviceName] and returns its port and address, or null: blocking, from a thread of
 *   this class. [mdns] in the app; a fake in tests.
 * @param onChanged [ready] changed. Called on any thread.
 */
class AirPlayRemote(
    private val find: (DacpRemote) -> Found?,
    private val onChanged: () -> Unit,
) {
    /** Where the remote answers: [port] on [host]. */
    data class Found(val port: Int, val host: InetAddress)

    private val lock = Any()
    private var remote: DacpRemote? = null // guarded by lock
    private var found: Found? = null // guarded by lock

    /** The remote is known and answers: the halo can offer its buttons. */
    val ready: Boolean get() = synchronized(lock) { found != null }

    /** A session named its remote ([DacpRemote]): look it up on a thread of its own. Null forgets it (the session ended). */
    fun use(r: DacpRemote?) {
        val changed = synchronized(lock) {
            if (r == remote) return
            val had = found != null
            remote = r
            found = null
            had
        }
        if (changed) onChanged()
        if (r == null) return
        Thread({
            val f = try { find(r) } catch (e: RuntimeException) { Log.w(TAG, "AirPlay: looking up the sender's remote failed", e); null }
            if (f == null) { Log.i(TAG, "AirPlay: the sender's remote control wasn't found; no buttons"); return@Thread }
            val now = synchronized(lock) { (remote === r).also { if (it) found = f } }
            if (now) { Log.i(TAG, "AirPlay: the sender's remote control answers on port ${f.port}"); onChanged() }
        }, "airplay-dacp").apply { isDaemon = true }.start()
    }

    /**
     * Sends [command] to the sender's remote. False when there's none ready, or the sender refused or didn't answer:
     * then the buttons go. Blocking (a network round trip, at most a few seconds): not on the main thread.
     */
    fun send(command: DacpRemote.Command): Boolean {
        val (r, f) = synchronized(lock) { (remote ?: return false) to (found ?: return false) }
        if (r.send(command, f.port, f.host)) return true
        Log.w(TAG, "AirPlay: the sender didn't take '${command.path}'; no buttons until it plays again")
        val dropped = synchronized(lock) { (remote === r && found === f).also { if (it) found = null } }
        if (dropped) onChanged()
        return false
    }

    companion object {
        const val TAG = "Glassworks.AirPlay"
        /** How long the lookup waits for the sender's announcement. */
        const val FIND_MS = 10_000L

        /**
         * Finds the remote over mDNS with Android's [NsdManager]: browses [DacpRemote.SERVICE_TYPE] for the instance
         * named [DacpRemote.serviceName] (case aside) and resolves it. The address is the one resolved; the sender's
         * own when mDNS gives none. Null after [FIND_MS].
         */
        fun mdns(context: Context): (DacpRemote) -> Found? = { r ->
            val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
            val done = CountDownLatch(1)
            var result: Found? = null
            val resolve = object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { done.countDown() }
                override fun onServiceResolved(info: NsdServiceInfo) {
                    if (info.port in 1..65535) result = Found(info.port, info.host ?: r.sender)
                    done.countDown()
                }
            }
            val browse = object : NsdManager.DiscoveryListener {
                @Volatile var resolving = false
                override fun onDiscoveryStarted(serviceType: String) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { done.countDown() }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onServiceLost(info: NsdServiceInfo) {}
                override fun onServiceFound(info: NsdServiceInfo) {
                    if (resolving || !info.serviceName.equals(r.serviceName, ignoreCase = true)) return
                    resolving = true
                    try { nsd.resolveService(info, resolve) } catch (_: RuntimeException) { done.countDown() }
                }
            }
            try {
                nsd.discoverServices(DacpRemote.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, browse)
                done.await(FIND_MS, TimeUnit.MILLISECONDS)
                result
            } catch (_: InterruptedException) {
                null
            } finally {
                runCatching { nsd.stopServiceDiscovery(browse) }
            }
        }
    }
}
