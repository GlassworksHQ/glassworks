/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.model.ClimatePanel
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.model.HomeSummaries
import dev.glassworks.engine.vitro.model.jsTruthy
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicLong

/**
 * Snapshot of the clock hour, core config, panel map, and backend sensor device-class words at the moment a
 * generated panel was made (never when it was shelved). Compared in O(1) both when shelving and when returning.
 */
internal data class StrategyStamp(
    val state: String,
    val recoveryMode: Boolean,
    val timeZone: String,
    val components: Triple<Boolean, Boolean, Boolean>,
    val panels: Map<String, String>?,
    val sensorWords: Pair<String?, String?>,
    val epochHour: Pair<Long, Long>,
) {
    companion object {
        fun capture(haConfig: JSONObject, panels: Map<String, String>?, nowMs: Long = VitroClock.now()): StrategyStamp {
            val tz = haConfig.optString("time_zone")
            val localZone = HaLocale.timeZone().toZoneId()
            val serverZone = tz.ifEmpty { null }?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: localZone
            fun hourOf(zone: ZoneId): Long = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
                .let { it.toLocalDate().toEpochDay() * 24L + it.hour }
            return StrategyStamp(
                state = haConfig.optString("state"),
                recoveryMode = haConfig.optBoolean("recovery_mode"),
                timeZone = tz,
                components = Triple(
                    HomeOverviewRead.loaded(haConfig, "energy"),
                    HomeOverviewRead.loaded(haConfig, "usage_prediction"),
                    HomeOverviewRead.loaded(haConfig, "logbook"),
                ),
                panels = panels?.toMap(),
                sensorWords = HaDisplay.deviceClassName("sensor", "temperature") to HaDisplay.deviceClassName("sensor", "humidity"),
                epochHour = hourOf(localZone) to hourOf(serverZone),
            )
        }
    }
}

/**
 * Immutable snapshot of the inputs a shelvable generated panel (`home`, `light`, `climate`, `security`, `maintenance`)
 * was generated from, captured at the start of generation so any event arriving before or during shelving invalidates
 * in O(1) without a race window.
 */
