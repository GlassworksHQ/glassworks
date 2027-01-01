/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.ViewConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * Coordinates deferring non-essential startup display reads (`config/device_registry/list`, `frontend/get_icons`,
 * and later frontend string revalidation) until after the first paint, while flushing immediately whenever a visible
 * card actually depends on them. Thread-safe across the WebSocket reader thread and the UI thread.
 */
internal class StartupDeferral(private val enabled: Boolean) {
    private val lock = Any()
    private var painted = !enabled
    private var devicesNeeded = !enabled
    private var iconsNeeded = !enabled
    private var pendingDevices: Pair<Int, () -> Unit>? = null
    private var recheckGen = -1
    private var pendingStrings: (() -> Unit)? = null
    private val afterPaint = ArrayList<() -> Unit>()

    /** True while non-essential post-paint work should still wait for the first paint. */
    val awaitingFirstPaint: Boolean get() = synchronized(lock) { !painted }

    /** Coalesces deferred string fetches before first paint so only one runs once the first screen draws. */
    fun deferStrings(action: () -> Unit): Boolean = synchronized(lock) {
        if (painted) false else {
            pendingStrings = action
            true
        }
    }

    /** Returns true once per connection [gen] so only one delayed version-matched recheck is scheduled. */
    fun claimVersionRecheck(gen: Int): Boolean = synchronized(lock) {
        if (recheckGen == gen) false else {
            recheckGen = gen
            true
        }
    }

    /**
     * Runs frontend string loading without blocking first paint: defers `GET /` until [onFirstPaint], skips it when
     * cached strings already match [haVersion] (scheduling a later background recheck instead), and falls through to
     * [fetchNow] when a caller awaits settlement ([hasSettled]) or no version-matched cache exists.
     */
    fun runStrings(
        origin: String,
        language: String,
        haVersion: String?,
        hasSettled: Boolean,
        allowVersionSkip: Boolean,
        scheduleRecheck: () -> Unit,
        useCached: () -> Unit,
        onDeferredPaint: () -> Unit,
        fetchNow: () -> Unit,
    ) {
        if (!hasSettled && deferStrings(onDeferredPaint)) return
        if (!hasSettled && allowVersionSkip && HaFrontend.cachedMatchesVersion(origin, language, haVersion)) {
            useCached()
            scheduleRecheck()
            return
        }
        fetchNow()
    }

    /** True when `config/device_registry/list` may be deferred until after the first paint. */
    fun deferDevices(): Boolean = synchronized(lock) { !painted && !devicesNeeded }

    /** True when `frontend/get_icons` for [entityIds] may be deferred until after the first paint. */
    fun deferIcons(entityIds: Collection<String>): Boolean = synchronized(lock) {
        if (painted || iconsNeeded) return false
        !StartupDisplayNeeds.needsIconsNow(entityIds)
    }

    /** Queues the device-registry read for connection [gen] until first paint or until a visible card needs devices. */
    fun holdDevices(gen: Int, send: () -> Unit): Boolean {
        val runNow = synchronized(lock) {
            if (painted || devicesNeeded) true else {
                pendingDevices = gen to send
                false
            }
        }
        if (runNow) send()
        return !runNow
    }

    /** Drops a queued device read for an ended connection. */
    fun connectionEnded() = synchronized(lock) {
        pendingDevices = null
        recheckGen = -1
    }

    /** Registers a callback to run once the first paint has occurred (or immediately if it already has). */
    fun afterFirstPaint(action: () -> Unit) {
        val runNow = synchronized(lock) {
            if (painted) true else {
                afterPaint += action
                false
            }
        }
        if (runNow) action()
    }

    /** Inspects the visible [view] and flushes devices/icons immediately if any visible card depends on them. */
    fun noteVisibleView(view: ViewConfig, flushIcons: () -> Unit) {
        val needDev = StartupDisplayNeeds.needsDeviceRegistry(view)
        val needIcon = StartupDisplayNeeds.needsIconsNow(CardRouter.referencedEntities(view))
        if (needDev) requireDevices()
        if (needIcon) requireIcons(flushIcons)
    }

