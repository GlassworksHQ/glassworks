/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/** The registries native cards draw with ([HaDisplay]), followed on every connection. Their changes are read after each burst. */
internal class DisplayRegistryFollows(
    private val transport: HaWsTransport,
    /** The client's ([HaBootstrapMetadata.registryLock]). */
    private val registryLock: OrderedLock,
    private val bursts: RegistryBursts,
    private val reads: RegistryReads,
) {
    /**
     * Follow device and area changes for native names and areas on every connection. [RegistryReads] already
     * follows entity changes before either consumer reads the entity registry.
     */
    fun watch() {
        val gen = transport.generation
        for (kind in KINDS) {
            if (kind == HassRegistries.Kind.ENTITIES) continue // RegistryReads follows these before the snapshot.
            transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", kind.event)) { bursts.refetch(kind, gen) }
        }
    }

    /** The connection whose floors native names follow ([floorsIfNeeded]); -1 for none. */
    @Volatile private var floorsGen = -1

    fun floorsOn(gen: Int) = floorsGen == gen

    /**
     * Floor names, for a card `name` that names its entity's floor (HA's name picker): read and followed on connection
     * [gen] once an area is on a floor (at startup, or when an area update puts one there), never otherwise. A floor's
     * change reads them again ([RegistryBursts.refetch]).
     */
    fun floorsIfNeeded(gen: Int) {
        if (HaDisplay.areas.values.none { it.floorId != null }) return
        registryLock.locked {
            if (gen != transport.generation || floorsGen == gen) return
            floorsGen = gen
            transport.subscribe(JSONObject().put("type", "subscribe_events").put("event_type", HassRegistries.Kind.FLOORS.event), expectedGen = gen) {
                bursts.refetch(HassRegistries.Kind.FLOORS, gen)
            }
            reads.fetch(HassRegistries.Kind.FLOORS, gen, -1, display = true, initial = true)
        }
    }

    companion object {
        val KINDS = setOf(HassRegistries.Kind.ENTITIES, HassRegistries.Kind.DEVICES, HassRegistries.Kind.AREAS)
    }
}
