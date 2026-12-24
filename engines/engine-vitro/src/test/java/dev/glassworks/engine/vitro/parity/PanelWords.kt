/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A case's `panel_words`: the captures' Chromium writes a text of it in another way than the panel's GeckoView, so no
 * reference of it could be right ("2 Std." for "2h" in German, #3976). It's a mark on that one case, with its [issue], [why]
 * and what [differs]: entries of its language's locale table (`unitNarrow.hour`), which `test/capture-env.e2e.test.mjs`
 * checks in Chromium, so a mark nothing needs any more fails.
 *
 * The case has no reference. The host draws it and wants each of [texts], word for word; the device run compares it with
 * HA's page in GeckoView as any other case, and fails when it didn't ([unjudged]).
 */
class PanelWords(val issue: Int, val why: String, val differs: List<String>, val texts: List<String>, private val fixture: JSONObject = JSONObject()) {
    /** The [texts] that none of [drawn] is. */
    fun missing(drawn: Collection<String>): List<String> = texts.filter { t -> drawn.none { plain(it) == plain(t) } }

    /**
     * What the host draws the case from in place of a reference, at [nowMs]: the fixture's states, all last changed then, and
     * the profile's language and formats.
     */
    fun inputs(nowMs: Long): ParityReference {
        val given = fixture.optJSONObject("states") ?: JSONObject()
        val states = JSONObject()
        for (id in given.keys()) {
            val s = given.getJSONObject(id)
            states.put(id, JSONObject().put("s", s.getString("state")).put("a", s.optJSONObject("attributes") ?: JSONObject()).put("lc", nowMs / 1000).put("lu", nowMs / 1000))
        }
        val locale = fixture.optJSONObject("user_data")?.optJSONObject("language")
        return ParityReference(File("none"), JSONObject().put("now", nowMs).put("states", states).put("locale", locale))
    }

    companion object {
        private fun plain(s: String) = s.replace(Regex("[\\s\\u00A0]+"), " ").trim()

        private fun JSONArray?.words(): List<String> = (0 until (this?.length() ?: 0)).map { this!!.getString(it) }.filter { it.isNotBlank() }

        fun of(id: String, case: JSONObject): PanelWords? {
            if (!case.has("panel_words")) return null
            val o = case.getJSONObject("panel_words")
            val mark = PanelWords(o.optInt("issue"), o.optString("why"), o.optJSONArray("differs").words(), o.optJSONArray("texts").words(), case.optJSONObject("fixture") ?: JSONObject())
            require(mark.issue > 0 && mark.why.isNotBlank() && mark.differs.isNotEmpty() && mark.texts.isNotEmpty()) {
                "$id: `panel_words` needs its `issue`, `why`, what `differs` in the language's table and the `texts` Vitro draws"
            }
            require(case.optString("route", ParityRoute.NATIVE) == ParityRoute.NATIVE && case.optString("compare", "render") == "render" && case.optBoolean("device", true)) {
                "$id: a case with `panel_words` is native, and the device run compares it"
            }
            return mark
        }

        /** The ids of [corpus]' cases with a mark. */
        fun marked(corpus: File): Set<String> = File(corpus, "corpus").listFiles().orEmpty()
            .filter { it.name.endsWith(".json") && "\"panel_words\"" in it.readText() }.map { it.name.removeSuffix(".json") }.toSet()

        /** The cases a device run's plans in [dir] list (lib/runfiles.mjs). */
        fun planned(dir: File): Set<String> = dir.listFiles().orEmpty().filter { it.name.startsWith("plan-") && it.name.endsWith(".json") }
            .flatMap { JSONObject(it.readText()).optJSONArray("cases").words() }.toSet()

        /**
         * One error for each [marked] case the run [planned] and didn't compare: no card of it, one left [unsettled], or
         * [skipped]. No reference holds such a case anywhere else, so what's a note for another case is a failure here.
         */
        fun unjudged(marked: Set<String>, planned: Set<String>, judged: Set<String>, unsettled: Map<String, String>, skipped: Map<String, String>): List<String> =
            marked.filter { it in planned || it in unsettled || it in skipped }.sorted().mapNotNull { id ->
                val why = unsettled[id] ?: skipped[id] ?: if (id in judged) return@mapNotNull null else "the run didn't draw it"
                "$id: not compared ($why), and nothing else checks a case with `panel_words`"
            }
    }
}
