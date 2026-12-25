/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import dev.glassworks.esphome.ApiServer
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HttpPoster
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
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
 * learnt from the ESPHome connection.
 */
class HaDiscovery(
    context: Context,
    private val http: HttpPoster,
    /**
     * Gets every Home Assistant that answers, by its own name, on this object's thread, and nothing is stored: for a
     * screen where someone picks theirs (dev.glassworks.pocket.setup). Null, the panel's: the first one is stored.
     */
    private val found: ((Found) -> Unit)? = null,
    private val onChanged: (url: String, source: String) -> Unit,
) {
    /** One Home Assistant on this network: the name someone gave their home, "" when it has none, and where it answers. */
    data class Found(val name: String, val url: String)

    companion object {
        private const val TAG = "Glassworks.Discovery"
        const val SOURCE_MDNS = "mdns"
        const val SOURCE_ESPHOME = "esphome"
        const val SOURCE_MANUAL = "manual"
        /** How long it looks. */
        const val BROWSE_MS = 60_000L

        /**
         * One Home Assistant's addresses in the order to try: [known], which the panel uses, first while it is one of them. Its
         * name may not resolve for a moment, and another address for the same one counts as another Home Assistant for a
         * settings PIN ([dev.glassworks.settings.PinLock.trustsHome]).
         */
        internal fun inOrder(found: List<String>, known: String?): List<String> = found.sortedBy { it != known }
    }

    private val ctx = context.applicationContext
    private val prefs = KioskPrefs(ctx)
    /**
     * Android's mDNS client, made on first use on [exec]'s thread (only the browse and its resolves use it). Never on
     * the main thread: NsdManager's constructor waits for its channel to system_server's NsdService to connect, which
     * took 211-228 ms of the S1's cold start (2026-11-28) while NsdService started the mdnssd daemon.
     */
    private val nsd: NsdManager? by lazy { ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager }
    private val exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ha-discovery").apply { isDaemon = true } }
    private var browse: NsdManager.DiscoveryListener? = null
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

    fun stop() {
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

    /** What the log says of a home's name or address: nothing on someone's phone ([found]), only that there was one. */
    private fun said(what: Any?) = if (found == null) "$what" else "one"

    /** From the ESPHome API server (any thread). */
    fun onApiHello(clientInfo: String, remote: InetAddress?) {
        if (!ApiServer.isHomeAssistant(clientInfo) || remote == null || esphomeTried) return
        esphomeTried = true
        exec.execute {
            if (prefs.haUrlSource == SOURCE_MANUAL || prefs.haUrlSource == SOURCE_MDNS) return@execute
            val url = HaUrls.fromAddress(remote) ?: return@execute
            if (probe(url)) store(url, SOURCE_ESPHOME)
            else Log.i(TAG, "ESPHome client $remote is Home Assistant but $url/manifest.json didn't answer")
        }
    }

    /** Manual entry from the sign-in screen (main thread); probed off-thread, [done] on that thread. */
    fun setManual(raw: String, done: (ok: Boolean, url: String?) -> Unit) {
        val url = HaUrls.normalize(raw)
        if (url == null) { done(false, null); return }
        exec.execute {
            val ok = probe(url)
            if (ok) store(url, SOURCE_MANUAL)
            done(ok, url)
        }
    }

    /** The first of [urls] where Home Assistant answers, or null, on this object's thread. Nothing is stored. */
    fun check(urls: List<String>, done: (String?) -> Unit) {
        if (!exec.isShutdown) runCatching { exec.execute { done(urls.firstOrNull(::probe)) } }
    }

    private fun probe(url: String): Boolean {
        val (status, body) = http.get("$url/manifest.json", 32 * 1024)
        val ok = HaUrls.looksLikeHaManifest(status, body)
        Log.i(TAG, "probe ${if (found == null) "$url/manifest.json " else ""}-> $status ${if (ok) "(Home Assistant)" else ""}")
        return ok
    }

    private fun store(url: String, source: String) {
        val changed = prefs.haUrl != url || prefs.haUrlSource != source
        if (!changed) return
        Log.i(TAG, "Home Assistant at $url (via $source)")
        prefs.setHaUrl(url, source)
        onChanged(url, source)
    }

    private fun startBrowse() {
        if (browse != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) { Log.i(TAG, "browsing $serviceType") }
            override fun onDiscoveryStopped(serviceType: String) { Log.i(TAG, "browse stopped") }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "browse failed ($errorCode)")
                later { browse = null }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                Log.i(TAG, "found ${said(info.serviceName)}")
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
            exec.schedule({ stopBrowse() }, BROWSE_MS, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "discoverServices threw", e)
        }
    }

    private fun stopBrowse() {
        val l = browse ?: return
        browse = null
        try { nsd?.stopServiceDiscovery(l) } catch (_: Exception) {}
    }

    private fun resolve(info: NsdServiceInfo, attempt: Int) {
        val nsd = nsd ?: return
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {
                    // Only one resolve may run at a time on Android 10 (FAILURE_ALREADY_ACTIVE = 3).
                    if (attempt < 5) later(1_000) { resolve(info, attempt + 1) }
                    else Log.w(TAG, "resolve ${said(si.serviceName)} failed ($errorCode)")
                }

                override fun onServiceResolved(si: NsdServiceInfo) {
                    later { onResolved(si) }
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "resolveService threw", e)
        }
    }

    private fun onResolved(si: NsdServiceInfo) {
        if (found == null && prefs.haUrlSource == SOURCE_MANUAL) return
        if (found != null && exec.isShutdown) return // nobody is choosing any more
        val cands = HaUrls.candidates(si.attributes ?: emptyMap(), si.host, si.port)
        Log.i(TAG, "resolved ${said(si.serviceName)}: ${if (found == null) "candidates $cands" else "${cands.size} candidate(s)"}")
        for (c in inOrder(cands, prefs.haUrl.takeIf { found == null && prefs.haUrlSource == SOURCE_MDNS })) {
            if (!probe(c)) continue
            if (found != null) found.invoke(HaUrls.found(si.attributes ?: emptyMap(), si.serviceName, c)) else store(c, SOURCE_MDNS)
            return
        }
    }
}
