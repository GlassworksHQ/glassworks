/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import dev.glassworks.esphome.ApiServer
import android.content.SharedPreferences
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HttpPoster
import dev.glassworks.pocket.setup.TypedAddress
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Finds Home Assistant without asking (docs/onboarding.md, step 3):
 *
 * 1. mDNS browse for `_home-assistant._tcp` with [NsdManager]; TXT `internal_url` / `base_url`, then
 *    the resolved address ([HaUrls.candidates]).
 * 2. The address of the first ESPHome API client whose `HelloRequest.client_info` starts with
 *    "Home Assistant" (HA's `CLIENT_INFO`), port 8123.
 *
 * Every candidate is confirmed with `GET <url>/manifest.json` before it is stored in
 * [KioskPrefs.haUrl]. A manually entered URL is never overwritten; an mDNS result replaces one
 * learnt from the ESPHome connection. Once the panel is signed in, its address changes by itself only to
 * follow its own Home Assistant ([HaChoice]); another one is kept as [other], for a person to choose.
 */
class HaDiscovery(
    context: Context,
    private val http: HttpPoster,
    /** Between the two asks before the panel's own address counts as silent. */
    private val againMs: Long = 2_000L,
    /**
     * Gets every Home Assistant that answers, by its own name, on this object's thread, and nothing is stored: for a
     * screen where someone picks theirs (dev.glassworks.pocket.setup). Null, the panel's: [HaChoice] decides.
     */
    private val found: ((Found) -> Unit)? = null,
    /** Gets every Home Assistant that's announced, as it says it itself, on this object's thread. Nobody is asked, and nothing is stored. */
    private val heard: ((HaService) -> Unit)? = null,
    private val onChanged: (url: String, source: String) -> Unit,
) {
    /** One Home Assistant on this network: the name someone gave their home, "" when it has none, and where it answers. */
    data class Found(val name: String, val url: String)

    /** Another Home Assistant that answered at [url], called [name] ("" when it says none). */
    class Other internal constructor(internal val service: HaService, val url: String) {
        val name: String get() = service.name
    }

    companion object {
        private const val TAG = "Glassworks.Discovery"
        const val SOURCE_MDNS = "mdns"
        const val SOURCE_ESPHOME = "esphome"
        const val SOURCE_MANUAL = "manual"
        /** How long it looks. */
        const val BROWSE_MS = 60_000L
        /** After [useOther]: the answer to who chose it gets out before the app may restart. */
        private const val ANSWER_MS = 1_500L

        /**
         * One Home Assistant's addresses in the order to try: [known], which the panel uses, first while it is one of them. Its
         * name may not resolve for a moment, and another address for the same one counts as another Home Assistant for a
         * settings PIN ([dev.glassworks.settings.PinLock.trustsHome]).
         */
        internal fun inOrder(found: List<String>, known: String?): List<String> = found.sortedBy { it != known }
    }

    private val ctx = context.applicationContext
    private val prefs = KioskPrefs(ctx)

    /** What a new address means for the Home Assistant that has the panel. */
    val moves = HomeMoves(prefs)
    /**
     * Android's mDNS client, made on first use on [exec]'s thread (only the browse and its resolves use it). Never on
     * the main thread: NsdManager's constructor waits for its channel to system_server's NsdService to connect, which
     * took 211-228 ms of the S1's cold start (2026-11-28) while NsdService started the mdnssd daemon.
     */
    private val nsd: NsdManager? by lazy { ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager }
    private val exec = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "ha-discovery").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }
    private var browse: NsdManager.DiscoveryListener? = null

    /** The end of [browse]'s minute. Called off with it: it would keep the thread, and end the next browse too soon. */
    private var ends: ScheduledFuture<*>? = null
    @Volatile private var esphomeTried = false

    /** Browses for [BROWSE_MS]. KioskService calls it once the first dashboard frame is up ([dev.glassworks.AfterFirstFrame]). */
    fun start() {
        if (!exec.isShutdown) runCatching { exec.execute { startBrowse() } }
    }

    /**
     * Browses again, unless a browse is running: the dashboard failed to load through the address found before, and
     * DHCP may have moved Home Assistant (#449). An mDNS answer with a new address replaces the old one.
     */
    fun findAgain() {
        if (!exec.isShutdown) runCatching { exec.execute { startBrowse() } }
    }

    private val storing = Any()
    private var storesNothing = false
    /** The last [store] reached the disk. */
    @Volatile private var saved = true

    /** [stop], and nothing is stored from here on, whatever it was asking just now: what was found is about to be forgotten. */
    fun stopForGood() {
        synchronized(storing) { storesNothing = true }
        stop()
    }

    fun stop() {
        if (exec.isShutdown) return
        exec.execute { stopBrowse() }
        exec.shutdown()
    }

    /**
     * Runs [work] on this object's thread, after [delayMs]. Nothing once it's stopped: Android's discovery still calls back
     * for a while then, on a thread of its own, where the executor's refusal would end the app.
     */
    private fun later(delayMs: Long = 0, work: () -> Unit) {
        try { exec.schedule(work, delayMs, TimeUnit.MILLISECONDS) } catch (_: RejectedExecutionException) { }
    }

    /** From the ESPHome API server (any thread). */
    fun onApiHello(clientInfo: String, remote: InetAddress?) {
        if (!ApiServer.isHomeAssistant(clientInfo) || remote == null || esphomeTried) return
        esphomeTried = true
        exec.execute {
            if (prefs.haUrlSource == SOURCE_MANUAL || prefs.haUrlSource == SOURCE_MDNS) return@execute
            val url = HaUrls.fromAddress(remote) ?: return@execute
            // Signed in, the panel follows only the Home Assistant that has its key, and only once its own address is silent.
            val known = prefs.haUrl
            if (known.isNotEmpty() && known != url && prefs.signedInAt != null && (!prefs.apiEncryption || answers(known))) return@execute
            if (ask(url, SOURCE_ESPHOME) != null) return@execute
            // With a key, only the Home Assistant that has it gets this far: it's the same one, wherever it is. Decided after
            // asking, which takes a moment: the key or the address may have changed meanwhile.
            val also: (SharedPreferences.Editor) -> Unit = if (!prefs.apiEncryption) moves.followed(url) else if (prefs.wouldUse(url)) prefs::settle else { _ -> }
            found(url, SOURCE_ESPHOME, prefs.haUrlId.takeIf { known == url }, also = also)
        }
    }

    /** Manual entry from the sign-in screen (main thread); probed off-thread, [done] on that thread. */
    fun setManual(raw: String, done: (ok: Boolean, url: String?) -> Unit) {
        val url = if (TypedAddress.serverPart(raw) == null) HaUrls.normalize(raw) else null
        if (url == null) { done(false, null); return }
        exec.execute {
            val ok = ask(url, SOURCE_MANUAL) == null
            if (ok) store(url, SOURCE_MANUAL, also = moves.found(url))
            done(ok, url)
        }
    }

    /** How an address somebody typed did. */
    enum class Typed { NOT_ONE, NOT_THERE, NOT_SAVED, FOUND }

    /**
     * As [setManual], for whoever types it on the panel: every form of it is tried ([TypedAddress.candidates]). [done] gets
     * why with [Typed.NOT_THERE], on this object's thread.
     */
    fun type(raw: String, done: (Typed, url: String?, why: NoHome?) -> Unit) {
        val urls = TypedAddress.serverCandidates(raw)
        if (urls.isEmpty()) return done(Typed.NOT_ONE, null, null)
        check(urls) { url, why ->
            when {
                url == null -> done(Typed.NOT_THERE, null, why)
                !prefs.setHaUrl(url, SOURCE_MANUAL, also = moves.found(url)) -> done(Typed.NOT_SAVED, null, null)
                else -> done(Typed.FOUND, url, null)
            }
        }
    }

    /** The first of [urls] where Home Assistant answers, or null and what says most about why, on this object's thread. Nothing is stored. */
    fun check(urls: List<String>, done: (url: String?, why: NoHome?) -> Unit) {
        if (!exec.isShutdown) runCatching {
            exec.execute {
                var why: NoHome? = null
                for (url in urls) {
                    val no = ask(url, SOURCE_MANUAL) ?: return@execute done(url, null)
                    why = maxOf(no, why ?: no)
                }
                done(null, why)
            }
        }
    }

    private fun probe(url: String): Boolean = ask(url, SOURCE_MDNS) == null

    /** Null when Home Assistant answers at [url], else why it doesn't. */
    private fun ask(url: String, source: String): NoHome? {
        val start = System.nanoTime()
        var status = -1
        val why = NoHome.at(url, http) { status = it }
        val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        val protocol = if (url.startsWith("https://", ignoreCase = true)) "HTTPS" else "HTTP"
        Log.i(TAG, "probe $source $protocol -> $status ${why ?: "OK"} in $ms ms")
        return why
    }

    /** As [probe], asked again after a moment: one miss doesn't move the panel. */
    private fun answers(url: String): Boolean {
        if (ask(url, "known") == null) return true
        runCatching { Thread.sleep(againMs) }
        return ask(url, "known") == null
    }

    /** False when nothing changed but, at most, the id. */
    private fun store(url: String, source: String, id: String? = null, chosen: Boolean = false, also: (SharedPreferences.Editor) -> Unit = moves.followed(url, id)): Boolean = synchronized(storing) {
        if (storesNothing) return false
        val changed = prefs.haUrl != url || prefs.haUrlSource != source
        // Two that give this address: on a panel one of them has, whoever spoke last isn't taken for that one.
        val who = if (prefs.haUrl == url && prefs.hasPlace && moves.contested(url)) prefs.leftHome?.takeIf { it.here }?.id ?: prefs.haUrlId else id
        if (changed || prefs.haUrlId != who) saved = prefs.setHaUrl(url, source, who, chosen || url == prefs.haUrl && prefs.haUrlChosen, if (prefs.haUrl == url) moves.sameAddress(who) else also)
        if (other?.service?.id == id || other?.url == url) other = null
        if (changed) Log.i(TAG, "Home Assistant found via $source")
        return changed
    }

    private fun found(url: String, source: String, id: String? = null, chosen: Boolean = false, also: (SharedPreferences.Editor) -> Unit = moves.followed(url, id)) {
        if (store(url, source, id, chosen, also)) onChanged(url, source)
    }

    /**
     * Every Home Assistant that answered while the panel wasn't signed in to one, the first first: whoever sets it up picks
     * theirs ([use]). Under each its service, which has its id. Written on [exec]'s thread.
     */
    private val answered = ArrayList<Pair<HaService, Found>>()
    @Volatile var homes: List<Found> = emptyList()
        private set

    /** [homes] changed. On this object's thread. */
    @Volatile var onHomes: (() -> Unit)? = null

    private fun hear(s: HaService, url: String) {
        val at = answered.indexOfFirst { (o, h) -> (s.id != null && s.id == o.id) || h.url == url }
        val now = s to Found(s.name, url)
        if (at < 0) answered += now else if (answered[at].second == now.second) return else answered[at] = now
        homes = answered.map { it.second }
        onHomes?.invoke()
    }

    /**
     * Forgets what was heard and looks anew: the panel has just come to a network, or somebody asked for it. A home that was
     * picked without a sign-in may be on another network: from here on it gives way as one that was only found.
     */
    fun lookAgain() = later {
        if (prefs.haUrlChosen && prefs.signedInAt == null && prefs.haUrlSource == SOURCE_MDNS) prefs.setHaUrl(prefs.haUrl, SOURCE_MDNS, prefs.haUrlId)
        answered.clear()
        homes = emptyList()
        stopBrowse()
        startBrowse()
    }

    /**
     * Whoever sets the panel up picked [home], one of [homes]. It stays the panel's while it answers, whatever else is found.
     * [done] gets whether it's saved, on this object's thread.
     */
    fun use(home: Found, done: (Boolean) -> Unit) = if (exec.isShutdown) done(false) else later {
        val s = answered.firstOrNull { it.second.url == home.url }?.first
        val changed = prefs.haUrl != home.url
        val saved = prefs.setHaUrl(home.url, SOURCE_MDNS, s?.id ?: prefs.haUrlId.takeIf { !changed }, chosen = true, also = moves.found(home.url))
        if (saved && changed) onChanged(home.url, SOURCE_MDNS)
        done(saved)
    }

    /** Another Home Assistant than the panel's, found since the app started; null without one. */
    @Volatile var other: Other? = null
        private set

    /**
     * The person chose [other]: the panel uses it from now on, and asks to sign in there. [allowed] may refuse its address,
     * in words; [also] is saved in the same step as the address. [done] gets null once it is saved, else why not. Both on this class's thread; the dashboard follows a
     * moment later.
     */
    fun useOther(chosen: Other, allowed: (url: String) -> String?, also: (url: String) -> (SharedPreferences.Editor) -> Unit, gone: () -> String, notSaved: () -> String = gone, done: (String?) -> Unit) {
        val ran = runCatching {
            exec.execute {
                val url = if (other === chosen && prefs.haUrlSource != SOURCE_MANUAL) (listOf(chosen.url) + chosen.service.urls).distinct().firstOrNull { prefs.mayOffer(it) && probe(it) } else null
                if (url == null) {
                    if (other === chosen) other = null
                    return@execute done(gone())
                }
                allowed(url)?.let { return@execute done(it) }
                val leaves = moves.chosen(url, chosen.service.id)
                val unpick = prefs.withoutPicked()
                val changed = store(url, SOURCE_MDNS, chosen.service.id, chosen = true) { also(url)(it); leaves(it); unpick(it) }
                done(if (saved) null else notSaved())
                if (changed) exec.schedule({ onChanged(url, SOURCE_MDNS) }, ANSWER_MS, TimeUnit.MILLISECONDS)
            }
        }
        if (ran.isFailure) done(gone())
    }

    private fun startBrowse() {
        if (browse != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) { Log.i(TAG, "browsing for Home Assistant") }
            override fun onDiscoveryStopped(serviceType: String) { Log.d(TAG, "browse stopped") }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "browse failed ($errorCode)")
                later { over() }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                Log.i(TAG, "found a service")
                later { resolve(info, 0) }
            }
        }
        val nsd = nsd
        if (nsd == null) {
            Log.w(TAG, "no mDNS on this device: Home Assistant is found over ESPHome alone")
            return
        }
        try {
            nsd.discoverServices(HaUrls.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
            browse = l
            ends = exec.schedule({ stopBrowse() }, BROWSE_MS, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "discoverServices threw ${e.javaClass.simpleName}")
        }
    }

    private fun over() {
        browse = null
        ends?.cancel(false)
        ends = null
    }

    private fun stopBrowse() {
        val l = browse ?: return
        over()
        try { nsd?.stopServiceDiscovery(l) } catch (_: Exception) {}
    }

    private fun resolve(info: NsdServiceInfo, attempt: Int) {
        val nsd = nsd ?: return
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {
                    // Only one resolve may run at a time on Android 10 (FAILURE_ALREADY_ACTIVE = 3).
                    if (attempt < 5) later(1_000) { resolve(info, attempt + 1) }
                    else Log.w(TAG, "resolve failed ($errorCode)")
                }

                override fun onServiceResolved(si: NsdServiceInfo) {
                    later { onResolved(si) }
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "resolveService threw ${e.javaClass.simpleName}")
        }
    }

    private fun onResolved(si: NsdServiceInfo) {
        val s = HaUrls.service(si.attributes ?: emptyMap(), si.host, si.port)
        if (heard != null) { if (!exec.isShutdown) heard.invoke(s); return }
        Log.i(TAG, "resolved one: ${s.urls.size} candidate(s)")
        if (found != null) {
            if (exec.isShutdown) return // nobody is choosing any more
            // Home Assistant may announce its address on the internet. Over plain http that takes someone typing it.
            s.urls.filter { !it.startsWith("http://") || TypedAddress.atHome(URI(it).host.orEmpty()) }.firstOrNull(::probe)?.let { found.invoke(Found(s.name.ifEmpty { si.serviceName.orEmpty().trim() }, it)) }
            return
        }
        onService(s)
    }

    /** One Home Assistant on the network. Asks addresses: on [exec]'s thread, but for tests. */
    fun onService(s: HaService) {
        moves.hear(s)
        if (prefs.haUrlSource == SOURCE_MANUAL) return
        val known = prefs.haUrl
        when (val step = HaChoice.of(s, known, prefs.haUrlId, prefs.signedInAt, fromMdns = prefs.haUrlSource == SOURCE_MDNS)) {
            is HaChoice.Step.Take -> step.urls.firstOrNull(::probe)?.let {
                // Not signed in yet, and there's another one that answers: the first stays until somebody picks. The last one
                // to answer used to win. One that was picked stays even while it's silent: only it can move, and only then.
                val chosen = prefs.haUrlChosen
                val same = s.isAt(known) || (s.id != null && s.id == prefs.haUrlId)
                val stays = prefs.signedInAt == null && known.isNotEmpty() && prefs.haUrlSource == SOURCE_MDNS &&
                    if (same) chosen && it != known && answers(known) else chosen || answers(known)
                if (!stays) found(it, SOURCE_MDNS, s.id, chosen && same)
                if (prefs.signedInAt == null) hear(s, if (stays && same) known else it)
            }
            is HaChoice.Step.Own ->
                if (!answers(known)) step.urls.filter { it != known }.firstOrNull(::probe)?.let {
                    Log.i(TAG, "the panel's Home Assistant moved")
                    found(it, SOURCE_MDNS, s.id)
                }
            HaChoice.Step.Here -> if (answers(known)) store(known, prefs.haUrlSource, s.id) else offer(s)
            HaChoice.Step.Other -> offer(s)
            HaChoice.Step.Nothing -> {}
        }
    }

    private fun offer(s: HaService) {
        if (other?.service == s) return
        val url = s.urls.firstOrNull { it != prefs.haUrl && probe(it) } ?: return
        // The first one found stays the one offered, unless it is that one with another address.
        if (other == null || other?.service?.id == s.id) other = Other(s, url)
        Log.i(TAG, "another Home Assistant found: not used unless somebody chooses it")
    }
}
