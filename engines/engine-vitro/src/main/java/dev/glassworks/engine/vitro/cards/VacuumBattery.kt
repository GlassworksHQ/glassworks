/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The battery and charging entities of a vacuum's device while its dialog is open (`_renderBattery` in more-info-vacuum,
 * frontend 20261125.5, #3702). HA's frontend has every state and reads their device classes there; the dashboard may
 * follow none of them. A vacuum's device can have dozens of sensors, so Home Assistant is asked once which are batteries
 * (`config/entity_registry/get_entries`, any user's), and only those are followed, until [release]: while the dialog is open,
 * its History included ([MoreInfoFollows.battery]). Main thread.
 */
internal class VacuumBattery(private val ctx: VitroCardContext, private val entityId: String) {
    /** Told of each change while the vacuum's controls are shown. */
    var onChange: (() -> Unit)? = null

    private var asked: List<String> = emptyList()
    private val ends = ArrayList<() -> Unit>()
    private var released = false

    /** Asks about the device's entities, again only when they change (the registry can arrive after the dialog opens). */
    fun follow() {
        val ids = siblings(entityId).filter { it.startsWith("sensor.") || it.startsWith("binary_sensor.") }
        if (released || ids == asked) return
        asked = ids
        stop()
        if (ids.isEmpty()) return
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get_entries").put("entity_ids", JSONArray(ids))) { ok, result, _ ->
            // Not answered (the connection went, say): the next bind asks again.
            val entries = (result as? JSONObject)?.takeIf { ok } ?: return@callWs run { ctx.main.post { if (asked == ids) asked = emptyList() } }
            // The state's `device_class`: the user's, else the integration's.
            val batteries = ids.filterTo(LinkedHashSet()) { id ->
                val entry = entries.optJSONObject(id)
                listOf("device_class", "original_device_class").firstNotNullOfOrNull { k -> entry?.opt(k) as? String } in CLASSES
            }
            ctx.main.post {
                if (released || asked != ids || batteries.isEmpty()) return@post
                for (id in batteries) ends += ctx.store.subscribe(id) { ctx.main.post { if (!released) onChange?.invoke() } }
                ends += ctx.session.followWhile(batteries)
                onChange?.invoke()
            }
        }
    }

    private fun stop() {
        ends.forEach { it() }
        ends.clear()
    }

    fun release() {
        released = true
        stop()
    }

    companion object {
        private val CLASSES = setOf("battery", "battery_charging")

        /** The vacuum's device's entities, itself included. */
        fun siblings(entityId: String): List<String> {
            val device = HaDisplay.registry[entityId]?.deviceId ?: return emptyList()
            return HaDisplay.registry.filterValues { it.deviceId == device }.keys.toList()
        }
    }
}
