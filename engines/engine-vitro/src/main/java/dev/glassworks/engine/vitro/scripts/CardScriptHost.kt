/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.scripts

import android.content.Context
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import org.json.JSONObject

/** One page's [CardScriptRunner], made with its first card that has a script, and told of changes while there is one. Main thread. */
internal class CardScriptHost(context: Context, private val store: EntityStore, private val provider: (Context, CardStates) -> CardScriptRunner) {
    private val app = context.applicationContext
    private val states = ScriptStates(store)

    private class Running(val runner: CardScriptRunner) {
        val spaces = HashSet<String>()
        var units = 0
        var unsubscribe: (() -> Unit)? = null
    }

    private var now: Running? = null

    /** How many states a script that went through all of them saw at least. */
    val listed: Int get() = states.listed

    /** Scripts have answered here: their process runs, and the next answers take milliseconds. The first ones may take seconds. */
    @Volatile var quick = false
        private set

    /** A card's config with its scripts' values in it, and the state of its entity they were worked out for. */
    class Look(val raw: JSONObject, val state: EntityState?)

    /** How each card looked last, by its config: one that's built again starts with it, while its entity is as it was. */
    val looks = object : LinkedHashMap<String, Look>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Look>) = size > MOST_LOOKS
    }

    /** A unit of the space [name], whose script is the resource of that name. */
    fun unit(name: String, args: () -> ByteArray, answered: (CardScriptAnswer) -> Unit): CardScriptUnit {
        val on = now ?: Running(provider(app, states)).also { now = it }
        if (on.spaces.add(name)) on.runner.space(name, CardScriptHost::class.java.getResourceAsStream("$name.js")!!.use { it.readBytes() })
        // Before its first run, so a change between the two isn't missed.
        if (on.units++ == 0) on.unsubscribe = store.subscribeAny(on.runner::changed)
        val unit = on.runner.unit(name, args) { quick = true; answered(it) }
        return object : CardScriptUnit by unit {
            private var ended = false
            override fun end() {
                if (ended) return
                ended = true
                unit.end()
                if (--on.units == 0) { on.unsubscribe?.invoke(); on.unsubscribe = null }
            }
        }
    }

    /**
     * The page is gone, or nobody is signed in to it any more: its scripts end, and nothing they saw or said stays. Its cards go with it, and
     * hear nothing any more. One that starts later has its script run anew.
     */
    fun close() {
        looks.clear()
        quick = false
        val on = now ?: return
        now = null
        on.unsubscribe?.invoke()
        on.unsubscribe = null
        on.runner.close()
    }

    private companion object { const val MOST_LOOKS = 300 }
}
