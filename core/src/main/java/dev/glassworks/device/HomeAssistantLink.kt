/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.device

import dev.glassworks.esphome.ApiServer
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.esphome.HomeAssistantAction
import dev.glassworks.esphome.HomeAssistantActionResult
import dev.glassworks.esphome.HomeAssistantState
import dev.glassworks.esphome.HomeAssistantStateId
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the panel's ESPHome device reads from Home Assistant and asks it to do, over the ESPHome API alone: no sign-in, no
 * token, nothing installed in Home Assistant. Each reader has a link of its own: the shards' media players
 * ([dev.glassworks.shards.HaMediaPlayers]) and the assistant's speaker.
 */
interface HomeAssistantLink {
    /** Hears Home Assistant. Any thread; one connection's values come in the order it sent them. */
    interface Listener {
        fun state(state: HomeAssistantState)

        /** A connection started sending states, or the last one that did is gone. */
        fun available(available: Boolean)
    }

    var listener: Listener?

    /**
     * What to follow from now on, in place of this reader's earlier set ([ApiServer.followHomeAssistantStates]). Home
     * Assistant says nothing new about one that another reader follows already: [request] it.
     */
    fun follow(ids: Set<HomeAssistantStateId>)

    /**
     * Asks again for followed [ids], answered in order; false when nobody can ([ApiServer.requestHomeAssistantStates]).
     * Another reader that follows one of them hears the answer too.
     */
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

/**
 * [HomeAssistantLink] over the device's [ApiServer], which is made after the shards ask and again when its port was busy.
 * Each [reader] follows entities of its own and hears only those. The server has one set, so it gets all of them together.
 */
internal class DeviceHomeAssistant {
    private val readers = CopyOnWriteArrayList<Reader>()
    @Volatile private var server: ApiServer? = null

    /** A link for one more reader, for as long as the device runs. */
    fun reader(): HomeAssistantLink = Reader().also { readers += it }

    /** [server] is the device's now, before it starts. */
    @Synchronized fun bind(server: ApiServer) {
        server.onHomeAssistantState = { state -> tell { if (state.id in followed) listener?.state(state) } }
        server.onHomeAssistantStates = { available -> tell { listener?.available(available) } }
        server.followHomeAssistantStates(all())
        this.server = server
    }

    /** One reader that fails doesn't keep the news from the next. */
    @Suppress("TooGenericExceptionCaught") // a reader is another pane's code
    private fun tell(news: Reader.() -> Unit) = readers.forEach { reader ->
        try { reader.news() } catch (t: Throwable) { EspHomeLog.w("a reader of Home Assistant's states failed", t) }
    }

    private fun all(): Set<HomeAssistantStateId> = readers.flatMapTo(LinkedHashSet()) { it.followed }

    @Synchronized private fun follow(reader: Reader, ids: Set<HomeAssistantStateId>) {
        reader.followed = ids.toSet()
        server?.followHomeAssistantStates(all())
    }

    private inner class Reader : HomeAssistantLink {
        @Volatile override var listener: HomeAssistantLink.Listener? = null
        @Volatile var followed: Set<HomeAssistantStateId> = emptySet()

        override fun follow(ids: Set<HomeAssistantStateId>) = follow(this, ids)
        override fun request(ids: List<HomeAssistantStateId>) = server?.requestHomeAssistantStates(ids) == true
        override fun call(action: HomeAssistantAction, onResult: (HomeAssistantActionResult) -> Unit) =
            server?.callHomeAssistant(action, onResult) == true
    }
}
