/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
import dev.glassworks.engine.vitro.data.HaDashboardClient
import org.json.JSONObject

/**
 * A page's registry feed for its web islands (moved out of [VitroEngine], #1736): one feed for them all, on the page's
 * current client ([client]), while at least one island holds it. Main thread only, but for [watch].
 */
internal class IslandRegistryFeed(
    private val main: Handler,
    private val disposed: () -> Boolean,
    private val client: () -> HaDashboardClient?,
) {
    /** The islands holding the registry feed ([watch]). */
    private val watchers = LinkedHashSet<(JSONObject) -> Unit>()
    private var now: JSONObject? = null
    private var feed: (() -> Unit)? = null

    /** Whether any island holds the feed. */
    val held: Boolean get() = watchers.isNotEmpty()

    /** [onChange] gets the islands' registries until the returned handle is called. Any thread. */
    fun watch(onChange: (JSONObject) -> Unit): () -> Unit {
        main.post {
            if (disposed() || !watchers.add(onChange)) return@post
            if (feed == null) attach()
            now?.let(onChange)
        }
        return {
            main.post {
                if (watchers.remove(onChange) && watchers.isEmpty()) detach()
            }
        }
    }

    /** Moves the registry feed onto the current client (a new one after a reconnect to another server). */
    fun attach() {
        detach()
        val c = client() ?: return
        if (watchers.isEmpty()) return
        lateinit var mine: () -> Unit
        mine = c.watchRegistries { set ->
            main.post {
                // Only the feed still attached: one replaced or released since drops its last answer.
                if (feed !== mine) return@post
                now = set
                watchers.toList().forEach { it(set) }
            }
        }
        feed = mine
    }

    fun detach() {
        feed?.invoke()
        feed = null
        now = null
    }

    /** Drops the feed and every island holding it (the page is disposed). */
    fun clear() {
        detach()
        watchers.clear()
    }
}