class StrategyToken internal constructor(
    internal val panel: String,
    internal val connection: Int,
    internal val registryRevision: Long,
    /** Generation-time clock/config/panels/words stamp, compared on both shelve and return. */
    internal val stamp: StrategyStamp,
    /** Canonical JSON for every `frontend/subscribe_system_data` key read by this generation. */
    internal val systemData: Map<String, String?>,
    /** Digest of `energy/get_prefs` for Home and 2027.1 Maintenance; null for panels that ignore energy prefs. */
    internal val energyPrefsDigest: String? = null,
    /** Pre-2027.1 Home alert strategy and resolved severities, for O(#alerts) verification on return. */
    internal val alertStrategy: JSONObject? = null,
    internal val alertSeverities: List<String?> = emptyList(),
    /** Panel settings active at generation time, re-seeded synchronously on return for [HaDashboardClient.allowsRoomLights]. */
    internal val settings: HomePanelSettings? = null,
    /**
     * Structural signature per entity id (`device_class`, `supported_features`, `supported_color_modes`) for panels
     * that follow every entity (Home), so YAML/template entity additions or attribute changes without a registry
     * event evict in O(1) via [EntityStore.subscribeAny].
     */
    internal val entitySignatures: Map<String, Int>? = null,
) {
    internal companion object {
        /** Canonical JSON string (sorted keys recursively); null for null or [JSONObject.NULL]. */
        fun canonicalValue(value: Any?): String? = when (value) {
            null, JSONObject.NULL -> null
            is JSONObject -> buildString {
                append('{')
                val keys = value.keys().asSequence().toList().sorted()
                keys.forEachIndexed { i, k ->
                    if (i > 0) append(',')
                    append(JSONObject.quote(k)).append(':').append(canonicalValue(value.opt(k)) ?: "null")
                }
                append('}')
            }
            is JSONArray -> buildString {
                append('[')
                for (i in 0 until value.length()) {
                    if (i > 0) append(',')
                    append(canonicalValue(value.opt(i)) ?: "null")
                }
                append(']')
            }
            is String -> JSONObject.quote(value)
            else -> value.toString()
        }

        /**
         * Compact digest of the parts of `energy/get_prefs` that Home and Maintenance depend on:
         * electricity grid meters (legacy `energy_sources` and 2027.1 `sources`) and home battery SoC entities.
         */
        fun energyDigest(raw: JSONObject?): String {
            if (raw == null) return "none"
            val legacyGrid = ArrayList<String>()
            raw.optJSONArray("energy_sources")?.let { a ->
                for (i in 0 until a.length()) {
                    val s = a.optJSONObject(i) ?: continue
                    val from = s.opt("stat_energy_from")
                    if (s.opt("type") == "grid" && jsTruthy(from)) legacyGrid += from?.toString().orEmpty()
                }
            }
            val resourceGrid = ArrayList<String>()
            raw.optJSONArray("sources")?.let { a ->
                for (i in 0 until a.length()) {
                    val s = a.optJSONObject(i) ?: continue
                    val from = s.opt("stat_energy_from")
                    if (s.opt("type") == "meter" && s.opt("resource") == "electricity" && jsTruthy(from)) resourceGrid += from?.toString().orEmpty()
                }
            }
            val batteries = HomeSummaries.homeBatteries(raw).sorted()
            legacyGrid.sort()
            resourceGrid.sort()
            return "${legacyGrid.joinToString(",")}|${resourceGrid.joinToString(",")}|${batteries.joinToString(",")}"
        }

        fun entitySignature(state: EntityState): Int = entitySignature(
            state.attributes["device_class"],
            ClimatePanel.feature(state.entityId, state.attributes),
        )

        fun entitySignaturesOf(states: JSONArray?): Map<String, Int>? {
            if (states == null) return null
            val out = HashMap<String, Int>(states.length())
            for (i in 0 until states.length()) {
                val s = states.optJSONObject(i) ?: continue
                val id = s.optString("entity_id").ifEmpty { continue }
                val a = s.optJSONObject("attributes")
                out[id] = entitySignature(a?.opt("device_class"), ClimatePanel.feature(id, a))
            }
            return out
        }

        private fun entitySignature(deviceClass: Any?, feature: String?): Int {
            val dcHash = when (deviceClass) {
                null, JSONObject.NULL -> 0
                is String -> deviceClass.hashCode()
                else -> deviceClass.toString().hashCode()
            }
            return 31 * dcHash + (feature?.hashCode() ?: 0)
        }

        fun forHome(
            connection: Int,
            registryRevision: Long,
            stamp: StrategyStamp,
            results: Map<String, JSONObject?>,
            selected: HomePanelSettings,
            energyPrefs: JSONObject?,
            alerts: HomeOverviewRead.Alerts?,
            states: JSONArray? = null,
        ): StrategyToken {
            val sys = LinkedHashMap<String, String?>(selected.rawValues)
            sys["home"] = canonicalValue(results["home"]?.optJSONObject("result")?.opt("value"))
            sys["security"] = canonicalValue(results["security"]?.optJSONObject("result")?.opt("value"))
            return StrategyToken(
                panel = HomeDashboardStrategy.PANEL,
                connection = connection,
                registryRevision = registryRevision,
                stamp = stamp,
                systemData = sys,
                energyPrefsDigest = energyDigest(energyPrefs),
                alertStrategy = alerts?.strategy,
                alertSeverities = alerts?.severities.orEmpty(),
                settings = selected,
                entitySignatures = entitySignaturesOf(states),
            )
        }

        fun forSummaryPanel(
            panel: String,
            connection: Int,
            registryRevision: Long,
            stamp: StrategyStamp,
            answers: Map<String, JSONObject?>,
            selected: HomePanelSettings,
        ): StrategyToken {
            val sys = LinkedHashMap<String, String?>(selected.rawValues)
            if (panel == dev.glassworks.engine.vitro.model.SecurityPanel.PANEL) {
                sys["security"] = canonicalValue(answers["security"]?.optJSONObject("result")?.opt("value"))
            }
            val energyDigest = if (panel == dev.glassworks.engine.vitro.model.MaintenancePanel.PANEL && selected.hidden != null) {
                energyDigest(answers["energy"]?.takeIf { it.optBoolean("success", false) }?.optJSONObject("result"))
            } else {
                null
            }
            return StrategyToken(
                panel = panel,
                connection = connection,
                registryRevision = registryRevision,
                stamp = stamp,
                systemData = sys,
                energyPrefsDigest = energyDigest,
                settings = selected,
            )
        }
    }
}

