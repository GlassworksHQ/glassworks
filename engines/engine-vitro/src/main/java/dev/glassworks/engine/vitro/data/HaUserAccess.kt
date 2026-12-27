/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.isTransportError
import dev.glassworks.engine.vitro.model.HomeAccess
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** The connection's account, exposed to a page without giving it the transport. */
internal interface HomeAreaAccess {
    val access: HomeAccess
    val areaAdmin: Boolean
    fun selectHomeArea(path: String?)
    fun selectView(panel: String?, path: String?) =
        selectHomeArea(path?.takeIf { panel == HomeDashboardStrategy.PANEL && it.startsWith("areas-") })

    fun accepts(layout: HomeAccess?) = layout == null || layout == access

    interface Host {
        var homeAreas: HomeAreaAccess
        fun onHomeAccessChanged() {}
    }
}

/** Only the latest account read can settle. An admin room requires a successful watch and a read after it started. */
internal class HaUserAccess(
    private val transport: HaWsTransport,
    private val listener: HaDashboardClient.Listener,
    private val pathLock: OrderedLock,
    private val closed: AtomicBoolean,
    private val layoutAccess: () -> HomeAccess?,
    private val refresh: () -> Unit,
) : HomeAreaAccess {
    @Volatile var currentUser = JSONObject()
        private set
    @Volatile override var access = HomeAccess.UNKNOWN
        private set
    val knownUserId get() = access.userId
    @Volatile private var path: String? = null
    private var watch = -1
    private var revision = 0
    private var lastRole = HomeAccess.UNKNOWN
    private var connected = false
    override val areaAdmin get() = access.admin && path != null

    private fun changed() = (listener as? HomeAreaAccess.Host)?.onHomeAccessChanged()

    fun connectionEnded() {
        pathLock.locked {
            revision++
            connected = false
            watch = -1
            access = HomeAccess.UNKNOWN
            lastRole = access
        }
        changed()
    }

    fun connected(ready: () -> Unit) = pathLock.locked {
        // A selection during bootstrap only changes the requested path. It cannot start a competing read.
        read(ready)
    }

    override fun selectHomeArea(path: String?) {
        pathLock.locked {
            if (this.path == path) return
            this.path = path
            if (!connected || closed.get()) return
            revision++
            stop()
            if (path == null) return
            access = access.copy(confirmed = false)
            read()
        }
        changed()
    }

    private fun stop() {
        if (watch > 0) transport.unsubscribe(watch)
        watch = -1
    }

    /** Only subscribe after a fresh answer. HA rejects user_updated for non-admins. */
    private fun watchUser(connection: Int, id: String) {
        val ticket = ++revision
        var started = false
        val msg = JSONObject().put("type", "subscribe_events").put("event_type", "user_updated")
        watch = transport.subscribeWithId(msg, expectedGen = connection,
            onStarted = {
                pathLock.locked {
                    if (!valid(ticket, connection)) return@subscribeWithId
                    started = true
                    read(watchedId = id)
                }
            },
            onError = {
                pathLock.locked {
                    if (!valid(ticket, connection)) return@subscribeWithId
                    watch = -1
                    lastRole = access
                }
                // Regenerate a member layout. No admin file is written without a confirmed role.
                refresh()
            },
        ) { wire, event ->
            pathLock.locked {
                if (!started || wire != watch || connection != transport.generation || closed.get() ||
                    event.optJSONObject("data")?.opt("user_id") != id) return@subscribeWithId
                access = access.copy(confirmed = false)
                read(watchedId = id)
            }
            changed()
        }
    }

    private fun valid(ticket: Int, connection: Int) =
        !closed.get() && ticket == revision && connection == transport.generation

    private fun read(ready: (() -> Unit)? = null, watchedId: String? = null) {
        val ticket = ++revision
        val connection = transport.generation
        transport.request(JSONObject().put("type", "auth/current_user"), connection) { answer ->
            if (isTransportError(answer)) return@request
            val user = answer.optJSONObject("result")?.takeIf { answer.optBoolean("success") } ?: JSONObject()
            val regenerate = pathLock.locked {
                if (!valid(ticket, connection)) return@request
                val next = HomeAccess.of(user, connection)
                connected = true
                currentUser = user
                val watched = watchedId != null && watchedId == next.userId
                if (path != null && next.admin && !watched) {
                    stop()
                    access = next.copy(confirmed = false)
                    watchUser(connection, checkNotNull(next.userId))
                } else {
                    if (!next.admin) stop()
                    access = next
                }
                // A registry change during the check can have generated a provisional member room.
                val changed = lastRole != access || layoutAccess()?.let { it != access } == true
                if (ready != null || watch < 0 || watched) lastRole = access
                changed && (watch < 0 || watched)
            }
            if (regenerate || ready != null) listener.onCurrentUser(user)
            changed()
            if (ready != null) ready() else if (regenerate) refresh()
        }
    }
}
