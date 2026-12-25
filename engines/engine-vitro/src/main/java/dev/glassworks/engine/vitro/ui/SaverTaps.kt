/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Handler
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.vitro.data.EntityStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * A control that a finger slides, or that takes its value from where a tap lands. Over the screensaver a touch there closes
 * that instead ([SaverTaps]): a hand that reaches for the panel would change the value by accident.
 */
internal interface DragControl {
    /** A finger that comes down here, in the view's own px: [Finger.SLIDES] the value, [Finger.TAPS] a button in it, or null when it's for what is under it. */
    fun fingerAt(x: Float, y: Float): Finger? = Finger.SLIDES

    enum class Finger { SLIDES, TAPS }
}

/**
 * The taps on a view over the screensaver ([ViewBlock.taps]). A card gets a tap as on the dashboard, and what it then asks
 * for decides: a command to Home Assistant runs and the screensaver stays; anything that needs the dashboard (More Info,
 * another page, a dialog), a lock, an alarm or a garage door, and nothing at all, close the screensaver. Main thread.
 */
internal class SaverTaps(private val main: Handler, private val asks: ViewBlock.Taps) {
    private var acted = false
    private var over = false
    private val settle = Runnable { if (!acted) wake() }

    /** A finger came down on something that may act. */
    fun began() {
        main.removeCallbacks(settle)
        acted = false
    }

    /** It lifted. The first tap of two waits for the second before it acts. */
    fun ended() {
        main.removeCallbacks(settle)
        main.postDelayed(settle, SETTLE_MS)
    }

    /** Nothing is made of the last tap yet: it has to ask Home Assistant something first ([ended] once it knows), or its card is gone. */
    fun waits() = main.removeCallbacks(settle)

    /** Closes the screensaver, a turn later: a card may be in the middle of its touch. */
    fun wake() {
        main.removeCallbacks(settle)
        if (!over) main.post { if (!over) asks.wake() }
    }

    /** The view goes. */
    fun close() {
        over = true
        main.removeCallbacks(settle)
    }

    /** Whether a card may send this from here. If not, the screensaver closes. */
    fun sends(domain: String, data: JSONObject?, target: JSONObject?, store: EntityStore): Boolean {
        if (over) return false
        acted = !guarded(plain(domain), listOfNotNull(data, target), store)
        if (!acted) wake()
        return acted
    }

    companion object {
        /** Past a double tap's wait, and the turn it takes to run. */
        const val SETTLE_MS = ActionGestures.DOUBLE_TAP_MS + 100L

        /** What lets somebody in or sets off an alarm, or runs water or gas. */
        private val GUARDED = setOf("lock", "alarm_control_panel", "valve")
        private val DOORS = setOf("garage", "gate", "door")

        /** Home Assistant reads `Lock.unlock` and ` LOCK.door` as it does `lock.unlock` and `lock.door`. */
        private fun plain(name: String) = name.trim().lowercase(Locale.ROOT)

        private fun ids(from: Any?): List<String> = when (from) {
            is String -> from.split(',').map(::plain)
            is JSONArray -> (0 until from.length()).map { plain(from.opt(it).toString()) }
            is List<*> -> from.map { plain(it.toString()) }
            is JSONObject -> from.keys().asSequence().map(::plain).toList()
            else -> emptyList()
        }

        /** Services that move whatever they're given, a door too: without an entity there's no saying what. */
        private val ANYTHING = setOf("cover", "homeassistant")

        /** Services for one kind of thing, none of them a door: these may go to a whole room. */
        private val ROOMWIDE = setOf(
            "automation", "button", "climate", "fan", "humidifier", "input_boolean", "input_button", "input_number", "input_select", "light",
            "media_player", "number", "remote", "scene", "script", "select", "switch", "timer", "vacuum", "water_heater",
        )
        private val PLACES = listOf("area_id", "device_id", "floor_id", "label_id")

        private fun guarded(domain: String, to: List<JSONObject>, store: EntityStore): Boolean {
            if (domain in GUARDED) return true
            // `scene.apply` names what it sets by the keys of `entities`.
            val ids = to.flatMap { ids(it.opt("entity_id")) + ids(it.opt("entities")) }
            if (domain in ANYTHING && (ids.isEmpty() || ids.any { '.' !in it })) return true
            if (domain !in ROOMWIDE && to.any { t -> PLACES.any(t::has) }) return true
            // A group's members too, and those of a group in it.
            val seen = LinkedHashSet(ids)
            val next = ArrayDeque(seen)
            while (next.isNotEmpty()) {
                val id = next.removeFirst()
                if (guarded(id, store)) return true
                next += ids(store[id]?.attributes?.get("entity_id")).filter(seen::add)
            }
            return false
        }

        /** What only an action names isn't followed, so the store may not have it: a group nothing is known of counts as a door, and so does a cover that doesn't say what it is. */
        private fun guarded(id: String, store: EntityStore): Boolean = when (id.substringBefore('.')) {
            in GUARDED -> true
            "cover" -> store[id]?.deviceClass.let { it == null || plain(it) in DOORS }
            "group" -> store[id] == null
            else -> false
        }

        /** Whether a tap at [x], [y] in [root] is for a card: on something that takes one, and not on a [DragControl]. */
        fun takes(root: View, x: Float, y: Float): Boolean = at(root, x, y) == true

        /** Null: nothing here takes a touch. */
        private fun at(v: View, x: Float, y: Float): Boolean? {
            if (v.visibility != View.VISIBLE || x < 0 || y < 0 || x >= v.width || y >= v.height) return null
            (v as? DragControl)?.fingerAt(x, y)?.let { return it == DragControl.Finger.TAPS }
            if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) {
                val child = v.getChildAt(i)
                val p = floatArrayOf(x + v.scrollX - child.left, y + v.scrollY - child.top)
                if (!child.matrix.isIdentity) {
                    val back = android.graphics.Matrix()
                    if (!child.matrix.invert(back)) continue
                    back.mapPoints(p)
                }
                at(child, p[0], p[1])?.let { return it }
            }
            return true.takeIf { v.isEnabled && v.isClickable && v.hasOnClickListeners() }
        }
    }
}
