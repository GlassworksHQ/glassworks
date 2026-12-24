/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.WeakHashMap

/**
 * The last thing asked of each lock, whoever asked: a tile's Lock, Unlock or "Open door", an entities row, More Info, or
 * any card whose action calls the lock ([called]). A request for a lock with a code first reads its registry entry or
 * asks for the code, and by then somebody may have pressed something else. Only the last request goes out: a door doesn't
 * open after "Lock" was pressed. What an automation does in Home Assistant isn't known here.
 */
internal object LockRequests {
    private val last = WeakHashMap<EntityStore, HashMap<String, LockRequest>>()

    /** A new request for the lock [entityId]; every one before it is taken back. */
    @Synchronized
    fun next(store: EntityStore, entityId: String): LockRequest =
        LockRequest(store, entityId).also { last.getOrPut(store) { HashMap() }[entityId] = it }

    @Synchronized
    fun isLast(request: LockRequest, store: EntityStore): Boolean = last[store]?.get(request.entityId) === request

    /** A card calls a service of [domain]: one of the lock's, on the entities [data] or [target] names, is a request of its own. */
    fun called(store: EntityStore, domain: String, data: JSONObject?, target: JSONObject?) {
        if (domain != "lock") return
        for (from in arrayOf(data, target)) when (val ids = from?.opt("entity_id")) {
            is String -> ids.split(',').forEach { next(store, it.trim()) }
            is JSONArray -> for (i in 0 until ids.length()) (ids.opt(i) as? String)?.let { next(store, it.trim()) }
        }
    }
}

/** One press of a lock's button. It holds its store no longer than the page does. */
internal class LockRequest(store: EntityStore, val entityId: String) {
    private val store = java.lang.ref.WeakReference(store)

    /** Nothing else was asked of the lock since. */
    val last: Boolean get() = store.get()?.let { LockRequests.isLast(this, it) } == true
}
