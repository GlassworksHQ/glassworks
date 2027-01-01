/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.camera

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay

/**
 * Whether a camera's device shows no doorbell or intercom, from what Vitro has loaded anyway: HA's entity and device
 * lists ([HaDisplay]) and the states the dashboard follows. It asks for nothing. Whatever isn't known counts as a
 * possible doorbell, so its video is never delayed.
 *
 * HA's mark for a doorbell is an `event` entity of device class `doorbell` on the camera's device (what HomeKit,
 * Alexa and Google Assistant go by). Vitro's entity list has no device class, and the state of an entity that no card
 * uses isn't followed. So an event entity counts as harmless only when its state says it's motion, or when it's one of
 * [OTHER_EVENTS]. Some integrations mark a doorbell with other entities ([DOORBELL_ENTITIES]).
 *
 * It can't see everything. A doorbell may have nothing on its device that says so, for example through Generic Camera,
 * Frigate or ONVIF, or with a core integration that has no mark for one, such as Imou and Foscam. HA also leaves disabled
 * entities out of its list, so a doorbell event somebody disabled is missed unless the model tells. Nobody can hold a
 * conversation through Vitro's player with any of them: HA offers no talk for it, and the delayed player has no sound.
 *
 * Read in HA core 2026.11.3, 2026.12.4 and 2027.1.0b0, and for Dahua and Eufy in rroller/dahua and
 * fuatakgun/eufy_security. Pairs are integration and `translation_key`, never a name.
 */
internal object CameraDoorbell {
    fun ruledOut(entityId: String, store: EntityStore): Boolean {
        val entities = HaDisplay.entries
        val devices = HaDisplay.deviceRegistry
        val camera = entities.all[entityId] ?: return false
        val device = camera.deviceId?.takeIf { it in devices.ids } ?: return false
        if (camera.platform in UNMARKED) return false
        // One physical thing can be a device with parts (a Matter doorbell's endpoints): all of it is looked at.
        val main = devices.parents[device] ?: device
        val parts = devices.parents.filterValues { it == main }.keys + main
        return parts.none { it in devices.doorbells } && parts.all { part -> entities.ofDevice(part).all { harmless(it, entities.all[it], store) } }
    }

    /** Something on the camera's device says it's a doorbell or an intercom. Not known says no, unlike [ruledOut]. */
    fun marked(entityId: String, store: EntityStore): Boolean {
        val entities = HaDisplay.entries
        val devices = HaDisplay.deviceRegistry
        val camera = entities.all[entityId] ?: return false
        if (camera.platform == "doorbird") return true
        val device = camera.deviceId?.takeIf { it in devices.ids } ?: return false
        val main = devices.parents[device] ?: device
        val parts = devices.parents.filterValues { it == main }.keys + main
        return parts.any { part ->
            part in devices.doorbells || entities.ofDevice(part).any { id ->
                val entry = entities.all[id]
                (id.startsWith("event.") && store[id]?.deviceClass == "doorbell") ||
                    entry?.translationKey?.let { it in DOORBELL_ENTITIES[entry.platform].orEmpty() } == true
            }
        }
    }

    private fun harmless(id: String, entry: HaDisplay.Entry?, store: EntityStore): Boolean {
        val key = entry?.translationKey
        if (key != null && key in DOORBELL_ENTITIES[entry.platform].orEmpty()) return false
        if (!id.startsWith("event.")) return true
        store[id]?.deviceClass?.let { return it == MOTION }
        return key != null && key in OTHER_EVENTS[entry.platform].orEmpty()
    }

    /** The one event class that is no bell. `button` may be one: a Matter doorbell's, until core 2027.1 (matter/event.py). */
    private const val MOTION = "motion"

    /**
     * Integrations whose cameras never get the delay. DoorBird makes only door stations. EZVIZ, Hikvision and Eufy have
     * doorbells that nothing in HA's lists tells from their cameras (ezviz/event.py drops their rings; Eufy's ringing
     * sensor has no translation key, and its model is only a number).
     */
    private val UNMARKED = setOf("doorbird", "eufy_security", "ezviz", "hikvision")

    /** Entities that only a doorbell or an intercom has, or that carry what one sent. */
    private val DOORBELL_ENTITIES = mapOf(
        "august" to setOf("ding", "doorbell"),
        "dahua" to setOf("button_pressed", "invite", "call_no_answered"),
        "reolink" to setOf("visitor", "hub_visitor_ringtone", "doorbell_button_sound", "doorbell_led", "volume_doorbell"),
        "ring" to setOf("ding", "doorbell_volume", "intercom_unlock"),
        "tuya" to setOf("doorbell_message", "doorbell_picture"),
        "unifiprotect" to setOf("doorbell", "doorbell_text", "doorbell_ring_volume"),
        "yale" to setOf("ding", "doorbell"),
    )

    /** Event entities that are no doorbell, of integrations whose doorbells have an entity of their own. */
    private val OTHER_EVENTS = mapOf(
        "nest" to setOf("motion"),
        "ring" to setOf("motion"),
        "unifiprotect" to setOf("motion_detection", "smart_detection", "sound_detection", "vehicle", "package"),
    )
}
