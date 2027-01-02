/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * What one release's panels answer, as old-panels.test.ts reads it. To record a release again (or a newer one):
 *
 * 1. Check out the release's own commit (`aqara-s1-plus-v1.2.0`; 1.3.0-beta.2 is 412c07069c).
 * 2. Copy Recording.kt and OldPanelAnswersTest.kt into frames/aqara-s1-plus/android/src/test/java/dev/glassworks/setup/, and
 *    Recording.kt and OldNsPanelAnswersTest.kt into frames/sonoff-nspanel-pro-120/android/src/test/java/dev/glassworks/setup/.
 * 3. Run `./gradlew :kiosk:testDebugUnitTest --tests '*OldPanelAnswersTest' :nspanel-pro-120:testDebugUnitTest --tests '*OldNsPanelAnswersTest'`.
 * 4. Copy each module's build/old-panel.json here: `<release>.json` is the S1's, `<release>-nspanel.json` the NSPanel Pro 120's.
 */
internal class Recording {
    private val states = ArrayList<String>()
    private val panels = ArrayList<String>()

    private fun at(state: JSONObject): Int {
        val s = state.toString()
        if (s !in states) states += s
        return states.indexOf(s)
    }

    /** Asks [channel] line by line: each answer, the state it sends by itself after it, and all its radio was told meanwhile. */
    fun panel(name: String, channel: SetupChannel, asks: List<String>, told: MutableList<String>, before: (String) -> Unit = {}, role: () -> String?) {
        val first = role() ?: "none"
        val steps = asks.mapIndexed { i, a ->
            before(a)
            told.clear()
            val asked = JSONObject(a)
            val reply = JSONObject(channel.handle(JSONObject(a).put("id", i + 1).toString()).first).apply { remove("id") }
            reply.optJSONObject("state")?.let { reply.put("state", at(it)) }
            val step = JSONObject().put("request", asked).put("reply", reply)
            channel.pushIfChanged()?.let { step.put("pushed", at(JSONObject(it).getJSONObject("state"))) }
            step.put("radioWasTold", JSONArray(told.toList())).put("storedRole", role() ?: "none").toString()
        }
        panels += "${JSONObject.quote(name)}: { \"roleBefore\": ${JSONObject.quote(first)}, \"roleAfter\": ${JSONObject.quote(role() ?: "none")}, \"steps\": [\n" +
            steps.joinToString(",\n") { "   $it" } + "\n  ] }"
    }

    /** One line for each state and each step. */
    fun write() {
        File("build").mkdirs()
        File("build/old-panel.json").writeText("{\n \"states\": [\n" + states.joinToString(",\n") { "  $it" } + "\n ],\n \"panels\": {\n" +
            panels.joinToString(",\n") { "  $it" } + "\n }\n}\n")
    }
}
