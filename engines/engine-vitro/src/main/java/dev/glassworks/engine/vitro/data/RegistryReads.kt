/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/**
 * Routes registry replies to native display data and the registry feed in [HaBootstrapMetadata].
 * Call [fetch], [stopFeed] and [connectionEnded] under [registryLock]. [entitiesChanged] also runs
 * from event callbacks and takes the lock itself. Replies close the join window under the same lock
 * before calling either consumer.
 */
internal class RegistryReads(
    private val transport: HaWsTransport,
    private val registryLock: OrderedLock,
    private val displayCount: DisplayCount,
    private val settleDisplay: (Int) -> Unit,
    private val onDisplay: (kind: HassRegistries.Kind, gen: Int, result: JSONObject) -> Unit,
    private val onFeed: (kind: HassRegistries.Kind, gen: Int, epoch: Int, result: JSONObject) -> Unit,
) {
    /** The two startup consumers can arrive in either order. Share only an outstanding read, never its data. */
    private class RegistryRead(val gen: Int, var epoch: Int, var display: Boolean)
    private var initialEntities: RegistryRead? = null
    private var lastEntityRefresh = -1

    fun stopFeed(epoch: Int) {
        if (initialEntities?.epoch == epoch) initialEntities = null
    }

    fun entitiesChanged(gen: Int) {
        registryLock.locked { if (initialEntities?.gen == gen) initialEntities = null }
    }

    fun connectionEnded() {
        initialEntities = null
        lastEntityRefresh = -1
    }

    /**
     * Under [registryLock]. Reads [kind] into [HaDisplay] with [display] and into the feed of [epoch] (none when -1).
     * The initial compact entity list is the same for both. A change event always starts a separate refresh.
     */
    fun fetch(kind: HassRegistries.Kind, gen: Int, epoch: Int, display: Boolean, initial: Boolean = false) {
        if (display && !displayCount.count(gen)) return
        val read = RegistryRead(gen, epoch, display)
        val share = initial && kind == HassRegistries.Kind.ENTITIES
        if (share) {
            val waiting = initialEntities
            if (waiting != null && waiting.gen == gen && waiting.display != display) {
                waiting.display = true
                if (!display) waiting.epoch = epoch
                initialEntities = null
                return
            }
            initialEntities = read
        }
        val sent = transport.request(JSONObject().put("type", kind.command), expectedGen = gen) { res ->
            if (gen != transport.generation) return@request
            if (kind == HassRegistries.Kind.ENTITIES) {
                // Close the join window before callbacks. An older reply must not undo a successful refresh.
                val late = registryLock.locked {
                    if (initialEntities === read) initialEntities = null
                    val id = res.getInt("id")
                    if (!initial && res.optBoolean("success")) lastEntityRefresh = maxOf(lastEntityRefresh, id)
                    id < lastEntityRefresh
                }
                if (late) {
                    if (read.display) settleDisplay(gen)
                    return@request
                }
            }
            // The feed must still get its reply if applying display data or notifying a card throws.
            if (read.display) HaWsTransport.contained("display") {
                try {
                    onDisplay(kind, gen, res)
                } finally {
                    settleDisplay(gen)
                }
            }
            if (read.epoch >= 0) onFeed(kind, gen, read.epoch, res)
        }
        // Not sent (the connection is going): nothing will settle it.
        if (sent <= 0) {
            if (initialEntities === read) initialEntities = null
            if (display) settleDisplay(gen)
        }
    }
}
