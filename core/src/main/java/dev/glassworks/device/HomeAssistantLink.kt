/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.device

import dev.glassworks.esphome.ApiServer
import dev.glassworks.esphome.HomeAssistantAction
import dev.glassworks.esphome.HomeAssistantActionResult
import dev.glassworks.esphome.HomeAssistantState
import dev.glassworks.esphome.HomeAssistantStateId

/**
 * What the panel's ESPHome device reads from Home Assistant and asks it to do, over the ESPHome API alone: no sign-in, no
 * token, nothing installed in Home Assistant. One reader for the panel ([dev.glassworks.shards.HaMediaPlayers]).
 */
interface HomeAssistantLink {
    /** Hears Home Assistant. Any thread; one connection's values come in the order it sent them. */
    interface Listener {
        fun state(state: HomeAssistantState)

        /** A connection started sending states, or the last one that did is gone. */
        fun available(available: Boolean)
    }

    var listener: Listener?

    /** What to follow from now on, in place of the earlier set ([ApiServer.followHomeAssistantStates]). */
    fun follow(ids: Set<HomeAssistantStateId>)

    /** Asks again for followed [ids], answered in order; false when nobody can ([ApiServer.requestHomeAssistantStates]). */
    fun request(ids: List<HomeAssistantStateId>): Boolean

    /** Runs [action]; false when nobody can. [onResult] may never come ([ApiServer.callHomeAssistant]). */
    fun call(action: HomeAssistantAction, onResult: (HomeAssistantActionResult) -> Unit): Boolean

    /** No Home Assistant (tests, previews). */
    object None : HomeAssistantLink {
        override var listener: Listener?
            get() = null
            set(_) {}
        override fun follow(ids: Set<HomeAssistantStateId>) {}
        override fun request(ids: List<HomeAssistantStateId>) = false
        override fun call(action: HomeAssistantAction, onResult: (HomeAssistantActionResult) -> Unit) = false
    }
}

/** [HomeAssistantLink] over the device's [ApiServer], which is made after the shards ask and again when its port was busy. */
internal class DeviceHomeAssistant : HomeAssistantLink {
    @Volatile override var listener: HomeAssistantLink.Listener? = null
    @Volatile private var server: ApiServer? = null
    private var followed: Set<HomeAssistantStateId> = emptySet()

    /** [server] is the device's now, before it starts. */
    @Synchronized fun bind(server: ApiServer) {
        server.onHomeAssistantState = { listener?.state(it) }
        server.onHomeAssistantStates = { listener?.available(it) }
        server.followHomeAssistantStates(followed)
        this.server = server
    }

    @Synchronized override fun follow(ids: Set<HomeAssistantStateId>) {
        followed = ids
        server?.followHomeAssistantStates(ids)
    }

    override fun request(ids: List<HomeAssistantStateId>) = server?.requestHomeAssistantStates(ids) == true
    override fun call(action: HomeAssistantAction, onResult: (HomeAssistantActionResult) -> Unit) =
        server?.callHomeAssistant(action, onResult) == true
}
