/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.scripts

import android.content.Context
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import org.json.JSONObject

/** One page's [CardScriptRunner], made with its first card that has a script, and told of changes while there is one. Main thread. */
internal class CardScriptHost(context: Context, private val store: EntityStore, provider: (Context, CardStates) -> CardScriptRunner) {
    private val states = ScriptStates(store)
    private val runner = provider(context.applicationContext, states)

    /** How many states a script that went through all of them saw at least. */
    val listed: Int get() = states.listed

    /** Scripts have answered here: their process runs, and the next answers take milliseconds. The first ones may take seconds. */
    @Volatile var quick = false
        private set
    private val spaces = HashSet<String>()
    private var units = 0
    private var unsubscribe: (() -> Unit)? = null

    /** A card's config with its scripts' values in it, and the state of its entity they were worked out for. */
    class Look(val raw: JSONObject, val state: EntityState?)

    /** How each card looked last, by its config: one that's built again starts with it, while its entity is as it was. */
    val looks = object : LinkedHashMap<String, Look>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Look>) = size > MOST_LOOKS
    }

    /** A unit of the space [name], whose script is the resource of that name. */
    fun unit(name: String, args: () -> ByteArray, answered: (CardScriptAnswer) -> Unit): CardScriptUnit {
        if (spaces.add(name)) runner.space(name, CardScriptHost::class.java.getResourceAsStream("$name.js")!!.use { it.readBytes() })
        // Before its first run, so a change between the two isn't missed.
        if (units++ == 0) unsubscribe = store.subscribeAny(runner::changed)
        val unit = runner.unit(name, args) { quick = true; answered(it) }
        return object : CardScriptUnit by unit {
            private var ended = false
            override fun end() {
                if (ended) return
                ended = true
                unit.end()
                if (--units == 0) { unsubscribe?.invoke(); unsubscribe = null }
            }
        }
    }

    private companion object { const val MOST_LOOKS = 300 }
}
