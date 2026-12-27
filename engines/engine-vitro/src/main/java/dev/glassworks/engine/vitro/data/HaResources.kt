/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.isTransportError
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lovelace custom-card resources for [HaBootstrapMetadata]: merges HA's `lovelace/resources`
 * WebSocket list with `extra_module_url` / `add_extra_js_url` modules parsed from HA's start page
 * `/` ([HaStartPage]), and probes [BubbleModules] whenever Bubble Card is among the merged list.
 *
 * Loading order matches Home Assistant: start-page extra modules first, then `lovelace/resources`
 * entries whose normalized URL is not already loaded as an extra module.
 *
 * Startup never waits for the start page: `lovelace/resources` delivers immediately with whatever
 * extra modules are known (empty on cold start, warm-cached on warm start), and a live start page
 * updates the list only when the merged result or cached extra-module set changes.
 */
internal class HaResources(
    private val haBase: String,
    private val origin: String?,
    private val transport: HaWsTransport,
    private val listener: HaDashboardClient.Listener,
    private val closed: AtomicBoolean,
    private val fileProbe: (url: String) -> BubbleModules.FileProbe?,
) {
    /** Leaf lock guarding resource merge state; never held across transport, listener, or probe calls. */
    private val lock = Any()

    private val lovelaceRevision = AtomicInteger()
    private val deliveryRevision = AtomicInteger()

    private var lovelaceResources: List<LovelaceResource>? = null
    private var extraModules: List<String> = emptyList()
    private var liveExtraKnown = false
    private var lastDelivered: List<LovelaceResource>? = null
    private var lastDeliveredExtra: List<String>? = null

    private val bubbleProbeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vitro-bubble-probe").apply { isDaemon = true }
    }

    /**
     * Warm-start seed from [WarmDashboardCache] before HA's live start page `/` answers.
     * Ignored once live `/` or live `lovelace/resources` has already answered.
     */
    fun seedExtraModules(urls: List<String>) {
        val clean = urls.filter { HaStartPage.isAllowedModuleUrl(it, origin) }
        synchronized(lock) {
            if (liveExtraKnown || lovelaceResources != null) return
            extraModules = clean
        }
    }

    /** Queries `lovelace/resources` over the live socket and delivers immediately without waiting for `/`. */
    fun fetchResources() {
        val revision = lovelaceRevision.incrementAndGet()
        transport.request(JSONObject().put("type", "lovelace/resources")) { res ->
            if (revision != lovelaceRevision.get() || isTransportError(res)) return@request
            // A refusal releases the waiting view with no Lovelace resources. A disconnect retries on reconnect.
            val items = res.optJSONArray("result")?.takeIf { res.optBoolean("success") } ?: JSONArray()
            val lovelace = (0 until items.length()).mapNotNull { i ->
                val item = items.optJSONObject(i) ?: return@mapNotNull null
                val url = item.optString("url", "").ifEmpty { return@mapNotNull null }
                LovelaceResource(url, item.optString("type", "module"))
            }
            val (merged, extra, deliverRev) = synchronized(lock) {
                lovelaceResources = lovelace
                val currentExtra = extraModules
                val m = merge(currentExtra, lovelace, origin)
                lastDelivered = m
                lastDeliveredExtra = currentExtra
                Triple(m, currentExtra, deliveryRevision.incrementAndGet())
            }
            deliverResources(merged, extra, deliverRev)
        }
    }

    /**
     * Live start page `/` read by [HaFrontend]. Updates delivered resources only when
     * `lovelace/resources` has answered, the socket is authenticated, and the merged result
     * or extra-module list changed.
     */
    fun onExtraModules(urls: List<String>) {
        if (closed.get()) return
        val pending = synchronized(lock) {
            liveExtraKnown = true
            extraModules = urls
            val lovelace = lovelaceResources ?: return
            if (!transport.isAuthenticated) return
            val merged = merge(urls, lovelace, origin)
            if (merged == lastDelivered && urls == lastDeliveredExtra) return
            lastDelivered = merged
            lastDeliveredExtra = urls
            Triple(merged, urls, deliveryRevision.incrementAndGet())
        }
        deliverResources(pending.first, pending.second, pending.third)
    }

    /**
     * Hands [resources] to the listener, with whether Bubble Card modules may restyle Bubble cards here
     * ([BubbleModules]), which only matters, and is only asked, when a resource loads Bubble Card. The three sources are
     * asked in turn, and the first that may hold modules answers.
     */
    private fun deliverResources(resources: List<LovelaceResource>, extra: List<String>, revision: Int) {
        if (!BubbleModules.loaded(resources)) {
            if (!closed.get() && revision == deliveryRevision.get()) {
                listener.onResources(LovelaceResourceList(resources, bubbleModules = false, extraModules = extra))
            }
            return
        }
        val answered = AtomicBoolean(false)
        // A later reload, extra-module update, or reconnect supersedes an outstanding Bubble Card probe.
        val gen = transport.generation
        fun answer(modules: Boolean) {
            if (!closed.get() && gen == transport.generation && revision == deliveryRevision.get() && answered.compareAndSet(false, true)) {
                listener.onResources(LovelaceResourceList(resources, modules, extra))
            }
        }
        fun legacyFile() {
            val url = (origin ?: haBase.trimEnd('/')) + BubbleModules.LEGACY_FILE
            try {
                bubbleProbeExecutor.execute { answer(BubbleModules.fileAnswer(fileProbe(url))) }
            } catch (_: RejectedExecutionException) {
                answer(true)
            }
        }
        fun sensor() {
            var subId = -1
            val gotFirst = AtomicBoolean(false)
            subId = transport.subscribeWithId(
                JSONObject().put("type", "subscribe_entities").put("entity_ids", JSONArray().put(BubbleModules.SENSOR)),
                onError = { answer(true) },
            ) { id, ev ->
                if (!gotFirst.compareAndSet(false, true)) return@subscribeWithId
                transport.unsubscribe(id)
                if (BubbleModules.sensorAnswer(ev)) answer(true) else legacyFile()
            }
            if (subId < 0) answer(true)
        }
        val sent = transport.request(JSONObject().put("type", BubbleModules.TOOLS_COMMAND)) { res ->
            if (BubbleModules.toolsAnswer(res)) answer(true) else sensor()
        }
        if (sent < 0) answer(true)
    }

    fun close() {
        bubbleProbeExecutor.shutdownNow()
    }

    internal companion object {
        /**
         * Merges [extraModules] (loaded first on HA's start page) with [lovelace] (`lovelace/resources`),
         * skipping any non-CSS Lovelace resource whose normalized URL is already present in [extraModules].
         */
        fun merge(
            extraModules: List<String>,
            lovelace: List<LovelaceResource>,
            origin: String?,
        ): List<LovelaceResource> {
            if (extraModules.isEmpty()) return lovelace
            val out = ArrayList<LovelaceResource>(extraModules.size + lovelace.size)
            val seen = HashSet<String>(extraModules.size * 2)
            for (url in extraModules) {
                if (seen.add(HaStartPage.normalizeUrl(url, origin))) {
                    out += LovelaceResource(url, "module")
                }
            }
            for (res in lovelace) {
                if (res.type != "css" && HaStartPage.normalizeUrl(res.url, origin) in seen) continue
                out += res
            }
            return out
        }
    }
}
