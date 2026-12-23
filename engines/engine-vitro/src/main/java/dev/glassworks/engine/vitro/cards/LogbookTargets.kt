/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaTarget
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/**
 * The entities a logbook card's [target] stands for (`_getEntityIds`), found again off the main thread when Home
 * Assistant's registries change. [onChange] is told on the main thread, only when the entities or the missing devices are
 * others than before. Started while the card shows. Main thread.
 */
internal class LogbookTargets(private val ctx: VitroCardContext, private val target: HaTarget, private val onChange: () -> Unit) {
    /** What the target stands for now, and how many of its devices Home Assistant doesn't have. */
    class Found(val target: HaTarget, val ids: List<String>, val missing: Int)

    /** Null until it's known. */
    var found: Found? = if (target.needsRegistries) null else Found(target, target.resolve(NONE), 0)
        private set

    private var generation = 0
    private var unsubscribe: (() -> Unit)? = null
    private var read: HaTarget.Registries? = null

    /**
     * `list_composite_splits`: asked for once, when a device is missing; empty where Home Assistant has no such list. Null
     * while it isn't known, after a call the connection lost too: that one is made again once the registries come.
     */
    private var splits: JSONObject? = null
    private var asking = false
    private val again = Runnable { find() }

    fun start() {
        if (!target.needsRegistries || unsubscribe != null) return
        generation++
        unsubscribe = ctx.store.subscribe(EntityStore.DISPLAY_KEY) { ctx.main.post { if (unsubscribe != null) changed() } }
        find()
    }

    fun stop() {
        generation++
        unsubscribe?.invoke()
        unsubscribe = null
        asking = false
        ctx.main.removeCallbacks(again)
    }

    /** The first answer is waited for; many changes one after another (an integration added) are read once. */
    private fun changed() {
        ctx.main.removeCallbacks(again)
        if (found == null) find() else ctx.main.postDelayed(again, SETTLE_MS)
    }

    private fun find() {
        val r = HaDisplay.targetRegistries() ?: if (ctx.store.displayGeneration > 0) HaDisplay.registriesNow() else return
        // Names, icons and translations come the same way: nothing to find again for those.
        if (r.same(read) && found != null) return
        val known = splits
        if (known == null && target.missingDevices(r).isNotEmpty()) return askSplits()
        val gen = generation
        GraphWork.run(ctx.main, {
            val now = if (known == null) target else target.withSplits(known, r)
            Found(now, now.resolve(r), now.missingDevices(r).size)
        }) { next ->
            if (gen != generation) return@run
            read = r
            val was = found
            found = next
            if (was == null || was.missing != next.missing || was.ids.size != next.ids.size || was.ids.toHashSet() != next.ids.toHashSet()) onChange()
        }
    }

    private fun askSplits() {
        if (asking) return
        asking = true
        val gen = generation
        ctx.callWs(JSONObject().put("type", "config/device_registry/list_composite_splits")) { ok, result, error ->
            ctx.main.post {
                if (gen != generation) return@post
                asking = false
                splits = HaTarget.splitsAnswer(ok, result, error) ?: return@post
                find()
            }
        }
    }

    private companion object {
        const val SETTLE_MS = 500L
        val NONE = HaTarget.Registries(emptyMap(), HaDisplay.Devices.NONE, emptyMap())
    }
}

/**
 * `ensureArray(config.state_filter)`: the states whose rows show; null for every row. A state is text, so a number or a
 * boolean in it is none (`includes`), and a filter of only those shows nothing.
 */
internal fun logbookStateFilter(raw: JSONObject): Set<String>? = when (val v = raw.opt("state_filter")) {
    null, JSONObject.NULL -> null
    is org.json.JSONArray -> if (v.length() == 0) null else (0 until v.length()).mapNotNullTo(HashSet()) { v.opt(it) as? String }
    is String -> setOf(v)
    else -> emptySet()
}
