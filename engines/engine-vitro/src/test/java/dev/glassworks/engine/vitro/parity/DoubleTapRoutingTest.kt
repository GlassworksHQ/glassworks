/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import dev.glassworks.testing.RepoFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * A double tap never sends a card away from Vitro's native renderer: every card, row, badge, chip and element that
 * runs its tap natively runs its double tap too, with the same actions (ActionGestures times it as HA does).
 *
 * - `native-options.json` gives every live `double_tap_action` the spec of the `tap_action` beside it, and every
 *   `icon_double_tap_action` that of its `icon_tap_action`.
 * - Every committed corpus case with a double tap routes as it would without one.
 * - Every card, row, chip, badge and element of the corpus given a double tap (generated here) routes as the same
 *   object given a tap with that action does, unless the card has no double tap at all in HA (an option Vitro
 *   doesn't know, such as the heading card's).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DoubleTapRoutingTest {
    private val root = ParityFiles.committed
    private val native = JSONObject(
        File(RepoFiles.root, "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json").readText(),
    )

    @Test
    fun aDoubleTapIsSpecifiedAsTheTapBesideIt() {
        assertTrue("the old `doubleTap` def is gone", !native.getJSONObject("defs").has("doubleTap"))
        val wrong = ArrayList<String>()
        fun walk(o: Any?, path: String) {
            when (o) {
                is JSONObject -> {
                    for ((double, tap) in listOf("double_tap_action" to "tap_action", "icon_double_tap_action" to "icon_tap_action")) {
                        if (!o.has(double)) continue
                        val d = o.get(double).toString()
                        val t = o.opt(tap)?.toString()
                        if (d != t) wrong += "$path.$double: $d, but $tap is $t"
                    }
                    // The ignored table records source evidence, not live action specs.
                    for (k in o.keys()) if (o !== native || k != "ignored") walk(o.get(k), "$path.$k")
                }
                is JSONArray -> for (i in 0 until o.length()) walk(o.get(i), "$path[$i]")
            }
        }
        walk(native, "native-options")
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun anIgnoredGestureIsNotAlsoDeclaredAsLive() {
        val cards = native.getJSONObject("cards")
        val ignored = native.getJSONObject("ignored").getJSONObject("cards")
        val defs = native.getJSONObject("defs")
        // Follow only the ignored path, including list items and every alternative that could read it.
        fun live(spec: Any?, path: String): Boolean {
            if (spec is String && spec.startsWith("@")) return live(defs.get(spec.drop(1)), path)
            if (spec !is JSONObject) return false
            spec.optJSONArray("anyOf")?.let { arms -> return (0 until arms.length()).any { live(arms.get(it), path) } }
            spec.optJSONObject("cases")?.let { arms -> return arms.keys().asSequence().any { live(arms.get(it), path) } }
            if (path.startsWith("[].")) return live(spec.opt("list"), path.removePrefix("[]."))
            val key = path.substringBefore('.').removeSuffix("[]")
            val child = spec.optJSONObject("keys")?.opt(key) ?: return false
            return key == path || live(child, path.removePrefix(key).removePrefix("."))
        }
        for (type in ignored.keys()) {
            for (path in ignored.getJSONObject(type).keys()) {
                if (!path.endsWith("_action")) continue
                val common = native.getJSONObject("common").has(path)
                assertTrue("$type.$path is both ignored and live", !common && !live(cards.opt(type), path))
            }
        }
    }

    @Test
    fun noCorpusCaseRoutesAwayForItsDoubleTap() {
        val withDoubleTap = corpus().filter { (_, o) -> DOUBLE_KEYS.any { it in o.toString() } }
        assertTrue("the corpus has double-tap cases", withDoubleTap.isNotEmpty())
        for ((id, o) in withDoubleTap) {
            val as_ = route(id, o)
            val without = route(id, JSONObject(o.toString()).also { strip(it) })
            assertEquals("$id routes as it would without its double tap (${as_.second})", without.first, as_.first)
            assertTrue("$id: ${as_.second}", as_.second?.contains("double_tap") != true)
        }
        // The hand-written one: a tile with a double tap, drawn natively.
        assertEquals(ParityRoute.NATIVE, route("route-tile-double-tap", corpus().toMap().getValue("route-tile-double-tap")).first)
    }

    @Test
    fun aDoubleTapRoutesAsATapWithTheSameActionDoes() {
        // Generated from the corpus: every distinct card, row, chip, badge or element (an object with a `type` or an
        // `entity`) given a double tap, against the same object given a tap with that action instead. The action is
        // the object's own tap when it has one, else more-info. A double tap must never route where the tap doesn't,
        // except on a card that has no double tap in HA at all (an option Vitro doesn't know, as the heading card's).
        val seen = HashSet<String>()
        var checked = 0
        val moved = ArrayList<String>()
        for ((id, o) in corpus()) {
            val top = if (o.has("card")) "card" else if (o.has("view_config")) "view_config" else continue
            val paths = ArrayList<List<Any>>()
            collect(o.get(top), listOf(top), paths)
            for (path in paths) {
                val target = at(o, path) as JSONObject
                if (!seen.add(target.toString())) continue
                for ((double, tap) in listOf("double_tap_action" to "tap_action", "icon_double_tap_action" to "icon_tap_action")) {
                    if (target.has(double)) continue
                    if (double.startsWith("icon_") && target.optString("type") !in ICON_ACTION_TYPES) continue
                    val action = target.optJSONObject(tap)?.takeIf { it.optString("action", "none") != "none" }
                        ?: JSONObject().put("action", "more-info")
                    val asTap = JSONObject(o.toString()).also { c -> (at(c, path) as JSONObject).apply { if (!has(tap)) put(tap, JSONObject(action.toString())) } }
                    val asDouble = JSONObject(o.toString()).also { c -> (at(c, path) as JSONObject).put(double, JSONObject(action.toString())) }
                    val t = route(id, asTap)
                    val d = route(id, asDouble)
                    checked++
                    if (d.first == t.first) continue
                    val unknownKey = d.second.orEmpty().contains("$double` isn't drawn natively")
                    if (!unknownKey) moved += "$id ${path.joinToString(".")}: a tap ${t.first}, a double tap ${d.first} (${d.second})"
                }
            }
        }
        assertTrue("objects checked: $checked", checked > 500)
        assertTrue(moved.joinToString("\n"), moved.isEmpty())
    }

    /** The path of every object under [o] with a `type` or an `entity`: a card, row, chip, badge or element. */
    private fun collect(o: Any?, path: List<Any>, out: MutableList<List<Any>>) {
        when (o) {
            is JSONObject -> {
                if (o.has("type") || o.opt("entity") is String) out += path
                for (k in o.keys()) collect(o.get(k), path + k, out)
            }
            is JSONArray -> for (i in 0 until o.length()) collect(o.get(i), path + i, out)
        }
    }

    private fun at(o: Any, path: List<Any>): Any =
        path.fold(o) { cur, step -> if (step is Int) (cur as JSONArray).get(step) else (cur as JSONObject).get(step as String) }

    private fun corpus(): List<Pair<String, JSONObject>> =
        File(root, "corpus").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
            .map { it.name.removeSuffix(".json") to JSONObject(it.readText()) }

    private fun route(id: String, o: JSONObject): Pair<String, String?> =
        ParityRoute.of(ParityCase.parse(id, o), root) ?: (ParityRoute.NATIVE to null)

    private fun strip(o: Any?) {
        when (o) {
            is JSONObject -> {
                DOUBLE_KEYS.forEach { o.remove(it) }
                for (k in o.keys()) strip(o.get(k))
            }
            is JSONArray -> for (i in 0 until o.length()) strip(o.get(i))
        }
    }

    private companion object {
        val DOUBLE_KEYS = listOf("double_tap_action", "icon_double_tap_action")

        /** The cards with icon actions of their own (HA's tile, Mushroom's template card). */
        val ICON_ACTION_TYPES = setOf("tile", "custom:mushroom-template-card")
    }
}