    /** Called after `config/entity_registry/list_for_display` lands: flushes devices/icons if any dashboard entity needs them. */
    fun noteEntityRegistry(entityIds: Collection<String>, flushIcons: () -> Unit) {
        if (StartupDisplayNeeds.registryNeedsDevices(entityIds)) requireDevices()
        if (StartupDisplayNeeds.needsIconsNow(entityIds)) requireIcons(flushIcons)
    }

    /** Marks device registry as needed now and flushes any held read. */
    fun requireDevices() {
        val send = synchronized(lock) {
            devicesNeeded = true
            pendingDevices?.second.also { pendingDevices = null }
        }
        send?.invoke()
    }

    /** Marks icons as needed now and runs [flushIcons] if icons were previously deferred. */
    fun requireIcons(flushIcons: () -> Unit) {
        val flush = synchronized(lock) {
            val was = !iconsNeeded && !painted
            iconsNeeded = true
            was
        }
        if (flush) flushIcons()
    }

    /** First paint is on screen: release all deferred startup reads now. */
    fun onFirstPaint(flushIcons: () -> Unit) {
        val devSend: (() -> Unit)?
        val strSend: (() -> Unit)?
        val callbacks: List<() -> Unit>
        val flush: Boolean
        synchronized(lock) {
            if (painted) return
            painted = true
            flush = !iconsNeeded
            iconsNeeded = true
            devicesNeeded = true
            devSend = pendingDevices?.second
            pendingDevices = null
            strSend = pendingStrings
            pendingStrings = null
            callbacks = ArrayList(afterPaint)
            afterPaint.clear()
        }
        devSend?.invoke()
        if (flush) flushIcons()
        strSend?.invoke()
        callbacks.forEach { it() }
    }
}

/** Pure inspection helpers for whether a visible view or entity set needs device-registry or HA icon lookups upfront. */
internal object StartupDisplayNeeds {
    private val DEVICE_CARD_TYPES = setOf("area", "logbook", "map")

    /** Core domains whose default icons Vitro already draws natively without waiting for `frontend/get_icons`. */
    private val BUILTIN_ICON_DOMAINS = setOf(
        "alarm_control_panel", "automation", "binary_sensor", "button", "calendar", "camera", "climate",
        "cover", "device_tracker", "event", "fan", "group", "humidifier", "input_boolean", "input_button",
        "input_datetime", "input_number", "input_select", "input_text", "lawn_mower", "light", "lock",
        "media_player", "number", "person", "remote", "scene", "script", "select", "sensor", "siren",
        "sun", "switch", "text", "timer", "todo", "update", "vacuum", "valve", "water_heater", "weather", "zone",
    )

    fun needsDeviceRegistry(view: ViewConfig): Boolean {
        if (CardRouter.followsAllEntities(view)) return true
        return CardRouter.viewRoots(view).any { cardNeedsDevice(it.card) }
    }

    private fun cardNeedsDevice(card: CardConfig): Boolean {
        if (card.type in DEVICE_CARD_TYPES) return true
        val raw = card.raw
        if (raw.has("target")) return true
        val name = raw.opt("name")
        if (name is JSONObject || name is JSONArray) return true
        return card.childCards.any(::cardNeedsDevice)
    }

    fun registryNeedsDevices(entityIds: Collection<String>): Boolean = entityIds.any { id ->
        val entry = HaDisplay.registry[id] ?: return@any false
        entry.deviceId != null && (entry.nextNamePart == "device" || entry.name == null)
    }

    fun needsIconsNow(entityIds: Collection<String>): Boolean = entityIds.any { id ->
        val domain = id.substringBefore('.', "")
        if (domain.isNotEmpty() && domain !in BUILTIN_ICON_DOMAINS) return@any true
        val entry = HaDisplay.registry[id]
        entry != null && !entry.translationKey.isNullOrEmpty()
    }
}
