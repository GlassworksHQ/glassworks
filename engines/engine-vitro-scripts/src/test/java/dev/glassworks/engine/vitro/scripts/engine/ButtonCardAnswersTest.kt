/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.scripts.engine

import dev.glassworks.scripts.EngineHome
import dev.glassworks.scripts.Ending
import dev.glassworks.scripts.NativeEngine
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Vitro's answers to button-card's scripts against what button-card 7.1.1 shows for them in Chromium (button-card-answers.mjs made the file). A
 * script may also leave for a browser, where the answer is the browser's: only those named here do.
 */
class ButtonCardAnswersTest {
    private class Got(val answer: String, val left: String?)

    private fun engine(states: JSONObject) = NativeEngine(16L shl 20) { e ->
        object : EngineHome {
            override fun state(id: ByteArray) = states.optJSONObject(id.decodeToString())?.toString()?.toByteArray()
            override fun all() = states.keys().asSequence().all { e.put(it.toByteArray(), state(it.toByteArray())) }
        }
    }.apply { check(space("button-card".toByteArray(), javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/scripts/button-card.js")!!.readBytes())) }

    private fun NativeEngine.ask(case: JSONObject, reader: Int): Got {
        val entity = if (case.has("entity")) case.opt("entity").takeIf { it != JSONObject.NULL } else "light.sample"
        val args = JSONObject().put("entity", entity).put("language", "en").put("user", """{"id":"u1","name":"Anna","is_admin":true,"is_owner":false}""")
            .put("variables", case.optJSONObject("variables")?.toString().orEmpty())
            .put("scripts", JSONArray().put(JSONArray().put("text").put(case.getString("script"))))
        val out = arrayOfNulls<ByteArray>(2)
        val ending = Ending.entries[call("button-card".toByteArray(), "run".toByteArray(), reader, args.toString().toByteArray(), 1_000, out)]
        val text = out[0]?.decodeToString().orEmpty()
        return if (ending == Ending.OK) Got(if (text.startsWith("{")) """{"e":1}""" else JSONArray(text).get(0).toString(), null) else Got("", "$ending $text")
    }

    /** Every script's answers, and those that left with why. */
    private fun compare(file: JSONObject): Map<String, Set<String>> {
        val homes = file.getJSONArray("homes")
        val cases = file.getJSONArray("cases")
        val left = LinkedHashMap<String, MutableSet<String>>()
        val wrong = ArrayList<String>()
        for (h in 0 until homes.length()) {
            val engine = engine(homes.getJSONObject(h))
            try {
                for (c in 0 until cases.length()) {
                    val case = cases.getJSONObject(c)
                    val got = engine.ask(case, c)
                    val want = case.getJSONArray("answers").get(h).toString()
                    if (got.left != null) left.getOrPut(case.getString("script")) { LinkedHashSet() } += got.left
                    else if (!same(want, got.answer)) wrong += "script $c, home $h: button-card says $want, Vitro ${got.answer}"
                }
            } finally {
                engine.close()
            }
        }
        assertEquals("", wrong.joinToString("\n"))
        println("${cases.length()} scripts in ${homes.length()} homes: ${left.size} left for a browser")
        return left
    }

    /** [want] is what shows, [got] the text Vitro makes that of: an answer that's HTML goes to a browser for that. */
    private fun same(want: String, got: String): Boolean {
        if (want == got) return true
        if (!want.startsWith("{") || !got.startsWith("{")) return false
        val (a, b) = JSONObject(want) to JSONObject(got)
        val text = b.opt("v") as? String
        return a.has("e") == b.has("e") && a.has("f") == b.has("f") && a.has("v") == (text != null) && (text == null || isHtml(text) || a.getString("v") == decodeText(text))
    }

    // The drawing side's own, which the engine module keeps to itself.
    private val compat = Class.forName("dev.glassworks.engine.vitro.compat.ButtonCardCompat")
    private fun isHtml(text: String) = compat.getMethod("isHtml", String::class.java).invoke(compat.getField("INSTANCE").get(null), text) as Boolean
    private fun decodeText(text: String) = compat.getMethod("decodeText", String::class.java).invoke(compat.getField("INSTANCE").get(null), text) as String

    @Test fun `every kind of script answers as in button-card`() {
        val left = compare(JSONObject(javaClass.getResourceAsStream("/dev/glassworks/scripts/button-card-answers.json")!!.readBytes().decodeToString()))
        val regexp = "return entity.state.match(/^(\\d+)\\.(\\d+)\$/) ? RegExp.\$1 : 'x'"
        val writes = mapOf("variables.x = 7; return variables.x" to setOf("LEFT variables"), "variables.y = 7; return variables.y + Object.keys(variables).length" to setOf("LEFT shared"))
        assertEquals(writes + mapOf(regexp to setOf("LEFT regexp"), "return notDefinedAnywhere === undefined ? 1 : 2 // never" to setOf("LEFT page")), left)
    }

    /** A card's function, its variables and the states outlive a run: what a script leaves there would take everyone's memory, or change its next run. */
    @Test fun `nothing a card's script does is there in its next run`() {
        val engine = engine(JSONObject("""{"light.sample":{"entity_id":"light.sample","state":"on","attributes":{"list":[1]},"withheld":{"state":["context"],"attributes":["access_token"]}}}"""))
        fun ask(script: String) = engine.ask(JSONObject().put("script", script).put("variables", JSONObject("""{"x":1,"list":[1]}""")), 1).let { it.left ?: JSONObject(it.answer).getString("v") }
        assertEquals("1", ask("return variables.x"))
        for (script in listOf("anonymous.k = 1; return 1", "Object.defineProperty(variables, 'x', { value: 2 }); return 1", "delete variables.x; return 1", "variables.y = 1; return 1",
            "Object.getOwnPropertyDescriptor(variables, 'x').get.k = 1; return 1", "Object.getOwnPropertyDescriptor(variables, 'x').set.k = 1; return 1",
            "Object.getOwnPropertyDescriptor(entity.attributes, 'access_token').get.k = 1; return 1", "html.k = 1; return 1", "user.k = 1; return 1", "this.k = 1; return 1", "helpers.k = 1; return 1")) {
            assertEquals(script, "LEFT shared", ask(script))
        }
        assertEquals("1,2", ask("variables.list.push(2); return variables.list.join()"))
        assertEquals("1 1", ask("return variables.list.join() + ' ' + variables.x"))
        engine.close()
    }

    /** One that isn't would be `undefined`, and its script's answer wrong without an error. */
    @Test fun `every built-in function of a browser's is there`() {
        val file = JSONObject(javaClass.getResourceAsStream("/dev/glassworks/scripts/button-card-answers.json")!!.readBytes().decodeToString())
        val script = "const lacks = []; for (const [path, names] of Object.entries(${file.getJSONObject("builtins")})) { const o = Function('return ' + path)(); " +
            "for (const n of names) if (!(n in o)) lacks.push(path + '.' + n); } return 'lacks ' + lacks.join()"
        val engine = engine(JSONObject())
        assertEquals("lacks ", JSONObject(engine.ask(JSONObject().put("script", script), 1).answer).getString("v"))
        engine.close()
    }

    /**
     * Scripts from real dashboards, which aren't in this repo: GW_BUTTON_CARD_SAMPLES names a file button-card-answers.mjs made of them.
     * Nothing of a script is written anywhere, a failure included.
     */
    @Test fun `scripts from real dashboards answer as in button-card`() {
        val file = System.getenv("GW_BUTTON_CARD_SAMPLES")?.let(::File)
        assumeTrue("no samples here", file?.isFile == true)
        println(compare(JSONObject(file!!.readText())).values.groupingBy { it }.eachCount())
    }
}