/**
 * Passive, zero-fetch invalidation guard for a shelved generated panel.
 *
 * - Every `entity_registry_updated`, `device_registry_updated`, `area_registry_updated`, and already-followed
 *   `floor_registry_updated` event calls [onRegistryEvent] before debounce, bumping [registryRevision] and evicting
 *   any shelved strategy panel immediately.
 * - While a generated panel sits on the shelf (and only then), [watch] adds passive `label_registry_updated`,
 *   (if not already followed) `floor_registry_updated`, and multiplexed `frontend/subscribe_system_data` watchers
 *   that evict immediately with zero refetches and unsubscribe on restore, eviction, expiry, or disconnect.
 */
internal class StrategyShelfGuard(
    private val transport: HaWsTransport,
    private val shared: SharedSubscriptions,
    private val store: EntityStore,
    private val floorsFollowed: (Int) -> Boolean,
) {
    private class Watched(
        val token: StrategyToken,
        val onInvalidated: () -> Unit,
    ) {
        val stops = ArrayList<() -> Unit>()
        @Volatile var invalidated = false
    }

    private val registryRev = AtomicLong(0L)
    private val lock = Any()
    private var watched: Watched? = null
    /** Latest confirmed token by `(panel, source)` so unchanged regenerations keep a wall panel shelvable. */
    @Volatile private var latestConfirmed: Triple<String, String, StrategyToken>? = null

    val registryRevision: Long get() = registryRev.get()

    /** Records [token] for the delivered or unchanged-source [source] of [panel]. */
    fun noteConfirmed(panel: String?, source: String?, token: StrategyToken?) {
        if (panel != null && source != null && token != null) {
            latestConfirmed = Triple(panel, source, token)
        }
    }

    /** Returns the newest confirmed token for `(panel, source)` on the current connection, if any. */
    fun latestToken(panel: String?, source: String?): StrategyToken? {
        if (panel == null || source == null) return null
        val c = latestConfirmed ?: return null
        return c.third.takeIf { c.first == panel && c.second == source && it.connection == transport.generation }
    }

    /** Called on the socket thread immediately when any registry change event arrives. */
    fun onRegistryEvent() {
        registryRev.incrementAndGet()
        val active = synchronized(lock) { watched } ?: return
        invalidate(active)
    }

    /** Starts passive invalidation watches for [token]. Returns false if [token] is already stale. */
    fun watch(token: StrategyToken, followsAll: Boolean = true, onInvalidated: () -> Unit): Boolean {
        stop()
        if (!transport.isAuthenticated || transport.generation != token.connection || registryRev.get() != token.registryRevision) {
            return false
        }
        val w = Watched(token, onInvalidated)
        synchronized(lock) { watched = w }

        fun addEventWatch(eventType: String): Boolean {
            val id = transport.subscribe(
                JSONObject().put("type", "subscribe_events").put("event_type", eventType),
                expectedGen = token.connection,
            ) {
                registryRev.incrementAndGet()
                invalidate(w)
            }
            if (id <= 0) return false
            val keep = synchronized(lock) {
                if (watched === w && !w.invalidated) {
                    w.stops += { transport.unsubscribe(id) }
                    true
                } else {
                    false
                }
            }
            if (!keep) transport.unsubscribe(id)
            return keep
        }

        if (!addEventWatch("label_registry_updated")) {
            cleanup(w)
            return false
        }
        if (!floorsFollowed(token.connection) && !addEventWatch("floor_registry_updated")) {
            cleanup(w)
            return false
        }
        for ((key, expected) in token.systemData) {
            val msg = JSONObject().put("type", "frontend/subscribe_system_data").put("key", key)
            val stop = shared.subscribeOnConnection(
                token.connection,
                msg,
                onError = { invalidate(w) },
            ) { ev ->
                if (StrategyToken.canonicalValue(ev.opt("value")) != expected) invalidate(w)
            }
            if (stop == null) {
                cleanup(w)
                return false
            }
            val keep = synchronized(lock) {
                if (watched === w && !w.invalidated) {
                    w.stops += stop
                    true
                } else {
                    false
                }
            }
            if (!keep) {
                stop()
                cleanup(w)
                return false
            }
        }
        val sigs = token.entitySignatures
        if (sigs != null) {
            val unsubStore = store.subscribeAny { changedIds ->
                for (id in changedIds) {
                    val cur = store[id]
                    val exp = sigs[id]
                    if ((cur == null) != (exp == null) || (cur != null && StrategyToken.entitySignature(cur) != exp)) {
                        invalidate(w)
                        return@subscribeAny
                    }
                }
            }
            val keep = synchronized(lock) {
                if (watched === w && !w.invalidated) {
                    w.stops += unsubStore
                    true
                } else {
                    false
                }
            }
            if (!keep) {
                unsubStore()
                cleanup(w)
                return false
            }
            // Also verify no unregistered entity was added/removed/mutated before shelving.
            // A Home room view opened directly follows only its own entities: skip the full size check then.
            val live = store.all()
            if (live.isNotEmpty()) {
                val mismatch = (followsAll && live.size != sigs.size) || live.any { (id, st) ->
                    val exp = sigs[id]
                    exp == null || StrategyToken.entitySignature(st) != exp
                }
                if (mismatch) {
                    cleanup(w)
                    return false
                }
            }
        }
        val stillValid = synchronized(lock) {
            watched === w && !w.invalidated && transport.isAuthenticated &&
                transport.generation == token.connection && registryRev.get() == token.registryRevision
        }
        if (!stillValid) {
            cleanup(w)
            return false
        }
        return true
    }

    /** O(1) freshness check on return, catching invalidations even before a posted main-thread eviction runs. */
    fun isFresh(token: StrategyToken): Boolean =
        transport.isAuthenticated && transport.generation == token.connection &&
            registryRev.get() == token.registryRevision &&
            synchronized(lock) { watched?.let { it.token === token && !it.invalidated } == true }

    /** Stops the active watch (all watches if [token] is null, or only the watch belonging to [token]). */
    fun stop(token: StrategyToken? = null) {
        val stops = synchronized(lock) {
            val cur = watched ?: return
            if (token != null && cur.token !== token) return
            watched = null
            cur.stops.toList().also { cur.stops.clear() }
        }
        stops.forEach { runCatching { it() } }
    }

    fun connectionEnded() {
        registryRev.incrementAndGet()
        latestConfirmed = null
        stop()
    }

    private fun cleanup(w: Watched) {
        val stops = synchronized(lock) {
            w.invalidated = true
            if (watched === w) watched = null
            w.stops.toList().also { w.stops.clear() }
        }
        stops.forEach { runCatching { it() } }
    }

    private fun invalidate(w: Watched) {
        val (notify, stops) = synchronized(lock) {
            if (w.invalidated) return
            w.invalidated = true
            val wasActive = watched === w
            if (wasActive) watched = null
            val list = w.stops.toList().also { w.stops.clear() }
            wasActive to list
        }
        stops.forEach { runCatching { it() } }
        if (notify) w.onInvalidated()
    }
}
