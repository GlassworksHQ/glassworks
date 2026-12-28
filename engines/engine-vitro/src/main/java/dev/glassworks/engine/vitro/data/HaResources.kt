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
 * entries whose normalized URL is not already loaded as an extra module. Because HA stores extra
 * module URLs in a Python `frozenset`, the same set arriving in a different order keeps the
 * previous order so restarts never cause spurious rebuilds.
 *
 * Startup never waits for the start page: `lovelace/resources` delivers immediately with whatever
 * extra modules are known (empty on cold start, warm-cached on warm start). While HA is starting
 * (`STARTING` / `NOT_RUNNING`), known extra modules are never dropped; a verified `/` read is
 * re-run once HA reaches `RUNNING` or a `component_loaded` burst settles, and failed `/` reads are
 * retried on those same transitions (plus bounded retries while `RUNNING`).
 */
internal class HaResources(
    private val haBase: String,
    private val origin: String?,
    private val transport: HaWsTransport,
    private val listener: HaDashboardClient.Listener,
    private val closed: AtomicBoolean,
    private val fileProbe: (url: String) -> BubbleModules.FileProbe?,
    private val onRetryIndex: () -> Unit = {},
) {
    private enum class HaState { UNKNOWN, STARTING, RUNNING }

    /** Leaf lock guarding resource merge and ordered delivery state; never held across transport, listener, or probe calls. */
    private val lock = Any()

    private val lovelaceRevision = AtomicInteger()
    private val deliveryRevision = AtomicInteger()

    private var lovelaceResources: List<LovelaceResource>? = null
    private var extraModules: List<String> = emptyList()
    private var liveExtraConfirmed = false
    private var haState = HaState.UNKNOWN
    /** Raised on every connection reset and on transition to RUNNING so earlier in-flight `/` reads cannot drop or confirm. */
    private var startPageEpoch = 0L
    private var startPageReadOnConn = false
    private var startPageReadWhileStarting = false
    private var startPageFailed = false
    private var indexRetryAttempt = 0
    /** Verified `/` list from an UNKNOWN-state read at [unknownIndexEpoch], applied once RUNNING arrives. */
    private var unknownIndex: List<String>? = null
    private var unknownIndexEpoch = -1L
    private var lastDelivered: List<LovelaceResource>? = null
    private var lastDeliveredExtra: List<String>? = null

    /** Zero-thread trampoline ensuring [listener.onResources] never runs concurrently or out of order. */
    private var delivering = false
    private var pendingDelivery: Pair<Int, LovelaceResourceList>? = null

    private val bubbleProbeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vitro-bubble-probe").apply { isDaemon = true }
    }

    /** Epoch stamp captured when a `/` read begins, matched when its answer lands in [onStartPage]. */
    fun currentStartPageEpoch(): Long = synchronized(lock) { startPageEpoch }

    /** Called on each authenticated connection before startup fetches begin; keeps known [extraModules]. */
    fun onConnectionReset() {
        synchronized(lock) {
            startPageEpoch++
            haState = HaState.UNKNOWN
            liveExtraConfirmed = false
            startPageReadOnConn = false
            startPageReadWhileStarting = false
            startPageFailed = false
            indexRetryAttempt = 0
            unknownIndex = null
            unknownIndexEpoch = -1L
        }
    }

    /**
     * Warm-start seed from [WarmDashboardCache] before HA's live running start page `/` confirms.
     * If `lovelace/resources` already answered before disk I/O finished, merges and delivers now.
     */
    fun seedExtraModules(urls: List<String>) {
        if (closed.get()) return
        val clean = urls.filter { HaStartPage.isAllowedModuleUrl(it, origin) }
        if (clean.isEmpty()) return
        val pending = synchronized(lock) {
            if (liveExtraConfirmed) return
            val next = unionPreservingOrder(extraModules, clean, origin)
            extraModules = next
            val lovelace = lovelaceResources ?: return
            if (!transport.isAuthenticated) return
            planDeliveryLocked(next, lovelace) ?: return
        }
        deliverResources(pending.first, pending.second, pending.third)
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
     * Core config answer from `get_config` / `core_config_updated`. Only an explicit `"RUNNING"`
     * state counts as running; `null` (refused/failed `get_config`) and other states (`""`,
     * `"STOPPING"`, `"FINAL_WRITE"`) change nothing. Returns true when `/` should be re-read.
     */
    fun onCoreConfig(config: JSONObject?): Boolean {
        if (closed.get()) return false
        val state = config?.optString("state", "").orEmpty()
        var shouldRevalidate = false
        val pending = synchronized(lock) {
            when (state) {
                "NOT_RUNNING", "STARTING" -> {
                    haState = HaState.STARTING
                    unknownIndex = null
                    unknownIndexEpoch = -1L
                    if (startPageReadOnConn) startPageReadWhileStarting = true
                    null
                }
                "RUNNING" -> {
                    val prev = haState
                    haState = HaState.RUNNING
                    if (prev == HaState.STARTING || startPageReadWhileStarting || startPageFailed) {
                        // Invalidate any `/` read started before HA reached RUNNING so its late answer cannot drop or confirm.
                        startPageEpoch++
                        startPageReadWhileStarting = false
                        startPageFailed = false
                        unknownIndex = null
                        unknownIndexEpoch = -1L
                        shouldRevalidate = true
                        null
                    } else if (unknownIndex != null && unknownIndexEpoch == startPageEpoch) {
                        val deferred = unknownIndex!!
                        unknownIndex = null
                        unknownIndexEpoch = -1L
                        liveExtraConfirmed = true
                        val next = stabilizeOrder(deferred, extraModules, origin)
                        extraModules = next
                        val lovelace = lovelaceResources
                        if (lovelace != null && transport.isAuthenticated) planDeliveryLocked(next, lovelace) else null
                    } else {
                        if (startPageReadOnConn) liveExtraConfirmed = true
                        null
                    }
                }
                else -> null
            }
        }
        if (pending != null) deliverResources(pending.first, pending.second, pending.third)
        return shouldRevalidate
    }

    /**
     * Start page `/` result from [HaFrontend]: non-null when verified as HA's start page (matching
     * `appHash` on HA's own origin), null on network/HTTP error, non-HA 200 page, or cross-origin redirect.
     * [readEpoch] is the [currentStartPageEpoch] captured when the read began; an answer from an older
     * epoch may only add modules and never drop known modules or confirm.
     */
    fun onStartPage(urls: List<String>?, readEpoch: Long) {
        if (closed.get()) return
        if (urls == null) {
            val retryDelayMs = synchronized(lock) {
                if (readEpoch != startPageEpoch) return
                startPageFailed = true
                if (haState == HaState.RUNNING && indexRetryAttempt < INDEX_RETRY_MS.size) {
                    INDEX_RETRY_MS[indexRetryAttempt++]
                } else null
            }
            if (retryDelayMs != null) {
                val gen = transport.generation
                val expectedEpoch = readEpoch
                transport.schedule(retryDelayMs) {
                    if (!closed.get() && gen == transport.generation && transport.isAuthenticated) {
                        val stillFailed = synchronized(lock) { startPageFailed && startPageEpoch == expectedEpoch }
                        if (stillFailed) onRetryIndex()
                    }
                }
            }
            return
        }
        val pending = synchronized(lock) {
            if (readEpoch != startPageEpoch) {
                // Started before connection reset or before HA reached RUNNING: add-only, never drop or confirm.
                val next = unionPreservingOrder(extraModules, urls, origin)
                extraModules = next
                val lovelace = lovelaceResources ?: return
                if (!transport.isAuthenticated) return
                planDeliveryLocked(next, lovelace) ?: return
            } else {
                startPageReadOnConn = true
                startPageFailed = false
                indexRetryAttempt = 0
                val next = when (haState) {
                    HaState.RUNNING -> {
                        liveExtraConfirmed = true
                        unknownIndex = null
                        unknownIndexEpoch = -1L
                        stabilizeOrder(urls, extraModules, origin)
                    }
                    HaState.STARTING -> {
                        startPageReadWhileStarting = true
                        unknownIndex = null
                        unknownIndexEpoch = -1L
                        unionPreservingOrder(extraModules, urls, origin)
                    }
                    HaState.UNKNOWN -> {
                        // Always remember the verified list so a warm seed added before RUNNING is dropped once RUNNING confirms.
                        unknownIndex = urls
                        unknownIndexEpoch = readEpoch
                        unionPreservingOrder(extraModules, urls, origin)
                    }
                }
                extraModules = next
                val lovelace = lovelaceResources ?: return
                if (!transport.isAuthenticated) return
                planDeliveryLocked(next, lovelace) ?: return
            }
        }
        deliverResources(pending.first, pending.second, pending.third)
    }

    /** Caller holds [lock]. Returns delivery triple only when merged resources or extra modules changed. */
    private fun planDeliveryLocked(
        extra: List<String>,
        lovelace: List<LovelaceResource>,
    ): Triple<List<LovelaceResource>, List<String>, Int>? {
        val merged = merge(extra, lovelace, origin)
        if (merged == lastDelivered && extra == lastDeliveredExtra) return null
        lastDelivered = merged
        lastDeliveredExtra = extra
        return Triple(merged, extra, deliveryRevision.incrementAndGet())
    }

    /**
     * Hands [resources] to the listener, with whether Bubble Card modules may restyle Bubble cards here
     * ([BubbleModules]), which only matters, and is only asked, when a resource loads Bubble Card. The three sources are
     * asked in turn, and the first that may hold modules answers.
     */
    internal fun deliverResources(resources: List<LovelaceResource>, extra: List<String>, revision: Int) {
        if (!BubbleModules.loaded(resources)) {
            emitOrdered(revision, LovelaceResourceList(resources, bubbleModules = false, extraModules = extra))
            return
        }
        val answered = AtomicBoolean(false)
        // A later reload, extra-module update, or reconnect supersedes an outstanding Bubble Card probe.
        val gen = transport.generation
        fun answer(modules: Boolean) {
            if (!closed.get() && gen == transport.generation && revision == deliveryRevision.get() && answered.compareAndSet(false, true)) {
                emitOrdered(revision, LovelaceResourceList(resources, modules, extra))
            }
        }
        fun legacyFile() {
            val url = (origin ?: haBase.trimEnd('/')) + BubbleModules.LEGACY_FILE
            try {
                bubbleProbeExecutor.execute { answer(BubbleModules.fileAnswer(fileProbe(url))) }
            } catch (_: RejectedExecutionException) {
                // Closing: never deliver a stale conservative answer after shutdown.
            }
        }
        fun sensor() {
            val gotFirst = AtomicBoolean(false)
            val subId = transport.subscribeWithId(
                JSONObject().put("type", "subscribe_entities").put("entity_ids", JSONArray().put(BubbleModules.SENSOR)),
                onError = { err -> if (err == null || !isTransportError(err)) answer(true) },
                expectedGen = gen,
            ) { id, ev ->
                if (!gotFirst.compareAndSet(false, true)) return@subscribeWithId
                transport.unsubscribe(id)
                if (BubbleModules.sensorAnswer(ev)) answer(true) else legacyFile()
            }
            // Socket dropped before subscribing: reconnect will fetch and probe cleanly.
            if (subId < 0) return
        }
        val sent = transport.request(JSONObject().put("type", BubbleModules.TOOLS_COMMAND), expectedGen = gen) { res ->
            if (isTransportError(res)) return@request
            if (BubbleModules.toolsAnswer(res)) answer(true) else sensor()
        }
        // Socket dropped before the probe could start: reconnect will fetch and probe cleanly.
        if (sent < 0) return
    }

    /** Delivers [list] for [revision] in strict revision order without holding [lock] during [listener.onResources]. */
    private fun emitOrdered(revision: Int, list: LovelaceResourceList) {
        synchronized(lock) {
            if (closed.get() || revision != deliveryRevision.get()) return
            pendingDelivery = revision to list
            if (delivering) return
            delivering = true
        }
        var drained = false
        try {
            while (true) {
                val next = synchronized(lock) {
                    val item = pendingDelivery
                    pendingDelivery = null
                    if (item == null || closed.get()) {
                        delivering = false
                        drained = true
                        null
                    } else {
                        item
                    }
                } ?: return
                if (next.first == deliveryRevision.get() && !closed.get()) {
                    listener.onResources(next.second)
                }
            }
        } finally {
            if (!drained) {
                synchronized(lock) { delivering = false }
            }
        }
    }

    fun close() {
        synchronized(lock) { pendingDelivery = null }
        bubbleProbeExecutor.shutdownNow()
    }

    internal companion object {
        private val INDEX_RETRY_MS = longArrayOf(2_000L, 5_000L)

        /**
         * Keeps every surviving URL from [previous] in its established order, then appends any new URLs
         * from [incoming] (deduplicated by [HaStartPage.normalizeUrl]). Prevents HA's unordered `frozenset`
         * from causing rebuilds when the same modules arrive in a different order.
         */
        fun stabilizeOrder(
            incoming: List<String>,
            previous: List<String>,
            origin: String?,
        ): List<String> {
            if (incoming.isEmpty()) return emptyList()
            val incomingByKey = LinkedHashMap<String, String>(incoming.size * 2)
            for (u in incoming) {
                val key = HaStartPage.normalizeUrl(u, origin)
                if (key !in incomingByKey) incomingByKey[key] = u
            }
            if (previous.isEmpty()) return ArrayList(incomingByKey.values)
            val out = ArrayList<String>(incomingByKey.size)
            val added = HashSet<String>(incomingByKey.size * 2)
            for (u in previous) {
                val key = HaStartPage.normalizeUrl(u, origin)
                val matched = incomingByKey[key] ?: continue
                if (added.add(key)) out += matched
            }
            for ((key, raw) in incomingByKey) {
                if (added.add(key)) out += raw
            }
            return out
        }

        /** Keeps all [existing] URLs in order and appends any normalized URLs from [extra] not already present. */
        fun unionPreservingOrder(
            existing: List<String>,
            extra: List<String>,
            origin: String?,
        ): List<String> {
            val out = ArrayList<String>(existing.size + extra.size)
            val seen = HashSet<String>((existing.size + extra.size) * 2)
            for (u in existing) {
                if (seen.add(HaStartPage.normalizeUrl(u, origin))) out += u
            }
            for (u in extra) {
                if (seen.add(HaStartPage.normalizeUrl(u, origin))) out += u
            }
            return out
        }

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
