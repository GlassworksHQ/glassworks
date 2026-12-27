/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.isTransportError
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** A page may select a native Home area and check its buttons without access to the account or transport. */
internal interface HomeAreaAccess {
    val areaAdmin: Boolean
    fun selectHomeArea(path: String?)

    /** Bound once at client creation, before the first connection. */
    interface Host {
        var homeAreas: HomeAreaAccess
    }
}

/** The connection's account and the short-lived role check for Home rooms. */
internal class HaUserAccess(
    private val transport: HaWsTransport,
    private val listener: HaDashboardClient.Listener,
    private val pathLock: OrderedLock,
    private val closed: AtomicBoolean,
    private val refresh: () -> Unit,
) : HomeAreaAccess {
    @Volatile var currentUser = JSONObject()
        private set
    @Volatile var knownUserId: String? = null
        private set

    fun connectionEnded() = pathLock.locked {
        areaRead++
        areaWatch = -1
        areaAdmin = false
        knownUserId = null
    }

    fun connected(ready: () -> Unit) {
        transport.request(JSONObject().put("type", "auth/current_user")) { res ->
            if (isTransportError(res)) return@request
            // A refusal clears the previous account too.
            val previous = currentUser
            pathLock.locked {
                update(res.optJSONObject("result")?.takeIf { res.optBoolean("success") } ?: JSONObject())
            }
            if (res.optBoolean("success") || previous.length() > 0) listener.onCurrentUser(currentUser)
            ready()
        }
    }

    private fun update(user: JSONObject) {
        currentUser = user
        knownUserId = user.optString("id").ifEmpty { null }
        areaAdmin = areaPath != null && user.optBoolean("is_admin") && knownUserId != null
        if (areaAdmin) watchAreaUser() else stopAreaWatch()
    }

    // Subscribe before rechecking the role so a demotion during opening cannot slip between the two.
    // Core's subscribe_events allowlist excludes user_updated for members. Re-entry checks promotions.
    private var areaPath: String? = null
    private var areaWatch = -1
    private var areaRead = 0
    @Volatile override var areaAdmin = false
        private set

    override fun selectHomeArea(path: String?) = pathLock.locked {
        if (areaPath == path) return@locked
        areaPath = path
        areaRead++
        areaAdmin = false
        if (path == null) {
            stopAreaWatch()
        } else {
            watchAreaUser()
            readAreaUser()
        }
    }

    private fun stopAreaWatch() {
        if (areaWatch > 0) transport.unsubscribe(areaWatch)
        areaWatch = -1
    }

    private fun watchAreaUser() {
        if (areaPath == null || areaWatch > 0 || !currentUser.optBoolean("is_admin")) return
        areaWatch = transport.subscribeWithId(JSONObject().put("type", "subscribe_events").put("event_type", "user_updated")) { id, event ->
            pathLock.locked {
                if (id == areaWatch && event.optJSONObject("data")?.optString("user_id") == knownUserId) readAreaUser()
            }
        }
    }

    private fun readAreaUser() {
        areaAdmin = false
        val read = ++areaRead
        val connection = transport.generation
        transport.request(JSONObject().put("type", "auth/current_user"), connection) { answer ->
            if (isTransportError(answer)) return@request
            val user = answer.optJSONObject("result")?.takeIf { answer.optBoolean("success") } ?: JSONObject()
            pathLock.locked {
                if (closed.get() || read != areaRead || connection != transport.generation) return@request
                val previous = currentUser
                if (user.optBoolean("is_admin") == previous.optBoolean("is_admin") &&
                    user.optBoolean("is_owner") == previous.optBoolean("is_owner") && user.opt("id") == previous.opt("id")
                ) {
                    areaAdmin = user.optBoolean("is_admin") && knownUserId != null
                    return@request
                }
                update(user)
            }
            listener.onCurrentUser(user)
            refresh()
        }
    }
}
