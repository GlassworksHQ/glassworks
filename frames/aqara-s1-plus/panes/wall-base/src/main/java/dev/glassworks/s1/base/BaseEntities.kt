package dev.glassworks.s1.base

import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.EventEntity
import dev.glassworks.esphome.SensorEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.esphome.TextEntity
import dev.glassworks.esphome.TextSensorEntity

/**
 * The ESPHome entities for a wall base layout. Names are fixed ("Base relay 1", ...) on purpose:
 * Home Assistant 2026.11 derives the ESPHome unique id from the entity *name* (aioesphomeapi
 * `build_unique_id` v3), so using the channel names configured in the Aqara app would orphan the
 * HA entities whenever a channel is renamed. Rename them in HA instead. [relayNameId] is the name the
 * panel itself shows for a relay, a text of its own. Keys are FNV-1a of the
 * object id, like every other entity.
 */
object BaseEntities {
    const val BASE = "base"
    const val FIRMWARE = "base_firmware"
    const val POWER = "base_power"
    const val ENERGY = "base_energy"
    const val PROTECTION = "base_protection"
    fun relayId(ch: Int) = "base_relay_$ch"
    fun buttonId(ch: Int) = "base_button_$ch"
    fun relayNameId(ch: Int) = relayId(ch) + "_name"

    /** The entity set for a layout (what decides whether the API clients must re-list). */
    fun objectIds(layout: BaseLayout): List<String> = buildList {
        add(BASE)
        if (layout.attached) add(FIRMWARE)
        if (layout.kind == BaseKind.SWITCH) {
            layout.channels.forEach { add(relayId(it)) }
            add(POWER)
            add(ENERGY)
            add(PROTECTION)
            layout.channels.forEach { add(buttonId(it)) }
            layout.channels.forEach { add(relayNameId(it)) }
        }
    }

    fun build(
        layout: BaseLayout, t: BaseTracker,
        relayName: (Int) -> String? = { null }, nameRelay: (Int, String) -> Unit = { _, _ -> },
        setRelay: (Int, Boolean) -> Unit,
    ): List<ApiEntity> {
        val list = ArrayList<ApiEntity>()
        list += TextSensorEntity(BASE, "Base", "mdi:wall", EntityCategory.DIAGNOSTIC, disabledByDefault = true, get = { t.current()?.describe() })
        if (layout.attached) {
            list += TextSensorEntity(FIRMWARE, "Base firmware", "mdi:chip", EntityCategory.DIAGNOSTIC, disabledByDefault = true, get = { t.firmware() })
        }
        if (layout.kind == BaseKind.SWITCH) {
            for (ch in layout.channels) {
                list += SwitchEntity(
                    relayId(ch), "Base relay $ch", "mdi:light-switch", deviceClass = "switch",
                    get = { t.relay(ch) == true }, set = { on -> setRelay(ch, on) },
                )
            }
            list += SensorEntity(
                POWER, "Base power", "mdi:flash", unit = "W", accuracy = 1, deviceClass = "power", stateClass = 1,
                get = { t.power() },
            )
            // 0.13.85 is host-side (the app on UART, ha_master on LocalService): Wh, confirmed on a
            // real base (#216): 4.4 W idle and 15 W load both made the counter climb ~1 unit/Wh.
            list += SensorEntity(
                ENERGY, "Base energy", "mdi:counter", unit = "Wh", accuracy = 3,
                deviceClass = "energy", stateClass = 2, get = { t.energy() },
            )
            list += TextSensorEntity(
                PROTECTION, "Base protection", "mdi:shield-alert-outline", EntityCategory.DIAGNOSTIC,
                get = { BaseProtocol.protectionText(t.protection()) },
            )
            for (ch in layout.channels) {
                list += EventEntity(
                    buttonId(ch), "Base button $ch", "mdi:gesture-tap-button", deviceClass = "button",
                    eventTypes = BaseProtocol.EVENT_TYPES,
                )
            }
            // Set once, so off in Home Assistant until someone wants it (docs/principles.md, Entities).
            for (ch in layout.channels) {
                list += TextEntity(
                    relayNameId(ch), name = "Base relay $ch name", icon = "mdi:rename", disabledByDefault = true, maxLength = WallBasePrefs.NAME_MAX,
                    get = { relayName(ch).orEmpty() }, set = { nameRelay(ch, it) },
                )
            }
        }
        check(list.map { it.objectId } == objectIds(layout)) { "BaseEntities.objectIds out of sync" }
        return list
    }
}
